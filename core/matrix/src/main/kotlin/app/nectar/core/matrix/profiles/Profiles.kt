package app.nectar.core.matrix.profiles

import app.nectar.core.matrix.rooms.RoomListState
import app.nectar.core.matrix.rooms.RoomSummary
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject

/** Which chats the active profile shows. */
data class ProfileView(
    val set: ProfileSet,
    /** Always one of [set]'s. */
    val profile: Profile,
    /** Null until it's known which account each chat belongs to. */
    val sources: ChatSources?,
    private val ownUserId: String,
) {
    /** False for a profile that shows everything. */
    val hidesAnything: Boolean get() = set.hidesAnything(profile.id)

    /** False while a profile that hides chats can't tell which. */
    val ready: Boolean get() = sources != null || !hidesAnything

    fun shows(room: RoomSummary): Boolean = !hidesAnything || (sources != null && sources.of(room, ownUserId).any { set.shows(profile.id, it) })

    /** The profiles that show [room]. */
    fun profilesFor(room: RoomSummary): List<Profile> {
        val from = (sources ?: ChatSources()).of(room, ownUserId)
        return set.profiles.filter { p -> from.any { set.shows(p.id, it) } }
    }
}

/**
 * One Matrix account's profiles: which there are, which one is on this device's
 * screen, and which chats each shows.
 */
class Profiles internal constructor(
    private val ownUserId: String,
    private val readAccountData: suspend (type: String) -> String?,
    private val writeAccountData: suspend (type: String, json: String) -> Unit,
    private val findSources: suspend () -> ChatSources?,
    /** Remembers this device's choice and the last known [ChatSources]; goes with the account when it signs out. */
    private val file: File?,
    private val scope: CoroutineScope,
) {
    private val writeLock = Mutex()

    private val saved = runCatching { file?.takeIf { it.exists() }?.readText()?.let(::JSONObject) }.getOrNull() ?: JSONObject()

    private val set = MutableStateFlow(ProfileSet.decode(saved.optJSONObject("set")?.toString()))
    private val activeId = MutableStateFlow(saved.optString("active"))
    private val sources = MutableStateFlow(saved.optJSONArray("accounts")?.let(ChatSources::decode))

    /** A write the local store hasn't echoed back yet: what it held before, and what we wrote. Guarded by [writeLock]. */
    private var unechoed: Pair<String?, ProfileSet>? = null

    val view: StateFlow<ProfileView> = combine(set, activeId, sources) { set, active, sources -> viewOf(set, active, sources) }
        .stateIn(scope, SharingStarted.Eagerly, viewOf(set.value, activeId.value, sources.value))

    private fun viewOf(set: ProfileSet, active: String, sources: ChatSources?) =
        ProfileView(set, set.find(active) ?: set.profiles.first(), sources, ownUserId)

    private val known = MutableStateFlow<Map<String, RoomSummary>>(emptyMap())

    /** Every chat seen so far, whatever the chat list is filtered to. */
    internal val knownRooms: StateFlow<Map<String, RoomSummary>> = known.asStateFlow()

    /** What a profile can show or leave out. */
    val available: StateFlow<List<ChatSource>> = combine(sources, known) { sources, rooms -> (sources ?: ChatSources()).list(rooms.values, ownUserId) }
        .stateIn(scope, SharingStarted.Eagerly, (sources.value ?: ChatSources()).list(emptyList(), ownUserId))

    /** Null until [start]. */
    @Volatile private var allRooms: StateFlow<RoomListState>? = null

    private val checked: MutableSet<String> = ConcurrentHashMap.newKeySet()
    private val lookAgain = Channel<Unit>(Channel.CONFLATED)

    /** [rooms] are the account's chats, whatever the active profile shows. */
    @OptIn(FlowPreview::class)
    internal fun start(rooms: StateFlow<RoomListState>) {
        allRooms = rooms
        scope.launch {
            while (true) {
                reload()
                // Picks up changes made on another device (sync updates the store).
                delay(REFRESH_MS)
            }
        }
        scope.launch {
            rooms.debounce(SETTLE_MS).collect { list ->
                if (list.rooms.isEmpty()) return@collect
                known.update { it + list.rooms.associateBy(RoomSummary::roomId) }
                val sources = sources.value
                val new = list.rooms.filter { sources?.isMapped(it.roomId) != true && it.roomId !in checked }
                if (new.isNotEmpty() || sources == null) {
                    checked += new.map { it.roomId }
                    val asked = refreshSources()
                    // A bridge adds a new chat to its space a moment after making it.
                    if (sources != null || !asked) launch { delay(LOOK_AGAIN_MS); lookAgain.trySend(Unit) }
                }
            }
        }
        scope.launch { for (ask in lookAgain) {
                while (!refreshSources()) delay(LOOK_AGAIN_MS * 3)
            }
        }
        scope.launch {
            while (true) {
                delay(SOURCES_REFRESH_MS)
                refreshSources()
            }
        }
    }

    /** Asks the bridges again which chats belong to which account. False if they couldn't be asked. */
    suspend fun refreshSources(): Boolean {
        val found = try {
            findSources()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }
        // Couldn't ask and never knew: going by network is better than showing nothing.
        if (found != null) sources.value = found else sources.compareAndSet(null, ChatSources())
        if (found != null) save()
        return found != null
    }

    /** Puts [profileId] on screen on this device. */
    fun select(profileId: String) {
        activeId.value = profileId
        scope.launch { save() }
    }

    /** Adds a profile and returns it. It shows what's shared until told otherwise. */
    suspend fun add(name: String, color: Int): Profile {
        val profile = Profile(UUID.randomUUID().toString().take(8), name.trim(), color)
        update { it.add(profile) }
        return profile
    }

    suspend fun edit(profileId: String, name: String, color: Int) = update { it.edit(profileId, name, color) }

    /** Names the profile an account starts with, unless it already has profiles. */
    internal suspend fun nameFirst(name: String, color: Int) = update { if (it == ProfileSet()) it.edit(ProfileSet.DEFAULT.id, name, color) else it }

    suspend fun remove(profileId: String) = update { it.remove(profileId) }

    suspend fun setShown(source: String, profileId: String, shown: Boolean) = update { it.setShown(source, profileId, shown) }

    suspend fun showOnlyIn(source: String, profileIds: Set<String>) = update { it.showOnlyIn(source, profileIds) }

    /** Builds on the latest synced copy, so a change made on another device isn't lost. Throws if the server refuses. */
    private suspend fun update(change: (ProfileSet) -> ProfileSet) {
        // Just signed in, the store is empty until the first sync: writing then would wipe the profiles the account has.
        allRooms?.let { rooms ->
            withTimeoutOrNull(FIRST_SYNC_MS) { rooms.first { it.loaded } } ?: throw IOException("Nectar is still syncing. Try again in a moment.")
        }
        writeLock.withLock {
            val stored = readAccountData(ProfileSet.EVENT_TYPE)
            val current = effective(stored)
            val next = change(current)
            if (next != current) {
                writeAccountData(ProfileSet.EVENT_TYPE, next.encode())
                unechoed = stored to next
            }
            set.value = next
        }
        save()
    }

    /** The store only changes when sync echoes our write; until then, that write stands. Called with [writeLock] held. */
    private fun effective(stored: String?): ProfileSet {
        unechoed?.let { (before, ours) -> if (stored == before) return ours }
        unechoed = null
        return ProfileSet.decode(stored)
    }

    private suspend fun reload() {
        try {
            writeLock.withLock { set.value = effective(readAccountData(ProfileSet.EVENT_TYPE)) }
            save()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // Store unavailable: what was saved last still stands.
        }
    }

    private val saveLock = Mutex()
    private var lastSaved: String? = null

    private suspend fun save() = withContext(Dispatchers.IO) { saveLock.withLock {
        val json = JSONObject().put("active", activeId.value).put("set", JSONObject(set.value.encode()))
        sources.value?.let { json.put("accounts", it.encode()) }
        val text = json.toString()
        if (text == lastSaved) return@withContext
        // Losing it only means asking again at the next start.
        if (runCatching { file?.let { replace(it, text) } }.isSuccess) lastSaved = text
    } }

    /** In one step: closed halfway through, Nectar would find half a file and forget which profile was open. */
    private fun replace(file: File, text: String) {
        val tmp = File(file.path + ".tmp")
        tmp.writeText(text)
        Files.move(tmp.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
    }

    private companion object {
        const val FIRST_SYNC_MS = 15_000L
        const val REFRESH_MS = 30_000L
        const val SOURCES_REFRESH_MS = 15 * 60_000L
        const val SETTLE_MS = 1_500L
        const val LOOK_AGAIN_MS = 20_000L
    }
}

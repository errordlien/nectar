package app.nectar.core.matrix.swarm

import java.io.File
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import org.json.JSONObject

enum class SwarmAccess {
    /** Not looked yet, or the server couldn't be reached. */
    Unknown,

    /** Their server keeps nothing of Swarm's for them. */
    Nothing,

    /** Something's there, and the recovery key would open it. */
    Locked,
    Open,
}

data class SwarmState(
    val access: SwarmAccess = SwarmAccess.Unknown,
    val items: List<SwarmItem> = emptyList(),
    val loading: Boolean = false,
    /** Why [items] may be out of date. */
    val problem: String? = null,
)

/** A wrong recovery key, or nothing for it to open, in words for the person. */
class SwarmLockedException(message: String) : Exception(message)

/** What the library needs from the signed-in account. */
internal interface SwarmSource {
    val userId: String

    /** `GET` under Honeycomb's storage for Swarm; "" lists it. Null if there's no such thing. */
    suspend fun get(name: String): ByteArray?

    /** Account data straight from the server; null if there's none. */
    suspend fun accountData(type: String): JSONObject?
}

/** Where this device keeps the key and its copies, for one account. */
class SwarmFiles(
    /** Copies as the server has them, so still encrypted. */
    val folder: File,
    val loadKeys: suspend () -> String?,
    val saveKeys: suspend (String?) -> Unit,
)

/**
 * The projects, docs and chats that Swarm keeps on the person's Honeycomb, for
 * search. Swarm encrypts them on its own devices first, so the server can't
 * read or search them: this fetches them, opens them here and keeps the text
 * in memory only. It never changes anything there.
 */
class SwarmLibrary internal constructor(
    private val source: SwarmSource,
    private val files: SwarmFiles?,
    private val now: () -> Long = System::currentTimeMillis,
) : AutoCloseable {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val turn = Mutex()
    private var refreshing: Job? = null
    @Volatile private var checkedAt: Long? = null

    private val _state = MutableStateFlow(SwarmState())
    val state: StateFlow<SwarmState> = _state.asStateFlow()

    /** What was read from each item, by its name and version. */
    private val read = ConcurrentHashMap<String, Any>()

    /** Looks for anything new, in the background. Call when a search starts; it doesn't look more than every half minute. */
    @Synchronized
    fun refresh() {
        if (files == null || refreshing?.isActive == true || checkedAt?.let { now() - it < CHECK_EVERY_MS } == true) return
        refreshing = scope.launch { look() }
    }

    /**
     * Opens Swarm's things with the account's recovery key (or its phrase),
     * which isn't kept. Throws [SwarmLockedException] if it doesn't fit.
     */
    suspend fun unlock(typed: String): Unit = withContext(Dispatchers.Default) {
        val keys = SwarmKeys.of(settingsKey(typed))
        turn.withLock { files?.saveKeys?.invoke(keys.save()) }
        look()
    }

    /** Forgets the key and every copy on this device. Swarm and the server keep theirs. */
    suspend fun lock() = withContext(Dispatchers.IO) {
        turn.withLock {
            files?.saveKeys?.invoke(null)
            files?.folder?.deleteRecursively()
            read.clear()
            _state.value = SwarmState(SwarmAccess.Locked)
        }
    }

    private suspend fun settingsKey(typed: String): ByteArray {
        val keyId = source.accountData("m.secret_storage.default_key")?.optString("key")?.ifEmpty { null }
            ?: throw SwarmLockedException("Your account has no recovery key yet.")
        val about = source.accountData("m.secret_storage.key.$keyId")
            ?: throw SwarmLockedException("Your account's recovery information is damaged.")
        val recovery = RecoveryKey.from(typed.trim(), about)
            ?: throw SwarmLockedException("That isn't the recovery key your account uses now. Check it for typing mistakes.")
        // What verified devices share has the last word, as in every Hive app.
        val signing = recovery.open(SIGNING, source.accountData(SIGNING), keyId)?.let(::bytes64)
        val shared = signing?.let { s -> source.accountData("$SETTINGS_KEY.devices")?.let { DeviceEntry.open(it, s, source.userId) } }
        return shared
            ?: recovery.open(SETTINGS_KEY, source.accountData(SETTINGS_KEY), keyId)?.let(::bytes64)?.takeIf { it.size == 32 }
            ?: throw SwarmLockedException("Your recovery key is right, but Swarm hasn't saved its own key with it. Open Swarm, sign in with Matrix and enter your recovery key there first.")
    }

    private suspend fun look() = turn.withLock {
        val files = files ?: return@withLock
        _state.update { it.copy(loading = true) }
        val problem = try {
            load(files)
            null
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            "Couldn't get the latest from Swarm."
        }
        checkedAt = now()
        _state.update { it.copy(loading = false, problem = problem) }
    }

    private suspend fun load(files: SwarmFiles) {
        val saved = files.loadKeys()
        val listing = source.get("")?.let { JSONObject(it.decodeToString()).optJSONObject("items") }
        // It had something before, so this is more likely a server that's restarting.
        if (listing == null && saved != null) throw IOException("Honeycomb isn't there")
        val stored = listing?.keys()?.asSequence()?.associateWith { listing.getJSONObject(it).getString("tag") }.orEmpty()
        val theirs = stored.keys.filter { it.startsWith("m-") || it.startsWith("c-") }
        if (theirs.isEmpty()) return show(SwarmAccess.Nothing)
        val keys = saved?.let(SwarmKeys::load)
        // None under this key: they started over with a new one in Swarm.
        if (keys == null || theirs.none { keys.made(it, 'm') || keys.made(it, 'c') }) return show(SwarmAccess.Locked)

        val slots = Semaphore(AT_ONCE)
        val failed = AtomicBoolean()

        /** The item [name], read once for each version of it; null if it's not there yet or won't open. */
        suspend fun <T : Any> item(name: String, parse: (ByteArray) -> T?): T? {
            val version = "$name.${stored[name] ?: return null}"
            @Suppress("UNCHECKED_CAST")
            (read[version] as T?)?.let { return it }
            return slots.withPermit {
                val plain = try {
                    fetch(files, name, version)?.let { keys.open(source.userId, name, it) }
                } catch (e: IOException) {
                    failed.set(true)
                    null
                }
                plain?.let { runCatching { parse(it) }.getOrNull() }?.also { read[version] = it }
            }
        }

        val shelf = item(keys.name('m', "rest")) { SwarmReader.shelf(JSONObject(it.decodeToString())) } ?: SwarmReader.Shelf(emptyList(), emptySet())
        val projects = shelf.projects.associateBy { it.id }
        val items = coroutineScope {
            val docs = shelf.projects.flatMap { p -> p.docs.map { p to it } }.map { (p, doc) ->
                async {
                    // The server can't know what a file should be, so the name has to match what's in it.
                    val text = item(keys.name('f', doc.file)) { b -> b.takeIf { sha256(b).joinToString("") { "%02x".format(it) } == doc.file }?.decodeToString() }
                    text?.let { SwarmReader.doc(p, doc, it) }
                }
            }
            val chats = stored.keys.filter { keys.made(it, 'c') }.map { name ->
                async {
                    // Kept as it was stored, because its project may be renamed.
                    val chat = item(name) { b -> JSONObject(b.decodeToString()).let { json -> SwarmReader.chat(json, emptyMap())?.let { it to json.optString("projectId") } } }
                    chat?.let { (item, project) -> item.copy(project = projects[project]?.name) }
                }
            }
            (shelf.projects.map(SwarmReader::project) + (docs + chats).awaitAll().filterNotNull().filter { it.kind != SwarmKind.Chat || it.id !in shelf.deleted })
                // A list on screen can't have two of the same.
                .distinctBy { it.key }
        }
        show(SwarmAccess.Open, items)
        val current = stored.mapTo(HashSet()) { (name, tag) -> "$name.$tag" }
        read.keys.retainAll(current)
        withContext(Dispatchers.IO) { files.folder.listFiles()?.forEach { if (it.name !in current) it.delete() } }
        if (failed.get()) throw IOException("Some of it couldn't be fetched")
    }

    private fun show(access: SwarmAccess, items: List<SwarmItem> = emptyList()) = _state.update { it.copy(access = access, items = items) }

    /** From this device if it has that version, else from the server. */
    private suspend fun fetch(files: SwarmFiles, name: String, version: String): ByteArray? = withContext(Dispatchers.IO) {
        // The server picks both, and together they name a file here.
        if (!VERSION.matches(version)) return@withContext null
        val file = File(files.folder, version)
        runCatching { file.takeIf { it.exists() }?.readBytes() }.getOrNull()?.let { return@withContext it }
        source.get(name)?.also { bytes ->
            runCatching {
                files.folder.mkdirs()
                val part = File(files.folder, "$version.part")
                part.writeBytes(bytes)
                part.renameTo(file)
            }
        }
    }

    override fun close() = scope.cancel()

    private companion object {
        const val CHECK_EVERY_MS = 30_000L
        const val AT_ONCE = 4
        const val SETTINGS_KEY = "net.hive.settings.key"
        const val SIGNING = "m.cross_signing.self_signing"
        val VERSION = Regex("[a-z0-9_-]{1,100}\\.[A-Za-z0-9_-]{1,64}")
    }
}

package app.nectar.core.matrix.settings

import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import kotlin.coroutines.cancellation.CancellationException
import kotlin.random.Random
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONObject

/** A setting that syncs, by its section and name in the shared format. */
data class SettingName(val section: String, val name: String) {
    override fun toString() = "$section/$name"

    companion object {
        /** Means the same in every Hive app. */
        const val SHARED = "shared"
        const val NECTAR = "nectar"

        val THEME = SettingName(SHARED, "theme")
        val READ_RECEIPTS = SettingName(NECTAR, "sendReadReceipts")
        val TYPING = SettingName(NECTAR, "sendTypingNotifications")
        val LINK_PREVIEWS = SettingName(NECTAR, "showLinkPreviews")
        val AUTO_EMOJI = SettingName(NECTAR, "autoEmoji")
        val GROUP_CONTACTS = SettingName(NECTAR, "groupLinkedContacts")
        val CHAT_SORT = SettingName(NECTAR, "chatListSort")
        val TRANSLATE_TO = SettingName(NECTAR, "translateTo")
    }
}

/**
 * The app's side: the settings on this device that sync. A value is text or
 * true/false, and null is the app's default.
 *
 * The server can read and change what syncs. Settings that protect from the
 * server itself, or that are about this one device, don't belong here.
 */
interface SyncedSettings {
    /** The person can turn syncing off on this device. */
    val enabled: StateFlow<Boolean>

    /** Emits when a setting may have changed. */
    val changes: Flow<*>

    /** Every setting that syncs, and what it is right now, after every [apply] so far. */
    fun current(): Map<SettingName, Any?>

    /** Takes over settings changed elsewhere, and returns [current] as it is then. One it can't use becomes the default. */
    fun apply(changes: Map<SettingName, Any?>): Map<SettingName, Any?>
}

/** Where a section is kept: the Matrix account's private data. */
interface SettingsStore {
    /** As last synced to this device. Cheap, but can be behind. */
    suspend fun cached(section: String): String?

    /** From the server itself; null if nothing is stored. */
    @Throws(IOException::class)
    suspend fun fetch(section: String): String?

    suspend fun store(section: String, json: String)
}

/**
 * Keeps [settings] the same as in one Matrix account.
 *
 * Account data has no "only if unchanged", so another device can overwrite
 * what this one stored. That's why this keeps its own copy: whatever the
 * server turns out to lack is put back.
 */
class SettingsSync(
    private val userId: String,
    private val settings: SyncedSettings,
    private val store: SettingsStore,
    /** This device's copy. */
    private val file: File,
    private val now: () -> Long = System::currentTimeMillis,
    /** Up to this long is waited before writing back, so devices don't all do it at once. */
    private val jitterMs: Long = 4_000,
) {
    private val lock = Mutex()
    private val docs = HashMap<String, SettingsDoc>()

    /** Each setting's value here when it last matched the copy. One that isn't in here has never synced. */
    private val seen = HashMap<SettingName, Any?>()

    /** False on a device that synced with another account before: its settings aren't this account's. */
    private val adds: Boolean

    /** Sections to compare with the server, starting with all. */
    private val due = HashSet<String>()
    private val cached = HashMap<String, String?>()

    init {
        val saved = runCatching { JSONObject(file.readText()) }.getOrNull()
        val last = saved?.optString("user")?.ifEmpty { null }
        adds = last == null || last == userId
        if (last == userId) {
            saved.optJSONObject("docs")?.let { all ->
                for (section in all.keys()) runCatching { docs[section] = SettingsDoc.parse(all.optString(section)) }
            }
            val values = saved.optJSONObject("seen")
            for (name in settings.current().keys) {
                if (values?.has("$name") == true) seen[name] = values.opt("$name").takeIf { it != JSONObject.NULL }
            }
        }
        settings.current().keys.mapTo(due) { it.section }
    }

    /** Syncs until it's cancelled. */
    @OptIn(FlowPreview::class)
    suspend fun run() {
        coroutineScope {
            launch { settings.changes.debounce(SETTLE_MS.milliseconds).collect { sync() } }
            while (true) {
                sync()
                delay(REFRESH_MS)
            }
        }
    }

    /** Compares with the server what may have changed. What fails is tried again next time. */
    internal suspend fun sync() = lock.withLock {
        val sections = settings.current().keys.mapTo(LinkedHashSet()) { it.section }
        val changed = noteChanges()
        for (section in sections) {
            try {
                val cache = store.cached(section)
                val moved = section in cached && cached[section] != cache
                if (moved && section !in due) delay(Random.nextLong(jitterMs + 1))
                if (moved || section in due || section in changed) {
                    due += section
                    compare(section)
                    due -= section
                }
                cached[section] = cache
            } catch (e: CancellationException) {
                throw e
            } catch (_: NewerSettingsException) {
                due -= section
            } catch (_: Exception) {
                // Offline, or the server refused: it stays due.
            }
        }
    }

    /** Puts what the person changed on this device in the copy. Returns the sections. */
    private suspend fun noteChanges(): Set<String> {
        val changed = settings.current().filter { (name, value) -> name in seen && seen[name] != value }
        for ((name, value) in changed) {
            docs[name.section] = doc(name.section).set(name.name, value, now())
            seen[name] = value
        }
        if (changed.isNotEmpty()) save()
        return changed.keys.mapTo(HashSet()) { it.section }
    }

    private fun doc(section: String) = docs[section] ?: SettingsDoc.EMPTY

    private suspend fun compare(section: String) {
        val server = SettingsDoc.parse(store.fetch(section))
        // Fetching takes a moment, in which the person may have changed something.
        noteChanges()
        val mine = doc(section)
        var merged = mine.merge(server)
        val here = settings.current().filterKeys { it.section == section }
        val take = HashMap<SettingName, Any?>()
        for ((name, value) in here) {
            when {
                name in seen -> if (merged.isNewer(name.name, mine)) take[name] = merged[name.name]
                name.name in merged -> take[name] = merged[name.name]
                else -> {
                    if (adds && value != null) merged = merged.set(name.name, value, now())
                    seen[name] = value
                }
            }
        }
        if (take.isNotEmpty()) {
            val after = settings.apply(take)
            for (name in take.keys) seen[name] = after[name]
        }
        docs[section] = merged
        save()
        if (!server.has(merged)) {
            val json = merged.encode()
            if (json.encodeToByteArray().size <= SettingsDoc.MAX_BYTES) store.store(section, json)
        }
    }

    private suspend fun save() {
        val json = JSONObject()
            .put("user", userId)
            .put("docs", JSONObject().also { all -> docs.forEach { (section, doc) -> all.put(section, doc.encode()) } })
            .put("seen", JSONObject().also { all -> seen.forEach { (name, value) -> all.put("$name", value ?: JSONObject.NULL) } })
        write(file, json)
    }

    companion object {
        private const val SETTLE_MS = 1_000L
        private const val REFRESH_MS = 30_000L

        /** Deletes this device's copy, when syncing is turned off or [signedOut] did. Only whose it was is remembered. */
        suspend fun forget(file: File, signedOut: String? = null) {
            val user = runCatching { JSONObject(file.readText()).optString("user") }.getOrNull()?.ifEmpty { null } ?: return
            if (signedOut != null && signedOut != user) return
            write(file, JSONObject().put("user", user))
        }

        /** In one step, so closing halfway through doesn't leave half a file. */
        private suspend fun write(file: File, json: JSONObject): Unit = withContext(Dispatchers.IO) {
            // Losing it only means starting over from what the server has.
            runCatching {
                val tmp = File(file.path + ".tmp")
                tmp.writeText(json.toString())
                Files.move(tmp.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
            }
        }
    }
}

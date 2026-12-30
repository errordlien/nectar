package app.nectar.core.matrix.settings

import java.security.SecureRandom
import org.json.JSONException
import org.json.JSONObject

/** A newer app changed the format, so this one must leave it alone. */
class NewerSettingsException : Exception("These settings were saved by a newer app")

/**
 * One section of the settings a person's Hive apps share, as kept in Matrix
 * account data. The format, its rules and the test data are in Honeycomb's
 * docs/SETTINGS-SYNC.md. Entries stay as they were read, with whatever a newer
 * app put in them.
 */
class SettingsDoc private constructor(private val entries: Map<String, Entry>) {

    private class Entry(val json: JSONObject, val at: Long, val by: String) {
        fun newerThan(other: Entry): Boolean = if (at != other.at) at > other.at else by > other.by
    }

    val isEmpty: Boolean get() = entries.isEmpty()

    operator fun contains(name: String): Boolean = name in entries

    /** The setting's value; null if it isn't set or is back to the default. */
    operator fun get(name: String): Any? = entries[name]?.json?.opt("value")?.takeIf { it != JSONObject.NULL }

    /** Whether [name] was changed later here than in [other]. */
    fun isNewer(name: String, other: SettingsDoc): Boolean {
        val here = entries[name] ?: return false
        return other.entries[name]?.let(here::newerThan) ?: true
    }

    /** For each setting, the last change wins. The same whichever way round. */
    fun merge(other: SettingsDoc): SettingsDoc =
        SettingsDoc(entries + other.entries.filterKeys { other.isNewer(it, this) })

    /** Whether everything in [other], or something later, is in here. */
    fun has(other: SettingsDoc): Boolean = other.entries.keys.none { other.isNewer(it, this) }

    /** Always later than the change it replaces, even one from a device whose clock is ahead. Null is the default. */
    fun set(name: String, value: Any?, now: Long): SettingsDoc {
        val at = maxOf(now, (entries[name]?.at ?: -1) + 1)
        val by = CharArray(BY_LENGTH) { BY_CHARS[random.nextInt(BY_CHARS.length)] }.concatToString()
        val json = JSONObject().put("at", at).put("by", by)
        if (value != null) json.put("value", value)
        return SettingsDoc(entries + (name to Entry(json, at, by)))
    }

    fun encode(): String = JSONObject()
        .put("version", VERSION)
        .put("entries", JSONObject().also { all -> entries.forEach { (name, entry) -> all.put(name, entry.json) } })
        .toString()

    companion object {
        private const val VERSION = 1
        private const val MAX_AT = (1L shl 53) - 1
        private const val BY_LENGTH = 16
        private const val BY_CHARS = "abcdefghijklmnopqrstuvwxyz0123456789"
        private val BY = Regex("[a-z0-9]{8,32}")
        private val random = SecureRandom()

        /** Keeps an event under what Matrix servers accept. */
        const val MAX_BYTES = 48 * 1024

        val EMPTY = SettingsDoc(emptyMap())

        /** Null is nothing stored yet. Entries that make no sense are left out. */
        @Throws(JSONException::class, NewerSettingsException::class)
        fun parse(json: String?): SettingsDoc {
            if (json.isNullOrBlank()) return EMPTY
            val doc = JSONObject(json)
            if (doc.optInt("version") > VERSION) throw NewerSettingsException()
            val stored = doc.optJSONObject("entries") ?: return EMPTY
            val entries = LinkedHashMap<String, Entry>()
            for (name in stored.keys()) {
                val entry = stored.optJSONObject(name) ?: continue
                // opt, because optLong also takes text and fractions.
                val at = entry.opt("at").let { if (it is Int || it is Long) (it as Number).toLong() else continue }
                val by = entry.opt("by") as? String ?: continue
                if (at in 0..MAX_AT && BY.matches(by)) entries[name] = Entry(entry, at, by)
            }
            return SettingsDoc(entries)
        }
    }
}

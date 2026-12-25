package app.nectar.core.matrix.contacts

import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject
import org.matrix.rustcomponents.sdk.Client

/**
 * Names the user gave people (and so their merged chats). Private: kept as
 * the global account data event [EVENT_TYPE] on their own homeserver, never
 * sent to a room, so the other person can't see them.
 *
 * Its own event rather than part of [MergeDecisions], because builds that
 * don't know about names rewrite that one whole and would drop them.
 *
 * A name belongs to the accounts it was given to, not to [Person.key], which
 * changes as accounts are linked and unlinked. No account is in two entries.
 */
data class ContactNames(val entries: Set<Entry> = emptySet()) {

    data class Entry(val name: String, val userIds: Set<String>)

    private val byUser: Map<String, Entry> by lazy {
        buildMap { entries.forEach { e -> e.userIds.forEach { put(it, e) } } }
    }

    fun nameOf(userId: String): String? = byUser[userId]?.name

    /**
     * The name for a person with these accounts. If accounts named separately
     * were linked automatically, every device picks the same one.
     */
    fun nameOf(userIds: Collection<String>): String? =
        userIds.filter { it in byUser }.minOrNull()?.let(::nameOf)

    /**
     * Names the person with these accounts; a blank [name] goes back to the
     * name from their network. Replaces every name any of the accounts had,
     * also for linked accounts this device hasn't loaded.
     */
    fun rename(userIds: Collection<String>, name: String?): ContactNames {
        if (userIds.isEmpty()) return this
        val (old, others) = entries.partition { e -> e.userIds.any { it in userIds } }
        val clean = clean(name) ?: return ContactNames(others.toSet())
        return ContactNames(others.toSet() + Entry(clean, old.flatMapTo(userIds.toSortedSet()) { it.userIds }))
    }

    /** [first] and [second] are now one person: the name of [first] wins if both have one. */
    fun merge(first: Collection<String>, second: Collection<String>): ContactNames {
        val name = nameOf(first) ?: nameOf(second) ?: return this
        return rename(first + second, name)
    }

    /** [userId] is split off: the name stays with the accounts that are still together. */
    fun unmerge(userId: String): ContactNames {
        val entry = byUser[userId] ?: return this
        // Named before it was linked, on its own: the name goes with it.
        if (entry.userIds.size == 1) return this
        return ContactNames(entries - entry + entry.copy(userIds = entry.userIds - userId))
    }

    fun encode(): String {
        val array = JSONArray()
        entries.sortedBy { it.userIds.min() }.forEach { e ->
            array.put(JSONObject().put("name", e.name).put("users", JSONArray(e.userIds.sorted())))
        }
        return JSONObject().put("version", 1).put("names", array).toString()
    }

    companion object {
        const val EVENT_TYPE = "app.nectar.contact_names"
        const val MAX_NAME_LENGTH = 100

        /** One line, trimmed and not endless; null if nothing is left. */
        fun clean(name: String?): String? =
            name?.replace(Regex("\\s+"), " ")?.trim()?.take(MAX_NAME_LENGTH)
                // Not half an emoji.
                ?.dropLastWhile(Char::isHighSurrogate)?.trim()?.ifEmpty { null }

        /** Corrupt or foreign content decodes to no names rather than crashing. */
        fun decode(json: String?): ContactNames {
            val array = try {
                json?.let { JSONObject(it).optJSONArray("names") }
            } catch (_: Exception) {
                null
            } ?: return ContactNames()
            val seen = HashSet<String>()
            val entries = LinkedHashSet<Entry>()
            for (i in 0 until array.length()) {
                val obj = array.optJSONObject(i) ?: continue
                val name = clean(obj.optString("name")) ?: continue
                val users = obj.optJSONArray("users") ?: continue
                val ids = (0 until users.length()).map { users.optString(it) }.filter { it.startsWith("@") && seen.add(it) }
                if (ids.isNotEmpty()) entries += Entry(name, ids.toSet())
            }
            return ContactNames(entries)
        }
    }
}

/**
 * Names written to account data but not yet echoed back into the local store
 * by sync. Unlike links, a name can be changed to anything and back, so this
 * remembers what was written instead of replaying changes: while the store
 * still holds something older than our last write, that write counts; once it
 * holds the write, or something another device wrote, the store does.
 */
internal class PendingNames {
    private val written = mutableListOf<ContactNames>()

    fun effective(stored: ContactNames): ContactNames {
        val last = written.lastOrNull() ?: return stored
        if (stored != last && stored in written) return last
        written.clear()
        return stored
    }

    /** [next] was written on top of [previous], which [effective] gave. */
    fun wrote(previous: ContactNames, next: ContactNames) {
        if (written.isEmpty()) written += previous
        written += next
    }
}

/**
 * The name the user gave [userId], straight from the local store: for
 * notifications, which can come before the contact list is built. Never holds
 * one up for long, nor fails it.
 */
internal suspend fun Client.customNameOf(userId: String): String? = try {
    withTimeoutOrNull(NAME_LOOKUP_MS) { ContactNames.decode(accountData(ContactNames.EVENT_TYPE)).nameOf(userId) }
} catch (e: CancellationException) {
    throw e
} catch (_: Exception) {
    null
}

private const val NAME_LOOKUP_MS = 1_000L

package app.nectar.core.matrix.profiles

import app.nectar.core.matrix.honeycomb.objects
import org.json.JSONArray
import org.json.JSONObject

/** A set of chats you look at together, such as "Work". */
data class Profile(
    val id: String,
    /** Blank until you name it: the account's own name does. */
    val name: String,
    /** Which of the app's profile colours it has. */
    val color: Int = 0,
) {
    companion object {
        /** What [color] picks from: name and RGB, dark enough for white letters. The order is stored, so only add at the end. */
        val COLORS: List<Pair<String, Long>> = listOf(
            "Amber" to 0xFF8A5100,
            "Blue" to 0xFF1F5FA8,
            "Green" to 0xFF2E6B3A,
            "Purple" to 0xFF6A4A9C,
            "Red" to 0xFFA63A3A,
            "Teal" to 0xFF00696D,
        )
    }
}

/**
 * The profiles of one Matrix account, and which of them show which chats.
 *
 * Chats are assigned by where they come from (see [ChatSources]), so new ones
 * land in the right place by themselves. A source that isn't in [shownIn] is
 * shared by every profile, including ones added later.
 *
 * Kept in the account's own data on its homeserver, so every device agrees.
 */
data class ProfileSet(
    /** Never empty. */
    val profiles: List<Profile> = listOf(DEFAULT),
    /** Source key to profile ids. Never an empty set. */
    val shownIn: Map<String, Set<String>> = emptyMap(),
) {
    fun find(profileId: String?): Profile? = profiles.firstOrNull { it.id == profileId }

    fun shows(profileId: String, source: String): Boolean = shownIn[source]?.contains(profileId) ?: true

    /** The profiles that show [source]. */
    fun profilesFor(source: String): List<Profile> = profiles.filter { shows(it.id, source) }

    /** True when [profileId] leaves out something. */
    fun hidesAnything(profileId: String): Boolean = shownIn.values.any { profileId !in it }

    fun add(profile: Profile): ProfileSet = if (find(profile.id) != null) this else copy(profiles = profiles + profile)

    fun edit(profileId: String, name: String, color: Int): ProfileSet =
        copy(profiles = profiles.map { if (it.id == profileId) it.copy(name = name.trim(), color = color) else it })

    /** What only [profileId] showed is shared by the others again: no chat may end up nowhere. */
    fun remove(profileId: String): ProfileSet {
        val left = profiles.filter { it.id != profileId }
        return if (left.isEmpty()) this else tidy(left, shownIn.mapValues { it.value - profileId })
    }

    /** Shows [source] in exactly [profileIds]; in all of them if none is left. */
    fun showOnlyIn(source: String, profileIds: Set<String>): ProfileSet = tidy(profiles, shownIn + (source to profileIds))

    /** Turns [source] on or off in one profile. The last one that shows it can't let go of it. */
    fun setShown(source: String, profileId: String, shown: Boolean): ProfileSet {
        val now = profilesFor(source).mapTo(LinkedHashSet()) { it.id }
        val next = if (shown) now + profileId else now - profileId
        return if (next.isEmpty()) this else showOnlyIn(source, next)
    }

    fun encode(): String = JSONObject()
        .put("version", VERSION)
        .put(
            "profiles",
            JSONArray(profiles.map { JSONObject().put("id", it.id).put("name", it.name).put("color", it.color) }),
        )
        .put("sources", JSONObject().also { o -> shownIn.forEach { (key, ids) -> o.put(key, JSONArray(ids)) } })
        .toString()

    companion object {
        const val EVENT_TYPE = "app.nectar.profiles"
        private const val VERSION = 1

        /** The one every account starts with. */
        val DEFAULT = Profile("main", "")

        /** Null or unreadable data is an account that never had more than one profile. */
        fun decode(json: String?): ProfileSet {
            val o = json?.let { runCatching { JSONObject(it) }.getOrNull() } ?: return ProfileSet()
            val profiles = o.optJSONArray("profiles").objects()
                .map { Profile(it.optString("id"), it.optString("name"), it.optInt("color")) }
                .filter { it.id.isNotEmpty() }
                .distinctBy { it.id }
                .ifEmpty { listOf(DEFAULT) }
            val sources = o.optJSONObject("sources") ?: JSONObject()
            return tidy(profiles, sources.keys().asSequence().associateWith { sources.optJSONArray(it).strings().toSet() })
        }

        private fun tidy(profiles: List<Profile>, shownIn: Map<String, Set<String>>): ProfileSet {
            val ids = profiles.mapTo(HashSet()) { it.id }
            val kept = shownIn.mapValues { (_, shown) -> shown.filterTo(LinkedHashSet()) { it in ids } }
                .filterValues { it.isNotEmpty() && it.size < ids.size }
            return ProfileSet(profiles, kept)
        }
    }
}

internal fun JSONArray?.strings(): List<String> =
    if (this == null) emptyList() else (0 until length()).map { optString(it) }.filter { it.isNotEmpty() }

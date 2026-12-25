package app.nectar.core.matrix.contacts

/**
 * One account a person has on one network: a bridge ghost or a native
 * Matrix user, plus the DM rooms you share with it.
 */
data class Identity(
    val userId: String,
    val network: Network,
    val displayName: String?,
    val avatarUrl: String?,
    /** Strong identifiers (`tel:`, `mailto:`) learnt from the bridge. */
    val identifiers: Set<String> = emptySet(),
    /** DM rooms with this identity, most recently active first. */
    val roomIds: List<String> = emptyList(),
)

/** A human: one or more [Identity]s merged together. */
data class Person(
    /** Stable while membership is unchanged: the smallest member user id. */
    val key: String,
    /** What to show: the name you gave them ([customName]), else [networkName]. */
    val name: String,
    val avatarUrl: String?,
    val identities: List<Identity>,
    /** Only you see this one, so never look someone up in another app by it. */
    val customName: String? = null,
    /** What they're called on their networks. */
    val networkName: String = name,
) {
    val userIds: Set<String> get() = identities.mapTo(LinkedHashSet()) { it.userId }
    val networks: List<Network> get() = identities.map { it.network }.distinct()
    val roomIds: List<String> get() = identities.flatMap { it.roomIds }
}

/** Two people Nectar thinks might be the same human. The user confirms or dismisses. */
data class MergeSuggestion(
    val first: Person,
    val second: Person,
    val reason: Reason,
) {
    enum class Reason { SameName, PhoneNumberName }

    /** Identifies the suggestion independent of order. */
    val id: String get() = listOf(first.key, second.key).sorted().joinToString("|")
}

data class ContactsState(
    val people: List<Person> = emptyList(),
    val suggestions: List<MergeSuggestion> = emptyList(),
    /** False until the merge decisions have been read from account data. */
    val loaded: Boolean = false,
) {
    private val byUser: Map<String, Person> by lazy {
        buildMap { people.forEach { p -> p.identities.forEach { put(it.userId, p) } } }
    }
    private val byRoom: Map<String, Person> by lazy {
        buildMap { people.forEach { p -> p.roomIds.forEach { put(it, p) } } }
    }

    fun personForUser(userId: String): Person? = byUser[userId]
    fun personForRoom(roomId: String): Person? = byRoom[roomId]
    fun person(key: String): Person? = people.firstOrNull { it.key == key }
}

/**
 * What the user decided by hand. Synced between their devices as the global
 * account data event [EVENT_TYPE], so it lives on their own homeserver.
 *
 * Pairs are stored sorted so (a, b) and (b, a) are the same pair.
 */
data class MergeDecisions(
    /** "These two are the same person", made by a manual merge. */
    val links: Set<Pair<String, String>> = emptySet(),
    /** "These two are different people": an unmerge or a dismissed suggestion. Beats any automatic match. */
    val separations: Set<Pair<String, String>> = emptySet(),
) {
    fun isSeparated(a: String, b: String) = pair(a, b) in separations

    /** True if anyone in [first] was marked as a different person from anyone in [second]. */
    fun anySeparated(first: Collection<String>, second: Collection<String>): Boolean =
        separations.isNotEmpty() && first.any { x -> second.any { y -> isSeparated(x, y) } }

    /**
     * Merges everything in [first] with everything in [second]. Every member
     * gets a manual link, so the merge holds even when the automatic match
     * that grouped some of them isn't known yet (e.g. right after a restart).
     */
    fun merge(first: Collection<String>, second: Collection<String>): MergeDecisions {
        val all = (first + second).distinct()
        if (first.isEmpty() || second.isEmpty()) return this
        val anchor = all.min()
        val spanning = all.filter { it != anchor }.map { pair(anchor, it) }
        val cross = first.flatMap { x -> second.map { y -> pair(x, y) } }.toSet()
        return copy(links = links + spanning, separations = separations - cross)
    }

    /** Splits [userId] off from the rest of [group], keeping the others together. */
    fun unmerge(userId: String, group: Collection<String>): MergeDecisions {
        val others = group.filter { it != userId }
        if (others.isEmpty()) return this
        val cut = others.map { pair(userId, it) }.toSet()
        // Links that went through userId might have been what held the rest
        // together, so re-link the remainder directly.
        val anchor = others.min()
        val keep = others.filter { it != anchor }.map { pair(anchor, it) }
        return MergeDecisions(
            links = (links - cut) + keep,
            separations = separations + cut,
        )
    }

    /** Records that [first] and [second] are different people. */
    fun separate(first: Collection<String>, second: Collection<String>): MergeDecisions {
        val cross = first.flatMap { x -> second.map { y -> pair(x, y) } }.toSet()
        return copy(links = links - cross, separations = separations + cross)
    }

    companion object {
        const val EVENT_TYPE = "app.nectar.contacts"

        fun pair(a: String, b: String): Pair<String, String> = if (a <= b) a to b else b to a
    }
}

/**
 * Decision changes written to account data but not yet echoed back into the
 * local store by sync. Changes are idempotent, so replaying them on a store
 * copy that already has them changes nothing, which is how we know to drop them.
 */
internal class PendingDecisions {
    private val changes = mutableListOf<(MergeDecisions) -> MergeDecisions>()

    fun add(change: (MergeDecisions) -> MergeDecisions) {
        changes += change
    }

    /** [stored] with pending changes replayed on top. */
    fun effective(stored: MergeDecisions): MergeDecisions {
        val result = changes.fold(stored) { acc, change -> change(acc) }
        if (result == stored) changes.clear()
        return result
    }

    val isEmpty: Boolean get() = changes.isEmpty()
}

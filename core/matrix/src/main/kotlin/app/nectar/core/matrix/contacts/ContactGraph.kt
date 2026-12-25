package app.nectar.core.matrix.contacts

/**
 * Turns identities plus the user's [MergeDecisions] into people and merge
 * suggestions. Pure, so it's unit-tested without the SDK.
 *
 * Rules, strongest first:
 * 1. A separation ("not the same person") is never overridden automatically.
 * 2. Manual links merge.
 * 3. Identities sharing a strong identifier (same phone number or email)
 *    merge automatically.
 * 4. Same display name on different networks, or a display name that is the
 *    other side's phone number, is only *suggested*.
 */
object ContactGraph {

    /** Name groups bigger than this ("Mum", "John") are too ambiguous to suggest. */
    private const val MAX_SAME_NAME_GROUP = 4

    fun build(identities: Collection<Identity>, decisions: MergeDecisions, names: ContactNames = ContactNames()): ContactsState {
        val byId = LinkedHashMap<String, Identity>()
        identities.forEach { identity ->
            // The same user can arrive from several rooms: keep one, merged.
            byId.merge(identity.userId, identity) { old, new ->
                old.copy(
                    displayName = old.displayName ?: new.displayName,
                    avatarUrl = old.avatarUrl ?: new.avatarUrl,
                    identifiers = old.identifiers + new.identifiers,
                    roomIds = (old.roomIds + new.roomIds).distinct(),
                    network = if (old.network == Network.Unknown) new.network else old.network,
                )
            }
        }
        // Never join two groups that hold a separated pair, even transitively
        // (A and B unmerged, then C turns up with the same phone as both).
        val sets = UnionFind(byId.keys) { left, right -> !decisions.anySeparated(left, right) }

        decisions.links.forEach { (a, b) ->
            if (a in byId && b in byId) sets.union(a, b)
        }

        val byIdentifier = HashMap<String, MutableList<String>>()
        byId.values.forEach { identity ->
            identity.identifiers.forEach { byIdentifier.getOrPut(it) { mutableListOf() } += identity.userId }
        }
        byIdentifier.values.forEach { ids ->
            for (i in ids.indices) for (j in i + 1 until ids.size) {
                sets.union(ids[i], ids[j])
            }
        }

        val people = sets.groups()
            .map { ids -> person(ids.map { byId.getValue(it) }, names.nameOf(ids)) }
            .sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.name })

        return ContactsState(
            people = people,
            suggestions = suggestions(people, decisions),
            loaded = true,
        )
    }

    private fun person(members: List<Identity>, customName: String?): Person {
        val ordered = members.sortedWith(compareBy({ it.network.ordinal }, { it.userId }))
        val name = ordered.firstNotNullOfOrNull { it.displayName?.takeIf { n -> Identifiers.phone(n) == null && n.isNotBlank() } }
            ?: ordered.firstNotNullOfOrNull { it.displayName?.takeIf(String::isNotBlank) }
            ?: splitUserId(ordered.first().userId)?.first
            ?: ordered.first().userId
        return Person(
            key = members.minOf { it.userId },
            name = customName ?: name,
            avatarUrl = ordered.firstNotNullOfOrNull { it.avatarUrl },
            identities = ordered,
            customName = customName,
            networkName = name,
        )
    }

    private fun suggestions(people: List<Person>, decisions: MergeDecisions): List<MergeSuggestion> {
        val out = LinkedHashMap<String, MergeSuggestion>()
        fun suggest(p: Person, q: Person, reason: MergeSuggestion.Reason) {
            if (p.key == q.key) return
            // Dismissed once means dismissed, even after either side grows.
            if (decisions.anySeparated(p.userIds, q.userIds)) return
            val s = if (p.key < q.key) MergeSuggestion(p, q, reason) else MergeSuggestion(q, p, reason)
            out.putIfAbsent(s.id, s)
        }

        // A display name that is a phone number another person is known by.
        val byPhone = HashMap<String, Person>()
        people.forEach { p -> p.identities.forEach { i -> i.identifiers.forEach { byPhone[it] = p } } }
        people.forEach { p ->
            p.identities.forEach { a ->
                val phone = a.displayName?.let { Identifiers.phone(it) } ?: return@forEach
                val q = byPhone[phone] ?: return@forEach
                val b = q.identities.firstOrNull { phone in it.identifiers } ?: return@forEach
                if (!decisions.isSeparated(a.userId, b.userId)) suggest(p, q, MergeSuggestion.Reason.PhoneNumberName)
            }
        }

        // The same name on different networks.
        val byName = HashMap<String, MutableList<Pair<Person, Identity>>>()
        people.forEach { p ->
            p.identities.forEach { i ->
                Identifiers.name(i.displayName)?.let { byName.getOrPut(it) { mutableListOf() } += p to i }
            }
        }
        byName.values.forEach { entries ->
            val distinctPeople = entries.map { it.first.key }.distinct()
            if (distinctPeople.size < 2 || distinctPeople.size > MAX_SAME_NAME_GROUP) return@forEach
            for (x in entries.indices) for (y in x + 1 until entries.size) {
                val (p, a) = entries[x]
                val (q, b) = entries[y]
                // Same network (including two Matrix accounts) is never
                // suggested; merging them by hand still works.
                if (p.key == q.key || a.network == b.network) continue
                // Someone with two accounts on the same network is rarer than
                // two different people sharing a name.
                if (p.networks.any { it in q.networks && it != Network.Unknown }) continue
                if (decisions.isSeparated(a.userId, b.userId)) continue
                suggest(p, q, MergeSuggestion.Reason.SameName)
            }
        }
        return out.values.toList()
    }

    private class UnionFind(
        ids: Collection<String>,
        private val canJoin: (Collection<String>, Collection<String>) -> Boolean,
    ) {
        private val parent = ids.associateWithTo(LinkedHashMap()) { it }
        private val members = ids.associateWithTo(HashMap()) { mutableListOf(it) }

        fun find(x: String): String {
            var root = x
            while (parent.getValue(root) != root) root = parent.getValue(root)
            var node = x
            while (node != root) {
                val next = parent.getValue(node)
                parent[node] = root
                node = next
            }
            return root
        }

        fun union(a: String, b: String) {
            val ra = find(a)
            val rb = find(b)
            if (ra == rb) return
            val left = members.getValue(ra)
            val right = members.getValue(rb)
            if (!canJoin(left, right)) return
            val root = minOf(ra, rb)
            val child = maxOf(ra, rb)
            parent[child] = root
            members.getValue(root).addAll(members.remove(child)!!)
        }

        fun groups(): Collection<List<String>> = parent.keys.groupBy(::find).values
    }
}

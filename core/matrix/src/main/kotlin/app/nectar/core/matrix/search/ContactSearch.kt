package app.nectar.core.matrix.search

import app.nectar.core.matrix.contacts.ContactsState
import app.nectar.core.matrix.contacts.Person
import app.nectar.core.matrix.contacts.splitUserId
import java.text.Normalizer

/** Finds people by any of their names, phone numbers, email addresses or Matrix ids. */
object ContactSearch {

    fun matches(person: Person, query: String): Boolean {
        val q = query.trim()
        if (q.isEmpty()) return true
        val names = (listOf(person.name, person.networkName) + person.identities.mapNotNull { it.displayName }).map(::fold)
        if (names.any { fold(q) in it }) return true
        // Words in any order, each from its start: "lee sam" finds "Sam Lee".
        val wanted = SearchQuery.words(fold(q))
        val nameWords = names.flatMap(SearchQuery::words)
        if (wanted.isNotEmpty() && wanted.all { w -> nameWords.any { it.startsWith(w) } }) return true

        val number = phoneDigits(q)
        return person.identities.any { identity ->
            val localpart = splitUserId(identity.userId)?.first.orEmpty()
            // One or two digits are in nearly every bridged id.
            (q.length > 2 || q.any { it.isLetter() }) && localpart.contains(q, ignoreCase = true) || identity.userId.equals(q, ignoreCase = true) ||
                identity.identifiers.any { id ->
                    when {
                        id.startsWith("tel:") -> number != null && number in id
                        id.startsWith("mailto:") -> id.removePrefix("mailto:").contains(q, ignoreCase = true)
                        else -> false
                    }
                }
        }
    }

    /**
     * People matching [query] who have a chat but aren't among [shownRoomIds]
     * (chats already found by their room name), by name.
     */
    fun others(contacts: ContactsState, query: String, shownRoomIds: Set<String>): List<Person> =
        if (query.isBlank()) emptyList() else contacts.people
            .filter { p -> p.roomIds.isNotEmpty() && p.roomIds.none { it in shownRoomIds } && matches(p, query) }
            .sortedBy { fold(it.name) }

    /** Digits to look for inside `tel:+61412345678`; a leading trunk 0 ("0412…") isn't stored there. */
    private fun phoneDigits(query: String): String? {
        if (query.any { !it.isDigit() && it !in "+-() ." }) return null
        return query.filter { it.isDigit() }.trimStart('0').takeIf { it.length >= 3 }
    }

    private fun fold(text: String): String = Normalizer.normalize(text, Normalizer.Form.NFD)
        .filter { Character.getType(it) != Character.NON_SPACING_MARK.toInt() }
        .lowercase()
}

package app.nectar.core.matrix.contacts

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ContactGraphTest {

    private val waAlex = Identity(
        "@whatsapp_61400123456:hs", Network.WhatsApp, "Alex Chen", null,
        setOf("tel:+61400123456"), listOf("!wa:hs"),
    )
    private val sigAlex = Identity(
        "@signal_8d3c:hs", Network.Signal, "Alex", null,
        setOf("tel:+61400123456"), listOf("!sig:hs"),
    )
    private val tgAlex = Identity("@telegram_99:hs", Network.Telegram, "Alex Chen", null, emptySet(), listOf("!tg:hs"))
    private val mxAlex = Identity("@alex:matrix.org", Network.Matrix, "alex chen", null, emptySet(), listOf("!mx:hs"))
    private val waSam = Identity(
        "@whatsapp_61400999888:hs", Network.WhatsApp, "Sam", null,
        setOf("tel:+61400999888"), listOf("!sam:hs"),
    )

    @Test fun `shared phone numbers merge automatically`() {
        val state = ContactGraph.build(listOf(waAlex, sigAlex, waSam), MergeDecisions())
        assertEquals(2, state.people.size)
        val alex = state.personForRoom("!sig:hs")!!
        assertEquals(setOf(waAlex.userId, sigAlex.userId), alex.userIds)
        assertEquals(alex, state.personForRoom("!wa:hs"))
        // Name comes from the first network in priority order with a real name.
        assertEquals("Alex Chen", alex.name)
    }

    @Test fun `same name on another network is only a suggestion`() {
        val state = ContactGraph.build(listOf(waAlex, sigAlex, tgAlex), MergeDecisions())
        assertEquals(2, state.people.size)
        val suggestion = state.suggestions.single()
        assertEquals(MergeSuggestion.Reason.SameName, suggestion.reason)
        assertEquals(
            setOf(setOf(waAlex.userId, sigAlex.userId), setOf(tgAlex.userId)),
            setOf(suggestion.first.userIds, suggestion.second.userIds),
        )
    }

    @Test fun `accepting a suggestion merges and clears it`() {
        val before = ContactGraph.build(listOf(waAlex, tgAlex, mxAlex), MergeDecisions())
        assertEquals(3, before.people.size)
        val s = before.suggestions.first { tgAlex.userId in it.first.userIds + it.second.userIds && mxAlex.userId in it.first.userIds + it.second.userIds }
        val decisions = MergeDecisions().merge(s.first.userIds, s.second.userIds)
        val after = ContactGraph.build(listOf(waAlex, tgAlex, mxAlex), decisions)
        assertEquals(2, after.people.size)
        assertEquals(after.personForUser(tgAlex.userId), after.personForUser(mxAlex.userId))
    }

    @Test fun `dismissing a suggestion keeps them apart`() {
        val before = ContactGraph.build(listOf(waAlex, tgAlex), MergeDecisions())
        val s = before.suggestions.single()
        val after = ContactGraph.build(listOf(waAlex, tgAlex), MergeDecisions().separate(s.first.userIds, s.second.userIds))
        assertEquals(2, after.people.size)
        assertTrue(after.suggestions.isEmpty())
    }

    @Test fun `unmerge beats an automatic phone match`() {
        val merged = ContactGraph.build(listOf(waAlex, sigAlex), MergeDecisions())
        val alex = merged.people.single()
        val decisions = MergeDecisions().unmerge(sigAlex.userId, alex.userIds)
        val after = ContactGraph.build(listOf(waAlex, sigAlex), decisions)
        assertEquals(2, after.people.size)
        // And they aren't immediately suggested again.
        assertTrue(after.suggestions.isEmpty())
    }

    @Test fun `unmerging the middle of a manual chain keeps the rest together`() {
        val ids = listOf(waSam, tgAlex, mxAlex)
        val decisions = MergeDecisions()
            .merge(setOf(waSam.userId), setOf(tgAlex.userId))
            .merge(setOf(tgAlex.userId), setOf(mxAlex.userId))
        val merged = ContactGraph.build(ids, decisions)
        assertEquals(1, merged.people.size)
        val split = decisions.unmerge(tgAlex.userId, merged.people.single().userIds)
        val after = ContactGraph.build(ids, split)
        assertEquals(2, after.people.size)
        assertEquals(after.personForUser(waSam.userId), after.personForUser(mxAlex.userId))
    }

    @Test fun `merging again after an unmerge works`() {
        val split = MergeDecisions().unmerge(sigAlex.userId, setOf(waAlex.userId, sigAlex.userId))
        val again = split.merge(setOf(sigAlex.userId), setOf(waAlex.userId))
        assertEquals(1, ContactGraph.build(listOf(waAlex, sigAlex), again).people.size)
    }

    @Test fun `phone number display name suggests the owner of that number`() {
        val gm = Identity("@gmessages_1:hs", Network.GoogleMessages, "+61 400 999 888", null, emptySet(), listOf("!gm:hs"))
        val state = ContactGraph.build(listOf(waSam, gm), MergeDecisions())
        assertEquals(MergeSuggestion.Reason.PhoneNumberName, state.suggestions.single().reason)
        // A person named after a phone number gets their real name from the other side once merged.
        val merged = ContactGraph.build(
            listOf(waSam, gm),
            MergeDecisions().merge(setOf(waSam.userId), setOf(gm.userId)),
        )
        assertEquals("Sam", merged.people.single().name)
    }

    @Test fun `no same-name suggestion within one network or for crowded names`() {
        val wa2 = waAlex.copy(userId = "@whatsapp_61400000001:hs", identifiers = setOf("tel:+61400000001"), roomIds = listOf("!wa2:hs"))
        assertTrue(ContactGraph.build(listOf(waAlex, wa2), MergeDecisions()).suggestions.isEmpty())

        val mums = Network.entries.filter { it != Network.Unknown }.take(6).mapIndexed { i, n ->
            Identity("@u$i:hs", n, "Mum", null, emptySet(), listOf("!r$i:hs"))
        }
        assertTrue(ContactGraph.build(mums, MergeDecisions()).suggestions.isEmpty())
    }

    @Test fun `links to identities not loaded yet are ignored`() {
        val decisions = MergeDecisions().merge(setOf(waSam.userId), setOf("@gone:hs"))
        assertEquals(1, ContactGraph.build(listOf(waSam), decisions).people.size)
    }

    @Test fun `the same user from two rooms is one identity`() {
        val dup = waSam.copy(roomIds = listOf("!sam2:hs"), displayName = null)
        val person = ContactGraph.build(listOf(waSam, dup), MergeDecisions()).people.single()
        assertEquals(listOf("!sam:hs", "!sam2:hs"), person.roomIds)
        assertEquals("Sam", person.name)
    }
}

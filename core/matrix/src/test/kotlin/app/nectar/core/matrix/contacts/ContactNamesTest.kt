package app.nectar.core.matrix.contacts

import app.nectar.core.matrix.push.PushNotification
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ContactNamesTest {

    private val a = "@whatsapp_1:hs"
    private val b = "@signal_1:hs"
    private val c = "@telegram_1:hs"

    private fun identity(id: String, network: Network, name: String) =
        Identity(id, network, name, null, setOf("tel:+61400000001"), listOf("!$id"))

    @Test fun `a merged person shows your name and keeps their network's`() {
        val ids = listOf(identity(a, Network.WhatsApp, "Alex Chen"), identity(b, Network.Signal, "Alex"))
        val person = ContactGraph.build(ids, MergeDecisions(), ContactNames().rename(setOf(a, b), " Work\n Alex ")).people.single()
        assertEquals("Work Alex", person.name)
        assertEquals("Work Alex", person.customName)
        assertEquals("Alex Chen", person.networkName)
        val plain = ContactGraph.build(ids, MergeDecisions()).people.single()
        assertEquals("Alex Chen", plain.name)
        assertNull(plain.customName)
    }

    @Test fun `your names don't cause link suggestions`() {
        val ids = listOf(
            Identity(a, Network.WhatsApp, "Alex", null, emptySet(), listOf("!a")),
            Identity(b, Network.Signal, "Sam", null, emptySet(), listOf("!b")),
        )
        val names = ContactNames().rename(setOf(a), "Mate").rename(setOf(b), "Mate")
        assertEquals(emptyList<MergeSuggestion>(), ContactGraph.build(ids, MergeDecisions(), names).suggestions)
    }

    @Test fun `renaming replaces the name on accounts that aren't loaded too`() {
        val names = ContactNames().rename(setOf(a, b, c), "Old").rename(setOf(b), "New")
        assertEquals("New", names.nameOf(a))
        assertEquals("New", names.nameOf(c))
        assertEquals(ContactNames(), names.rename(setOf(c), "  "))
        assertEquals(ContactNames(), names.rename(setOf(c), null))
    }

    @Test fun `linking keeps a name, the first one if both have one`() {
        assertEquals("B", ContactNames().rename(setOf(b), "B").merge(setOf(a), setOf(b)).nameOf(a))
        val both = ContactNames().rename(setOf(b), "B").rename(setOf(a), "A")
        assertEquals("B", both.merge(setOf(b), setOf(a)).nameOf(a))
        assertEquals(1, both.merge(setOf(b), setOf(a)).entries.size)
        assertEquals(ContactNames(), ContactNames().merge(setOf(a), setOf(b)))
    }

    @Test fun `unlinking leaves the name with the rest`() {
        val names = ContactNames().rename(setOf(a, b, c), "Alex").unmerge(a)
        assertNull(names.nameOf(a))
        assertEquals("Alex", names.nameOf(setOf(b, c)))
        val alone = ContactNames().rename(setOf(a), "Alex")
        assertEquals(alone, alone.unmerge(a))
    }

    @Test fun `round trips, and bad content is no names`() {
        val names = ContactNames().rename(setOf(a, b), "Mum \"❤️\"").rename(setOf(c), "Boss")
        assertEquals(names, ContactNames.decode(names.encode()))
        listOf(null, "", "nope", "{}", """{"names":{}}""", """{"names":[1,{"name":" ","users":["@a:hs"]},{"name":"x","users":["y"]}]}""")
            .forEach { assertEquals(ContactNames(), ContactNames.decode(it)) }
    }

    @Test fun `a written name holds until sync echoes it, then other devices' count`() {
        val old = ContactNames().rename(setOf(a), "Old")
        val one = old.rename(setOf(a), "One")
        val two = old.rename(setOf(a), "Two")
        val other = old.rename(setOf(a), "From the PC")
        val pending = PendingNames()
        pending.wrote(old, one)
        pending.wrote(one, two)
        assertEquals(two, pending.effective(old))
        assertEquals(two, pending.effective(one))
        assertEquals(two, pending.effective(two))
        assertEquals(other, pending.effective(other))
        // Settled: even an earlier value is now someone's choice.
        assertEquals(old, pending.effective(old))
    }

    @Test fun `notifications use your name, for a chat named after them too`() {
        val message = PushNotification.Message(
            roomId = "!r", eventId = "\$e", roomName = "Alex Chen", roomAvatarUrl = null, isDirect = false,
            senderId = a, senderName = "Alex Chen", senderAvatarUrl = null, body = "hi",
            timestampMillis = 0, isNoisy = true, mentionsMe = false,
        )
        assertEquals("Mate" to "Mate", message.withSenderNamed("Mate").let { it.senderName to it.roomName })
        assertEquals("Family", message.copy(roomName = "Family").withSenderNamed("Mate").roomName)
    }
}

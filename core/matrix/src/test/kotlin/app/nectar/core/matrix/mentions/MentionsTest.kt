package app.nectar.core.matrix.mentions

import app.nectar.core.matrix.contacts.Network
import app.nectar.core.matrix.scheduling.MessageScheduler
import app.nectar.core.matrix.timeline.MessageBody
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MentionsTest {
    private val ana = MentionCandidate("@ana:x.au", "Ana Li", null)
    private val bob = MentionCandidate("@whatsapp_61400000000:x.au", "Bob [work]", null)
    private val otherAna = MentionCandidate("@ana2:x.au", "Ana Li", null)

    private fun query(marked: String): MentionQuery? = MentionQuery.at(marked.replace("|", ""), marked.indexOf('|'))

    private fun MentionDraft.type(marked: String) = sync(marked.replace("|", ""), marked.indexOf('|'))

    private fun MentionDraft.pick(person: MentionCandidate, cursor: Int = current.text.length) =
        pick(MentionQuery.at(current.text, cursor)!!, person)

    @Test
    fun `finds the mention being typed`() {
        assertEquals(MentionQuery(3, 6, "an"), query("hi @an|"))
        assertEquals(MentionQuery(0, 1, ""), query("@|"))
        assertEquals(MentionQuery(0, 6, "ana l"), query("@ana l|"))
        assertEquals("a", query("@a|na")?.name)
        assertNull(query("me@example|"))
        assertNull(query("@ana |"))
        assertNull(query("@ |"))
        assertNull(query("@ana\nhi|"))
        assertNull(query("|@ana"))
    }

    @Test
    fun `best matches first, accents ignored`() {
        val zoe = MentionCandidate("@z:x.au", "Zoë Bobson", null)
        val all = listOf(ana, zoe, bob)
        fun find(name: String) = MentionQuery(0, 0, name).matches(all)
        assertEquals(all, find(""))
        assertEquals(listOf(bob, zoe), find("bob"))
        assertEquals(listOf(zoe), find("zoe b"))
        assertEquals(listOf(bob), find("614"))
        val everyone = MentionCandidate(EVERYONE, "Everyone", null)
        for (name in listOf("every", "room")) assertEquals(listOf(everyone), MentionQuery(0, 0, name).matches(all + everyone))
        // Every bridged contact's id has this; it's nobody's name.
        assertEquals(emptyList<MentionCandidate>(), find("whatsapp"))
    }

    @Test
    fun `picking replaces what was typed and later typing moves it`() {
        val draft = MentionDraft()
        draft.type("hi @an|")
        assertEquals(11, draft.pick(ana))
        assertEquals(MentionText("hi @Ana Li ", listOf(MentionSpan(3, 10, ana.userId))), draft.current)
        draft.type("oh| hi @Ana Li ")
        draft.type("oh hi @Ana Li there|")
        assertEquals(listOf(MentionSpan(6, 13, ana.userId)), draft.current.mentions)
        draft.type("oh hi @Ana L| there")
        assertEquals(emptyList<MentionSpan>(), draft.current.mentions)
    }

    @Test
    fun `picking before a space doesn't add another`() {
        val draft = MentionDraft()
        draft.type("@an| hi")
        assertEquals(8, draft.pick(ana, cursor = 3))
        assertEquals("@Ana Li hi", draft.current.text)
    }

    @Test
    fun `deleting one of two people with the same name keeps the other`() {
        val draft = MentionDraft()
        draft.type("@a|")
        draft.pick(ana)
        draft.type("@Ana Li @a|")
        draft.pick(otherAna)
        val both = draft.current
        draft.type("|@Ana Li ")
        assertEquals(listOf(otherAna.userId), draft.current.userIds)
        draft.load(both)
        draft.type("@Ana Li |")
        assertEquals(listOf(ana.userId), draft.current.userIds)
    }

    @Test
    fun `trimming moves mentions`() {
        val message = MentionText("  @Ana Li \n", listOf(MentionSpan(2, 9, ana.userId))).trimmed()
        assertEquals(MentionText("@Ana Li", listOf(MentionSpan(0, 7, ana.userId))), message)
        assertEquals(MentionText(""), MentionText("  ").trimmed())
    }

    @Test
    fun `markdown links people, and reads back as their names`() {
        val draft = MentionDraft()
        draft.type("**yo** @bob|")
        draft.pick(bob)
        val markdown = draft.current.markdown()
        assertEquals("""**yo** [@Bob \[work\]](https://matrix.to/#/@whatsapp_61400000000:x.au) """, markdown)
        assertEquals("**yo** @Bob [work] ", Mentions.readable(markdown))
        assertEquals("[site](https://example.com)", Mentions.readable("[site](https://example.com)"))
        // What Element X sends.
        assertEquals("@a:x hi", Mentions.readable("[@a:x](https://matrix.to/#/@a:x) hi"))
    }

    @Test
    fun `html is literal`() {
        val message = MentionText("<b> @Ana Li\n*", listOf(MentionSpan(4, 11, ana.userId)))
        assertEquals("""&lt;b&gt; <a href="https://matrix.to/#/@ana:x.au">@Ana Li</a><br/>*""", message.html())
        assertNull(MentionText("a < b").html())
        assertNull(MentionText("@room", listOf(MentionSpan(0, 5, EVERYONE))).html())
    }

    @Test
    fun `links carry any user id`() {
        for (id in listOf("@a:x", "@a+b/c=d:x.au", "@é:x", "@a%b:x:8448")) assertEquals(id, Mentions.userIn(Mentions.linkTo(id)))
        assertEquals("@a:x", Mentions.userIn("https://matrix.to/#/%40a%3Ax?via=x"))
        assertNull(Mentions.userIn("https://matrix.to/#/!room:x"))
        assertNull(Mentions.userIn("https://example.com/@a:x"))
    }

    @Test
    fun `finds people in a message`() {
        val body = MessageBody.Text(
            "Bob & Co, ask Bob",
            html = """<mx-reply><a href="https://matrix.to/#/@q:x">Bob</a></mx-reply><a href="https://matrix.to/#/@co:x">Bob &amp; Co</a>, ask <a class="p" href='https://matrix.to/#/@bob:x'><b>Bob</b></a>""",
        )
        assertEquals(listOf(MentionSpan(0, 8, "@co:x"), MentionSpan(14, 17, "@bob:x")), Mentions.inMessage(body))
        assertEquals(emptyList<MentionSpan>(), Mentions.inMessage(MessageBody.Text("Bob")))
    }

    @Test
    fun `scheduled messages say who to notify`() {
        val plain = JSONObject(MessageScheduler.textContent(MentionText("hi")))
        assertEquals(setOf("msgtype", "body"), plain.keys().asSequence().toSet())
        val both = MentionText("@Ana Li @room", listOf(MentionSpan(0, 7, ana.userId), MentionSpan(8, 13, EVERYONE)))
        val content = JSONObject(MessageScheduler.textContent(both))
        assertEquals("@Ana Li @room", content.getString("body"))
        assertTrue(content.getString("formatted_body").endsWith("</a> @room"))
        val who = content.getJSONObject("m.mentions")
        assertEquals("[\"${ana.userId}\"]", who.getJSONArray("user_ids").toString())
        assertTrue(who.getBoolean("room"))
        val everyone = JSONObject(MessageScheduler.textContent(MentionText("@room", listOf(MentionSpan(0, 5, EVERYONE)))))
        assertFalse(everyone.has("formatted_body"))
    }

    @Test
    fun `knows when a message mentions you`() {
        assertTrue(Mentions.include(listOf(bob.userId, ana.userId), room = false, userId = ana.userId))
        assertTrue(Mentions.include(emptyList(), room = true, userId = ana.userId))
        assertFalse(Mentions.include(listOf(bob.userId), room = false, userId = ana.userId))
    }

    @Test
    fun `everyone is only offered where the bridge passes it on`() {
        assertTrue(Mentions.canReachEveryone(null))
        assertTrue(Mentions.canReachEveryone(Network.WhatsApp))
        assertFalse(Mentions.canReachEveryone(Network.Signal))
        assertFalse(Mentions.canReachEveryone(Network.Messenger))
        // The bridge knows better, either way.
        assertTrue(Mentions.canReachEveryone(Network.Messenger, advertised = true))
        assertFalse(Mentions.canReachEveryone(Network.WhatsApp, advertised = false))
        assertTrue(Mentions.canReachEveryone(null, advertised = false))
    }
}

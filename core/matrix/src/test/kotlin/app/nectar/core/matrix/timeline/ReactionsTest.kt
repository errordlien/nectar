package app.nectar.core.matrix.timeline

import app.nectar.core.matrix.contacts.BridgeLookup
import org.json.JSONArray
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ReactionsTest {
    private fun rules(vararg contents: String) = BridgeLookup.parseReactionRules(
        JSONArray(contents.joinToString(",", """[{"type":"m.room.name","content":{"name":"x"}},""", "]") { """{"type":"com.beeper.room_features","state_key":"x","content":$it}""" }),
    )

    @Test
    fun `reads which reactions a bridge passes on`() {
        assertNull(BridgeLookup.parseReactionRules(JSONArray("[]")))
        assertNull("bridge state that was removed", rules("{}"))
        assertEquals(ReactionRules.ANY, rules("""{"reaction":2,"reaction_count":1}"""))
        assertFalse(rules("""{"reply":2}""")!!.passedOn)
        assertFalse(rules("""{"reaction":-2}""")!!.passedOn)

        val some = rules("""{"reaction":2,"allowed_reactions":["👍","❤"]}""")!!
        assertTrue(some.passedOn)
        assertTrue("with or without the colour mark", some.allows("❤️") && some.allows("❤"))
        assertFalse(some.allows("🎉"))

        assertTrue("another of your accounts takes any", rules("""{"reaction":2,"allowed_reactions":["👍"]}""", """{"reaction":2}""")!!.allows("🎉"))
    }

    @Test
    fun `every emoji in the list is there once, and the quick ones are in it`() {
        val all = EmojiCatalog.groups.flatMap { it.emoji }
        assertEquals(9, EmojiCatalog.groups.size)
        assertTrue(all.size > 1800)
        assertEquals(all.size, all.map { it.text }.distinct().size)
        for (e in listOf("👍", "❤️", "😂", "😮", "😢", "🙏")) assertNotNull(e, all.find { it.text == e })
    }

    @Test
    fun `finds emoji by name, other words, and the emoji itself`() {
        fun find(query: String, rules: ReactionRules = ReactionRules.ANY) = EmojiCatalog.find(query, rules).flatMap { it.emoji }.map { it.text }
        assertTrue("😂" in find("lol"))
        assertTrue("👍" in find("Thumbs u"))
        assertEquals(listOf("❤️"), find("❤"))
        assertTrue(find("zzzz").isEmpty())
        assertTrue("punctuation finds nothing rather than everything", find("!").isEmpty())
        assertEquals(EmojiCatalog.groups, EmojiCatalog.find(" "))
        assertEquals(listOf("👍"), find("", ReactionRules.of(true, listOf("👍"))))
    }

    @Test
    fun `says who reacted`() {
        fun group(count: Int) = ReactionGroup("👍", count, false)
        assertEquals("", group(0).who(emptyList()))
        assertEquals("You", group(1).who(listOf("You")))
        assertEquals("You and Sam", group(2).who(listOf("You", "Sam")))
        assertEquals("You, Sam and 1 other", group(3).who(listOf("You", "Sam")))
        assertEquals("You, Sam and 3 others", group(5).who(listOf("You", "Sam")))
    }

    @Test
    fun `a network's own emoji is a picture, never an address`() {
        val custom = ReactionGroup("mxc://tu/abc", 1, false)
        assertEquals("mxc://tu/abc", custom.picture?.value)
        assertFalse("mxc" in custom.text)
        assertNull(ReactionGroup("👍", 1, false).picture)
    }
}

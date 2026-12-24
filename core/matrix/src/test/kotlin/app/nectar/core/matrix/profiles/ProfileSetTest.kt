package app.nectar.core.matrix.profiles

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ProfileSetTest {
    private val two = ProfileSet().edit("main", "Home", 1).add(Profile("w", "Work", 2))

    @Test
    fun `chats are shared until said otherwise`() {
        assertTrue(two.shows("main", "x"))
        assertTrue(two.shows("w", "x"))
        assertFalse(two.hidesAnything("w"))
    }

    @Test
    fun `two WhatsApp numbers, one for each profile`() {
        val set = two.showOnlyIn("wa1", setOf("main")).showOnlyIn("wa2", setOf("w"))
        assertEquals(listOf("main"), set.profilesFor("wa1").map { it.id })
        assertEquals(listOf("w"), set.profilesFor("wa2").map { it.id })
        assertTrue(set.hidesAnything("main"))
        // A profile added later only gets what's shared.
        val three = set.add(Profile("c", "Club"))
        assertFalse(three.shows("c", "wa1"))
        assertTrue(three.shows("c", "matrix"))
    }

    @Test
    fun `showing it everywhere again makes it shared`() {
        val set = two.setShown("wa1", "w", false)
        assertFalse(set.shows("w", "wa1"))
        assertEquals(two, set.setShown("wa1", "w", true))
    }

    @Test
    fun `the last profile keeps it`() {
        val set = two.setShown("wa1", "w", false)
        assertEquals(set, set.setShown("wa1", "main", false))
    }

    @Test
    fun `removing a profile leaves no chat nowhere`() {
        val set = two.add(Profile("c", "Club")).showOnlyIn("wa1", setOf("w")).showOnlyIn("wa2", setOf("main", "w"))
        val left = set.remove("w")
        assertTrue(left.shows("main", "wa1") && left.shows("c", "wa1"))
        assertEquals(setOf("main"), left.shownIn["wa2"])
        assertEquals("the only profile stays", ProfileSet(), ProfileSet().remove("main"))
    }

    @Test
    fun `survives being stored`() {
        val set = two.showOnlyIn("@whatsappbot:x|61400000000", setOf("w"))
        assertEquals(set, ProfileSet.decode(set.encode()))
    }

    @Test
    fun `reads anything as something usable`() {
        assertEquals(ProfileSet(), ProfileSet.decode(null))
        assertEquals(ProfileSet(), ProfileSet.decode("{}"))
        assertEquals(ProfileSet(), ProfileSet.decode("nonsense"))
        // A profile another device removed, still named by a source.
        val json = """{"profiles":[{"id":"a","name":"A"},{"id":"b","name":"B"}],"sources":{"x":["gone"],"y":["a","gone"]}}"""
        assertEquals(mapOf("y" to setOf("a")), ProfileSet.decode(json).shownIn)
    }
}

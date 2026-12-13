package app.nectar.core.matrix.timeline

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PollTest {

    private fun poll(max: Int, mine: Set<String> = emptySet(), ended: Boolean = false, anonymous: Boolean = false) =
        MessageBody.Poll(
            question = "Lunch?",
            isAnonymous = anonymous,
            maxSelections = max,
            options = listOf("a", "b", "c").map { PollOption(it, it.uppercase(), if (it in mine) 1 else 0, it in mine) },
            voterCount = if (mine.isEmpty()) 0 else 1,
            isEnded = ended,
        )

    @Test
    fun singleChoiceSwitches() {
        assertEquals(listOf("a"), poll(1).selectionAfterTap("a"))
        assertEquals(listOf("b"), poll(1, setOf("a")).selectionAfterTap("b"))
        assertNull(poll(1, setOf("a")).selectionAfterTap("a"))
    }

    @Test
    fun multipleChoiceTogglesUpToMax() {
        assertEquals(setOf("a", "b"), poll(2, setOf("a")).selectionAfterTap("b")!!.toSet())
        assertEquals(emptyList<String>(), poll(2, setOf("a")).selectionAfterTap("a"))
        assertNull(poll(2, setOf("a", "b")).selectionAfterTap("c"))
    }

    @Test
    fun endedPollsAndUnknownOptionsIgnoreTaps() {
        assertNull(poll(1, ended = true).selectionAfterTap("a"))
        assertNull(poll(1).selectionAfterTap("zzz"))
    }

    @Test
    fun anonymousResultsWaitForTheEnd() {
        assertFalse(poll(1, setOf("a"), anonymous = true).showResults)
        assertTrue(poll(1, setOf("a")).showResults)
        assertTrue(poll(1, anonymous = true, ended = true).showResults)
        assertFalse(poll(1).showResults)
    }
}

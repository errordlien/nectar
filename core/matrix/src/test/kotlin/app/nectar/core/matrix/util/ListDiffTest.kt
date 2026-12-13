package app.nectar.core.matrix.util

import org.junit.Assert.assertEquals
import org.junit.Test

class ListDiffTest {

    private fun run(start: List<String>, vararg diffs: ListDiff<String>): List<String> {
        val list = start.toMutableList()
        diffs.forEach { list.apply(it) }
        return list
    }

    @Test
    fun appendAndPush() {
        assertEquals(
            listOf("z", "a", "b", "c", "d"),
            run(
                listOf("a"),
                ListDiff.Append(listOf("b", "c")),
                ListDiff.PushBack("d"),
                ListDiff.PushFront("z"),
            ),
        )
    }

    @Test
    fun insertSetRemove() {
        assertEquals(
            listOf("a", "X", "c"),
            run(
                listOf("a", "c"),
                ListDiff.Insert(1, "b"),
                ListDiff.Set(1, "X"),
                ListDiff.Insert(3, "d"),
                ListDiff.Remove(3),
            ),
        )
    }

    @Test
    fun popsOnEmptyListAreIgnored() {
        assertEquals(emptyList<String>(), run(emptyList(), ListDiff.PopFront, ListDiff.PopBack))
        assertEquals(listOf("b"), run(listOf("a", "b", "c"), ListDiff.PopFront, ListDiff.PopBack))
    }

    @Test
    fun truncateResetClear() {
        assertEquals(listOf("a", "b"), run(listOf("a", "b", "c", "d"), ListDiff.Truncate(2)))
        assertEquals(listOf("a"), run(listOf("a"), ListDiff.Truncate(5)))
        assertEquals(listOf("x", "y"), run(listOf("a", "b"), ListDiff.Reset(listOf("x", "y"))))
        assertEquals(emptyList<String>(), run(listOf("a", "b"), ListDiff.Clear))
    }

    @Test
    fun mapKeepsShape() {
        val mapped = ListDiff.Insert(2, "abc").map { it.length }
        assertEquals(ListDiff.Insert(2, 3), mapped)
        assertEquals(ListDiff.Remove(1), ListDiff.Remove(1).map { _: String -> 0 })
    }
}

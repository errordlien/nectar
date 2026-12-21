package app.nectar.core.matrix.util

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class EmoticonsTest {

    @Test fun `converts the word before a typed space and moves the cursor`() {
        val (text, cursor) = Emoticons.afterTyping("haha :P ", 8)!!
        assertEquals("haha 😛 ", text)
        assertEquals(text.length, cursor)
    }

    @Test fun `works mid-text and on a new line`() {
        assertEquals("hi 🙂\n" to "hi 🙂\n".length, Emoticons.afterTyping("hi :)\n", 6))
        val (t, c) = Emoticons.afterTyping(";) there", 3)!!
        assertEquals("😉 there", t)
        assertEquals("😉 ".length, c)
    }

    @Test fun `leaves partial words, urls and times alone`() {
        assertNull(Emoticons.afterTyping("see http://x.com/:P ", 20))
        assertNull(Emoticons.afterTyping("at 10:30 ", 9))
        assertNull(Emoticons.afterTyping("C:\\ ", 4))
        assertNull(Emoticons.afterTyping("x:) ", 4))
        assertNull(Emoticons.afterTyping(":P", 2))
    }

    @Test fun `leaves code alone`() {
        assertNull(Emoticons.afterTyping("`a :P ", 6))
        assertNull(Emoticons.afterTyping("```\n:) ", 7))
        assertEquals("`x` 🙂 ", Emoticons.afterTyping("`x` :) ", 7)!!.first)
    }

    @Test fun `finish converts a trailing emoticon only`() {
        assertEquals("ok 😃", Emoticons.finish("ok :D"))
        assertEquals("ok 😃  ", Emoticons.finish("ok :D  "))
        assertEquals(":Dx", Emoticons.finish(":Dx"))
        assertEquals("`:D", Emoticons.finish("`:D"))
    }

    @Test fun `convertAll handles every word`() {
        assertEquals("🙂 and ❤️ but `:P`", Emoticons.convertAll(":) and <3 but `:P`"))
    }

    @Test fun `afterEdit spots a typed space without a cursor`() {
        assertEquals("lol 😛 ", Emoticons.afterEdit("lol :P", "lol :P "))
        assertEquals("😛 lol", Emoticons.afterEdit(":Plol", ":P lol"))
        assertNull(Emoticons.afterEdit("lol :", "lol :P"))
        assertNull(Emoticons.afterEdit("", "pasted :P "))
    }
}

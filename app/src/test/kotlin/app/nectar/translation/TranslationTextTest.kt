package app.nectar.translation

import org.junit.Assert.assertEquals
import org.junit.Test

class TranslationTextTest {
    private fun translated(text: String) = TranslationText.pieces(text).filter { it.translate }.map { it.text }

    @Test
    fun keepsLinksAndLineBreaks() {
        val text = "看看这个 https://example.com/a?b=c 很好\n\n  明天见 "
        assertEquals(listOf("看看这个", "很好", "明天见"), translated(text))
        assertEquals(text, TranslationText.pieces(text).joinToString("") { it.text })
    }

    @Test
    fun piecesAlwaysAddUpToTheMessage() {
        for (text in listOf("", "\n", "a", " a \r\n b ", "👍 ok 👍", "https://a.au", "https://a.au\nhttps://b.au hi", "𠮷")) {
            assertEquals(text, TranslationText.pieces(text).joinToString("") { it.text })
        }
    }

    @Test
    fun nothingToTranslateInLinksNumbersAndEmoji() {
        assertEquals("", TranslationText.words("https://example.com/hello 👍 12:30 😂!"))
        assertEquals("你好", TranslationText.words("👍 https://example.com\n你好"))
        assertEquals("𠮷", TranslationText.words("𠮷"))
    }
}

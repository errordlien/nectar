package app.nectar.translation

import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class LanguagesTest {
    private val supported = setOf("en", "zh", "he", "id", "tl", "no", "fr", "ru")

    @Test
    fun codes() {
        assertEquals("zh", Languages.codeOf("zh-Hant-TW"))
        assertEquals("he", Languages.codeOf("iw"))
        assertEquals("id", Languages.codeOf("in"))
        assertEquals("tl", Languages.codeOf("fil-PH"))
        assertEquals("no", Languages.codeOf("nb"))
        assertNull(Languages.codeOf("und"))
        // Pinyin isn't something the translator reads.
        assertNull(Languages.codeOf("zh-Latn"))
        assertEquals("sr", Languages.codeOf("sr-Latn"))
    }

    @Test
    fun phoneLanguageFallsBackToEnglish() {
        assertEquals("en", Languages.ofPhone(supported, Locale.forLanguageTag("en-AU")))
        assertEquals("zh", Languages.ofPhone(supported, Locale.forLanguageTag("zh-CN")))
        assertEquals("en", Languages.ofPhone(supported, Locale.forLanguageTag("mi-NZ")))
    }

    @Test
    fun shortMessagesByScript() {
        assertEquals("zh", Languages.fromScript("好的"))
        assertEquals("zh", Languages.fromScript("用 Nectar 吧"))
        assertEquals("ja", Languages.fromScript("明日は休みです"))
        assertEquals("ko", Languages.fromScript("안녕"))
        assertNull(Languages.fromScript("see you at 5"))
        // One Chinese name in an English sentence.
        assertNull(Languages.fromScript("I'm meeting 李 at the station tomorrow"))
        assertNull(Languages.fromScript("Привет"))
    }

    @Test
    fun charactersOnlyCanBeJapanese() {
        val unsure = listOf(Languages.Guess("zh", 0.4f), Languages.Guess("ja", 0.3f))
        assertEquals("zh", Languages.orJapanese(writesJapanese = false, unsure))
        assertEquals("ja", Languages.orJapanese(writesJapanese = true, unsure))
        assertEquals("ja", Languages.orJapanese(writesJapanese = false, listOf(Languages.Guess("ja", 0.8f))))
        assertEquals("zh", Languages.orJapanese(writesJapanese = false, emptyList()))
    }

    @Test
    fun bestGuess() {
        fun best(min: Float, vararg guesses: Pair<String, Float>) =
            Languages.best(guesses.map { Languages.Guess(it.first, it.second) }, supported, min)
        assertEquals("fr", best(0.7f, "en" to 0.1f, "fr" to 0.9f))
        assertNull(best(0.7f, "en" to 0.4f, "fr" to 0.6f))
        assertNull(best(0.3f, "und" to 1f))
        // The likeliest one can't be translated, so the next that's sure enough.
        assertEquals("ru", best(0.3f, "ru-Latn" to 0.5f, "ru" to 0.4f))
    }
}

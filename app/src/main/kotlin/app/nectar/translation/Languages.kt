package app.nectar.translation

import java.util.Locale

/** Languages as ML Kit's translator names them: two-letter codes, with no region or script. */
internal object Languages {

    const val ENGLISH = "en"

    /** One guess at a text's language, as the detector reports it. */
    data class Guess(val tag: String, val confidence: Float)

    /** The translator's code for a BCP-47 [tag], or null if it can't have one (unknown, or written in Latin letters). */
    fun codeOf(tag: String): String? {
        val parts = tag.split('-', '_')
        // "zh-Latn" is pinyin, "ru-Latn" transliterated Russian: the translator can't read those.
        if (parts.drop(1).any { it.equals("Latn", ignoreCase = true) } && parts[0].lowercase(Locale.ROOT) in OTHER_SCRIPTS) return null
        return when (val language = parts[0].lowercase(Locale.ROOT)) {
            "", "und" -> null
            // Codes Java and others still use the old or narrower forms of.
            "iw" -> "he"
            "in" -> "id"
            "fil" -> "tl"
            "nb", "nn" -> "no"
            else -> language
        }
    }

    /** The phone's own language if it can be translated to, else English. */
    fun ofPhone(supported: Collection<String>, locale: Locale = Locale.getDefault()): String =
        codeOf(locale.toLanguageTag())?.takeIf { it in supported } ?: ENGLISH

    /** What to call [code] on screen, in the phone's language. */
    fun name(code: String): String {
        val locale = Locale.getDefault()
        return Locale.forLanguageTag(code).getDisplayLanguage(locale)
            .replaceFirstChar { if (it.isLowerCase()) it.titlecase(locale) else it.toString() }
    }

    /** "Chinese", "Chinese and Thai", "Chinese, Korean and Thai". */
    fun names(codes: Collection<String>): String {
        val all = codes.map(::name).sorted()
        return if (all.size < 2) all.joinToString() else all.dropLast(1).joinToString() + " and " + all.last()
    }

    /**
     * The language of text whose script gives it away. Detectors need a
     * sentence or so to go on, and chat messages are often two characters.
     * Characters alone come out as Chinese, though short Japanese can be written
     * that way too: see [orJapanese].
     */
    fun fromScript(text: String): String? {
        var han = 0
        var kana = 0
        var hangul = 0
        var other = 0
        var i = 0
        while (i < text.length) {
            val c = text.codePointAt(i)
            i += Character.charCount(c)
            if (!Character.isLetter(c)) continue
            when (Character.UnicodeScript.of(c)) {
                Character.UnicodeScript.HAN -> han++
                Character.UnicodeScript.HIRAGANA, Character.UnicodeScript.KATAKANA -> kana++
                Character.UnicodeScript.HANGUL -> hangul++
                else -> other++
            }
        }
        val east = han + kana + hangul
        // One of these characters says about as much as three letters, so a
        // name or brand in Latin letters doesn't outvote the rest.
        if (east == 0 || east * 3 < other) return null
        return when {
            kana > 0 && kana >= hangul -> "ja"
            hangul > 0 && hangul >= han -> "ko"
            else -> "zh"
        }
    }

    /**
     * Whether text in Chinese characters only is Japanese: its writer uses kana
     * elsewhere, or failing that the detector leans that way.
     */
    fun orJapanese(writesJapanese: Boolean, guesses: List<Guess>): String {
        fun confidence(code: String) = guesses.filter { codeOf(it.tag) == code }.maxOfOrNull { it.confidence } ?: 0f
        return if (writesJapanese || confidence("ja") > confidence("zh")) "ja" else "zh"
    }

    /** The best of the detector's [guesses] the translator knows and that's at least [minConfidence] sure. */
    fun best(guesses: List<Guess>, supported: Collection<String>, minConfidence: Float): String? =
        guesses.sortedByDescending { it.confidence }
            .takeWhile { it.confidence >= minConfidence }
            .firstNotNullOfOrNull { g -> codeOf(g.tag)?.takeIf { it in supported } }

    /** Languages normally written in another script, so "-Latn" means romanised. */
    private val OTHER_SCRIPTS = setOf("ar", "bg", "el", "hi", "ja", "ru", "zh")
}

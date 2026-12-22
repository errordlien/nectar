package app.nectar.core.matrix.util

/** Recognises pictures and videos by their contents, as a sender can name a file anything. */
object MediaFiles {

    /** The extension [bytes] should have, or null if they aren't a picture or video known to be safe to open. */
    fun extensionOf(bytes: ByteArray): String? = when {
        bytes.startsWith(0xFF, 0xD8, 0xFF) -> "jpg"
        bytes.startsWith(0x89, 'P'.code, 'N'.code, 'G'.code) -> "png"
        bytes.hasText(0, "GIF8") -> "gif"
        bytes.hasText(0, "RIFF") && bytes.hasText(8, "WEBP") -> "webp"
        bytes.hasText(0, "RIFF") && bytes.hasText(8, "AVI ") -> "avi"
        bytes.startsWith(0x1A, 0x45, 0xDF, 0xA3) -> "webm"
        bytes.hasText(4, "ftyp") -> when {
            bytes.hasText(8, "avif") -> "avif"
            bytes.hasText(8, "hei") || bytes.hasText(8, "hev") || bytes.hasText(8, "mif1") -> "heic"
            bytes.hasText(8, "qt  ") -> "mov"
            else -> "mp4"
        }
        else -> null
    }

    private fun ByteArray.startsWith(vararg expected: Int): Boolean =
        size >= expected.size && expected.indices.all { this[it] == expected[it].toByte() }

    private fun ByteArray.hasText(at: Int, text: String): Boolean =
        size >= at + text.length && text.indices.all { this[at + it] == text[it].code.toByte() }
}

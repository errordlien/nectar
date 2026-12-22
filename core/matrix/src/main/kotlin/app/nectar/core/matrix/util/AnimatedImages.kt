package app.nectar.core.matrix.util

import java.io.File

/** Tells animated pictures from stills, so other clients know to play them. */
object AnimatedImages {

    /** Whether [file] should be announced as animated. Every GIF counts; a WebP only if it says so. */
    fun isAnimated(file: File, mimetype: String?): Boolean = when (mimetype) {
        "image/gif" -> true
        "image/webp" -> isAnimatedWebp(file.inputStream().use { input ->
            val header = ByteArray(WEBP_HEADER)
            var read = 0
            while (read < header.size) {
                val n = input.read(header, read, header.size - read)
                if (n < 0) break
                read += n
            }
            header.copyOf(read)
        })
        else -> false
    }

    /** True for an extended ("VP8X") WebP whose animation flag is set. */
    fun isAnimatedWebp(header: ByteArray): Boolean =
        header.size >= WEBP_HEADER &&
            header.ascii(0, 4) == "RIFF" &&
            header.ascii(8, 4) == "WEBP" &&
            header.ascii(12, 4) == "VP8X" &&
            (header[20].toInt() and 0x02) != 0

    private fun ByteArray.ascii(from: Int, length: Int) = String(this, from, length, Charsets.US_ASCII)

    /** RIFF header, the VP8X chunk header, and its flags byte. */
    private const val WEBP_HEADER = 21
}

package app.nectar.core.matrix.util

/** Names of files other people sent. The sender picks them, so nothing here trusts them. */
object ReceivedFiles {

    /**
     * [name] as it should be shown. Invisible characters go, above all the
     * right-to-left marks that make "gpj.exe" read as "exe.jpg".
     */
    fun displayName(name: String): String =
        name.replace(INVISIBLE, "").trim().ifEmpty { "file" }

    /** [name] made safe to save on any system, keeping its real ending. */
    fun safeName(name: String): String {
        // Windows drops dots and spaces at the end, which would change the ending.
        val clean = displayName(name).replace(Regex("[\\\\/:*?\"<>|]"), "_").trim { it == '.' || it.isWhitespace() }
        if (clean.isEmpty()) return "file"
        if (clean.length <= MAX_NAME) return clean
        val ext = extension(clean)
        return if (ext.isEmpty() || ext.length > 10) clean.take(MAX_NAME) else clean.take(MAX_NAME - ext.length - 1) + "." + ext
    }

    /**
     * Whether a file with this name may be opened straight from a chat on a
     * PC. Only documents and media: opening anything else, such as a program,
     * a script or a shortcut, would run what a stranger sent.
     */
    fun canOpenDirectly(name: String): Boolean = extension(safeName(name)) in OPENABLE

    private fun extension(name: String): String = name.substringAfterLast('.', "").lowercase()

    private const val MAX_NAME = 120

    /** Control, formatting (including text direction), private-use and line-separating characters. */
    private val INVISIBLE = Regex("[\\p{Cc}\\p{Cf}\\p{Co}\\p{Zl}\\p{Zp}]")

    // No Office formats with macros (docm, xlsm...), web pages (html, svg) or disk images (iso).
    private val OPENABLE = setOf(
        "pdf", "txt", "csv", "rtf", "epub",
        "doc", "docx", "xls", "xlsx", "ppt", "pptx", "odt", "ods", "odp",
        "jpg", "jpeg", "png", "gif", "webp", "bmp", "tif", "tiff", "heic", "heif", "avif",
        "mp3", "m4a", "aac", "ogg", "oga", "opus", "flac", "wav", "amr",
        "mp4", "m4v", "mov", "mkv", "webm", "avi", "3gp",
        "zip", "ics", "vcf",
    )
}

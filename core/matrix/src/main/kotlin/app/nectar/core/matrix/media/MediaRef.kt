package app.nectar.core.matrix.media

/**
 * A reference to Matrix media. Wraps the SDK's `MediaSource` JSON so encrypted
 * attachments (which carry their keys in that JSON) round-trip intact, while
 * plain `mxc://` URLs (avatars) work too.
 */
@JvmInline
value class MediaRef private constructor(val value: String) {
    val isMxcUrl: Boolean get() = value.startsWith("mxc://")

    companion object {
        fun fromMxcUrl(url: String): MediaRef = MediaRef(url)
        fun fromSourceJson(json: String): MediaRef = MediaRef(json)
    }
}

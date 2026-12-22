package app.nectar.core.matrix.media

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.matrix.rustcomponents.sdk.Client
import org.matrix.rustcomponents.sdk.MediaSource

/**
 * Fetches media bytes through the SDK, which handles authenticated media
 * (MSC3916), decryption of E2EE attachments, and its own on-disk cache.
 */
class MediaLoader internal constructor(private val client: Client) {

    /**
     * Bytes suitable for showing [ref] at roughly [widthPx] x [heightPx].
     * Unencrypted media uses a server-side thumbnail; encrypted media can't be
     * thumbnailed by the server, so it downloads the full file.
     */
    suspend fun image(ref: MediaRef, widthPx: Int, heightPx: Int): ByteArray = withContext(Dispatchers.IO) {
        val source = ref.toSource()
        if (ref.isEncrypted) {
            client.getMediaContent(source, progressWatcher = null)
        } else {
            client.getMediaThumbnail(source, widthPx.toULong(), heightPx.toULong(), animated = false)
        }
    }

    /** The original file. */
    suspend fun content(ref: MediaRef): ByteArray = withContext(Dispatchers.IO) {
        client.getMediaContent(ref.toSource(), progressWatcher = null)
    }

    private val MediaRef.isEncrypted: Boolean get() = !isMxcUrl && value.trimStart().startsWith("{")

    private fun MediaRef.toSource(): MediaSource =
        if (isMxcUrl) MediaSource.fromUrl(value) else MediaSource.fromJson(value)
}

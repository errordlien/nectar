package app.nectar.ui.media

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.ExifInterface
import android.media.MediaDataSource
import android.media.MediaMetadataRetriever
import android.util.LruCache
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import app.nectar.core.matrix.media.MediaLoader
import app.nectar.core.matrix.media.MediaRef
import app.nectar.core.matrix.timeline.AttachmentKind
import app.nectar.core.matrix.timeline.MessageBody
import java.io.File
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** The signed-in account's media loader; provided by the signed-in root. */
val LocalMediaLoader = compositionLocalOf<MediaLoader?> { null }

/**
 * Small in-memory bitmap cache keyed by media + requested size. The SDK keeps
 * its own disk cache, so this only saves decoding while scrolling.
 */
private object BitmapCache {
    private val cache = object : LruCache<String, ImageBitmap>(32 * 1024 * 1024) {
        override fun sizeOf(key: String, value: ImageBitmap) = value.width * value.height * 4
    }

    fun get(key: String): ImageBitmap? = cache.get(key)
    fun put(key: String, bitmap: ImageBitmap) {
        cache.put(key, bitmap)
    }
}

/** Loads and decodes [ref], downsampled to about [widthPx] x [heightPx]. Null while loading or on error. */
@Composable
fun rememberMatrixBitmap(ref: MediaRef?, widthPx: Int, heightPx: Int): ImageBitmap? {
    val loader = LocalMediaLoader.current
    val key = ref?.let { "${it.value}@${widthPx}x$heightPx" }
    // Fresh state per media key, so a changed or removed avatar never shows the old image.
    val state = remember(key, loader) { mutableStateOf(key?.let(BitmapCache::get)) }
    LaunchedEffect(key, loader) {
        if (ref == null || loader == null || key == null || state.value != null) return@LaunchedEffect
        state.value = try {
            val bytes = loader.image(ref, widthPx, heightPx)
            withContext(Dispatchers.Default) { decodeSampled(bytes, widthPx, heightPx) }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }?.also { BitmapCache.put(key, it) }
    }
    return state.value
}

/** The still for a photo or video at about [widthPx] x [heightPx]. Null while loading, or if there's none. */
@Composable
fun rememberPreview(body: MessageBody.Attachment, widthPx: Int, heightPx: Int): ImageBitmap? = when {
    body.kind != AttachmentKind.Video -> rememberMatrixBitmap(body.thumbnail ?: body.media, widthPx, heightPx)
    body.thumbnail != null -> rememberMatrixBitmap(body.thumbnail, widthPx, heightPx)
    else -> rememberFirstFrame(body, widthPx, heightPx)
}

/**
 * The start of a video whose sender attached no picture, as many bridges
 * don't. That takes the whole file, so only for ones small enough to download
 * without being asked.
 */
@Composable
private fun rememberFirstFrame(body: MessageBody.Attachment, widthPx: Int, heightPx: Int): ImageBitmap? {
    val loader = LocalMediaLoader.current
    val key = "${body.media.value}@${widthPx}x$heightPx"
    val state = remember(key, loader) { mutableStateOf(BitmapCache.get(key)) }
    LaunchedEffect(key, loader) {
        if (loader == null || state.value != null || !isSmallAnimation(body.sizeBytes)) return@LaunchedEffect
        state.value = try {
            val bytes = loader.content(body.media)
            withContext(Dispatchers.Default) { firstFrame(bytes, widthPx, heightPx) }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }?.also { BitmapCache.put(key, it) }
    }
    return state.value
}

private fun firstFrame(video: ByteArray, widthPx: Int, heightPx: Int): ImageBitmap? {
    val retriever = MediaMetadataRetriever()
    try {
        retriever.setDataSource(BytesSource(video))
        val frame = retriever.getFrameAtTime(0) ?: return null
        val scale = maxOf(widthPx.toFloat() / frame.width, heightPx.toFloat() / frame.height)
        if (scale >= 1f) return frame.asImageBitmap()
        val width = (frame.width * scale).toInt().coerceAtLeast(1)
        val height = (frame.height * scale).toInt().coerceAtLeast(1)
        return Bitmap.createScaledBitmap(frame, width, height, true).asImageBitmap()
    } finally {
        retriever.release()
    }
}

/** Lets Android read a video from memory. */
private class BytesSource(private val bytes: ByteArray) : MediaDataSource() {
    override fun getSize(): Long = bytes.size.toLong()

    override fun readAt(position: Long, buffer: ByteArray, offset: Int, size: Int): Int {
        if (position >= bytes.size) return -1
        val count = minOf(size, bytes.size - position.toInt())
        bytes.copyInto(buffer, offset, position.toInt(), position.toInt() + count)
        return count
    }

    override fun close() = Unit
}

/** Decodes [bytes] the right way up, at the smallest size that still fills [reqWidth] x [reqHeight]. */
private fun decodeSampled(bytes: ByteArray, reqWidth: Int, reqHeight: Int): ImageBitmap? =
    decodeUpright({ ExifInterface(bytes.inputStream()) }, { sampleSize(it, reqWidth, reqHeight) }) {
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, it)
    }

/** Like the other [decodeSampled], without reading the whole file into memory. */
internal fun decodeSampled(file: File, reqWidth: Int, reqHeight: Int): ImageBitmap? =
    decodeUpright({ ExifInterface(file.path) }, { sampleSize(it, reqWidth, reqHeight) }) { BitmapFactory.decodeFile(file.path, it) }

/** The whole picture for zooming into, only shrunk if it's more than Android can draw. */
internal fun decodeLarge(file: File): ImageBitmap? =
    decodeUpright({ ExifInterface(file.path) }, { size ->
        var sample = 1
        while (size.width.toLong() * size.height / (sample * sample) > MAX_PIXELS) sample *= 2
        sample
    }) { BitmapFactory.decodeFile(file.path, it) }

/** Android refuses to draw bitmaps over about 100 MB, at 4 bytes a pixel. */
private const val MAX_PIXELS = 24_000_000L

private fun decodeUpright(
    exif: () -> ExifInterface,
    /** How much to shrink a picture of this size, given the right way up. */
    sample: (IntSize) -> Int,
    decode: (BitmapFactory.Options) -> Bitmap?,
): ImageBitmap? {
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    decode(bounds)
    val orientation = ImageOrientation.read(bounds, exif)
    val size = if (ImageOrientation.isSideways(orientation)) IntSize(bounds.outHeight, bounds.outWidth) else IntSize(bounds.outWidth, bounds.outHeight)
    val bitmap = decode(BitmapFactory.Options().apply { inSampleSize = sample(size) }) ?: return null
    return ImageOrientation.upright(bitmap, orientation).asImageBitmap()
}

private fun sampleSize(size: IntSize, reqWidth: Int, reqHeight: Int): Int {
    var sample = 1
    while (size.width / (sample * 2) >= reqWidth && size.height / (sample * 2) >= reqHeight) {
        sample *= 2
    }
    return sample
}

/** Round avatar: the user's or room's picture, or their initial on a tinted circle. */
@Composable
fun Avatar(name: String, url: String?, size: Dp = 48.dp, modifier: Modifier = Modifier) {
    val px = with(LocalDensity.current) { size.roundToPx() }
    val bitmap = rememberMatrixBitmap(url?.let(MediaRef::fromMxcUrl), px, px)
    Box(
        modifier
            .size(size)
            .clip(CircleShape)
            .background(MaterialTheme.colorScheme.secondaryContainer),
        contentAlignment = Alignment.Center,
    ) {
        if (bitmap != null) {
            Image(bitmap, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.size(size))
        } else {
            Text(
                initial(name),
                style = if (size >= 40.dp) MaterialTheme.typography.titleMedium else MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSecondaryContainer,
            )
        }
    }
}

private fun initial(name: String): String {
    val trimmed = name.trimStart('@', '#', '!', ' ')
    return trimmed.firstOrNull()?.uppercase() ?: "?"
}

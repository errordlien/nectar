package app.nectar.ui.media

import android.graphics.BitmapFactory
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
import androidx.compose.ui.unit.dp
import app.nectar.core.matrix.media.MediaLoader
import app.nectar.core.matrix.media.MediaRef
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

/** Decodes [bytes] at the smallest size that still fills [reqWidth] x [reqHeight]. */
private fun decodeSampled(bytes: ByteArray, reqWidth: Int, reqHeight: Int): ImageBitmap? {
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
    val options = BitmapFactory.Options().apply { inSampleSize = sampleSize(bounds, reqWidth, reqHeight) }
    return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)?.asImageBitmap()
}

/** Like the other [decodeSampled], without reading the whole file into memory. */
internal fun decodeSampled(file: File, reqWidth: Int, reqHeight: Int): ImageBitmap? {
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeFile(file.path, bounds)
    val options = BitmapFactory.Options().apply { inSampleSize = sampleSize(bounds, reqWidth, reqHeight) }
    return BitmapFactory.decodeFile(file.path, options)?.asImageBitmap()
}

private fun sampleSize(bounds: BitmapFactory.Options, reqWidth: Int, reqHeight: Int): Int {
    var sample = 1
    while (bounds.outWidth / (sample * 2) >= reqWidth && bounds.outHeight / (sample * 2) >= reqHeight) {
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

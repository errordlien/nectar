package app.nectar.ui.media

import android.animation.ValueAnimator
import android.graphics.ImageDecoder
import android.graphics.drawable.AnimatedImageDrawable
import android.graphics.drawable.Drawable
import android.os.Build
import android.widget.ImageView
import android.annotation.TargetApi
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.viewinterop.AndroidView
import java.nio.ByteBuffer
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Bigger animations stay a still in the chat (tap to play), to keep memory and data use sane. */
private const val MAX_INLINE_BYTES = 12L * 1024 * 1024

/** Whether a picture of this type might move. A sticker with no type is worth a look too. */
fun mayAnimate(mimetype: String?, isSticker: Boolean = false): Boolean =
    mimetype == "image/gif" || mimetype == "image/webp" || (isSticker && mimetype == null)

/** Whether a file is known to be small enough to download and play without being asked. */
fun isSmallAnimation(sizeBytes: Long?): Boolean = sizeBytes != null && sizeBytes <= MAX_INLINE_BYTES

/**
 * Loads an animated GIF or WebP, scaled down to about [maxPx]. Null while
 * loading, for stills, on Android 8 (no decoder for them), and when the
 * person has turned animations off; show the still picture then.
 */
@Composable
fun rememberAnimation(key: String, enabled: Boolean, maxPx: Int, load: suspend () -> ByteArray?): Drawable? {
    var drawable by remember(key) { mutableStateOf<Drawable?>(null) }
    LaunchedEffect(key, enabled, maxPx) {
        if (!enabled || Build.VERSION.SDK_INT < Build.VERSION_CODES.P || !ValueAnimator.areAnimatorsEnabled()) return@LaunchedEffect
        drawable = try {
            load()?.let { bytes -> withContext(Dispatchers.Default) { decodeAnimation(bytes, maxPx) } }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }
    }
    return drawable
}

@TargetApi(Build.VERSION_CODES.P)
private fun decodeAnimation(bytes: ByteArray, maxPx: Int): Drawable? {
    val decoded = ImageDecoder.decodeDrawable(ImageDecoder.createSource(ByteBuffer.wrap(bytes))) { decoder, info, _ ->
        val scale = maxPx.toFloat() / maxOf(info.size.width, info.size.height)
        if (scale < 1f) {
            decoder.setTargetSize(
                (info.size.width * scale).toInt().coerceAtLeast(1),
                (info.size.height * scale).toInt().coerceAtLeast(1),
            )
        }
    }
    return (decoded as? AnimatedImageDrawable)?.apply { repeatCount = AnimatedImageDrawable.REPEAT_INFINITE }
}

/** Plays a drawable from [rememberAnimation] on a loop. */
@Composable
fun AnimatedImage(drawable: Drawable, contentDescription: String?, crop: Boolean, modifier: Modifier = Modifier) {
    AndroidView(
        factory = { ImageView(it) },
        update = { view ->
            view.contentDescription = contentDescription
            view.scaleType = if (crop) ImageView.ScaleType.CENTER_CROP else ImageView.ScaleType.FIT_CENTER
            if (view.drawable !== drawable) view.setImageDrawable(drawable)
        },
        modifier = modifier,
    )
    DisposableEffect(drawable) {
        val animation = drawable as? android.graphics.drawable.Animatable
        animation?.start()
        onDispose { animation?.stop() }
    }
}

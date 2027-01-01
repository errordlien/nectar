package app.nectar.desktop.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.nectar.core.matrix.media.MediaLoader
import app.nectar.core.matrix.media.MediaRef
import java.util.Collections

/** Small decoded-image cache shared by avatars and thumbnails. */
private object ImageCache {
    private const val MAX = 300
    private val map: MutableMap<String, ImageBitmap> = Collections.synchronizedMap(
        object : LinkedHashMap<String, ImageBitmap>(64, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, ImageBitmap>?) = size > MAX
        },
    )

    operator fun get(key: String) = map[key]
    operator fun set(key: String, value: ImageBitmap) {
        map[key] = value
    }
}

/** Loads [ref] at roughly [widthPx]x[heightPx] through the SDK's media cache; null while loading or on failure. */
@Composable
fun rememberMatrixImage(media: MediaLoader, ref: MediaRef?, widthPx: Int, heightPx: Int): ImageBitmap? {
    val key = ref?.let { "${it.value}@${widthPx}x$heightPx" }
    var image by remember(key) { mutableStateOf(key?.let { ImageCache[it] }) }
    LaunchedEffect(key) {
        if (ref == null || key == null || image != null) return@LaunchedEffect
        image = runCatching {
            val bytes = media.image(ref, widthPx, heightPx)
            org.jetbrains.skia.Image.makeFromEncoded(bytes).toComposeImageBitmap()
        }.getOrNull()?.also { ImageCache[key] = it }
    }
    return image
}

/** A space's own picture from its `mxc://` address, sized for the rail. */
@Composable
internal fun rememberSpacePicture(media: MediaLoader, url: String?): ImageBitmap? {
    val px = with(LocalDensity.current) { 48.dp.roundToPx() }
    return rememberMatrixImage(media, url?.takeIf { it.startsWith("mxc://") }?.let(MediaRef::fromMxcUrl), px, px)
}

@Composable
fun Avatar(name: String, url: String?, media: MediaLoader, size: Dp = 40.dp, modifier: Modifier = Modifier) {
    val px = with(LocalDensity.current) { size.roundToPx() }
    val image = rememberMatrixImage(media, url?.takeIf { it.startsWith("mxc://") }?.let(MediaRef::fromMxcUrl), px, px)
    Box(
        modifier.size(size).clip(CircleShape).background(MaterialTheme.colorScheme.primaryContainer),
        contentAlignment = Alignment.Center,
    ) {
        if (image != null) {
            Image(image, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.size(size))
        } else {
            Text(
                initial(name),
                color = MaterialTheme.colorScheme.onPrimaryContainer,
                fontSize = (size.value * 0.42f).sp,
            )
        }
    }
}

internal fun initial(name: String): String =
    name.trimStart('@', '#', '!', '+').firstOrNull { it.isLetterOrDigit() }?.uppercaseChar()?.toString() ?: "?"

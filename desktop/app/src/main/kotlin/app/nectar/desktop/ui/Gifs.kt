package app.nectar.desktop.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.nectar.desktop.DesktopPrefs
import app.nectar.desktop.media.GifResult
import app.nectar.desktop.media.KlipyClient
import java.io.File
import java.net.HttpURLConnection
import java.net.URI
import java.util.Collections
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import org.jetbrains.skia.Bitmap
import org.jetbrains.skia.Codec
import org.jetbrains.skia.Data

/** Decoded frames of an animated image and how long each shows. */
class AnimatedFrames(val frames: List<ImageBitmap>, val durationsMillis: List<Int>)

/** Keeps a few recently shown GIFs decoded, so scrolling back doesn't re-decode. */
private object FrameCache {
    private val map: MutableMap<String, AnimatedFrames> = Collections.synchronizedMap(
        object : LinkedHashMap<String, AnimatedFrames>(16, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, AnimatedFrames>?) = size > 12
        },
    )
    operator fun get(key: String) = map[key]
    operator fun set(key: String, value: AnimatedFrames) { map[key] = value }
}

/** Frames take width × height × 4 bytes each; past this a GIF shows its first frame only. */
private const val MAX_DECODED_BYTES = 96L * 1024 * 1024

/**
 * Decodes every frame of an animated GIF/WebP with Skia. Null for a still
 * image or one too big to hold in memory; show it as a still then.
 */
fun decodeAnimated(bytes: ByteArray): AnimatedFrames? {
    val codec = Codec.makeFromData(Data.makeFromBytes(bytes))
    val count = codec.frameCount
    if (count <= 1) return null
    val info = codec.imageInfo
    if (count.toLong() * info.width * info.height * 4 > MAX_DECODED_BYTES) return null
    val infos = codec.framesInfo
    val bitmap = Bitmap()
    bitmap.allocPixels(info)
    val frames = ArrayList<ImageBitmap>(count)
    val durations = ArrayList<Int>(count)
    for (i in 0 until count) {
        // The bitmap still holds frame i-1, which Skia can build frame i on.
        val prior = if (i == 0 || infos[i].requiredFrame == -1) -1 else i - 1
        codec.readPixels(bitmap, i, prior)
        // makeFromBitmap copies a mutable bitmap, so each frame keeps its own pixels.
        frames.add(org.jetbrains.skia.Image.makeFromBitmap(bitmap).toComposeImageBitmap())
        // Browsers treat 0-10 ms frames as 100 ms; do the same.
        durations.add(infos[i].duration.let { if (it <= 10) 100 else it })
    }
    bitmap.close()
    return AnimatedFrames(frames, durations)
}

/**
 * Shows an animated image, playing while on screen. [load] fetches the file;
 * a still (or undecodable) image falls back to its first frame.
 */
@Composable
fun AnimatedImage(
    key: String,
    load: suspend () -> ByteArray,
    contentDescription: String?,
    modifier: Modifier = Modifier,
    playing: Boolean = true,
    contentScale: ContentScale = ContentScale.Fit,
) {
    // Paused, only the first frame is decoded: a grid of stills stays light.
    val animate = playing
    val decoded by produceState<Any?>(if (animate) FrameCache[key] else null, key, animate) {
        if (value != null) return@produceState
        value = withContext(Dispatchers.Default) {
            runCatching {
                val bytes = load()
                (if (animate) decodeAnimated(bytes)?.also { FrameCache[key] = it } else null)
                    ?: org.jetbrains.skia.Image.makeFromEncoded(bytes).toComposeImageBitmap()
            }.getOrNull()
        }
    }
    when (val d = decoded) {
        is AnimatedFrames -> {
            var index by remember(d) { mutableIntStateOf(0) }
            LaunchedEffect(d, playing) {
                while (playing) {
                    delay(d.durationsMillis[index].toLong())
                    index = (index + 1) % d.frames.size
                }
            }
            Image(d.frames[index], contentDescription, modifier, contentScale = contentScale)
        }
        is ImageBitmap -> Image(d, contentDescription, modifier, contentScale = contentScale)
        else -> Box(modifier.background(MaterialTheme.colorScheme.surface), contentAlignment = Alignment.Center) {
            CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
        }
    }
}

/** Plain HTTPS download for GIF search results (public CDN files). */
suspend fun download(url: String): ByteArray = withContext(Dispatchers.IO) {
    val conn = URI(url).toURL().openConnection() as HttpURLConnection
    try {
        conn.connectTimeout = 10_000
        conn.readTimeout = 20_000
        conn.inputStream.use { it.readBytes() }
    } finally {
        conn.disconnect()
    }
}

/** Saves a picked GIF to a temp file for upload. */
suspend fun downloadGif(gif: GifResult): File = withContext(Dispatchers.IO) {
    val name = gif.title.replace(Regex("[^A-Za-z0-9 _-]"), "").trim().take(40).ifBlank { "gif" }.replace(' ', '-')
    File.createTempFile("$name-", ".gif").apply {
        deleteOnExit()
        writeBytes(download(gif.full.url))
    }
}

/** One stable id per install for KLIPY's customer_id (needed for its recents; carries nothing personal). */
private val customerId: String by lazy {
    val prefs = java.util.prefs.Preferences.userRoot().node("app/nectar/desktop")
    prefs.get("klipy_customer", null) ?: UUID.randomUUID().toString().also {
        runCatching { prefs.put("klipy_customer", it); prefs.flush() }
    }
}

/**
 * GIF search: trending first, then results as you type (debounced).
 * Previews are stills until hovered, which keeps memory and bandwidth down.
 */
@Composable
fun GifPickerDialog(onPick: (GifResult) -> Unit, onOpenSettings: () -> Unit, onDismiss: () -> Unit) {
    val key = DesktopPrefs.klipyKey
    var query by remember { mutableStateOf("") }
    var results by remember { mutableStateOf<List<GifResult>>(emptyList()) }
    var nextPage by remember { mutableStateOf<Int?>(null) }
    var loading by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val client = remember(key) { key?.let { KlipyClient(it, customerId) } }
    val grid = rememberLazyGridState()

    LaunchedEffect(client, query) {
        val c = client ?: return@LaunchedEffect
        if (query.isNotEmpty()) delay(400)
        loading = true
        error = null
        runCatching { withContext(Dispatchers.IO) { c.search(query) } }
            .onSuccess { results = it.results; nextPage = it.nextPage; grid.scrollToItem(0) }
            .onFailure { error = it.message ?: "GIF search failed." }
        loading = false
    }
    // Load more near the end.
    LaunchedEffect(client, query, results.size) {
        val c = client ?: return@LaunchedEffect
        snapshotFlow { grid.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0 }.collect { last ->
            val page = nextPage
            if (!loading && page != null && last >= results.size - 6) {
                loading = true
                runCatching { withContext(Dispatchers.IO) { c.search(query, page) } }
                    .onSuccess { more -> results = results + more.results.filter { r -> results.none { it.id == r.id } }; nextPage = more.nextPage }
                loading = false
            }
        }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Send a GIF") },
        text = {
            Column(Modifier.width(560.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (client == null) {
                    Text(
                        "GIF search needs a free KLIPY API key (Google closed Tenor's API in 2026). " +
                            "Add one in Settings → GIFs and sending. You can still send GIF files from your PC with the paperclip.",
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    return@Column
                }
                OutlinedTextField(
                    value = query,
                    onValueChange = { query = it },
                    singleLine = true,
                    placeholder = { Text("Search KLIPY") },
                    modifier = Modifier.fillMaxWidth(),
                )
                error?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
                Box(Modifier.fillMaxWidth().height(420.dp)) {
                    LazyVerticalGrid(
                        columns = GridCells.Adaptive(130.dp),
                        state = grid,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                        modifier = Modifier.fillMaxSize(),
                    ) {
                        items(results, key = { it.id }) { gif -> GifTile(gif, 130.dp) { onPick(gif) } }
                    }
                    if (loading && results.isEmpty()) CircularProgressIndicator(Modifier.align(Alignment.Center))
                    if (!loading && results.isEmpty() && error == null) {
                        Text("No GIFs found.", Modifier.align(Alignment.Center), color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Powered by KLIPY", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Close") } },
        dismissButton = if (client == null) {
            { TextButton(onClick = onOpenSettings) { Text("Add a key") } }
        } else {
            null
        },
    )
}

@Composable
private fun GifTile(gif: GifResult, width: Dp, onClick: () -> Unit) {
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    var bytes by remember { mutableStateOf<ByteArray?>(null) }
    val ratio = if (gif.preview.width > 0 && gif.preview.height > 0) gif.preview.width.toFloat() / gif.preview.height else 1.3f
    Box(
        Modifier.width(width).aspectRatio(ratio.coerceIn(0.5f, 2.5f)).clip(RoundedCornerShape(6.dp))
            .hoverable(interaction).clickable(onClick = onClick),
    ) {
        AnimatedImage(
            key = gif.preview.url,
            load = { bytes ?: download(gif.preview.url).also { bytes = it } },
            contentDescription = gif.title,
            modifier = Modifier.fillMaxSize(),
            playing = hovered,
            contentScale = ContentScale.Crop,
        )
        if (hovered && gif.title.isNotBlank()) {
            Text(
                gif.title,
                maxLines = 1,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.inverseOnSurface,
                modifier = Modifier.align(Alignment.BottomStart).fillMaxWidth()
                    .background(MaterialTheme.colorScheme.inverseSurface.copy(alpha = 0.7f)).padding(horizontal = 4.dp, vertical = 2.dp),
            )
        }
    }
}

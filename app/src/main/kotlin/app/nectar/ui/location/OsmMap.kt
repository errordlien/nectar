package app.nectar.ui.location

import android.graphics.BitmapFactory
import android.util.LruCache
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Place
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import app.nectar.core.matrix.timeline.GeoPoint
import app.nectar.ui.shared.Tile
import app.nectar.ui.shared.latToY
import app.nectar.ui.shared.lonToX
import app.nectar.ui.shared.visibleTiles
import app.nectar.ui.shared.xToLon
import app.nectar.ui.shared.yToLat
import java.net.HttpURLConnection
import java.net.URL
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.pow
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext

/**
 * A small OpenStreetMap view: raster tiles drawn on a Canvas, no Google Play
 * services and no map SDK. Good enough for location bubbles and the picker.
 *
 * Tiles come from the OSM Foundation's public tile server, which allows light
 * use by apps that identify themselves (see the tile usage policy); results
 * are cached in memory for the session.
 */
@Composable
fun OsmMap(
    center: GeoPoint,
    zoom: Int,
    modifier: Modifier = Modifier,
    /** When set, dragging pans the map and reports the new centre. */
    onCenterChange: ((GeoPoint) -> Unit)? = null,
    showPin: Boolean = true,
) {
    var size by remember { mutableStateOf(IntSize.Zero) }
    val currentCenter by rememberUpdatedState(center)
    // Bumped whenever a tile arrives so the Canvas redraws.
    var loadedCount by remember { mutableIntStateOf(0) }
    val world = 256.0 * 2.0.pow(zoom)
    val cx = lonToX(center.longitude, world)
    val cy = latToY(center.latitude, world)

    val needed = remember(size, zoom, floor(cx / 256), floor(cy / 256)) { visibleTiles(cx, cy, size, zoom) }
    LaunchedEffect(needed) {
        coroutineScope {
            needed.filter { TileCache.get(it) == null }.forEach { tile ->
                launch {
                    if (TileCache.load(tile) != null) loadedCount++
                }
            }
        }
    }

    Box(
        modifier
            .onSizeChanged { size = it }
            .then(
                if (onCenterChange != null) {
                    Modifier.pointerInput(zoom) {
                        var x = 0.0
                        var y = 0.0
                        detectDragGestures(
                            onDragStart = {
                                x = lonToX(currentCenter.longitude, world)
                                y = latToY(currentCenter.latitude, world)
                            },
                        ) { change, drag ->
                            change.consume()
                            x = (x - drag.x).mod(world)
                            y = (y - drag.y).coerceIn(0.0, world)
                            onCenterChange(GeoPoint(yToLat(y, world), xToLon(x, world)))
                        }
                    }
                } else {
                    Modifier
                },
            ),
    ) {
        val placeholder = MaterialTheme.colorScheme.surfaceContainerHighest
        Canvas(Modifier.matchParentSize()) {
            drawRect(placeholder)
            // Reading the counter makes the Canvas redraw as tiles arrive.
            if (loadedCount < 0) return@Canvas
            val left = cx - this.size.width / 2
            val top = cy - this.size.height / 2
            needed.forEach { tile ->
                val image = TileCache.get(tile) ?: return@forEach
                drawImage(
                    image,
                    dstOffset = IntOffset((tile.drawX * 256 - left).toInt(), (tile.y * 256 - top).toInt()),
                    dstSize = androidx.compose.ui.unit.IntSize(256, 256),
                    srcOffset = IntOffset.Zero,
                    srcSize = androidx.compose.ui.unit.IntSize(image.width, image.height),
                )
            }
            center.accuracyMetres?.let { metres ->
                val metresPerPx = 156543.03392 * cos(center.latitude * PI / 180) / 2.0.pow(zoom)
                val r = (metres / metresPerPx).toFloat()
                if (r in 6f..this.size.minDimension) {
                    drawCircle(Color(0x332196F3), r, Offset(this.size.width / 2, this.size.height / 2))
                }
            }
        }
        if (showPin) {
            Icon(
                Icons.Filled.Place,
                contentDescription = null,
                tint = Color(0xFFE53935),
                // Tip of the pin on the centre point.
                modifier = Modifier.align(Alignment.Center).size(36.dp).offset(y = (-18).dp),
            )
        }
        Attribution(Modifier.align(Alignment.BottomEnd))
    }
}

@Composable
private fun Attribution(modifier: Modifier) {
    androidx.compose.material3.Text(
        "© OpenStreetMap",
        style = MaterialTheme.typography.labelSmall,
        color = Color.Black.copy(alpha = 0.7f),
        modifier = modifier.offset((-2).dp, (-2).dp),
    )
}

private object TileCache {
    private val cache = LruCache<String, ImageBitmap>(96)
    // The tile policy asks for at most a couple of parallel connections.
    private val permits = Semaphore(2)

    private fun key(t: Tile) = "${t.zoom}/${t.x}/${t.y}"

    fun get(t: Tile): ImageBitmap? = cache.get(key(t))

    suspend fun load(t: Tile): ImageBitmap? {
        val key = key(t)
        cache.get(key)?.let { return it }
        return permits.withPermit {
            withContext(Dispatchers.IO) {
                cache.get(key) ?: try {
                    val conn = URL("https://tile.openstreetmap.org/$key.png").openConnection() as HttpURLConnection
                    conn.setRequestProperty("User-Agent", "Nectar Matrix client (+https://github.com/errordlien/nectar)")
                    conn.connectTimeout = 10_000
                    conn.readTimeout = 15_000
                    conn.inputStream.use { BitmapFactory.decodeStream(it) }?.asImageBitmap()?.also { cache.put(key, it) }
                } catch (_: Exception) {
                    // Offline or refused: leave the placeholder; the next pan retries.
                    null
                }
            }
        }
    }
}

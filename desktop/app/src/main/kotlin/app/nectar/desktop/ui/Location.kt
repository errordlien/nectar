package app.nectar.desktop.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.MyLocation
import androidx.compose.material.icons.filled.Place
import androidx.compose.material.icons.filled.Remove
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.onPointerEvent
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import app.nectar.core.matrix.timeline.GeoPoint
import app.nectar.core.matrix.timeline.MessageBody
import app.nectar.desktop.isWindows
import java.awt.Desktop
import java.net.HttpURLConnection
import java.net.URI
import java.net.URLEncoder
import java.util.Collections
import java.util.concurrent.TimeUnit
import kotlin.math.PI
import kotlin.math.atan
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.pow
import kotlin.math.sinh
import kotlin.math.tan
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import org.json.JSONArray

/** Brisbane CBD: where the picker starts when there's nothing better. */
private val DEFAULT_CENTER = GeoPoint(-27.4698, 153.0251)
private const val USER_AGENT = "Nectar Matrix client for Windows (+https://github.com/errordlien/nectar)"

/** A location in a bubble: a small map, the label and a link to the full map. */
@Composable
fun LocationContent(body: MessageBody.Location) {
    val point = body.point
    Column(Modifier.width(280.dp)) {
        if (point != null) {
            OsmMap(
                point,
                zoom = 15,
                modifier = Modifier.fillMaxWidth().height(160.dp).clip(RoundedCornerShape(8.dp))
                    .clickable { openInBrowser(point.osmUrl()) },
            )
        }
        Text(
            "📍 " + (body.description ?: if (body.isSenderLocation) "Shared location" else "Dropped pin"),
            style = MaterialTheme.typography.bodyMedium,
            modifier = Modifier.padding(top = 4.dp),
        )
        if (point != null) {
            TextButton(onClick = { openInBrowser(point.osmUrl()) }, contentPadding = androidx.compose.foundation.layout.PaddingValues(0.dp)) {
                Text("Open in OpenStreetMap")
            }
        } else {
            Text(body.body, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

private fun openInBrowser(url: String) {
    runCatching { Desktop.getDesktop().browse(URI(url)) }
}

/**
 * Pick a place to send: drag or scroll the map, search for an address, or
 * ask Windows where this PC is. [onSend] gets the point, the label and
 * whether it's "my location" (Windows' fix) rather than a dropped pin.
 */
@Composable
fun LocationPickerDialog(onSend: (GeoPoint, String?, Boolean) -> Unit, onDismiss: () -> Unit) {
    val scope = rememberCoroutineScope()
    var center by remember { mutableStateOf(DEFAULT_CENTER) }
    var zoom by remember { mutableIntStateOf(13) }
    var label by remember { mutableStateOf("") }
    var query by remember { mutableStateOf("") }
    var status by remember { mutableStateOf<String?>(null) }
    var results by remember { mutableStateOf<List<Place>>(emptyList()) }
    // True while the centre is Windows' own fix, so it goes as "my location".
    var isMine by remember { mutableStateOf(false) }

    fun locateMe() {
        status = "Asking Windows for this PC's location…"
        scope.launch {
            val fix = windowsLocation()
            if (fix != null) {
                center = fix
                zoom = 16
                isMine = true
                status = fix.accuracyMetres?.let { "Your location (within about ${it.toInt()} m)" } ?: "Your location"
            } else {
                status = "Windows didn't give a location. Turn on Settings → Privacy & security → Location " +
                    "and \"Let desktop apps access your location\", or search instead."
            }
        }
    }

    fun search() {
        val q = query.trim()
        if (q.isEmpty()) return
        status = "Searching…"
        scope.launch {
            results = runCatching { searchPlaces(q) }.getOrElse { emptyList() }
            status = if (results.isEmpty()) "No places found for \"$q\"." else null
            results.firstOrNull()?.let { center = it.point; zoom = 16; isMine = false }
        }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Send a location") },
        text = {
            Column(Modifier.width(520.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    OutlinedTextField(
                        value = query,
                        onValueChange = { query = it },
                        singleLine = true,
                        placeholder = { Text("Search for a place or address") },
                        modifier = Modifier.weight(1f).onPreviewKeyEvent {
                            if (it.type == KeyEventType.KeyDown && (it.key == Key.Enter || it.key == Key.NumPadEnter)) {
                                search(); true
                            } else {
                                false
                            }
                        },
                    )
                    IconButton(onClick = ::search) { Icon(Icons.Default.Search, contentDescription = "Search") }
                    if (isWindows) IconButton(onClick = ::locateMe) { Icon(Icons.Default.MyLocation, contentDescription = "Use my location") }
                }
                if (results.size > 1) {
                    Column {
                        results.take(4).forEach { place ->
                            Text(
                                place.name,
                                style = MaterialTheme.typography.bodySmall,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(6.dp))
                                    .clickable { center = place.point; zoom = 16; isMine = false }
                                    .padding(vertical = 4.dp, horizontal = 6.dp),
                            )
                        }
                    }
                }
                Box {
                    OsmMap(
                        center,
                        zoom,
                        modifier = Modifier.fillMaxWidth().height(300.dp).clip(RoundedCornerShape(10.dp)),
                        onCenterChange = { center = it; isMine = false },
                        onZoomChange = { zoom = it },
                    )
                    Column(Modifier.align(Alignment.TopEnd).padding(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        FilledTonalIconButton(onClick = { zoom = (zoom + 1).coerceAtMost(MAX_ZOOM) }, modifier = Modifier.size(32.dp)) {
                            Icon(Icons.Default.Add, contentDescription = "Zoom in")
                        }
                        FilledTonalIconButton(onClick = { zoom = (zoom - 1).coerceAtLeast(MIN_ZOOM) }, modifier = Modifier.size(32.dp)) {
                            Icon(Icons.Default.Remove, contentDescription = "Zoom out")
                        }
                    }
                }
                Text(
                    status ?: "Drag the map to put the pin where you want. Scroll to zoom.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                OutlinedTextField(
                    value = label,
                    onValueChange = { label = it.take(200) },
                    singleLine = true,
                    placeholder = { Text("Label (optional)") },
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        },
        confirmButton = {
            TextButton(onClick = { onSend(center, label.ifBlank { null }, isMine) }) {
                Text(if (isMine) "Send my location" else "Send this pin")
            }
        },
        dismissButton = { OutlinedButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

private class Place(val name: String, val point: GeoPoint)

/**
 * Nominatim (OpenStreetMap's geocoder). Its usage policy allows light use
 * with an identifying User-Agent and no search-as-you-type, so this only
 * runs on Enter or the search button. Results lean towards Australia.
 */
private suspend fun searchPlaces(query: String): List<Place> = withContext(Dispatchers.IO) {
    val url = "https://nominatim.openstreetmap.org/search?format=jsonv2&limit=5&countrycodes=au&q=" +
        URLEncoder.encode(query, Charsets.UTF_8)
    var found = fetchPlaces(url)
    // Nothing in Australia: try worldwide.
    if (found.isEmpty()) found = fetchPlaces(url.replace("&countrycodes=au", ""))
    found
}

private fun fetchPlaces(url: String): List<Place> {
    val conn = URI(url).toURL().openConnection() as HttpURLConnection
    return try {
        conn.setRequestProperty("User-Agent", USER_AGENT)
        conn.connectTimeout = 10_000
        conn.readTimeout = 15_000
        val array = JSONArray(conn.inputStream.bufferedReader().use { it.readText() })
        (0 until array.length()).mapNotNull { i ->
            val o = array.optJSONObject(i) ?: return@mapNotNull null
            val lat = o.optString("lat").toDoubleOrNull() ?: return@mapNotNull null
            val lon = o.optString("lon").toDoubleOrNull() ?: return@mapNotNull null
            Place(o.optString("display_name"), GeoPoint(lat, lon))
        }
    } finally {
        conn.disconnect()
    }
}

/**
 * Asks Windows' location service through PowerShell's .NET
 * GeoCoordinateWatcher (no extra runtime needed). Null when location is off,
 * desktop apps aren't allowed it, or no fix comes within 15 seconds.
 */
private suspend fun windowsLocation(): GeoPoint? = withContext(Dispatchers.IO) {
    if (!isWindows) return@withContext null
    val script = """
        Add-Type -AssemblyName System.Device
        ${'$'}w = New-Object System.Device.Location.GeoCoordinateWatcher([System.Device.Location.GeoPositionAccuracy]::High)
        [void]${'$'}w.TryStart(${'$'}false, [TimeSpan]::FromSeconds(10))
        ${'$'}i = 0
        while (${'$'}w.Position.Location.IsUnknown -and ${'$'}i -lt 50) { Start-Sleep -Milliseconds 200; ${'$'}i++ }
        ${'$'}l = ${'$'}w.Position.Location
        if (-not ${'$'}l.IsUnknown) { [Console]::WriteLine(('{0};{1};{2}' -f ${'$'}l.Latitude.ToString([Globalization.CultureInfo]::InvariantCulture), ${'$'}l.Longitude.ToString([Globalization.CultureInfo]::InvariantCulture), ${'$'}l.HorizontalAccuracy.ToString([Globalization.CultureInfo]::InvariantCulture))) }
        ${'$'}w.Stop()
    """.trimIndent()
    runCatching {
        val process = ProcessBuilder("powershell.exe", "-NoProfile", "-NonInteractive", "-Command", script)
            .redirectErrorStream(true)
            .start()
        if (!process.waitFor(20, TimeUnit.SECONDS)) {
            process.destroyForcibly()
            return@runCatching null
        }
        val line = process.inputStream.bufferedReader().readLines().lastOrNull { it.count { c -> c == ';' } == 2 }
            ?: return@runCatching null
        val (lat, lon, acc) = line.trim().split(';')
        val la = lat.toDoubleOrNull() ?: return@runCatching null
        val lo = lon.toDoubleOrNull() ?: return@runCatching null
        GeoPoint(la, lo, acc.toDoubleOrNull()?.takeIf { it.isFinite() && it > 0 })
    }.getOrNull()
}

private const val MIN_ZOOM = 3
private const val MAX_ZOOM = 18

/**
 * A small OpenStreetMap view: raster tiles on a Canvas, like Android's. The
 * public tile server allows light use by apps that identify themselves;
 * tiles are cached in memory for the session.
 */
@OptIn(ExperimentalComposeUiApi::class)
@Composable
fun OsmMap(
    center: GeoPoint,
    zoom: Int,
    modifier: Modifier = Modifier,
    /** When set, dragging pans the map and reports the new centre. */
    onCenterChange: ((GeoPoint) -> Unit)? = null,
    /** When set, the mouse wheel zooms. */
    onZoomChange: ((Int) -> Unit)? = null,
    showPin: Boolean = true,
) {
    var size by remember { mutableStateOf(IntSize.Zero) }
    val currentCenter by rememberUpdatedState(center)
    val currentZoom by rememberUpdatedState(zoom)
    var loadedCount by remember { mutableIntStateOf(0) }
    val world = 256.0 * 2.0.pow(zoom)
    val cx = lonToX(center.longitude, world)
    val cy = latToY(center.latitude, world)

    val needed = remember(size, zoom, floor(cx / 256), floor(cy / 256)) { visibleTiles(cx, cy, size, zoom) }
    LaunchedEffect(needed) {
        coroutineScope {
            needed.filter { TileCache[it] == null }.forEach { tile ->
                launch { if (TileCache.load(tile) != null) loadedCount++ }
            }
        }
    }

    var m = modifier.onSizeChanged { size = it }
    if (onCenterChange != null) {
        m = m.pointerInput(zoom) {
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
    }
    if (onZoomChange != null) {
        m = m.onPointerEvent(PointerEventType.Scroll) { e ->
            val dy = e.changes.firstOrNull()?.scrollDelta?.y ?: 0f
            if (dy != 0f) onZoomChange((currentZoom + if (dy < 0) 1 else -1).coerceIn(MIN_ZOOM, MAX_ZOOM))
        }
    }

    Box(m) {
        val placeholder = MaterialTheme.colorScheme.surfaceContainerHighest
        Canvas(Modifier.matchParentSize()) {
            drawRect(placeholder)
            if (loadedCount < 0) return@Canvas
            val left = cx - this.size.width / 2
            val top = cy - this.size.height / 2
            needed.forEach { tile ->
                val image = TileCache[tile] ?: return@forEach
                drawImage(
                    image,
                    srcOffset = IntOffset.Zero,
                    srcSize = IntSize(image.width, image.height),
                    dstOffset = IntOffset((tile.drawX * 256 - left).toInt(), (tile.y * 256 - top).toInt()),
                    dstSize = IntSize(256, 256),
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
                modifier = Modifier.align(Alignment.Center).size(36.dp).offset(y = (-18).dp),
            )
        }
        Text(
            "© OpenStreetMap",
            style = MaterialTheme.typography.labelSmall,
            color = Color.Black.copy(alpha = 0.7f),
            modifier = Modifier.align(Alignment.BottomEnd).offset((-2).dp, (-2).dp),
        )
    }
}

private data class Tile(val zoom: Int, val x: Int, val y: Int, val drawX: Int)

private fun visibleTiles(cx: Double, cy: Double, size: IntSize, zoom: Int): List<Tile> {
    if (size.width == 0 || size.height == 0) return emptyList()
    val n = 1 shl zoom
    val x0 = floor((cx - size.width / 2.0) / 256).toInt()
    val x1 = floor((cx + size.width / 2.0) / 256).toInt()
    val y0 = floor((cy - size.height / 2.0) / 256).toInt().coerceAtLeast(0)
    val y1 = floor((cy + size.height / 2.0) / 256).toInt().coerceAtMost(n - 1)
    return buildList { for (y in y0..y1) for (x in x0..x1) add(Tile(zoom, x.mod(n), y, x)) }
}

private fun lonToX(lon: Double, world: Double) = (lon + 180.0) / 360.0 * world
private fun latToY(lat: Double, world: Double): Double {
    val r = lat.coerceIn(-85.0511, 85.0511) * PI / 180
    return (1 - ln(tan(r) + 1 / cos(r)) / PI) / 2 * world
}
private fun xToLon(x: Double, world: Double) = x / world * 360.0 - 180.0
private fun yToLat(y: Double, world: Double) = atan(sinh(PI * (1 - 2 * y / world))) * 180 / PI

private object TileCache {
    private val cache: MutableMap<String, ImageBitmap> = Collections.synchronizedMap(
        object : LinkedHashMap<String, ImageBitmap>(64, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, ImageBitmap>?) = size > 160
        },
    )
    // The tile policy asks for at most a couple of parallel connections.
    private val permits = Semaphore(2)

    private fun key(t: Tile) = "${t.zoom}/${t.x}/${t.y}"

    operator fun get(t: Tile): ImageBitmap? = cache[key(t)]

    suspend fun load(t: Tile): ImageBitmap? {
        val key = key(t)
        cache[key]?.let { return it }
        return permits.withPermit {
            withContext(Dispatchers.IO) {
                cache[key] ?: try {
                    val conn = URI("https://tile.openstreetmap.org/$key.png").toURL().openConnection() as HttpURLConnection
                    conn.setRequestProperty("User-Agent", USER_AGENT)
                    conn.connectTimeout = 10_000
                    conn.readTimeout = 15_000
                    val bytes = conn.inputStream.use { it.readBytes() }
                    org.jetbrains.skia.Image.makeFromEncoded(bytes).toComposeImageBitmap().also { cache[key] = it }
                } catch (_: Exception) {
                    null
                }
            }
        }
    }
}

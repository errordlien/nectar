package app.nectar.ui.location

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Build
import android.os.CancellationSignal
import android.os.Looper
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.MyLocation
import androidx.compose.material.icons.filled.Remove
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SmallFloatingActionButton
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.content.ContextCompat
import androidx.core.net.toUri
import app.nectar.core.matrix.timeline.GeoPoint
import java.util.concurrent.Executor

/** Where the map starts before we have a fix (Brisbane CBD). */
private val DEFAULT_CENTER = GeoPoint(-27.4698, 153.0251)

/**
 * Full-screen picker: centres on your position once Android gives one; drag
 * the map to drop the pin somewhere else instead. Uses the platform
 * LocationManager, so it works without Google Play services.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LocationPickerDialog(
    onSend: (point: GeoPoint, isSenderLocation: Boolean, description: String?) -> Unit,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    var granted by remember { mutableStateOf(hasLocationPermission(context)) }
    var myLocation by remember { mutableStateOf<GeoPoint?>(null) }
    var center by remember { mutableStateOf(DEFAULT_CENTER) }
    var zoom by remember { mutableIntStateOf(15) }
    // False while the pin follows your position; true once you drag it.
    var pinned by remember { mutableStateOf(false) }
    var description by rememberSaveable { mutableStateOf("") }
    var refresh by remember { mutableIntStateOf(0) }

    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { result ->
        granted = result.values.any { it }
    }
    LaunchedEffect(Unit) {
        if (!granted) {
            permission.launch(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION))
        }
    }
    DisposableEffect(granted, refresh) {
        if (!granted) return@DisposableEffect onDispose { }
        val cancel = requestLocation(context) { fix ->
            myLocation = fix
            if (!pinned) center = fix.copy()
        }
        onDispose { cancel() }
    }

    // Full screen and edge to edge like the rest of the app: the Scaffold pads for
    // the system bars, and imePadding keeps the description field above the keyboard.
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        Scaffold(
            modifier = Modifier.imePadding(),
            topBar = {
                TopAppBar(
                    navigationIcon = { IconButton(onClick = onDismiss) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") } },
                    title = { Text("Send location") },
                )
            },
        ) { padding ->
            Column(Modifier.padding(padding).fillMaxSize()) {
                Box(Modifier.weight(1f).fillMaxWidth()) {
                    OsmMap(
                        center = if (pinned) center.copy(accuracyMetres = null) else center,
                        zoom = zoom,
                        onCenterChange = {
                            pinned = true
                            center = it
                        },
                        modifier = Modifier.fillMaxSize(),
                    )
                    Column(
                        Modifier.align(Alignment.TopEnd).padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        SmallFloatingActionButton(onClick = { zoom = (zoom + 1).coerceAtMost(19) }) { Icon(Icons.Filled.Add, "Zoom in") }
                        SmallFloatingActionButton(onClick = { zoom = (zoom - 1).coerceAtLeast(3) }) { Icon(Icons.Filled.Remove, "Zoom out") }
                        SmallFloatingActionButton(onClick = {
                            if (!granted) {
                                permission.launch(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION))
                            } else {
                                pinned = false
                                myLocation?.let { center = it }
                                refresh++
                            }
                        }) { Icon(Icons.Filled.MyLocation, "My location") }
                    }
                }
                Column(
                    Modifier.fillMaxWidth().navigationBarsPadding().padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    val status = when {
                        pinned -> "Pinned location. Drag the map to move the pin."
                        myLocation != null -> myLocation?.accuracyMetres?.let { "Your location, accurate to about ${it.toInt()} m" } ?: "Your location"
                        granted -> "Finding your location… or drag the map to drop a pin."
                        else -> "Location permission is off. Drag the map to drop a pin."
                    }
                    Text(status, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    OutlinedTextField(
                        value = description,
                        onValueChange = { description = it.take(100) },
                        placeholder = { Text("Label (optional)") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    val canSend = pinned || myLocation != null
                    Button(
                        onClick = {
                            val sendingMine = !pinned
                            val point = if (sendingMine) myLocation ?: return@Button else center.copy(accuracyMetres = null)
                            onSend(point, sendingMine, description.takeIf { it.isNotBlank() })
                        },
                        enabled = canSend,
                        modifier = Modifier.fillMaxWidth(),
                    ) { Text(if (pinned) "Send pinned location" else "Send your current location") }
                }
            }
        }
    }
}

/** Opens a location in whatever map app is installed (OsmAnd, Organic Maps, Google Maps…), else the browser. */
fun openLocation(context: Context, point: GeoPoint, label: String?) {
    val lat = point.latitude
    val lon = point.longitude
    val q = "$lat,$lon" + (label?.let { "(${android.net.Uri.encode(it)})" } ?: "")
    val geo = Intent(Intent.ACTION_VIEW, "geo:$lat,$lon?q=$q".toUri())
    try {
        context.startActivity(Intent.createChooser(geo, "Open location"))
    } catch (_: Exception) {
        runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, point.osmUrl().toUri())) }
    }
}

private fun hasLocationPermission(context: Context): Boolean =
    listOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION).any {
        ContextCompat.checkSelfPermission(context, it) == PackageManager.PERMISSION_GRANTED
    }

private fun Location.toPoint() = GeoPoint(latitude, longitude, if (hasAccuracy()) accuracy.toDouble() else null)

/**
 * Reports the freshest last-known fix straight away, then one current fix.
 * Returns a canceller.
 */
@SuppressLint("MissingPermission")
private fun requestLocation(context: Context, onFix: (GeoPoint) -> Unit): () -> Unit {
    val lm = context.getSystemService(LocationManager::class.java) ?: return {}
    val enabled = lm.getProviders(true)
    try {
        enabled.mapNotNull { runCatching { lm.getLastKnownLocation(it) }.getOrNull() }
            .maxByOrNull { it.time }
            ?.let { onFix(it.toPoint()) }
    } catch (_: SecurityException) {
        return {}
    }
    val provider = when {
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && LocationManager.FUSED_PROVIDER in enabled -> LocationManager.FUSED_PROVIDER
        LocationManager.GPS_PROVIDER in enabled -> LocationManager.GPS_PROVIDER
        LocationManager.NETWORK_PROVIDER in enabled -> LocationManager.NETWORK_PROVIDER
        else -> enabled.firstOrNull { it != LocationManager.PASSIVE_PROVIDER } ?: return {}
    }
    val main: Executor = ContextCompat.getMainExecutor(context)
    return try {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val signal = CancellationSignal()
            lm.getCurrentLocation(provider, signal, main) { location -> location?.let { onFix(it.toPoint()) } }
            ({ signal.cancel() })
        } else {
            val listener = LocationListener { onFix(it.toPoint()) }
            @Suppress("DEPRECATION")
            lm.requestSingleUpdate(provider, listener, Looper.getMainLooper())
            ({ lm.removeUpdates(listener) })
        }
    } catch (_: Exception) {
        {}
    }
}

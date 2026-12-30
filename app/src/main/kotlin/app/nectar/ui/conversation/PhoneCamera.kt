package app.nectar.ui.conversation

import android.content.ActivityNotFoundException
import android.content.ContentResolver
import android.content.ContentUris
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import android.util.Log
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.core.app.NotificationManagerCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * The phone's own camera app, opened the way the home screen does, so every
 * mode, resolution and HDR setting works. (Asking it for one picture, with
 * ACTION_IMAGE_CAPTURE, gets a cut-down version.) That way it hands nothing
 * back, so what it saved to the gallery meanwhile is picked up on return and
 * put in the message box of the chat it was opened from.
 *
 * Needs full photo access. The returned function takes what to do if the
 * phone has no camera app to open.
 */
@Composable
internal fun rememberPhoneCamera(
    /** The chat is open and can take files. */
    ready: Boolean,
    /** The open chat's room. */
    room: () -> String?,
    onTaken: (Uri) -> Unit,
): (onUnavailable: () -> Unit) -> Unit {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val currentRoom by rememberUpdatedState(room)
    val taken by rememberUpdatedState(onTaken)
    /** The chat the camera was opened from, until its shots are in. Saved: camera apps often push Nectar out of memory. */
    var tripRoom by rememberSaveable { mutableStateOf<String?>(null) }
    /** The newest thing in the gallery that isn't from this trip, or is already in the message box. */
    var newestSeen by rememberSaveable { mutableStateOf(0L) }
    // Already on a trip when this is created: Nectar was closed, or its lock came down, meanwhile.
    var left by remember { mutableStateOf(tripRoom != null) }
    var back by remember { mutableStateOf(false) }

    // Its result says nothing. Opening it for one gives you time to shoot before the app lock closes.
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { }

    val lifecycle = LocalLifecycleOwner.current.lifecycle
    DisposableEffect(lifecycle) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP) {
                left = true
                back = false
            } else if (event == Lifecycle.Event.ON_RESUME && left) {
                back = true
            }
        }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }

    LaunchedEffect(back, ready) {
        val from = tripRoom
        if (!back || !ready || from == null) return@LaunchedEffect
        // Night shots and long videos can take a few seconds to reach the gallery.
        repeat(LOOKS) {
            if (currentRoom() != from) return@repeat
            val found = withContext(Dispatchers.IO) { runCatching { CameraRoll.since(context.contentResolver, newestSeen) }.getOrDefault(emptyList()) }
            if (currentRoom() == from) {
                found.forEach { shot ->
                    newestSeen = maxOf(newestSeen, shot.id)
                    taken(shot.uri)
                }
            }
            delay(LOOK_AGAIN_MS)
        }
        tripRoom = null
    }

    return { onUnavailable ->
        scope.launch {
            val newest = withContext(Dispatchers.IO) { runCatching { CameraRoll.newestId(context.contentResolver) }.getOrNull() }
            val from = currentRoom()
            if (newest == null || from == null) {
                onUnavailable()
                return@launch
            }
            newestSeen = newest
            left = false
            back = false
            tripRoom = from
            PhoneCameraService.start(context, newest)
            // The banner is a notification. Without those, say it once.
            if (!NotificationManagerCompat.from(context).areNotificationsEnabled()) {
                Toast.makeText(context, "Go back when you're done. Your shots will be in the message box.", Toast.LENGTH_LONG).show()
            }
            try {
                launcher.launch(Intent(MediaStore.INTENT_ACTION_STILL_IMAGE_CAMERA))
            } catch (e: ActivityNotFoundException) {
                Log.w(TAG, "No camera app", e)
                PhoneCameraService.stop(context)
                tripRoom = null
                onUnavailable()
            } catch (e: SecurityException) {
                Log.w(TAG, "The camera app won't open for us", e)
                PhoneCameraService.stop(context)
                tripRoom = null
                onUnavailable()
            }
        }
    }
}

private const val TAG = "PhoneCamera"
private const val LOOKS = 10
private const val LOOK_AGAIN_MS = 1_000L

/** What camera apps saved to the gallery. */
internal object CameraRoll {

    class Shot(val id: Long, val uri: Uri)

    val gallery: Uri = MediaStore.Files.getContentUri("external")
    private const val IS_MEDIA =
        "${MediaStore.Files.FileColumns.MEDIA_TYPE} IN (${MediaStore.Files.FileColumns.MEDIA_TYPE_IMAGE}, ${MediaStore.Files.FileColumns.MEDIA_TYPE_VIDEO})"

    /** Ids only go up, and unlike dates they don't depend on the clock. 0 for an empty gallery. */
    fun newestId(resolver: ContentResolver): Long =
        resolver.query(gallery, arrayOf(MediaStore.Files.FileColumns._ID), IS_MEDIA, null, "${MediaStore.Files.FileColumns._ID} DESC")
            ?.use { if (it.moveToFirst()) it.getLong(0) else 0L }
            ?: error("The gallery didn't answer")

    /** Finished shots newer than [id], oldest first. */
    fun since(resolver: ContentResolver, id: Long): List<Shot> {
        // Camera apps save under DCIM. So do screenshots, on some phones.
        val folder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            MediaStore.MediaColumns.RELATIVE_PATH
        } else {
            @Suppress("DEPRECATION")
            MediaStore.MediaColumns.DATA
        }
        val inDcim = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) "DCIM/%" else "%/DCIM/%"
        return resolver.query(
            gallery,
            arrayOf(MediaStore.Files.FileColumns._ID, MediaStore.Files.FileColumns.MEDIA_TYPE, folder, MediaStore.Files.FileColumns.MIME_TYPE),
            "$IS_MEDIA AND ${MediaStore.Files.FileColumns._ID} > ? AND $folder LIKE ?",
            arrayOf("$id", inDcim),
            "${MediaStore.Files.FileColumns._ID} ASC",
        )?.use { cursor ->
            buildList {
                while (cursor.moveToNext()) {
                    val path = cursor.getString(2).orEmpty()
                    val type = cursor.getString(3).orEmpty()
                    // A raw file comes with a JPEG of the same shot, and few apps can open it.
                    if (path.contains("screenshot", ignoreCase = true) || type.contains("dng", ignoreCase = true)) continue
                    val shotId = cursor.getLong(0)
                    val isVideo = cursor.getInt(1) == MediaStore.Files.FileColumns.MEDIA_TYPE_VIDEO
                    val collection = if (isVideo) MediaStore.Video.Media.EXTERNAL_CONTENT_URI else MediaStore.Images.Media.EXTERNAL_CONTENT_URI
                    add(Shot(shotId, ContentUris.withAppendedId(collection, shotId)))
                }
            }
        }.orEmpty()
    }
}

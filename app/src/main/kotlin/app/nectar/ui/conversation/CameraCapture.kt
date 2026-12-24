package app.nectar.ui.conversation

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.ExifInterface
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID

/** Opens the phone's own camera app; what it takes comes straight back to the message box. */
internal class Camera(val takePhoto: () -> Unit, val recordVideo: () -> Unit)

/**
 * The camera for a chat's message box, or null on a device without one.
 * [onCaptured] gets the file and its type once the chat is [ready].
 *
 * The camera app can push Nectar out of memory, and a long video outlasts the
 * app lock's grace period, so what's being taken is kept in saved state and
 * handed over when the chat is back.
 */
@Composable
internal fun rememberCamera(ready: Boolean, onCaptured: (File, String) -> Unit, onNotice: (String) -> Unit): Camera? {
    val context = LocalContext.current
    /** Where the camera app is saving, until it's in the message box. */
    var path by rememberSaveable { mutableStateOf<String?>(null) }
    var isVideo by rememberSaveable { mutableStateOf(false) }
    var taken by rememberSaveable { mutableStateOf(false) }

    fun discard() {
        path?.let { File(it).parentFile?.deleteRecursively() }
        path = null
        taken = false
    }
    fun finished(success: Boolean) {
        val file = path?.let(::File) ?: return
        if (success && file.length() > 0) {
            taken = true
        } else {
            discard()
            if (success) onNotice("The camera app didn't hand anything over. Try again, or attach it from your photos.")
        }
    }
    val photo = rememberLauncherForActivityResult(TakePhoto()) { finished(it) }
    val video = rememberLauncherForActivityResult(RecordVideo()) { finished(it) }

    fun open() {
        try {
            val file = CameraFiles.create(context, isVideo)
            path = file.path
            taken = false
            (if (isVideo) video else photo).launch(CameraFiles.uri(context, file))
        } catch (_: ActivityNotFoundException) {
            discard()
            onNotice("There's no camera app on this phone that Nectar can use.")
        } catch (e: Exception) {
            discard()
            onNotice("Couldn't open the camera: ${e.message ?: e}")
        }
    }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) open() else onNotice("Nectar needs camera access for this. You can allow it in Android's settings, under Apps > Nectar > Permissions.")
    }
    fun start(forVideo: Boolean) {
        isVideo = forVideo
        // Android refuses to open the camera app for an app that declares this
        // permission (Nectar does, for video calls) and doesn't hold it.
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) {
            open()
        } else {
            permission.launch(Manifest.permission.CAMERA)
        }
    }

    LaunchedEffect(ready, taken) {
        val file = path?.let(::File)
        if (!ready || !taken || file == null) return@LaunchedEffect
        path = null
        taken = false
        onCaptured(file, if (isVideo) "video/mp4" else "image/*")
    }

    val hasCamera = remember { context.packageManager.hasSystemFeature(PackageManager.FEATURE_CAMERA_ANY) }
    return if (hasCamera) Camera(takePhoto = { start(false) }, recordVideo = { start(true) }) else null
}

private class TakePhoto : ActivityResultContracts.TakePicture() {
    override fun createIntent(context: Context, input: Uri) = super.createIntent(context, input).letWriteTo(input)
}

private class RecordVideo : ActivityResultContracts.CaptureVideo() {
    override fun createIntent(context: Context, input: Uri) = super.createIntent(context, input).letWriteTo(input)
}

/** Lets the camera app write to [uri], and nothing else of Nectar's, without relying on Android to add this itself. */
private fun Intent.letWriteTo(uri: Uri): Intent = apply {
    clipData = ClipData.newRawUri(null, uri)
    addFlags(Intent.FLAG_GRANT_WRITE_URI_PERMISSION or Intent.FLAG_GRANT_READ_URI_PERMISSION)
}

internal object CameraFiles {
    /** In the cache; also in res/xml/file_paths.xml. */
    fun dir(context: Context) = File(context.cacheDir, "camera")

    /** An empty place for the camera app to save to, in a directory of its own like every waiting attachment. */
    fun create(context: Context, video: Boolean): File {
        val time = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.ROOT).format(Date())
        val parent = File(dir(context), UUID.randomUUID().toString()).apply { mkdirs() }
        return File(parent, if (video) "VID_$time.mp4" else "IMG_$time.jpg")
    }

    fun uri(context: Context, file: File): Uri = FileProvider.getUriForFile(context, "${context.packageName}.files", file)

    /**
     * Takes where it was taken out of a photo. Android's photo picker does this
     * for photos picked from the gallery; the camera app writes it in if its
     * location setting is on.
     */
    fun removeLocation(photo: File) {
        runCatching {
            val exif = ExifInterface(photo.path)
            val present = LOCATION_TAGS.filter { exif.getAttribute(it) != null }
            if (present.isEmpty()) return
            present.forEach { exif.setAttribute(it, null) }
            exif.saveAttributes()
        }
    }

    private val LOCATION_TAGS = listOf(
        ExifInterface.TAG_GPS_LATITUDE,
        ExifInterface.TAG_GPS_LATITUDE_REF,
        ExifInterface.TAG_GPS_LONGITUDE,
        ExifInterface.TAG_GPS_LONGITUDE_REF,
        ExifInterface.TAG_GPS_ALTITUDE,
        ExifInterface.TAG_GPS_ALTITUDE_REF,
        ExifInterface.TAG_GPS_DEST_LATITUDE,
        ExifInterface.TAG_GPS_DEST_LATITUDE_REF,
        ExifInterface.TAG_GPS_DEST_LONGITUDE,
        ExifInterface.TAG_GPS_DEST_LONGITUDE_REF,
        ExifInterface.TAG_GPS_AREA_INFORMATION,
        ExifInterface.TAG_GPS_PROCESSING_METHOD,
        ExifInterface.TAG_GPS_DATESTAMP,
        ExifInterface.TAG_GPS_TIMESTAMP,
    )
}

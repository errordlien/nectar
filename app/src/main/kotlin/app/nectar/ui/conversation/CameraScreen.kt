package app.nectar.ui.conversation

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import android.net.Uri
import android.text.format.DateUtils
import android.util.Log
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.video.FallbackStrategy
import androidx.camera.video.FileOutputOptions
import androidx.camera.video.Quality
import androidx.camera.video.QualitySelector
import androidx.camera.video.Recording
import androidx.camera.video.VideoRecordEvent
import androidx.camera.view.CameraController
import androidx.camera.view.LifecycleCameraController
import androidx.camera.view.PreviewView
import androidx.camera.view.video.AudioConfig
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.outlined.Cameraswitch
import androidx.compose.material.icons.outlined.FlashAuto
import androidx.compose.material.icons.outlined.FlashOff
import androidx.compose.material.icons.outlined.FlashOn
import androidx.compose.material.icons.outlined.Image
import androidx.compose.material.icons.outlined.PhotoCamera
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LocalLifecycleOwner
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Takes a finished photo or video and its type. */
internal typealias CaptureTarget = (file: File, type: String) -> Unit

/**
 * Nectar's own camera, over the whole screen: a photo or a video, then back
 * to the chat with it waiting in the message box. Laid out like WhatsApp's,
 * with the newest photos above the shutter. Needs the CAMERA permission.
 *
 * Videos are recorded in ordinary (8-bit SDR) colour, which every network and
 * phone can play, whatever the phone's camera app is set to.
 */
@Composable
internal fun CameraScreen(
    /** The chat this goes to, asked when a capture starts so switching chats meanwhile can't redirect it. Null if none is open. */
    target: () -> CaptureTarget?,
    /** Puts photos and videos from the strip in the message box, in the order they were tapped. */
    onPicked: (List<Uri>) -> Unit,
    /** Opens the rest of the gallery instead. */
    onGallery: () -> Unit,
    /** Opens the phone's own camera app instead, for night mode, 4K and the like. Null if it can't be used. */
    onPhoneCamera: (() -> Unit)?,
    onError: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val dismiss by rememberUpdatedState(onDismiss)
    val fail by rememberUpdatedState(onError)
    var isVideo by rememberSaveable { mutableStateOf(false) }
    var isFront by rememberSaveable { mutableStateOf(!hasLens(context, front = false)) }
    var flash by rememberSaveable { mutableStateOf(ImageCapture.FLASH_MODE_OFF) }
    var torch by remember { mutableStateOf(false) }
    var recording by remember { mutableStateOf<Recording?>(null) }
    var recordedMillis by remember { mutableLongStateOf(0L) }
    /** A photo is being saved, or a video finished off. */
    var saving by remember { mutableStateOf(false) }
    var hasMic by remember { mutableStateOf(isGranted(context, Manifest.permission.RECORD_AUDIO)) }
    val askForMic = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { hasMic = it }

    val controller = rememberCameraController {
        imageCaptureMode = ImageCapture.CAPTURE_MODE_MAXIMIZE_QUALITY
        videoCaptureQualitySelector = QualitySelector.from(Quality.FHD, FallbackStrategy.lowerQualityOrHigherThan(Quality.FHD))
    }
    LaunchedEffect(isVideo) { controller.setEnabledUseCases(if (isVideo) CameraController.VIDEO_CAPTURE else CameraController.IMAGE_CAPTURE) }
    LaunchedEffect(isFront) { controller.cameraSelector = lens(isFront) }
    LaunchedEffect(flash) { controller.imageCaptureFlashMode = flash }
    LaunchedEffect(torch, isFront, isVideo) { controller.enableTorch(torch && isVideo && !isFront) }

    val recent by produceState(emptyList<RecentMedia>()) {
        if (PhotoAccess.of(context) == PhotoAccess.None) return@produceState
        value = withContext(Dispatchers.IO) { runCatching { RecentMedia.load(context.contentResolver) }.getOrDefault(emptyList()) }
    }
    var chosen by remember { mutableStateOf(listOf<Uri>()) }
    fun addChosen() {
        if (chosen.isNotEmpty()) onPicked(chosen)
        chosen = emptyList()
    }

    // Turning the phone would restart the screen and cut the video short.
    val activity = LocalActivity.current
    val isRecording = recording != null
    DisposableEffect(activity, isRecording) {
        if (isRecording) activity?.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_LOCKED
        onDispose { if (isRecording) activity?.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED }
    }

    fun takePhoto() {
        val deliver = target() ?: return
        val file = CameraFiles.create(context, video = false)
        saving = true
        fun failed(e: Exception) {
            Log.w(TAG, "Couldn't take a photo", e)
            file.parentFile?.deleteRecursively()
            saving = false
            fail("Couldn't take the photo: ${e.message ?: e}")
        }
        try {
            controller.takePicture(
                ImageCapture.OutputFileOptions.Builder(file).build(),
                ContextCompat.getMainExecutor(context),
                object : ImageCapture.OnImageSavedCallback {
                    override fun onImageSaved(results: ImageCapture.OutputFileResults) {
                        deliver(file, "image/jpeg")
                        dismiss()
                    }

                    override fun onError(exception: ImageCaptureException) = failed(exception)
                },
            )
        } catch (e: IllegalStateException) {
            // The camera is still starting, or another app has it.
            failed(e)
        }
    }

    @SuppressLint("MissingPermission")
    fun startVideo() {
        val deliver = target() ?: return
        val file = CameraFiles.create(context, video = true)
        recordedMillis = 0
        try {
            recording = controller.startRecording(
                FileOutputOptions.Builder(file).build(),
                if (hasMic) AudioConfig.create(true) else AudioConfig.AUDIO_DISABLED,
                ContextCompat.getMainExecutor(context),
            ) { event ->
                when (event) {
                    is VideoRecordEvent.Status -> recordedMillis = event.recordingStats.recordedDurationNanos / 1_000_000
                    is VideoRecordEvent.Finalize -> {
                        recording = null
                        saving = false
                        // Leaving Nectar, or the app lock closing, ends it early; what there is still counts.
                        if (event.error in PLAYABLE && file.length() > 0) {
                            deliver(file, "video/mp4")
                            dismiss()
                        } else {
                            Log.w(TAG, "Recording failed with ${event.error}", event.cause)
                            file.parentFile?.deleteRecursively()
                            fail("Couldn't record the video. Try again.")
                        }
                    }
                }
            }
        } catch (e: IllegalStateException) {
            Log.w(TAG, "Couldn't start recording", e)
            file.parentFile?.deleteRecursively()
            fail("Couldn't start recording: ${e.message ?: e}")
        }
    }

    fun stopVideo() {
        saving = true
        recording?.stop()
    }

    Dialog(
        onDismissRequest = {
            when {
                saving -> Unit
                isRecording -> stopVideo()
                else -> onDismiss()
            }
        },
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false),
    ) {
        Box(Modifier.fillMaxSize().background(Color.Black)) {
            CameraPreview(controller, Modifier.fillMaxSize(), fill = false)
            Column(Modifier.fillMaxSize().safeDrawingPadding().padding(16.dp)) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    if (!isRecording) {
                        RoundButton({ Icon(Icons.Filled.Close, "Close camera", tint = Color.White) }, enabled = !saving, onClick = onDismiss)
                    }
                    Spacer(Modifier.weight(1f))
                    if (isRecording) {
                        Text(
                            DateUtils.formatElapsedTime(recordedMillis / 1000),
                            Modifier.background(Color.Red, CircleShape).padding(horizontal = 12.dp, vertical = 4.dp),
                            color = Color.White,
                        )
                        Spacer(Modifier.weight(1f))
                    }
                    if (!isRecording && onPhoneCamera != null) {
                        RoundButton({ Icon(Icons.Outlined.PhotoCamera, "Open your phone's camera app", tint = Color.White) }, enabled = !saving, onClick = onPhoneCamera)
                        Spacer(Modifier.width(12.dp))
                    }
                    if (!isFront) {
                        val on = if (isVideo) torch else flash != ImageCapture.FLASH_MODE_OFF
                        val automatic = !isVideo && flash == ImageCapture.FLASH_MODE_AUTO
                        RoundButton(
                            {
                                Icon(
                                    if (automatic) Icons.Outlined.FlashAuto else if (on) Icons.Outlined.FlashOn else Icons.Outlined.FlashOff,
                                    if (automatic) "Flash automatic" else if (on) "Flash on" else "Flash off",
                                    tint = Color.White,
                                )
                            },
                            enabled = !saving,
                        ) {
                            if (isVideo) {
                                torch = !torch
                            } else {
                                flash = when (flash) {
                                    ImageCapture.FLASH_MODE_OFF -> ImageCapture.FLASH_MODE_AUTO
                                    ImageCapture.FLASH_MODE_AUTO -> ImageCapture.FLASH_MODE_ON
                                    else -> ImageCapture.FLASH_MODE_OFF
                                }
                            }
                        }
                    }
                }
                Spacer(Modifier.weight(1f))
                if (isVideo && !hasMic) {
                    Text(
                        "No sound: Nectar doesn't have microphone access.",
                        Modifier.fillMaxWidth().padding(bottom = 12.dp),
                        color = Color.White,
                        style = MaterialTheme.typography.bodyMedium,
                        textAlign = TextAlign.Center,
                    )
                }
                if (!isRecording && recent.isNotEmpty()) {
                    LazyRow(Modifier.fillMaxWidth().padding(bottom = 16.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        items(recent, key = { it.uri.toString() }) { media ->
                            MediaTile(media, chosen.indexOf(media.uri), Modifier.height(72.dp)) {
                                if (!saving) chosen = if (media.uri in chosen) chosen - media.uri else chosen + media.uri
                            }
                        }
                    }
                }
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
                        if (!isRecording) {
                            RoundButton({ Icon(Icons.Outlined.Image, "Gallery", tint = Color.White) }, enabled = !saving, onClick = onGallery)
                        }
                    }
                    Shutter(isVideo, isRecording, saving) {
                        if (isRecording) {
                            stopVideo()
                        } else {
                            // Taking one more doesn't drop what's picked already.
                            addChosen()
                            if (isVideo) startVideo() else takePhoto()
                        }
                    }
                    Box(Modifier.weight(1f), contentAlignment = Alignment.CenterEnd) {
                        if (!isRecording && hasLens(context, front = true) && hasLens(context, front = false)) {
                            RoundButton({ Icon(Icons.Outlined.Cameraswitch, "Switch camera", tint = Color.White) }, enabled = !saving) { isFront = !isFront }
                        }
                    }
                }
                // Keeps its height, so the shutter doesn't jump when recording starts.
                Box(Modifier.fillMaxWidth().padding(top = 12.dp).heightIn(min = 48.dp), contentAlignment = Alignment.Center) {
                    when {
                        isRecording -> Unit
                        chosen.isNotEmpty() -> Button(
                            onClick = {
                                addChosen()
                                onDismiss()
                            },
                            enabled = !saving,
                        ) { Text("Add ${chosen.size}") }
                        else -> Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            ModeChip("Video", selected = isVideo, enabled = !saving) {
                                isVideo = true
                                if (!hasMic) askForMic.launch(Manifest.permission.RECORD_AUDIO)
                            }
                            ModeChip("Photo", selected = !isVideo, enabled = !saving) { isVideo = false }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun Shutter(isVideo: Boolean, isRecording: Boolean, saving: Boolean, onClick: () -> Unit) {
    val label = if (isRecording) "Stop recording" else if (isVideo) "Start recording" else "Take photo"
    Box(
        Modifier
            .size(76.dp)
            .border(4.dp, Color.White, CircleShape)
            .clip(CircleShape)
            .clickable(enabled = !saving, onClickLabel = label, role = Role.Button, onClick = onClick)
            .semantics { contentDescription = label },
        contentAlignment = Alignment.Center,
    ) {
        when {
            saving -> CircularProgressIndicator(Modifier.size(40.dp), color = Color.White)
            isRecording -> Box(Modifier.size(30.dp).background(Color.Red, RoundedCornerShape(6.dp)))
            else -> Box(Modifier.size(60.dp).background(if (isVideo) Color.Red else Color.White, CircleShape))
        }
    }
}

@Composable
private fun ModeChip(label: String, selected: Boolean, enabled: Boolean, onClick: () -> Unit) {
    FilterChip(
        selected = selected,
        enabled = enabled,
        onClick = onClick,
        label = { Text(label) },
        colors = FilterChipDefaults.filterChipColors(containerColor = Color.Black.copy(alpha = 0.5f), labelColor = Color.White),
    )
}

@Composable
private fun RoundButton(icon: @Composable () -> Unit, enabled: Boolean, onClick: () -> Unit) {
    IconButton(onClick, Modifier.background(Color.Black.copy(alpha = 0.4f), CircleShape), enabled = enabled, content = icon)
}

/** The first card of [MediaSheet]: what the camera sees, once Nectar may use it. */
@Composable
internal fun LiveCameraPreview(modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val controller = rememberCameraController {
        // Only looking.
        setEnabledUseCases(0)
        cameraSelector = lens(front = !hasLens(context, front = false))
    }
    CameraPreview(controller, modifier, fill = true)
}

@Composable
private fun CameraPreview(controller: LifecycleCameraController, modifier: Modifier, fill: Boolean) {
    AndroidView(
        factory = { context ->
            PreviewView(context).apply {
                // Drawn like any other view, so it can be a rounded card and sit under the buttons.
                implementationMode = PreviewView.ImplementationMode.COMPATIBLE
                scaleType = if (fill) PreviewView.ScaleType.FILL_CENTER else PreviewView.ScaleType.FIT_CENTER
                // Don't let the phone sleep while you're lining up a shot.
                keepScreenOn = !fill
                this.controller = controller
            }
        },
        onRelease = { it.controller = null },
        modifier = modifier,
    )
}

/** A camera that runs while this is on screen and Nectar is open. */
@Composable
private fun rememberCameraController(setUp: LifecycleCameraController.() -> Unit): LifecycleCameraController {
    val context = LocalContext.current
    val owner = LocalLifecycleOwner.current
    val controller = remember(context) { LifecycleCameraController(context).apply(setUp) }
    DisposableEffect(controller, owner) {
        controller.bindToLifecycle(owner)
        onDispose { controller.unbind() }
    }
    return controller
}

private fun lens(front: Boolean) = if (front) CameraSelector.DEFAULT_FRONT_CAMERA else CameraSelector.DEFAULT_BACK_CAMERA

private fun hasLens(context: Context, front: Boolean) =
    context.packageManager.hasSystemFeature(if (front) PackageManager.FEATURE_CAMERA_FRONT else PackageManager.FEATURE_CAMERA)

/** A camera facing either way. */
internal fun hasCamera(context: Context) = hasLens(context, front = false) || hasLens(context, front = true)

internal fun isGranted(context: Context, permission: String) =
    ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED

/** Ways a recording ends that leave a video you can play. */
private val PLAYABLE = setOf(
    VideoRecordEvent.Finalize.ERROR_NONE,
    VideoRecordEvent.Finalize.ERROR_SOURCE_INACTIVE,
    VideoRecordEvent.Finalize.ERROR_INSUFFICIENT_STORAGE,
)

private const val TAG = "Camera"

internal object CameraFiles {
    fun dir(context: Context) = File(context.cacheDir, "camera")

    /** Where to save the next shot, in a directory of its own like every waiting attachment. */
    fun create(context: Context, video: Boolean): File {
        val time = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.ROOT).format(Date())
        val parent = File(dir(context), UUID.randomUUID().toString()).apply { mkdirs() }
        return File(parent, if (video) "VID_$time.mp4" else "IMG_$time.jpg")
    }
}

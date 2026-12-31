package app.nectar.ui.media

import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.rememberTransformableState
import androidx.compose.foundation.gestures.transformable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Chat
import androidx.compose.material.icons.automirrored.outlined.OpenInNew
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.content.FileProvider
import app.nectar.core.matrix.media.MediaLoader
import app.nectar.core.matrix.media.MediaRef
import app.nectar.core.matrix.timeline.AttachmentKind
import app.nectar.core.matrix.timeline.MessageBody
import app.nectar.ui.share.OutgoingShare
import java.io.File
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Full-screen viewer for photos, GIFs and videos: pinch to zoom a photo,
 * double-tap to zoom in or reset, and share / save / open in another app.
 */
@Composable
fun MediaViewer(
    attachment: MessageBody.Attachment,
    download: suspend () -> File,
    onError: (String) -> Unit,
    onDismiss: () -> Unit,
    /** Goes to the message it's in; null when that's where it was opened from. */
    onShowInChat: (() -> Unit)? = null,
) {
    val context = LocalContext.current
    var bitmap by remember { mutableStateOf<ImageBitmap?>(null) }
    var file by remember { mutableStateOf<File?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var scale by remember { mutableFloatStateOf(1f) }
    var offset by remember { mutableStateOf(Offset.Zero) }
    val transform = rememberTransformableState { zoom, pan, _ ->
        scale = (scale * zoom).coerceIn(1f, 6f)
        offset = if (scale == 1f) Offset.Zero else offset + pan
    }
    LaunchedEffect(attachment.media) {
        try {
            val f = download()
            file = f
            if (attachment.isVideo) return@LaunchedEffect
            bitmap = withContext(Dispatchers.Default) { decodeLarge(f) }
            if (bitmap == null) error = "Couldn't show this image"
        } catch (e: kotlin.coroutines.cancellation.CancellationException) {
            throw e
        } catch (e: Exception) {
            error = "Couldn't load: ${e.message ?: e}"
        }
    }

    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        Box(Modifier.fillMaxSize().background(Color.Black)) {
            val b = bitmap
            val f = file
            val screenPx = LocalWindowInfo.current.containerSize.let { maxOf(it.width, it.height) }.coerceAtLeast(1)
            // Any size here: you opened this one on purpose.
            val animation = rememberAnimation(f?.path.orEmpty(), f != null && mayAnimate(attachment.mimetype, attachment.kind == AttachmentKind.Sticker), screenPx) {
                withContext(Dispatchers.IO) { f?.readBytes() }
            }
            val problem = error
            if (problem != null) {
                Text(problem, color = Color.White, textAlign = TextAlign.Center, modifier = Modifier.align(Alignment.Center).padding(32.dp))
            } else if (attachment.isVideo && f != null) {
                // Clear of the title bar and the caption, so its controls can be reached.
                Column(Modifier.fillMaxSize().safeDrawingPadding().padding(top = 48.dp)) {
                    VideoPlayer(
                        f,
                        attachment.isGif,
                        onError = { error = "Your phone can't play this video. Another app might: use the button at the top right." },
                        Modifier.fillMaxWidth().weight(1f),
                    )
                    attachment.caption?.let { Text(it, color = Color.White, modifier = Modifier.padding(16.dp)) }
                }
            } else if (b == null) {
                CircularProgressIndicator(Modifier.align(Alignment.Center), color = Color.White)
            } else {
                val description = attachment.caption ?: attachment.filename
                Box(
                    Modifier
                        .fillMaxSize()
                        .pointerInput(Unit) {
                            detectTapGestures(onDoubleTap = {
                                if (scale > 1f) {
                                    scale = 1f
                                    offset = Offset.Zero
                                } else {
                                    scale = 2.5f
                                }
                            })
                        }
                        .transformable(transform)
                        .graphicsLayer {
                            scaleX = scale
                            scaleY = scale
                            translationX = offset.x
                            translationY = offset.y
                        },
                ) {
                    if (animation != null) {
                        AnimatedImage(animation, description, crop = false, Modifier.fillMaxSize())
                    } else {
                        Image(b, description, Modifier.fillMaxSize(), contentScale = ContentScale.Fit)
                    }
                }
            }
            Column(Modifier.fillMaxWidth().background(Color.Black.copy(alpha = 0.5f)).safeDrawingPadding()) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = onDismiss) { Icon(Icons.Filled.Close, "Close", tint = Color.White) }
                    Text(
                        attachment.filename,
                        color = Color.White,
                        style = MaterialTheme.typography.titleSmall,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    onShowInChat?.let {
                        IconButton(onClick = it) { Icon(Icons.AutoMirrored.Outlined.Chat, "Show in chat", tint = Color.White) }
                    }
                    if (f != null) {
                        IconButton(onClick = {
                            if (!OutgoingShare.file(context, f, attachment.mimetype, attachment.caption)) onError("Couldn't open the share sheet")
                        }) { Icon(Icons.Outlined.Share, "Share", tint = Color.White) }
                        IconButton(onClick = {
                            val ok = saveToDevice(context, f, attachment.mimetype)
                            onError(if (ok) "Saved to your device" else "Couldn't save; try Share instead")
                        }) { Icon(Icons.Outlined.Download, "Save", tint = Color.White) }
                        IconButton(onClick = { openFile(context, f, attachment.mimetype) }) {
                            Icon(Icons.AutoMirrored.Outlined.OpenInNew, "Open in another app", tint = Color.White)
                        }
                    }
                }
            }
            attachment.caption?.takeUnless { attachment.isVideo }?.let {
                Text(
                    it,
                    color = Color.White,
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .fillMaxWidth()
                        .background(Color.Black.copy(alpha = 0.5f))
                        .safeDrawingPadding()
                        .padding(16.dp),
                )
            }
        }
    }
}

private fun uriFor(context: Context, file: File) =
    FileProvider.getUriForFile(context, "${context.packageName}.files", file)

/** Downloads an attachment into the cache so it can be shared or opened. */
suspend fun downloadToCache(context: Context, loader: MediaLoader, media: MediaRef, filename: String): File = withContext(Dispatchers.IO) {
    val dir = File(File(context.cacheDir, "shared"), UUID.randomUUID().toString()).apply { mkdirs() }
    File(dir, filename.replace('/', '_').ifBlank { "file" }).apply { writeBytes(loader.content(media)) }
}

/** Opens the file in whatever app handles its type. False if none does. */
fun openFile(context: Context, file: File, mimetype: String?): Boolean {
    val intent = Intent(Intent.ACTION_VIEW)
        .setDataAndType(uriFor(context, file), mimetype ?: "application/octet-stream")
        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
    return runCatching { context.startActivity(intent) }.isSuccess
}

/**
 * Copies into the shared Pictures / Movies / Download folder (Nectar
 * subfolder). Android 10+ only, where no storage permission is needed.
 */
fun saveToDevice(context: Context, file: File, mimetype: String?): Boolean {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return false
    val (collection, dir) = when {
        mimetype?.startsWith("image/") == true -> MediaStore.Images.Media.EXTERNAL_CONTENT_URI to Environment.DIRECTORY_PICTURES
        mimetype?.startsWith("video/") == true -> MediaStore.Video.Media.EXTERNAL_CONTENT_URI to Environment.DIRECTORY_MOVIES
        else -> MediaStore.Downloads.EXTERNAL_CONTENT_URI to Environment.DIRECTORY_DOWNLOADS
    }
    val values = ContentValues().apply {
        put(MediaStore.MediaColumns.DISPLAY_NAME, file.name)
        put(MediaStore.MediaColumns.MIME_TYPE, mimetype ?: "application/octet-stream")
        put(MediaStore.MediaColumns.RELATIVE_PATH, "$dir/Nectar")
    }
    return runCatching {
        val resolver = context.contentResolver
        val uri = resolver.insert(collection, values) ?: return false
        resolver.openOutputStream(uri)?.use { out -> file.inputStream().use { it.copyTo(out) } } ?: return false
        true
    }.getOrDefault(false)
}

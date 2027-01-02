package app.nectar.desktop.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.ChevronLeft
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.ZoomIn
import androidx.compose.material.icons.filled.ZoomOut
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isAltPressed
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.toSize
import androidx.compose.ui.window.DialogProperties
import app.nectar.core.matrix.media.MediaRef
import app.nectar.core.matrix.timeline.AttachmentKind
import app.nectar.core.matrix.timeline.MessageBody
import app.nectar.core.matrix.timeline.TimelineEntry
import app.nectar.ui.shared.formatDay
import app.nectar.ui.shared.formatTime
import io.github.kdroidfilter.composemediaplayer.VideoPlayerState
import kotlin.coroutines.cancellation.CancellationException
import kotlin.math.pow
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.jetbrains.skia.Codec
import org.jetbrains.skia.Data
import org.jetbrains.skia.Rect
import org.jetbrains.skia.Surface

/** Opens a picture or video message in the viewer. */
val LocalOpenImage = staticCompositionLocalOf<(TimelineEntry.Message) -> Unit> { {} }

/** The picture or video in this message, or null for anything the viewer doesn't show. */
internal fun TimelineEntry.Message.viewable(): MessageBody.Attachment? =
    (body as? MessageBody.Attachment)?.takeIf { it.kind == AttachmentKind.Image || it.kind == AttachmentKind.Sticker || it.isVideo }

/** Shows [message]'s picture or video over the whole window, with the chat's others ([images], oldest first) either side. */
@Composable
fun ImageViewer(
    message: TimelineEntry.Message,
    images: List<TimelineEntry.Message>,
    load: suspend (MediaRef) -> ByteArray,
    onShow: (TimelineEntry.Message) -> Unit,
    /** Asks where to save it, then tells the second argument how that goes. */
    onSave: (MessageBody.Attachment, (String) -> Unit) -> Unit,
    /** Opens it in Windows' default app. Returns what went wrong, if anything. */
    onOpenElsewhere: suspend (MessageBody.Attachment) -> String?,
    onDismiss: () -> Unit,
) {
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        ImageViewerContent(message, images, load, onShow, onSave, onOpenElsewhere, onDismiss)
    }
}

@Composable
internal fun ImageViewerContent(
    message: TimelineEntry.Message,
    images: List<TimelineEntry.Message>,
    load: suspend (MediaRef) -> ByteArray,
    onShow: (TimelineEntry.Message) -> Unit,
    onSave: (MessageBody.Attachment, (String) -> Unit) -> Unit,
    onOpenElsewhere: suspend (MessageBody.Attachment) -> String?,
    onDismiss: () -> Unit,
) {
    val picture = message.viewable() ?: return
    val scope = rememberCoroutineScope()
    val focus = remember { FocusRequester() }
    val zoom = remember(message.key) { ZoomState() }
    val openedAt = remember { System.nanoTime() }
    var status by remember(message.key) { mutableStateOf<String?>(null) }
    var player by remember(message.key) { mutableStateOf<VideoPlayerState?>(null) }
    // -1 once the message is gone from the chat (deleted, say): it stays open, on its own.
    val index = images.indexOfFirst { it.key == message.key }
    val previous = if (index > 0) images[index - 1] else null
    val next = if (index >= 0) images.getOrNull(index + 1) else null

    fun onKey(event: KeyEvent): Boolean {
        if (event.type != KeyEventType.KeyDown || event.isCtrlPressed || event.isAltPressed) return false
        when (event.key) {
            Key.DirectionLeft -> previous?.let(onShow)
            Key.DirectionRight -> next?.let(onShow)
            Key.Plus, Key.Equals, Key.NumPadAdd -> zoom.zoomBy(ZOOM_STEP)
            Key.Minus, Key.NumPadSubtract -> zoom.zoomBy(1 / ZOOM_STEP)
            Key.Zero, Key.NumPad0 -> zoom.reset()
            Key.Spacebar -> player?.toggle() ?: return false
            else -> return false
        }
        return true
    }

    // Again for each picture: a clicked arrow that is gone at the end takes the focus with it.
    LaunchedEffect(message.key) { runCatching { focus.requestFocus() } }
    Column(
        Modifier
            .fillMaxSize()
            .background(Color.Black.copy(alpha = 0.92f))
            .onPreviewKeyEvent(::onKey)
            .focusRequester(focus)
            .focusable(),
    ) {
        Row(Modifier.fillMaxWidth().padding(start = 20.dp, end = 8.dp, top = 8.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(
                    message.senderName ?: message.senderId,
                    color = Color.White,
                    style = MaterialTheme.typography.titleSmall,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    status ?: "${formatDay(message.timestampMillis)}, ${formatTime(message.timestampMillis)} · ${picture.filename}",
                    color = Color.White.copy(alpha = 0.7f),
                    style = MaterialTheme.typography.bodySmall,
                    maxLines = if (status == null) 1 else 3,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (!picture.isVideo) {
                ViewerButton(Icons.Default.ZoomOut, "Zoom out (-)", enabled = zoom.scale > 1f) { zoom.zoomBy(1 / ZOOM_STEP) }
                ViewerButton(Icons.Default.ZoomIn, "Zoom in (+)", enabled = zoom.scale < MAX_ZOOM) { zoom.zoomBy(ZOOM_STEP) }
            }
            ViewerButton(Icons.Default.Download, "Save…") { onSave(picture) { status = it } }
            ViewerButton(Icons.AutoMirrored.Filled.OpenInNew, "Open in another app") {
                scope.launch { status = onOpenElsewhere(picture) }
            }
            ViewerButton(Icons.Default.Close, "Close (Esc)", onClick = onDismiss)
        }
        Box(Modifier.weight(1f).fillMaxWidth()) {
            key(message.key) {
                if (picture.isVideo) {
                    VideoContent(picture, load, onPlayer = { player = it })
                } else {
                    Picture(picture, zoom, load, onClickBeside = {
                        // Not the second half of a double-click on the picture in the chat.
                        if (System.nanoTime() - openedAt > SETTLE_NANOS) onDismiss()
                    })
                }
            }
            if (previous != null) {
                Box(Modifier.align(Alignment.CenterStart).padding(12.dp)) {
                    ViewerButton(Icons.Default.ChevronLeft, "Previous picture (←)", raised = true) { onShow(previous) }
                }
            }
            if (next != null) {
                Box(Modifier.align(Alignment.CenterEnd).padding(12.dp)) {
                    ViewerButton(Icons.Default.ChevronRight, "Next picture (→)", raised = true) { onShow(next) }
                }
            }
        }
        picture.caption?.takeIf { it.isNotBlank() }?.let {
            Text(
                it,
                color = Color.White,
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier
                    .align(Alignment.CenterHorizontally)
                    .heightIn(max = 120.dp)
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 24.dp, vertical = 12.dp),
            )
        }
    }
}

@Composable
private fun ViewerButton(icon: ImageVector, label: String, enabled: Boolean = true, raised: Boolean = false, onClick: () -> Unit) {
    RailTooltip(label) {
        IconButton(
            onClick = onClick,
            enabled = enabled,
            modifier = if (raised) Modifier.background(Color.Black.copy(alpha = 0.5f), CircleShape) else Modifier,
        ) {
            Icon(icon, contentDescription = label, tint = Color.White.copy(alpha = if (enabled) 1f else 0.35f))
        }
    }
}

@Composable
private fun Picture(picture: MessageBody.Attachment, zoom: ZoomState, load: suspend (MediaRef) -> ByteArray, onClickBeside: () -> Unit) {
    var opened by remember { mutableStateOf<OpenedImage?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(Unit) {
        try {
            val bytes = load(picture.media)
            val image = withContext(Dispatchers.Default) { openImage(bytes) }
            zoom.image = image.size
            opened = image
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            error = "Couldn't show this picture: ${e.message ?: e}"
        }
    }
    val description = picture.caption ?: picture.filename
    Box(
        Modifier
            .fillMaxSize()
            .clipToBounds()
            .onSizeChanged { zoom.view = it.toSize() }
            .pointerInput(zoom) {
                awaitPointerEventScope {
                    while (true) {
                        val event = awaitPointerEvent()
                        if (event.type != PointerEventType.Scroll) continue
                        val change = event.changes.first()
                        // Up is negative, and zooms in on what's under the mouse.
                        zoom.zoomBy(WHEEL_STEP.pow(-change.scrollDelta.y), change.position)
                        change.consume()
                    }
                }
            }
            .pointerInput(zoom) {
                detectDragGestures { change, drag ->
                    change.consume()
                    zoom.panBy(drag)
                }
            }
            .pointerInput(zoom) {
                detectTapGestures(
                    onDoubleTap = { if (zoom.scale > 1f) zoom.reset() else zoom.zoomBy(DOUBLE_CLICK_ZOOM, it) },
                    // A click beside the picture closes it.
                    onTap = { if (!zoom.covers(it)) onClickBeside() },
                )
            },
        contentAlignment = Alignment.Center,
    ) {
        val moved = Modifier.fillMaxSize().graphicsLayer {
            scaleX = zoom.scale
            scaleY = zoom.scale
            translationX = zoom.offset.x
            translationY = zoom.offset.y
        }
        when (val o = opened) {
            is OpenedImage.Still -> Image(o.bitmap, description, moved, contentScale = ContentScale.Inside, filterQuality = FilterQuality.Medium)
            is OpenedImage.Animated -> AnimatedImage(picture.media.value, { o.bytes }, description, moved, contentScale = ContentScale.Inside)
            null -> error?.let { Text(it, color = Color.White, modifier = Modifier.padding(24.dp)) }
                ?: CircularProgressIndicator(Modifier.size(40.dp), color = Color.White)
        }
    }
}

/** Longer than a double-click takes, with the wait to tell it from a single one. */
private const val SETTLE_NANOS = 1_000_000_000L

private const val MAX_ZOOM = 8f
private const val ZOOM_STEP = 1.5f
private const val WHEEL_STEP = 1.2f
private const val DOUBLE_CLICK_ZOOM = 2.5f

/** How far a picture is zoomed in and moved. It can't be dragged out of view. */
internal class ZoomState {
    /** The area it's shown in, and the picture's own size, in pixels. */
    var view by mutableStateOf(Size.Zero)
    var image by mutableStateOf(Size.Zero)

    /** 1 shows all of it, never larger than it really is. */
    var scale by mutableFloatStateOf(1f)
        private set
    private var moved by mutableStateOf(Offset.Zero)

    /** From the middle. Limited here too, as the window can shrink. */
    val offset: Offset get() = limit(moved)

    /** Zooms by [factor], keeping what's at [at] (in the view) in place; the middle if null. */
    fun zoomBy(factor: Float, at: Offset? = null) {
        val from = offset
        val new = (scale * factor).coerceIn(1f, MAX_ZOOM)
        val point = at?.let { it - Offset(view.width / 2, view.height / 2) } ?: Offset.Zero
        val ratio = new / scale
        scale = new
        moved = limit(point - (point - from) * ratio)
    }

    fun panBy(by: Offset) {
        moved = limit(offset + by)
    }

    fun reset() {
        scale = 1f
        moved = Offset.Zero
    }

    /** True if the picture is drawn at [point] in the view. Before it has loaded, nothing is. */
    fun covers(point: Offset): Boolean {
        val shown = shown()
        val fromMiddle = point - Offset(view.width / 2, view.height / 2) - offset
        return fromMiddle.x in -shown.width / 2..shown.width / 2 && fromMiddle.y in -shown.height / 2..shown.height / 2
    }

    private fun shown(): Size {
        if (image.isEmpty() || view.isEmpty()) return Size.Zero
        return image * (minOf(1f, view.width / image.width, view.height / image.height) * scale)
    }

    private fun limit(to: Offset): Offset {
        val shown = shown()
        val x = ((shown.width - view.width) / 2).coerceAtLeast(0f)
        val y = ((shown.height - view.height) / 2).coerceAtLeast(0f)
        return Offset(to.x.coerceIn(-x, x), to.y.coerceIn(-y, y))
    }
}

internal sealed interface OpenedImage {
    val size: Size

    class Still(val bitmap: ImageBitmap) : OpenedImage {
        override val size get() = Size(bitmap.width.toFloat(), bitmap.height.toFloat())
    }

    /** [AnimatedImage] decodes these [bytes] itself. */
    class Animated(val bytes: ByteArray, override val size: Size) : OpenedImage
}

/** A tiny file can claim to be enormous; decoding takes 4 bytes per pixel. */
private const val MAX_PIXELS = 220_000_000L

/** Pictures longer than this are shown scaled down to it, which is still far more than a screen. */
private const val MAX_SIDE = 8192

internal fun openImage(bytes: ByteArray): OpenedImage {
    val (frames, animatedSize) = try {
        Data.makeFromBytes(bytes).use { data ->
            Codec.makeFromData(data).use { it.frameCount to Size(it.width.toFloat(), it.height.toFloat()) }
        }
    } catch (e: Exception) {
        error("Nectar can't read this format. Try opening it in another app.")
    }
    if (animatedSize.width.toLong() * animatedSize.height.toLong() > MAX_PIXELS) error("it's too large. Try opening it in another app.")
    if (frames > 1) return OpenedImage.Animated(bytes, animatedSize)
    // Turned the right way up by Skia, unlike the codec's own size.
    return org.jetbrains.skia.Image.makeFromEncoded(bytes).use { image ->
        val scale = MAX_SIDE.toFloat() / maxOf(image.width, image.height)
        if (scale >= 1f) return@use OpenedImage.Still(image.toComposeImageBitmap())
        val width = (image.width * scale).toInt().coerceAtLeast(1)
        val height = (image.height * scale).toInt().coerceAtLeast(1)
        Surface.makeRasterN32Premul(width, height).use { surface ->
            surface.canvas.drawImageRect(image, Rect.makeWH(width.toFloat(), height.toFloat()))
            surface.makeImageSnapshot().use { OpenedImage.Still(it.toComposeImageBitmap()) }
        }
    }
}

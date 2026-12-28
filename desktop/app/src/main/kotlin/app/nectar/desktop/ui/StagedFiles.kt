package app.nectar.desktop.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AttachFile
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.nectar.core.matrix.MatrixSession
import app.nectar.core.matrix.mentions.MentionText
import app.nectar.core.matrix.timeline.AttachmentsNotSent
import app.nectar.core.matrix.timeline.MergedConversation
import app.nectar.core.matrix.timeline.OutgoingFile
import java.awt.Image as AwtImage
import java.awt.Toolkit
import java.awt.datatransfer.DataFlavor
import java.awt.image.BufferedImage
import java.io.File
import java.net.URLConnection
import java.util.UUID
import java.util.WeakHashMap
import javax.imageio.ImageIO
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** A file waiting in the message box until you press Send. [file] is null while it's still being fetched. */
data class StagedFile(
    val id: String,
    val name: String,
    val file: File? = null,
    val mimetype: String? = null,
    val width: Int? = null,
    val height: Int? = null,
)

/**
 * Everything that goes out with the next message in one chat. Nothing is
 * uploaded before Send. Kept while the app runs, so switching chats loses
 * nothing, and sending carries on when you do.
 */
class StagedFiles private constructor() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    /** The text of a send that failed, until the message box takes it back. */
    var unsentText by mutableStateOf<MentionText?>(null)

    private val list = mutableStateListOf<StagedFile>()

    val items: List<StagedFile> get() = list
    val isEmpty: Boolean get() = list.isEmpty()

    /** False while a file is still being fetched. */
    val isReady: Boolean get() = list.all { it.file != null }

    fun add(file: File, onError: (String) -> Unit) = add(file.name, onError) { file }

    /** Shows a placeholder for [name] right away and fills it in once [load] has the file. */
    fun add(name: String, onError: (String) -> Unit, load: suspend () -> File) {
        val id = UUID.randomUUID().toString()
        list += StagedFile(id, name)
        scope.launch {
            try {
                val file = load()
                val mimetype = URLConnection.guessContentTypeFromName(file.name)
                val size = if (mimetype?.startsWith("image/") == true) withContext(Dispatchers.IO) { imageSize(file) } else null
                // Not there any more if it was removed while loading.
                val index = list.indexOfFirst { it.id == id }
                if (index >= 0) list[index] = StagedFile(id, file.name, file, mimetype, size?.first, size?.second)
            } catch (e: Exception) {
                remove(id)
                if (e is CancellationException) throw e
                onError("Couldn't add $name: ${e.message}")
            }
        }
    }

    fun remove(id: String) {
        list.removeAll { it.id == id }
    }

    private fun take(): List<StagedFile> = list.toList().also { list.clear() }

    /**
     * Sends everything, one message each; [text] and the reply go on the first.
     * What fails goes back in the box, and [onFailed] gets the reason and
     * whether that includes the first file.
     */
    fun send(conversation: MergedConversation, text: MentionText, replyTo: String?, onFailed: (String, Boolean) -> Unit) {
        if (!isReady) return
        val files = take()
        scope.launch {
            try {
                val outgoing = files.map { OutgoingFile(checkNotNull(it.file), it.mimetype, it.width, it.height) }
                conversation.sendAttachments(outgoing, text.text.ifEmpty { null }, replyTo, text.mentions)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                val sent = (e as? AttachmentsNotSent)?.sent ?: 0
                list.addAll(0, files.drop(sent))
                if (sent == 0 && text.text.isNotEmpty()) unsentText = unsentText?.let { it.withLine(text) } ?: text
                onFailed("Couldn't send ${files[sent].name}: ${e.message}", sent == 0)
            }
        }
    }

    companion object {
        /** By account, so nothing staged on one can go out from another. */
        private val bySession = WeakHashMap<MatrixSession, MutableMap<Set<String>, StagedFiles>>()

        /** What's waiting in the chat made of [rooms]; linking a contact adds rooms, and the files stay with it. */
        fun of(session: MatrixSession, rooms: Set<String>): StagedFiles {
            val chats = bySession.getOrPut(session) { mutableMapOf() }
            chats[rooms]?.let { return it }
            val earlier = chats.entries.firstOrNull { (key, staged) -> !staged.isEmpty && key.any { it in rooms } }
            if (earlier != null) chats.remove(earlier.key)
            return (earlier?.value ?: StagedFiles()).also { chats[rooms] = it }
        }
    }
}

/** Width and height from the file's header, without decoding the picture. */
private fun imageSize(file: File): Pair<Int, Int>? = runCatching {
    ImageIO.createImageInputStream(file)?.use { input ->
        val reader = ImageIO.getImageReaders(input).asSequence().firstOrNull() ?: return@use null
        try {
            reader.input = input
            reader.getWidth(0) to reader.getHeight(0)
        } finally {
            reader.dispose()
        }
    }
}.getOrNull()

/** A few at a time: dropping a lot of photos mustn't fill the memory. */
private val previewDecoding = Dispatchers.IO.limitedParallelism(2)

/** Decodes [file] just big enough to cover a [sizePx] square. */
private fun decodePreview(file: File, sizePx: Int): ImageBitmap = org.jetbrains.skia.Image.makeFromEncoded(file.readBytes()).use { full ->
    val scale = minOf(1f, sizePx.toFloat() / minOf(full.width, full.height))
    val width = (full.width * scale).toInt().coerceAtLeast(1)
    val height = (full.height * scale).toInt().coerceAtLeast(1)
    org.jetbrains.skia.Surface.makeRasterN32Premul(width, height).use { surface ->
        surface.canvas.drawImageRect(full, org.jetbrains.skia.Rect.makeWH(width.toFloat(), height.toFloat()))
        surface.makeImageSnapshot().use { it.toComposeImageBitmap() }
    }
}

/**
 * Stages copied files or a copied picture (a screenshot, "Copy image" in a
 * browser). False when the clipboard holds text or nothing usable, so the
 * normal paste goes ahead.
 */
fun stageFromClipboard(staged: StagedFiles, onError: (String) -> Unit): Boolean = runCatching {
    val clipboard = Toolkit.getDefaultToolkit().systemClipboard
    when {
        clipboard.isDataFlavorAvailable(DataFlavor.javaFileListFlavor) -> {
            val files = (clipboard.getData(DataFlavor.javaFileListFlavor) as List<*>).filterIsInstance<File>().filter { it.isFile }
            files.forEach { staged.add(it, onError) }
            files.isNotEmpty()
        }
        // Word and Excel offer a picture of the text too; the text is what's wanted.
        clipboard.isDataFlavorAvailable(DataFlavor.stringFlavor) -> false
        clipboard.isDataFlavorAvailable(DataFlavor.imageFlavor) -> {
            val image = clipboard.getData(DataFlavor.imageFlavor) as AwtImage
            staged.add("pasted image", onError) { withContext(Dispatchers.IO) { saveAsPng(image) } }
            true
        }
        else -> false
    }
}.getOrDefault(false)

private fun saveAsPng(image: AwtImage): File {
    val buffered = image as? BufferedImage ?: BufferedImage(image.getWidth(null), image.getHeight(null), BufferedImage.TYPE_INT_ARGB).also {
        val graphics = it.createGraphics()
        graphics.drawImage(image, 0, 0, null)
        graphics.dispose()
    }
    return File.createTempFile("pasted-image-", ".png").apply {
        deleteOnExit()
        check(ImageIO.write(buffered, "png", this)) { "that picture can't be read" }
    }
}

/** Previews of what goes out with the next message, each with a remove button. */
@Composable
fun StagedFilesBar(staged: StagedFiles) {
    LazyRow(
        Modifier.fillMaxWidth().padding(start = 48.dp, bottom = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        items(staged.items, key = { it.id }) { item ->
            Box(
                Modifier.size(120.dp).clip(RoundedCornerShape(10.dp)).background(MaterialTheme.colorScheme.surfaceVariant),
                contentAlignment = Alignment.Center,
            ) {
                val file = item.file
                if (file == null) CircularProgressIndicator(Modifier.size(24.dp)) else StagedPreview(item, file)
                Surface(
                    shape = CircleShape,
                    color = MaterialTheme.colorScheme.surface.copy(alpha = 0.85f),
                    modifier = Modifier.align(Alignment.TopEnd).padding(4.dp).size(28.dp),
                ) {
                    IconButton(onClick = { staged.remove(item.id) }) {
                        Icon(Icons.Default.Close, contentDescription = "Remove ${item.name}", modifier = Modifier.size(16.dp))
                    }
                }
            }
        }
    }
}

@Composable
private fun StagedPreview(item: StagedFile, file: File) {
    if (item.mimetype == "image/gif" && file.length() <= MAX_INLINE_GIF_BYTES) {
        AnimatedImage(
            key = file.path,
            load = { withContext(Dispatchers.IO) { file.readBytes() } },
            contentDescription = item.name,
            modifier = Modifier.fillMaxSize(),
        )
        return
    }
    val px = with(LocalDensity.current) { 120.dp.roundToPx() }
    val image by produceState<ImageBitmap?>(null, file, px) {
        if (item.mimetype?.startsWith("image/") == true) {
            value = withContext(previewDecoding) { runCatching { decodePreview(file, px) }.getOrNull() }
        }
    }
    val picture = image
    if (picture != null) {
        Image(picture, contentDescription = item.name, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
    } else {
        Column(Modifier.padding(8.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Icon(Icons.Default.AttachFile, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
            Text(item.name, style = MaterialTheme.typography.labelSmall, maxLines = 2, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center)
        }
    }
}

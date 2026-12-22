package app.nectar.desktop.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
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
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import java.awt.Image as AwtImage
import java.awt.Toolkit
import java.awt.datatransfer.DataFlavor
import java.awt.image.BufferedImage
import java.io.File
import java.net.URLConnection
import java.util.UUID
import javax.imageio.ImageIO
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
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

/** Everything that goes out with the next message in one chat. Nothing is uploaded before Send. */
class StagedFiles(private val scope: CoroutineScope) {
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

    /** Empties the box and returns what was in it. */
    fun take(): List<StagedFile> = list.toList().also { list.clear() }

    /** Puts files back in front after a failed send. */
    fun putBack(files: List<StagedFile>) {
        list.addAll(0, files)
    }
}

private fun imageSize(file: File): Pair<Int, Int>? = runCatching {
    ImageIO.read(file)?.let { it.width to it.height }
}.getOrNull()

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
    Row(
        Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(start = 48.dp, bottom = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        staged.items.forEach { item ->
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
    if (item.mimetype == "image/gif") {
        AnimatedImage(
            key = file.path,
            load = { withContext(Dispatchers.IO) { file.readBytes() } },
            contentDescription = item.name,
            modifier = Modifier.fillMaxSize(),
        )
        return
    }
    val image by produceState<ImageBitmap?>(null, file) {
        if (item.mimetype?.startsWith("image/") == true) {
            value = withContext(Dispatchers.IO) {
                runCatching { org.jetbrains.skia.Image.makeFromEncoded(file.readBytes()).toComposeImageBitmap() }.getOrNull()
            }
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

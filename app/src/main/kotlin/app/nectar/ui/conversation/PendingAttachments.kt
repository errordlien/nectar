package app.nectar.ui.conversation

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.outlined.Audiotrack
import androidx.compose.material.icons.outlined.Description
import androidx.compose.material.icons.outlined.Image
import androidx.compose.material.icons.outlined.PlayCircle
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.nectar.ui.media.AnimatedImage
import app.nectar.ui.media.decodeSampled
import app.nectar.ui.media.isSmallAnimation
import app.nectar.ui.media.mayAnimate
import app.nectar.ui.media.rememberAnimation
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** A file waiting in the message box until you press Send. [file] is null while it's still being copied. */
data class PendingAttachment(
    val id: String,
    val file: File? = null,
    val mimetype: String? = null,
    val width: Int? = null,
    val height: Int? = null,
)

/** Previews of what goes out with the next message, each with a remove button. */
@Composable
internal fun PendingAttachmentsBar(attachments: List<PendingAttachment>, onRemove: (String) -> Unit) {
    LazyRow(
        Modifier.fillMaxWidth().padding(top = 8.dp),
        contentPadding = PaddingValues(horizontal = 16.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        items(attachments, key = { it.id }) { attachment ->
            Box(
                Modifier
                    .size(104.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(MaterialTheme.colorScheme.surfaceContainerHighest),
                contentAlignment = Alignment.Center,
            ) {
                val file = attachment.file
                if (file == null) CircularProgressIndicator(Modifier.size(24.dp)) else Preview(attachment, file)
                Surface(
                    shape = CircleShape,
                    color = MaterialTheme.colorScheme.surface.copy(alpha = 0.85f),
                    modifier = Modifier.align(Alignment.TopEnd).padding(4.dp).size(32.dp),
                ) {
                    IconButton(onClick = { onRemove(attachment.id) }) {
                        Icon(Icons.Filled.Close, "Remove ${file?.name ?: "attachment"}", Modifier.size(18.dp))
                    }
                }
            }
        }
    }
}

/** A few at a time: picking a lot of photos mustn't fill the memory. */
private val previewDecoding = Dispatchers.IO.limitedParallelism(2)

@Composable
private fun Preview(attachment: PendingAttachment, file: File) {
    val type = attachment.mimetype
    val isImage = type?.startsWith("image/") == true
    val px = with(LocalDensity.current) { 104.dp.roundToPx() }
    val still by produceState<ImageBitmap?>(null, file, px) {
        if (isImage) value = withContext(previewDecoding) { runCatching { decodeSampled(file, px, px) }.getOrNull() }
    }
    val animation = rememberAnimation(file.path, mayAnimate(type) && isSmallAnimation(file.length()), px) {
        withContext(previewDecoding) { file.readBytes() }
    }
    val picture = still
    when {
        animation != null -> AnimatedImage(animation, file.name, crop = true, Modifier.fillMaxSize())
        picture != null -> Image(picture, file.name, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
        else -> Column(Modifier.padding(8.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Icon(
                when {
                    isImage -> Icons.Outlined.Image
                    type?.startsWith("video/") == true -> Icons.Outlined.PlayCircle
                    type?.startsWith("audio/") == true -> Icons.Outlined.Audiotrack
                    else -> Icons.Outlined.Description
                },
                null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(
                file.name,
                style = MaterialTheme.typography.labelSmall,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                textAlign = TextAlign.Center,
            )
        }
    }
}

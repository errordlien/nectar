package app.nectar.ui.conversation

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.PlayCircle
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.nectar.core.matrix.timeline.AttachmentKind
import app.nectar.core.matrix.timeline.MessageBody
import app.nectar.core.matrix.timeline.TimelineEntry
import app.nectar.ui.media.rememberMatrixBitmap

private val ALBUM_WIDTH = 260.dp
private val ALBUM_GAP = 3.dp

/** Tiles shown before "+N" is tapped. */
private const val ALBUM_PREVIEW = 4

/**
 * Photos and videos sent together, as a two-column grid with the text under
 * it. Each is still its own message: tap to open it, hold for its options.
 */
@Composable
internal fun PhotoAlbum(
    photos: List<TimelineEntry.Message>,
    /** Bring every photo out: one that was searched for or replied to may be past the preview. */
    showAll: Boolean,
    onOpen: (MessageBody.Attachment) -> Unit,
    onLongPress: (TimelineEntry.Message) -> Unit,
) {
    var expanded by rememberSaveable(photos.first().key) { mutableStateOf(showAll) }
    LaunchedEffect(showAll) { if (showAll) expanded = true }
    val shown = if (expanded) photos else photos.take(ALBUM_PREVIEW)
    val hidden = photos.size - shown.size
    val tile = (ALBUM_WIDTH - ALBUM_GAP) / 2
    Column(Modifier.width(ALBUM_WIDTH).clip(RoundedCornerShape(12.dp)), verticalArrangement = Arrangement.spacedBy(ALBUM_GAP)) {
        shown.chunked(2).forEach { row ->
            Row(horizontalArrangement = Arrangement.spacedBy(ALBUM_GAP)) {
                row.forEach { photo ->
                    val more = hidden.takeIf { it > 0 && photo === shown.last() }
                    AlbumTile(
                        photo,
                        width = if (row.size == 1) ALBUM_WIDTH else tile,
                        height = tile,
                        more = more,
                        onClick = { if (more != null) expanded = true else (photo.body as? MessageBody.Attachment)?.let(onOpen) },
                        onLongPress = { onLongPress(photo) },
                    )
                }
            }
        }
    }
    (photos.first().body as? MessageBody.Attachment)?.caption?.let { Text(it, modifier = Modifier.padding(top = 6.dp)) }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun AlbumTile(
    photo: TimelineEntry.Message,
    width: Dp,
    height: Dp,
    /** How many more photos tapping this one brings out. */
    more: Int?,
    onClick: () -> Unit,
    onLongPress: () -> Unit,
) {
    val body = photo.body as? MessageBody.Attachment ?: return
    val isVideo = body.kind == AttachmentKind.Video
    // Videos only have a picture if the sender attached a thumbnail.
    val ref = if (isVideo) body.thumbnail else body.thumbnail ?: body.media
    val (widthPx, heightPx) = with(LocalDensity.current) { width.roundToPx() to height.roundToPx() }
    val bitmap = rememberMatrixBitmap(ref, widthPx, heightPx)
    Box(
        Modifier
            .size(width, height)
            .background(MaterialTheme.colorScheme.surfaceDim)
            .combinedClickable(
                onClickLabel = if (more != null) "Show all photos" else "Open",
                onClick = onClick,
                onLongClickLabel = "Message options",
                onLongClick = onLongPress,
            ),
        contentAlignment = Alignment.Center,
    ) {
        if (bitmap != null) {
            Image(bitmap, contentDescription = body.filename, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
        } else if (ref != null) {
            CircularProgressIndicator(Modifier.size(24.dp))
        }
        if (more != null) {
            Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.5f)), Alignment.Center) {
                Text("+$more", color = Color.White, style = MaterialTheme.typography.headlineMedium)
            }
        } else if (isVideo) {
            Icon(Icons.Outlined.PlayCircle, "Video", Modifier.size(40.dp), tint = Color.White)
        }
        if (photo.reactions.isNotEmpty()) {
            Surface(
                shape = RoundedCornerShape(10.dp),
                color = MaterialTheme.colorScheme.surfaceContainerHighest,
                modifier = Modifier.align(Alignment.BottomStart).padding(4.dp),
            ) {
                Text(
                    photo.reactions.joinToString(" ") { if (it.count > 1) "${it.key} ${it.count}" else it.key },
                    style = MaterialTheme.typography.labelMedium,
                    maxLines = 1,
                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                )
            }
        }
    }
}

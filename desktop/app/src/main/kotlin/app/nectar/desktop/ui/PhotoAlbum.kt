package app.nectar.desktop.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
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
import androidx.compose.material.icons.filled.MoreHoriz
import androidx.compose.material.icons.filled.PlayCircle
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.nectar.core.matrix.media.MediaLoader
import app.nectar.core.matrix.timeline.AttachmentKind
import app.nectar.core.matrix.timeline.MessageBody
import app.nectar.core.matrix.timeline.TimelineEntry

private val ALBUM_WIDTH = 360.dp
private val ALBUM_GAP = 4.dp

/** Tiles shown before "+N" is clicked. */
private const val ALBUM_PREVIEW = 4

/**
 * Photos and videos sent together, as a two-column grid with the text under
 * it. Each is still its own message: click to open it. The hover toolbar acts
 * on the outlined one ([picked]); the "…" button on a photo picks it.
 */
@Composable
fun PhotoAlbum(
    media: MediaLoader,
    photos: List<TimelineEntry.Message>,
    picked: String?,
    /** Bring every photo out: the one searched for may be past the preview. */
    showAll: Boolean,
    onPick: (TimelineEntry.Message) -> Unit,
    onOpen: (MessageBody.Attachment) -> Unit,
) {
    var expanded by remember(photos.first().key) { mutableStateOf(showAll) }
    LaunchedEffect(showAll) { if (showAll) expanded = true }
    val shown = if (expanded) photos else photos.take(ALBUM_PREVIEW)
    val hidden = photos.size - shown.size
    val tile = (ALBUM_WIDTH - ALBUM_GAP) / 2
    Column(Modifier.width(ALBUM_WIDTH).clip(RoundedCornerShape(8.dp)), verticalArrangement = Arrangement.spacedBy(ALBUM_GAP)) {
        shown.chunked(2).forEach { row ->
            Row(horizontalArrangement = Arrangement.spacedBy(ALBUM_GAP)) {
                row.forEach { photo ->
                    val more = hidden.takeIf { it > 0 && photo === shown.last() }
                    AlbumTile(
                        media,
                        photo,
                        width = if (row.size == 1) ALBUM_WIDTH else tile,
                        height = tile,
                        more = more,
                        outlined = photo.key == picked,
                        onPick = { onPick(photo) },
                        onClick = { if (more != null) expanded = true else (photo.body as? MessageBody.Attachment)?.let(onOpen) },
                    )
                }
            }
        }
    }
    (photos.first().body as? MessageBody.Attachment)?.caption?.let {
        Text(it, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(top = 4.dp))
    }
}

@Composable
private fun AlbumTile(
    media: MediaLoader,
    photo: TimelineEntry.Message,
    width: Dp,
    height: Dp,
    /** How many more photos clicking this one brings out. */
    more: Int?,
    outlined: Boolean,
    onPick: () -> Unit,
    onClick: () -> Unit,
) {
    val body = photo.body as? MessageBody.Attachment ?: return
    val isVideo = body.kind == AttachmentKind.Video
    // Videos only have a picture if the sender attached a thumbnail.
    val ref = if (isVideo) body.thumbnail else body.thumbnail ?: body.media
    val (widthPx, heightPx) = with(LocalDensity.current) { width.roundToPx() to height.roundToPx() }
    val image = rememberMatrixImage(media, ref, widthPx, heightPx)
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    Box(
        Modifier
            .size(width, height)
            .hoverable(interaction)
            .background(MaterialTheme.colorScheme.surface)
            .clickable(onClickLabel = if (more != null) "Show all photos" else "Open", onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        if (image != null) {
            Image(image, contentDescription = body.filename, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
        }
        if (more != null) {
            Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.5f)), Alignment.Center) {
                Text("+$more", color = Color.White, style = MaterialTheme.typography.headlineMedium)
            }
        } else if (isVideo) {
            Icon(Icons.Default.PlayCircle, contentDescription = "Video", modifier = Modifier.size(44.dp), tint = Color.White)
        }
        if (photo.reactions.isNotEmpty()) {
            Surface(
                shape = RoundedCornerShape(10.dp),
                color = MaterialTheme.colorScheme.surfaceVariant,
                modifier = Modifier.align(Alignment.BottomStart).padding(4.dp),
            ) {
                Text(
                    photo.reactions.joinToString(" ") { "${it.key} ${it.count}" },
                    style = MaterialTheme.typography.labelMedium,
                    maxLines = 1,
                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                )
            }
        }
        if (outlined) Box(Modifier.fillMaxSize().border(2.dp, MaterialTheme.colorScheme.primary))
        if (hovered && !outlined && more == null) {
            Box(Modifier.align(Alignment.TopEnd).padding(6.dp)) {
                RailTooltip("Choose this photo") {
                    Surface(
                        shape = RoundedCornerShape(8.dp),
                        color = MaterialTheme.colorScheme.surface.copy(alpha = 0.85f),
                        modifier = Modifier.clip(RoundedCornerShape(8.dp)).clickable(onClick = onPick),
                    ) { Icon(Icons.Default.MoreHoriz, contentDescription = "Choose this photo", modifier = Modifier.padding(4.dp).size(20.dp)) }
                }
            }
        }
    }
}

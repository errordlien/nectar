package app.nectar.ui.conversation

import android.Manifest
import android.content.ContentResolver
import android.content.ContentUris
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import android.text.format.DateUtils
import android.util.Size
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.PhotoCamera
import androidx.compose.material.icons.outlined.Videocam
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LifecycleResumeEffect
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * "Photos and videos": the camera first, then what's newest on the phone, to
 * pick from without leaving the chat. Without photo access the camera and
 * Android's own picker ([onBrowse]) still work.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun MediaSheet(
    /** Opens the camera, asking for access first if needed. Null on a device without one. */
    onCamera: (() -> Unit)?,
    onPicked: (List<Uri>) -> Unit,
    onBrowse: () -> Unit,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    var access by remember { mutableStateOf(PhotoAccess.of(context)) }
    var refused by remember { mutableStateOf(false) }
    var reload by remember { mutableIntStateOf(0) }
    var cameraAllowed by remember { mutableStateOf(isGranted(context, Manifest.permission.CAMERA)) }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        access = PhotoAccess.of(context)
        refused = access == PhotoAccess.None
        reload++
    }
    // Back from Android's settings, perhaps.
    LifecycleResumeEffect(Unit) {
        access = PhotoAccess.of(context)
        cameraAllowed = isGranted(context, Manifest.permission.CAMERA)
        reload++
        onPauseOrDispose { }
    }
    val recent by produceState<List<RecentMedia>?>(null, access, reload) {
        value = if (access == PhotoAccess.None) {
            emptyList()
        } else {
            withContext(Dispatchers.IO) { runCatching { RecentMedia.load(context.contentResolver) }.getOrDefault(emptyList()) }
        }
    }
    /** In the order they were tapped, which is the order they're sent. */
    var chosen by remember { mutableStateOf(listOf<Uri>()) }

    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column {
            Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("Photos and videos", Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                TextButton(onClick = onBrowse) { Text("Browse all") }
            }
            LazyVerticalGrid(
                columns = GridCells.Adaptive(104.dp),
                modifier = Modifier.weight(1f, fill = false).padding(horizontal = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(4.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                if (onCamera != null) item(key = "camera") { CameraTile(cameraAllowed, onCamera) }
                if (access != PhotoAccess.All) {
                    item(key = "access", span = { GridItemSpan(maxLineSpan) }) {
                        Row(Modifier.padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                when {
                                    access == PhotoAccess.Some -> "Only the photos you've allowed are shown. Allow all to use your phone's own camera app here."
                                    refused -> "Nectar can't see your photos. You can allow it in Android's settings, or use Browse all."
                                    else -> "Allow all photos to see your latest ones here and use your phone's own camera app."
                                },
                                Modifier.weight(1f),
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            TextButton(onClick = { permission.launch(PhotoAccess.permissions) }) {
                                Text(if (access == PhotoAccess.Some) "Change" else "Allow")
                            }
                        }
                    }
                }
                items(recent.orEmpty(), key = { it.uri.toString() }) { media ->
                    MediaTile(media, chosen.indexOf(media.uri)) {
                        chosen = if (media.uri in chosen) chosen - media.uri else chosen + media.uri
                    }
                }
            }
            if (chosen.isNotEmpty()) {
                Button(onClick = { onPicked(chosen) }, Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)) {
                    Text("Add ${chosen.size}")
                }
            } else {
                Spacer(Modifier.height(8.dp))
            }
        }
    }
}

/** Shows what the camera sees; tap to open the camera. */
@Composable
private fun CameraTile(allowed: Boolean, onClick: () -> Unit) {
    val tint = if (allowed) Color.White else MaterialTheme.colorScheme.onSecondaryContainer
    Box(
        Modifier.aspectRatio(1f).clip(TileShape).background(if (allowed) Color.Black else MaterialTheme.colorScheme.secondaryContainer),
        contentAlignment = Alignment.Center,
    ) {
        if (allowed) LiveCameraPreview(Modifier.fillMaxSize())
        Icon(Icons.Outlined.PhotoCamera, null, Modifier.size(32.dp), tint = tint)
        // On top, because the preview would keep the tap to itself.
        Box(Modifier.fillMaxSize().clickable(onClick = onClick).semantics { contentDescription = "Camera, take a photo or video" })
    }
}

/** [position] is its place among the chosen ones, or -1. */
@Composable
private fun MediaTile(media: RecentMedia, position: Int, onToggle: () -> Unit) {
    val resolver = LocalContext.current.contentResolver
    val thumbnail by produceState<ImageBitmap?>(null, media.uri) {
        value = withContext(thumbnailLoading) { runCatching { media.thumbnail(resolver)?.asImageBitmap() }.getOrNull() }
    }
    val chosen = position >= 0
    val description = if (media.isVideo) "Video" else "Photo"
    Box(
        Modifier
            .aspectRatio(1f)
            .clip(TileShape)
            .background(MaterialTheme.colorScheme.surfaceContainerHighest)
            .toggleable(value = chosen, onValueChange = { onToggle() })
            .semantics { contentDescription = description },
    ) {
        thumbnail?.let { Image(it, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop) }
        if (media.isVideo) {
            Row(
                Modifier.align(Alignment.BottomStart).padding(4.dp).background(Color.Black.copy(alpha = 0.6f), CircleShape).padding(horizontal = 6.dp, vertical = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(Icons.Outlined.Videocam, null, Modifier.size(14.dp), tint = Color.White)
                media.durationMillis?.let {
                    Text(
                        DateUtils.formatElapsedTime(it / 1000),
                        Modifier.padding(start = 4.dp),
                        style = MaterialTheme.typography.labelSmall,
                        color = Color.White,
                    )
                }
            }
        }
        if (chosen) {
            Box(Modifier.fillMaxSize().border(3.dp, MaterialTheme.colorScheme.primary, TileShape))
            Box(
                Modifier.align(Alignment.TopEnd).padding(6.dp).size(24.dp).background(MaterialTheme.colorScheme.primary, CircleShape),
                contentAlignment = Alignment.Center,
            ) {
                Text("${position + 1}", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onPrimary)
            }
        }
    }
}

private val TileShape = RoundedCornerShape(8.dp)

/** A few at a time, so scrolling fast doesn't queue up the whole gallery. */
private val thumbnailLoading = Dispatchers.IO.limitedParallelism(4)

/** How much of the phone's photos Nectar may list. */
internal enum class PhotoAccess {
    None,

    /** Android 14+: only the ones picked in Android's permission dialog. */
    Some,
    All;

    companion object {
        val permissions: Array<String> = when {
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE -> arrayOf(
                Manifest.permission.READ_MEDIA_IMAGES,
                Manifest.permission.READ_MEDIA_VIDEO,
                Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED,
            )
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU ->
                arrayOf(Manifest.permission.READ_MEDIA_IMAGES, Manifest.permission.READ_MEDIA_VIDEO)
            else -> arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE)
        }

        fun of(context: Context): PhotoAccess {
            val granted = permissions.filter { ContextCompat.checkSelfPermission(context, it) == PackageManager.PERMISSION_GRANTED }
            return when {
                granted.isEmpty() -> None
                Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE &&
                    granted == listOf(Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED) -> Some
                else -> All
            }
        }
    }
}

/** A photo or video in the phone's gallery. */
private class RecentMedia(private val id: Long, val isVideo: Boolean, val durationMillis: Long?) {
    val uri: Uri = ContentUris.withAppendedId(
        if (isVideo) MediaStore.Video.Media.EXTERNAL_CONTENT_URI else MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
        id,
    )

    fun thumbnail(resolver: ContentResolver): Bitmap? = when {
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q -> resolver.loadThumbnail(uri, Size(THUMBNAIL_PX, THUMBNAIL_PX), null)
        isVideo -> {
            @Suppress("DEPRECATION")
            MediaStore.Video.Thumbnails.getThumbnail(resolver, id, MediaStore.Video.Thumbnails.MINI_KIND, null)
        }
        else -> {
            @Suppress("DEPRECATION")
            MediaStore.Images.Thumbnails.getThumbnail(resolver, id, MediaStore.Images.Thumbnails.MINI_KIND, null)
        }
    }

    companion object {
        private const val THUMBNAIL_PX = 384

        /** Older ones are a tap away in "Browse all". */
        private const val LIMIT = 300

        /** The newest photos and videos, newest first. */
        fun load(resolver: ContentResolver): List<RecentMedia> {
            val hasDuration = Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q
            val columns = listOfNotNull(
                MediaStore.Files.FileColumns._ID,
                MediaStore.Files.FileColumns.MEDIA_TYPE,
                if (hasDuration) MediaStore.MediaColumns.DURATION else null,
            )
            val video = MediaStore.Files.FileColumns.MEDIA_TYPE_VIDEO
            val found = resolver.query(
                MediaStore.Files.getContentUri("external"),
                columns.toTypedArray(),
                "${MediaStore.Files.FileColumns.MEDIA_TYPE} IN (?, ?)",
                arrayOf("${MediaStore.Files.FileColumns.MEDIA_TYPE_IMAGE}", "$video"),
                "${MediaStore.Files.FileColumns.DATE_ADDED} DESC, ${MediaStore.Files.FileColumns._ID} DESC",
            ) ?: return emptyList()
            return found.use { cursor ->
                buildList {
                    while (size < LIMIT && cursor.moveToNext()) {
                        val duration = if (hasDuration && !cursor.isNull(2)) cursor.getLong(2) else null
                        add(RecentMedia(cursor.getLong(0), isVideo = cursor.getInt(1) == video, durationMillis = duration))
                    }
                }
            }
        }
    }
}

package app.nectar.desktop.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.VolumeOff
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.PlayCircle
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.dp
import app.nectar.core.matrix.media.MediaRef
import app.nectar.core.matrix.timeline.MessageBody
import app.nectar.core.matrix.util.MediaFiles
import app.nectar.desktop.freshTempDir
import io.github.kdroidfilter.composemediaplayer.InitialPlayerState
import io.github.kdroidfilter.composemediaplayer.VideoPlayerState
import io.github.kdroidfilter.composemediaplayer.VideoPlayerSurface
import io.github.kdroidfilter.composemediaplayer.createVideoPlayerState
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/**
 * A video being played by Windows' own Media Foundation, which only takes a
 * file. The file is a decrypted copy, so it goes when the player does.
 */
internal class OpenVideo private constructor(val player: VideoPlayerState, private val dir: File) {
    private val closed = AtomicBoolean(false)

    private fun closeNow() {
        if (!closed.compareAndSet(false, true)) return
        try {
            player.dispose()
        } finally {
            dir.deleteRecursively()
            open -= this
        }
    }

    /** Closing waits for the player's threads, which would make scrolling past a GIF stutter. */
    fun close() {
        if (!closed.get()) closer.execute(::closeNow)
    }

    companion object {
        private val open: MutableSet<OpenVideo> = ConcurrentHashMap.newKeySet()
        private val closer = Executors.newSingleThreadExecutor { Thread(it, "video-closer").apply { isDaemon = true } }
        private val videos = setOf("mp4", "mov", "webm", "avi")

        /** Opens [bytes], paused at the start. Slow, so not for the UI thread. */
        fun open(bytes: ByteArray, isGif: Boolean): OpenVideo {
            // By what it is, not by what the sender called it.
            val extension = MediaFiles.extensionOf(bytes)?.takeIf { it in videos } ?: error("not a video")
            val dir = freshTempDir("nectar-video")
            try {
                val file = File(dir, "video.$extension").apply { writeBytes(bytes) }
                val player = createVideoPlayerState()
                if (isGif) {
                    player.volume = 0f
                    player.loop = true
                }
                player.openUri(file.path, InitialPlayerState.PAUSE)
                return OpenVideo(player, dir).also { open += it }
            } catch (e: Throwable) {
                dir.deleteRecursively()
                throw e
            }
        }

        /** Before Nectar exits: Windows crashes a program that unloads the player while it's running. */
        fun closeAll() {
            open.toList().forEach { it.close() }
            runCatching { closer.submit {}.get(3, TimeUnit.SECONDS) }
        }
    }
}

internal sealed interface VideoLoad {
    data object Loading : VideoLoad
    data object Failed : VideoLoad
    class Ready(val player: VideoPlayerState) : VideoLoad
}

/** Fetches and opens a video, and closes it when it leaves the screen. */
@Composable
private fun rememberVideo(media: MediaRef, isGif: Boolean, load: suspend (MediaRef) -> ByteArray): VideoLoad {
    var state by remember(media) { mutableStateOf<VideoLoad>(VideoLoad.Loading) }
    LaunchedEffect(media) {
        var video: OpenVideo? = null
        try {
            val bytes = load(media)
            // Kept in the block: leaving now would otherwise lose the player without closing it.
            withContext(Dispatchers.IO) { video = OpenVideo.open(bytes, isGif) }
            val player = video!!.player
            state = VideoLoad.Ready(player)
            // It only says what went wrong when asked.
            while (player.error == null) delay(250)
            System.err.println("Couldn't play a video: ${player.error}")
            state = VideoLoad.Failed
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) { // Also the errors a missing Media Foundation (Windows "N") gives.
            System.err.println("Couldn't open a video: $e")
            state = VideoLoad.Failed
        } finally {
            video?.close()
        }
    }
    return state
}

/** Plays or pauses, once there is something to play. */
@Composable
private fun KeepPlaying(player: VideoPlayerState, playing: Boolean) {
    LaunchedEffect(player, player.hasMedia, playing) {
        if (player.hasMedia) if (playing) player.play() else player.pause()
    }
}

/**
 * A GIF that came as a video, in the chat: plays on a loop without sound while
 * [playing]. [still] shows until then, or if Windows can't play it.
 */
@Composable
internal fun GifVideo(
    body: MessageBody.Attachment,
    load: suspend (MediaRef) -> ByteArray,
    playing: Boolean,
    modifier: Modifier = Modifier,
    still: @Composable () -> Unit = {},
) {
    val video = rememberVideo(body.media, isGif = true, load)
    Box(modifier, contentAlignment = Alignment.Center) {
        still()
        when (video) {
            is VideoLoad.Ready -> {
                KeepPlaying(video.player, playing)
                VideoPlayerSurface(video.player, Modifier.fillMaxSize(), ContentScale.Crop)
            }
            VideoLoad.Loading -> CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
            VideoLoad.Failed -> Icon(Icons.Default.PlayCircle, contentDescription = "Play", modifier = Modifier.size(44.dp), tint = Color.White)
        }
    }
}

/** Plays from the start again if it's at the end. */
internal fun VideoPlayerState.toggle() = when {
    isPlaying -> pause()
    sliderPos >= 999f -> restart()
    else -> play()
}

/** A video in the full-window viewer, with controls unless it's a GIF. */
@Composable
internal fun VideoContent(
    body: MessageBody.Attachment,
    load: suspend (MediaRef) -> ByteArray,
    /** The player, for the viewer's keys; null when there's none to control. */
    onPlayer: (VideoPlayerState?) -> Unit,
) {
    when (val video = rememberVideo(body.media, body.isGif, load)) {
        VideoLoad.Loading -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            CircularProgressIndicator(Modifier.size(40.dp), color = Color.White)
        }
        VideoLoad.Failed -> {
            LaunchedEffect(Unit) { onPlayer(null) }
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Text(
                    "Windows can't play this video inside Nectar. Try \"Open in another app\" at the top right.",
                    color = Color.White,
                    modifier = Modifier.padding(24.dp),
                )
            }
        }
        is VideoLoad.Ready -> {
            val player = video.player
            LaunchedEffect(player) { onPlayer(player.takeUnless { body.isGif }) }
            LaunchedEffect(player, player.hasMedia) { if (player.hasMedia) player.play() }
            Column(Modifier.fillMaxSize()) {
                VideoPlayerSurface(
                    player,
                    Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .clickable(remember { MutableInteractionSource() }, indication = null, enabled = !body.isGif) { player.toggle() },
                    ContentScale.Fit,
                )
                if (!body.isGif) Controls(player)
            }
        }
    }
}

@Composable
private fun Controls(player: VideoPlayerState) {
    Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        IconButton(onClick = { player.toggle() }) {
            Icon(
                if (player.isPlaying) Icons.Default.Pause else Icons.Default.PlayArrow,
                contentDescription = if (player.isPlaying) "Pause" else "Play",
                tint = Color.White,
            )
        }
        Text(player.positionText, color = Color.White, style = MaterialTheme.typography.labelMedium)
        Slider(
            value = player.sliderPos,
            onValueChange = { player.seekStart(it) },
            onValueChangeFinished = { player.seekFinished() },
            valueRange = 0f..1000f,
            modifier = Modifier.weight(1f).padding(horizontal = 12.dp),
        )
        Text(player.durationText, color = Color.White, style = MaterialTheme.typography.labelMedium)
        val muted = player.volume == 0f
        IconButton(onClick = { player.volume = if (muted) 1f else 0f }) {
            Icon(
                if (muted) Icons.AutoMirrored.Filled.VolumeOff else Icons.AutoMirrored.Filled.VolumeUp,
                contentDescription = if (muted) "Sound on" else "Sound off",
                tint = Color.White,
            )
        }
    }
}

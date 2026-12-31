package app.nectar.ui.media

import android.animation.ValueAnimator
import android.content.Context
import android.net.Uri
import androidx.annotation.OptIn
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.compose.LifecycleStartEffect
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.ByteArrayDataSource
import androidx.media3.datasource.DataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import androidx.media3.ui.PlayerView
import androidx.media3.ui.compose.ContentFrame
import androidx.media3.ui.compose.SURFACE_TYPE_TEXTURE_VIEW
import app.nectar.core.matrix.timeline.MessageBody
import java.io.File
import kotlin.coroutines.cancellation.CancellationException

/** Whether this GIF, sent as a video, plays by itself in the chat. Otherwise it's a still you tap. */
fun playsInline(body: MessageBody.Attachment): Boolean =
    body.isGif && isSmallAnimation(body.sizeBytes) && ValueAnimator.areAnimatorsEnabled()

/**
 * Plays a GIF that came as a video, in the chat: on a loop, without sound, and
 * only while Nectar is on screen. Shows [still] until then, or if the phone
 * can't play it.
 */
@OptIn(UnstableApi::class)
@Composable
fun GifVideo(body: MessageBody.Attachment, still: ImageBitmap?, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val loader = LocalMediaLoader.current
    var video by remember(body.media, loader) { mutableStateOf<ByteArray?>(null) }
    val description = body.caption ?: body.filename
    val stillPicture: @Composable () -> Unit = {
        if (still != null) Image(still, description, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
    }

    LaunchedEffect(body.media, loader) {
        video = try {
            loader?.content(body.media)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }
    }
    val bytes = video
    if (bytes == null) {
        stillPicture()
        return
    }
    val player = remember(bytes) { gifPlayer(context, bytes) }
    DisposableEffect(player) {
        val listener = object : Player.Listener {
            // Too many videos at once for the phone's decoder, or a format it doesn't know.
            override fun onPlayerError(error: PlaybackException) {
                video = null
            }
        }
        player.addListener(listener)
        onDispose { player.release() }
    }
    LifecycleStartEffect(player) {
        player.play()
        onStopOrDispose { player.pause() }
    }
    ContentFrame(
        player = player,
        modifier = modifier.semantics { contentDescription = description },
        // Unlike a SurfaceView, scrolls and clips with the chat.
        surfaceType = SURFACE_TYPE_TEXTURE_VIEW,
        contentScale = ContentScale.Crop,
        shutter = stillPicture,
    )
}

@OptIn(UnstableApi::class)
private fun gifPlayer(context: Context, bytes: ByteArray): ExoPlayer = ExoPlayer.Builder(context).build().apply {
    trackSelectionParameters = trackSelectionParameters.buildUpon().setTrackTypeDisabled(C.TRACK_TYPE_AUDIO, true).build()
    repeatMode = Player.REPEAT_MODE_ONE
    // From memory: no decrypted copy is left on disk.
    val source = DataSource.Factory { ByteArrayDataSource(bytes) }
    setMediaSource(ProgressiveMediaSource.Factory(source).createMediaSource(MediaItem.fromUri(Uri.EMPTY)))
    prepare()
}

/**
 * Plays [file] with the usual controls, or silently on a loop if it's a GIF.
 * Turning the phone or leaving Nectar for a moment keeps the place.
 */
@OptIn(UnstableApi::class)
@Composable
fun VideoPlayer(file: File, isGif: Boolean, onError: () -> Unit, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val reportError by rememberUpdatedState(onError)
    var position by rememberSaveable { mutableLongStateOf(0L) }
    var keepPlaying by rememberSaveable { mutableStateOf(true) }
    var playing by remember { mutableStateOf(false) }
    val player = remember(file) {
        ExoPlayer.Builder(context).build().apply {
            if (isGif) {
                trackSelectionParameters = trackSelectionParameters.buildUpon().setTrackTypeDisabled(C.TRACK_TYPE_AUDIO, true).build()
                repeatMode = Player.REPEAT_MODE_ONE
            } else {
                // Pauses other apps' music, and stops when headphones are unplugged.
                val sound = AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MOVIE).build()
                setAudioAttributes(sound, true)
                setHandleAudioBecomingNoisy(true)
            }
            setMediaItem(MediaItem.fromUri(Uri.fromFile(file)), position)
            prepare()
        }
    }
    DisposableEffect(player) {
        player.addListener(object : Player.Listener {
            override fun onIsPlayingChanged(isPlaying: Boolean) {
                playing = isPlaying
            }

            override fun onPlayerError(error: PlaybackException) = reportError()
        })
        onDispose { player.release() }
    }
    LifecycleStartEffect(player) {
        if (keepPlaying) player.play()
        onStopOrDispose {
            keepPlaying = player.playWhenReady
            position = player.currentPosition
            player.pause()
        }
    }
    AndroidView(
        factory = { PlayerView(it) },
        update = { view ->
            view.useController = !isGif
            view.player = player
            view.keepScreenOn = playing && !isGif
        },
        onRelease = { it.player = null },
        modifier = modifier,
    )
}

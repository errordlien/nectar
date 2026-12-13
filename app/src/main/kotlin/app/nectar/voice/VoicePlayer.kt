package app.nectar.voice

import android.media.AudioAttributes
import android.media.MediaPlayer
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/** What the one voice player in a chat is doing. */
data class VoicePlayback(
    /** Timeline key of the message. */
    val key: String,
    val isPlaying: Boolean,
    val isLoading: Boolean,
    val positionMillis: Long,
    val durationMillis: Long,
) {
    val progress: Float get() = if (durationMillis > 0) (positionMillis.toFloat() / durationMillis).coerceIn(0f, 1f) else 0f
}

/** Plays one voice message at a time; starting another stops the first. */
class VoicePlayer(private val scope: CoroutineScope) {

    private var player: MediaPlayer? = null
    private var ticker: Job? = null
    private val _state = MutableStateFlow<VoicePlayback?>(null)
    val state: StateFlow<VoicePlayback?> = _state.asStateFlow()

    fun markLoading(key: String) {
        stop()
        _state.value = VoicePlayback(key, isPlaying = false, isLoading = true, positionMillis = 0, durationMillis = 0)
    }

    /** Plays [file] for [key] from [startFraction] of the way through. */
    fun play(key: String, file: File, startFraction: Float = 0f) {
        stop()
        val mp = MediaPlayer()
        mp.setAudioAttributes(
            AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                .build(),
        )
        mp.setDataSource(file.path)
        mp.prepare()
        if (startFraction > 0f) mp.seekTo((mp.duration * startFraction).toInt())
        mp.setOnCompletionListener { stop() }
        mp.start()
        player = mp
        tick(key)
    }

    fun pause() {
        val mp = player ?: return
        if (mp.isPlaying) mp.pause()
        ticker?.cancel()
        _state.value = _state.value?.copy(isPlaying = false)
    }

    fun resume() {
        val mp = player ?: return
        val key = _state.value?.key ?: return
        mp.start()
        tick(key)
    }

    fun seek(fraction: Float) {
        val mp = player ?: return
        mp.seekTo((mp.duration * fraction.coerceIn(0f, 1f)).toInt())
        _state.value = _state.value?.copy(positionMillis = mp.currentPosition.toLong())
    }

    /** True if [key] is loaded (playing or paused) in the player. */
    fun has(key: String): Boolean = player != null && _state.value?.key == key

    fun stop() {
        ticker?.cancel()
        player?.let { runCatching { it.stop() }; it.release() }
        player = null
        _state.value = null
    }

    private fun tick(key: String) {
        ticker?.cancel()
        ticker = scope.launch {
            while (isActive) {
                val mp = player ?: break
                _state.value = VoicePlayback(key, mp.isPlaying, false, mp.currentPosition.toLong(), mp.duration.toLong())
                delay(50)
            }
        }
    }
}

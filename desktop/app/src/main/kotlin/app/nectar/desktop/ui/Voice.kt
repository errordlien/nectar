package app.nectar.desktop.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.dp
import app.nectar.core.matrix.timeline.MessageBody
import app.nectar.desktop.media.OpusVoice
import app.nectar.desktop.media.Pcm
import java.io.File
import javax.sound.sampled.AudioFormat
import javax.sound.sampled.AudioSystem
import javax.sound.sampled.DataLine
import javax.sound.sampled.SourceDataLine
import javax.sound.sampled.TargetDataLine
import kotlin.math.sqrt
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** What the one active voice message is doing. */
data class VoicePlayback(
    val key: String,
    val isLoading: Boolean = false,
    val isPlaying: Boolean = false,
    val positionMillis: Long = 0,
    val durationMillis: Long = 0,
    /** Set when this file can't be played here (not Ogg/Opus). */
    val error: String? = null,
) {
    val progress: Float get() = if (durationMillis > 0) (positionMillis.toFloat() / durationMillis).coerceIn(0f, 1f) else 0f
}

/**
 * Plays voice messages through Java Sound. Ogg/Opus (what WhatsApp, Signal
 * and Element send) is decoded in-process; one message plays at a time.
 */
class VoicePlayer(private val scope: CoroutineScope) {
    private val _state = MutableStateFlow<VoicePlayback?>(null)
    val state: StateFlow<VoicePlayback?> = _state.asStateFlow()

    private var pcm: Pcm? = null
    @Volatile private var position = 0
    @Volatile private var playing = false
    private var job: Job? = null

    /** Plays or pauses [key]; [load] fetches the file the first time. */
    fun toggle(key: String, load: suspend () -> ByteArray) {
        val current = _state.value
        if (current?.key == key && pcm != null) {
            if (playing) pause() else start(key)
            return
        }
        stop()
        _state.value = VoicePlayback(key, isLoading = true)
        scope.launch {
            val decoded = runCatching { withContext(Dispatchers.IO) { OpusVoice.decode(load()) } }
            if (_state.value?.key != key) return@launch
            decoded.onSuccess {
                pcm = it
                position = 0
                start(key)
            }.onFailure {
                _state.value = VoicePlayback(key, error = "Can't play this format here")
            }
        }
    }

    fun seek(key: String, fraction: Float) {
        val p = pcm ?: return
        if (_state.value?.key != key) return
        position = (fraction.coerceIn(0f, 1f) * p.samples.size).toInt()
        publish(key)
    }

    fun stop() {
        playing = false
        job?.cancel()
        job = null
        pcm = null
        position = 0
        _state.value = null
    }

    private fun pause() {
        playing = false
        _state.value?.let { publish(it.key) }
    }

    private fun start(key: String) {
        val p = pcm ?: return
        if (position >= p.samples.size) position = 0
        playing = true
        publish(key)
        job?.cancel()
        job = scope.launch(Dispatchers.IO) {
            val format = AudioFormat(p.sampleRate.toFloat(), 16, 1, true, false)
            val line = runCatching { AudioSystem.getLine(DataLine.Info(SourceDataLine::class.java, format)) as SourceDataLine }
                .getOrElse {
                    playing = false
                    _state.value = VoicePlayback(key, error = "No speakers or headphones found")
                    return@launch
                }
            try {
                line.open(format, p.sampleRate / 5 * 2)
                line.start()
                val chunk = p.sampleRate / 20 // 50 ms
                val bytes = ByteArray(chunk * 2)
                while (isActive && playing && position < p.samples.size) {
                    val from = position
                    val n = minOf(chunk, p.samples.size - from)
                    for (i in 0 until n) {
                        val s = p.samples[from + i].toInt()
                        bytes[2 * i] = s.toByte()
                        bytes[2 * i + 1] = (s shr 8).toByte()
                    }
                    line.write(bytes, 0, n * 2)
                    // A seek during the write wins.
                    if (position == from) position = from + n
                    publish(key)
                }
                if (playing) line.drain() else line.flush()
            } finally {
                line.stop()
                line.close()
            }
            if (playing && position >= p.samples.size) {
                playing = false
                position = 0
                publish(key)
            }
        }
    }

    private fun publish(key: String) {
        val p = pcm ?: return
        _state.value = VoicePlayback(
            key,
            isPlaying = playing,
            positionMillis = position * 1000L / p.sampleRate,
            durationMillis = p.durationMillis,
        )
    }
}

/** A finished recording, ready for ConversationTimeline.sendVoice. */
class VoiceRecording(val file: File, val durationMillis: Long, val waveform: List<Float>)

/**
 * Records from the default microphone through Java Sound and encodes to
 * Ogg/Opus, so bridges pass it on as a proper voice note.
 */
class VoiceRecorder(private val scope: CoroutineScope) {
    private val _elapsed = MutableStateFlow(0L)
    val elapsedMillis: StateFlow<Long> = _elapsed.asStateFlow()
    private val _levels = MutableStateFlow<List<Float>>(emptyList())
    /** Recent loudness, oldest first, for the live meter. */
    val levels: StateFlow<List<Float>> = _levels.asStateFlow()

    private var line: TargetDataLine? = null
    private var job: Job? = null
    private var rate = 48_000
    private val samples = java.io.ByteArrayOutputStream()

    /** Opens the microphone; throws with a readable message if there isn't one. */
    fun start() {
        val (opened, openedRate) = RATES.firstNotNullOfOrNull { r ->
            val format = AudioFormat(r.toFloat(), 16, 1, true, false)
            runCatching {
                val l = AudioSystem.getLine(DataLine.Info(TargetDataLine::class.java, format)) as TargetDataLine
                l.open(format, r / 5 * 2)
                l to r
            }.getOrNull()
        } ?: throw IllegalStateException(
            "Couldn't open a microphone. Check one is plugged in and that Windows Settings → Privacy & security → " +
                "Microphone lets desktop apps use it.",
        )
        line = opened
        rate = openedRate
        samples.reset()
        _elapsed.value = 0
        _levels.value = emptyList()
        opened.start()
        job = scope.launch(Dispatchers.IO) {
            val buffer = ByteArray(rate / 10 * 2) // 100 ms
            while (isActive) {
                val n = runCatching { opened.read(buffer, 0, buffer.size) }.getOrDefault(-1)
                if (n <= 0) break
                samples.write(buffer, 0, n)
                var sum = 0.0
                for (i in 0 until n / 2) {
                    val s = ((buffer[2 * i + 1].toInt() shl 8) or (buffer[2 * i].toInt() and 0xff)).toShort().toDouble()
                    sum += s * s
                }
                val level = (sqrt(sum / (n / 2).coerceAtLeast(1)) / Short.MAX_VALUE * 3).toFloat().coerceIn(0.02f, 1f)
                _levels.value = (_levels.value + level).takeLast(METER_POINTS)
                _elapsed.value = samples.size() / 2 * 1000L / rate
            }
        }
    }

    /** Stops and encodes; null if it was too short to be worth sending. */
    suspend fun finish(): VoiceRecording? {
        val bytes = stopLine()
        val pcm = ShortArray(bytes.size / 2) { i -> ((bytes[2 * i + 1].toInt() shl 8) or (bytes[2 * i].toInt() and 0xff)).toShort() }
        val millis = pcm.size * 1000L / rate
        if (millis < 700) return null
        return withContext(Dispatchers.Default) {
            val ogg = OpusVoice.encode(pcm, rate)
            val file = File.createTempFile("nectar-voice-", ".ogg").apply { deleteOnExit() }
            file.writeBytes(ogg)
            VoiceRecording(file, millis, OpusVoice.loudness(pcm, rate, windowMillis = 100))
        }
    }

    /** Stops without sending; safe to call while the screen is going away. */
    fun cancel() {
        line?.let { runCatching { it.stop(); it.close() } }
        line = null
        job?.cancel()
        job = null
        samples.reset()
    }

    private suspend fun stopLine(): ByteArray {
        line?.let { it.stop(); it.close() }
        line = null
        job?.join()
        job = null
        return samples.toByteArray()
    }

    companion object {
        const val METER_POINTS = 60
        // Opus-native rates, best first.
        private val RATES = listOf(48_000, 16_000, 24_000, 12_000, 8_000)
    }
}

private val FLAT_WAVEFORM = List(40) { 0.3f }

/** A voice message bubble: play/pause, waveform (click to seek), time. */
@Composable
fun VoiceContent(body: MessageBody.Voice, key: String, player: VoicePlayer, load: suspend () -> ByteArray, onOpenElsewhere: () -> Unit) {
    val all by player.state.collectAsState()
    val playback = all?.takeIf { it.key == key }
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.width(280.dp)) {
        Box(Modifier.size(40.dp), contentAlignment = Alignment.Center) {
            if (playback?.isLoading == true) {
                CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 2.dp)
            } else {
                FilledIconButton(onClick = { player.toggle(key, load) }, modifier = Modifier.size(40.dp)) {
                    Icon(
                        if (playback?.isPlaying == true) Icons.Filled.Pause else Icons.Filled.PlayArrow,
                        if (playback?.isPlaying == true) "Pause" else "Play voice message",
                    )
                }
            }
        }
        Spacer(Modifier.width(8.dp))
        Waveform(
            levels = body.waveform.ifEmpty { FLAT_WAVEFORM },
            progress = playback?.progress ?: 0f,
            played = MaterialTheme.colorScheme.primary,
            unplayed = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.35f),
            modifier = Modifier.weight(1f).height(32.dp).pointerInput(key) {
                detectTapGestures { offset -> player.seek(key, (offset.x / size.width).coerceIn(0f, 1f)) }
            },
        )
        Spacer(Modifier.width(8.dp))
        val shown = when {
            playback != null && playback.positionMillis > 0 -> playback.positionMillis
            else -> body.durationMillis ?: playback?.durationMillis ?: 0
        }
        Text(formatDuration(shown), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
    playback?.error?.let {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(it, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.error)
            TextButton(onClick = onOpenElsewhere) { Text("Open in another app") }
        }
    }
}

/** Replaces the composer while recording: discard, live meter + timer, send. */
@Composable
fun RecordingBar(recorder: VoiceRecorder, onCancel: () -> Unit, onSend: () -> Unit) {
    val elapsed by recorder.elapsedMillis.collectAsState()
    val levels by recorder.levels.collectAsState()
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        IconButton(onClick = onCancel) { Icon(Icons.Outlined.Delete, "Discard recording (Esc)", tint = MaterialTheme.colorScheme.error) }
        Box(Modifier.size(10.dp).background(Color(0xFFE53935), CircleShape))
        Text(formatDuration(elapsed), style = MaterialTheme.typography.titleSmall)
        Waveform(
            levels = List((VoiceRecorder.METER_POINTS - levels.size).coerceAtLeast(0)) { 0.02f } + levels,
            progress = 1f,
            played = MaterialTheme.colorScheme.primary,
            unplayed = MaterialTheme.colorScheme.outline,
            modifier = Modifier.weight(1f).height(32.dp),
        )
        FilledIconButton(onClick = onSend, modifier = Modifier.size(44.dp)) {
            Icon(Icons.AutoMirrored.Filled.Send, "Send voice message")
        }
    }
}

@Composable
private fun Waveform(levels: List<Float>, progress: Float, played: Color, unplayed: Color, modifier: Modifier) {
    Canvas(modifier) {
        if (levels.isEmpty()) return@Canvas
        val maxBars = (size.width / 4.dp.toPx()).toInt().coerceAtLeast(1)
        val bars = if (levels.size <= maxBars) {
            levels
        } else {
            List(maxBars) { i ->
                val from = i * levels.size / maxBars
                val to = ((i + 1) * levels.size / maxBars).coerceAtLeast(from + 1)
                levels.subList(from, to).max()
            }
        }
        val step = size.width / bars.size
        val barWidth = (step * 0.6f).coerceAtLeast(1f)
        val minHeight = 2.dp.toPx()
        bars.forEachIndexed { i, level ->
            val h = (level.coerceIn(0f, 1f) * size.height).coerceAtLeast(minHeight)
            val x = i * step + (step - barWidth) / 2
            drawRoundRect(
                color = if ((i + 0.5f) / bars.size <= progress) played else unplayed,
                topLeft = Offset(x, (size.height - h) / 2),
                size = Size(barWidth, h),
                cornerRadius = CornerRadius(barWidth / 2),
            )
        }
    }
}

private fun formatDuration(millis: Long): String {
    val total = (millis / 1000).coerceAtLeast(0)
    return "%d:%02d".format(total / 60, total % 60)
}

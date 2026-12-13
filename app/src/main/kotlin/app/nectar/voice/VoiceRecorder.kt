package app.nectar.voice

import android.content.Context
import android.media.MediaRecorder
import android.os.Build
import android.os.SystemClock
import java.io.File
import java.util.UUID
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/** A finished recording, ready to send. */
class VoiceRecording(val file: File, val mimetype: String, val durationMillis: Long, val waveform: List<Float>)

/**
 * Records a voice message. Ogg/Opus on Android 10+ (what Element, WhatsApp
 * and Signal bridges expect for voice notes), AAC in MP4 before that.
 * Samples loudness every [SAMPLE_MS] for the waveform.
 */
class VoiceRecorder(private val context: Context, private val scope: CoroutineScope) {

    private var recorder: MediaRecorder? = null
    private var file: File? = null
    private var mimetype = ""
    private var startedAt = 0L
    private var sampler: Job? = null
    private val samples = mutableListOf<Float>()

    private val _elapsedMillis = MutableStateFlow(0L)
    val elapsedMillis: StateFlow<Long> = _elapsedMillis.asStateFlow()

    /** Recent loudness, 0..1, for the live meter. */
    private val _levels = MutableStateFlow<List<Float>>(emptyList())
    val levels: StateFlow<List<Float>> = _levels.asStateFlow()

    val isRecording: Boolean get() = recorder != null

    /** Throws if the mic is unavailable. */
    fun start() {
        check(recorder == null) { "Already recording" }
        val dir = File(context.cacheDir, "voice").apply { mkdirs() }
        // Day-old leftovers from cancelled or crashed recordings.
        dir.listFiles()?.filter { it.lastModified() < System.currentTimeMillis() - 86_400_000 }?.forEach { it.delete() }
        val ogg = Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q
        val out = File(dir, "${UUID.randomUUID()}.${if (ogg) "ogg" else "m4a"}")
        mimetype = if (ogg) "audio/ogg" else "audio/mp4"
        val r = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) MediaRecorder(context) else @Suppress("DEPRECATION") MediaRecorder()
        try {
            r.setAudioSource(MediaRecorder.AudioSource.MIC)
            if (ogg) {
                r.setOutputFormat(MediaRecorder.OutputFormat.OGG)
                r.setAudioEncoder(MediaRecorder.AudioEncoder.OPUS)
            } else {
                r.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
                r.setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
            }
            r.setAudioChannels(1)
            r.setAudioSamplingRate(48_000)
            r.setAudioEncodingBitRate(32_000)
            r.setMaxDuration(MAX_DURATION_MS)
            r.setOutputFile(out.path)
            r.prepare()
            r.start()
        } catch (e: Exception) {
            r.release()
            out.delete()
            throw e
        }
        recorder = r
        file = out
        samples.clear()
        startedAt = SystemClock.elapsedRealtime()
        sampler = scope.launch(Dispatchers.Default) {
            while (isActive) {
                delay(SAMPLE_MS)
                val amp = runCatching { recorder?.maxAmplitude ?: 0 }.getOrDefault(0)
                // Perceived loudness is roughly logarithmic; sqrt is a cheap stand-in.
                val level = kotlin.math.sqrt((amp / 32767f).coerceIn(0f, 1f))
                synchronized(samples) { samples += level }
                _elapsedMillis.value = SystemClock.elapsedRealtime() - startedAt
                _levels.value = synchronized(samples) { samples.takeLast(METER_POINTS) }
                if (_elapsedMillis.value >= MAX_DURATION_MS) break
            }
        }
    }

    /** Stops and returns the recording, or null if it was too short to keep. */
    fun stop(): VoiceRecording? {
        val r = recorder ?: return null
        val out = file
        val duration = SystemClock.elapsedRealtime() - startedAt
        sampler?.cancel()
        val ok = runCatching { r.stop() }.isSuccess
        r.release()
        recorder = null
        reset()
        if (!ok || out == null || duration < MIN_DURATION_MS) {
            out?.delete()
            return null
        }
        return VoiceRecording(out, mimetype, duration, synchronized(samples) { samples.toList() })
    }

    /** Stops and throws the recording away. */
    fun cancel() {
        val r = recorder ?: return
        sampler?.cancel()
        runCatching { r.stop() }
        r.release()
        recorder = null
        file?.delete()
        reset()
    }

    private fun reset() {
        file = null
        _elapsedMillis.value = 0
        _levels.value = emptyList()
    }

    companion object {
        const val SAMPLE_MS = 100L
        const val METER_POINTS = 40
        const val MIN_DURATION_MS = 700L
        const val MAX_DURATION_MS = 15 * 60_000
    }
}

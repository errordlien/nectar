package app.nectar.desktop.media

import javax.sound.sampled.AudioFormat
import javax.sound.sampled.AudioSystem
import javax.sound.sampled.Clip
import kotlin.math.PI
import kotlin.math.min
import kotlin.math.sin

/** A soft two-note ring, repeated until stopped. Made here, so there's no sound file to license. */
class Ringtone {
    private var clip: Clip? = null

    /** Silent if this PC has nothing to play sound on. */
    fun start() {
        clip = runCatching {
            AudioSystem.getClip().apply {
                val pcm = samples()
                open(AudioFormat(RATE.toFloat(), 16, 1, true, false), pcm, 0, pcm.size)
                loop(Clip.LOOP_CONTINUOUSLY)
            }
        }.getOrNull()
    }

    fun stop() {
        clip?.run {
            stop()
            close()
        }
        clip = null
    }

    internal companion object {
        const val RATE = 22_050
        private val NOTES = listOf(0.0 to 659.25, 0.22 to 830.61, 0.44 to 659.25, 0.66 to 830.61)
        private const val NOTE_SECONDS = 0.5
        private const val LOOP_SECONDS = 3.0

        /** One loop, 16-bit little-endian mono. */
        fun samples(): ByteArray {
            val mix = DoubleArray((RATE * LOOP_SECONDS).toInt())
            NOTES.forEach { (at, frequency) ->
                val first = (at * RATE).toInt()
                val count = (NOTE_SECONDS * RATE).toInt()
                for (i in 0 until count) {
                    val t = i.toDouble() / RATE
                    // Quick fade in, long fade out: a chime rather than a beep.
                    val envelope = min(t / 0.01, 1.0) * (1 - i.toDouble() / count).let { it * it }
                    mix[first + i] += 0.3 * envelope * (sin(2 * PI * frequency * t) + 0.3 * sin(4 * PI * frequency * t))
                }
            }
            return ByteArray(mix.size * 2).also { out ->
                mix.forEachIndexed { i, value ->
                    val sample = (value.coerceIn(-1.0, 1.0) * Short.MAX_VALUE).toInt()
                    out[2 * i] = sample.toByte()
                    out[2 * i + 1] = (sample shr 8).toByte()
                }
            }
        }
    }
}

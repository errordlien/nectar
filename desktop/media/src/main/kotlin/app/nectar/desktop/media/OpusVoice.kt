package app.nectar.desktop.media

import io.github.jaredmdobson.concentus.OpusApplication
import io.github.jaredmdobson.concentus.OpusDecoder
import io.github.jaredmdobson.concentus.OpusEncoder
import io.github.jaredmdobson.concentus.OpusSignal
import java.io.ByteArrayOutputStream
import kotlin.math.sqrt
import kotlin.random.Random

/** Decoded audio: mono 16-bit PCM. */
class Pcm(val samples: ShortArray, val sampleRate: Int) {
    val durationMillis: Long get() = samples.size * 1000L / sampleRate
}

/**
 * Ogg/Opus voice messages, encoded and decoded in pure Java (Concentus), so
 * the Windows app needs no native codec. Voice is mono; Opus always decodes
 * at 48 kHz.
 */
object OpusVoice {
    const val DECODE_RATE = 48_000
    private val supportedRates = setOf(8_000, 12_000, 16_000, 24_000, 48_000)
    private const val FRAMES_PER_PAGE = 50 // 1 s of 20 ms frames
    private const val BITRATE = 32_000

    fun isSupportedRate(rate: Int) = rate in supportedRates

    /** Encodes mono [pcm] recorded at [sampleRate] (8, 12, 16, 24 or 48 kHz) to an Ogg/Opus file. */
    fun encode(pcm: ShortArray, sampleRate: Int): ByteArray {
        require(sampleRate in supportedRates) { "Opus can't encode at $sampleRate Hz" }
        val encoder = OpusEncoder(sampleRate, 1, OpusApplication.OPUS_APPLICATION_VOIP)
        encoder.setBitrate(BITRATE)
        encoder.setSignalType(OpusSignal.OPUS_SIGNAL_VOICE)
        encoder.setComplexity(8)
        // Lookahead is in input samples; the header and granules count 48 kHz samples.
        val scale = DECODE_RATE / sampleRate
        val preSkip = encoder.lookahead * scale
        val frame = sampleRate / 50
        val writer = OggWriter(Random.nextInt())
        writer.page(listOf(opusHead(preSkip, sampleRate)), 0, Ogg.FLAG_BOS)
        writer.page(listOf(opusTags()), 0, 0)

        val packet = ByteArray(1500)
        val buffer = ShortArray(frame)
        val pagePackets = ArrayList<ByteArray>()
        var encoded48 = 0L
        val frames = maxOf(1, (pcm.size + frame - 1) / frame)
        for (i in 0 until frames) {
            buffer.fill(0)
            val from = i * frame
            System.arraycopy(pcm, from, buffer, 0, minOf(frame, pcm.size - from).coerceAtLeast(0))
            val len = encoder.encode(buffer, 0, frame, packet, 0, packet.size)
            pagePackets.add(packet.copyOf(len))
            encoded48 += frame * scale
            val last = i == frames - 1
            if (pagePackets.size == FRAMES_PER_PAGE || last) {
                // The final granule trims the padding in the last frame.
                val granule = if (last) preSkip + pcm.size.toLong() * scale else preSkip + encoded48
                writer.page(pagePackets.toList(), granule, if (last) Ogg.FLAG_EOS else 0)
                pagePackets.clear()
            }
        }
        return writer.bytes()
    }

    /** Decodes an Ogg/Opus file to mono 48 kHz PCM (stereo is mixed down). */
    fun decode(ogg: ByteArray): Pcm {
        val packets = OggReader.packets(ogg)
        require(packets.size >= 2) { "No Opus stream in this file" }
        val head = packets[0]
        require(head.size >= 19 && String(head, 0, 8, Charsets.US_ASCII) == "OpusHead") { "Not an Opus file" }
        val channels = (head[9].toInt() and 0xff).coerceIn(1, 2)
        val preSkip = readShortLE(head, 10)
        val decoder = OpusDecoder(DECODE_RATE, channels)
        val maxFrame = 5760 // 120 ms at 48 kHz
        val pcm = ShortArray(maxFrame * channels)
        val out = ShortArrayBuilder()
        var toSkip = preSkip
        for (p in packets.drop(2)) {
            if (p.isEmpty()) continue
            val n = runCatching { decoder.decode(p, 0, p.size, pcm, 0, maxFrame, false) }.getOrElse { continue }
            for (s in 0 until n) {
                if (toSkip > 0) { toSkip--; continue }
                val v = if (channels == 1) pcm[s].toInt() else (pcm[2 * s] + pcm[2 * s + 1]) / 2
                out.add(v.toShort())
            }
        }
        return Pcm(out.toArray(), DECODE_RATE)
    }

    /** Loudness per [windowMillis] of [pcm], 0..1 (RMS), for the waveform. */
    fun loudness(pcm: ShortArray, sampleRate: Int, windowMillis: Int = 50): List<Float> {
        val window = (sampleRate * windowMillis / 1000).coerceAtLeast(1)
        return (pcm.indices step window).map { start ->
            val end = minOf(pcm.size, start + window)
            var sum = 0.0
            for (i in start until end) sum += pcm[i].toDouble() * pcm[i]
            (sqrt(sum / (end - start)) / Short.MAX_VALUE).toFloat().coerceIn(0f, 1f)
        }
    }

    private fun opusHead(preSkip: Int, inputRate: Int): ByteArray {
        val b = ByteArrayOutputStream()
        b.write("OpusHead".toByteArray(Charsets.US_ASCII))
        b.write(1) // version
        b.write(1) // channels
        b.write(preSkip and 0xff); b.write((preSkip ushr 8) and 0xff)
        for (i in 0 until 4) b.write((inputRate ushr (8 * i)) and 0xff)
        b.write(0); b.write(0) // output gain
        b.write(0) // channel mapping family
        return b.toByteArray()
    }

    private fun opusTags(): ByteArray {
        val vendor = "Nectar".toByteArray()
        val b = ByteArrayOutputStream()
        b.write("OpusTags".toByteArray(Charsets.US_ASCII))
        for (i in 0 until 4) b.write((vendor.size ushr (8 * i)) and 0xff)
        b.write(vendor)
        for (i in 0 until 4) b.write(0) // no comments
        return b.toByteArray()
    }
}

private class ShortArrayBuilder {
    private var data = ShortArray(48_000)
    private var size = 0
    fun add(v: Short) {
        if (size == data.size) data = data.copyOf(data.size * 2)
        data[size++] = v
    }
    fun toArray(): ShortArray = data.copyOf(size)
}

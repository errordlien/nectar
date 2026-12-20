package app.nectar.desktop.media

import java.io.ByteArrayOutputStream

/**
 * Just enough of the Ogg container (RFC 3533) to write and read Ogg/Opus
 * voice messages, the format WhatsApp, Signal and Element use.
 */
internal object Ogg {
    private val crcTable = IntArray(256).also { t ->
        for (i in 0 until 256) {
            var r = i shl 24
            repeat(8) { r = if (r and 0x80000000.toInt() != 0) (r shl 1) xor 0x04c11db7 else r shl 1 }
            t[i] = r
        }
    }

    fun crc(data: ByteArray): Int {
        var crc = 0
        for (b in data) crc = (crc shl 8) xor crcTable[((crc ushr 24) xor (b.toInt() and 0xff)) and 0xff]
        return crc
    }

    const val FLAG_CONTINUED = 0x01
    const val FLAG_BOS = 0x02
    const val FLAG_EOS = 0x04
}

/** Writes packets into Ogg pages for one logical stream. */
internal class OggWriter(private val serial: Int) {
    private val out = ByteArrayOutputStream()
    private var sequence = 0

    /**
     * Writes [packets] as one page whose last packet ends at [granule].
     * Packets here are small (voice frames), so one page never needs more
     * than 255 lacing values; callers keep pages to about a second.
     */
    fun page(packets: List<ByteArray>, granule: Long, flags: Int) {
        val lacing = ByteArrayOutputStream()
        packets.forEach { p ->
            var left = p.size
            while (left >= 255) { lacing.write(255); left -= 255 }
            lacing.write(left)
        }
        val segments = lacing.toByteArray()
        require(segments.size <= 255) { "Too many segments for one Ogg page" }
        val header = ByteArrayOutputStream()
        header.write("OggS".toByteArray(Charsets.US_ASCII))
        header.write(0) // version
        header.write(flags)
        writeLongLE(header, granule)
        writeIntLE(header, serial)
        writeIntLE(header, sequence++)
        writeIntLE(header, 0) // CRC, filled in below
        header.write(segments.size)
        header.write(segments)
        packets.forEach { header.write(it) }
        val page = header.toByteArray()
        val crc = Ogg.crc(page)
        page[22] = crc.toByte()
        page[23] = (crc ushr 8).toByte()
        page[24] = (crc ushr 16).toByte()
        page[25] = (crc ushr 24).toByte()
        out.write(page)
    }

    fun bytes(): ByteArray = out.toByteArray()
}

/** Splits an Ogg file into the packets of its first logical stream. */
internal object OggReader {
    fun packets(data: ByteArray): List<ByteArray> {
        val packets = ArrayList<ByteArray>()
        var pending = ByteArrayOutputStream()
        var pos = 0
        var serial: Int? = null
        while (pos + 27 <= data.size) {
            if (data[pos] != 'O'.code.toByte() || data[pos + 1] != 'g'.code.toByte() ||
                data[pos + 2] != 'g'.code.toByte() || data[pos + 3] != 'S'.code.toByte()
            ) {
                throw IllegalArgumentException("Not an Ogg file (bad page at $pos)")
            }
            val pageSerial = readIntLE(data, pos + 14)
            val count = data[pos + 26].toInt() and 0xff
            val lacingStart = pos + 27
            var bodyPos = lacingStart + count
            if (bodyPos > data.size) break
            val mine = serial == null || serial == pageSerial
            if (serial == null) serial = pageSerial
            for (i in 0 until count) {
                val len = data[lacingStart + i].toInt() and 0xff
                if (bodyPos + len > data.size) return packets
                if (mine) {
                    pending.write(data, bodyPos, len)
                    if (len < 255) {
                        packets.add(pending.toByteArray())
                        pending = ByteArrayOutputStream()
                    }
                }
                bodyPos += len
            }
            pos = bodyPos
        }
        return packets
    }
}

private fun writeIntLE(out: ByteArrayOutputStream, v: Int) {
    out.write(v and 0xff); out.write((v ushr 8) and 0xff); out.write((v ushr 16) and 0xff); out.write((v ushr 24) and 0xff)
}

private fun writeLongLE(out: ByteArrayOutputStream, v: Long) {
    writeIntLE(out, v.toInt()); writeIntLE(out, (v ushr 32).toInt())
}

internal fun readIntLE(b: ByteArray, at: Int): Int =
    (b[at].toInt() and 0xff) or ((b[at + 1].toInt() and 0xff) shl 8) or
        ((b[at + 2].toInt() and 0xff) shl 16) or ((b[at + 3].toInt() and 0xff) shl 24)

internal fun readShortLE(b: ByteArray, at: Int): Int = (b[at].toInt() and 0xff) or ((b[at + 1].toInt() and 0xff) shl 8)

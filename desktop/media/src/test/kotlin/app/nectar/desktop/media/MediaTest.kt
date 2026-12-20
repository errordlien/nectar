package app.nectar.desktop.media

import kotlin.math.PI
import kotlin.math.sin
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class OpusVoiceTest {
    private fun tone(rate: Int, millis: Int): ShortArray =
        ShortArray(rate * millis / 1000) { i -> (sin(2 * PI * 440 * i / rate) * 12_000).toInt().toShort() }

    @Test
    fun oggCrcMatchesKnownValue() {
        // Ogg's CRC (poly 04c11db7, init 0, no reflection or final xor) of "123456789".
        assertEquals(0x89A1897F.toInt(), Ogg.crc("123456789".toByteArray()))
    }

    @Test
    fun roundTripKeepsDurationAndLoudness() {
        for (rate in listOf(48_000, 16_000)) {
            val input = tone(rate, 1_530)
            val ogg = OpusVoice.encode(input, rate)
            assertEquals("OggS", String(ogg, 0, 4))
            val decoded = OpusVoice.decode(ogg)
            assertEquals(48_000, decoded.sampleRate)
            // Pre-skip removed; the last frame's padding is still decoded, so allow up to one frame over.
            val expected = input.size * (48_000 / rate)
            assertTrue("rate $rate: ${decoded.samples.size} vs $expected", decoded.samples.size in expected..expected + 960)
            val loud = OpusVoice.loudness(decoded.samples, 48_000).drop(4).dropLast(4)
            assertTrue(loud.average() > 0.15)
        }
    }

    @Test
    fun pagesSpanLongRecordings() {
        val ogg = OpusVoice.encode(tone(48_000, 3_200), 48_000)
        val packets = OggReader.packets(ogg)
        // OpusHead + OpusTags + 160 frames of 20 ms.
        assertEquals(162, packets.size)
    }
}

class KlipyParseTest {
    @Test
    fun parsesFilesAndPaging() {
        val json = """
            {"result":true,"data":{"data":[
              {"id":12,"slug":"hi","title":"Hi","type":"gif","file":{
                "hd":{"gif":{"url":"https://static.klipy.com/hd.gif","width":498,"height":280,"size":900000}},
                "md":{"gif":{"url":"https://static.klipy.com/md.gif","width":320,"height":180,"size":400000}},
                "sm":{"gif":{"url":"https://static.klipy.com/sm.gif","width":220,"height":124}}}},
              {"type":"ad","file":{}},
              {"id":13,"title":"no files"}
            ],"current_page":2,"per_page":24,"has_next":true}}
        """.trimIndent()
        val page = KlipyClient.parse(json)
        assertEquals(1, page.results.size)
        val r = page.results[0]
        assertEquals("12", r.id)
        assertEquals("https://static.klipy.com/md.gif", r.full.url)
        assertEquals(320, r.full.width)
        assertEquals("https://static.klipy.com/sm.gif", r.preview.url)
        assertNull(r.preview.sizeBytes)
        assertEquals(3, page.nextPage)
    }

    @Test
    fun lastPageHasNoNext() {
        val page = KlipyClient.parse("""{"result":true,"data":{"data":[],"current_page":5,"has_next":false}}""")
        assertTrue(page.results.isEmpty())
        assertNull(page.nextPage)
    }
}

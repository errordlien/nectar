package app.nectar.core.matrix.timeline

import org.junit.Assert.assertEquals
import org.junit.Test

class WaveformTest {

    @Test
    fun normalisesWireValues() {
        assertEquals(listOf(0f, 0.5f, 1f), Waveform.normalise(listOf(0, 512, 1024)))
        // A sender using a bigger scale still fits 0..1.
        assertEquals(listOf(0.5f, 1f), Waveform.normalise(listOf(1024, 2048)))
        assertEquals(emptyList<Float>(), Waveform.normalise(emptyList()))
    }

    @Test
    fun resamplesByPeakAndScalesToLoudest() {
        val samples = List(1000) { if (it == 500) 0.5f else 0.1f }
        val out = Waveform.resample(samples, 100)
        assertEquals(100, out.size)
        assertEquals(1f, out[50])
        assertEquals(0.2f, out[0], 0.0001f)
    }

    @Test
    fun shortAndSilentInputs() {
        assertEquals(listOf(0.5f, 1f), Waveform.resample(listOf(0.2f, 0.4f), 100))
        assertEquals(listOf(0f, 0f), Waveform.resample(listOf(0f, 0f), 100))
    }
}

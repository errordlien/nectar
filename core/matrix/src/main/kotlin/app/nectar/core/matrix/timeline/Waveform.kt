package app.nectar.core.matrix.timeline

/** Voice-message waveforms (MSC3246): integers 0..1024 on the wire, 0..1 in Nectar. */
object Waveform {
    /** Points sent with a recording; Element and Element X use about this many. */
    const val SEND_POINTS = 100

    private const val WIRE_MAX = 1024f

    /** Wire values to 0..1. Tolerates senders that use a different scale. */
    fun normalise(values: List<Int>): List<Float> {
        if (values.isEmpty()) return emptyList()
        val max = maxOf(WIRE_MAX, values.max().toFloat())
        return values.map { (it.coerceAtLeast(0) / max).coerceIn(0f, 1f) }
    }

    /**
     * Resamples [samples] to [points] by taking the loudest sample per bucket,
     * then scales so the loudest point is 1 (quiet recordings stay readable).
     */
    fun resample(samples: List<Float>, points: Int): List<Float> {
        if (samples.isEmpty() || points <= 0) return emptyList()
        val out = if (samples.size <= points) {
            samples
        } else {
            List(points) { i ->
                val from = i * samples.size / points
                val to = ((i + 1) * samples.size / points).coerceAtLeast(from + 1)
                samples.subList(from, to).max()
            }
        }
        val peak = out.max()
        return if (peak <= 0f) out.map { 0f } else out.map { (it / peak).coerceIn(0f, 1f) }
    }
}

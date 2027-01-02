package app.nectar.ui.shared

import androidx.compose.foundation.Canvas
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp

/** Bars shown when a voice message came without a waveform. */
internal val FLAT_WAVEFORM = List(40) { 0.3f }

@Composable
internal fun Waveform(levels: List<Float>, progress: Float, played: Color, unplayed: Color, modifier: Modifier) {
    Canvas(modifier) {
        if (levels.isEmpty()) return@Canvas
        // Fit the bars to the width: merge samples if there are too many.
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

internal fun formatDuration(millis: Long): String {
    val total = (millis / 1000).coerceAtLeast(0)
    return "%d:%02d".format(total / 60, total % 60)
}

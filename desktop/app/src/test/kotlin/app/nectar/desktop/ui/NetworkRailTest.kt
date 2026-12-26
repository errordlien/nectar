package app.nectar.desktop.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.unit.dp
import java.io.File
import org.jetbrains.skia.Bitmap
import org.junit.Assert.assertTrue
import org.junit.Test

/** The rail's unread counts, drawn off screen. */
@OptIn(ExperimentalComposeUiApi::class)
class NetworkRailTest {
    @Test
    fun `the whole count shows, over the corner of the logo`() {
        for ((name, count) in mapOf("3" to RailCount(3, 0), "33" to RailCount(33, 0), "99+" to RailCount(250, 0), "@12" to RailCount(20, 12))) {
            var badge = 0
            // The rail's width; the logo takes 12 to 60.
            val scene = ImageComposeScene(72, 64) {
                NectarTheme {
                    badge = MaterialTheme.colorScheme.error.toArgb()
                    Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.surfaceContainerHighest)) {
                        RailButton("WhatsApp", selected = false, count = count, onClick = {}) { shape ->
                            Box(Modifier.size(48.dp).background(Color.Green, shape))
                        }
                    }
                }
            }
            try {
                scene.render(0).close()
                scene.render(500_000_000).use { image ->
                    System.getenv("NECTAR_SCREENSHOTS")?.let { File(it, "rail-badge-$name.png").writeBytes(image.encodeToData()!!.bytes) }
                    val points = Bitmap.makeFromImage(image).use { b ->
                        (0 until 64).flatMap { y -> (0 until 72).filter { x -> b.getColor(x, y) == badge }.map { x -> x to y } }
                    }
                    assertTrue("$name: no badge", points.isNotEmpty())
                    val left = points.minOf { it.first }
                    val right = points.maxOf { it.first }
                    val top = points.minOf { it.second }
                    val bottom = points.maxOf { it.second }
                    val where = "$name: badge at $left..$right, $top..$bottom"
                    // Whole: 16 high less a blended row at either edge, at least as wide, and inside the rail.
                    assertTrue(where, bottom - top + 1 >= 14)
                    assertTrue(where, right - left + 1 >= 14)
                    assertTrue(where, right < 71)
                    // Cut to the logo's circle, it would stop short of the logo's edge.
                    assertTrue(where, right >= 60)
                    // Its bottom right quarter is as filled as its top left one.
                    val midX = (left + right) / 2f
                    val midY = (top + bottom) / 2f
                    val topLeft = points.count { it.first < midX && it.second < midY }
                    val bottomRight = points.count { it.first > midX && it.second > midY }
                    assertTrue("$where, $topLeft and $bottomRight", bottomRight > topLeft * 0.7)
                }
            } finally {
                scene.close()
            }
        }
    }
}

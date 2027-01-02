package app.nectar.ui.shared

import androidx.compose.ui.unit.IntSize
import kotlin.math.PI
import kotlin.math.atan
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.sinh
import kotlin.math.tan

internal data class Tile(val zoom: Int, val x: Int, val y: Int, /** Unwrapped x for drawing across the antimeridian. */ val drawX: Int)

internal fun visibleTiles(cx: Double, cy: Double, size: IntSize, zoom: Int): List<Tile> {
    if (size.width == 0 || size.height == 0) return emptyList()
    val n = 1 shl zoom
    val x0 = floor((cx - size.width / 2.0) / 256).toInt()
    val x1 = floor((cx + size.width / 2.0) / 256).toInt()
    val y0 = floor((cy - size.height / 2.0) / 256).toInt().coerceAtLeast(0)
    val y1 = floor((cy + size.height / 2.0) / 256).toInt().coerceAtMost(n - 1)
    return buildList {
        for (y in y0..y1) for (x in x0..x1) add(Tile(zoom, x.mod(n), y, x))
    }
}

internal fun lonToX(lon: Double, world: Double) = (lon + 180.0) / 360.0 * world

internal fun latToY(lat: Double, world: Double): Double {
    val r = lat.coerceIn(-85.0511, 85.0511) * PI / 180
    return (1 - ln(tan(r) + 1 / cos(r)) / PI) / 2 * world
}

internal fun xToLon(x: Double, world: Double) = x / world * 360.0 - 180.0

internal fun yToLat(y: Double, world: Double) = atan(sinh(PI * (1 - 2 * y / world))) * 180 / PI

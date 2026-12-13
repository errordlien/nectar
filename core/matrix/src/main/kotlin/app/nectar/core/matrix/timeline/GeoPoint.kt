package app.nectar.core.matrix.timeline

import java.util.Locale

/** A point on Earth from an RFC 5870 `geo:` URI, as `m.location` carries it. */
data class GeoPoint(
    val latitude: Double,
    val longitude: Double,
    /** Uncertainty radius in metres (`;u=`), if known. */
    val accuracyMetres: Double? = null,
) {
    /** `geo:-27.469800,153.025100;u=12` */
    fun toGeoUri(): String = buildString {
        append("geo:").append(fmt(latitude)).append(',').append(fmt(longitude))
        accuracyMetres?.takeIf { it > 0 }?.let { append(";u=").append(it.toLong().coerceAtLeast(1)) }
    }

    /** A link anyone can open, for message fallbacks and "open in browser". */
    fun osmUrl(zoom: Int = 16): String =
        "https://www.openstreetmap.org/?mlat=${fmt(latitude)}&mlon=${fmt(longitude)}#map=$zoom/${fmt(latitude)}/${fmt(longitude)}"

    /** Plain-text body for clients and bridges that don't render `m.location`. */
    fun fallbackText(label: String?): String =
        if (label != null) "📍 $label: ${osmUrl()}" else "📍 Location: ${osmUrl()}"

    companion object {
        private val GEO = Regex("""^geo:\s*(-?\d+(?:\.\d+)?)\s*,\s*(-?\d+(?:\.\d+)?)(?:,[-\d.]+)?(.*)$""", RegexOption.IGNORE_CASE)

        fun parse(uri: String?): GeoPoint? {
            val match = GEO.matchEntire(uri?.trim() ?: return null) ?: return null
            val lat = match.groupValues[1].toDoubleOrNull() ?: return null
            val lon = match.groupValues[2].toDoubleOrNull() ?: return null
            if (lat !in -90.0..90.0 || lon !in -180.0..180.0) return null
            val accuracy = match.groupValues[3].split(';')
                .firstOrNull { it.trim().startsWith("u=", ignoreCase = true) }
                ?.substringAfter('=')?.trim()?.toDoubleOrNull()
            return GeoPoint(lat, lon, accuracy)
        }

        private fun fmt(v: Double) = String.format(Locale.ROOT, "%.6f", v)
    }
}

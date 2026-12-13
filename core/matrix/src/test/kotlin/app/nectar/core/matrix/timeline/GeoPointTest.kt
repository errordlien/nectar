package app.nectar.core.matrix.timeline

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class GeoPointTest {

    @Test
    fun parsesPlainAndWithAccuracy() {
        assertEquals(GeoPoint(-27.4698, 153.0251), GeoPoint.parse("geo:-27.4698,153.0251"))
        assertEquals(GeoPoint(-27.4698, 153.0251, 12.5), GeoPoint.parse("geo:-27.4698,153.0251;u=12.5"))
        // Altitude and other params are ignored.
        assertEquals(GeoPoint(51.5, -0.12, 30.0), GeoPoint.parse("geo:51.5,-0.12,15;crs=wgs84;u=30"))
    }

    @Test
    fun rejectsGarbage() {
        assertNull(GeoPoint.parse("geo:abc"))
        assertNull(GeoPoint.parse("geo:91,0"))
        assertNull(GeoPoint.parse("https://example.org"))
        assertNull(GeoPoint.parse(null))
    }

    @Test
    fun roundTrips() {
        val p = GeoPoint(-27.4698, 153.0251, 12.0)
        assertEquals("geo:-27.469800,153.025100;u=12", p.toGeoUri())
        assertEquals(p, GeoPoint.parse(p.toGeoUri()))
        assertEquals(
            "📍 Location: https://www.openstreetmap.org/?mlat=-27.469800&mlon=153.025100#map=16/-27.469800/153.025100",
            p.fallbackText(null),
        )
    }
}

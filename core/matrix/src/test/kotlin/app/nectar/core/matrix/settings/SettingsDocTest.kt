package app.nectar.core.matrix.settings

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class SettingsDocTest {
    /** A copy of the file in Honeycomb's docs, which every Hive app checks itself against. */
    private val vectors = JSONObject(javaClass.getResource("/settings-sync-vectors.json")!!.readText()).getJSONArray("merge")

    @Test
    fun `joins copies like the other Hive apps`() {
        assertTrue(vectors.length() > 0)
        for (case in vectors.objects()) {
            val a = SettingsDoc.parse(case.getJSONObject("a").toString())
            val b = SettingsDoc.parse(case.getJSONObject("b").toString())
            for (merged in listOf(a.merge(b), b.merge(a), a.merge(b).merge(b))) {
                assertEquals(case.getString("name"), plain(case.getJSONObject("expected")), plain(JSONObject(merged.encode())))
                assertTrue(merged.has(a) && merged.has(b))
            }
        }
    }

    private fun JSONArray.objects() = (0 until length()).map(::getJSONObject)

    /** As maps and lists, which can be compared. Android's JSONObject can't. */
    private fun plain(json: Any?): Any? = when (json) {
        is JSONObject -> json.keys().asSequence().associateWith { plain(json.get(it)) }
        is JSONArray -> (0 until json.length()).map { plain(json.get(it)) }
        else -> json
    }

    @Test
    fun `a change here wins over a clock that's ahead`() {
        val ahead = SettingsDoc.EMPTY.set("theme", "dark", 9_000)
        val changed = ahead.set("theme", "light", 100)
        assertEquals("light", ahead.merge(changed)["theme"])
        assertNull(changed.set("theme", null, 200)["theme"])
        assertTrue(SettingsDoc.parse(changed.encode()).has(changed))
    }

    @Test
    fun `leaves a newer format alone`() {
        assertThrows(NewerSettingsException::class.java) { SettingsDoc.parse("""{"version":2,"entries":{}}""") }
        assertTrue(SettingsDoc.parse(null).isEmpty)
        assertTrue(SettingsDoc.parse("{}").isEmpty)
    }
}

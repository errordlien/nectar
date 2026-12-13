package app.nectar.core.matrix.contacts

import org.json.JSONArray
import org.json.JSONObject

/**
 * JSON for the `app.nectar.contacts` account data event:
 *
 * ```json
 * { "version": 1,
 *   "links": [["@a:hs", "@b:hs"]],
 *   "separations": [["@a:hs", "@c:hs"]] }
 * ```
 *
 * Unknown fields are ignored so newer clients can add to it.
 */
object MergeDecisionsCodec {
    private const val VERSION = 1

    fun encode(decisions: MergeDecisions): String = JSONObject()
        .put("version", VERSION)
        .put("links", pairs(decisions.links))
        .put("separations", pairs(decisions.separations))
        .toString()

    fun decode(json: String?): MergeDecisions {
        if (json.isNullOrBlank()) return MergeDecisions()
        return try {
            val obj = JSONObject(json)
            MergeDecisions(
                links = readPairs(obj.optJSONArray("links")),
                separations = readPairs(obj.optJSONArray("separations")),
            )
        } catch (_: Exception) {
            // Corrupt or foreign content: start clean rather than crash.
            MergeDecisions()
        }
    }

    private fun pairs(set: Set<Pair<String, String>>): JSONArray {
        val array = JSONArray()
        set.sortedWith(compareBy({ it.first }, { it.second }))
            .forEach { array.put(JSONArray().put(it.first).put(it.second)) }
        return array
    }

    private fun readPairs(array: JSONArray?): Set<Pair<String, String>> {
        if (array == null) return emptySet()
        val out = mutableSetOf<Pair<String, String>>()
        for (i in 0 until array.length()) {
            val pair = array.optJSONArray(i) ?: continue
            if (pair.length() != 2) continue
            val a = pair.optString(0, "")
            val b = pair.optString(1, "")
            if (a.startsWith("@") && b.startsWith("@") && a != b) out += MergeDecisions.pair(a, b)
        }
        return out
    }
}

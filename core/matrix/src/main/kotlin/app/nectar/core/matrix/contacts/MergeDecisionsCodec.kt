package app.nectar.core.matrix.contacts

import java.util.UUID
import org.json.JSONArray
import org.json.JSONObject

/**
 * JSON for merge decisions in global account data. There is no cap on how
 * many merges you make: when the decisions outgrow one event they are split
 * across shard events.
 *
 * Small (version 1, one event, what earlier builds wrote and still read):
 * ```json
 * app.nectar.contacts = { "version": 1, "links": [["@a:hs","@b:hs"]], "separations": [] }
 * ```
 *
 * Large (version 2):
 * ```json
 * app.nectar.contacts         = { "version": 2, "generation": "<uuid>", "shards": 3 }
 * app.nectar.contacts.shard.0 = { "generation": "<uuid>", "links": [...], "separations": [...] }
 * ```
 *
 * Shards are written before the index, and every shard carries the index's
 * generation, so a reader that catches a half-synced write sees the mismatch
 * and keeps what it had instead of losing merges.
 */
object MergeDecisionsCodec {
    @PublishedApi internal const val VERSION_INLINE = 1
    @PublishedApi internal const val VERSION_SHARDED = 2

    /**
     * Homeservers commonly cap an event at 64 KiB and some apply it to
     * account data too; stay well under it per event.
     */
    const val MAX_EVENT_BYTES = 48_000

    fun shardType(index: Int) = "${MergeDecisions.EVENT_TYPE}.shard.$index"

    /** What to write: shard events first (type to content), then [index]. */
    data class Encoded(val index: String, val shards: List<String>)

    sealed interface Decoded {
        data class Ok(val decisions: MergeDecisions, val shardCount: Int) : Decoded

        /** Shards from another write are still syncing; try again later. */
        data object Inconsistent : Decoded
    }

    /** Single-event encoding (version 1). */
    fun encode(decisions: MergeDecisions): String = body(decisions.links, decisions.separations)
        .put("version", VERSION_INLINE)
        .toString()

    fun encodeSharded(
        decisions: MergeDecisions,
        maxBytes: Int = MAX_EVENT_BYTES,
        generation: String = UUID.randomUUID().toString(),
    ): Encoded {
        val inline = encode(decisions)
        if (inline.toByteArray().size <= maxBytes) return Encoded(inline, emptyList())

        // Greedily fill shards with pairs, links first then separations.
        val entries = sorted(decisions.links).map { true to it } + sorted(decisions.separations).map { false to it }
        val shards = mutableListOf<String>()
        val links = mutableListOf<Pair<String, String>>()
        val seps = mutableListOf<Pair<String, String>>()
        var size = 0
        fun flush() {
            shards += body(links, seps).put("generation", generation).toString()
            links.clear()
            seps.clear()
            size = 0
        }
        val overhead = body(emptyList(), emptyList()).put("generation", generation).toString().toByteArray().size
        entries.forEach { (isLink, pair) ->
            val cost = pair.first.toByteArray().size + pair.second.toByteArray().size + PAIR_OVERHEAD
            if (size > 0 && overhead + size + cost > maxBytes) flush()
            if (isLink) links += pair else seps += pair
            size += cost
        }
        if (size > 0 || shards.isEmpty()) flush()
        val index = JSONObject()
            .put("version", VERSION_SHARDED)
            .put("generation", generation)
            .put("shards", shards.size)
            .toString()
        return Encoded(index, shards)
    }

    /** Back-compat single-event decode; ignores shards. */
    fun decode(json: String?): MergeDecisions =
        (decodeAll(json) { null } as? Decoded.Ok)?.decisions ?: MergeDecisions()

    /**
     * Decodes the index event and, for version 2, its shards via [shard].
     * Corrupt or foreign content decodes to empty rather than crashing.
     */
    inline fun decodeAll(index: String?, shard: (Int) -> String?): Decoded {
        if (index.isNullOrBlank()) return Decoded.Ok(MergeDecisions(), 0)
        val obj = parseObject(index) ?: return Decoded.Ok(MergeDecisions(), 0)
        if (obj.optInt("version", VERSION_INLINE) < VERSION_SHARDED || !obj.has("shards")) {
            return Decoded.Ok(readBody(obj), 0)
        }
        val generation = obj.optString("generation")
        val count = obj.optInt("shards", 0).coerceAtLeast(0)
        val links = mutableSetOf<Pair<String, String>>()
        val seps = mutableSetOf<Pair<String, String>>()
        for (i in 0 until count) {
            val part = shard(i)?.let(::parseObject) ?: return Decoded.Inconsistent
            if (part.optString("generation") != generation) return Decoded.Inconsistent
            val body = readBody(part)
            links += body.links
            seps += body.separations
        }
        return Decoded.Ok(MergeDecisions(links, seps), count)
    }

    @PublishedApi internal fun parseObject(json: String): JSONObject? = try {
        JSONObject(json)
    } catch (_: Exception) {
        null
    }

    @PublishedApi internal fun readBody(obj: JSONObject) = MergeDecisions(
        links = readPairs(obj.optJSONArray("links")),
        separations = readPairs(obj.optJSONArray("separations")),
    )

    private const val PAIR_OVERHEAD = 8 // ["",""],

    private fun sorted(set: Collection<Pair<String, String>>) = set.sortedWith(compareBy({ it.first }, { it.second }))

    private fun body(links: Collection<Pair<String, String>>, seps: Collection<Pair<String, String>>) = JSONObject()
        .put("links", pairs(links))
        .put("separations", pairs(seps))

    private fun pairs(set: Collection<Pair<String, String>>): JSONArray {
        val array = JSONArray()
        sorted(set).forEach { array.put(JSONArray().put(it.first).put(it.second)) }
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

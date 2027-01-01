package app.nectar.core.matrix.contacts

import org.json.JSONArray
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MergeDecisionsCodecTest {

    @Test fun `round trips`() {
        val decisions = MergeDecisions()
            .merge(setOf("@b:hs"), setOf("@a:hs"))
            .separate(setOf("@c:hs"), setOf("@a:hs", "@d:hs"))
        assertEquals(decisions, MergeDecisionsCodec.decode(MergeDecisionsCodec.encode(decisions)))
    }

    @Test fun `bad content decodes to empty`() {
        assertEquals(MergeDecisions(), MergeDecisionsCodec.decode(null))
        assertEquals(MergeDecisions(), MergeDecisionsCodec.decode("not json"))
        assertEquals(
            MergeDecisions(links = setOf("@a:hs" to "@b:hs")),
            MergeDecisionsCodec.decode("""{"links":[["@b:hs","@a:hs"],["@a:hs"],["x","@y:hs"],["@a:hs","@a:hs"]],"future":1}"""),
        )
    }

    @Test fun `bridges say whether everyone can be mentioned`() {
        fun features(content: String) =
            BridgeLookup.parseEveryoneMention(JSONArray("""[{"type":"m.room.name","content":{}},{"type":"com.beeper.room_features","state_key":"x","content":$content}]"""))
        assertEquals(true, features("""{"id":"ig","formatting":{"bold":2,"at_room_mention":2}}"""))
        assertNull(features("""{"id":"fb","formatting":{"bold":2}}"""))
        assertEquals(false, features("""{"id":"x","formatting":{"at_room_mention":-2}}"""))
        assertNull(features("""{"id":"x"}"""))
        assertNull(features("{}"))
        assertNull(BridgeLookup.parseEveryoneMention(JSONArray("[]")))
    }

    @Test fun `bridges say whether threads work`() {
        fun features(content: String) =
            BridgeLookup.parseThreads(JSONArray("""[{"type":"com.beeper.room_features","state_key":"x","content":$content}]"""))
        assertEquals(true, features("""{"id":"slack","thread":2}"""))
        assertEquals(false, features("""{"id":"wa","reply":2}"""))
        assertEquals(false, features("""{"id":"x","thread":-1}"""))
        assertNull(features("{}"))
        assertNull(BridgeLookup.parseThreads(JSONArray("[]")))
    }

    @Test fun `profile fields from bridgev2 are parsed`() {
        val profile = BridgeLookup.parseProfile(
            org.json.JSONObject(
                """{"displayname":"Alex","avatar_url":"mxc://hs/a",
                   "com.beeper.bridge.identifiers":["tel:+61400123456","signal:abc"],
                   "com.beeper.bridge.service":"signal","com.beeper.bridge.network":"signal",
                   "com.beeper.bridge.remote_id":"abc"}""",
            ),
        )
        assertEquals(Network.Signal, profile.network)
        assertEquals(setOf("tel:+61400123456"), profile.identifiers)
        assertEquals("Alex", profile.displayName)
        assertEquals(false, profile.isBot)
    }

    @Test fun `bridge state is found in room state`() {
        val state = JSONArray(
            """[{"type":"m.room.create","state_key":"","content":{}},
                {"type":"m.bridge","state_key":"x","content":{"bridgebot":"@whatsappbot:hs",
                  "protocol":{"id":"whatsapp"},"channel":{"id":"61400123456@s.whatsapp.net"}}}]""",
        )
        val bridge = BridgeLookup.parseRoomBridge(state)
        assertNotNull(bridge)
        assertEquals(Network.WhatsApp, bridge!!.network)
        assertEquals("61400123456@s.whatsapp.net", bridge.channelId)
        assertNull(BridgeLookup.parseRoomBridge(JSONArray("""[{"type":"m.bridge","content":{}}]""")))
    }

    private fun big(n: Int): MergeDecisions {
        var d = MergeDecisions()
        // One person with n accounts, plus n separations.
        d = d.merge((0 until n).map { "@whatsapp_$it:example.org" }.take(1), (1 until n).map { "@signal_person_$it:example.org" })
        d = d.copy(separations = (0 until n).map { MergeDecisions.pair("@telegram_$it:example.org", "@meta_$it:example.org") }.toSet())
        return d
    }

    @Test fun `small decisions stay in one version 1 event`() {
        val d = MergeDecisions().merge(setOf("@a:hs"), setOf("@b:hs"))
        val encoded = MergeDecisionsCodec.encodeSharded(d)
        assertEquals(0, encoded.shards.size)
        assertEquals(d, MergeDecisionsCodec.decode(encoded.index))
    }

    @Test fun `large decisions shard under the size cap and round trip`() {
        val d = big(5_000)
        val encoded = MergeDecisionsCodec.encodeSharded(d, generation = "g1")
        assertTrue(encoded.shards.size > 1)
        encoded.shards.forEach { assertTrue(it.toByteArray().size <= MergeDecisionsCodec.MAX_EVENT_BYTES) }
        assertTrue(encoded.index.toByteArray().size <= MergeDecisionsCodec.MAX_EVENT_BYTES)
        val decoded = MergeDecisionsCodec.decodeAll(encoded.index) { encoded.shards.getOrNull(it) }
        assertEquals(MergeDecisionsCodec.Decoded.Ok(d, encoded.shards.size), decoded)
    }

    @Test fun `a half-synced sharded write is detected, not read as data loss`() {
        val old = MergeDecisionsCodec.encodeSharded(big(3_000), generation = "old")
        val new = MergeDecisionsCodec.encodeSharded(big(4_000), generation = "new")
        // New index arrived but shard 0 is still the old one.
        val mixed = MergeDecisionsCodec.decodeAll(new.index) { i -> if (i == 0) old.shards[0] else new.shards.getOrNull(i) }
        assertEquals(MergeDecisionsCodec.Decoded.Inconsistent, mixed)
        // A shard that hasn't arrived at all.
        assertEquals(MergeDecisionsCodec.Decoded.Inconsistent, MergeDecisionsCodec.decodeAll(new.index) { null })
    }
}

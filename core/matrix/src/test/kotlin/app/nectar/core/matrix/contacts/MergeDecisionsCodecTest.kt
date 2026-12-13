package app.nectar.core.matrix.contacts

import org.json.JSONArray
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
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
}

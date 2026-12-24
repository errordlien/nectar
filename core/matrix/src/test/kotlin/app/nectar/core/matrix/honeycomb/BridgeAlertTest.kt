package app.nectar.core.matrix.honeycomb

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class BridgeAlertTest {

    private val me = "@me:example.com"
    private val honeycomb = "@honeycomb-service:example.com"

    private fun event(problem: String, bridge: String = "whatsapp") = """
        {"event_id":"${'$'}e","type":"m.room.message","content":{"msgtype":"m.text","body":"WhatsApp signed you out.",
         "net.hive.honeycomb.bridge_alert":{"version":1,"bridge":"$bridge","title":"WhatsApp","login":"614",
          "account":"+614","problem":"$problem","reason":"Logged out from the phone"}}}
    """.trimIndent()

    @Test
    fun `reads Honeycomb's alert`() {
        assertEquals(
            BridgeAlert("whatsapp", "WhatsApp", "614", "+614", BridgeAlert.Problem.SignedOut, "Logged out from the phone"),
            BridgeAlert.parse(event("signed_out"), honeycomb, me),
        )
        assertEquals(BridgeAlert.Problem.Connected, BridgeAlert.parse(event("connected"), honeycomb, me)?.problem)
        assertEquals(BridgeAlert.Problem.Test, BridgeAlert.parse(event("test", bridge = ""), honeycomb, me)?.problem)
    }

    @Test
    fun `nobody else can send one`() {
        assertNull(BridgeAlert.parse(event("signed_out"), "@someone:example.com", me))
        assertNull(BridgeAlert.parse(event("signed_out"), "@honeycomb-service:evil.example", me))
    }

    @Test
    fun `anything else stays a plain message`() {
        assertNull(BridgeAlert.parse(event("something_new"), honeycomb, me))
        assertNull(BridgeAlert.parse(event("signed_out", bridge = ""), honeycomb, me))
        assertNull(BridgeAlert.parse("""{"content":{"body":"hi"}}""", honeycomb, me))
        assertNull(BridgeAlert.parse("not json", honeycomb, me))
    }
}

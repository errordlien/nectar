package app.nectar.core.matrix.calls

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class CallNoticeParserTest {

    private val me = "@me:example.org"
    private val now = 1_800_000_000_000L

    private fun input(
        sender: String,
        body: String,
        msgtype: String = "m.text",
        action: String? = "call",
        callType: String? = null,
        ts: Long = now - 1_000,
    ) = CallNoticeParser.Input(sender, msgtype, body, action, callType, ts)

    @Test
    fun whatsappVideoCallRingsWithPhoneNumber() {
        val r = CallNoticeParser.parse(
            input("@whatsapp_61412345678:example.org", "Incoming video call. Use the WhatsApp app to answer.", callType = "video"),
            me, now,
        )!!
        assertEquals(CallNetwork.WhatsApp, r.network)
        assertEquals(CallPhase.Ringing, r.phase)
        assertEquals(true, r.isVideo)
        assertEquals("+61412345678", r.phoneNumber)
    }

    @Test
    fun whatsappLidGhostHasNoPhoneNumber() {
        val r = CallNoticeParser.parse(
            input("@whatsapp_lid-123456789:example.org", "Incoming call. Use the WhatsApp app to answer."),
            me, now,
        )!!
        assertEquals(CallNetwork.WhatsApp, r.network)
        assertEquals(false, r.isVideo)
        assertNull(r.phoneNumber)
    }

    @Test
    fun signalRingAndEnd() {
        val sender = "@signal_0b3f2c1e-1111-2222-3333-444455556666:example.org"
        assertEquals(CallPhase.Ringing, CallNoticeParser.parse(input(sender, "Incoming call"), me, now)!!.phase)
        val ended = input(sender, "Call ended", msgtype = "m.notice", action = null)
        // Signal's "Call ended" has no action tag: only trusted right after a ring from that ghost.
        assertNull(CallNoticeParser.parse(ended, me, now))
        assertEquals(CallPhase.Ended, CallNoticeParser.parse(ended, me, now, followUp = true)!!.phase)
    }

    @Test
    fun metaMissedCallLog() {
        val r = CallNoticeParser.parse(input("@meta_100001:example.org", "Missed video call", callType = "video"), me, now)!!
        assertEquals(CallNetwork.Messenger, r.network)
        assertEquals(CallPhase.Missed, r.phase)
        assertEquals(true, r.isVideo)
    }

    @Test
    fun encryptedRoomFallsBackToStrictBodyMatch() {
        val r = CallNoticeParser.parse(
            input("@whatsapp_lid-42:example.org", "Incoming call. Use the WhatsApp app to answer.", action = null),
            me, now,
        )!!
        assertEquals(CallNetwork.WhatsApp, r.network)
        // A person typing something call-ish is not a call.
        assertNull(CallNoticeParser.parse(input("@friend:example.org", "incoming call from mum lol", action = null), me, now))
    }

    @Test
    fun rejectsSpoofedCalls() {
        // An ordinary user typing the exact bridge text, untagged.
        assertNull(CallNoticeParser.parse(input("@friend:example.org", "Incoming call", action = null), me, now))
        assertNull(
            CallNoticeParser.parse(
                input("@friend:example.org", "Incoming call. Use the WhatsApp app to answer.", action = null),
                me, now,
            ),
        )
        // Bridges live on your own homeserver; a ghost-looking user elsewhere, even tagged, isn't one.
        assertNull(CallNoticeParser.parse(input("@whatsapp_61400000000:evil.example", "Incoming call"), me, now))
    }

    @Test
    fun ignoresOwnStaleAndOutgoing() {
        assertNull(CallNoticeParser.parse(input(me, "Incoming call"), me, now))
        assertNull(
            CallNoticeParser.parse(
                input("@signal_x:example.org", "Incoming call", ts = now - CallNoticeParser.MAX_RINGING_AGE_MS - 1),
                me, now,
            ),
        )
        assertNull(CallNoticeParser.parse(input("@signal_x:example.org", "Started a call"), me, now))
        assertNull(CallNoticeParser.parse(input("@signal_x:example.org", "Incoming call", msgtype = "m.image"), me, now))
    }
}

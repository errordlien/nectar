package app.nectar.core.matrix.calls

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import uniffi.matrix_sdk.Intent

class MatrixCallsTest {

    private fun request(action: String, api: String = "fromWidget") =
        """{"api":"$api","widgetId":"w","requestId":"r1","action":"$action","data":{}}"""

    @Test
    fun `call lifecycle messages are for Nectar, the rest for the SDK`() {
        assertEquals(WidgetMessages.Notice.Joined, WidgetMessages.noticeOf(request("io.element.join")))
        assertEquals(WidgetMessages.Notice.HungUp, WidgetMessages.noticeOf(request("im.vector.hangup")))
        assertEquals(WidgetMessages.Notice.Close, WidgetMessages.noticeOf(request("io.element.close")))
        assertEquals(WidgetMessages.Notice.Other, WidgetMessages.noticeOf(request("io.element.device_mute")))
        assertNull(WidgetMessages.noticeOf(request("send_event")))
        assertNull(WidgetMessages.noticeOf(request("content_loaded")))
        assertNull(WidgetMessages.noticeOf("not json"))
    }

    @Test
    fun `the page's replies and requests to the page aren't notices`() {
        assertNull(WidgetMessages.noticeOf(request("im.vector.hangup", api = "toWidget")))
        assertNull(WidgetMessages.noticeOf(WidgetMessages.acknowledge(request("im.vector.hangup"))))
    }

    @Test
    fun `an acknowledgement echoes the request with a response`() {
        val reply = JSONObject(WidgetMessages.acknowledge(request("set_always_on_screen")))
        assertEquals("r1", reply.getString("requestId"))
        assertEquals("fromWidget", reply.getString("api"))
        assertTrue(reply.getJSONObject("response").getBoolean("success"))
        assertEquals(0, JSONObject(WidgetMessages.acknowledge(request("io.element.join"))).getJSONObject("response").length())
    }

    @Test
    fun `recognises the reply to our own hang-up`() {
        val hangUp = WidgetMessages.hangUp("w", "mine")
        assertFalse(WidgetMessages.isReplyTo(hangUp, "mine"))
        assertTrue(WidgetMessages.isReplyTo(JSONObject(hangUp).put("response", JSONObject()).toString(), "mine"))
        assertFalse(WidgetMessages.isReplyTo(JSONObject(hangUp).put("response", JSONObject()).toString(), "other"))
    }

    @Test
    fun `only a new call to one person rings with an intent of its own`() {
        assertEquals(Intent.START_CALL_DM_VOICE, MatrixCalls.callIntent(oneToOne = true, ongoing = false, video = false))
        assertEquals(Intent.START_CALL_DM, MatrixCalls.callIntent(oneToOne = true, ongoing = false, video = true))
        assertEquals(Intent.JOIN_EXISTING_DM_VOICE, MatrixCalls.callIntent(oneToOne = true, ongoing = true, video = false))
        assertEquals(Intent.START_CALL, MatrixCalls.callIntent(oneToOne = false, ongoing = false, video = false))
        assertEquals(Intent.JOIN_EXISTING, MatrixCalls.callIntent(oneToOne = false, ongoing = true, video = true))
    }

    @Test
    fun `group voice calls get Element Call's voice intent`() {
        assertEquals("https://x/#?a=b&intent=start_call_voice&c=d", MatrixCalls.voiceUrl("https://x/#?a=b&intent=start_call&c=d"))
        assertEquals("https://x/#?intent=join_existing_voice", MatrixCalls.voiceUrl("https://x/#?intent=join_existing"))
        assertEquals("https://x/#?intent=start_call_dm", MatrixCalls.voiceUrl("https://x/#?intent=start_call_dm"))
    }

    @Test
    fun `allowing calls keeps the room's other rules`() {
        val before = """{"users":{"@me:x":100},"users_default":0,"events":{"m.room.name":50},"custom":{"a":1}}"""
        val after = JSONObject(CallPowerLevels.allowCalls(before))
        assertEquals(0, after.getJSONObject("events").getInt("org.matrix.msc3401.call.member"))
        assertEquals(0, after.getJSONObject("events").getInt("m.call.member"))
        assertEquals(50, after.getJSONObject("events").getInt("m.room.name"))
        assertEquals(100, after.getJSONObject("users").getInt("@me:x"))
        assertEquals(1, after.getJSONObject("custom").getInt("a"))
        assertEquals(0, JSONObject(CallPowerLevels.allowCalls("{}")).getJSONObject("events").getInt("m.call.member"))
    }

    @Test
    fun `the script runs before Element Call's own`() {
        val page = CallPage.inject("<!doctype html><html><head><script>ec()</script></head></html>", listOf("a()", "b()"))
        assertEquals("<!doctype html><html><head><script>a()</script><script>b()</script><script>ec()</script></head></html>", page)
    }
}

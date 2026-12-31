package app.nectar.core.matrix.calls

import org.json.JSONException
import org.json.JSONObject

/**
 * The few widget API messages Nectar deals with itself. Everything else on
 * the channel (Matrix events, keys, tokens) is between Element Call and the
 * SDK's widget driver.
 */
internal object WidgetMessages {

    /** What Element Call told the app, as opposed to asked Matrix for. */
    enum class Notice { Joined, HungUp, Close, Other }

    private const val HANGUP = "im.vector.hangup"

    private val notices = mapOf(
        "io.element.join" to Notice.Joined,
        HANGUP to Notice.HungUp,
        "io.element.close" to Notice.Close,
        // Mute state, and "keep me on screen": nothing to do, but the page
        // waits for an answer, and the SDK's driver would answer with an error.
        "io.element.device_mute" to Notice.Other,
        "set_always_on_screen" to Notice.Other,
    )

    /** The notice in [message], or null when it's for the SDK (or isn't a widget request). */
    fun noticeOf(message: String): Notice? {
        val json = parse(message) ?: return null
        if (json.optString("api") != "fromWidget" || json.has("response")) return null
        return notices[json.optString("action")]
    }

    /** The reply a [noticeOf] message is waiting for. */
    fun acknowledge(message: String): String =
        JSONObject(message)
            .put("response", JSONObject().apply { if (parse(message)?.optString("action") == "set_always_on_screen") put("success", true) })
            .toString()

    /** Asks the page to leave the call. It then sends [Notice.HungUp] and [Notice.Close]. */
    fun hangUp(widgetId: String, requestId: String): String = JSONObject()
        .put("api", "toWidget")
        .put("widgetId", widgetId)
        .put("requestId", requestId)
        .put("action", HANGUP)
        .put("data", JSONObject())
        .toString()

    /** True for the page's reply to [hangUp], which the SDK never asked for. */
    fun isReplyTo(message: String, requestId: String): Boolean =
        parse(message)?.let { it.has("response") && it.optString("requestId") == requestId } ?: false

    /** A message from Nectar's own scripts in the page, as opposed to Element Call. */
    fun ownMessage(message: String): JSONObject? = if (message.startsWith("{\"nectar\"")) parse(message) else null

    class PrivateMessage(val sender: String, val content: JSONObject)

    /** A private Matrix message of [type] that the SDK hands to the page. */
    fun privateMessage(message: String, type: String): PrivateMessage? {
        if (type !in message) return null
        val json = parse(message)?.takeIf { it.optString("api") == "toWidget" && it.optString("action") == SEND_TO_DEVICE } ?: return null
        val data = json.optJSONObject("data")?.takeIf { it.optString("type") == type } ?: return null
        return PrivateMessage(data.optString("sender"), data.optJSONObject("content") ?: return null)
    }

    /**
     * Asks the SDK to send a private Matrix message to one device, as if the
     * page had. Put together by hand, because the SDK can't read `data` when it
     * comes before `action`, and JSONObject keeps no order.
     */
    fun sendToDevice(widgetId: String, requestId: String, type: String, to: CallDevice, content: JSONObject): String {
        val messages = JSONObject().put(to.userId, JSONObject().put(to.deviceId, content))
        return """{"api":"fromWidget","action":"$SEND_TO_DEVICE","widgetId":${JSONObject.quote(widgetId)},""" +
            """"requestId":${JSONObject.quote(requestId)},"data":{"type":${JSONObject.quote(type)},"messages":$messages}}"""
    }

    private const val SEND_TO_DEVICE = "send_to_device"

    private fun parse(message: String): JSONObject? = try {
        JSONObject(message)
    } catch (_: JSONException) {
        null
    }
}

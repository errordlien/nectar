package app.nectar.core.matrix.scheduling

import app.nectar.core.matrix.mentions.MentionSpan
import org.json.JSONArray
import org.json.JSONObject

/** JSON on disk. Hand-rolled with org.json so we don't pull in a serialization plugin for one file. */
internal object ScheduledMessageCodec {
    private const val VERSION = 1

    fun encode(messages: List<ScheduledMessage>): String = JSONObject()
        .put("version", VERSION)
        .put("messages", JSONArray().apply { messages.forEach { put(it.toJson()) } })
        .toString()

    fun decode(json: String): List<ScheduledMessage> {
        if (json.isBlank()) return emptyList()
        val root = JSONObject(json)
        val array = root.optJSONArray("messages") ?: return emptyList()
        return (0 until array.length()).mapNotNull { i ->
            runCatching { array.getJSONObject(i).toMessage() }.getOrNull()
        }
    }

    private fun ScheduledMessage.toJson() = JSONObject()
        .put("id", id)
        .put("roomId", roomId)
        .put("roomName", roomName)
        .put("body", body)
        .put("sendAt", sendAtMillis)
        .put("lastError", lastError ?: JSONObject.NULL)
        .put("mentions", JSONArray().apply { mentions.forEach { put(JSONObject().put("start", it.start).put("end", it.end).put("userId", it.userId)) } })
        .put(
            "delivery",
            when (val d = delivery) {
                is ScheduledMessage.Delivery.Server -> JSONObject().put("type", "server").put("delayId", d.delayId)
                is ScheduledMessage.Delivery.Device -> JSONObject().put("type", "device").put("reason", d.reason ?: JSONObject.NULL)
            },
        )

    private fun JSONObject.toMessage(): ScheduledMessage {
        val d = getJSONObject("delivery")
        val delivery = when (d.getString("type")) {
            "server" -> ScheduledMessage.Delivery.Server(d.getString("delayId"))
            else -> ScheduledMessage.Delivery.Device(d.optStringOrNull("reason"))
        }
        return ScheduledMessage(
            id = getString("id"),
            roomId = getString("roomId"),
            roomName = optString("roomName", getString("roomId")),
            body = getString("body"),
            sendAtMillis = getLong("sendAt"),
            delivery = delivery,
            lastError = optStringOrNull("lastError"),
            // Missing in messages saved by older versions.
            mentions = optJSONArray("mentions")?.let { list ->
                (0 until list.length()).map { i -> list.getJSONObject(i).run { MentionSpan(getInt("start"), getInt("end"), getString("userId")) } }
            }.orEmpty(),
        )
    }

    private fun JSONObject.optStringOrNull(key: String): String? =
        if (isNull(key)) null else optString(key).takeIf { it.isNotEmpty() }
}

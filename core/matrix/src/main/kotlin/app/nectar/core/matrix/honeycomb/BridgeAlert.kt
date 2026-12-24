package app.nectar.core.matrix.honeycomb

import org.json.JSONObject

/**
 * A message from Honeycomb saying that a bridge signed the person out or
 * stopped working (or that it's over). Any Matrix app shows its text; the
 * details here let Nectar offer the way to fix it.
 */
data class BridgeAlert(
    val bridgeId: String,
    /** The bridge's name, like "WhatsApp". */
    val title: String,
    val loginId: String,
    /** The account on the bridge, like a phone number. May be empty. */
    val account: String,
    val problem: Problem,
    /** What the bridge itself said, if anything. */
    val reason: String,
) {
    enum class Problem(internal val wire: String) {
        SignedOut("signed_out"),

        /** The network wants something checked in its own app. */
        NeedsAction("needs_action"),
        Stopped("stopped"),
        Disconnected("disconnected"),

        /** The problem is over. */
        Connected("connected"),
        Test("test"),
    }

    companion object {
        internal const val KEY = "net.hive.honeycomb.bridge_alert"
        private const val SERVICE_USER = "honeycomb-service"

        /**
         * Reads an alert from a raw Matrix event. Only the account Honeycomb
         * keeps on [ownUserId]'s own server can send one. Null for any other
         * message, and for problems this version doesn't know, which then show
         * as the plain message they also are.
         */
        fun parse(rawEvent: String, senderId: String, ownUserId: String): BridgeAlert? {
            if (senderId != "@$SERVICE_USER:${ownUserId.substringAfter(':')}") return null
            val o = runCatching { JSONObject(rawEvent) }.getOrNull()
                ?.optJSONObject("content")?.optJSONObject(KEY) ?: return null
            val problem = Problem.entries.firstOrNull { it.wire == o.optString("problem") } ?: return null
            val bridge = o.optString("bridge")
            if (bridge.isEmpty() && problem != Problem.Test) return null
            return BridgeAlert(
                bridgeId = bridge,
                title = o.optString("title").ifEmpty { bridge },
                loginId = o.optString("login"),
                account = o.optString("account"),
                problem = problem,
                reason = o.optString("reason"),
            )
        }
    }
}

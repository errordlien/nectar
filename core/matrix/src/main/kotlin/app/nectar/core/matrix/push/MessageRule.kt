package app.nectar.core.matrix.push

import org.json.JSONArray
import org.json.JSONObject

/**
 * The account's default push rule for ordinary messages (`.m.rule.message`),
 * which covers unencrypted group chats and most bridged chats (a bridged
 * "DM" usually has the bridge bot in it too, so it isn't one-to-one).
 *
 * It matters for push because Synapse sends a push as high priority only if
 * the event is encrypted or the rule makes a sound or highlights. Otherwise
 * Google gets it as normal priority, and Android holds normal-priority pushes
 * while the phone is idle (Doze) until its next maintenance window, which can
 * be many minutes or hours. With a sound tweak on this rule, they go high.
 */
enum class MessageRule {
    /** Notifies with a sound: pushes go high priority. */
    LOUD,

    /** Notifies without a sound: pushes go normal priority and wait while the phone is idle. */
    QUIET,

    /** Doesn't notify at all (switched off, or set to not notify). */
    OFF,
    ;

    companion object {
        const val RULE_PATH = "pushrules/global/underride/.m.rule.message"

        /** Reads `GET /pushrules/global/underride/.m.rule.message`. */
        fun parse(body: String): MessageRule {
            val json = JSONObject(body)
            if (!json.optBoolean("enabled", true)) return OFF
            val actions = json.optJSONArray("actions") ?: return OFF
            var notifies = false
            var sound = false
            for (i in 0 until actions.length()) {
                when (val action = actions.opt(i)) {
                    "notify" -> notifies = true
                    is JSONObject -> if (action.optString("set_tweak") == "sound") sound = true
                }
            }
            return when {
                !notifies -> OFF
                sound -> LOUD
                else -> QUIET
            }
        }

        /** Body for `PUT .../.m.rule.message/actions` that notifies with the default sound. */
        fun loudActions(): String = JSONObject()
            .put(
                "actions",
                JSONArray()
                    .put("notify")
                    .put(JSONObject().put("set_tweak", "sound").put("value", "default")),
            )
            .toString()
    }
}

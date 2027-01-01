package app.nectar.core.matrix.honeycomb

import app.nectar.core.matrix.profiles.BridgedAccount
import org.json.JSONArray
import org.json.JSONObject

/*
 * The mautrix bridgev2 provisioning API (v3) as Honeycomb forwards it under
 * /_honeycomb/client/v1/bridges/<id>/provision/v3/. Bridges walk a login
 * through steps; each step is one of: a form (user_input), cookies from a
 * web sign-in (cookies), something to show while waiting (display_and_wait:
 * a QR code, a pairing code, emoji), or complete.
 */

/** A bridge Honeycomb runs, as `GET bridges` lists it. */
data class HoneycombBridge(val id: String, val type: String, val title: String, val loginHint: String?)

data class LoginFlow(val id: String, val name: String, val description: String, val reloginOnly: Boolean)

data class InputField(
    val type: String,
    val id: String,
    val name: String,
    val description: String,
    val defaultValue: String,
    val placeholder: String,
    val optional: Boolean,
    val options: List<Pair<String, String>>,
)

/** Where a cookie-step value comes from in the web sign-in. */
data class CookieSource(val type: String, val name: String, val cookieDomain: String?, val requestUrlRegex: String?)

data class CookieField(val id: String, val required: Boolean, val sources: List<CookieSource>)

data class CookieStep(val url: String, val userAgent: String?, val fields: List<CookieField>)

data class DisplayStep(val type: String, val data: String?, val imageUrl: String?)

data class LoginStep(
    val loginId: String,
    val stepId: String,
    val type: String,
    val instructions: String,
    val display: DisplayStep?,
    val inputFields: List<InputField>,
    val cookies: CookieStep?,
) {
    val isComplete get() = type == TYPE_COMPLETE

    companion object {
        const val TYPE_USER_INPUT = "user_input"
        const val TYPE_COOKIES = "cookies"
        const val TYPE_DISPLAY = "display_and_wait"
        const val TYPE_COMPLETE = "complete"

        fun parse(o: JSONObject): LoginStep = LoginStep(
            loginId = o.optString("login_id"),
            stepId = o.optString("step_id"),
            type = o.optString("type"),
            instructions = l10n(o.opt("instructions")),
            display = o.optJSONObject("display_and_wait")?.let {
                DisplayStep(it.optString("type"), it.optStringOrNull("data"), it.optStringOrNull("image_url"))
            },
            inputFields = o.optJSONObject("user_input")?.optJSONArray("fields").objects().map { f ->
                InputField(
                    type = f.optString("type"),
                    id = f.optString("id"),
                    name = l10n(f.opt("name")),
                    description = l10n(f.opt("description")),
                    defaultValue = f.optString("default_value"),
                    placeholder = l10n(f.opt("placeholder")),
                    optional = f.optBoolean("optional"),
                    options = f.optJSONArray("options")?.let { arr ->
                        (0 until arr.length()).map { i ->
                            when (val opt = arr.get(i)) {
                                is JSONObject -> opt.optString("value") to l10n(opt.opt("label")).ifEmpty { opt.optString("value") }
                                else -> opt.toString() to opt.toString()
                            }
                        }
                    } ?: emptyList(),
                )
            },
            cookies = o.optJSONObject("cookies")?.let { c ->
                CookieStep(
                    url = c.optString("url"),
                    userAgent = c.optStringOrNull("user_agent"),
                    fields = c.optJSONArray("fields").objects().map { f ->
                        CookieField(
                            id = f.optString("id"),
                            required = f.optBoolean("required"),
                            sources = f.optJSONArray("sources").objects().map { s ->
                                CookieSource(
                                    s.optString("type"),
                                    s.optString("name"),
                                    s.optStringOrNull("cookie_domain"),
                                    s.optStringOrNull("request_url_regex"),
                                )
                            },
                        )
                    },
                )
            },
        )
    }
}

/**
 * One account someone has logged in to on a bridge. [sourceKey] is what profiles
 * know it by (see [app.nectar.core.matrix.profiles.BridgedAccount]).
 */
data class BridgeAccount(
    val id: String,
    val name: String,
    val state: LoginState,
    val reason: String,
    val sourceKey: String? = null,
    /** The space the bridge keeps this account's chats in. */
    val spaceRoom: String? = null,
)

enum class LoginState(val label: String) {
    Connected("Connected"),
    Connecting("Connecting"),
    NeedsLogin("Needs a new login"),
    Unknown("Unknown"),
    Error("Error"),
}

/** `GET whoami`: the flows a bridge offers and who's logged in. */
data class BridgeWhoami(val networkName: String?, val flows: List<LoginFlow>, val accounts: List<BridgeAccount>, val bridgeBot: String? = null) {
    companion object {
        fun parse(o: JSONObject): BridgeWhoami = parse(o, bot = o.optStringOrNull("bridge_bot"))

        private fun parse(o: JSONObject, bot: String?) = BridgeWhoami(
            networkName = o.optJSONObject("network")?.optStringOrNull("displayname"),
            flows = o.optJSONArray("login_flows").objects().map {
                LoginFlow(it.optString("id"), l10n(it.opt("name")), l10n(it.opt("description")), it.optBoolean("relogin_only"))
            },
            accounts = o.optJSONArray("logins").objects().map { l ->
                val st = l.optJSONObject("state")
                val event = l.optStringOrNull("state_event") ?: st?.optStringOrNull("state_event") ?: ""
                val reason = l.optStringOrNull("state_reason") ?: st?.optStringOrNull("message") ?: st?.optStringOrNull("error") ?: ""
                val profile = l.optJSONObject("profile")
                val name = listOfNotNull(
                    profile?.optStringOrNull("name"),
                    profile?.optStringOrNull("username"),
                    profile?.optStringOrNull("phone"),
                    profile?.optStringOrNull("email"),
                    l.optStringOrNull("name"),
                ).firstOrNull { it.isNotBlank() } ?: l.optString("id")
                BridgeAccount(
                    l.optString("id"), name, loginState(event), reason,
                    bot?.let { BridgedAccount.key(it, l.optString("id")) },
                    l.optStringOrNull("space_room"),
                )
            },
            bridgeBot = bot,
        )

        fun loginState(event: String): LoginState = when (event) {
            "CONNECTED", "BACKFILLING" -> LoginState.Connected
            "CONNECTING", "STARTING", "TRANSIENT_DISCONNECT" -> LoginState.Connecting
            "BAD_CREDENTIALS", "LOGGED_OUT" -> LoginState.NeedsLogin
            "" -> LoginState.Unknown
            else -> LoginState.Error
        }
    }
}

/** Bridges send text as a plain string or as a translations object. */
internal fun l10n(v: Any?): String = when (v) {
    null, JSONObject.NULL -> ""
    is String -> v
    is JSONObject -> listOf("en", "message", "text", "default").firstNotNullOfOrNull { k -> v.optStringOrNull(k) }
        ?: v.keys().asSequence().map { v.opt(it) }.filterIsInstance<String>().firstOrNull()
        ?: ""
    else -> v.toString()
}

internal fun JSONObject.optStringOrNull(key: String): String? =
    if (has(key) && !isNull(key)) optString(key).takeIf { it.isNotEmpty() } else null

internal fun JSONArray?.objects(): List<JSONObject> =
    if (this == null) emptyList() else (0 until length()).mapNotNull { optJSONObject(it) }

package app.nectar.ui.conversation

import org.json.JSONObject

/** OpenGraph data the homeserver returned for a link (`/preview_url`). */
data class LinkPreview(
    val url: String,
    val title: String?,
    val description: String?,
    /** `mxc://` URL of the preview image, already on the homeserver. */
    val imageMxc: String?,
    val siteName: String?,
) {
    val isEmpty: Boolean get() = title == null && description == null

    companion object {
        fun parse(url: String, json: String): LinkPreview {
            val o = runCatching { JSONObject(json) }.getOrNull() ?: return LinkPreview(url, null, null, null, null)
            fun str(key: String) = o.optString(key).trim().takeIf { it.isNotEmpty() }
            return LinkPreview(
                url = url,
                title = str("og:title"),
                description = str("og:description")?.take(300),
                imageMxc = str("og:image")?.takeIf { it.startsWith("mxc://") },
                siteName = str("og:site_name"),
            )
        }
    }
}

package app.nectar.core.matrix.util

import org.json.JSONObject

/**
 * Tells GIFs from ordinary videos. WhatsApp, Signal, Messenger, Discord and
 * Telegram all turn GIFs into MP4s, and their bridges pass them on as videos
 * with a note in the event that the Matrix SDK doesn't hand over.
 */
object GifVideos {

    /** Whether [eventJson], a video message, is really a GIF. */
    fun isGif(eventJson: String): Boolean {
        val info = JSONObject(eventJson).optJSONObject("content")?.optJSONObject("info") ?: return false
        return info.optBoolean("fi.mau.gif") ||
            // Telegram's bridge only says how to play them.
            (info.optBoolean("fi.mau.loop") && info.optBoolean("fi.mau.autoplay"))
    }
}

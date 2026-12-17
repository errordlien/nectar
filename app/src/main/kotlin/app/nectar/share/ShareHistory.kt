package app.nectar.share

import android.content.Context
import android.content.SharedPreferences
import app.nectar.core.matrix.share.ShareRanking
import app.nectar.core.matrix.share.ShareStat

/**
 * Which chats you share into from other apps, and how often (per device).
 * Feeds the "Frequent" row of the share picker and Android's Direct Share
 * targets. Cleared on sign-out.
 */
class ShareHistory private constructor(private val prefs: SharedPreferences) {

    fun stats(): Map<String, ShareStat> =
        prefs.all.mapNotNull { (key, value) ->
            if (!key.startsWith(ROOM_PREFIX)) return@mapNotNull null
            ShareStat.decode(value as? String)?.let { key.removePrefix(ROOM_PREFIX) to it }
        }.toMap()

    fun record(roomId: String, nowMillis: Long = System.currentTimeMillis()) {
        val key = ROOM_PREFIX + roomId
        val next = ShareRanking.record(ShareStat.decode(prefs.getString(key, null)), nowMillis)
        prefs.edit().putString(key, next.encode()).apply()
    }

    /** The Direct Share targets last published, and when; to skip republishing the same set. */
    var published: Pair<String, Long>?
        get() = prefs.getString(PUBLISHED, null)?.let { sig -> sig to prefs.getLong(PUBLISHED_AT, 0L) }
        set(value) {
            prefs.edit().apply {
                if (value == null) {
                    remove(PUBLISHED)
                    remove(PUBLISHED_AT)
                } else {
                    putString(PUBLISHED, value.first)
                    putLong(PUBLISHED_AT, value.second)
                }
            }.apply()
        }

    fun clear() {
        prefs.edit().clear().apply()
    }

    companion object {
        private const val ROOM_PREFIX = "room:"
        private const val PUBLISHED = "published"
        private const val PUBLISHED_AT = "published_at"

        @Volatile
        private var instance: ShareHistory? = null

        fun get(context: Context): ShareHistory = instance ?: synchronized(this) {
            instance ?: ShareHistory(context.applicationContext.getSharedPreferences("share_history", Context.MODE_PRIVATE))
                .also { instance = it }
        }
    }
}

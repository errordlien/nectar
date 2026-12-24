package app.nectar.prefs

import android.content.Context
import android.content.SharedPreferences
import app.nectar.core.matrix.contacts.ChatListSort
import app.nectar.lock.LockAfter
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

enum class ThemeMode { System, Light, Dark }

/** Whether message notifications say what the message is. */
enum class NotificationText(val label: String) {
    HideWhileLocked("Hide while Nectar is locked"),
    AlwaysShow("Always show"),
    AlwaysHide("Always hide"),
}

/** App-wide, per-device settings. Not synced: they're about this phone. */
data class Prefs(
    val theme: ThemeMode = ThemeMode.System,
    /** Signal-style screen security: hides content in recents and blocks screenshots. */
    val screenSecurity: Boolean = false,
    /** Ask for the phone's fingerprint, face or PIN to open Nectar. */
    val appLock: Boolean = false,
    val lockAfter: LockAfter = LockAfter.Immediately,
    /** Without [appLock], Nectar is never locked, so the default shows the text. */
    val notificationText: NotificationText = NotificationText.HideWhileLocked,
    /** Tell others when you've read their messages (public receipts). Off = private receipts. */
    val sendReadReceipts: Boolean = true,
    val sendTypingNotifications: Boolean = true,
    val showLinkPreviews: Boolean = true,
    /** Previews tell the homeserver which link a message holds, so encrypted chats need their own yes. */
    val previewsInEncryptedChats: Boolean = false,
    /** Turn typed emoticons like :P or :) into emoji in the composer. */
    val autoEmoji: Boolean = true,
    /** Show one row per person across bridges in the chat list. */
    val mergeContactsInChatList: Boolean = true,
    /** Chat list order; most recent message first unless changed. */
    val chatListSort: ChatListSort = ChatListSort.Recent,
    /** Language to translate messages to; null follows the phone's. */
    val translateTo: String? = null,
) {
    fun hidesNotificationText(locked: Boolean): Boolean = when (notificationText) {
        NotificationText.HideWhileLocked -> locked
        NotificationText.AlwaysShow -> false
        NotificationText.AlwaysHide -> true
    }
}

class AppPrefs private constructor(private val sp: SharedPreferences) {
    private val _state = MutableStateFlow(read())
    val state: StateFlow<Prefs> = _state.asStateFlow()

    fun update(change: (Prefs) -> Prefs) {
        val next = change(_state.value)
        sp.edit()
            .putString(THEME, next.theme.name)
            .putBoolean(SCREEN_SECURITY, next.screenSecurity)
            .putBoolean(APP_LOCK, next.appLock)
            .putString(LOCK_AFTER, next.lockAfter.name)
            .putString(NOTIFICATION_TEXT, next.notificationText.name)
            .putBoolean(READ_RECEIPTS, next.sendReadReceipts)
            .putBoolean(TYPING, next.sendTypingNotifications)
            .putBoolean(LINK_PREVIEWS, next.showLinkPreviews)
            .putBoolean(ENCRYPTED_PREVIEWS, next.previewsInEncryptedChats)
            .putBoolean(AUTO_EMOJI, next.autoEmoji)
            .putBoolean(MERGE, next.mergeContactsInChatList)
            .putString(CHAT_SORT, next.chatListSort.name)
            .putString(TRANSLATE_TO, next.translateTo)
            .apply()
        _state.value = next
    }

    private fun read() = Prefs(
        theme = runCatching { ThemeMode.valueOf(sp.getString(THEME, null) ?: "") }.getOrDefault(ThemeMode.System),
        screenSecurity = sp.getBoolean(SCREEN_SECURITY, false),
        appLock = sp.getBoolean(APP_LOCK, false),
        lockAfter = runCatching { LockAfter.valueOf(sp.getString(LOCK_AFTER, null) ?: "") }.getOrDefault(LockAfter.Immediately),
        notificationText = runCatching { NotificationText.valueOf(sp.getString(NOTIFICATION_TEXT, null) ?: "") }
            .getOrDefault(NotificationText.HideWhileLocked),
        sendReadReceipts = sp.getBoolean(READ_RECEIPTS, true),
        sendTypingNotifications = sp.getBoolean(TYPING, true),
        showLinkPreviews = sp.getBoolean(LINK_PREVIEWS, true),
        previewsInEncryptedChats = sp.getBoolean(ENCRYPTED_PREVIEWS, false),
        autoEmoji = sp.getBoolean(AUTO_EMOJI, true),
        mergeContactsInChatList = sp.getBoolean(MERGE, true),
        chatListSort = runCatching { ChatListSort.valueOf(sp.getString(CHAT_SORT, null) ?: "") }
            .getOrDefault(ChatListSort.Recent),
        translateTo = sp.getString(TRANSLATE_TO, null),
    )

    companion object {
        private const val THEME = "theme"
        private const val SCREEN_SECURITY = "screen_security"
        private const val APP_LOCK = "app_lock"
        private const val LOCK_AFTER = "app_lock_after"
        private const val NOTIFICATION_TEXT = "notification_text"
        private const val READ_RECEIPTS = "send_read_receipts"
        private const val TYPING = "send_typing"
        private const val LINK_PREVIEWS = "link_previews"
        private const val ENCRYPTED_PREVIEWS = "link_previews_encrypted"
        private const val AUTO_EMOJI = "auto_emoji"
        private const val MERGE = "merge_contacts_in_list"
        private const val CHAT_SORT = "chat_list_sort"
        private const val TRANSLATE_TO = "translate_to"

        @Volatile private var instance: AppPrefs? = null

        fun get(context: Context): AppPrefs = instance ?: synchronized(this) {
            instance ?: AppPrefs(context.applicationContext.getSharedPreferences("nectar_prefs", Context.MODE_PRIVATE))
                .also { instance = it }
        }
    }
}

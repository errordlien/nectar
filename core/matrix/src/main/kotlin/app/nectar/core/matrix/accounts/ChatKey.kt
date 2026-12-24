package app.nectar.core.matrix.accounts

/**
 * One chat as one of your accounts sees it. Two accounts can be in the same
 * room, and each then has its own notifications, unread count and calls there.
 */
data class ChatKey(
    /** Matrix user id. Empty when it isn't known (notifications from before Nectar had several accounts). */
    val accountId: String,
    val roomId: String,
) {
    /** For notification tags; [parse] reads it back. An unknown account gives the bare room id. */
    val tag: String get() = if (accountId.isEmpty()) roomId else "$accountId$SEPARATOR$roomId"

    /** The same chat without saying whose it is. */
    val anyAccount: ChatKey get() = ChatKey("", roomId)

    companion object {
        private const val SEPARATOR = '|'

        fun parse(tag: String): ChatKey {
            val at = tag.indexOf(SEPARATOR)
            return if (at < 0 || !tag.startsWith("@")) ChatKey("", tag) else ChatKey(tag.substring(0, at), tag.substring(at + 1))
        }
    }
}

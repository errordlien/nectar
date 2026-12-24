package app.nectar.push

import android.annotation.SuppressLint
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Bundle
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import app.nectar.MainActivity
import app.nectar.R
import app.nectar.core.matrix.accounts.ChatKey
import app.nectar.core.matrix.honeycomb.BridgeAlert
import app.nectar.core.matrix.honeycomb.BridgeAlert.Problem
import app.nectar.core.matrix.push.PushNotification

/**
 * Notifications for Honeycomb's bridge alerts: a bridge signed you out or
 * stopped, with a button to sign in again. One per bridge account, which
 * stays until it's dismissed, dealt with or viewed, like a message.
 */
class BridgeAlertNotifier(private val context: Context) {

    private val manager = NotificationManagerCompat.from(context)

    /**
     * When the newest alert for each tag was sent. Push and sync both report
     * it, in any order, and sync does again after the app was closed.
     */
    private val newest = context.getSharedPreferences("bridge_alerts", Context.MODE_PRIVATE)

    init {
        context.getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(CHANNEL, "Bridge problems", NotificationManager.IMPORTANCE_HIGH).apply {
                description = "When WhatsApp, Signal or another bridge signs you out or stops working."
            },
        )
    }

    @SuppressLint("MissingPermission") // Checked by areNotificationsEnabled().
    @Synchronized
    fun show(message: PushNotification.Message, accountId: String, alert: BridgeAlert, lowPriority: Boolean) {
        if (!manager.areNotificationsEnabled()) return
        val tag = "${accountPrefix(accountId)}${alert.bridgeId}:${alert.loginId}"
        if (message.timestampMillis <= newest.getLong(tag, 0L)) return
        newest.edit().putLong(tag, message.timestampMillis).apply()
        val showing = manager.activeNotifications.any { it.tag == tag }
        // Good news only matters to someone still looking at the bad news.
        if (alert.problem == Problem.Connected && !showing) return

        val text = textOf(alert)
        val signIn = alert.problem == Problem.SignedOut
        val builder = NotificationCompat.Builder(context, CHANNEL)
            .setSmallIcon(R.drawable.ic_stat_nectar)
            .setContentTitle(titleOf(alert))
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setSubText(alert.account.ifEmpty { null })
            .setCategory(if (alert.problem == Problem.Connected) NotificationCompat.CATEGORY_STATUS else NotificationCompat.CATEGORY_ERROR)
            .setWhen(message.timestampMillis)
            .setShowWhen(true)
            .setAutoCancel(true)
            .setSilent(lowPriority || alert.problem == Problem.Connected)
            .setContentIntent(openBridges(accountId, tag, alert.bridgeId.takeIf { signIn }))
            .addExtras(
                Bundle().apply {
                    putString(EXTRA_CHAT, ChatKey(accountId, message.roomId).tag)
                },
            )
        if (signIn) builder.addAction(0, "Sign in again", openBridges(accountId, tag, alert.bridgeId))
        manager.notify(tag, ID, builder.build())
    }

    /** The alert was acted on. Android only removes it by itself for a tap, not for its button. */
    fun clear(tag: String) {
        // Any app can send the intent this comes from, so never another notification.
        if (tag.startsWith(PREFIX)) manager.cancel(tag, ID)
    }

    /** The chat the alerts came in was opened: they've been seen. */
    fun clearRoom(chat: ChatKey) = clearWhere { it == chat.tag }

    /** [accountId] signed out. */
    fun clearAccount(accountId: String) {
        clearWhere { it != null && ChatKey.parse(it).accountId == accountId }
        val prefix = accountPrefix(accountId)
        newest.edit().apply { newest.all.keys.filter { it.startsWith(prefix) }.forEach(::remove) }.apply()
    }

    private fun clearWhere(chat: (String?) -> Boolean) {
        manager.activeNotifications
            .filter { it.tag?.startsWith(PREFIX) == true && chat(it.notification.extras.getString(EXTRA_CHAT)) }
            .forEach { manager.cancel(it.tag, it.id) }
    }

    /** Opens Settings > Bridges, and starts signing in to [signInTo] when there is one. */
    private fun openBridges(accountId: String, tag: String, signInTo: String?): PendingIntent = PendingIntent.getActivity(
        context,
        tag.hashCode(),
        Intent(context, MainActivity::class.java)
            .setAction(MainActivity.ACTION_OPEN_BRIDGES)
            .putExtra(MainActivity.EXTRA_BRIDGE_ID, signInTo)
            .putExtra(MainActivity.EXTRA_ALERT_TAG, tag)
            .putExtra(MainActivity.EXTRA_ACCOUNT_ID, accountId)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
    )

    internal companion object {
        private const val CHANNEL = "bridge_alerts"
        private const val ID = 1
        private const val PREFIX = "bridge:"
        private const val EXTRA_CHAT = "app.nectar.CHAT"

        private fun accountPrefix(accountId: String) = "$PREFIX$accountId|"

        fun titleOf(alert: BridgeAlert): String = when (alert.problem) {
            Problem.SignedOut -> "${alert.title} signed you out"
            Problem.NeedsAction -> "${alert.title} needs a check in its own app"
            Problem.Stopped -> "The ${alert.title} bridge has stopped"
            Problem.Disconnected -> "${alert.title} is disconnected"
            Problem.Connected -> "${alert.title} is working again"
            Problem.Test -> "Test bridge alert"
        }

        fun textOf(alert: BridgeAlert): String {
            val text = when (alert.problem) {
                Problem.SignedOut -> "New messages won't arrive until you sign in again."
                Problem.NeedsAction -> "Open the ${alert.title} app and follow what it asks. New messages may not arrive until you do."
                Problem.Stopped -> "New messages won't arrive until it's running again on your server."
                Problem.Disconnected -> "It keeps trying, but new messages won't arrive until it's back."
                Problem.Connected -> "New messages are arriving."
                Problem.Test -> "You'll get one like this when a bridge signs you out or stops working."
            }
            val withReason = alert.problem != Problem.Connected && alert.reason.isNotBlank()
            return if (withReason) "$text\n${alert.reason}" else text
        }
    }
}

package app.nectar.calls

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import androidx.core.net.toUri
import app.nectar.core.matrix.MatrixSession
import app.nectar.core.matrix.calls.CallPlanner
import app.nectar.core.matrix.calls.CallRoute
import app.nectar.core.matrix.contacts.Network
import app.nectar.core.matrix.timeline.TimelineEntry

/**
 * Something the chat's call button can do. [intent] is null when the app
 * isn't installed; [installIntent] then offers to get it.
 */
data class ChatCallOption(
    val label: String,
    val detail: String?,
    val network: Network?,
    val isPhone: Boolean,
    val intent: Intent?,
    val installIntent: Intent? = null,
    val isCurrentChat: Boolean = false,
    /** How far the hand-off gets, for apps that go through [NativeHandoff]. */
    val reach: HandoffReach? = null,
    /** What the hand-off tried, shown when it can only open the app's home screen. */
    val trace: List<String> = emptyList(),
) {
    val available: Boolean get() = intent != null
}

/**
 * The chat top bar's call button. Nectar has no call stack of its own, and
 * bridges can't carry call audio, so a call is placed in the network's own
 * app (WhatsApp, Signal, Messenger…) or, for plain Matrix chats, Element X.
 * A linked contact gets one option per network plus any known phone number.
 */
object ChatCalls {

    fun options(context: Context, session: MatrixSession, roomId: String, entries: List<TimelineEntry>): List<ChatCallOption> {
        val ownServer = session.userId.substringAfter(':', "")
        val summary = session.rooms.state.value.rooms.firstOrNull { it.roomId == roomId }
        val contacts = session.contacts.state.value
        val partnerId = summary?.dmPartner?.userId
        val person = contacts.personForRoom(roomId) ?: partnerId?.let { contacts.personForUser(it) }
        val chatNetwork = person?.identities?.firstOrNull { roomId in it.roomIds }?.network
            ?: summary?.let { Network.forRoom(it, session.userId) }
            // Not in the (possibly filtered) chat list: guess from who's talking.
            ?: entries.asSequence()
                .filterIsInstance<TimelineEntry.Message>()
                .filter { !it.isOwn }
                .map { Network.fromUserId(it.senderId, ownServer) }
                .firstOrNull { it != Network.Matrix }
        val routes = CallPlanner.routes(roomId, person, partnerId, chatNetwork, partnerName = summary?.dmPartner?.displayName ?: summary?.name)
        return routes.mapNotNull { option(context, it) }
    }

    private fun option(context: Context, route: CallRoute): ChatCallOption? {
        val pm = context.packageManager
        if (route.kind == CallRoute.Kind.Phone) {
            val number = route.phoneNumber ?: return null
            return ChatCallOption("Phone call", number, null, isPhone = true, intent = Intent(Intent.ACTION_DIAL, "tel:$number".toUri()))
        }
        val network = route.network ?: return null
        val detail = if (route.isCurrentChat) "This chat" else route.phoneNumber
        fun app(label: String, packages: List<String>, deepLink: String?, store: String?): ChatCallOption {
            val pkg = packages.firstOrNull { pm.getLaunchIntentForPackage(it) != null }
            val intent = pkg?.let { p ->
                deepLink?.let { Intent(Intent.ACTION_VIEW, it.toUri()).setPackage(p) }?.takeIf { it.resolveActivity(pm) != null }
                    ?: pm.getLaunchIntentForPackage(p)
            }
            return ChatCallOption(
                label = label,
                detail = detail,
                network = network,
                isPhone = false,
                intent = intent?.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                installIntent = store?.let { storeIntent(pm, it) },
                isCurrentChat = route.isCurrentChat,
            )
        }
        // WhatsApp, Signal, Telegram, Meta: start the call (or at least open
        // their chat) through NativeHandoff rather than the app's home screen.
        fun native(label: String, target: Network, store: String?): ChatCallOption {
            val handoff = NativeHandoff.build(
                context,
                target,
                route.userId,
                route.phoneNumber,
                route.displayName,
                startCall = true,
                roomId = route.roomId,
                otherNumbers = route.otherNumbers,
                otherNames = route.otherNames,
            )
            val reach = handoff?.let { NativeHandoff.describe(it.reach, label) }
            return ChatCallOption(
                label = label,
                detail = listOfNotNull(if (route.isCurrentChat) "This chat" else route.phoneNumber, reach).joinToString(" · ").ifEmpty { null },
                network = network,
                isPhone = false,
                intent = handoff?.intent,
                installIntent = store?.let { storeIntent(pm, it) },
                isCurrentChat = route.isCurrentChat,
                reach = handoff?.reach,
                trace = handoff?.trace.orEmpty(),
            )
        }
        return when (network) {
            Network.WhatsApp -> native("WhatsApp", Network.WhatsApp, "com.whatsapp")
            Network.Signal -> native("Signal", Network.Signal, "org.thoughtcrime.securesms")
            Network.Telegram -> native("Telegram", Network.Telegram, "org.telegram.messenger")
            Network.Messenger -> {
                // mautrix-meta can't tell Messenger from Instagram; prefer whichever is installed.
                val messenger = native("Messenger", Network.Messenger, "com.facebook.orca")
                if (messenger.available) messenger else native("Instagram", Network.Instagram, null).takeIf { it.available } ?: messenger
            }
            Network.Instagram -> app("Instagram", CallRedirector.INSTAGRAM_PACKAGES, null, "com.instagram.android")
            Network.GoogleVoice -> app("Google Voice", listOf(GOOGLE_VOICE), null, GOOGLE_VOICE)
            Network.Discord -> app("Discord", listOf(DISCORD), null, DISCORD)
            Network.Line -> app("LINE", listOf(LINE), null, LINE)
            // SMS/RCS and iMessage contacts are phone numbers: the phone route covers them.
            Network.GoogleMessages, Network.IMessage -> null
            Network.Matrix -> {
                val roomLink = route.roomId?.let { "https://matrix.to/#/$it" }
                    ?: route.userId?.let { "https://matrix.to/#/$it" }
                app("Matrix call in Element X", CallRedirector.ELEMENT_PACKAGES, roomLink, "io.element.android.x")
                    .copy(detail = if (route.isCurrentChat) "Opens this chat in Element X, then tap call" else route.userId)
            }
            // Slack, LinkedIn, X, Bluesky, Google Chat, unknown bridges: no calls to hand off to.
            else -> null
        }
    }

    private fun storeIntent(pm: PackageManager, pkg: String): Intent {
        // F-Droid, Play or Aurora: whichever handles market://.
        val market = Intent(Intent.ACTION_VIEW, "market://details?id=$pkg".toUri()).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return if (market.resolveActivity(pm) != null) {
            market
        } else {
            Intent(Intent.ACTION_VIEW, "https://play.google.com/store/apps/details?id=$pkg".toUri()).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
    }

    private const val GOOGLE_VOICE = "com.google.android.apps.googlevoice"
    private const val DISCORD = "com.discord"
    private const val LINE = "jp.naver.line.android"
}

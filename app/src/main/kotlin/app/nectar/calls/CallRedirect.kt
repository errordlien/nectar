package app.nectar.calls

import android.content.Context
import android.content.Intent
import androidx.core.net.toUri
import app.nectar.core.matrix.accounts.ChatKey
import app.nectar.core.matrix.calls.CallNetwork
import app.nectar.core.matrix.calls.CallPhase
import app.nectar.core.matrix.calls.CallSignal
import app.nectar.calls.matrix.MatrixCallController
import app.nectar.core.matrix.calls.NativeLinks
import app.nectar.core.matrix.contacts.ContactsState
import app.nectar.core.matrix.contacts.Network

/**
 * One way to deal with an incoming call. Matrix calls are taken in Nectar;
 * bridges can't carry call audio, so "answering" a bridged call means handing
 * off to somewhere that can.
 *
 * Targets are plain data plus an [Intent], so new ones (a different call-back
 * method, a per-person preference from contact merging) slot in without
 * touching the notification or the call screen.
 */
sealed interface RedirectTarget {
    val label: String

    /** Opens another app: the network's own app or the dialer. */
    data class External(override val label: String, val intent: Intent) : RedirectTarget

    /** Joins (or starts) the Matrix call in this room, in Nectar. Works over the lock screen. */
    data class MatrixCall(override val label: String, val roomId: String, val video: Boolean, val accountId: String) : RedirectTarget {
        fun intent(context: Context): Intent = MatrixCallController.intent(context, ChatKey(accountId, roomId), video)
    }

    /** Opens the conversation in Nectar. */
    data class OpenChat(override val label: String, val roomId: String) : RedirectTarget

    /** Declines by sending a short message on the same network, through the bridge. */
    data class QuickReply(override val label: String, val roomId: String, val text: String) : RedirectTarget
}

/**
 * Hook for calling a bridged caller back over Matrix instead, when contact
 * merging knows their Matrix account; see [ContactsCallBack].
 */
fun interface MatrixCallBack {
    fun targetFor(context: Context, call: CallSignal): RedirectTarget?

    companion object {
        val None = MatrixCallBack { _, _ -> null }
    }
}

class CallRedirector(
    private val matrixCallBack: MatrixCallBack = MatrixCallBack.None,
    /** An account's merged contacts, for the caller's phone number and name; null before sign-in. */
    private val contacts: (accountId: String) -> ContactsState? = { null },
    private val quickReplyText: String = "Can't talk right now, I'll call you back.",
) {

    /** Best option first: that's what the notification's answer button does. */
    fun targetsFor(context: Context, call: CallSignal): List<RedirectTarget> = buildList {
        if (call.network == CallNetwork.Matrix) {
            val ringing = call.phase == CallPhase.Ringing
            add(RedirectTarget.MatrixCall(if (ringing) "Answer" else "Call back", call.roomId, call.isVideo, call.accountId))
            if (call.isVideo) {
                add(RedirectTarget.MatrixCall(if (ringing) "Answer without video" else "Voice call", call.roomId, video = false, accountId = call.accountId))
            }
        }
        nativeAppTarget(context, call)?.let(::add)
        matrixCallBack.targetFor(context, call)?.let(::add)
        phoneNumber(call)?.let { number ->
            add(RedirectTarget.External("Call $number by phone", Intent(Intent.ACTION_DIAL, "tel:$number".toUri())))
        }
        add(RedirectTarget.OpenChat("Message in Nectar", call.roomId))
        if (call.network != CallNetwork.Matrix) {
            add(RedirectTarget.QuickReply("Reply: \"$quickReplyText\"", call.roomId, quickReplyText))
        }
    }

    private fun nativeAppTarget(context: Context, call: CallSignal): RedirectTarget? {
        val network = call.network.toNetwork() ?: return null
        // The bridge only knows the ghost; contact merging may know their number.
        val person = contacts(call.accountId)?.personForUser(call.callerId)
        val identity = person?.identities?.firstOrNull { it.userId == call.callerId }
        val phone = call.phoneNumber ?: NativeLinks.phoneNumber(call.callerId, network, identity?.identifiers.orEmpty())
        val name = identity?.displayName ?: call.callerName.ifBlank { null }
        // Their other linked accounts: a Signal caller's WhatsApp number finds them in Signal.
        val others = person?.identities.orEmpty().filter { it !== identity }
        val otherNumbers = others.mapNotNull { NativeLinks.phoneNumber(it.userId, it.network, it.identifiers) }.distinct() - listOfNotNull(phone).toSet()
        val otherNames = (listOfNotNull(person?.networkName, call.callerName.ifBlank { null }) + others.mapNotNull { it.displayName }).distinct() - listOfNotNull(name).toSet()
        val ringing = call.phase == CallPhase.Ringing
        // While it rings, the network's own app is ringing too: open their chat
        // there, where the live call is. Once it's over, start a call back.
        val handoff = NativeHandoff.build(
            context,
            network,
            call.callerId,
            phone,
            name,
            startCall = !ringing,
            video = call.isVideo,
            otherNumbers = otherNumbers,
            otherNames = otherNames,
        ) ?: return null
        val app = call.network.displayName
        val label = when {
            ringing && handoff.reach == HandoffReach.AppHome -> "Open $app"
            ringing -> "Answer in $app"
            handoff.reach == HandoffReach.Call -> "Call back in $app"
            handoff.reach == HandoffReach.Chat -> "Open their $app chat to call back"
            else -> "Open $app"
        }
        return external(label, handoff.intent)
    }

    private fun CallNetwork.toNetwork(): Network? = when (this) {
        CallNetwork.WhatsApp -> Network.WhatsApp
        CallNetwork.Signal -> Network.Signal
        CallNetwork.Messenger -> Network.Messenger
        CallNetwork.Instagram -> Network.Instagram
        CallNetwork.Telegram -> Network.Telegram
        CallNetwork.Matrix, CallNetwork.Unknown -> null
    }

    private fun phoneNumber(call: CallSignal): String? {
        if (call.phoneNumber != null) return call.phoneNumber
        val identity = contacts(call.accountId)?.personForUser(call.callerId)?.identities?.firstOrNull { it.userId == call.callerId }
        return identity?.let { NativeLinks.phoneNumber(it.userId, it.network, it.identifiers) }
    }

    private fun external(label: String, intent: Intent?): RedirectTarget? =
        intent?.let { RedirectTarget.External(label, it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }

    companion object {
        // Every package here must also be listed under <queries> in the manifest,
        // or Android 11+ hides it from us.
        val WHATSAPP_PACKAGES = listOf("com.whatsapp", "com.whatsapp.w4b")
        val SIGNAL_PACKAGES = listOf("org.thoughtcrime.securesms")
        val MESSENGER_PACKAGES = listOf("com.facebook.orca", "com.facebook.mlite")
        val INSTAGRAM_PACKAGES = listOf("com.instagram.android")
        val TELEGRAM_PACKAGES = listOf("org.telegram.messenger", "org.telegram.messenger.web", "org.thunderdog.challegram")
    }
}

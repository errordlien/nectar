package app.nectar.calls

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import androidx.core.net.toUri
import app.nectar.core.matrix.calls.CallNetwork
import app.nectar.core.matrix.calls.CallSignal

/**
 * One way to deal with an incoming call. Bridges can't carry call audio, so
 * "answering" a bridged call means handing off to somewhere that can.
 *
 * Targets are plain data plus an [Intent], so new ones (a different call-back
 * method, a per-person preference from contact merging) slot in without
 * touching the notification or the call screen.
 */
sealed interface RedirectTarget {
    val label: String

    /** Opens another app: the network's own app, the dialer, Element X. */
    data class External(override val label: String, val intent: Intent) : RedirectTarget

    /** Opens the conversation in Nectar. */
    data class OpenChat(override val label: String, val roomId: String) : RedirectTarget

    /** Declines by sending a short message on the same network, through the bridge. */
    data class QuickReply(override val label: String, val roomId: String, val text: String) : RedirectTarget
}

/**
 * Hook for calling someone back over Matrix (MatrixRTC / Element Call).
 * Nectar has no call stack of its own yet, so the default returns nothing and
 * the option is simply not offered. Contact merging can later map a bridged
 * caller to their Matrix account and supply a real target here.
 */
fun interface MatrixCallBack {
    fun targetFor(context: Context, call: CallSignal): RedirectTarget?

    companion object {
        val None = MatrixCallBack { _, _ -> null }
    }
}

class CallRedirector(
    private val matrixCallBack: MatrixCallBack = MatrixCallBack.None,
    private val quickReplyText: String = "Can't talk right now, I'll call you back.",
) {

    /** Best option first: that's what the notification's answer button does. */
    fun targetsFor(context: Context, call: CallSignal): List<RedirectTarget> = buildList {
        nativeAppTarget(context, call)?.let(::add)
        matrixCallBack.targetFor(context, call)?.let(::add)
        call.phoneNumber?.let { number ->
            add(RedirectTarget.External("Call $number by phone", Intent(Intent.ACTION_DIAL, "tel:$number".toUri())))
        }
        add(RedirectTarget.OpenChat("Message in Nectar", call.roomId))
        if (call.network != CallNetwork.Matrix) {
            add(RedirectTarget.QuickReply("Reply: \"$quickReplyText\"", call.roomId, quickReplyText))
        }
    }

    private fun nativeAppTarget(context: Context, call: CallSignal): RedirectTarget? {
        val pm = context.packageManager
        val label = "Answer in ${call.network.displayName}"
        return when (call.network) {
            CallNetwork.WhatsApp -> {
                // wa.me opens the chat, where call-back is one tap. WhatsApp has no
                // public "call this person" intent, and LID contacts have no number.
                val chat = call.phoneNumber?.let { Intent(Intent.ACTION_VIEW, "https://wa.me/${it.removePrefix("+")}".toUri()) }
                firstInstalled(pm, WHATSAPP_PACKAGES)?.let { pkg ->
                    external(label, chat?.setPackage(pkg) ?: pm.getLaunchIntentForPackage(pkg))
                }
            }
            CallNetwork.Signal -> launch(pm, label, SIGNAL_PACKAGES)
            CallNetwork.Messenger -> launch(pm, label, MESSENGER_PACKAGES)
            CallNetwork.Instagram -> launch(pm, label, INSTAGRAM_PACKAGES)
            CallNetwork.Telegram -> launch(pm, label, TELEGRAM_PACKAGES)
            CallNetwork.Matrix -> firstInstalled(pm, ELEMENT_PACKAGES)?.let { pkg ->
                // Element X joins the ongoing call from the room link.
                external(
                    "Answer in Element",
                    Intent(Intent.ACTION_VIEW, "https://matrix.to/#/${call.roomId}".toUri()).setPackage(pkg),
                )
            }
            CallNetwork.Unknown -> null
        }
    }

    private fun launch(pm: PackageManager, label: String, packages: List<String>): RedirectTarget? =
        firstInstalled(pm, packages)?.let { external(label, pm.getLaunchIntentForPackage(it)) }

    private fun external(label: String, intent: Intent?): RedirectTarget? =
        intent?.let { RedirectTarget.External(label, it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }

    private fun firstInstalled(pm: PackageManager, packages: List<String>): String? =
        packages.firstOrNull { pm.getLaunchIntentForPackage(it) != null }

    companion object {
        // Every package here must also be listed under <queries> in the manifest,
        // or Android 11+ hides it from us.
        val WHATSAPP_PACKAGES = listOf("com.whatsapp", "com.whatsapp.w4b")
        val SIGNAL_PACKAGES = listOf("org.thoughtcrime.securesms")
        val MESSENGER_PACKAGES = listOf("com.facebook.orca", "com.facebook.mlite")
        val INSTAGRAM_PACKAGES = listOf("com.instagram.android")
        val TELEGRAM_PACKAGES = listOf("org.telegram.messenger", "org.telegram.messenger.web", "org.thunderdog.challegram")
        val ELEMENT_PACKAGES = listOf("io.element.android.x", "im.vector.app")
    }
}

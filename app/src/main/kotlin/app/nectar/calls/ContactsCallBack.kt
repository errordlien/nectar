package app.nectar.calls

import android.content.Context
import android.content.Intent
import androidx.core.net.toUri
import app.nectar.core.matrix.calls.CallNetwork
import app.nectar.core.matrix.calls.CallSignal
import app.nectar.core.matrix.contacts.ContactsState
import app.nectar.core.matrix.contacts.Network

/**
 * Fills call redirect's Matrix hook from contact merging: when a bridged
 * caller is merged with a native Matrix account you have a DM with, offer to
 * call them back there instead. Element X places the call (Nectar has no call
 * stack yet); without it, the option opens the Matrix chat in Nectar.
 */
class ContactsCallBack(private val contacts: () -> ContactsState?) : MatrixCallBack {

    override fun targetFor(context: Context, call: CallSignal): RedirectTarget? {
        if (call.network == CallNetwork.Matrix) return null
        val person = contacts()?.personForUser(call.callerId) ?: return null
        val matrix = person.identities.firstOrNull { it.network == Network.Matrix && it.roomIds.isNotEmpty() }
            ?: return null
        val roomId = matrix.roomIds.first()
        val pm = context.packageManager
        val element = CallRedirector.ELEMENT_PACKAGES.firstOrNull { pm.getLaunchIntentForPackage(it) != null }
        return if (element != null) {
            RedirectTarget.External(
                "Call ${person.name} back on Matrix",
                Intent(Intent.ACTION_VIEW, "https://matrix.to/#/$roomId".toUri())
                    .setPackage(element)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            )
        } else {
            RedirectTarget.OpenChat("Message ${person.name} on Matrix", roomId)
        }
    }
}

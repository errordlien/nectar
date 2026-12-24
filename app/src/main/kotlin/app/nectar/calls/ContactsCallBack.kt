package app.nectar.calls

import android.content.Context
import app.nectar.core.matrix.calls.CallNetwork
import app.nectar.core.matrix.calls.CallSignal
import app.nectar.core.matrix.contacts.ContactsState
import app.nectar.core.matrix.contacts.Network

/**
 * Fills call redirect's Matrix hook from contact merging: when a bridged
 * caller is merged with a native Matrix account you have a DM with, offer to
 * call them back there instead, in Nectar.
 */
class ContactsCallBack(private val contacts: (accountId: String) -> ContactsState?) : MatrixCallBack {

    override fun targetFor(context: Context, call: CallSignal): RedirectTarget? {
        if (call.network == CallNetwork.Matrix) return null
        val person = contacts(call.accountId)?.personForUser(call.callerId) ?: return null
        val matrix = person.identities.firstOrNull { it.network == Network.Matrix && it.roomIds.isNotEmpty() }
            ?: return null
        return RedirectTarget.MatrixCall("Call ${person.name} back on Matrix", matrix.roomIds.first(), call.isVideo, call.accountId)
    }
}

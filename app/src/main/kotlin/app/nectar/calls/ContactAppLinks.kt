package app.nectar.calls

import android.Manifest
import android.content.ContentUris
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.ContactsContract
import androidx.core.content.ContextCompat
import app.nectar.core.matrix.contacts.Identifiers
import app.nectar.core.matrix.contacts.Network

/**
 * WhatsApp, Signal and Telegram add "Message", "Voice call" and "Video call"
 * rows to the phone's contacts for everyone you know on them. Opening one of
 * those rows is the only way another app can start a call in them: none of
 * the three has a public "call this person" link. It's how the system
 * Contacts app, launchers and assistants do it too.
 *
 * Needs READ_CONTACTS to find the rows. Signal and Telegram also guard their
 * call screens with CALL_PHONE (WhatsApp doesn't), so without it we fall back
 * to the chat row.
 */
internal object ContactAppLinks {

    /** What a contact row should do. */
    enum class Action { Chat, VoiceCall, VideoCall }

    private class Kinds(val pkg: List<String>, val chat: String, val voice: String, val video: String, val callNeedsCallPhone: Boolean)

    private const val ITEM = "vnd.android.cursor.item/"

    private val KINDS = mapOf(
        Network.WhatsApp to Kinds(
            pkg = CallRedirector.WHATSAPP_PACKAGES,
            chat = ITEM + "vnd.com.whatsapp.profile",
            voice = ITEM + "vnd.com.whatsapp.voip.call",
            video = ITEM + "vnd.com.whatsapp.video.call",
            callNeedsCallPhone = false,
        ),
        Network.Signal to Kinds(
            pkg = CallRedirector.SIGNAL_PACKAGES,
            chat = ITEM + "vnd.org.thoughtcrime.securesms.contact",
            voice = ITEM + "vnd.org.thoughtcrime.securesms.call",
            video = ITEM + "vnd.org.thoughtcrime.securesms.videocall",
            callNeedsCallPhone = true,
        ),
        Network.Telegram to Kinds(
            pkg = CallRedirector.TELEGRAM_PACKAGES,
            chat = ITEM + "vnd.org.telegram.messenger.android.profile",
            voice = ITEM + "vnd.org.telegram.messenger.android.call",
            video = ITEM + "vnd.org.telegram.messenger.android.call.video",
            callNeedsCallPhone = true,
        ),
    )

    fun supports(network: Network): Boolean = network in KINDS

    fun canReadContacts(context: Context) = granted(context, Manifest.permission.READ_CONTACTS)

    /**
     * An intent that does [action] with this person in the network's app, or
     * null if the phone's contacts don't have them on that network (or we
     * can't look). Tries, in order: the network's own id in the row (Telegram
     * user id, WhatsApp number JID), each phone number, then a unique match on
     * each name. [phoneNumbers] and [names] are best first: the account's own,
     * then what the person's other linked accounts know (a Signal contact's
     * WhatsApp number is almost always their Signal number too).
     */
    fun intent(
        context: Context,
        network: Network,
        action: Action,
        phoneNumbers: List<String>,
        nativeId: String?,
        names: List<String>,
        trace: MutableList<String> = mutableListOf(),
    ): Intent? {
        val kinds = KINDS[network] ?: return null
        val what = when (action) {
            Action.Chat -> "\"Message\""
            Action.VoiceCall -> "\"Voice call\""
            Action.VideoCall -> "\"Video call\""
        }
        if (!canReadContacts(context)) {
            trace += "Phone contacts: no permission, so no $what row lookup"
            return null
        }
        val mime = when (action) {
            Action.Chat -> kinds.chat
            Action.VoiceCall -> kinds.voice
            Action.VideoCall -> kinds.video
        }
        if (action != Action.Chat && kinds.callNeedsCallPhone && !granted(context, Manifest.permission.CALL_PHONE)) {
            trace += "Phone permission not granted, which ${network.label} needs to start calls"
            return null
        }
        val pm = context.packageManager
        val pkg = kinds.pkg.firstOrNull { pm.getLaunchIntentForPackage(it) != null } ?: return null
        val rows = runCatching { countRows(context, mime) }.getOrDefault(0)
        if (rows == 0) {
            trace += "Phone contacts: ${network.label} has added no $what rows (is its contact sync on?)"
            return null
        }
        val rowId = runCatching {
            byNativeId(context, network, mime, nativeId)
                ?: phoneNumbers.firstNotNullOfOrNull { byPhone(context, mime, it) }
                ?: names.firstNotNullOfOrNull { byName(context, mime, it) }
        }.getOrNull()
        if (rowId == null) {
            trace += "Phone contacts: none of ${network.label}'s $rows $what rows match their number or name"
            return null
        }
        val intent = Intent(Intent.ACTION_VIEW)
            .setDataAndType(ContentUris.withAppendedId(ContactsContract.Data.CONTENT_URI, rowId), mime)
            .setPackage(pkg)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (intent.resolveActivity(pm) == null) {
            trace += "Phone contacts: found their $what row, but ${network.label} won't open it"
            return null
        }
        trace += "Phone contacts: found their $what row"
        return intent
    }

    /** Telegram rows carry the Telegram user id in data1; WhatsApp rows the JID `<number>@s.whatsapp.net`. */
    private fun byNativeId(context: Context, network: Network, mime: String, nativeId: String?): Long? {
        nativeId ?: return null
        val value = when (network) {
            Network.Telegram -> nativeId
            Network.WhatsApp -> "$nativeId@s.whatsapp.net"
            else -> return null
        }
        return firstRow(context, "${ContactsContract.Data.MIMETYPE}=? AND ${ContactsContract.Data.DATA1}=?", arrayOf(mime, value))
    }

    /** The contacts that have this number, then their row of [mime]. */
    private fun byPhone(context: Context, mime: String, phoneNumber: String): Long? {
        val contactIds = mutableSetOf<Long>()
        val uri = Uri.withAppendedPath(ContactsContract.PhoneLookup.CONTENT_FILTER_URI, Uri.encode(phoneNumber))
        context.contentResolver.query(uri, arrayOf(ContactsContract.PhoneLookup._ID), null, null, null)?.use { c ->
            while (c.moveToNext()) contactIds += c.getLong(0)
        }
        if (contactIds.isEmpty()) {
            // The app's own row for this number, even if the number is saved
            // differently or not at all: WhatsApp keeps the JID in data1, Signal
            // and Telegram's call rows the E.164 number.
            val digits = phoneNumber.removePrefix("+")
            return firstRow(
                context,
                "${ContactsContract.Data.MIMETYPE}=? AND ${ContactsContract.Data.DATA1} IN (?,?,?)",
                arrayOf(mime, "$digits@s.whatsapp.net", "+$digits", digits),
            )
        }
        val placeholders = contactIds.joinToString(",") { "?" }
        return firstRow(
            context,
            "${ContactsContract.Data.MIMETYPE}=? AND ${ContactsContract.Data.CONTACT_ID} IN ($placeholders)",
            arrayOf(mime) + contactIds.map { it.toString() },
        )
    }

    /**
     * Last resort for contacts the bridge gives no number for (WhatsApp's
     * privacy ids, Signal's UUIDs): the one contact on that network whose name
     * matches. Two matches means we can't tell, so we don't guess.
     */
    private fun byName(context: Context, mime: String, name: String): Long? {
        val wanted = Identifiers.name(name) ?: return null
        val exact = mutableMapOf<Long, Long>() // contact id -> row id
        val loose = mutableMapOf<Long, Long>()
        context.contentResolver.query(
            ContactsContract.Data.CONTENT_URI,
            arrayOf(ContactsContract.Data._ID, ContactsContract.Data.CONTACT_ID, ContactsContract.Data.DISPLAY_NAME),
            "${ContactsContract.Data.MIMETYPE}=?",
            arrayOf(mime),
            null,
        )?.use { c ->
            while (c.moveToNext()) {
                val rowName = c.getString(2)
                if (Identifiers.name(rowName) == wanted) {
                    exact.putIfAbsent(c.getLong(1), c.getLong(0))
                } else if (Identifiers.namesLikelySame(rowName, name)) {
                    loose.putIfAbsent(c.getLong(1), c.getLong(0))
                }
            }
        }
        // Exact first; a near match ("Rob" for "Robert") only when it's the only one.
        return if (exact.isNotEmpty()) exact.values.singleOrNull() else loose.values.singleOrNull()
    }

    private fun countRows(context: Context, mime: String): Int =
        context.contentResolver.query(
            ContactsContract.Data.CONTENT_URI,
            arrayOf(ContactsContract.Data._ID),
            "${ContactsContract.Data.MIMETYPE}=?",
            arrayOf(mime),
            null,
        )?.use { it.count } ?: 0

    private fun firstRow(context: Context, selection: String, args: Array<String>): Long? =
        context.contentResolver.query(
            ContactsContract.Data.CONTENT_URI,
            arrayOf(ContactsContract.Data._ID),
            selection,
            args,
            null,
        )?.use { c -> if (c.moveToFirst()) c.getLong(0) else null }

    private fun granted(context: Context, permission: String) =
        ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED
}

package app.nectar.calls

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import androidx.core.content.ContextCompat

/** Permissions that let a call hand-off start the call instead of only opening the app. */
object CallPermissions {
    private val ALL = arrayOf(Manifest.permission.READ_CONTACTS, Manifest.permission.CALL_PHONE)

    fun missing(context: Context): Array<String> =
        ALL.filter { ContextCompat.checkSelfPermission(context, it) != PackageManager.PERMISSION_GRANTED }.toTypedArray()

    /** Only worth asking when a WhatsApp, Signal or Telegram hand-off is on offer. */
    fun wouldHelp(options: List<ChatCallOption>): Boolean =
        options.any { option -> option.network?.let(ContactAppLinks::supports) == true && option.available }
}

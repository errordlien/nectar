package app.nectar.ui.share

import android.app.Activity
import android.content.ClipData
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.net.Uri
import android.util.Log
import androidx.core.content.FileProvider
import app.nectar.core.matrix.timeline.MessageBody
import java.io.File
import java.util.Locale

/**
 * Sending things from Nectar to other apps through the Android share sheet.
 *
 * Every function returns false (and logs why) when the sheet couldn't be
 * opened, so the caller can say so instead of silently doing nothing.
 */
object OutgoingShare {
    private const val TAG = "OutgoingShare"

    /** Opens the share sheet for plain text (a message, a link, a location). */
    fun text(context: Context, text: String, subject: String? = null): Boolean {
        if (text.isBlank()) return false
        val send = Intent(Intent.ACTION_SEND)
            .setType("text/plain")
            .putExtra(Intent.EXTRA_TEXT, text)
        subject?.let { send.putExtra(Intent.EXTRA_SUBJECT, it) }
        return launch(context, send)
    }

    /**
     * Opens the share sheet for a downloaded attachment. The file must live in
     * a FileProvider path (cache/shared, see res/xml/file_paths.xml).
     */
    fun file(context: Context, file: File, mimetype: String?, caption: String? = null): Boolean {
        val uri = runCatching { uriFor(context, file) }
            .onFailure { Log.w(TAG, "No FileProvider uri for ${file.path}", it) }
            .getOrNull() ?: return false
        val type = mimetype?.takeIf { it.contains('/') } ?: "application/octet-stream"
        val send = Intent(Intent.ACTION_SEND)
            .setType(type)
            .putExtra(Intent.EXTRA_STREAM, uri)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        caption?.takeIf { it.isNotBlank() }?.let { send.putExtra(Intent.EXTRA_TEXT, it) }
        // ClipData carries the read grant through the chooser to whichever app
        // is picked, and lets the sheet show a preview of the file.
        send.clipData = ClipData.newUri(context.contentResolver, file.name, uri)
        return launch(context, send)
    }

    /**
     * What to share for a message that isn't a file: its text, a location as
     * a map link, or a poll as its question and options. Null for files.
     */
    fun textFor(body: MessageBody): String? = when (body) {
        is MessageBody.Text -> body.body
        is MessageBody.Location -> locationText(body)
        is MessageBody.Poll -> buildString {
            append("📊 ").append(body.question)
            body.options.forEach { append("\n• ").append(it.text) }
        }
        else -> null
    }

    private fun locationText(body: MessageBody.Location): String {
        val point = body.point
        val label = body.description?.takeIf { it.isNotBlank() }
        if (point == null) return listOfNotNull(label, body.geoUri).joinToString("\n")
        val lat = String.format(Locale.ROOT, "%.6f", point.latitude)
        val lon = String.format(Locale.ROOT, "%.6f", point.longitude)
        val link = "https://www.openstreetmap.org/?mlat=$lat&mlon=$lon#map=17/$lat/$lon"
        return listOfNotNull(label, link).joinToString("\n")
    }

    private fun launch(context: Context, send: Intent): Boolean {
        val chooser = Intent.createChooser(send, null)
        // Chooser needs the grant too, or Android 10+ can't preview the file.
        if (send.clipData != null) {
            chooser.clipData = send.clipData
            chooser.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        // Start from the Activity when we can: a chooser launched as a new
        // task from a non-Activity context can be dropped by some launchers.
        val activity = context.findActivity()
        if (activity == null) chooser.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return runCatching { (activity ?: context).startActivity(chooser) }
            .onFailure { Log.w(TAG, "Couldn't open the share sheet", it) }
            .isSuccess
    }

    private fun uriFor(context: Context, file: File): Uri =
        FileProvider.getUriForFile(context, "${context.packageName}.files", file)
}

private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}

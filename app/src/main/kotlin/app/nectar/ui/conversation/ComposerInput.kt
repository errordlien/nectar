package app.nectar.ui.conversation

import android.content.ContentResolver
import android.net.Uri
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.content.ReceiveContentListener
import androidx.compose.foundation.content.TransferableContent
import androidx.compose.foundation.content.consume
import androidx.compose.foundation.text.input.InputTransformation
import androidx.compose.foundation.text.input.TextFieldBuffer
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import app.nectar.core.matrix.util.Emoticons
import kotlin.reflect.KProperty

/** Lets the composer read and set its field's text like a plain `var`. */
internal class FieldText(private val state: TextFieldState) {
    operator fun getValue(owner: Any?, property: KProperty<*>): String = state.text.toString()

    operator fun setValue(owner: Any?, property: KProperty<*>, value: String) {
        state.setTextAndPlaceCursorAtEnd(value)
    }
}

/** Turns `:P ` into an emoji as the space is typed. */
@OptIn(ExperimentalFoundationApi::class)
internal object EmoticonTransformation : InputTransformation {
    override fun TextFieldBuffer.transformInput() {
        val typed = asCharSequence().toString()
        val converted = Emoticons.afterEdit(originalText.toString(), typed) ?: return
        // Replace only the emoticon, so the cursor stays where it was typed.
        val shortest = minOf(typed.length, converted.length)
        var start = 0
        while (start < shortest && typed[start] == converted[start]) start++
        var tail = 0
        while (tail < shortest - start && typed[typed.length - 1 - tail] == converted[converted.length - 1 - tail]) tail++
        replace(start, typed.length - tail, converted.substring(start, converted.length - tail))
    }
}

/**
 * Takes files put into the message box: GIFs, stickers and pictures from the
 * keyboard (Gboard, Samsung…), pasted ones, and ones dragged in. Text is left
 * for the box itself.
 *
 * [onFile] gets the file, its type as declared by the sender, and an object to
 * hold on to until the file is read (letting go of it revokes the keyboard's
 * permission). It returns false to refuse the file.
 */
@OptIn(ExperimentalFoundationApi::class)
internal class FileReceiver(
    private val onFile: (uri: Uri, declaredType: String?, permission: Any) -> Boolean,
) : ReceiveContentListener {
    override fun onReceive(transferableContent: TransferableContent): TransferableContent? {
        val description = transferableContent.clipMetadata.clipDescription
        val declaredType = (0 until description.mimeTypeCount)
            .map { description.getMimeType(it) }
            .firstOrNull { '*' !in it && !it.startsWith("text/") }
        return transferableContent.consume { item ->
            val uri = item.uri
            // Copied text can carry a link beside it; that's still text.
            uri != null && item.text == null && uri.scheme == ContentResolver.SCHEME_CONTENT &&
                onFile(uri, declaredType, transferableContent)
        }
    }
}

package app.nectar.desktop.ui

import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.window.DialogProperties

/*
 * Dialogs and menus that stay visible during a call.
 *
 * The call page is a real Windows window inside Nectar's (see CallWebView), so
 * it covers anything Compose draws, dialogs included. While one of these is
 * open, the call steps aside; it goes on, just out of sight. Same names as
 * Material's, so use these instead of importing those.
 */

/** Counts what's open on top of the window. */
object Overlays {
    private var open by mutableIntStateOf(0)

    val any: Boolean get() = open > 0

    @Composable
    fun Shown() = DisposableEffect(Unit) {
        open++
        onDispose { open-- }
    }
}

@Composable
fun AlertDialog(
    onDismissRequest: () -> Unit,
    confirmButton: @Composable () -> Unit,
    modifier: Modifier = Modifier,
    dismissButton: @Composable (() -> Unit)? = null,
    icon: @Composable (() -> Unit)? = null,
    title: @Composable (() -> Unit)? = null,
    text: @Composable (() -> Unit)? = null,
) {
    Overlays.Shown()
    androidx.compose.material3.AlertDialog(
        onDismissRequest = onDismissRequest,
        confirmButton = confirmButton,
        modifier = modifier,
        dismissButton = dismissButton,
        icon = icon,
        title = title,
        text = text,
    )
}

@Composable
fun Dialog(onDismissRequest: () -> Unit, properties: DialogProperties = DialogProperties(), content: @Composable () -> Unit) {
    Overlays.Shown()
    androidx.compose.ui.window.Dialog(onDismissRequest = onDismissRequest, properties = properties, content = content)
}

@Composable
fun DropdownMenu(
    expanded: Boolean,
    onDismissRequest: () -> Unit,
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit,
) {
    if (expanded) Overlays.Shown()
    androidx.compose.material3.DropdownMenu(
        expanded = expanded,
        onDismissRequest = onDismissRequest,
        modifier = modifier,
        content = content,
    )
}

package app.nectar.desktop.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.window.WindowDraggableArea
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ScreenShare
import androidx.compose.material.icons.filled.Mouse
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.WindowPosition
import androidx.compose.ui.window.rememberWindowState
import app.nectar.core.matrix.calls.MyShare
import app.nectar.core.matrix.calls.ScreenSharing
import app.nectar.core.matrix.calls.ShareSource
import app.nectar.core.matrix.calls.ShareViewer
import app.nectar.desktop.DesktopCalls
import app.nectar.desktop.calls.ScreenTools
import app.nectar.desktop.thing
import kotlinx.coroutines.delay

/**
 * While you share your screen: a small bar on top of everything, and the
 * drawings over what you share. Neither is in the picture others get.
 */
@Composable
fun ShareWindows(calls: DesktopCalls, icon: Painter) {
    val call by calls.current.collectAsState()
    val sharing = call?.sharing ?: return
    val share = sharing.mine.collectAsState().value ?: return
    key(sharing, share.source) {
        var pen by remember { mutableStateOf(false) }
        var bar by remember { mutableStateOf<java.awt.Window?>(null) }
        val overlay = remember {
            share.source.thing()?.takeIf { ScreenTools.isAvailable }?.let { thing ->
                // The bar has to stay in reach, above the drawings.
                DrawingOverlay(thing, sharing::draw, onShown = { bar?.toFront() })
            }
        }
        DisposableEffect(overlay) { onDispose { overlay?.close() } }
        LaunchedEffect(overlay) { sharing.strokes.collect { overlay?.show(it) } }
        LaunchedEffect(overlay, pen) { overlay?.setPen(pen) }

        var choosing by remember { mutableStateOf(false) }
        val state = rememberWindowState(size = DpSize(BAR_WIDTH, BAR_HEIGHT), position = WindowPosition(Alignment.TopCenter))
        LaunchedEffect(share, choosing) { state.size = DpSize(BAR_WIDTH, barHeight(share, choosing)) }
        Window(
            onCloseRequest = {},
            title = "Sharing your screen",
            icon = icon,
            state = state,
            undecorated = true,
            resizable = false,
            // Clicking it leaves the keyboard with the program you're showing.
            focusable = false,
            alwaysOnTop = true,
        ) {
            LaunchedEffect(window) {
                bar = window
                ScreenTools.leaveOutOfCapture(window)
            }
            NectarTheme {
                WindowDraggableArea {
                    ShareBar(
                        share = share,
                        sharing = sharing,
                        pen = pen.takeIf { overlay != null },
                        onPen = { pen = it },
                        choosing = choosing,
                        onChoosing = { choosing = it },
                    )
                }
            }
        }
    }
}

@Composable
internal fun ShareBar(
    share: MyShare,
    sharing: ScreenSharing,
    /** Null when you can't draw on it yourself. */
    pen: Boolean?,
    onPen: (Boolean) -> Unit,
    choosing: Boolean,
    onChoosing: (Boolean) -> Unit,
) {
    val controller = share.controller
    val drawn by sharing.strokes.collectAsState()
    Surface(
        Modifier.fillMaxSize(),
        border = BorderStroke(2.dp, if (controller != null) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary),
    ) {
        Column(Modifier.padding(horizontal = 12.dp, vertical = 6.dp)) {
            BarRow {
                Icon(Icons.AutoMirrored.Filled.ScreenShare, null, Modifier.size(20.dp))
                BarText("You're sharing ${nameOf(share.source)}", Modifier.weight(1f))
                if (pen != null) FilterChip(pen, { onPen(!pen) }, { Text("Draw") })
                FilterChip(share.drawing, { sharing.setDrawing(!share.drawing) }, { Text("Others can draw") })
                if (drawn.isNotEmpty()) TextButton(onClick = sharing::clear) { Text("Clear") }
                Button(onClick = sharing::stopSharing, colors = stopColors()) { Text("Stop sharing") }
            }
            val asking = share.asking
            when {
                asking != null -> key(asking.device) { Question(asking, sharing) }
                controller != null -> BarRow {
                    Icon(Icons.Default.Mouse, null, Modifier.size(20.dp), tint = MaterialTheme.colorScheme.error)
                    BarText("${controller.name} controls your mouse and keyboard", Modifier.weight(1f))
                    Button(onClick = sharing::stopControl, colors = stopColors()) { Text("Take it back (Ctrl+Shift+F12)") }
                }
                share.control == MyShare.Control.NotEncrypted -> BarHint("Giving control needs an encrypted chat, and this one isn't.")
                share.control == MyShare.Control.Unsupported -> BarHint("Nobody can control this. To allow it, share a screen or a window.")
                share.viewers.isEmpty() -> BarHint("Drawing and control work for people who joined with Nectar. Nobody has yet.")
                choosing -> Column(Modifier.verticalScroll(rememberScrollState())) {
                    share.viewers.forEach { viewer ->
                        BarRow {
                            BarText(viewer.name, Modifier.weight(1f))
                            Button(onClick = {
                                onChoosing(false)
                                sharing.giveControl(viewer)
                            }) { Text("Give control") }
                        }
                    }
                    TextButton(onClick = { onChoosing(false) }) { Text("Cancel") }
                }
                else -> BarRow {
                    BarText("Someone else can use your mouse and keyboard, if you let them.", Modifier.weight(1f))
                    OutlinedButton(onClick = { onChoosing(true) }) { Text("Give control…") }
                }
            }
        }
    }
}

/** Someone asks for control. Says what saying yes means. */
@Composable
private fun Question(asking: ShareViewer, sharing: ScreenSharing) {
    // It can pop up right under a click meant for something else.
    var ready by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        delay(READY_AFTER_MS)
        ready = true
    }
    Column(Modifier.padding(top = 4.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
        BarText("Let ${asking.name} control your PC?", style = MaterialTheme.typography.titleMedium)
        Text(
            // Anyone can pick any name, so the Matrix id is there too.
            "${asking.device.userId} can then click and type in what you share, but not in Nectar. " +
                "Use your mouse to pause them, or press Ctrl+Shift+F12 to stop.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End)) {
            TextButton(onClick = { sharing.allow(asking) }, enabled = ready) { Text("Allow control") }
            Button(onClick = { sharing.refuse(asking) }, enabled = ready) { Text("Don't allow") }
        }
    }
}

@Composable
private fun BarRow(content: @Composable androidx.compose.foundation.layout.RowScope.() -> Unit) {
    Row(
        Modifier.fillMaxWidth().height(ROW_HEIGHT),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        content = content,
    )
}

@Composable
private fun BarText(text: String, modifier: Modifier = Modifier, style: androidx.compose.ui.text.TextStyle = MaterialTheme.typography.bodyMedium) {
    Text(text, modifier, style = style, maxLines = 1, overflow = TextOverflow.Ellipsis)
}

@Composable
private fun BarHint(text: String) = BarRow {
    Text(text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable
private fun stopColors() = ButtonDefaults.buttonColors(
    containerColor = MaterialTheme.colorScheme.error,
    contentColor = MaterialTheme.colorScheme.onError,
)

private fun nameOf(source: ShareSource): String = when (source.kind) {
    ShareSource.Kind.Window -> source.thing()?.let(ScreenTools::titleOf)?.let { "“$it”" } ?: "a window"
    ShareSource.Kind.Tab -> "a browser tab"
    else -> "your whole screen"
}

internal fun barHeight(share: MyShare, choosing: Boolean): Dp = when {
    share.asking != null -> BAR_HEIGHT + 56.dp
    choosing && share.controller == null && share.viewers.isNotEmpty() -> BAR_HEIGHT + ROW_HEIGHT * minOf(share.viewers.size, 5)
    else -> BAR_HEIGHT
}

private val BAR_WIDTH = 720.dp
private val ROW_HEIGHT = 46.dp
private val BAR_HEIGHT = 108.dp
private const val READY_AFTER_MS = 700L

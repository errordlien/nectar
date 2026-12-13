package app.nectar.ui.components

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/*
 * Window-size and inset helpers, so every screen adapts the same way.
 *
 * The app draws edge to edge (MainActivity.enableEdgeToEdge). Rules:
 * - Every screen is a Scaffold with a TopAppBar: both pad for the status bar,
 *   navigation bar and keyboard themselves. Don't add statusBarsPadding on top.
 * - A parent that pads for an inset must consume it (consumeWindowInsets),
 *   or children pad for it again; a parent that consumes an inset must pad for it,
 *   or children draw under the system bars.
 * - Sideways display cutouts (landscape) are padded once, at the root: [cutoutPadding].
 * - Text sizes come from the phone's font size setting, so nothing that holds
 *   text has a fixed height, and long content scrolls.
 */

/** Material 3 window size breakpoints (dp), the same ones WindowSizeClass uses. */
private const val MEDIUM_WIDTH_DP = 600

/** Wider than a phone held upright: tablets, foldables open, phones in landscape. */
@Composable
fun isWideWindow(): Boolean = with(LocalDensity.current) {
    LocalWindowInfo.current.containerSize.width.toDp() >= MEDIUM_WIDTH_DP.dp
}

/** Short window: a phone in landscape. Hide or shrink non-essential chrome. */
@Composable
fun isShortWindow(): Boolean = with(LocalDensity.current) {
    LocalWindowInfo.current.containerSize.height.toDp() < 480.dp
}

/** Widest a column of text or settings rows should get before it's hard to read. */
val ReadableWidth: Dp = 720.dp

/**
 * Fills the width on phones; on wide windows caps the content at [max] and
 * centres it, like Element X and Signal do on tablets.
 */
fun Modifier.readableWidth(max: Dp = ReadableWidth): Modifier =
    fillMaxWidth()
        .wrapContentWidth(Alignment.CenterHorizontally)
        .widthIn(max = max)
        .fillMaxWidth()

/** Keeps content clear of a camera cutout on the left or right (landscape). */
@Composable
fun Modifier.cutoutPadding(): Modifier =
    windowInsetsPadding(WindowInsets.displayCutout.only(WindowInsetsSides.Horizontal))

/**
 * A bottom sheet whose content scrolls, so it still fits with a large font size
 * or in landscape. Material's sheet pads for the navigation bar itself.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ScrollingSheet(onDismiss: () -> Unit, content: @Composable ColumnScope.() -> Unit) {
    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()), content = content)
    }
}

/** A chat timeline can use a bit more width than a settings list. */
val ConversationWidth: Dp = 840.dp

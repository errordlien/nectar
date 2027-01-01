package app.nectar.desktop.ui

import androidx.compose.animation.core.animateDpAsState
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.TooltipArea
import androidx.compose.foundation.TooltipPlacement
import androidx.compose.foundation.VerticalScrollbar
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.rememberScrollbarAdapter
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Keyboard
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.Badge
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.dp
import app.nectar.core.matrix.contacts.Network
import app.nectar.core.matrix.profiles.ProfileEntry

/** Unread chats on one network (or all), for the rail's badges. */
data class RailCount(val unread: Int, val mentions: Int)

/**
 * The far-left column, Discord-style: Nectar ("all networks") at the top,
 * then one round logo button per network you have chats on, then your spaces
 * as squares, each part under its own heading. The picked one gets a pill on
 * its left edge; hovering shows its name. Tools sit at the bottom.
 */
@Composable
fun NetworkRail(
    profiles: List<ProfileEntry>,
    onSelectProfile: (ProfileEntry) -> Unit,
    onManageProfiles: () -> Unit,
    onAddProfile: () -> Unit,
    networks: List<Network>,
    selected: Network?,
    /** False while a space is picked instead of a network. */
    networkPicked: Boolean,
    counts: Map<Network?, RailCount>,
    signingOut: Boolean,
    onSelect: (Network?) -> Unit,
    /** The network whose groups show under it. */
    openNetwork: Network?,
    /** The groups a network's bridge keeps, and your accounts if it has several. */
    groups: @Composable (Network) -> Unit,
    /** What goes under the networks: your spaces. */
    spaces: @Composable () -> Unit,
    onQuickSwitch: () -> Unit,
    onShowScheduled: () -> Unit,
    onShowShortcuts: () -> Unit,
    onVerify: () -> Unit,
    /** Null when they already are. */
    onEncryptStorage: (() -> Unit)?,
    onShowNotifications: () -> Unit,
    onShowSettings: () -> Unit,
    onShowGeneral: () -> Unit,
    /** Null when the server doesn't run Honeycomb. */
    onShowBridges: (() -> Unit)?,
    onShowUpdates: () -> Unit,
    onSignOut: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier.width(72.dp).fillMaxHeight().background(MaterialTheme.colorScheme.surfaceContainerHighest),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        // One profile has nothing to switch to; Settings has the way to add another.
        if (profiles.size > 1) ProfileButton(profiles, onSelectProfile, onManageProfiles, onAddProfile)
        val scroll = rememberScrollState()
        Box(Modifier.weight(1f).fillMaxWidth()) {
            Column(
                Modifier.fillMaxWidth().verticalScroll(scroll).padding(vertical = 10.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                RailButton(
                    label = "All networks  (Ctrl+0)",
                    selected = networkPicked && selected == null,
                    count = counts[null],
                    onClick = { onSelect(null) },
                ) { shape ->
                    Box(Modifier.size(48.dp).clip(shape).background(MaterialTheme.colorScheme.primaryContainer), contentAlignment = Alignment.Center) {
                        Image(painterResource("nectar.png"), contentDescription = "All networks", modifier = Modifier.size(34.dp))
                    }
                }
                RailHeading("Networks")
                networks.forEachIndexed { i, n ->
                    val hint = if (i < 9) "  (Ctrl+${i + 1})" else ""
                    NetworkWithGroups(open = n == openNetwork, groups = { groups(n) }) {
                        RailButton(
                            label = n.label + hint,
                            selected = networkPicked && selected == n,
                            count = counts[n],
                            onClick = { onSelect(n) },
                        ) { shape -> NetworkIcon(n, size = 48.dp, modifier = Modifier.clip(shape), shape = shape) }
                    }
                }
                RailHeading("Spaces")
                spaces()
            }
            VerticalScrollbar(
                adapter = rememberScrollbarAdapter(scroll),
                modifier = Modifier.align(Alignment.CenterEnd).fillMaxHeight(),
            )
        }
        HorizontalDivider(Modifier.width(32.dp))
        Column(
            Modifier.padding(vertical = 8.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            UpdateRailButton(onShowUpdates)
            ToolButton(Icons.Default.Search, "Jump to a chat  (Ctrl+K)", onQuickSwitch)
            ToolButton(Icons.Default.Schedule, "Scheduled messages", onShowScheduled)
            ToolButton(Icons.Default.Keyboard, "Keyboard shortcuts  (Ctrl+/)", onShowShortcuts)
            var menu by remember { mutableStateOf(false) }
            Box {
                ToolButton(Icons.Default.Settings, "Settings", onClick = { menu = true })
                DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                    DropdownMenuItem(text = { Text("Profiles") }, onClick = { menu = false; onManageProfiles() })
                    DropdownMenuItem(text = { Text("Verify this PC") }, onClick = { menu = false; onVerify() })
                    onEncryptStorage?.let { encrypt ->
                        DropdownMenuItem(text = { Text("Encrypt messages on this PC") }, onClick = { menu = false; encrypt() })
                    }
                    DropdownMenuItem(text = { Text("General") }, onClick = { menu = false; onShowGeneral() })
                    DropdownMenuItem(text = { Text("Notifications") }, onClick = { menu = false; onShowNotifications() })
                    DropdownMenuItem(text = { Text("Sending, emoji and GIFs") }, onClick = { menu = false; onShowSettings() })
                    onShowBridges?.let { show -> DropdownMenuItem(text = { Text("Bridges") }, onClick = { menu = false; show() }) }
                    DropdownMenuItem(text = { Text("Updates") }, onClick = { menu = false; onShowUpdates() })
                    DropdownMenuItem(
                        text = { Text(if (signingOut) "Signing out…" else "Sign out") },
                        enabled = !signingOut,
                        onClick = { menu = false; onSignOut() },
                    )
                }
            }
        }
    }
}

/** Names a part of the rail, with a line above it. */
@Composable
private fun RailHeading(text: String) {
    Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(6.dp)) {
        HorizontalDivider(Modifier.width(32.dp))
        Text(
            text,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            softWrap = false,
        )
    }
}

/** A network's button, with its groups below it on one backdrop while it's [open]. */
@Composable
private fun NetworkWithGroups(open: Boolean, groups: @Composable () -> Unit, button: @Composable () -> Unit) {
    Box {
        if (open) {
            Box(
                Modifier.matchParentSize().padding(horizontal = 8.dp).clip(RoundedCornerShape(28.dp))
                    .background(MaterialTheme.colorScheme.surfaceContainerLow),
            )
        }
        Column(
            Modifier.padding(vertical = if (open) 4.dp else 0.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            button()
            if (open) groups()
        }
    }
}

/** [square] buttons are spaces and groups; round ones are networks, and only turn squarer when picked. */
@Composable
internal fun RailButton(
    label: String,
    selected: Boolean,
    count: RailCount?,
    onClick: () -> Unit,
    size: Dp = 48.dp,
    square: Boolean = false,
    icon: @Composable (RoundedCornerShape) -> Unit,
) {
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    val corner by animateDpAsState(if (square) size / 4 else if (selected || hovered) size / 3 else size / 2)
    val unread = (count?.unread ?: 0) > 0
    val pill by animateDpAsState(
        when {
            selected -> size - 8.dp
            hovered -> 20.dp
            unread -> 8.dp
            else -> 0.dp
        },
    )
    Box(Modifier.fillMaxWidth().height(size), contentAlignment = Alignment.Center) {
        // Selection pill on the left edge.
        Box(
            Modifier
                .align(Alignment.CenterStart)
                .width(4.dp)
                .height(pill)
                .clip(RoundedCornerShape(topEnd = 4.dp, bottomEnd = 4.dp))
                .background(MaterialTheme.colorScheme.onSurface),
        )
        RailTooltip(label) {
            Box(
                Modifier
                    .size(size)
                    .hoverable(interaction)
                    .pointerHoverIcon(PointerIcon.Hand)
                    .clickable(interactionSource = interaction, indication = null, onClick = onClick),
            ) {
                // Only the logo is cut to the button's shape: the badge hangs over its corner.
                Box(Modifier.clip(RoundedCornerShape(corner))) { icon(RoundedCornerShape(corner)) }
                val badge = Modifier.align(Alignment.BottomEnd).offset(x = 5.dp, y = 4.dp)
                when {
                    count == null -> Unit
                    count.mentions > 0 -> RailBadge("@${countLabel(count.mentions)}", badge)
                    count.unread > 0 -> RailBadge(countLabel(count.unread), badge)
                }
            }
        }
    }
}

/** A count with a rim in the rail's colour, so it reads as sitting on top of the logo. */
@Composable
private fun RailBadge(label: String, modifier: Modifier) {
    Box(modifier.background(MaterialTheme.colorScheme.surfaceContainerHighest, CircleShape).padding(2.dp)) {
        Badge { Text(label, maxLines = 1, softWrap = false) }
    }
}

@Composable
internal fun ToolButton(
    icon: ImageVector,
    label: String,
    onClick: () -> Unit,
    tint: Color = MaterialTheme.colorScheme.onSurfaceVariant,
) {
    RailTooltip(label) {
        Box(
            Modifier
                .size(40.dp)
                .clip(RoundedCornerShape(12.dp))
                .pointerHoverIcon(PointerIcon.Hand)
                .clickable(onClick = onClick),
            contentAlignment = Alignment.Center,
        ) {
            Icon(icon, contentDescription = label, tint = tint)
        }
    }
}

/** A name bubble to the right of a rail button, like Discord's server names. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun RailTooltip(label: String, content: @Composable () -> Unit) {
    TooltipArea(
        tooltip = {
            Surface(
                shape = RoundedCornerShape(8.dp),
                color = MaterialTheme.colorScheme.inverseSurface,
                shadowElevation = 4.dp,
            ) {
                Text(
                    label,
                    color = MaterialTheme.colorScheme.inverseOnSurface,
                    style = MaterialTheme.typography.labelLarge,
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                )
            }
        },
        delayMillis = 250,
        tooltipPlacement = TooltipPlacement.ComponentRect(
            anchor = Alignment.CenterEnd,
            alignment = Alignment.CenterEnd,
            offset = DpOffset(10.dp, 0.dp),
        ),
        content = content,
    )
}

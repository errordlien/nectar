package app.nectar.desktop.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Badge
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.nectar.core.matrix.MatrixSession
import app.nectar.core.matrix.contacts.ChatListItem
import app.nectar.core.matrix.contacts.ChatListOrdering
import app.nectar.core.matrix.contacts.Network

/** Chats whose name (yours for them, or their network's) matches [query]: names starting with it first, then word starts, then anywhere. */
internal fun quickSwitchMatches(items: List<ChatListItem>, query: String, limit: Int = 12): List<ChatListItem> {
    val q = query.trim().lowercase()
    if (q.isEmpty()) {
        // Nothing typed: unread chats first, then the most recent.
        return (items.filter { it.hasUnread } + items.filterNot { it.hasUnread }).take(limit)
    }
    fun rank(name: String): Int? {
        val n = name.lowercase()
        return when {
            n.startsWith(q) -> 0
            n.split(' ', '-', '_', '.').any { it.startsWith(q) } -> 1
            q in n -> 2
            else -> null
        }
    }
    return items.mapNotNull { item -> listOfNotNull(rank(item.name), item.person?.let { rank(it.networkName) }).minOrNull()?.let { it to item } }
        .sortedBy { it.first } // stable: keeps recency order within a rank
        .map { it.second }
        .take(limit)
}

/** Ctrl+K: type part of a name, arrows to move, Enter to open. */
@Composable
fun QuickSwitcher(
    items: List<ChatListItem>,
    session: MatrixSession,
    onOpen: (ChatListItem) -> Unit,
    onDismiss: () -> Unit,
    title: String = "Jump to a chat",
    /** What Enter does, for the hint line: "open", "send"… */
    action: String = "open",
) {
    var query by remember { mutableStateOf("") }
    var index by remember { mutableStateOf(0) }
    val matches = remember(items, query) { quickSwitchMatches(items, query) }
    val focus = remember { FocusRequester() }
    val listState = rememberLazyListState()
    LaunchedEffect(Unit) { focus.requestFocus() }
    LaunchedEffect(matches) { index = 0 }
    LaunchedEffect(index) { if (matches.isNotEmpty()) listState.animateScrollToItem(index) }

    Dialog(onDismissRequest = onDismiss) {
        Surface(shape = RoundedCornerShape(16.dp), tonalElevation = 6.dp, shadowElevation = 12.dp, modifier = Modifier.width(520.dp)) {
            Column(Modifier.padding(16.dp)) {
                Text(title, style = MaterialTheme.typography.titleMedium)
                Spacer(Modifier.padding(4.dp))
                OutlinedTextField(
                    value = query,
                    onValueChange = { query = it },
                    placeholder = { Text("Who or which group?") },
                    leadingIcon = { Icon(Icons.Default.Search, contentDescription = null) },
                    singleLine = true,
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .focusRequester(focus)
                        .onPreviewKeyEvent { e ->
                            if (e.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                            when (e.key) {
                                Key.DirectionDown -> { if (matches.isNotEmpty()) index = (index + 1) % matches.size; true }
                                Key.DirectionUp -> { if (matches.isNotEmpty()) index = (index - 1 + matches.size) % matches.size; true }
                                Key.Enter, Key.NumPadEnter -> { matches.getOrNull(index)?.let(onOpen); true }
                                Key.Escape -> { onDismiss(); true }
                                else -> false
                            }
                        },
                )
                Spacer(Modifier.padding(4.dp))
                if (matches.isEmpty()) {
                    Text(
                        "No chat called \"$query\" is loaded yet.",
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(8.dp),
                    )
                } else {
                    Text(
                        if (query.isBlank()) "Unread and recent" else "Matches",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                    )
                }
                LazyColumn(state = listState, modifier = Modifier.heightIn(max = 420.dp)) {
                    itemsIndexed(matches, key = { _, it -> it.key }) { i, item ->
                        SwitcherRow(item, session, highlighted = i == index, onClick = { onOpen(item) })
                    }
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End, verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        "↑↓ to move · Enter to $action · Esc to close",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.weight(1f),
                    )
                    TextButton(onClick = onDismiss) { Text("Close") }
                }
            }
        }
    }
}

@Composable
private fun SwitcherRow(item: ChatListItem, session: MatrixSession, highlighted: Boolean, onClick: () -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .background(if (highlighted) MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.surface)
            .clickable(onClick = onClick)
            .padding(horizontal = 8.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Avatar(item.name, item.avatarUrl, session.media, size = 32.dp)
        Spacer(Modifier.width(10.dp))
        Text(
            item.name,
            fontWeight = if (item.hasUnread) FontWeight.Bold else FontWeight.Normal,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        ChatListOrdering.networks(item, session.userId).filter { it != Network.Matrix }.distinct().take(3).forEach { n ->
            Spacer(Modifier.width(4.dp))
            NetworkIcon(n, size = 18.dp)
        }
        if (item.unreadMessages > 0 && !item.primary.isMuted) {
            Spacer(Modifier.width(6.dp))
            Badge { Text(countLabel(item.unreadMessages)) }
        }
    }
}

/** Ctrl+/: what the keyboard can do. */
@Composable
fun ShortcutsDialog(onDismiss: () -> Unit) {
    val rows = listOf(
        "Ctrl+K" to "Jump to a chat",
        "Ctrl+F" to "Search chats, contacts and messages",
        "Ctrl+Shift+F" to "Search the open chat",
        "Alt+↑ / Alt+↓" to "Previous / next chat",
        "Ctrl+0" to "All networks",
        "Ctrl+1 … Ctrl+9" to "Pick a network on the rail",
        "Enter" to "Send",
        "Shift+Enter" to "New line",
        "↑ in an empty message box" to "Edit your last message",
        "Esc" to "Cancel reply or edit",
        "← / → in a picture" to "Previous / next picture",
        "+ / - / 0 in a picture" to "Zoom in, out, or back to all of it",
        "Ctrl+/" to "This list",
    )
    Dialog(onDismissRequest = onDismiss) {
        Surface(shape = RoundedCornerShape(16.dp), tonalElevation = 6.dp, modifier = Modifier.width(460.dp)) {
            Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Keyboard shortcuts", style = MaterialTheme.typography.titleMedium)
                rows.forEach { (keys, what) ->
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Surface(shape = RoundedCornerShape(6.dp), color = MaterialTheme.colorScheme.surfaceVariant, modifier = Modifier.width(190.dp)) {
                            Text(keys, style = MaterialTheme.typography.labelLarge, modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp))
                        }
                        Spacer(Modifier.width(12.dp))
                        Text(what, style = MaterialTheme.typography.bodyMedium)
                    }
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    TextButton(onClick = onDismiss) { Text("Close") }
                }
            }
        }
    }
}

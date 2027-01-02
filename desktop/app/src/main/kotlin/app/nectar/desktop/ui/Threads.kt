package app.nectar.desktop.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Forum
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.nectar.core.matrix.MatrixSession
import app.nectar.core.matrix.contacts.Network
import app.nectar.core.matrix.timeline.ThreadSummary
import app.nectar.core.matrix.timeline.TimelineEntry
import app.nectar.core.matrix.timeline.summary
import app.nectar.ui.shared.formatListTimestamp
import app.nectar.ui.shared.formatTime
import app.nectar.ui.shared.repliesLabel

/** Under a message that started a thread. */
@Composable
internal fun ThreadChip(replies: Int, onClick: () -> Unit) {
    Row(
        Modifier.clip(RoundedCornerShape(8.dp)).clickable(onClickLabel = "Open thread", onClick = onClick).padding(horizontal = 8.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Icon(Icons.Default.Forum, contentDescription = null, modifier = Modifier.size(16.dp), tint = MaterialTheme.colorScheme.primary)
        Text(repliesLabel(replies), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
    }
}

/** Replies in a thread that came one after another, as one line in the chat. */
@Composable
internal fun ThreadActivityRow(session: MatrixSession, activity: TimelineEntry.ThreadActivity) {
    val open = LocalOpenThread.current
    val latest = activity.latest
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        modifier = Modifier.fillMaxWidth().padding(vertical = 3.dp).clip(RoundedCornerShape(12.dp))
            .clickable(enabled = open != null, onClickLabel = "Open thread") { open?.invoke(latest) },
    ) {
        Row(Modifier.padding(horizontal = 12.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Icon(Icons.Default.Forum, contentDescription = "Thread", modifier = Modifier.size(16.dp), tint = MaterialTheme.colorScheme.primary)
            Avatar(latest.senderName ?: latest.senderId, latest.senderAvatarUrl, session.media, size = 20.dp)
            Text(
                "${if (latest.isOwn) "You" else latest.senderName ?: latest.senderId}: ${latest.body.summary()}",
                style = MaterialTheme.typography.bodySmall,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            Text(
                repliesLabel(activity.replies.size) + " in a thread · " + formatTime(latest.timestampMillis),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
            )
        }
    }
}

@Composable
internal fun ThreadHeader(title: String, onBack: (() -> Unit)?, onClose: () -> Unit) {
    Row(Modifier.fillMaxWidth().padding(start = if (onBack == null) 16.dp else 4.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        if (onBack != null) IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "All threads") }
        Text(title, style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
        IconButton(onClick = onClose) { Icon(Icons.Default.Close, contentDescription = "Close") }
    }
}

/** Every thread in the chat, the one with the newest reply first. */
@Composable
internal fun ThreadListPanel(
    session: MatrixSession,
    rooms: List<Pair<String, Network?>>,
    onOpen: (OpenThread) -> Unit,
    onClose: () -> Unit,
    modifier: Modifier,
) {
    // Linked rooms reorder with every message; only start again when the set changes.
    val list = remember(session, rooms.toMap()) { session.threads(rooms) }
    DisposableEffect(list) { onDispose { list.close() } }
    val state by list.state.collectAsState()
    Column(modifier.fillMaxHeight()) {
        ThreadHeader("Threads", onBack = null, onClose)
        HorizontalDivider()
        LazyColumn(Modifier.fillMaxSize()) {
            items(state.threads, key = { "${it.roomId}|${it.rootEventId}" }) { thread ->
                ThreadSummaryRow(session, thread, onClick = { onOpen(OpenThread(thread.roomId, thread.network, thread.rootEventId)) })
            }
            item {
                state.error?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(16.dp)) }
                when {
                    state.isLoading -> Hint("Loading threads…")
                    state.error != null -> TextButton(onClick = list::loadMore, modifier = Modifier.padding(horizontal = 8.dp)) { Text("Try again") }
                    state.hasMore -> TextButton(onClick = list::loadMore, modifier = Modifier.padding(horizontal = 8.dp)) { Text("Show older threads") }
                    state.threads.isEmpty() -> Hint("No threads in this chat yet.")
                }
            }
        }
    }
}

@Composable
private fun ThreadSummaryRow(session: MatrixSession, thread: ThreadSummary, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = 16.dp, vertical = 10.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Box {
            Avatar(thread.startedBy, thread.startedByAvatarUrl, session.media, size = 32.dp)
            thread.network?.let { NetworkIcon(it, size = 14.dp, modifier = Modifier.align(Alignment.BottomEnd)) }
        }
        Column(Modifier.weight(1f)) {
            Text(thread.startedBy, style = MaterialTheme.typography.labelLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(thread.text, style = MaterialTheme.typography.bodyMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
            thread.latestText?.let {
                Text(
                    "${thread.latestBy}: $it",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Text(
                "${repliesLabel(thread.replies)} · ${formatListTimestamp(thread.timestampMillis)}",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.primary,
            )
        }
    }
}

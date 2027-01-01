package app.nectar.ui.conversation

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.outlined.Forum
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.nectar.core.matrix.MatrixSession
import app.nectar.core.matrix.contacts.Network
import app.nectar.core.matrix.timeline.ThreadSummary
import app.nectar.core.matrix.timeline.TimelineEntry
import app.nectar.core.matrix.timeline.summary
import app.nectar.ui.components.NetworkBadge
import app.nectar.ui.components.readableWidth
import app.nectar.ui.formatListTimestamp
import app.nectar.ui.formatTime
import app.nectar.ui.media.Avatar

internal fun repliesLabel(count: Int) = if (count == 1) "1 reply" else "$count replies"

/** Under a message that started a thread. */
@Composable
internal fun ThreadChip(replies: Int, onClick: () -> Unit) {
    Surface(shape = RoundedCornerShape(12.dp), color = MaterialTheme.colorScheme.surfaceContainerHighest, onClick = onClick, modifier = Modifier.padding(top = 2.dp)) {
        Row(Modifier.padding(horizontal = 10.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Icon(Icons.Outlined.Forum, contentDescription = "Thread", Modifier.size(16.dp), tint = MaterialTheme.colorScheme.primary)
            Text(repliesLabel(replies), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
        }
    }
}

/** Replies in a thread that came one after another, as one line in the chat. */
@Composable
internal fun ThreadActivityRow(activity: TimelineEntry.ThreadActivity, onClick: () -> Unit) {
    val latest = activity.latest
    Surface(
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        onClick = onClick,
        modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp),
    ) {
        Row(Modifier.padding(horizontal = 12.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Icon(Icons.Outlined.Forum, contentDescription = "Thread", Modifier.size(18.dp), tint = MaterialTheme.colorScheme.primary)
            Column(Modifier.weight(1f)) {
                Text(
                    "${if (latest.isOwn) "You" else latest.senderName ?: latest.senderId}: ${latest.body.summary()}",
                    style = MaterialTheme.typography.bodyMedium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    "${repliesLabel(activity.replies.size)} in a thread · ${formatTime(latest.timestampMillis)}",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

/** Every thread in a chat, the one with the newest reply first. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ThreadsScreen(
    session: MatrixSession,
    /** Every room the chat shows, with its network. */
    rooms: List<Pair<String, Network?>>,
    onBack: () -> Unit,
    onOpen: (roomId: String, rootEventId: String) -> Unit,
) {
    val list = remember(session, rooms) { session.threads(rooms) }
    DisposableEffect(list) { onDispose { list.close() } }
    val state by list.state.collectAsStateWithLifecycle()
    Scaffold(
        topBar = {
            TopAppBar(
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") } },
                title = { Text("Threads") },
            )
        },
    ) { padding ->
        LazyColumn(Modifier.padding(padding).fillMaxSize().readableWidth()) {
            items(state.threads, key = { "${it.roomId}|${it.rootEventId}" }) { thread ->
                ThreadSummaryRow(thread, onClick = { onOpen(thread.roomId, thread.rootEventId) })
            }
            item {
                Column(Modifier.fillMaxWidth().padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    state.error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                    when {
                        state.isLoading -> CircularProgressIndicator(Modifier.size(24.dp))
                        state.error != null -> TextButton(onClick = list::loadMore) { Text("Try again") }
                        state.hasMore -> TextButton(onClick = list::loadMore) { Text("Show older threads") }
                        state.threads.isEmpty() -> Text("No threads in this chat yet", color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
        }
    }
}

@Composable
private fun ThreadSummaryRow(thread: ThreadSummary, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = 24.dp, vertical = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Box {
            Avatar(thread.startedBy, thread.startedByAvatarUrl, size = 40.dp)
            thread.network?.let { Box(Modifier.align(Alignment.BottomEnd)) { NetworkBadge(it, size = 16.dp) } }
        }
        Column(Modifier.weight(1f)) {
            Text(thread.startedBy, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(thread.text, style = MaterialTheme.typography.bodyLarge, maxLines = 2, overflow = TextOverflow.Ellipsis)
            thread.latestText?.let {
                Text(
                    "${thread.latestBy}: $it",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Text(
                "${repliesLabel(thread.replies)} · ${formatListTimestamp(thread.timestampMillis)}",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.primary,
            )
        }
    }
}

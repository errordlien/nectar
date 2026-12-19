package app.nectar.desktop.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.AttachFile
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.PrimaryTabRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.nectar.core.matrix.MatrixSession
import app.nectar.core.matrix.contacts.ChatListItem
import app.nectar.core.matrix.rooms.RoomSummary
import app.nectar.core.matrix.timeline.AttachmentKind
import app.nectar.core.matrix.timeline.ConversationTimeline
import app.nectar.core.matrix.timeline.MessageBody
import app.nectar.core.matrix.timeline.SendState
import app.nectar.core.matrix.timeline.TextStyle
import app.nectar.core.matrix.timeline.TimelineEntry
import java.awt.FileDialog
import java.awt.Frame
import java.io.File
import java.net.URLConnection
import kotlinx.coroutines.launch

/**
 * The right-hand pane. A merged person can have chats on several networks;
 * tabs switch between them (a single merged timeline is still to come, as on
 * Android).
 */
@Composable
fun ConversationPane(session: MatrixSession, item: ChatListItem, onRoomChanged: (String?) -> Unit) {
    var roomIndex by remember(item.key) { mutableStateOf(0) }
    val room = item.rooms.getOrElse(roomIndex) { item.primary }
    LaunchedEffect(room.roomId) { onRoomChanged(room.roomId) }

    Column(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth().padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
            Avatar(item.name, item.avatarUrl, session.media, size = 40.dp)
            Spacer(Modifier.width(12.dp))
            Column {
                Text(item.name, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                item.network(room.roomId)?.let {
                    Text(it.label, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
                }
            }
        }
        if (item.rooms.size > 1) {
            PrimaryTabRow(selectedTabIndex = roomIndex.coerceAtMost(item.rooms.lastIndex)) {
                item.rooms.forEachIndexed { i, r ->
                    Tab(
                        selected = i == roomIndex,
                        onClick = { roomIndex = i },
                        text = { Text(item.network(r.roomId)?.label ?: r.name, maxLines = 1) },
                    )
                }
            }
        }
        HorizontalDivider()
        if (room.isInvite) {
            InvitePane(session, room)
        } else {
            RoomTimeline(session, room)
        }
    }
}

@Composable
private fun InvitePane(session: MatrixSession, room: RoomSummary) {
    val scope = rememberCoroutineScope()
    var busy by remember(room.roomId) { mutableStateOf(false) }
    var error by remember(room.roomId) { mutableStateOf<String?>(null) }
    Centered {
        Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text("You've been invited to ${room.name}.")
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                fun act(join: Boolean) {
                    busy = true
                    scope.launch {
                        runCatching {
                            session.roomController(room.roomId).use { if (join) it.join() else it.leave() }
                        }.onFailure { error = it.message }
                        busy = false
                    }
                }
                Button(onClick = { act(true) }, enabled = !busy) { Text("Accept") }
                OutlinedButton(onClick = { act(false) }, enabled = !busy) { Text("Decline") }
            }
            error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        }
    }
}

@Composable
private fun RoomTimeline(session: MatrixSession, room: RoomSummary) {
    var openError by remember(room.roomId) { mutableStateOf<String?>(null) }
    val conversation by produceState<ConversationTimeline?>(null, room.roomId) {
        val opened = runCatching { session.openConversation(room.roomId) }
            .onFailure { openError = it.message ?: "Couldn't open this chat." }
            .getOrNull()
        value = opened
        awaitDispose { opened?.close() }
    }
    val c = conversation
    when {
        c != null -> Column(Modifier.fillMaxSize()) {
            Timeline(session, c, Modifier.weight(1f))
            Composer(session, c, room.roomId)
        }
        openError != null -> Centered { Text(openError.orEmpty(), color = MaterialTheme.colorScheme.error) }
        else -> Centered { Text("Opening…", color = MaterialTheme.colorScheme.onSurfaceVariant) }
    }
}

@Composable
private fun Timeline(session: MatrixSession, conversation: ConversationTimeline, modifier: Modifier) {
    val entries by conversation.entries.collectAsState()
    val reachedStart by conversation.reachedStart.collectAsState()
    val typing by conversation.typing.collectAsState()
    // Newest at the bottom: a reversed list in a reverse layout sticks to the end.
    val reversed = remember(entries) { entries.asReversed() }
    val listState = rememberLazyListState()

    LaunchedEffect(conversation) { conversation.paginateBackwards() }
    LaunchedEffect(conversation, reversed.size) {
        snapshotFlow { listState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0 }
            .collect { last -> if (!reachedStart && last >= reversed.size - 5) conversation.paginateBackwards() }
    }
    LaunchedEffect(conversation, entries.lastOrNull()?.key) { conversation.markAsRead() }

    Column(modifier) {
        LazyColumn(
            state = listState,
            reverseLayout = true,
            modifier = Modifier.weight(1f).fillMaxWidth(),
            contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 16.dp, vertical = 8.dp),
        ) {
            items(reversed, key = { it.key }) { entry -> TimelineRow(session, conversation, entry) }
        }
        if (typing.isNotEmpty()) {
            Text(
                typing.joinToString { it.name } + if (typing.size == 1) " is typing…" else " are typing…",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 20.dp),
            )
        }
    }
}

@Composable
private fun TimelineRow(session: MatrixSession, conversation: ConversationTimeline, entry: TimelineEntry) {
    when (entry) {
        is TimelineEntry.DayDivider -> Text(
            formatDay(entry.timestampMillis),
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp),
            textAlign = TextAlign.Center,
        )
        is TimelineEntry.ReadMarker -> HorizontalDivider(Modifier.padding(vertical = 4.dp), color = MaterialTheme.colorScheme.primary)
        is TimelineEntry.TimelineStart -> Text(
            "Start of the conversation",
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp),
            textAlign = TextAlign.Center,
        )
        is TimelineEntry.Notice -> Text(
            entry.text,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.fillMaxWidth().padding(vertical = 2.dp),
            textAlign = TextAlign.Center,
        )
        is TimelineEntry.Message -> MessageBubble(session, conversation, entry)
    }
}

@Composable
private fun MessageBubble(session: MatrixSession, conversation: ConversationTimeline, message: TimelineEntry.Message) {
    val scope = rememberCoroutineScope()
    val own = message.isOwn
    Row(
        Modifier.fillMaxWidth().padding(vertical = 3.dp),
        horizontalArrangement = if (own) Arrangement.End else Arrangement.Start,
        verticalAlignment = Alignment.Bottom,
    ) {
        if (!own) {
            Avatar(message.senderName ?: message.senderId, message.senderAvatarUrl, session.media, size = 32.dp)
            Spacer(Modifier.width(8.dp))
        }
        Column(horizontalAlignment = if (own) Alignment.End else Alignment.Start, modifier = Modifier.widthIn(max = 560.dp)) {
            if (!own) {
                Text(
                    message.senderName ?: message.senderId,
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.primary,
                )
            }
            Surface(
                shape = RoundedCornerShape(16.dp),
                color = if (own) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceVariant,
            ) {
                Column(Modifier.padding(horizontal = 12.dp, vertical = 8.dp)) {
                    message.inReplyTo?.let { reply ->
                        Text(
                            "↪ ${reply.senderName ?: reply.senderId ?: ""}: ${reply.text ?: "…"}",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Spacer(Modifier.size(4.dp))
                    }
                    MessageContent(session, message.body)
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        val meta = buildString {
                            append(formatTime(message.timestampMillis))
                            if (message.isEdited) append(" · edited")
                            when (message.sendState) {
                                SendState.Sending -> append(" · sending")
                                SendState.Failed -> append(" · failed")
                                SendState.Sent -> if (own && message.readBy.isNotEmpty()) append(" · read")
                            }
                        }
                        Text(meta, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        if (message.sendState == SendState.Failed) {
                            TextButton(onClick = { scope.launch { runCatching { conversation.retrySend(message.id) } } }) { Text("Retry") }
                        }
                    }
                }
            }
            if (message.reactions.isNotEmpty()) {
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp), modifier = Modifier.padding(top = 2.dp)) {
                    message.reactions.forEach { r ->
                        Surface(
                            shape = RoundedCornerShape(12.dp),
                            color = if (r.reactedByMe) MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.surfaceVariant,
                            modifier = Modifier.clip(RoundedCornerShape(12.dp)).clickable {
                                scope.launch { runCatching { conversation.toggleReaction(message.id, r.key) } }
                            },
                        ) {
                            Text("${r.key} ${r.count}", modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp))
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun MessageContent(session: MatrixSession, body: MessageBody) {
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    when (body) {
        is MessageBody.Text -> SelectionContainer {
            Text(
                if (body.style == TextStyle.Emote) "* ${body.body}" else body.body,
                style = MaterialTheme.typography.bodyMedium,
                fontStyle = if (body.style == TextStyle.Notice) FontStyle.Italic else FontStyle.Normal,
            )
        }
        is MessageBody.Attachment -> AttachmentContent(session, body)
        is MessageBody.Voice -> Text("🎤 Voice message" + (body.durationMillis?.let { " (${it / 1000}s)" } ?: ""))
        is MessageBody.Location -> Text("📍 ${body.description ?: body.body}")
        is MessageBody.Poll -> Column {
            Text("📊 ${body.question}", style = MaterialTheme.typography.bodyMedium)
            body.options.forEach { o ->
                val votes = if (body.showResults) " (${o.votes})" else ""
                Text("${if (o.votedByMe) "●" else "○"} ${o.text}$votes", style = MaterialTheme.typography.bodySmall)
            }
            if (body.isEnded) Text("Poll ended", style = MaterialTheme.typography.labelSmall, color = muted)
        }
        MessageBody.Redacted -> Text("Message deleted", fontStyle = FontStyle.Italic, color = muted)
        is MessageBody.UnableToDecrypt -> Text("🔒 ${body.reason.explanation}", fontStyle = FontStyle.Italic, color = muted)
        is MessageBody.Unsupported -> Text(body.description, fontStyle = FontStyle.Italic, color = muted)
    }
}

@Composable
private fun AttachmentContent(session: MatrixSession, body: MessageBody.Attachment) {
    val scope = rememberCoroutineScope()
    var status by remember { mutableStateOf<String?>(null) }
    Column {
        if (body.kind == AttachmentKind.Image || body.kind == AttachmentKind.Sticker) {
            val density = LocalDensity.current
            val maxPx = with(density) { 320.dp.roundToPx() }
            val image = rememberMatrixImage(session.media, body.thumbnail ?: body.media, maxPx, maxPx)
            if (image != null) {
                Image(image, contentDescription = body.caption ?: body.filename, modifier = Modifier.sizeIn(maxWidth = 320.dp, maxHeight = 320.dp).clip(RoundedCornerShape(8.dp)))
            } else {
                Box(Modifier.size(200.dp, 140.dp).background(MaterialTheme.colorScheme.surface, RoundedCornerShape(8.dp)))
            }
        } else {
            Text("📎 ${body.filename}" + (body.sizeBytes?.let { " (${formatFileSize(it)})" } ?: ""))
        }
        body.caption?.let { Text(it, style = MaterialTheme.typography.bodyMedium) }
        Row(verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = {
                val target = chooseSaveFile(body.filename) ?: return@TextButton
                status = "Saving…"
                scope.launch {
                    status = runCatching { target.writeBytes(session.media.content(body.media)) }
                        .fold({ "Saved to ${target.name}" }, { "Couldn't save: ${it.message}" })
                }
            }) { Text("Save…") }
            status?.let { Text(it, style = MaterialTheme.typography.labelSmall) }
        }
    }
}

@Composable
private fun Composer(session: MatrixSession, conversation: ConversationTimeline, roomId: String) {
    val scope = rememberCoroutineScope()
    var draft by remember(roomId) { mutableStateOf("") }
    var error by remember(roomId) { mutableStateOf<String?>(null) }
    var scheduling by remember(roomId) { mutableStateOf(false) }

    fun send() {
        val text = draft.trim()
        if (text.isEmpty()) return
        draft = ""
        scope.launch {
            runCatching { conversation.sendText(text) }.onFailure {
                draft = text
                error = it.message ?: "Couldn't send."
            }
        }
    }

    Column(Modifier.fillMaxWidth().padding(12.dp)) {
        error?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
        Row(verticalAlignment = Alignment.Bottom) {
            IconButton(onClick = {
                val file = chooseOpenFile() ?: return@IconButton
                scope.launch {
                    val mime = URLConnection.guessContentTypeFromName(file.name)
                    val size = if (mime?.startsWith("image/") == true) imageSize(file) else null
                    runCatching { conversation.sendAttachment(file, mime, width = size?.first, height = size?.second) }
                        .onFailure { error = "Couldn't send ${file.name}: ${it.message}" }
                }
            }) { Icon(Icons.Default.AttachFile, contentDescription = "Attach a file") }
            OutlinedTextField(
                value = draft,
                onValueChange = {
                    draft = it
                    error = null
                },
                placeholder = { Text("Message (Enter to send, Shift+Enter for a new line)") },
                shape = RoundedCornerShape(20.dp),
                maxLines = 8,
                modifier = Modifier
                    .weight(1f)
                    .heightIn(min = 48.dp)
                    .onPreviewKeyEvent { e ->
                        if (e.type == KeyEventType.KeyDown && e.key == Key.Enter && !e.isShiftPressed) {
                            send()
                            true
                        } else {
                            false
                        }
                    },
            )
            IconButton(onClick = { scheduling = true }, enabled = draft.isNotBlank()) {
                Icon(Icons.Default.Schedule, contentDescription = "Send later")
            }
            IconButton(onClick = ::send, enabled = draft.isNotBlank()) {
                Icon(Icons.AutoMirrored.Filled.Send, contentDescription = "Send")
            }
        }
    }
    if (scheduling) {
        ScheduleDialog(
            onDismiss = { scheduling = false },
            onSchedule = { at ->
                scheduling = false
                val text = draft.trim()
                draft = ""
                scope.launch {
                    runCatching { session.scheduler.schedule(roomId, text, at) }.onFailure {
                        draft = text
                        error = it.message ?: "Couldn't schedule that message."
                    }
                }
            },
        )
    }
}

private fun chooseOpenFile(): File? {
    val dialog = FileDialog(null as Frame?, "Send a file", FileDialog.LOAD)
    dialog.isVisible = true
    val name = dialog.file ?: return null
    return File(dialog.directory, name)
}

private fun chooseSaveFile(suggested: String): File? {
    val dialog = FileDialog(null as Frame?, "Save", FileDialog.SAVE)
    dialog.file = suggested
    dialog.isVisible = true
    val name = dialog.file ?: return null
    return File(dialog.directory, name)
}

private fun imageSize(file: File): Pair<Int, Int>? = runCatching {
    javax.imageio.ImageIO.read(file)?.let { it.width to it.height }
}.getOrNull()

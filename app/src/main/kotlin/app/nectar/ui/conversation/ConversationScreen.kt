package app.nectar.ui.conversation

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.nectar.core.matrix.scheduling.ScheduledMessage
import app.nectar.core.matrix.timeline.AttachmentKind
import app.nectar.core.matrix.timeline.MessageBody
import app.nectar.core.matrix.timeline.SendState
import app.nectar.core.matrix.timeline.TextStyle
import app.nectar.core.matrix.timeline.TimelineEntry
import app.nectar.ui.formatDay
import app.nectar.ui.formatFileSize
import app.nectar.ui.formatTime
import app.nectar.ui.media.Avatar
import app.nectar.ui.media.rememberMatrixBitmap
import app.nectar.ui.scheduled.ScheduleDialog
import app.nectar.ui.scheduled.formatScheduleTime
import kotlinx.coroutines.flow.distinctUntilChanged

private val QUICK_REACTIONS = listOf("👍", "❤️", "😂", "😮", "😢", "🙏")

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ConversationScreen(
    viewModel: ConversationViewModel,
    onBack: () -> Unit,
    onOpenScheduled: () -> Unit,
    onOpenDetails: () -> Unit,
) {
    val entries by viewModel.entries.collectAsStateWithLifecycle()
    val info by viewModel.info.collectAsStateWithLifecycle()
    val paginating by viewModel.paginating.collectAsStateWithLifecycle()
    val reachedStart by viewModel.reachedStart.collectAsStateWithLifecycle()
    val error by viewModel.error.collectAsStateWithLifecycle()
    val scheduled by viewModel.scheduled.collectAsStateWithLifecycle()
    val ready by viewModel.ready.collectAsStateWithLifecycle()

    Scaffold(
        topBar = {
            TopAppBar(
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") } },
                title = {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.clickable(onClick = onOpenDetails),
                    ) {
                        info?.let {
                            Avatar(it.name, it.avatarUrl, size = 36.dp)
                            Spacer(Modifier.width(12.dp))
                            Column {
                                Text(it.name, maxLines = 1, style = MaterialTheme.typography.titleMedium)
                                if (!it.isDirect && it.memberCount > 0) {
                                    Text(
                                        "${it.memberCount} members",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                            }
                        }
                    }
                },
                actions = {
                    IconButton(onClick = onOpenDetails) { Icon(Icons.Outlined.Info, "Chat info") }
                },
            )
        },
        modifier = Modifier.imePadding(),
    ) { padding ->
        Column(Modifier.padding(padding).fillMaxSize()) {
            Timeline(
                entries = entries,
                isDirect = info?.isDirect == true,
                paginating = paginating,
                reachedStart = reachedStart,
                onLoadOlder = viewModel::loadOlder,
                onSeenLatest = viewModel::markAsRead,
                onReact = { entry, key -> viewModel.toggleReaction(entry.id, key) },
                onDelete = { viewModel.delete(it.id) },
                onRetry = { viewModel.retrySend(it.id) },
                onCancelSend = { viewModel.cancelSend(it.id) },
                modifier = Modifier.weight(1f),
            )
            HorizontalDivider()
            if (scheduled.isNotEmpty()) ScheduledStrip(scheduled, onOpenScheduled)
            Composer(
                enabled = ready,
                onSend = viewModel::send,
                onSchedule = viewModel::schedule,
                onAttach = viewModel::sendAttachment,
            )
        }
    }

    error?.let {
        AlertDialog(
            onDismissRequest = viewModel::dismissError,
            confirmButton = { TextButton(onClick = viewModel::dismissError) { Text("OK") } },
            text = { Text(it) },
        )
    }
}

@Composable
private fun Timeline(
    entries: List<TimelineEntry>,
    isDirect: Boolean,
    paginating: Boolean,
    reachedStart: Boolean,
    onLoadOlder: () -> Unit,
    onSeenLatest: () -> Unit,
    onReact: (TimelineEntry.Message, String) -> Unit,
    onDelete: (TimelineEntry.Message) -> Unit,
    onRetry: (TimelineEntry.Message) -> Unit,
    onCancelSend: (TimelineEntry.Message) -> Unit,
    modifier: Modifier = Modifier,
) {
    // Newest at the bottom: reverse the list and the layout so index 0 is the latest.
    val reversed = remember(entries) { entries.asReversed() }
    val listState = rememberLazyListState()

    // Restarts when a page finishes loading, so a short timeline keeps filling the screen.
    LaunchedEffect(listState, reachedStart, paginating) {
        if (paginating) return@LaunchedEffect
        snapshotFlow {
            val last = listState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0
            last >= listState.layoutInfo.totalItemsCount - 5
        }.distinctUntilChanged().collect { nearTop -> if (nearTop && !reachedStart) onLoadOlder() }
    }
    // New message while at the bottom: follow it and mark it read.
    LaunchedEffect(listState, entries.lastOrNull()?.key) {
        if (listState.firstVisibleItemIndex <= 1) {
            if (entries.isNotEmpty()) listState.animateScrollToItem(0)
            onSeenLatest()
        }
    }
    // Scrolling back down to the latest message also marks it read.
    val seenLatest by rememberUpdatedState(onSeenLatest)
    LaunchedEffect(listState) {
        snapshotFlow { listState.firstVisibleItemIndex <= 1 }
            .distinctUntilChanged()
            .collect { atBottom -> if (atBottom) seenLatest() }
    }

    LazyColumn(
        state = listState,
        reverseLayout = true,
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        itemsIndexed(reversed, key = { _, it -> it.key }) { index, entry ->
            // In reversed order, the item above on screen is index + 1.
            val previous = reversed.getOrNull(index + 1)
            when (entry) {
                is TimelineEntry.Message -> MessageRow(
                    entry = entry,
                    showSender = !isDirect && !entry.isOwn &&
                        (previous !is TimelineEntry.Message || previous.senderId != entry.senderId),
                    onReact = { onReact(entry, it) },
                    onDelete = { onDelete(entry) },
                    onRetry = { onRetry(entry) },
                    onCancelSend = { onCancelSend(entry) },
                )
                is TimelineEntry.DayDivider -> CenteredLabel(formatDay(entry.timestampMillis))
                is TimelineEntry.Notice -> if (entry.text.isNotEmpty()) CenteredLabel(entry.text)
                is TimelineEntry.ReadMarker -> CenteredLabel("New messages", highlight = true)
                is TimelineEntry.TimelineStart -> CenteredLabel("Start of conversation")
            }
        }
        if (paginating) {
            item(key = "paginating") {
                Box(Modifier.fillMaxWidth().padding(12.dp), Alignment.Center) {
                    CircularProgressIndicator(Modifier.size(24.dp))
                }
            }
        }
    }
}

@Composable
private fun CenteredLabel(text: String, highlight: Boolean = false) {
    Text(
        text,
        style = MaterialTheme.typography.labelMedium,
        color = if (highlight) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
        textAlign = TextAlign.Center,
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 24.dp, vertical = 8.dp),
    )
}

@OptIn(ExperimentalFoundationApi::class, ExperimentalLayoutApi::class)
@Composable
private fun MessageRow(
    entry: TimelineEntry.Message,
    showSender: Boolean,
    onReact: (String) -> Unit,
    onDelete: () -> Unit,
    onRetry: () -> Unit,
    onCancelSend: () -> Unit,
) {
    var menuOpen by remember { mutableStateOf(false) }
    val clipboard = LocalClipboardManager.current
    val bubbleColor = if (entry.isOwn) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceVariant
    val textColor = if (entry.isOwn) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurfaceVariant

    Column(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 2.dp),
        horizontalAlignment = if (entry.isOwn) Alignment.End else Alignment.Start,
    ) {
        if (showSender) {
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 8.dp, bottom = 2.dp)) {
                Avatar(entry.senderName ?: entry.senderId, entry.senderAvatarUrl, size = 20.dp)
                Spacer(Modifier.width(6.dp))
                Text(
                    entry.senderName ?: entry.senderId,
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.primary,
                )
            }
        }
        Box {
            Surface(
                color = bubbleColor,
                contentColor = textColor,
                shape = RoundedCornerShape(16.dp),
                modifier = Modifier
                    .widthIn(max = 300.dp)
                    .combinedClickable(onClick = {}, onLongClick = { menuOpen = true }),
            ) {
                Column(Modifier.padding(horizontal = 12.dp, vertical = 8.dp)) {
                    MessageContent(entry.body)
                    Text(
                        buildString {
                            append(formatTime(entry.timestampMillis))
                            if (entry.isEdited) append(" · edited")
                            when (entry.sendState) {
                                SendState.Sending -> append(" · sending…")
                                SendState.Failed -> append(" · not sent")
                                SendState.Sent -> Unit
                            }
                        },
                        style = MaterialTheme.typography.labelSmall,
                        color = if (entry.sendState == SendState.Failed) MaterialTheme.colorScheme.error else textColor.copy(alpha = 0.7f),
                        modifier = Modifier.align(Alignment.End),
                    )
                }
            }
            DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                Row(Modifier.padding(horizontal = 8.dp)) {
                    QUICK_REACTIONS.forEach { emoji ->
                        TextButton(onClick = {
                            menuOpen = false
                            onReact(emoji)
                        }) { Text(emoji, style = MaterialTheme.typography.titleMedium) }
                    }
                }
                (entry.body as? MessageBody.Text)?.let { text ->
                    DropdownMenuItem(text = { Text("Copy") }, onClick = {
                        menuOpen = false
                        clipboard.setText(AnnotatedString(text.body))
                    })
                }
                if (entry.sendState == SendState.Failed) {
                    DropdownMenuItem(text = { Text("Retry sending") }, onClick = {
                        menuOpen = false
                        onRetry()
                    })
                }
                if (entry.sendState != SendState.Sent) {
                    DropdownMenuItem(text = { Text("Cancel sending") }, onClick = {
                        menuOpen = false
                        onCancelSend()
                    })
                } else if (entry.isOwn && entry.body != MessageBody.Redacted) {
                    DropdownMenuItem(text = { Text("Delete") }, onClick = {
                        menuOpen = false
                        onDelete()
                    })
                }
            }
        }
        if (entry.reactions.isNotEmpty()) {
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(4.dp),
                modifier = Modifier.padding(top = 2.dp),
            ) {
                entry.reactions.forEach { reaction ->
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = if (reaction.reactedByMe) MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.surface,
                        border = if (reaction.reactedByMe) null else BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                        onClick = { onReact(reaction.key) },
                    ) {
                        Text(
                            "${reaction.key} ${reaction.count}",
                            style = MaterialTheme.typography.labelMedium,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun MessageContent(body: MessageBody) {
    when (body) {
        is MessageBody.Text -> Text(
            if (body.style == TextStyle.Emote) "* ${body.body}" else body.body,
            style = MaterialTheme.typography.bodyLarge,
            fontStyle = if (body.style == TextStyle.Emote) FontStyle.Italic else FontStyle.Normal,
        )
        is MessageBody.Attachment -> Attachment(body)
        MessageBody.Redacted -> Text("Message deleted", fontStyle = FontStyle.Italic)
        MessageBody.UnableToDecrypt -> Text("Waiting for this message (can't decrypt yet)", fontStyle = FontStyle.Italic)
        is MessageBody.Unsupported -> Text(body.description, fontStyle = FontStyle.Italic)
    }
}

@Composable
private fun Attachment(body: MessageBody.Attachment) {
    when (body.kind) {
        AttachmentKind.Image, AttachmentKind.Sticker -> {
            val maxPx = with(LocalDensity.current) { 280.dp.roundToPx() }
            val w = body.width
            val h = body.height
            val ratio = if (w != null && h != null && w > 0 && h > 0) {
                (w.toFloat() / h).coerceIn(0.5f, 2f)
            } else {
                1f
            }
            val bitmap = rememberMatrixBitmap(body.thumbnail ?: body.media, maxPx, (maxPx / ratio).toInt())
            Box(
                Modifier
                    .width(260.dp)
                    .aspectRatio(ratio)
                    .background(MaterialTheme.colorScheme.surfaceDim, RoundedCornerShape(8.dp)),
                contentAlignment = Alignment.Center,
            ) {
                if (bitmap != null) {
                    Image(bitmap, contentDescription = body.caption ?: body.filename, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
                } else {
                    CircularProgressIndicator(Modifier.size(24.dp))
                }
            }
            body.caption?.let { Text(it, modifier = Modifier.padding(top = 4.dp)) }
        }
        else -> {
            val icon = when (body.kind) {
                AttachmentKind.Video -> "🎬"
                AttachmentKind.Audio -> "🎵"
                else -> "📎"
            }
            Column {
                Text("$icon ${body.filename}", style = MaterialTheme.typography.bodyLarge)
                body.sizeBytes?.let { Text(formatFileSize(it), style = MaterialTheme.typography.labelSmall) }
                body.caption?.let { Text(it, modifier = Modifier.padding(top = 4.dp)) }
            }
        }
    }
}

/** "2 scheduled · next Tomorrow 9:00 am": a tap opens them to edit or cancel. */
@Composable
private fun ScheduledStrip(scheduled: List<ScheduledMessage>, onOpen: () -> Unit) {
    Surface(
        color = MaterialTheme.colorScheme.secondaryContainer,
        onClick = onOpen,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(Modifier.padding(horizontal = 16.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(
                "🕒 ${scheduled.size} scheduled · next ${formatScheduleTime(scheduled.first().sendAtMillis)}",
                style = MaterialTheme.typography.labelLarge,
                maxLines = 1,
                modifier = Modifier.weight(1f),
            )
            Text("View", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
        }
    }
}

@Composable
private fun Composer(
    enabled: Boolean,
    onSend: (text: String, onFailed: (String) -> Unit) -> Boolean,
    onSchedule: (text: String, atMillis: Long, onDone: () -> Unit) -> Unit,
    onAttach: (Uri) -> Unit,
) {
    var text by rememberSaveable { mutableStateOf("") }
    var attachMenu by remember { mutableStateOf(false) }
    var scheduling by rememberSaveable { mutableStateOf(false) }
    val pickMedia = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        uri?.let(onAttach)
    }
    val pickFile = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        uri?.let(onAttach)
    }

    Row(
        Modifier
            .fillMaxWidth()
            .padding(8.dp),
        verticalAlignment = Alignment.Bottom,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Box {
            TextButton(onClick = { attachMenu = true }, enabled = enabled) { Text("+", style = MaterialTheme.typography.titleLarge) }
            DropdownMenu(expanded = attachMenu, onDismissRequest = { attachMenu = false }) {
                DropdownMenuItem(text = { Text("Photo or video") }, onClick = {
                    attachMenu = false
                    pickMedia.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageAndVideo))
                })
                DropdownMenuItem(text = { Text("File") }, onClick = {
                    attachMenu = false
                    pickFile.launch(arrayOf("*/*"))
                })
            }
        }
        OutlinedTextField(
            value = text,
            onValueChange = { text = it },
            placeholder = { Text("Message") },
            maxLines = 6,
            modifier = Modifier.weight(1f),
        )
        // Send later: plain text for now (see MessageScheduler).
        TextButton(onClick = { scheduling = true }, enabled = enabled && text.isNotBlank()) {
            Text("🕒", style = MaterialTheme.typography.titleMedium)
        }
        FilledTonalButton(
            onClick = {
                // Clear straight away (the message shows as a local echo); put
                // the draft back if it couldn't be queued.
                if (onSend(text) { failed -> if (text.isEmpty()) text = failed }) text = ""
            },
            enabled = enabled && text.isNotBlank(),
        ) { Text("Send") }
    }

    if (scheduling) {
        ScheduleDialog(
            title = "Send later",
            initialAtMillis = null,
            initialText = null,
            onDismiss = { scheduling = false },
            onConfirm = { _, at ->
                scheduling = false
                val scheduled = text
                // Clear only once it's safely scheduled (and only if not typed over since).
                onSchedule(scheduled, at) { if (text == scheduled) text = "" }
            },
        )
    }
}

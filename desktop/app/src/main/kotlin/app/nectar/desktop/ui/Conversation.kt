package app.nectar.desktop.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.VerticalScrollbar
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.draganddrop.dragAndDropTarget
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollbarAdapter
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Forward
import androidx.compose.material.icons.automirrored.filled.Reply
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.AddReaction
import androidx.compose.material.icons.filled.AttachFile
import androidx.compose.material.icons.filled.PlayCircle
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.Place
import androidx.compose.material.icons.filled.Poll
import androidx.compose.material.icons.filled.Gif
import androidx.compose.material.icons.filled.AddCircle
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Forum
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material.icons.filled.UploadFile
import androidx.compose.material.icons.outlined.PushPin
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SmallFloatingActionButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.VerticalDivider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draganddrop.DragAndDropEvent
import androidx.compose.ui.draganddrop.DragAndDropTarget
import androidx.compose.ui.draganddrop.DragData
import androidx.compose.ui.draganddrop.dragData
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import app.nectar.core.matrix.MatrixSession
import app.nectar.core.matrix.contacts.ChatListItem
import app.nectar.core.matrix.mentions.MentionCandidate
import app.nectar.core.matrix.mentions.MentionDraft
import app.nectar.core.matrix.mentions.MentionQuery
import app.nectar.core.matrix.mentions.MentionText
import app.nectar.core.matrix.mentions.Mentions
import app.nectar.core.matrix.rooms.RoomSummary
import app.nectar.core.matrix.search.MessageTarget
import app.nectar.core.matrix.timeline.AttachmentKind
import app.nectar.core.matrix.timeline.Forwarding
import app.nectar.core.matrix.timeline.MergedConversation
import app.nectar.core.matrix.timeline.SendRoute
import app.nectar.core.matrix.timeline.EventRef
import app.nectar.core.matrix.timeline.MessageBody
import app.nectar.core.matrix.timeline.PhotoAlbums
import app.nectar.core.matrix.timeline.Threads
import app.nectar.core.matrix.timeline.SendState
import app.nectar.core.matrix.timeline.TextStyle
import app.nectar.core.matrix.timeline.ReplyPreview
import app.nectar.core.matrix.timeline.ReactionRules
import app.nectar.core.matrix.timeline.TimelineEntry
import app.nectar.core.matrix.util.Emoticons
import app.nectar.core.matrix.util.MediaFiles
import app.nectar.core.matrix.util.ReceivedFiles
import app.nectar.desktop.DesktopPrefs
import app.nectar.desktop.saveReceived
import app.nectar.ui.shared.CreatePollDialog
import app.nectar.ui.shared.PollContent
import app.nectar.ui.shared.formatDay
import app.nectar.ui.shared.formatFileSize
import app.nectar.ui.shared.formatTime
import java.awt.FileDialog
import java.awt.Frame
import java.awt.Toolkit
import java.awt.datatransfer.StringSelection
import java.io.File
import java.net.URI
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * The right-hand pane. A linked person can have chats on several networks;
 * they show as one conversation with every network's messages interleaved,
 * like Android's merged chat. The composer sends where they last wrote unless
 * you pick a network.
 */
@Composable
fun ConversationPane(
    session: MatrixSession,
    item: ChatListItem,
    /** A found message to open at, with the history around it; null for the latest messages. */
    target: MessageTarget?,
    onLeaveTarget: () -> Unit,
    onRoomsChanged: (Set<String>) -> Unit,
    /** The search and media panel beside the chat; null while it's closed. */
    panel: ChatPanel?,
    onPanelChange: (ChatPanel?) -> Unit,
    /** Shows a message found in the panel. */
    onOpenMessage: (MessageTarget) -> Unit,
) {
    // Every room of a linked person, as Android opens them: the ones in the chat
    // list first (newest first), then any the contact directory knows but the
    // list hasn't loaded (older chats further down).
    val contacts by session.contacts.state.collectAsState()
    val person = item.person?.let { contacts.personForRoom(item.primary.roomId) ?: it }
    val rooms: List<Pair<String, app.nectar.core.matrix.contacts.Network?>> = remember(item.rooms, person) {
        val listed = item.rooms.filter { !it.isInvite }.ifEmpty { item.rooms }.map { it.roomId }
        val known = person?.roomIds.orEmpty().filter { it !in listed }
        (listed + known).distinct().map { id -> id to person?.identities?.firstOrNull { id in it.roomIds }?.network }
    }
    // Linked rooms reorder by recency on every message; only reopen when the set changes.
    val roomSet = remember(rooms) { rooms.mapTo(LinkedHashSet()) { it.first } }
    LaunchedEffect(roomSet) { onRoomsChanged(roomSet) }
    val networks = remember(rooms) { rooms.mapNotNull { it.second }.distinct() }
    val isInvite = item.rooms.size == 1 && item.primary.isInvite
    /** The thread open beside the chat, in the place of [panel]. */
    var thread by remember(item.key) { mutableStateOf<OpenThread?>(null) }
    LaunchedEffect(panel) { if (panel != null) thread = null }

    Column(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
            Avatar(item.name, item.avatarUrl, session.media, size = 36.dp)
            Spacer(Modifier.width(12.dp))
            Text(
                item.name,
                style = MaterialTheme.typography.titleMedium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f, fill = false),
            )
            if (person != null) {
                var renaming by remember(person.key) { mutableStateOf(false) }
                RailTooltip("Rename") {
                    IconButton(onClick = { renaming = true }, modifier = Modifier.size(32.dp)) {
                        Icon(
                            Icons.Default.Edit,
                            contentDescription = "Rename",
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(16.dp),
                        )
                    }
                }
                if (renaming) RenamePersonDialog(session, person, onDismiss = { renaming = false })
            }
            if (networks.isNotEmpty()) Spacer(Modifier.width(10.dp))
            networks.forEach { n ->
                RailTooltip(n.label) { NetworkIcon(n, size = 20.dp) }
                Spacer(Modifier.width(4.dp))
            }
            if (networks.size == 1) {
                Spacer(Modifier.width(2.dp))
                Text(networks[0].label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
            }
            Spacer(Modifier.weight(1f))
            CallButtons(session, item)
            if (!isInvite) ChatPanel.entries.forEach { p ->
                RailTooltip(p.label) {
                    IconButton(onClick = {
                        onPanelChange(if (panel == p && thread == null) null else p)
                        thread = null
                    }) {
                        Icon(
                            p.icon,
                            contentDescription = p.label,
                            tint = if (panel == p && thread == null) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        }
        HorizontalDivider()
        val call = callShownIn(session.userId, roomSet)
        var chatHidden by remember(call?.roomId) { mutableStateOf(false) }
        CallBanner(session, item, chatHidden, onHideChat = { chatHidden = it })
        if (call != null) CallStage(call, Modifier.weight(if (chatHidden) 1f else 0.6f))
        // Hidden, not gone: what you were typing is still there afterwards.
        val chat = if (call == null) Modifier.weight(1f) else if (chatHidden) Modifier.height(0.dp) else Modifier.weight(0.4f)
        BoxWithConstraints(chat.fillMaxWidth()) {
            val narrow = maxWidth < NARROW_CHAT
            Row(Modifier.fillMaxSize()) {
                val beside = (panel != null || thread != null) && !isInvite
                // Too narrow for both: the panel takes the chat's place, which stays there unseen, drafts and all.
                Box(if (beside && narrow) Modifier.width(0.dp) else Modifier.weight(1f)) {
                    if (isInvite) {
                        InvitePane(session, item.primary)
                    } else {
                        val openThread = { message: TimelineEntry.Message ->
                            message.threadToOpen?.let { root -> thread = OpenThread(message.roomId ?: rooms.first().first, message.network, root) }
                            Unit
                        }
                        CompositionLocalProvider(LocalOpenThread provides openThread) {
                            RoomTimeline(session, item.name, rooms, roomSet, threadRoot = null, target, onLeaveTarget)
                        }
                    }
                }
                val open = thread
                if (beside && !narrow) VerticalDivider()
                if (open != null) {
                    ThreadPane(
                        session,
                        item.name,
                        open,
                        // Back to the list it was picked from.
                        onBack = if (panel == ChatPanel.Threads) ({ thread = null }) else null,
                        onClose = {
                            thread = null
                            onPanelChange(null)
                        },
                        modifier = if (narrow) Modifier.weight(1f) else Modifier.width(420.dp),
                    )
                } else if (panel == ChatPanel.Threads && beside) {
                    ThreadListPanel(
                        session,
                        rooms,
                        onOpen = { thread = it },
                        onClose = { onPanelChange(null) },
                        modifier = if (narrow) Modifier.weight(1f) else Modifier.width(340.dp),
                    )
                } else if (panel != null && beside) {
                    ChatSearchPanel(
                        session,
                        rooms,
                        panel,
                        openMessage = target,
                        onOpenMessage = {
                            if (narrow) onPanelChange(null)
                            onOpenMessage(it)
                        },
                        onClose = { onPanelChange(null) },
                        modifier = if (narrow) Modifier.weight(1f) else Modifier.width(340.dp),
                    )
                }
            }
        }
    }
}

/** A thread beside its chat: [roomId] is the room it's in, and [network] that room's, in a merged chat. */
internal data class OpenThread(val roomId: String, val network: app.nectar.core.matrix.contacts.Network?, val rootEventId: String)

/** Opens the thread a message is in, or starts one from it. Null inside a thread, which can't have threads of its own. */
internal val LocalOpenThread = staticCompositionLocalOf<((TimelineEntry.Message) -> Unit)?> { null }

/** One thread, with its own message box. */
@Composable
private fun ThreadPane(
    session: MatrixSession,
    chatName: String,
    thread: OpenThread,
    onBack: (() -> Unit)?,
    onClose: () -> Unit,
    modifier: Modifier,
) {
    Column(modifier.fillMaxHeight()) {
        ThreadHeader("Thread", onBack, onClose)
        HorizontalDivider()
        key(thread) {
            val rooms = listOf(thread.roomId to thread.network)
            RoomTimeline(session, chatName, rooms, setOf(thread.roomId), thread.rootEventId, target = null, onLeaveTarget = {})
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

/** A chat narrower than this has no room for the search and media panel beside it. */
private val NARROW_CHAT = 700.dp

/** A dialog opened from the composer's + menu. */
private enum class Picker { Gif, GifSettings, Poll, Location }

/** What the composer is doing besides a plain new message. */
private sealed interface ComposerMode {
    data object New : ComposerMode
    data class Reply(val message: TimelineEntry.Message) : ComposerMode
    data class Edit(val message: TimelineEntry.Message) : ComposerMode
}

/** Forward on a message's hover toolbar: the app picks a chat and sends it there. Null hides it. */
val LocalForwardMessage = staticCompositionLocalOf<((TimelineEntry.Message) -> Unit)?> { null }

@OptIn(ExperimentalComposeUiApi::class)
@Composable
private fun RoomTimeline(
    session: MatrixSession,
    title: String,
    rooms: List<Pair<String, app.nectar.core.matrix.contacts.Network?>>,
    roomSet: Set<String>,
    /** Shows, and writes in, only the thread under this message; the same one for as long as this is on screen. */
    threadRoot: String?,
    target: MessageTarget?,
    onLeaveTarget: () -> Unit,
) {
    var openError by remember(roomSet) { mutableStateOf<String?>(null) }
    val conversation by produceState<MergedConversation?>(null, roomSet) {
        // The most recent room first: it must open; linked ones may fail quietly.
        val opened = runCatching { MergedConversation.open(rooms) { if (threadRoot != null) session.openThread(it, threadRoot) else session.openConversation(it) } }
            .onFailure { openError = it.message ?: "Couldn't open this chat." }
            .getOrNull()
        value = opened
        awaitDispose { opened?.close() }
    }
    // A separate view of the history around a found message. Everything you
    // write still goes through the live conversation above.
    var targetError by remember(roomSet, target) { mutableStateOf<String?>(null) }
    val leaveTarget by rememberUpdatedState(onLeaveTarget)
    val around by produceState<MergedConversation?>(null, roomSet, target) {
        value = null
        val t = target ?: return@produceState
        val opened = try {
            val network = rooms.firstOrNull { it.first == t.roomId }?.second
            MergedConversation.open(listOf(t.roomId to network)) { session.openConversation(it, t.eventId) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // Offline, or the server no longer has it: the chat itself still works.
            targetError = "Couldn't go to that message: ${e.message ?: e}"
            return@produceState
        }
        value = opened
        awaitDispose { opened.close() }
    }
    LaunchedEffect(conversation) { conversation?.paginateBackwards() }
    // Sending anything returns to the latest messages, where it shows up.
    LaunchedEffect(conversation, target) {
        val live = conversation ?: return@LaunchedEffect
        if (target == null) return@LaunchedEffect
        live.entries
            .map { list -> (list.lastOrNull() as? TimelineEntry.Message)?.id as? EventRef.Local }
            .distinctUntilChanged()
            .drop(1)
            .collect { if (it != null) leaveTarget() }
    }
    var mode by remember(roomSet) { mutableStateOf<ComposerMode>(ComposerMode.New) }
    var dragging by remember(roomSet) { mutableStateOf(false) }
    var dropError by remember(roomSet) { mutableStateOf<String?>(null) }
    val composerFocus = remember(roomSet) { FocusRequester() }
    val scope = rememberCoroutineScope()
    // Each thread has its own message box.
    val box = remember(roomSet, threadRoot) { if (threadRoot != null) roomSet.mapTo(HashSet()) { "$it|$threadRoot" } else roomSet }
    val staged = remember(session, box) { StagedFiles.of(session, box) }
    val c = conversation
    val voicePlayer = remember(roomSet) { VoicePlayer(scope) }
    DisposableEffect(voicePlayer) { onDispose { voicePlayer.stop() } }

    // Drop files anywhere on the conversation to add them to the message box, like Discord.
    val dropTarget = remember(c, staged) {
        object : DragAndDropTarget {
            override fun onEntered(event: DragAndDropEvent) { dragging = true }
            override fun onExited(event: DragAndDropEvent) { dragging = false }
            override fun onEnded(event: DragAndDropEvent) { dragging = false }
            override fun onDrop(event: DragAndDropEvent): Boolean {
                dragging = false
                if (c == null) return false
                val data = runCatching { event.dragData() }.getOrNull() as? DragData.FilesList ?: return false
                val files = data.readFiles().mapNotNull { runCatching { File(URI(it)) }.getOrNull() }.filter { it.isFile }
                if (files.isEmpty()) return false
                dropError = null
                files.forEach { f -> staged.add(f) { dropError = it } }
                runCatching { composerFocus.requestFocus() }
                return true
            }
        }
    }

    when {
        c != null -> Box(
            Modifier.fillMaxSize().dragAndDropTarget(
                shouldStartDragAndDrop = { e -> runCatching { e.dragData() is DragData.FilesList }.getOrDefault(false) },
                target = dropTarget,
            ),
        ) {
            CompositionLocalProvider(LocalVoicePlayer provides voicePlayer) {
                Column(Modifier.fillMaxSize()) {
                    val focused = target?.takeIf { targetError == null }
                    val shown = if (focused != null) around else c
                    fun compose(message: TimelineEntry.Message, next: ComposerMode) {
                        // The live conversation may not have loaded that far back.
                        if (focused != null) c.noteRoom(message.id, focused.roomId)
                        mode = next
                        runCatching { composerFocus.requestFocus() }
                    }
                    if (shown == null) {
                        Box(Modifier.weight(1f)) { Centered { Text("Opening…", color = MaterialTheme.colorScheme.onSurfaceVariant) } }
                    } else {
                        key(shown) {
                            Timeline(
                                session,
                                shown,
                                Modifier.weight(1f),
                                target = focused,
                                onLeaveTarget = onLeaveTarget,
                                onReply = { compose(it, ComposerMode.Reply(it)) },
                                onEdit = { compose(it, ComposerMode.Edit(it)) },
                            )
                        }
                    }
                    targetError?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(horizontal = 16.dp)) }
                    dropError?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(horizontal = 16.dp)) }
                    Composer(
                        session,
                        c,
                        roomSet,
                        staged = staged,
                        mode = mode,
                        onModeChange = { mode = it },
                        focus = composerFocus,
                        placeholder = if (threadRoot != null) "Reply in this thread" else "Message $title",
                    )
                }
            }
            if (dragging) DropOverlay(title)
        }
        openError != null -> Centered { Text(openError.orEmpty(), color = MaterialTheme.colorScheme.error) }
        else -> Centered { Text("Opening…", color = MaterialTheme.colorScheme.onSurfaceVariant) }
    }
}

@Composable
private fun DropOverlay(title: String) {
    Box(
        Modifier.fillMaxSize().background(MaterialTheme.colorScheme.scrim.copy(alpha = 0.55f)).padding(32.dp),
        contentAlignment = Alignment.Center,
    ) {
        Surface(
            shape = RoundedCornerShape(20.dp),
            color = MaterialTheme.colorScheme.primaryContainer,
            modifier = Modifier.border(2.dp, MaterialTheme.colorScheme.primary, RoundedCornerShape(20.dp)),
        ) {
            Column(Modifier.padding(horizontal = 40.dp, vertical = 28.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                Icon(Icons.Default.UploadFile, contentDescription = null, modifier = Modifier.size(48.dp), tint = MaterialTheme.colorScheme.primary)
                Spacer(Modifier.size(8.dp))
                Text("Drop to add to your message to $title", style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

/** Consecutive messages from one sender within this window share one header. */
private const val GROUP_WINDOW_MS = 5 * 60 * 1000L

/** How long a line about a pin stays under its message. */
private const val PIN_STATUS_MS = 6_000L

@Composable
private fun Timeline(
    session: MatrixSession,
    conversation: MergedConversation,
    modifier: Modifier,
    /** The found message [conversation] is the history around; null when it's live. */
    target: MessageTarget?,
    onLeaveTarget: () -> Unit,
    onReply: (TimelineEntry.Message) -> Unit,
    onEdit: (TimelineEntry.Message) -> Unit,
) {
    val entries by conversation.entries.collectAsState()
    val reachedStart by conversation.reachedStart.collectAsState()
    val typing by conversation.typing.collectAsState()
    // Read once here for all the messages, and only when it changes.
    val info = conversation.parts.first().timeline.info
    val isDirect by remember(info) { info.map { it.isDirect }.distinctUntilChanged() }.collectAsState(info.value.isDirect)
    // Newest at the bottom.
    // Threads stay open in a thread itself, and around a found message, which may be in one.
    val folds = target == null && conversation.threadRoot == null
    val reversed = remember(entries, folds) { PhotoAlbums.group(if (folds) Threads.fold(entries) else entries).asReversed() }
    val listState = rememberLazyListState()
    // Not in the history around a found message, where loading more adds to the end.
    if (target == null) FollowNewest(listState, entries)
    val scope = rememberCoroutineScope()
    var deleting by remember(conversation) { mutableStateOf<TimelineEntry.Message?>(null) }
    /** The message whose picture is open over the window. Kept here, as its row goes when the chat scrolls on. */
    var viewing by remember(conversation) { mutableStateOf<TimelineEntry.Message?>(null) }
    val openImage = remember(conversation) { { message: TimelineEntry.Message -> viewing = message } }

    val reachedEnd by conversation.reachedEnd.collectAsState()
    val targetIndex = remember(reversed, target) { target?.indexIn(reversed) ?: -1 }
    /** The target has been scrolled to, so scrolling is the reader's from here. */
    var placed by remember(target) { mutableStateOf(target == null) }
    LaunchedEffect(target, targetIndex >= 0) {
        if (placed || targetIndex < 0) return@LaunchedEffect
        // A third of the way up, so what was said next shows too.
        listState.scrollToItem(targetIndex, -listState.layoutInfo.viewportSize.height / 3)
        placed = true
    }
    // The number of messages, not rows: photos can load without adding a row.
    LaunchedEffect(conversation, entries.size, placed) {
        if (!placed) return@LaunchedEffect
        snapshotFlow { listState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0 }
            .collect { last -> if (!reachedStart && last >= reversed.size - 5) conversation.paginateBackwards() }
    }
    if (target == null) {
        LaunchedEffect(conversation, entries.lastOrNull()?.key) {
            conversation.markAsRead(public = DesktopPrefs.general.value.sendReadReceipts)
        }
    } else {
        LaunchedEffect(conversation, entries.size, placed, reachedEnd) {
            if (!placed) return@LaunchedEffect
            snapshotFlow { listState.firstVisibleItemIndex to (listState.isScrollInProgress && !listState.canScrollBackward) }
                .collect { (first, atEnd) ->
                    when {
                        !reachedEnd -> if (first <= 5) conversation.paginateForwards()
                        // This history doesn't get new messages, so scrolling to its end returns to the live chat.
                        atEnd -> onLeaveTarget()
                    }
                }
        }
    }
    val awayFromBottom by remember { derivedStateOf { listState.firstVisibleItemIndex > 3 } }

    Column(modifier) {
        Box(Modifier.weight(1f).fillMaxWidth()) {
            LazyColumn(
                state = listState,
                reverseLayout = true,
                modifier = Modifier.fillMaxSize().padding(end = 10.dp),
                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
            ) {
                itemsIndexed(reversed, key = { _, e -> e.key }) { i, entry ->
                    // The entry drawn just above this one (older), to group runs from one sender.
                    val above = reversed.getOrNull(i + 1) as? TimelineEntry.Message
                    val grouped = entry is TimelineEntry.Message && above != null &&
                        above.senderId == entry.senderId &&
                        entry.timestampMillis - above.timestampMillis in 0..GROUP_WINDOW_MS
                    Box(if (i == targetIndex) Modifier.background(MaterialTheme.colorScheme.tertiaryContainer, RoundedCornerShape(8.dp)).padding(4.dp) else Modifier) {
                        CompositionLocalProvider(LocalOpenImage provides openImage) {
                            TimelineRow(
                                session,
                                conversation,
                                entry,
                                grouped = grouped,
                                isDirect = isDirect,
                                isTarget = i == targetIndex,
                                onReply = onReply,
                                onEdit = onEdit,
                                onDelete = { deleting = it },
                            )
                        }
                    }
                }
            }
            VerticalScrollbar(
                adapter = rememberScrollbarAdapter(listState),
                reverseLayout = true,
                modifier = Modifier.align(Alignment.CenterEnd).fillMaxHeight().padding(vertical = 4.dp, horizontal = 2.dp),
            )
            if (awayFromBottom || target != null) {
                SmallFloatingActionButton(
                    onClick = { if (target != null) onLeaveTarget() else scope.launch { listState.animateScrollToItem(0) } },
                    modifier = Modifier.align(Alignment.BottomEnd).padding(16.dp),
                ) { Icon(Icons.Default.KeyboardArrowDown, contentDescription = "Jump to latest") }
            }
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
    viewing?.let { shown ->
        ImageViewer(
            message = shown,
            images = remember(entries) { entries.filterIsInstance<TimelineEntry.Message>().filter { it.viewable() != null } },
            load = session.media::content,
            onShow = { viewing = it },
            onSave = { picture, report ->
                chooseSaveFile(picture.filename)?.let { file ->
                    report("Saving…")
                    // Carries on if the viewer is closed meanwhile.
                    scope.launch { report(saveAttachment(session, picture, file)) }
                }
            },
            onOpenElsewhere = { openPhoto(session, it) },
            onDismiss = { viewing = null },
        )
    }
    deleting?.let { m ->
        AlertDialog(
            onDismissRequest = { deleting = null },
            title = { Text("Delete this message?") },
            text = { Text("It's removed for everyone in the chat. Bridged networks may keep their copy.") },
            confirmButton = {
                TextButton(onClick = {
                    deleting = null
                    scope.launch { runCatching { conversation.redact(m.id) } }
                }) { Text("Delete", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = { TextButton(onClick = { deleting = null }) { Text("Cancel") } },
        )
    }
}

@Composable
private fun TimelineRow(
    session: MatrixSession,
    conversation: MergedConversation,
    entry: TimelineEntry,
    grouped: Boolean,
    isDirect: Boolean,
    isTarget: Boolean,
    onReply: (TimelineEntry.Message) -> Unit,
    onEdit: (TimelineEntry.Message) -> Unit,
    onDelete: (TimelineEntry.Message) -> Unit,
) {
    when (entry) {
        is TimelineEntry.DayDivider -> Text(
            formatDay(entry.timestampMillis),
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp),
            textAlign = TextAlign.Center,
        )
        is TimelineEntry.ReadMarker -> NewMessagesDivider()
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
        is TimelineEntry.ThreadActivity -> ThreadActivityRow(session, entry)
        is TimelineEntry.Message -> MessageBubble(session, conversation, entry, grouped, isDirect, isTarget, onReply, onEdit, onDelete)
    }
}

/** Discord's red "NEW" line where your unread messages start. */
@Composable
private fun NewMessagesDivider() {
    val red = MaterialTheme.colorScheme.error
    Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        HorizontalDivider(Modifier.weight(1f), color = red)
        Surface(shape = RoundedCornerShape(4.dp), color = red) {
            Text(
                "NEW",
                style = MaterialTheme.typography.labelSmall,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onError,
                modifier = Modifier.padding(horizontal = 6.dp, vertical = 1.dp),
            )
        }
    }
}

private val QUICK_REACTIONS = listOf("👍", "❤️", "😂")

private fun copyToClipboard(text: String) {
    runCatching { Toolkit.getDefaultToolkit().systemClipboard.setContents(StringSelection(text), null) }
}

private fun plainText(body: MessageBody): String? = when (body) {
    is MessageBody.Text -> body.body
    is MessageBody.Attachment -> body.caption ?: body.filename
    is MessageBody.Location -> body.description ?: body.body
    is MessageBody.Poll -> body.question
    else -> null
}

@Composable
private fun MessageBubble(
    session: MatrixSession,
    conversation: MergedConversation,
    message: TimelineEntry.Message,
    grouped: Boolean,
    isDirect: Boolean,
    /** This is the message a search was opened at. */
    isTarget: Boolean,
    onReply: (TimelineEntry.Message) -> Unit,
    onEdit: (TimelineEntry.Message) -> Unit,
    onDelete: (TimelineEntry.Message) -> Unit,
) {
    val scope = rememberCoroutineScope()
    val own = message.isOwn
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    var picker by remember { mutableStateOf(false) }
    // In an album the toolbar acts on the photo picked with its "…" button, the first to begin with.
    var picked by remember(message.key) { mutableStateOf<String?>(null) }
    val target = message.album.firstOrNull { it.key == picked } ?: message.album.firstOrNull() ?: message
    val canReact = target.id is EventRef.Remote && target.body != MessageBody.Redacted
    val reactionRules by produceState(ReactionRules.ANY, hovered, target.id) { if (hovered && canReact) value = conversation.reactionRules(target.id) }
    var reactionProblem by remember(message.key) { mutableStateOf<String?>(null) }
    val openThread = LocalOpenThread.current
    val canThread by produceState(target.inThread || target.threadReplies > 0, hovered, target.id, target.threadReplies) {
        value = target.inThread || target.threadReplies > 0 ||
            (hovered && openThread != null && canReact && target.sendState == SendState.Sent && conversation.canStartThreads(target.id))
    }
    // The thread panel is narrow: the buttons go over the message instead of beside it.
    val compact = conversation.threadRoot != null
    fun react(key: String) {
        scope.launch {
            reactionProblem = try {
                conversation.toggleReaction(target.id, key)
                null
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                "Couldn't react: ${e.message ?: e}"
            }
        }
    }
    val forward = LocalForwardMessage.current?.takeIf { Forwarding.canForward(target) }
    var photoStatus by remember(message.key) { mutableStateOf<String?>(null) }
    var pinStatus by remember(message.key) { mutableStateOf<String?>(null) }
    LaunchedEffect(pinStatus) {
        if (pinStatus != null) {
            delay(PIN_STATUS_MS)
            pinStatus = null
        }
    }
    fun setPinned(eventId: String, pinned: Boolean) = scope.launch {
        pinStatus = try {
            conversation.setPinned(eventId, pinned).explain(pinned)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            "Couldn't ${if (pinned) "pin" else "unpin"}: ${e.message ?: e}"
        }
    }
    val openImage = LocalOpenImage.current

    val actions: @Composable () -> Unit = {
        // Always laid out so hovering doesn't shift the bubble; shown only on hover.
        Box(Modifier.padding(horizontal = 6.dp)) {
            if (hovered || picker) {
                HoverToolbar(
                    message = target,
                    quickReactions = if (canReact && !compact) QUICK_REACTIONS.filter(reactionRules::allows) else emptyList(),
                    onQuickReact = { react(it) },
                    onMoreReactions = { picker = true }.takeIf { canReact },
                    onReply = { onReply(target) },
                    onThread = openThread?.takeIf { canThread }?.let { open -> { open(target) } },
                    onEdit = { onEdit(target) },
                    onCopy = { plainText(target.body)?.let(::copyToClipboard) },
                    onDelete = { onDelete(target) },
                    onPin = (target.id as? EventRef.Remote)?.takeIf { target.body != MessageBody.Redacted }?.let { id ->
                        { setPinned(id.eventId, !target.isPinned) }
                    },
                    onForward = forward?.let { f -> { f(target) } },
                    // Other files have a Save button under them.
                    onSave = (target.body as? MessageBody.Attachment)?.takeIf { message.album.isNotEmpty() }?.let { photo ->
                        {
                            chooseSaveFile(photo.filename)?.let { file ->
                                photoStatus = "Saving…"
                                scope.launch { photoStatus = saveAttachment(session, photo, file) }
                            }
                        }
                    },
                )
            }
            DropdownMenu(expanded = picker, onDismissRequest = { picker = false }) {
                EmojiPicker(reactionRules) { key -> picker = false; react(key) }
            }
        }
    }
    // Includes the buttons, or they'd go away when you reach for them.
    Box(Modifier.hoverable(interaction)) {
        Row(
            Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(8.dp))
                .background(if (hovered) MaterialTheme.colorScheme.surfaceContainerLow else MaterialTheme.colorScheme.background)
                .padding(top = if (grouped) 1.dp else 6.dp, bottom = 1.dp, start = 4.dp, end = 4.dp),
            horizontalArrangement = if (own) Arrangement.End else Arrangement.Start,
            verticalAlignment = Alignment.Top,
        ) {
            if (own && !compact) actions()
            if (!own) {
                if (grouped) {
                    Spacer(Modifier.width(36.dp))
                } else {
                    Avatar(message.senderName ?: message.senderId, message.senderAvatarUrl, session.media, size = 36.dp)
                }
                Spacer(Modifier.width(10.dp))
            }
            Column(horizontalAlignment = if (own) Alignment.End else Alignment.Start, modifier = Modifier.widthIn(max = 600.dp).weight(1f, fill = false)) {
                if (!own && !grouped) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            message.senderName ?: message.senderId,
                            style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.primary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Spacer(Modifier.width(8.dp))
                        Text(formatTime(message.timestampMillis), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
                Surface(
                    shape = RoundedCornerShape(16.dp),
                    color = when {
                        own -> MaterialTheme.colorScheme.primaryContainer
                        // With one other person every reply counts as a mention, so it says nothing.
                        message.mentionsMe && !isDirect -> MaterialTheme.colorScheme.tertiaryContainer
                        else -> MaterialTheme.colorScheme.surfaceVariant
                    },
                ) {
                    Column(Modifier.padding(horizontal = 12.dp, vertical = 8.dp)) {
                        message.inReplyTo?.let { reply ->
                            // Not keyed on the exact state, so a failure is retried when you scroll back, not in a loop.
                            val ready = reply.state == ReplyPreview.State.Ready
                            LaunchedEffect(conversation, reply.eventId, ready) {
                                if (!ready) conversation.loadReplyDetails(message)
                            }
                            Row(
                                Modifier.padding(bottom = 4.dp).clip(RoundedCornerShape(6.dp))
                                    .background(MaterialTheme.colorScheme.surface.copy(alpha = 0.5f))
                                    .padding(horizontal = 8.dp, vertical = 4.dp),
                            ) {
                                Box(Modifier.width(3.dp).heightIn(min = 16.dp).background(MaterialTheme.colorScheme.primary))
                                Spacer(Modifier.width(6.dp))
                                Column {
                                    Text(
                                        reply.senderName ?: reply.senderId ?: if (reply.state == ReplyPreview.State.Loading) "Loading…" else "Reply",
                                        style = MaterialTheme.typography.labelMedium,
                                        color = MaterialTheme.colorScheme.primary,
                                        maxLines = 1,
                                    )
                                    Text(
                                        reply.text ?: if (reply.state == ReplyPreview.State.Unavailable) "Original message unavailable" else "…",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }
                        }
                        if (message.album.isNotEmpty()) {
                            PhotoAlbum(
                                session.media,
                                message.album,
                                picked = target.key.takeIf { hovered || picker },
                                showAll = isTarget,
                                onPick = { picked = it.key },
                                onOpen = openImage,
                            )
                            photoStatus?.let { Text(it, style = MaterialTheme.typography.labelSmall) }
                        } else {
                            MessageContent(session, conversation, message)
                        }
                        val meta = buildString {
                            if (own || grouped) append(formatTime(message.timestampMillis))
                            if (message.isEdited) append(if (isEmpty()) "edited" else " · edited")
                            if (message.inThread && openThread != null) append(if (isEmpty()) "in a thread" else " · in a thread")
                            when (message.sendState) {
                                SendState.Sending -> append(" · sending")
                                SendState.Failed -> append(" · failed")
                                SendState.Sent -> if (own && (message.album.lastOrNull() ?: message).readBy.isNotEmpty()) append(" · read")
                            }
                        }
                        if (meta.isNotEmpty() || message.isPinned || message.network != null || message.sendState == SendState.Failed) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                // Merged chats: which network this message came over.
                                message.network?.let {
                                    RailTooltip(it.label) { NetworkIcon(it, size = 14.dp) }
                                    Spacer(Modifier.width(4.dp))
                                }
                                if (message.isPinned) {
                                    RailTooltip("Pinned") {
                                        Icon(Icons.Outlined.PushPin, "Pinned", Modifier.size(14.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                                    }
                                    Spacer(Modifier.width(4.dp))
                                }
                                Text(meta, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                if (message.sendState == SendState.Failed) {
                                    TextButton(onClick = { scope.launch { runCatching { conversation.retrySend(message.id) } } }) { Text("Retry") }
                                }
                            }
                        }
                    }
                }
                if (message.threadReplies > 0 && openThread != null) ThreadChip(message.threadReplies, onClick = { openThread(message) })
                pinStatus?.let { Text(it, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                reactionProblem?.let { Text(it, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.error) }
                if (message.reactions.isNotEmpty()) {
                    ReactionChips(
                        message.reactions,
                        session.media,
                        session.userId,
                        nameOf = { conversation.member(message, it).name },
                        onReact = ::react,
                        onMore = { picker = true }.takeIf { canReact },
                    )
                }
            }
            if (!own && !compact) actions()
        }
        if (compact) Box(Modifier.align(if (own) Alignment.TopStart else Alignment.TopEnd)) { actions() }
    }
}

@Composable
private fun HoverToolbar(
    message: TimelineEntry.Message,
    quickReactions: List<String>,
    onQuickReact: (String) -> Unit,
    onMoreReactions: (() -> Unit)?,
    onReply: () -> Unit,
    onThread: (() -> Unit)?,
    onEdit: () -> Unit,
    onCopy: () -> Unit,
    onDelete: () -> Unit,
    onPin: (() -> Unit)?,
    onForward: (() -> Unit)?,
    onSave: (() -> Unit)?,
) {
    Surface(
        shape = RoundedCornerShape(10.dp),
        tonalElevation = 3.dp,
        shadowElevation = 3.dp,
        modifier = Modifier.border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(10.dp)),
    ) {
        Row(Modifier.padding(horizontal = 2.dp), verticalAlignment = Alignment.CenterVertically) {
            quickReactions.forEach { e ->
                RailTooltip("React $e") {
                    Box(
                        Modifier.size(32.dp).clip(RoundedCornerShape(8.dp)).clickable { onQuickReact(e) },
                        contentAlignment = Alignment.Center,
                    ) { Text(e) }
                }
            }
            if (onMoreReactions != null) ToolbarIcon(Icons.Default.AddReaction, "More reactions", onMoreReactions)
            if (message.id is EventRef.Remote) ToolbarIcon(Icons.AutoMirrored.Filled.Reply, "Reply", onReply)
            if (onThread != null) ToolbarIcon(Icons.Default.Forum, if (message.inThread || message.threadReplies > 0) "Open thread" else "Reply in thread", onThread)
            if (message.isEditable) ToolbarIcon(Icons.Default.Edit, "Edit", onEdit)
            if (onForward != null) ToolbarIcon(Icons.AutoMirrored.Filled.Forward, "Forward", onForward)
            if (onPin != null) ToolbarIcon(Icons.Outlined.PushPin, if (message.isPinned) "Unpin" else "Pin", onPin)
            if (onSave != null) ToolbarIcon(Icons.Default.Download, "Save", onSave)
            if (plainText(message.body) != null) ToolbarIcon(Icons.Default.ContentCopy, "Copy text", onCopy)
            if (message.isOwn && message.body != MessageBody.Redacted) ToolbarIcon(Icons.Default.Delete, "Delete", onDelete)
        }
    }
}

@Composable
private fun ToolbarIcon(icon: ImageVector, label: String, onClick: () -> Unit) {
    RailTooltip(label) {
        Box(Modifier.size(32.dp).clip(RoundedCornerShape(8.dp)).clickable(onClick = onClick), contentAlignment = Alignment.Center) {
            Icon(icon, contentDescription = label, modifier = Modifier.size(18.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun MessageContent(session: MatrixSession, conversation: MergedConversation, message: TimelineEntry.Message) {
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    val scope = rememberCoroutineScope()
    when (val body = message.body) {
        is MessageBody.Text -> SelectionContainer {
            val mentionColor = MaterialTheme.colorScheme.primary
            Text(
                remember(body, mentionColor) { withMentions(body, mentionColor) },
                style = MaterialTheme.typography.bodyMedium,
                fontStyle = if (body.style == TextStyle.Notice) FontStyle.Italic else FontStyle.Normal,
            )
        }
        is MessageBody.Attachment -> {
            val openImage = LocalOpenImage.current
            AttachmentContent(session, body, onView = { openImage(message) })
        }
        is MessageBody.Voice -> {
            val player = LocalVoicePlayer.current
            VoiceContent(
                body,
                key = body.media.value,
                player = player,
                load = { session.media.content(body.media) },
                onOpenElsewhere = {
                    // Named after what it's played as; many bridges leave the ending out.
                    val name = body.filename.takeIf(ReceivedFiles::canOpenDirectly) ?: "voice-message.ogg"
                    scope.launch { openWithSystem(session, body.media, name) }
                },
            )
        }
        is MessageBody.Location -> LocationContent(body)
        is MessageBody.Poll -> {
            val id = message.id as? EventRef.Remote
            var confirmEnd by remember { mutableStateOf(false) }
            PollContent(
                poll = body,
                textColor = MaterialTheme.colorScheme.onSurface,
                canVote = id != null,
                onVote = { answers -> id?.let { scope.launch { runCatching { conversation.vote(it.eventId, answers) } } } },
                onEnd = if (message.isOwn) ({ confirmEnd = true }) else null,
            )
            if (confirmEnd && id != null) {
                AlertDialog(
                    onDismissRequest = { confirmEnd = false },
                    title = { Text("End poll?") },
                    text = { Text("Voting closes and everyone sees the final results.") },
                    confirmButton = {
                        TextButton(onClick = {
                            confirmEnd = false
                            scope.launch { runCatching { conversation.endPoll(id.eventId, body.question) } }
                        }) { Text("End poll") }
                    },
                    dismissButton = { TextButton(onClick = { confirmEnd = false }) { Text("Cancel") } },
                )
            }
        }
        MessageBody.Redacted -> Text("Message deleted", fontStyle = FontStyle.Italic, color = muted)
        is MessageBody.UnableToDecrypt -> Text("🔒 ${body.reason.explanation}", fontStyle = FontStyle.Italic, color = muted)
        is MessageBody.Unsupported -> Text(body.description, fontStyle = FontStyle.Italic, color = muted)
    }
}

/** One voice message plays at a time across the open conversation. */
val LocalVoicePlayer = staticCompositionLocalOf<VoicePlayer> { error("No VoicePlayer") }

/** Animated GIFs up to this size play inline; bigger ones show their thumbnail. */
internal const val MAX_INLINE_GIF_BYTES = 12L * 1024 * 1024

/**
 * Opens a photo or video full size in Windows' default app for it. The file is
 * named after what it really contains: the sender picks the filename, and a
 * program called a photo must never run. Returns why it wasn't opened, or null
 * when it was.
 */
internal suspend fun openPhoto(session: MatrixSession, photo: MessageBody.Attachment): String? = try {
    val bytes = session.media.content(photo.media)
    withContext(Dispatchers.IO) {
        val extension = MediaFiles.extensionOf(bytes) ?: error("this isn't a photo or video Nectar knows. Save it instead if you trust the sender.")
        val name = photo.filename.substringBeforeLast('.').replace(Regex("[^\\p{L}\\p{N} _-]"), "_").take(80).ifBlank { "photo" }
        // Own folder, as photos sent together can share a name.
        val dir = java.nio.file.Files.createTempDirectory("nectar-photo").toFile().apply { deleteOnExit() }
        val file = File(dir, "$name.$extension").apply {
            deleteOnExit()
            saveReceived(this, bytes)
        }
        java.awt.Desktop.getDesktop().open(file)
    }
    null
} catch (e: CancellationException) {
    throw e
} catch (e: Exception) {
    "Couldn't open: ${e.message}"
}

/** Saves [attachment] to [target]. Returns how it went. */
internal suspend fun saveAttachment(session: MatrixSession, attachment: MessageBody.Attachment, target: File): String = try {
    val bytes = session.media.content(attachment.media)
    withContext(Dispatchers.IO) { saveReceived(target, bytes) }
    "Saved to ${target.name}"
} catch (e: CancellationException) {
    throw e
} catch (e: Exception) {
    "Couldn't save: ${e.message}"
}

/**
 * Saves [ref] to a temp file and opens it with Windows' default app. Only
 * documents and media: a program or script somebody sent must never run from
 * a click in a chat. Returns why it wasn't opened, or null when it was.
 */
internal suspend fun openWithSystem(session: MatrixSession, ref: app.nectar.core.matrix.media.MediaRef, filename: String): String? {
    if (!ReceivedFiles.canOpenDirectly(filename)) return CANT_OPEN
    return try {
        val bytes = session.media.content(ref)
        withContext(Dispatchers.IO) {
            // Own folder, as files from different chats can share a name.
            val dir = java.nio.file.Files.createTempDirectory("nectar-open").toFile().apply { deleteOnExit() }
            val file = File(dir, ReceivedFiles.safeName(filename)).apply { deleteOnExit() }
            if (!saveReceived(file, bytes)) {
                // Without the mark, Office and other apps would trust it like your own file.
                file.delete()
                return@withContext "Couldn't mark this file as downloaded, so Nectar didn't open it. Save it instead if you trust the sender."
            }
            java.awt.Desktop.getDesktop().open(file)
            null
        }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        "Couldn't open: ${e.message}"
    }
}

private const val CANT_OPEN = "Nectar only opens documents, pictures, audio and video. Save this file instead, and only run it if you trust the sender."

@Composable
private fun AttachmentContent(session: MatrixSession, body: MessageBody.Attachment, onView: () -> Unit) {
    val scope = rememberCoroutineScope()
    var status by remember { mutableStateOf<String?>(null) }
    val view = Modifier.pointerHoverIcon(PointerIcon.Hand).clickable(onClickLabel = "Open", onClick = onView)
    Column {
        val animated = (body.mimetype == "image/gif" || body.mimetype == "image/webp") &&
            (body.sizeBytes ?: 0L) <= MAX_INLINE_GIF_BYTES
        if ((body.kind == AttachmentKind.Image || body.kind == AttachmentKind.Sticker) && animated) {
            val w = body.width?.takeIf { it > 0 } ?: 320
            val h = body.height?.takeIf { it > 0 } ?: 240
            val scale = minOf(1f, 320f / w, 320f / h)
            AnimatedImage(
                key = body.media.value,
                load = { session.media.content(body.media) },
                contentDescription = body.caption ?: body.filename,
                modifier = Modifier.size((w * scale).dp, (h * scale).dp).clip(RoundedCornerShape(8.dp)).then(view),
            )
        } else if (body.kind == AttachmentKind.Image || body.kind == AttachmentKind.Sticker) {
            val density = LocalDensity.current
            val maxPx = with(density) { 320.dp.roundToPx() }
            val image = rememberMatrixImage(session.media, body.thumbnail ?: body.media, maxPx, maxPx)
            if (image != null) {
                Image(image, contentDescription = body.caption ?: body.filename, modifier = Modifier.sizeIn(maxWidth = 320.dp, maxHeight = 320.dp).clip(RoundedCornerShape(8.dp)).then(view))
            } else {
                Box(Modifier.size(200.dp, 140.dp).clip(RoundedCornerShape(8.dp)).background(MaterialTheme.colorScheme.surface).then(view))
            }
        } else if (body.kind == AttachmentKind.Video) {
            VideoTile(session, body, view)
        } else {
            Text("📎 ${body.filename}" + (body.sizeBytes?.let { " (${formatFileSize(it)})" } ?: ""))
        }
        body.caption?.let { Text(it, style = MaterialTheme.typography.bodyMedium) }
        Row(verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = {
                val target = chooseSaveFile(body.filename) ?: return@TextButton
                status = "Saving…"
                scope.launch { status = saveAttachment(session, body, target) }
            }) { Text("Save…") }
            if (body.kind == AttachmentKind.Audio || body.kind == AttachmentKind.File) {
                TextButton(onClick = { if (body.isVideo) onView() else scope.launch { status = openWithSystem(session, body.media, body.filename) } }) { Text("Open") }
            }
            status?.let { Text(it, style = MaterialTheme.typography.labelSmall) }
        }
    }
}

/** A video in the chat: its still with a play button, or playing by itself if it's a GIF. */
@Composable
private fun VideoTile(session: MatrixSession, body: MessageBody.Attachment, modifier: Modifier) {
    val w = body.width?.takeIf { it > 0 } ?: 320
    val h = body.height?.takeIf { it > 0 } ?: 180
    // Never so narrow that the play button doesn't fit.
    val scale = minOf(320f / w, 320f / h)
    val size = DpSize((w * scale).coerceAtLeast(120f).dp, (h * scale).coerceAtLeast(120f).dp)
    val maxPx = with(LocalDensity.current) { 320.dp.roundToPx() }
    val image = rememberMatrixImage(session.media, body.thumbnail, maxPx, maxPx)
    val still: @Composable () -> Unit = {
        if (image != null) Image(image, contentDescription = body.caption ?: body.filename, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
    }
    val tile = Modifier.size(size).clip(RoundedCornerShape(8.dp)).background(Color.Black).then(modifier)
    if (body.isGif && (body.sizeBytes ?: 0L) <= MAX_INLINE_GIF_BYTES) {
        // Still while you're in another program, to leave the PC's processor alone.
        GifVideo(body, session.media::content, playing = LocalWindowInfo.current.isWindowFocused, tile, still)
        return
    }
    Box(tile, contentAlignment = Alignment.Center) {
        still()
        Icon(Icons.Default.PlayCircle, contentDescription = "Play video", modifier = Modifier.size(48.dp), tint = Color.White)
        if (image == null) {
            Text(
                body.filename + (body.sizeBytes?.let { " (${formatFileSize(it)})" } ?: ""),
                color = Color.White,
                style = MaterialTheme.typography.labelSmall,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.align(Alignment.BottomStart).padding(8.dp),
            )
        }
    }
}

@Composable
private fun Composer(
    session: MatrixSession,
    conversation: MergedConversation,
    chatKey: Any,
    staged: StagedFiles,
    mode: ComposerMode,
    onModeChange: (ComposerMode) -> Unit,
    focus: FocusRequester,
    placeholder: String,
) {
    val scope = rememberCoroutineScope()
    var draft by remember(chatKey) { mutableStateOf(TextFieldValue("")) }
    // What was typed before Edit took over the box, restored on cancel.
    var savedDraft by remember(chatKey) { mutableStateOf<MentionText?>(null) }
    val mentions = remember(chatKey) { MentionDraft() }
    fun fill(message: MentionText) {
        draft = TextFieldValue(message.text, selection = TextRange(message.text.length))
        mentions.load(message)
    }

    /** What's typed and who's mentioned in it, with a last emoticon that never got the space that converts it. */
    fun outgoing(): MentionText =
        MentionDraft(mentions.current).apply { if (DesktopPrefs.general.value.autoEmoji) sync(Emoticons.finish(draft.text)) }.current.trimmed()
    var error by remember(chatKey) { mutableStateOf<String?>(null) }
    var scheduling by remember(chatKey) { mutableStateOf(false) }
    var addMenu by remember(chatKey) { mutableStateOf(false) }
    var picking by remember(chatKey) { mutableStateOf<Picker?>(null) }
    val recorder = remember(chatKey) { VoiceRecorder(scope) }
    var recording by remember(chatKey) { mutableStateOf(false) }
    DisposableEffect(recorder) { onDispose { if (recording) recorder.cancel() } }
    val entries by conversation.entries.collectAsState()

    /** The event a reply mode points at, so polls, GIFs and voice can reply too. */
    fun replyTarget(): String? = ((mode as? ComposerMode.Reply)?.message?.id as? EventRef.Remote)?.eventId

    fun clearReply() {
        if (mode is ComposerMode.Reply) onModeChange(ComposerMode.New)
    }

    fun startRecording() {
        runCatching { recorder.start() }
            .onSuccess { recording = true; error = null }
            .onFailure { error = it.message ?: "Couldn't start recording." }
    }

    fun finishRecording() {
        recording = false
        val replyTo = replyTarget()
        clearReply()
        scope.launch {
            runCatching {
                val clip = recorder.finish() ?: return@runCatching
                conversation.sendVoice(clip.file, "audio/ogg", clip.durationMillis, clip.waveform, inReplyTo = replyTo)
            }.onFailure { error = "Couldn't send the voice message: ${it.message}" }
        }
    }

    fun startEdit(message: TimelineEntry.Message) {
        val body = message.body as? MessageBody.Text ?: return
        if (savedDraft == null) savedDraft = mentions.current
        fill(MentionText(body.body, Mentions.inMessage(body)))
        onModeChange(ComposerMode.Edit(message))
    }

    fun cancel() {
        if (mode is ComposerMode.Edit) fill(savedDraft ?: MentionText(""))
        savedDraft = null
        onModeChange(ComposerMode.New)
    }

    val latestMode by rememberUpdatedState(mode)
    // Text that failed to send with its files comes back, once no edit has the box.
    LaunchedEffect(staged.unsentText, mode is ComposerMode.Edit) {
        val unsent = staged.unsentText
        if (unsent == null || mode is ComposerMode.Edit) return@LaunchedEffect
        fill(if (draft.text.isEmpty()) unsent else unsent.withLine(mentions.current))
        staged.unsentText = null
    }

    // The timeline's Edit button lands here too.
    LaunchedEffect(mode) {
        val m = mode
        if (m is ComposerMode.Edit && draft.text != (m.message.body as? MessageBody.Text)?.body) startEdit(m.message)
    }

    fun send() {
        val message = outgoing()
        val text = message.text
        val current = mode
        // An edit changes text only, so files wait for the next message.
        val withFiles = current !is ComposerMode.Edit && !staged.isEmpty
        val canSend = if (withFiles) staged.isReady else text.isNotEmpty()
        if (!canSend) return
        val restore = mentions.current
        fill(savedDraft?.takeIf { current is ComposerMode.Edit } ?: MentionText(""))
        savedDraft = null
        onModeChange(ComposerMode.New)
        if (withFiles) {
            val replyTo = ((current as? ComposerMode.Reply)?.message?.id as? EventRef.Remote)?.eventId
            staged.send(conversation, message, replyTo) { reason, withReply ->
                error = reason
                if (withReply && current is ComposerMode.Reply && latestMode == ComposerMode.New) onModeChange(current)
            }
            return
        }
        scope.launch {
            runCatching {
                when (current) {
                    is ComposerMode.Reply -> (current.message.id as? EventRef.Remote)?.let { conversation.reply(text, it.eventId, message.mentions) }
                        ?: conversation.sendText(text, message.mentions)
                    is ComposerMode.Edit -> conversation.edit(current.message.id, text, message.mentions)
                    ComposerMode.New -> conversation.sendText(text, message.mentions)
                }
            }.onFailure {
                fill(restore)
                onModeChange(current)
                error = it.message ?: "Couldn't send."
            }
        }
    }

    val mentioning = remember(draft) { if (draft.selection.collapsed) MentionQuery.at(draft.text, draft.selection.end) else null }
    var people by remember(conversation) { mutableStateOf<List<MentionCandidate>>(emptyList()) }
    // Asked again for each "@", so people who've joined since are there too.
    LaunchedEffect(conversation, mentioning != null) {
        if (mentioning == null) return@LaunchedEffect
        try {
            conversation.mentionCandidates().collect { people = it }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            error = "Couldn't load who's in this chat: ${e.message}"
        }
    }
    // Esc closes the list for the "@" it's open for.
    var closedFor by remember(chatKey, mentioning == null) { mutableStateOf<Int?>(null) }
    val suggestions = remember(mentioning, people, closedFor) {
        mentioning?.takeIf { it.start != closedFor && !mentions.isDone(it) }?.matches(people).orEmpty()
    }
    var selected by remember(suggestions) { mutableIntStateOf(0) }
    fun mention(person: MentionCandidate) {
        val cursor = mentions.pick(mentioning ?: return, person)
        draft = TextFieldValue(mentions.current.text, selection = TextRange(cursor))
        runCatching { focus.requestFocus() }
    }

    Column(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp)) {
        error?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
        when (val m = mode) {
            is ComposerMode.Reply -> ModeBar(
                "Replying to ${m.message.senderName ?: m.message.senderId}",
                plainText(m.message.body),
                onCancel = ::cancel,
            )
            is ComposerMode.Edit -> ModeBar("Editing your message", "Esc to cancel · Enter to save", onCancel = ::cancel)
            ComposerMode.New -> Unit
        }
        if (conversation.isMerged && mode !is ComposerMode.Edit) {
            val route by conversation.sendRoute.collectAsState()
            val replyNetwork = (mode as? ComposerMode.Reply)?.message?.network
            NetworkSwitcher(
                options = conversation.sendOptions,
                current = route,
                replyNetwork = replyNetwork,
                onChoose = conversation::chooseSendRoom,
            )
        }
        if (recording) {
            RecordingBar(recorder, onCancel = { recording = false; recorder.cancel() }, onSend = ::finishRecording)
            return@Column
        }
        if (suggestions.isNotEmpty()) MentionPicker(suggestions, selected, session.media, ::mention)
        val showFiles = mode !is ComposerMode.Edit && !staged.isEmpty
        if (showFiles) StagedFilesBar(staged)
        Row(verticalAlignment = Alignment.Bottom) {
            Box {
                IconButton(onClick = { addMenu = true }, enabled = mode !is ComposerMode.Edit) { Icon(Icons.Default.AddCircle, contentDescription = "Send a file, GIF, poll or location") }
                DropdownMenu(expanded = addMenu, onDismissRequest = { addMenu = false }) {
                    DropdownMenuItem(
                        text = { Text("Upload files") },
                        leadingIcon = { Icon(Icons.Default.AttachFile, null) },
                        onClick = {
                            addMenu = false
                            chooseOpenFiles().forEach { file -> staged.add(file) { error = it } }
                            runCatching { focus.requestFocus() }
                        },
                    )
                    DropdownMenuItem(text = { Text("GIF") }, leadingIcon = { Icon(Icons.Default.Gif, null) }, onClick = { addMenu = false; picking = Picker.Gif })
                    DropdownMenuItem(text = { Text("Poll") }, leadingIcon = { Icon(Icons.Default.Poll, null) }, onClick = { addMenu = false; picking = Picker.Poll })
                    DropdownMenuItem(text = { Text("Location") }, leadingIcon = { Icon(Icons.Default.Place, null) }, onClick = { addMenu = false; picking = Picker.Location })
                }
            }
            OutlinedTextField(
                value = draft,
                onValueChange = { v ->
                    // ":P " becomes "😛 " once the space is typed (only when text was added at the cursor).
                    val typed = v.text.length > draft.text.length && v.selection.collapsed
                    draft = (if (typed && DesktopPrefs.general.value.autoEmoji) Emoticons.afterTyping(v.text, v.selection.start) else null)
                        ?.let { (t, c) -> v.copy(text = t, selection = TextRange(c)) } ?: v
                    mentions.sync(draft.text, draft.selection.end)
                    error = null
                },
                placeholder = { Text(if (showFiles) "Add a message, or press Enter to send" else placeholder, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                shape = RoundedCornerShape(20.dp),
                maxLines = 8,
                trailingIcon = {
                    RailTooltip("Add a GIF") {
                        IconButton(onClick = { picking = Picker.Gif }, enabled = mode !is ComposerMode.Edit) { Icon(Icons.Default.Gif, contentDescription = "Add a GIF") }
                    }
                },
                modifier = Modifier
                    .weight(1f)
                    .heightIn(min = 48.dp)
                    .focusRequester(focus)
                    .onPreviewKeyEvent { e ->
                        if (e.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                        when {
                            suggestions.isNotEmpty() && !e.isShiftPressed && !e.isCtrlPressed && when (e.key) {
                                Key.DirectionDown -> { selected = (selected + 1) % suggestions.size; true }
                                Key.DirectionUp -> { selected = (selected + suggestions.size - 1) % suggestions.size; true }
                                Key.Enter, Key.NumPadEnter, Key.Tab -> { mention(suggestions[selected]); true }
                                Key.Escape -> { closedFor = mentioning?.start; true }
                                else -> false
                            } -> true
                            (e.key == Key.Enter || e.key == Key.NumPadEnter) && !e.isShiftPressed -> { send(); true }
                            e.key == Key.V && e.isCtrlPressed && !e.isShiftPressed && mode !is ComposerMode.Edit ->
                                stageFromClipboard(staged) { error = it }
                            e.key == Key.Escape && mode != ComposerMode.New -> { cancel(); true }
                            // Discord: Up in an empty box edits your last message.
                            e.key == Key.DirectionUp && draft.text.isEmpty() -> {
                                val last = entries.lastOrNull { it is TimelineEntry.Message && it.isOwn && it.isEditable } as? TimelineEntry.Message
                                if (last != null) { startEdit(last); true } else false
                            }
                            else -> false
                        }
                    },
            )
            // Scheduled messages go to the chat itself, so not from a thread.
            if (conversation.threadRoot == null) IconButton(onClick = { scheduling = true }, enabled = draft.text.isNotBlank() && mode == ComposerMode.New && !showFiles) {
                Icon(Icons.Default.Schedule, contentDescription = "Send later")
            }
            if (draft.text.isBlank() && mode !is ComposerMode.Edit && !showFiles) {
                RailTooltip("Record a voice message") {
                    IconButton(onClick = ::startRecording) { Icon(Icons.Default.Mic, contentDescription = "Record a voice message") }
                }
            } else {
                IconButton(onClick = ::send, enabled = if (showFiles) staged.isReady else draft.text.isNotBlank()) {
                    Icon(Icons.AutoMirrored.Filled.Send, contentDescription = if (mode is ComposerMode.Edit) "Save edit" else "Send")
                }
            }
        }
    }
    when (picking) {
        Picker.Gif -> GifPickerDialog(
            onPick = { gif ->
                picking = null
                staged.add("the GIF", { error = it }) { downloadGif(gif) }
                runCatching { focus.requestFocus() }
            },
            onOpenSettings = { picking = Picker.GifSettings },
            onDismiss = { picking = null },
        )
        Picker.GifSettings -> SendingSettingsDialog(onDismiss = { picking = Picker.Gif })
        Picker.Poll -> CreatePollDialog(
            onCreate = { question, answers, multiple, anonymous ->
                picking = null
                scope.launch {
                    runCatching { conversation.createPoll(question, answers, if (multiple) answers.size else 1, anonymous) }
                        .onFailure { error = "Couldn't create the poll: ${it.message}" }
                }
            },
            onDismiss = { picking = null },
        )
        Picker.Location -> LocationPickerDialog(
            onSend = { point, label, mine ->
                picking = null
                val replyTo = replyTarget()
                clearReply()
                scope.launch {
                    runCatching { conversation.sendLocation(point, label, isSenderLocation = mine, inReplyTo = replyTo) }
                        .onFailure { error = "Couldn't send the location: ${it.message}" }
                }
            },
            onDismiss = { picking = null },
        )
        null -> Unit
    }
    if (scheduling) {
        ScheduleDialog(
            onDismiss = { scheduling = false },
            onSchedule = { at ->
                scheduling = false
                val message = outgoing()
                fill(MentionText(""))
                val roomId = conversation.roomFor()
                scope.launch {
                    runCatching { session.scheduler.schedule(roomId, message.text, at, message.mentions) }.onFailure {
                        fill(message)
                        error = it.message ?: "Couldn't schedule that message."
                    }
                }
            },
        )
    }
}

/**
 * "Sending on" for a linked person's merged chat. Follows the network they
 * last wrote on until you pick one; a reply always goes to the quoted
 * message's network.
 */
@Composable
private fun NetworkSwitcher(
    options: List<SendRoute>,
    current: SendRoute?,
    replyNetwork: app.nectar.core.matrix.contacts.Network?,
    onChoose: (String?) -> Unit,
) {
    var open by remember { mutableStateOf(false) }
    val locked = replyNetwork != null
    val shown = replyNetwork ?: current?.network
    Row(Modifier.fillMaxWidth().padding(start = 52.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(
            if (locked) "Replying on" else "Sending on",
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.width(8.dp))
        Box {
            Row(
                Modifier.clip(RoundedCornerShape(50)).clickable(enabled = !locked) { open = true }.padding(horizontal = 6.dp, vertical = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                shown?.let {
                    NetworkIcon(it, size = 16.dp)
                    Spacer(Modifier.width(6.dp))
                    Text(it.label, style = MaterialTheme.typography.labelMedium)
                }
                if (!locked) Icon(Icons.Default.ArrowDropDown, contentDescription = "Change network", tint = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
                DropdownMenuItem(
                    text = {
                        Column {
                            Text("Automatic")
                            Text("Where they last messaged you", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    },
                    trailingIcon = { if (current?.automatic == true) Icon(Icons.Default.Check, "Selected") },
                    onClick = { open = false; onChoose(null) },
                )
                options.forEach { option ->
                    DropdownMenuItem(
                        text = { Text(option.network.label) },
                        leadingIcon = { NetworkIcon(option.network, size = 20.dp) },
                        trailingIcon = { if (current?.automatic == false && current.roomId == option.roomId) Icon(Icons.Default.Check, "Selected") },
                        onClick = { open = false; onChoose(option.roomId) },
                    )
                }
            }
        }
        if (current?.automatic == true && !locked) {
            Spacer(Modifier.width(6.dp))
            Text("auto", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.outline)
        }
    }
}

@Composable
private fun ModeBar(title: String, detail: String?, onCancel: () -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .padding(start = 48.dp, end = 8.dp, bottom = 4.dp)
            .clip(RoundedCornerShape(10.dp))
            .background(MaterialTheme.colorScheme.surfaceContainerHigh)
            .padding(start = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f).padding(vertical = 6.dp)) {
            Text(title, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary, maxLines = 1, overflow = TextOverflow.Ellipsis)
            detail?.let {
                Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
        IconButton(onClick = onCancel) { Icon(Icons.Default.Close, contentDescription = "Cancel") }
    }
}

private fun chooseOpenFiles(): List<File> {
    val dialog = FileDialog(null as Frame?, "Add files", FileDialog.LOAD)
    dialog.isMultipleMode = true
    dialog.isVisible = true
    return dialog.files.toList()
}

internal fun chooseSaveFile(suggested: String): File? {
    val dialog = FileDialog(null as Frame?, "Save", FileDialog.SAVE)
    dialog.file = ReceivedFiles.safeName(suggested)
    dialog.isVisible = true
    val name = dialog.file ?: return null
    return File(dialog.directory, name)
}


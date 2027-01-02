package app.nectar.ui.conversation

import app.nectar.ui.components.readableWidth
import app.nectar.ui.components.ScrollingSheet
import app.nectar.ui.components.isWideWindow
import androidx.compose.foundation.layout.consumeWindowInsets
import app.nectar.ui.components.ConversationWidth
import app.nectar.ui.components.NetworkBadge
import app.nectar.ui.components.NetworkChip
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.Check
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import app.nectar.ui.media.LocalMediaLoader
import androidx.compose.foundation.content.contentReceiver
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.rememberTextFieldState
import app.nectar.share.IncomingShares
import app.nectar.ui.media.AnimatedImage
import app.nectar.ui.media.isSmallAnimation
import app.nectar.ui.media.mayAnimate
import app.nectar.ui.media.rememberAnimation
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import app.nectar.ui.security.UnableToDecryptContent
import app.nectar.calls.CallPermissions
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Forward
import androidx.compose.material.icons.automirrored.filled.Reply
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Done
import androidx.compose.material.icons.filled.DoneAll
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.outlined.AddReaction
import androidx.compose.material.icons.outlined.AttachFile
import androidx.compose.material.icons.outlined.Call
import androidx.compose.material.icons.outlined.Videocam
import androidx.compose.material.icons.outlined.LocationOn
import androidx.compose.material.icons.outlined.Poll
import androidx.compose.material.icons.outlined.Audiotrack
import androidx.compose.material.icons.outlined.Cancel
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Description
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.Image
import androidx.compose.material.icons.outlined.Forum
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.OpenInNew
import androidx.compose.material.icons.outlined.Person
import androidx.compose.material.icons.outlined.PushPin
import androidx.compose.material.icons.outlined.PlayCircle
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Schedule
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material.icons.outlined.Translate
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SmallFloatingActionButton
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.fromHtml
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withLink
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.nectar.core.matrix.media.MediaRef
import app.nectar.core.matrix.mentions.MentionCandidate
import app.nectar.core.matrix.mentions.MentionDraft
import app.nectar.core.matrix.mentions.MentionQuery
import app.nectar.core.matrix.mentions.MentionText
import app.nectar.core.matrix.mentions.Mentions
import app.nectar.core.matrix.scheduling.ScheduledMessage
import app.nectar.core.matrix.search.MessageTarget
import android.Manifest
import android.content.pm.PackageManager
import androidx.compose.runtime.DisposableEffect
import androidx.core.content.ContextCompat
import app.nectar.calls.ChatCallOption
import app.nectar.ui.shared.CreatePollDialog
import app.nectar.ui.shared.MessageKeyboard
import app.nectar.ui.shared.NotPassedOn
import app.nectar.ui.shared.PollContent
import app.nectar.ui.shared.formatDay
import app.nectar.ui.shared.formatFileSize
import app.nectar.ui.shared.formatTime
import app.nectar.voice.VoiceRecorder
import app.nectar.voice.VoiceRecording
import app.nectar.ui.location.LocationPickerDialog
import app.nectar.ui.location.OsmMap
import app.nectar.ui.location.openLocation
import app.nectar.core.matrix.timeline.SendRoute
import app.nectar.core.matrix.timeline.AttachmentKind
import app.nectar.core.matrix.timeline.EventRef
import app.nectar.core.matrix.timeline.MemberInfo
import app.nectar.core.matrix.timeline.MessageBody
import app.nectar.core.matrix.timeline.PhotoAlbums
import app.nectar.core.matrix.timeline.Threads
import app.nectar.core.matrix.timeline.ReplyPreview
import app.nectar.core.matrix.timeline.SendState
import app.nectar.core.matrix.timeline.TextStyle
import app.nectar.core.matrix.timeline.ReactionRules
import app.nectar.core.matrix.timeline.TimelineEntry
import app.nectar.ui.media.Avatar
import app.nectar.ui.media.GifVideo
import app.nectar.ui.media.MediaViewer
import app.nectar.core.matrix.timeline.Forwarding
import app.nectar.ui.share.OutgoingShare
import app.nectar.ui.media.openFile
import app.nectar.ui.media.playsInline
import app.nectar.ui.media.rememberPreview
import app.nectar.ui.media.rememberMatrixBitmap
import app.nectar.ui.scheduled.ScheduleDialog
import app.nectar.ui.scheduled.formatScheduleTime
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import app.nectar.prefs.AppPrefs
import app.nectar.translation.MessageTranslation
import app.nectar.translation.MessageTranslator
import app.nectar.core.matrix.util.Emoticons
import app.nectar.core.matrix.util.Links

private val QUICK_REACTIONS = listOf("👍", "❤️", "😂", "😮", "😢", "🙏")

/** Consecutive messages from one sender closer than this share a bubble group. */
private const val GROUP_WINDOW_MS = 5 * 60_000L

/**
 * One open chat: grouped message bubbles with replies, reactions, read
 * receipts and link previews; swipe a message to reply, long-press for
 * actions; a composer with reply/edit, attachments and send-later.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ConversationScreen(
    viewModel: ConversationViewModel,
    onBack: () -> Unit,
    onOpenScheduled: () -> Unit,
    onOpenDetails: () -> Unit,
    /** Searches this chat. */
    onSearch: () -> Unit,
    onOpenUser: (String) -> Unit,
    /** Ways to call this chat's person; computed on tap so contact links are current. */
    callOptions: () -> List<ChatCallOption> = { emptyList() },
    /** Starts a Matrix video call; null when this chat has no Matrix side. */
    onVideoCall: (() -> Unit)? = null,
    /** Shown above the messages while a call is on in this chat. */
    callBanner: @Composable () -> Unit = {},
    /** Forward: pick another chat to send this message to. */
    onForward: (TimelineEntry.Message) -> Unit = {},
    /** Opens the thread a message is in, or starts one from it. Null when this is a thread itself. */
    onOpenThread: ((TimelineEntry.Message) -> Unit)? = null,
    /** Lists this chat's threads. */
    onOpenThreads: () -> Unit = {},
) {
    val entries by viewModel.entries.collectAsStateWithLifecycle()
    val isThread = onOpenThread == null
    val info by viewModel.info.collectAsStateWithLifecycle()
    val paginating by viewModel.paginating.collectAsStateWithLifecycle()
    val reachedStart by viewModel.reachedStart.collectAsStateWithLifecycle()
    val reachedEnd by viewModel.reachedEnd.collectAsStateWithLifecycle()
    val focusTarget by viewModel.focusTarget.collectAsStateWithLifecycle()
    // Threads stay open in a thread itself, and around a found message, which may be in one.
    val folds = !isThread && focusTarget == null
    /** What the chat draws: [entries] with photos sent together as one row, and so are replies in a thread. */
    val rows = remember(entries, folds) { PhotoAlbums.group(if (folds) Threads.fold(entries) else entries) }
    val error by viewModel.error.collectAsStateWithLifecycle()
    val scheduled by viewModel.scheduled.collectAsStateWithLifecycle()
    val ready by viewModel.ready.collectAsStateWithLifecycle()
    val typing by viewModel.typing.collectAsStateWithLifecycle()
    val sendOptions by viewModel.sendOptions.collectAsStateWithLifecycle()
    val sendRoom by viewModel.sendRoom.collectAsStateWithLifecycle()
    val sharedText by viewModel.sharedText.collectAsStateWithLifecycle()
    val pendingAttachments by viewModel.pendingAttachments.collectAsStateWithLifecycle()
    val translations = viewModel.translations
    val autoTranslate by viewModel.autoTranslate.collectAsStateWithLifecycle()
    val translationQuestion by translations.question.collectAsStateWithLifecycle()
    val allWantedLanguages by translations.wanted.collectAsStateWithLifecycle()
    val downloadedLanguages by MessageTranslator.downloaded.collectAsStateWithLifecycle()
    // They arrive one by one.
    val wantedLanguages = allWantedLanguages - downloadedLanguages.orEmpty()
    val downloadingLanguages by MessageTranslator.downloading.collectAsStateWithLifecycle()

    val context = LocalContext.current
    val clipboard = LocalClipboardManager.current
    val scope = rememberCoroutineScope()
    val snackbar = remember { SnackbarHostState() }
    // Leaving a found message starts at the latest ones, not where you'd scrolled to.
    val listState = key(focusTarget) { rememberLazyListState() }

    var replyingTo by remember { mutableStateOf<TimelineEntry.Message?>(null) }
    var editing by remember { mutableStateOf<TimelineEntry.Message?>(null) }
    var actionsFor by remember { mutableStateOf<TimelineEntry.Message?>(null) }
    var pickingEmojiFor by remember { mutableStateOf<TimelineEntry.Message?>(null) }
    var confirmDelete by remember { mutableStateOf<TimelineEntry.Message?>(null) }
    var callPicker by remember { mutableStateOf<List<ChatCallOption>?>(null) }
    var pickingLocation by remember { mutableStateOf(false) }
    var creatingPoll by remember { mutableStateOf(false) }

    LaunchedEffect(error) {
        error?.let {
            snackbar.showSnackbar(it)
            viewModel.dismissError()
        }
    }
    fun toast(message: String) {
        scope.launch { snackbar.showSnackbar(message) }
    }
    fun startCall() {
        val options = callOptions()
        if (!placeCallDirectly(context, options)) callPicker = options
    }
    // Contacts (to find their "Voice call" row) and phone (Signal and Telegram
    // guard their call screens with it). Either way, carry on with what we have.
    val callPermissions = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { startCall() }
    fun openAttachment(body: MessageBody.Attachment, share: Boolean = false) {
        if (!share && (body.kind == AttachmentKind.Image || body.kind == AttachmentKind.Sticker || body.isVideo)) {
            viewModel.viewing = body
            return
        }
        scope.launch {
            // Big files take a while to download; say so, or Share looks dead.
            val preparing = if (share) launch { snackbar.showSnackbar("Getting ${body.filename} ready to share…", duration = SnackbarDuration.Indefinite) } else null
            try {
                val file = viewModel.downloadToCache(body.media, body.filename)
                preparing?.cancel()
                if (share) {
                    if (!OutgoingShare.file(context, file, body.mimetype, body.caption)) snackbar.showSnackbar("Couldn't open the share sheet")
                } else if (!openFile(context, file, body.mimetype)) {
                    snackbar.showSnackbar("No app on this phone can open ${body.filename}")
                }
            } catch (e: kotlin.coroutines.cancellation.CancellationException) {
                throw e
            } catch (e: Exception) {
                preparing?.cancel()
                snackbar.showSnackbar("Couldn't download: ${e.message ?: e}")
            }
        }
    }
    /** The message last jumped to from a reply. */
    var jumpedTo by remember { mutableStateOf<String?>(null) }
    fun scrollTo(eventId: String) {
        jumpedTo = eventId
        val reversedIndex = rows.asReversed().indexOfFirst { it is TimelineEntry.Message && it.shows(EventRef.Remote(eventId)) }
        if (reversedIndex >= 0) scope.launch { listState.animateScrollToItem(reversedIndex) } else toast("That message is further back")
    }

    viewModel.viewing?.let { body ->
        MediaViewer(
            attachment = body,
            download = { viewModel.downloadToCache(body.media, body.filename) },
            onError = ::toast,
            onDismiss = { viewModel.viewing = null },
        )
    }
    translationQuestion?.let { TranslationQuestionDialog(it, translations, downloadedLanguages.orEmpty()) }
    actionsFor?.let { entry ->
        val hasThread = entry.inThread || entry.threadReplies > 0
        val canThread by produceState(hasThread, entry.id) { value = hasThread || (onOpenThread != null && viewModel.canStartThreads(entry)) }
        val translatable = entry.translatableText()
        val translation = translations.shown.value[entry.translationKey]?.takeIf { it.source == translatable }
        MessageActionsSheet(
            entry = entry,
            reactionRules = rememberReactionRules(entry, viewModel),
            canTranslate = translatable != null,
            translation = translation,
            onTranslate = { translatable?.let { translations.translate(entry.translationKey, it, entry.senderId) } },
            onHideTranslation = { translations.hide(entry.translationKey) },
            onCopyTranslation = {
                (translation as? MessageTranslation.Done)?.let {
                    clipboard.setText(AnnotatedString(it.text))
                    toast("Copied")
                }
            },
            onDismiss = { actionsFor = null },
            onReact = { viewModel.toggleReaction(entry.id, it) },
            onMoreReactions = { pickingEmojiFor = entry },
            onReply = { replyingTo = entry; editing = null },
            onEdit = { editing = entry; replyingTo = null },
            onCopy = {
                (entry.body as? MessageBody.Text)?.let {
                    clipboard.setText(AnnotatedString(it.body))
                    toast("Copied")
                }
            },
            onShare = {
                when (val body = entry.body) {
                    is MessageBody.Attachment -> openAttachment(body, share = true)
                    is MessageBody.Voice -> openAttachment(body.asAttachment(), share = true)
                    else -> OutgoingShare.textFor(body)?.let { text ->
                        if (!OutgoingShare.text(context, text)) toast("Couldn't open the share sheet")
                    }
                }
            },
            onOpen = { (entry.body as? MessageBody.Attachment)?.let { openAttachment(it) } },
            onRetry = { viewModel.retrySend(entry.id) },
            onCancelSend = { viewModel.cancelSend(entry.id) },
            onPin = { viewModel.setPinned(entry, !entry.isPinned, ::toast) },
            onDelete = { confirmDelete = entry },
            onViewSender = { onOpenUser(entry.senderId) },
            onForward = { onForward(entry) },
            onThread = onOpenThread?.takeIf { canThread }?.let { open -> { open(entry) } },
        )
    }
    if (pickingLocation) {
        LocationPickerDialog(
            onSend = { point, mine, label ->
                pickingLocation = false
                viewModel.sendLocation(point, mine, label, (replyingTo?.id as? EventRef.Remote)?.eventId)
                replyingTo = null
            },
            onDismiss = { pickingLocation = false },
        )
    }
    if (creatingPoll) {
        CreatePollDialog(
            onCreate = { question, answers, multiple, anonymous ->
                viewModel.createPoll(question, answers, multiple, anonymous) { creatingPoll = false }
            },
            onDismiss = { creatingPoll = false },
        )
    }
    callPicker?.let { options ->
        CallPickerSheet(
            context = context,
            name = info?.name ?: "",
            options = options,
            onError = ::toast,
            onDismiss = { callPicker = null },
        )
    }
    pickingEmojiFor?.let { entry ->
        EmojiPickerSheet(rememberReactionRules(entry, viewModel), onPick = { viewModel.toggleReaction(entry.id, it) }, onDismiss = { pickingEmojiFor = null })
    }
    confirmDelete?.let { entry ->
        AlertDialog(
            onDismissRequest = { confirmDelete = null },
            title = { Text("Delete message?") },
            text = { Text("It's removed for everyone. Bridged networks may keep their copy.") },
            confirmButton = {
                TextButton(onClick = {
                    confirmDelete = null
                    viewModel.delete(entry.id)
                }) { Text("Delete", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = { TextButton(onClick = { confirmDelete = null }) { Text("Cancel") } },
        )
    }

    Scaffold(
        topBar = {
            TopAppBar(
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") } },
                title = {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.clickable(enabled = !isThread, onClick = onOpenDetails),
                    ) {
                        info?.let {
                            Avatar(it.name, it.avatarUrl, size = 36.dp)
                            Spacer(Modifier.width(12.dp))
                            Column {
                                Text(if (isThread) "Thread" else it.name, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.titleMedium)
                                val subtitle = when {
                                    typing.isNotEmpty() -> typingText(typing)
                                    isThread -> it.name
                                    !it.isDirect && it.memberCount > 0 -> "${it.memberCount} members"
                                    else -> null
                                }
                                subtitle?.let { s ->
                                    Text(
                                        s,
                                        style = MaterialTheme.typography.labelSmall,
                                        color = if (typing.isNotEmpty()) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 1,
                                    )
                                }
                            }
                        }
                    }
                },
                actions = actions@{
                    // The chat itself has these.
                    if (isThread) return@actions
                    IconButton(onClick = {
                        val missing = CallPermissions.missing(context)
                        if (missing.isNotEmpty() && CallPermissions.wouldHelp(callOptions())) {
                            callPermissions.launch(missing)
                        } else {
                            startCall()
                        }
                    }) { Icon(Icons.Outlined.Call, "Call") }
                    onVideoCall?.let { IconButton(onClick = it) { Icon(Icons.Outlined.Videocam, "Video call") } }
                    IconButton(onClick = onSearch) { Icon(Icons.Outlined.Search, "Search this chat") }
                    // The rest in a menu: with large text, more buttons leave no room for the name.
                    Box {
                        var menu by remember { mutableStateOf(false) }
                        IconButton(onClick = { menu = true }) { Icon(Icons.Filled.MoreVert, "More") }
                        DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                            DropdownMenuItem(
                                text = { Text("Chat info and media") },
                                leadingIcon = { Icon(Icons.Outlined.Info, null) },
                                onClick = { menu = false; onOpenDetails() },
                            )
                            DropdownMenuItem(
                                text = { Text("Threads") },
                                leadingIcon = { Icon(Icons.Outlined.Forum, null) },
                                onClick = { menu = false; onOpenThreads() },
                            )
                            DropdownMenuItem(
                                text = { Text("Scheduled messages") },
                                leadingIcon = { Icon(Icons.Outlined.Schedule, null) },
                                onClick = { menu = false; onOpenScheduled() },
                            )
                            DropdownMenuItem(
                                text = { Text("Auto-translate") },
                                leadingIcon = { Icon(Icons.Outlined.Translate, null) },
                                trailingIcon = { if (autoTranslate) Icon(Icons.Filled.Check, "On") },
                                onClick = {
                                    menu = false
                                    val on = !autoTranslate
                                    viewModel.setAutoTranslate(on)
                                    toast(if (on) "Messages in other languages will be translated on this phone" else "Auto-translate is off")
                                },
                            )
                        }
                    }
                },
            )
        },
        snackbarHost = { SnackbarHost(snackbar) },
        modifier = Modifier.imePadding(),
    ) { padding ->
        Column(Modifier.padding(padding).consumeWindowInsets(padding).fillMaxSize().readableWidth(ConversationWidth)) {
            callBanner()
            Box(Modifier.weight(1f)) {
                Timeline(
                    entries = rows,
                    messageCount = entries.size,
                    jumpedTo = jumpedTo,
                    listState = listState,
                    isDirect = info?.isDirect == true,
                    paginating = paginating,
                    reachedStart = reachedStart,
                    reachedEnd = reachedEnd,
                    target = focusTarget,
                    viewModel = viewModel,
                    onLoadOlder = viewModel::loadOlder,
                    onLoadNewer = viewModel::loadNewer,
                    onLeaveFocus = viewModel::leaveFocus,
                    onSeenLatest = viewModel::markAsRead,
                    onReact = { entry, key -> viewModel.toggleReaction(entry.id, key) },
                    onLongPress = { actionsFor = it },
                    onSwipeReply = { replyingTo = it; editing = null },
                    onOpenAttachment = { openAttachment(it) },
                    onOpenUser = onOpenUser,
                    onJumpToReply = ::scrollTo,
                    onOpenThread = onOpenThread,
                    modifier = Modifier.fillMaxSize(),
                )
                val scrolledUp by remember(listState) { derivedStateOf { listState.firstVisibleItemIndex > 3 } }
                androidx.compose.animation.AnimatedVisibility(
                    visible = scrolledUp || focusTarget != null,
                    enter = fadeIn(),
                    exit = fadeOut(),
                    modifier = Modifier.align(Alignment.BottomEnd).padding(16.dp),
                ) {
                    SmallFloatingActionButton(
                        onClick = { if (focusTarget != null) viewModel.leaveFocus() else scope.launch { listState.animateScrollToItem(0) } },
                    ) {
                        Icon(Icons.Filled.KeyboardArrowDown, "Jump to latest")
                    }
                }
            }
            if (typing.isNotEmpty()) TypingRow(typing)
            if (wantedLanguages.isNotEmpty()) {
                TranslationDownloadBar(
                    languages = wantedLanguages,
                    downloading = downloadingLanguages,
                    onDownload = translations::downloadWanted,
                    onDecline = translations::declineWanted,
                )
            }
            if (scheduled.isNotEmpty()) ScheduledStrip(scheduled, onOpenScheduled)
            HorizontalDivider()
            if (sendOptions.size > 1 && editing == null) {
                // A reply has to stay in the room of the message it quotes.
                val replyRoom = replyingTo?.roomId
                val replyNetwork = replyingTo?.network
                NetworkSwitcher(
                    options = sendOptions,
                    current = if (replyRoom != null && replyNetwork != null) {
                        SendRoute(replyRoom, replyNetwork, automatic = false)
                    } else {
                        sendRoom
                    },
                    lockedByReply = replyRoom != null,
                    onChoose = viewModel::chooseSendRoom,
                )
            }
            Composer(
                enabled = ready,
                prefill = sharedText,
                onPrefillTaken = viewModel::sharedTextTaken,
                replyingTo = replyingTo,
                editing = editing,
                onCancelContext = {
                    replyingTo = null
                    editing = null
                },
                onSend = { message, onFailed ->
                    val edit = editing
                    val reply = replyingTo
                    when {
                        edit != null -> {
                            viewModel.edit(edit.id, message, onFailed)
                            editing = null
                            true
                        }
                        pendingAttachments.isNotEmpty() ->
                            viewModel.sendAttachments(message, (reply?.id as? EventRef.Remote)?.eventId) { if (replyingTo == null) replyingTo = reply }.also { if (it) replyingTo = null }
                        else -> viewModel.send(message, (reply?.id as? EventRef.Remote)?.eventId, onFailed).also { if (it) replyingTo = null }
                    }
                },
                // Scheduled messages go to the chat itself, so not from a thread.
                onSchedule = (viewModel::schedule).takeIf { !isThread },
                mentionCandidates = viewModel::mentionCandidates,
                attachments = pendingAttachments,
                onAttach = viewModel::attach,
                captureTarget = viewModel::captureTarget,
                room = viewModel::openBox,
                onRemoveAttachment = viewModel::removeAttachment,
                onTyping = viewModel::setTyping,
                onPickLocation = { pickingLocation = true },
                onCreatePoll = { creatingPoll = true },
                onSendVoice = { recording ->
                    viewModel.sendVoice(recording, (replyingTo?.id as? EventRef.Remote)?.eventId)
                    replyingTo = null
                },
            )
        }
    }
}

private fun typingText(people: List<MemberInfo>): String = when (people.size) {
    0 -> ""
    1 -> "${people[0].name} is typing…"
    2 -> "${people[0].name} and ${people[1].name} are typing…"
    else -> "Several people are typing…"
}

@Composable
private fun TypingRow(people: List<MemberInfo>) {
    var dots by remember { mutableStateOf(1) }
    LaunchedEffect(Unit) {
        while (true) {
            delay(400)
            dots = dots % 3 + 1
        }
    }
    Text(
        typingText(people).removeSuffix("…") + ".".repeat(dots),
        style = MaterialTheme.typography.labelMedium,
        color = MaterialTheme.colorScheme.primary,
        modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
    )
}

@Composable
private fun Timeline(
    entries: List<TimelineEntry>,
    /** Messages loaded, which can grow without adding to [entries] when photos join an album. */
    messageCount: Int,
    jumpedTo: String?,
    listState: LazyListState,
    isDirect: Boolean,
    paginating: Boolean,
    reachedStart: Boolean,
    reachedEnd: Boolean,
    /** A found message to show, highlighted, with the history around it; null for the latest messages. */
    target: MessageTarget?,
    viewModel: ConversationViewModel,
    onLoadOlder: () -> Unit,
    onLoadNewer: () -> Unit,
    onLeaveFocus: () -> Unit,
    onSeenLatest: () -> Unit,
    onReact: (TimelineEntry.Message, String) -> Unit,
    onLongPress: (TimelineEntry.Message) -> Unit,
    onSwipeReply: (TimelineEntry.Message) -> Unit,
    onOpenAttachment: (MessageBody.Attachment) -> Unit,
    onOpenUser: (String) -> Unit,
    onJumpToReply: (String) -> Unit,
    onOpenThread: ((TimelineEntry.Message) -> Unit)?,
    modifier: Modifier = Modifier,
) {
    // Newest at the bottom: reverse the list and the layout so index 0 is the latest.
    val reversed = remember(entries) { entries.asReversed() }
    // Index (in reversed order) of the newest message someone else has read:
    // every message of yours at or above it counts as read.
    val newestReadIndex = remember(reversed) {
        reversed.indexOfFirst { e -> (e is TimelineEntry.Message && e.readBy.isNotEmpty()) || (e is TimelineEntry.ThreadActivity && e.replies.any { it.readBy.isNotEmpty() }) }.takeIf { it >= 0 } ?: Int.MAX_VALUE
    }

    val targetIndex = remember(reversed, target) { target?.indexIn(reversed) ?: -1 }
    /** The target has been scrolled to, so scrolling is the reader's from here. */
    var placed by rememberSaveable(target?.eventId) { mutableStateOf(target == null) }
    LaunchedEffect(listState, targetIndex >= 0) {
        if (placed || targetIndex < 0) return@LaunchedEffect
        // A third of the way up, so what was said next shows too.
        listState.scrollToItem(targetIndex, -listState.layoutInfo.viewportSize.height / 3)
        placed = true
    }
    if (target != null) {
        LaunchedEffect(listState, reachedEnd, paginating, placed, messageCount) {
            if (paginating || !placed || reachedEnd) return@LaunchedEffect
            snapshotFlow { listState.firstVisibleItemIndex <= 5 }
                .distinctUntilChanged()
                .collect { nearBottom -> if (nearBottom) onLoadNewer() }
        }
        // This history doesn't get new messages, so scrolling to its end returns to the live chat.
        LaunchedEffect(listState, reachedEnd, placed) {
            if (!reachedEnd || !placed) return@LaunchedEffect
            snapshotFlow { listState.isScrollInProgress && !listState.canScrollBackward }
                .collect { atEnd -> if (atEnd) onLeaveFocus() }
        }
    }

    LaunchedEffect(listState, reachedStart, paginating, placed, messageCount) {
        if (paginating || !placed) return@LaunchedEffect
        snapshotFlow {
            val last = listState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0
            last >= listState.layoutInfo.totalItemsCount - 5
        }.distinctUntilChanged().collect { nearTop -> if (nearTop && !reachedStart) onLoadOlder() }
    }
    LaunchedEffect(listState, entries.lastOrNull()?.latestKey) {
        if (target != null) return@LaunchedEffect
        if (listState.firstVisibleItemIndex <= 1) {
            if (entries.isNotEmpty()) listState.animateScrollToItem(0)
            onSeenLatest()
        }
    }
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
    ) {
        itemsIndexed(reversed, key = { _, it -> it.key }) { index, entry ->
            when (entry) {
                is TimelineEntry.Message -> {
                    val older = reversed.getOrNull(index + 1) as? TimelineEntry.Message
                    val newer = reversed.getOrNull(index - 1) as? TimelineEntry.Message
                    val joinsOlder = older != null && older.senderId == entry.senderId &&
                        abs(entry.timestampMillis - older.timestampMillis) < GROUP_WINDOW_MS
                    val joinsNewer = newer != null && newer.senderId == entry.senderId &&
                        abs(newer.timestampMillis - entry.timestampMillis) < GROUP_WINDOW_MS
                    MessageRow(
                        entry = entry,
                        isDirect = isDirect,
                        joinsOlder = joinsOlder,
                        joinsNewer = joinsNewer,
                        // An album is read once its last photo is.
                        isRead = entry.isOwn && (index > newestReadIndex || index == newestReadIndex && (entry.album.lastOrNull() ?: entry).readBy.isNotEmpty()),
                        highlighted = index == targetIndex,
                        showAllPhotos = index == targetIndex || (jumpedTo != null && entry.shows(EventRef.Remote(jumpedTo))),
                        viewModel = viewModel,
                        onReact = { onReact(entry, it) },
                        onLongPress = { photo -> onLongPress(photo ?: entry.album.firstOrNull() ?: entry) },
                        onSwipeReply = { onSwipeReply(entry.album.firstOrNull() ?: entry) },
                        onOpenAttachment = onOpenAttachment,
                        onOpenUser = onOpenUser,
                        onJumpToReply = onJumpToReply,
                        onOpenThread = onOpenThread?.takeIf { entry.threadReplies > 0 }?.let { open -> { open(entry) } },
                    )
                }
                is TimelineEntry.ThreadActivity -> ThreadActivityRow(entry, onClick = { onOpenThread?.invoke(entry.latest) })
                is TimelineEntry.DayDivider -> DayChip(formatDay(entry.timestampMillis))
                is TimelineEntry.Notice -> if (entry.text.isNotEmpty()) CenteredLabel(entry.text)
                is TimelineEntry.ReadMarker -> NewMessagesDivider()
                is TimelineEntry.TimelineStart -> CenteredLabel("This is the start of the conversation")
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
private fun DayChip(text: String) {
    Box(Modifier.fillMaxWidth().padding(vertical = 10.dp), contentAlignment = Alignment.Center) {
        Surface(shape = RoundedCornerShape(50), color = MaterialTheme.colorScheme.surfaceContainerHigh) {
            Text(text, style = MaterialTheme.typography.labelMedium, modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp))
        }
    }
}

@Composable
private fun NewMessagesDivider() {
    Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        HorizontalDivider(Modifier.weight(1f), color = MaterialTheme.colorScheme.primary)
        Text(
            "New",
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.primary,
            modifier = Modifier.padding(horizontal = 8.dp),
        )
        HorizontalDivider(Modifier.weight(1f), color = MaterialTheme.colorScheme.primary)
    }
}

@Composable
private fun CenteredLabel(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.labelMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        textAlign = TextAlign.Center,
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 32.dp, vertical = 6.dp),
    )
}

private val SENDER_COLOURS = listOf(
    Color(0xFF368BD6), Color(0xFFAC3BA8), Color(0xFF03B381), Color(0xFFE64F7A),
    Color(0xFFFF812D), Color(0xFF2DC2C5), Color(0xFF5C56F5), Color(0xFF74D12C),
)

private fun senderColour(userId: String): Color = SENDER_COLOURS[abs(userId.hashCode()) % SENDER_COLOURS.size]

@OptIn(ExperimentalFoundationApi::class, ExperimentalLayoutApi::class)
@Composable
private fun MessageRow(
    entry: TimelineEntry.Message,
    isDirect: Boolean,
    joinsOlder: Boolean,
    joinsNewer: Boolean,
    isRead: Boolean,
    /** This is the message a search was opened at. */
    highlighted: Boolean,
    /** A photo in this album was jumped to, so don't leave it behind "+N". */
    showAllPhotos: Boolean,
    viewModel: ConversationViewModel,
    onReact: (String) -> Unit,
    /** With the photo that was pressed, in an album. */
    onLongPress: (TimelineEntry.Message?) -> Unit,
    onSwipeReply: () -> Unit,
    onOpenAttachment: (MessageBody.Attachment) -> Unit,
    onOpenUser: (String) -> Unit,
    onJumpToReply: (String) -> Unit,
    /** Null unless this message started a thread. */
    onOpenThread: (() -> Unit)?,
) {
    val own = entry.isOwn
    val context = LocalContext.current
    val translations = viewModel.translations
    val translatable = remember(entry.body) { entry.translatableText() }
    val translationKey = entry.translationKey
    // Just this message's, so one translation arriving doesn't redraw every row.
    val translation by remember(translationKey) { translations.shown.map { it[translationKey] }.distinctUntilChanged() }
        .collectAsStateWithLifecycle(translations.shown.value[translationKey])
    if (translatable != null && !own) {
        val auto by viewModel.autoTranslate.collectAsStateWithLifecycle()
        val downloaded by MessageTranslator.downloaded.collectAsStateWithLifecycle()
        val prefs by remember { AppPrefs.get(context) }.state.collectAsStateWithLifecycle()
        LaunchedEffect(translationKey, translatable, auto, downloaded, prefs.translateTo) {
            if (auto) translations.auto(translationKey, translatable, entry.senderId)
        }
    }
    var confirmEndPoll by remember { mutableStateOf(false) }
    val showAvatarColumn = !isDirect && !own
    val colors = MaterialTheme.colorScheme
    val (bubbleColor, textColor) = when {
        own -> colors.primaryContainer to colors.onPrimaryContainer
        // With one other person every reply counts as a mention, so it says nothing.
        entry.mentionsMe && !isDirect -> colors.tertiaryContainer to colors.onTertiaryContainer
        else -> colors.surfaceContainerHigh to colors.onSurface
    }
    val big = 18.dp
    val small = 4.dp
    val shape = if (own) {
        RoundedCornerShape(topStart = big, bottomStart = big, topEnd = if (joinsOlder) small else big, bottomEnd = if (joinsNewer) small else big)
    } else {
        RoundedCornerShape(topEnd = big, bottomEnd = big, topStart = if (joinsOlder) small else big, bottomStart = if (joinsNewer) small else big)
    }

    // Swipe right to reply.
    val scope = rememberCoroutineScope()
    val swipe = remember { Animatable(0f) }
    val thresholdPx = with(LocalDensity.current) { 64.dp.toPx() }
    val canReply = entry.sendState == SendState.Sent && entry.id is EventRef.Remote && entry.body != MessageBody.Redacted

    Box(
        Modifier
            .fillMaxWidth()
            .background(if (highlighted) MaterialTheme.colorScheme.tertiaryContainer.copy(alpha = 0.6f) else Color.Transparent)
            .then(
                if (canReply) {
                    Modifier.pointerInput(entry.key) {
                        detectHorizontalDragGestures(
                            onDragEnd = {
                                if (swipe.value >= thresholdPx) onSwipeReply()
                                scope.launch { swipe.animateTo(0f) }
                            },
                            onDragCancel = { scope.launch { swipe.animateTo(0f) } },
                            onHorizontalDrag = { change, drag ->
                                if (swipe.value + drag > 0f) change.consume()
                                scope.launch { swipe.snapTo((swipe.value + drag).coerceIn(0f, thresholdPx * 1.3f)) }
                            },
                        )
                    }
                } else {
                    Modifier
                },
            ),
    ) {
        if (swipe.value > 8f) {
            Icon(
                Icons.AutoMirrored.Filled.Reply,
                contentDescription = null,
                tint = if (swipe.value >= thresholdPx) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline,
                modifier = Modifier.align(Alignment.CenterStart).padding(start = 16.dp),
            )
        }
        Row(
            Modifier
                .fillMaxWidth()
                .offset { IntOffset(swipe.value.roundToInt(), 0) }
                .padding(start = 8.dp, end = 12.dp, top = if (joinsOlder) 1.dp else 6.dp, bottom = 1.dp),
            horizontalArrangement = if (own) Arrangement.End else Arrangement.Start,
            verticalAlignment = Alignment.Bottom,
        ) {
            if (showAvatarColumn) {
                if (!joinsNewer) {
                    Box(Modifier.clickable { onOpenUser(entry.senderId) }) {
                        Avatar(entry.senderName ?: entry.senderId, entry.senderAvatarUrl, size = 32.dp)
                    }
                } else {
                    Spacer(Modifier.width(32.dp))
                }
                Spacer(Modifier.width(6.dp))
            } else if (own) {
                Spacer(Modifier.width(48.dp))
            }
            Column(horizontalAlignment = if (own) Alignment.End else Alignment.Start, modifier = Modifier.weight(1f, fill = false)) {
                val wide = isWideWindow()
                val bigEmoji = (entry.body as? MessageBody.Text)?.let { isEmojiOnly(it.body) } == true && entry.inReplyTo == null
                if (bigEmoji) {
                    Column(
                        horizontalAlignment = if (own) Alignment.End else Alignment.Start,
                        modifier = Modifier.combinedClickable(onClick = {}, onLongClick = { onLongPress(null) }),
                    ) {
                        if (!own && !isDirect && !joinsOlder) SenderName(entry)
                        Text((entry.body as MessageBody.Text).body, fontSize = 40.sp, lineHeight = 48.sp)
                        MetaLine(entry, isRead, MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                } else {
                    Surface(
                        color = bubbleColor,
                        contentColor = textColor,
                        shape = shape,
                        modifier = Modifier
                            .widthIn(max = if (wide) 480.dp else 320.dp)
                            .clip(shape)
                            .combinedClickable(
                                onClick = {
                                    when (val b = entry.body) {
                                        is MessageBody.Attachment -> if (entry.album.isEmpty()) onOpenAttachment(b)
                                        is MessageBody.Location -> b.point?.let { openLocation(context, it, b.description) }
                                        else -> Unit
                                    }
                                },
                                onLongClick = { onLongPress(null) },
                                onLongClickLabel = "Message options",
                            ),
                    ) {
                        Column(Modifier.padding(horizontal = 12.dp, vertical = 8.dp).width(IntrinsicSize.Max)) {
                            if (!own && !isDirect && !joinsOlder) SenderName(entry)
                            entry.inReplyTo?.let { reply ->
                                ReplyQuote(reply, own, onLoad = { viewModel.loadReplyDetails(entry) }, onClick = { onJumpToReply(reply.eventId) })
                                Spacer(Modifier.height(6.dp))
                            }
                            val poll = entry.body as? MessageBody.Poll
                            val voice = entry.body as? MessageBody.Voice
                            if (voice != null) {
                                val playback by viewModel.voicePlayback.collectAsStateWithLifecycle()
                                VoiceContent(
                                    body = voice,
                                    playback = playback?.takeIf { it.key == entry.key },
                                    textColor = textColor,
                                    onToggle = { viewModel.toggleVoice(entry.key, voice) },
                                    onSeek = { viewModel.seekVoice(entry.key, voice, it) },
                                )
                            } else if (poll != null) {
                                PollContent(
                                    poll = poll,
                                    textColor = textColor,
                                    canVote = entry.id is EventRef.Remote,
                                    onVote = { viewModel.vote(entry.id, it) },
                                    onEnd = if (own) ({ confirmEndPoll = true }) else null,
                                )
                                if (confirmEndPoll) {
                                    AlertDialog(
                                        onDismissRequest = { confirmEndPoll = false },
                                        title = { Text("End poll?") },
                                        text = { Text("Voting closes and everyone sees the final results.") },
                                        confirmButton = {
                                            TextButton(onClick = {
                                                confirmEndPoll = false
                                                viewModel.endPoll(entry.id, poll.question)
                                            }) { Text("End poll") }
                                        },
                                        dismissButton = { TextButton(onClick = { confirmEndPoll = false }) { Text("Cancel") } },
                                    )
                                }
                            } else if (entry.album.isNotEmpty()) {
                                PhotoAlbum(
                                    entry.album,
                                    showAll = showAllPhotos,
                                    onOpen = onOpenAttachment,
                                    onLongPress = { onLongPress(it) },
                                )
                            } else {
                                MessageContent(entry.body, textColor, onOpenUser)
                            }
                            (entry.body as? MessageBody.Text)?.let { text ->
                                LinkPreviewCard(entry, text.body, viewModel)
                            }
                            // An edited message's old translation no longer fits it.
                            translation?.takeIf { it.source == translatable }?.let {
                                TranslationBlock(it, textColor, onFixLanguage = { translations.askLanguage(translationKey, it.source) })
                            }
                            MetaLine(entry, isRead, textColor.copy(alpha = 0.7f), Modifier.align(Alignment.End))
                        }
                    }
                }
                if (entry.reactions.isNotEmpty()) {
                    ReactionChips(entry, viewModel, onReact, Modifier.padding(top = 2.dp).offset(y = (-2).dp))
                }
                if (onOpenThread != null) ThreadChip(entry.threadReplies, onOpenThread)
                if (entry.readBy.isNotEmpty() && !isDirect) ReceiptAvatars(entry.readBy, viewModel)
            }
        }
    }
}

@Composable
private fun SenderName(entry: TimelineEntry.Message) {
    Text(
        entry.senderName ?: entry.senderId,
        style = MaterialTheme.typography.labelLarge,
        fontWeight = FontWeight.SemiBold,
        color = senderColour(entry.senderId),
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        modifier = Modifier.padding(bottom = 2.dp),
    )
}

/** "12:04 · edited ✓✓": time, edit marker and delivery state. */
@Composable
private fun MetaLine(entry: TimelineEntry.Message, isRead: Boolean, color: Color, modifier: Modifier = Modifier) {
    Row(modifier.padding(top = 2.dp), verticalAlignment = Alignment.CenterVertically) {
        entry.network?.let {
            NetworkBadge(it, size = 14.dp)
            Spacer(Modifier.width(4.dp))
        }
        if (entry.isPinned) {
            Icon(Icons.Outlined.PushPin, "Pinned", Modifier.size(14.dp), tint = color)
            Spacer(Modifier.width(4.dp))
        }
        Text(
            buildString {
                if (entry.isEdited) append("edited · ")
                append(formatTime(entry.timestampMillis))
            },
            style = MaterialTheme.typography.labelSmall,
            color = color,
        )
        if (entry.isOwn) {
            Spacer(Modifier.width(4.dp))
            when (entry.sendState) {
                SendState.Sending -> Icon(Icons.Outlined.Schedule, "Sending", Modifier.size(14.dp), tint = color)
                SendState.Failed -> Icon(Icons.Filled.ErrorOutline, "Not sent", Modifier.size(14.dp), tint = MaterialTheme.colorScheme.error)
                SendState.Sent -> if (isRead) {
                    Icon(Icons.Filled.DoneAll, "Read", Modifier.size(14.dp), tint = MaterialTheme.colorScheme.primary)
                } else {
                    Icon(Icons.Filled.Done, "Sent", Modifier.size(14.dp), tint = color)
                }
            }
        }
    }
}

/** Little stacked avatars of people whose read receipt sits on this message. */
@Composable
private fun ReceiptAvatars(userIds: List<String>, viewModel: ConversationViewModel) {
    Row(Modifier.padding(top = 2.dp), verticalAlignment = Alignment.CenterVertically) {
        userIds.take(4).forEachIndexed { i, id ->
            val member by produceState(MemberInfo(id, null, null), id) { value = viewModel.member(id) }
            Avatar(member.name, member.avatarUrl, size = 16.dp, modifier = Modifier.offset(x = (-4 * i).dp))
        }
        if (userIds.size > 4) {
            Text("+${userIds.size - 4}", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun ReplyQuote(reply: ReplyPreview, own: Boolean, onLoad: () -> Unit, onClick: () -> Unit) {
    // Not keyed on the exact state, so a failure is retried when you scroll back, not in a loop.
    val ready = reply.state == ReplyPreview.State.Ready
    LaunchedEffect(reply.eventId, ready) {
        if (!ready) onLoad()
    }
    val accent = reply.senderId?.let(::senderColour) ?: MaterialTheme.colorScheme.outline
    Row(
        Modifier
            .fillMaxWidth()
            .height(IntrinsicSize.Min)
            .clip(RoundedCornerShape(8.dp))
            .background(if (own) MaterialTheme.colorScheme.surface.copy(alpha = 0.5f) else MaterialTheme.colorScheme.surfaceContainerHighest)
            .clickable(onClick = onClick),
    ) {
        Box(Modifier.width(3.dp).fillMaxHeight().background(accent))
        Column(Modifier.padding(horizontal = 8.dp, vertical = 4.dp)) {
            Text(
                reply.senderName ?: if (reply.state == ReplyPreview.State.Loading) "Loading…" else "Reply",
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.SemiBold,
                color = accent,
                maxLines = 1,
            )
            Text(
                reply.text ?: if (reply.state == ReplyPreview.State.Unavailable) "Original message unavailable" else "…",
                style = MaterialTheme.typography.bodySmall,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

/** True for short messages made only of emoji (shown large, without a bubble). */
private fun isEmojiOnly(text: String): Boolean {
    val t = text.trim()
    if (t.isEmpty() || t.length > 16) return false
    var count = 0
    var i = 0
    while (i < t.length) {
        val cp = t.codePointAt(i)
        val isJoiner = cp == 0x200D || cp == 0xFE0F || cp in 0x1F3FB..0x1F3FF || cp == 0x20E3
        val isEmoji = cp >= 0x1F000 || cp in 0x2600..0x27BF || cp in 0x2B00..0x2BFF || cp in 0x1F1E6..0x1F1FF
        if (!isJoiner && !isEmoji && !Character.isWhitespace(cp)) return false
        if (isEmoji) count++
        i += Character.charCount(cp)
    }
    return count in 1..8
}

private val MX_REPLY = Regex("<mx-reply>.*?</mx-reply>", setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE))

@Composable
private fun rememberRichText(body: MessageBody.Text, onOpenUser: (String) -> Unit): AnnotatedString {
    val openUser by rememberUpdatedState(onOpenUser)
    val mentionStyle = TextLinkStyles(SpanStyle(color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.SemiBold))
    val linkStyle = TextLinkStyles(SpanStyle(color = MaterialTheme.colorScheme.primary, textDecoration = TextDecoration.Underline))
    return remember(body, linkStyle, mentionStyle) {
        val html = body.html?.replace(MX_REPLY, "")?.trim()
        val base = if (!html.isNullOrEmpty()) {
            // Mentions are links to a person: open their profile here, not in a browser.
            AnnotatedString.fromHtml(html, linkStyles = linkStyle).mapAnnotations { range ->
                val userId = (range.item as? LinkAnnotation.Url)?.let { Mentions.userIn(it.url) }
                if (userId == null) {
                    range
                } else {
                    AnnotatedString.Range(LinkAnnotation.Clickable(userId, mentionStyle) { openUser(userId) }, range.start, range.end, range.tag)
                }
            }
        } else {
            linkify(body.body, linkStyle)
        }
        if (body.style == TextStyle.Emote) {
            buildAnnotatedString {
                append("* ")
                append(base)
            }
        } else {
            base
        }
    }
}

@Composable
internal fun rememberLinkified(text: String): AnnotatedString {
    val linkStyle = TextLinkStyles(SpanStyle(color = MaterialTheme.colorScheme.primary, textDecoration = TextDecoration.Underline))
    return remember(text, linkStyle) { linkify(text, linkStyle) }
}

private fun linkify(text: String, style: TextLinkStyles): AnnotatedString = buildAnnotatedString {
    var last = 0
    Links.findAll(text).forEach { match ->
        append(text.substring(last, match.range.first))
        withLink(LinkAnnotation.Url(match.value, style)) { append(match.value) }
        last = match.range.last + 1
    }
    append(text.substring(last))
}

@Composable
private fun MessageContent(body: MessageBody, textColor: Color, onOpenUser: (String) -> Unit) {
    when (body) {
        is MessageBody.Text -> Text(
            rememberRichText(body, onOpenUser),
            style = MaterialTheme.typography.bodyLarge,
            color = if (body.style == TextStyle.Notice) textColor.copy(alpha = 0.8f) else textColor,
            fontStyle = if (body.style == TextStyle.Emote) FontStyle.Italic else FontStyle.Normal,
        )
        is MessageBody.Attachment -> Attachment(body)
        is MessageBody.Location -> LocationContent(body, textColor)
        is MessageBody.Voice -> VoiceContent(body, null, textColor, onToggle = {}, onSeek = {})
        is MessageBody.Poll -> PollContent(body, textColor, canVote = false, onVote = {}, onEnd = null)
        MessageBody.Redacted -> Text("Message deleted", fontStyle = FontStyle.Italic, color = textColor.copy(alpha = 0.7f))
        is MessageBody.UnableToDecrypt -> UnableToDecryptContent(body.reason)
        is MessageBody.Unsupported -> Text(body.description, fontStyle = FontStyle.Italic, color = textColor.copy(alpha = 0.7f))
    }
}

@Composable
private fun LinkPreviewCard(message: TimelineEntry.Message, text: String, viewModel: ConversationViewModel) {
    val url = remember(text) { Links.findAll(text).firstOrNull()?.value } ?: return
    val preview by produceState<LinkPreview?>(null, url) { value = viewModel.linkPreview(message, url) }
    val p = preview ?: return
    val uriHandler = LocalUriHandler.current
    Column(
        Modifier
            .padding(top = 6.dp)
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .background(MaterialTheme.colorScheme.surface.copy(alpha = 0.6f))
            .clickable { runCatching { uriHandler.openUri(p.url) } },
    ) {
        p.imageMxc?.let { mxc ->
            val px = with(LocalDensity.current) { 300.dp.roundToPx() }
            val bitmap = rememberMatrixBitmap(MediaRef.fromMxcUrl(mxc), px, px / 2)
            if (bitmap != null) {
                Image(bitmap, null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxWidth().aspectRatio(1.91f))
            }
        }
        Column(Modifier.padding(8.dp)) {
            p.siteName?.let { Text(it, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary) }
            p.title?.let { Text(it, style = MaterialTheme.typography.titleSmall, maxLines = 2, overflow = TextOverflow.Ellipsis) }
            p.description?.let { Text(it, style = MaterialTheme.typography.bodySmall, maxLines = 3, overflow = TextOverflow.Ellipsis) }
        }
    }
}

@Composable
private fun Attachment(body: MessageBody.Attachment) {
    when (body.kind) {
        AttachmentKind.Image, AttachmentKind.Sticker, AttachmentKind.Video -> {
            val maxPx = with(LocalDensity.current) { 280.dp.roundToPx() }
            val w = body.width
            val h = body.height
            val ratio = if (w != null && h != null && w > 0 && h > 0) (w.toFloat() / h).coerceIn(0.5f, 2f) else 1f
            val bitmap = rememberPreview(body, maxPx, (maxPx / ratio).toInt())
            val loader = LocalMediaLoader.current
            val animation = rememberAnimation(
                key = body.media.value,
                enabled = loader != null && body.kind != AttachmentKind.Video &&
                    isSmallAnimation(body.sizeBytes) && mayAnimate(body.mimetype, body.kind == AttachmentKind.Sticker),
                maxPx = maxPx,
            ) { loader?.content(body.media) }
            Box(
                Modifier
                    .width(260.dp)
                    .aspectRatio(ratio)
                    .clip(RoundedCornerShape(12.dp))
                    .background(MaterialTheme.colorScheme.surfaceDim),
                contentAlignment = Alignment.Center,
            ) {
                if (playsInline(body)) {
                    GifVideo(body, still = bitmap, Modifier.fillMaxSize())
                } else if (animation != null) {
                    AnimatedImage(animation, body.caption ?: body.filename, crop = true, Modifier.fillMaxSize())
                } else if (bitmap != null) {
                    Image(bitmap, contentDescription = body.caption ?: body.filename, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
                } else if (body.kind != AttachmentKind.Video) {
                    CircularProgressIndicator(Modifier.size(24.dp))
                }
                if (body.kind == AttachmentKind.Video && !playsInline(body)) {
                    Icon(Icons.Outlined.PlayCircle, "Play video", Modifier.size(56.dp), tint = Color.White)
                }
            }
            body.caption?.let { Text(it, modifier = Modifier.padding(top = 6.dp)) }
        }
        else -> {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Surface(shape = CircleShape, color = MaterialTheme.colorScheme.primary, modifier = Modifier.size(40.dp)) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            if (body.kind == AttachmentKind.Audio) Icons.Outlined.Audiotrack else Icons.Outlined.Description,
                            null,
                            tint = MaterialTheme.colorScheme.onPrimary,
                        )
                    }
                }
                Spacer(Modifier.width(10.dp))
                Column {
                    Text(body.filename, style = MaterialTheme.typography.bodyLarge, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    Text(
                        listOfNotNull(body.sizeBytes?.let(::formatFileSize), "Tap to open").joinToString(" · "),
                        style = MaterialTheme.typography.labelSmall,
                    )
                }
            }
            body.caption?.let { Text(it, modifier = Modifier.padding(top = 6.dp)) }
        }
    }
}

/** A voice message as a plain audio file, so it can be shared like any other. */
private fun MessageBody.Voice.asAttachment() = MessageBody.Attachment(
    kind = AttachmentKind.Audio,
    filename = filename,
    caption = null,
    media = media,
    thumbnail = null,
    mimetype = mimetype,
    sizeBytes = sizeBytes,
    width = null,
    height = null,
)

/** Long-press menu on a message: reactions, reply, edit, copy, share, delete… */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun MessageActionsSheet(
    entry: TimelineEntry.Message,
    reactionRules: ReactionRules,
    canTranslate: Boolean,
    translation: MessageTranslation?,
    onTranslate: () -> Unit,
    onHideTranslation: () -> Unit,
    onCopyTranslation: () -> Unit,
    onDismiss: () -> Unit,
    onReact: (String) -> Unit,
    onMoreReactions: () -> Unit,
    onReply: () -> Unit,
    onEdit: () -> Unit,
    onCopy: () -> Unit,
    onShare: () -> Unit,
    onOpen: () -> Unit,
    onRetry: () -> Unit,
    onCancelSend: () -> Unit,
    onPin: () -> Unit,
    onDelete: () -> Unit,
    onViewSender: () -> Unit,
    onForward: () -> Unit,
    /** Null where a thread can't be opened or started. */
    onThread: (() -> Unit)?,
) {
    fun act(block: () -> Unit) = { onDismiss(); block() }
    val sent = entry.sendState == SendState.Sent && entry.id is EventRef.Remote
    val live = entry.body != MessageBody.Redacted
    ScrollingSheet(onDismiss) {
        if (sent && live) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp), horizontalArrangement = Arrangement.SpaceEvenly) {
                QUICK_REACTIONS.filter(reactionRules::allows).forEach { emoji ->
                    Surface(shape = CircleShape, color = MaterialTheme.colorScheme.surfaceContainerHigh, onClick = act { onReact(emoji) }) {
                        Text(emoji, fontSize = 24.sp, modifier = Modifier.padding(8.dp))
                    }
                }
                IconButton(onClick = act(onMoreReactions)) { Icon(Icons.Outlined.AddReaction, "More reactions") }
            }
            if (!reactionRules.passedOn) NotPassedOn(Modifier.padding(start = 24.dp, end = 24.dp, top = 4.dp))
            HorizontalDivider(Modifier.padding(top = 8.dp))
        }
        if (sent && live) ActionRow(Icons.AutoMirrored.Filled.Reply, "Reply", act(onReply))
        if (sent && live && onThread != null) {
            ActionRow(Icons.Outlined.Forum, if (entry.inThread || entry.threadReplies > 0) "Open thread" else "Reply in thread", act(onThread))
        }
        if (entry.isEditable && entry.body is MessageBody.Text && live) ActionRow(Icons.Outlined.Edit, "Edit", act(onEdit))
        if (entry.body is MessageBody.Text) ActionRow(Icons.Outlined.ContentCopy, "Copy text", act(onCopy))
        if (translation is MessageTranslation.Done) ActionRow(Icons.Outlined.ContentCopy, "Copy translation", act(onCopyTranslation))
        if (translation != null) {
            ActionRow(Icons.Outlined.Translate, "Hide translation", act(onHideTranslation))
        } else if (canTranslate) {
            // Worded the way Google asks for in its attribution rules.
            ActionRow(Icons.Outlined.Translate, "Translate with Google", act(onTranslate))
        }
        if (entry.body is MessageBody.Attachment) ActionRow(Icons.Outlined.OpenInNew, "Open", act(onOpen))
        if (Forwarding.canForward(entry)) ActionRow(Icons.AutoMirrored.Filled.Forward, "Forward", act(onForward))
        if (live && (entry.body is MessageBody.Attachment || entry.body is MessageBody.Voice || OutgoingShare.textFor(entry.body) != null)) {
            ActionRow(Icons.Outlined.Share, "Share", act(onShare))
        }
        if (sent && live) ActionRow(Icons.Outlined.PushPin, if (entry.isPinned) "Unpin" else "Pin", act(onPin))
        if (!entry.isOwn) ActionRow(Icons.Outlined.Person, "View ${entry.senderName ?: "sender"}", act(onViewSender))
        if (entry.sendState == SendState.Failed) ActionRow(Icons.Outlined.Refresh, "Retry sending", act(onRetry))
        if (entry.sendState != SendState.Sent) {
            ActionRow(Icons.Outlined.Cancel, "Cancel sending", act(onCancelSend))
        } else if (entry.isOwn && live) {
            ActionRow(Icons.Outlined.Delete, "Delete for everyone", act(onDelete), danger = true)
        }
        Spacer(Modifier.height(24.dp))
    }
}

@Composable
private fun ActionRow(icon: androidx.compose.ui.graphics.vector.ImageVector, label: String, onClick: () -> Unit, danger: Boolean = false) {
    val color = if (danger) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface
    Row(
        Modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = 24.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, null, tint = if (danger) color else MaterialTheme.colorScheme.onSurfaceVariant)
        Spacer(Modifier.width(20.dp))
        Text(label, style = MaterialTheme.typography.bodyLarge, color = color)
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
            Icon(Icons.Outlined.Schedule, null, Modifier.size(18.dp))
            Spacer(Modifier.width(8.dp))
            Text(
                "${scheduled.size} scheduled · next ${formatScheduleTime(scheduled.first().sendAtMillis)}",
                style = MaterialTheme.typography.labelLarge,
                maxLines = 1,
                modifier = Modifier.weight(1f),
            )
            Text("View", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun Composer(
    enabled: Boolean,
    /** Text shared from another app, put in the box to edit and send. */
    prefill: String?,
    onPrefillTaken: () -> Unit,
    replyingTo: TimelineEntry.Message?,
    editing: TimelineEntry.Message?,
    onCancelContext: () -> Unit,
    onSend: (message: MentionText, onFailed: () -> Unit) -> Boolean,
    /** Null where messages can't be scheduled. */
    onSchedule: ((message: MentionText, atMillis: Long, onDone: () -> Unit) -> Unit)?,
    /** The people an "@" can be about. */
    mentionCandidates: () -> Flow<List<MentionCandidate>>,
    /** Files waiting to go out with the next message. */
    attachments: List<PendingAttachment>,
    onAttach: (uri: Uri, declaredType: String?, permission: Any?) -> Unit,
    /** Where a photo or video taken now goes: this chat's message box. */
    captureTarget: () -> CaptureTarget?,
    /** The room this chat was opened as. */
    room: () -> String?,
    onRemoveAttachment: (id: String) -> Unit,
    onTyping: (Boolean) -> Unit,
    onPickLocation: () -> Unit,
    onCreatePoll: () -> Unit,
    onSendVoice: (VoiceRecording) -> Unit,
) {
    val context = LocalContext.current
    val composerScope = rememberCoroutineScope()
    val appPrefs by remember { AppPrefs.get(context) }.state.collectAsStateWithLifecycle()
    val autoEmoji = appPrefs.autoEmoji
    val recorder = remember { VoiceRecorder(context.applicationContext, composerScope) }
    var isRecording by remember { mutableStateOf(false) }
    var notice by remember { mutableStateOf<String?>(null) }
    fun startRecording() {
        try {
            recorder.start()
            isRecording = true
        } catch (e: Exception) {
            notice = "Couldn't start recording: ${e.message ?: e}"
        }
    }
    val micPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) startRecording() else notice = "Nectar needs microphone access to record voice messages."
    }
    fun requestRecording() {
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
            startRecording()
        } else {
            micPermission.launch(Manifest.permission.RECORD_AUDIO)
        }
    }
    // Leaving the chat mid-recording throws it away.
    DisposableEffect(Unit) { onDispose { recorder.cancel() } }
    notice?.let { message ->
        AlertDialog(
            onDismissRequest = { notice = null },
            text = { Text(message) },
            confirmButton = { TextButton(onClick = { notice = null }) { Text("OK") } },
        )
    }
    // The keyboard only offers GIFs and stickers to a field with a TextFieldState.
    val field = rememberTextFieldState()
    val fieldText = remember(field) { FieldText(field) }
    var text by fieldText
    val mentions = rememberSaveable(saver = MentionDraftSaver) { MentionDraft() }
    LaunchedEffect(field) {
        snapshotFlow { field.text.toString() to field.selection.end }.collect { (now, cursor) -> mentions.sync(now, cursor) }
    }
    // What went out last, to know who's mentioned if it comes back as plain text.
    var lastSent by remember { mutableStateOf<MentionText?>(null) }
    fun fill(message: MentionText) {
        text = message.text
        mentions.load(message)
    }
    /** The box's text and who's mentioned in it, with a last emoticon that never got the space that converts it. */
    fun outgoing(): MentionText {
        mentions.sync(text, field.selection.end)
        return MentionDraft(mentions.current).apply { if (autoEmoji) sync(Emoticons.finish(text)) }.current
    }
    // An edit changes text only, so files wait for the next message.
    val outgoingFiles = if (editing == null) attachments else emptyList()
    val currentEditing by rememberUpdatedState(editing)
    val currentOnAttach by rememberUpdatedState(onAttach)
    val fileReceiver = remember(context) {
        FileReceiver { uri, declaredType, permission ->
            when {
                !IncomingShares.isReadable(context, uri) -> false
                currentEditing != null -> {
                    notice = "Finish or cancel your edit first, then add the picture."
                    false
                }
                else -> {
                    currentOnAttach(uri, declaredType, permission)
                    true
                }
            }
        }
    }
    var attachMenu by remember { mutableStateOf(false) }
    var scheduling by rememberSaveable { mutableStateOf(false) }
    var lastTypingNotice by remember { mutableLongStateOf(0L) }
    val pickMedia = rememberLauncherForActivityResult(ActivityResultContracts.PickMultipleVisualMedia()) { uris -> uris.forEach { onAttach(it, null, null) } }
    val pickFile = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris -> uris.forEach { onAttach(it, null, null) } }

    var pickingMedia by rememberSaveable { mutableStateOf(false) }
    var cameraOpen by rememberSaveable { mutableStateOf(false) }
    val openPhoneCamera = rememberPhoneCamera(ready = enabled, room = room, onTaken = { onAttach(it, null, null) })
    // The phone's own camera app has more features, but no way to say "done", and
    // its shots only reach Nectar through the gallery. So it's a button in ours.
    fun openCamera(phones: Boolean = false) {
        pickingMedia = false
        cameraOpen = !phones
        if (phones) openPhoneCamera { notice = "There's no camera app on this phone that Nectar can open." }
    }
    val cameraPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        // Only the live preview and Nectar's own camera need this.
        if (granted || PhotoAccess.of(context) == PhotoAccess.All) {
            openCamera(phones = !granted)
        } else {
            pickingMedia = false
            notice = "Nectar needs camera access for this. You can allow it in Android's settings, under Apps > Nectar > Permissions."
        }
    }
    if (cameraOpen) {
        // Access can be taken away while Nectar is in the background.
        if (isGranted(context, Manifest.permission.CAMERA)) {
            CameraScreen(
                target = captureTarget,
                onPicked = { uris -> uris.forEach { onAttach(it, null, null) } },
                onGallery = {
                    cameraOpen = false
                    pickingMedia = true
                },
                onPhoneCamera = if (PhotoAccess.of(context) == PhotoAccess.All) {
                    { openCamera(phones = true) }
                } else {
                    null
                },
                onError = { notice = it },
                onDismiss = { cameraOpen = false },
            )
        } else {
            LaunchedEffect(Unit) { cameraOpen = false }
        }
    }
    if (pickingMedia) {
        MediaSheet(
            onCamera = if (!hasCamera(context)) {
                null
            } else {
                { if (isGranted(context, Manifest.permission.CAMERA)) openCamera() else cameraPermission.launch(Manifest.permission.CAMERA) }
            },
            onPicked = { uris ->
                pickingMedia = false
                uris.forEach { onAttach(it, null, null) }
            },
            onBrowse = {
                pickingMedia = false
                pickMedia.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageAndVideo))
            },
            onDismiss = { pickingMedia = false },
        )
    }

    LaunchedEffect(prefill, editing?.key) {
        // An edit has the box for now.
        if (prefill == null || editing != null) return@LaunchedEffect
        mentions.sync(text, field.selection.end)
        val added = lastSent?.trimmed()?.takeIf { it.text == prefill } ?: MentionText(prefill)
        fill(if (text.isBlank()) added else mentions.current.withLine(added))
        onPrefillTaken()
    }
    // Starting an edit puts the message in the box; cancelling clears it.
    LaunchedEffect(editing?.key) {
        val body = editing?.body as? MessageBody.Text
        if (body != null) fill(MentionText(body.body, Mentions.inMessage(body)))
    }
    // Typing notices: at most one "typing" every few seconds, and "stopped" after a pause.
    LaunchedEffect(text) {
        if (text.isBlank()) {
            if (lastTypingNotice != 0L) {
                onTyping(false)
                lastTypingNotice = 0L
            }
            return@LaunchedEffect
        }
        val now = System.currentTimeMillis()
        if (now - lastTypingNotice > 3_000) {
            onTyping(true)
            lastTypingNotice = now
        }
        delay(5_000)
        onTyping(false)
        lastTypingNotice = 0L
    }

    fun send() {
        val message = outgoing()
        if (message.text.isBlank() && outgoingFiles.isEmpty()) return
        // Before onSend: files that can't go out put the text back through prefill.
        lastSent = message
        if (onSend(message) { if (text.isEmpty()) fill(message) }) text = ""
    }

    val chat = room()
    var people by remember(chat) { mutableStateOf<List<MentionCandidate>>(emptyList()) }
    val mentioning by remember(field) {
        derivedStateOf { if (field.selection.collapsed) MentionQuery.at(field.text.toString(), field.selection.end) else null }
    }
    // Asked again for each "@", so people who've joined since are there too.
    LaunchedEffect(chat, enabled, mentioning != null) { if (enabled && mentioning != null) mentionCandidates().collect { people = it } }
    val suggestions = remember(mentioning, people) { mentioning?.takeIf { !mentions.isDone(it) }?.matches(people).orEmpty() }
    fun mention(person: MentionCandidate) {
        val query = mentioning ?: return
        val before = field.text.toString()
        mentions.sync(before, field.selection.end)
        val cursor = mentions.pick(query, person)
        val after = mentions.current.text
        field.edit {
            replace(query.start, query.end, after.substring(query.start, after.length - (before.length - query.end)))
            placeCursorBeforeCharAt(cursor)
        }
    }

    Column(Modifier.fillMaxWidth()) {
        val context = editing ?: replyingTo
        if (context != null) {
            Row(
                Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surfaceContainer).padding(start = 16.dp, top = 6.dp, bottom = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(if (editing != null) Icons.Outlined.Edit else Icons.AutoMirrored.Filled.Reply, null, tint = MaterialTheme.colorScheme.primary)
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text(
                        if (editing != null) "Editing" else "Replying to ${context.senderName ?: context.senderId}",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.primary,
                    )
                    Text(
                        when (val b = context.body) {
                            is MessageBody.Text -> b.body
                            is MessageBody.Attachment -> b.filename
                            is MessageBody.Location -> "📍 ${b.description ?: "Location"}"
                            is MessageBody.Poll -> "📊 ${b.question}"
                            is MessageBody.Voice -> "🎤 Voice message"
                            else -> "Message"
                        },
                        style = MaterialTheme.typography.bodySmall,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                IconButton(onClick = {
                    if (editing != null) text = ""
                    onCancelContext()
                }) { Icon(Icons.Filled.Close, "Cancel") }
            }
        }
        if (suggestions.isNotEmpty() && !isRecording) MentionPicker(suggestions, ::mention)
        if (outgoingFiles.isNotEmpty()) PendingAttachmentsBar(outgoingFiles, onRemoveAttachment)
        if (isRecording) {
            RecordingBar(
                recorder = recorder,
                onCancel = {
                    recorder.cancel()
                    isRecording = false
                },
                onSend = {
                    val recording = recorder.stop()
                    isRecording = false
                    if (recording != null) onSendVoice(recording) else notice = "Too short. Tap the mic, speak, then tap send."
                },
            )
        } else Row(
            Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 6.dp),
            verticalAlignment = Alignment.Bottom,
        ) {
            Box {
                IconButton(onClick = { attachMenu = true }, enabled = enabled && editing == null) { Icon(Icons.Filled.Add, "Attach") }
                DropdownMenu(expanded = attachMenu, onDismissRequest = { attachMenu = false }) {
                    DropdownMenuItem(
                        text = { Text("Photos and videos") },
                        leadingIcon = { Icon(Icons.Outlined.Image, null) },
                        onClick = {
                            attachMenu = false
                            pickingMedia = true
                        },
                    )
                    DropdownMenuItem(
                        text = { Text("Files") },
                        leadingIcon = { Icon(Icons.Outlined.AttachFile, null) },
                        onClick = {
                            attachMenu = false
                            pickFile.launch(arrayOf("*/*"))
                        },
                    )
                    DropdownMenuItem(
                        text = { Text("Poll") },
                        leadingIcon = { Icon(Icons.Outlined.Poll, null) },
                        onClick = {
                            attachMenu = false
                            onCreatePoll()
                        },
                    )
                    DropdownMenuItem(
                        text = { Text("Location") },
                        leadingIcon = { Icon(Icons.Outlined.LocationOn, null) },
                        onClick = {
                            attachMenu = false
                            onPickLocation()
                        },
                    )
                }
            }
            // Scheduled messages are text only.
            val canSchedule = onSchedule != null && enabled && text.isNotBlank() && outgoingFiles.isEmpty()
            OutlinedTextField(
                state = field,
                inputTransformation = if (autoEmoji) EmoticonTransformation else null,
                placeholder = {
                    Text(
                        when {
                            editing != null -> "Edit message"
                            outgoingFiles.isNotEmpty() -> "Add a message"
                            else -> "Message"
                        },
                    )
                },
                // Without this Compose asks the keyboard for no capitalisation, so Gboard/Samsung
                // start every message lower-case (other chat apps request sentence caps).
                keyboardOptions = MessageKeyboard,
                lineLimits = TextFieldLineLimits.MultiLine(maxHeightInLines = 6),
                shape = RoundedCornerShape(24.dp),
                colors = OutlinedTextFieldDefaults.colors(
                    unfocusedContainerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                    focusedContainerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                    unfocusedBorderColor = Color.Transparent,
                    focusedBorderColor = Color.Transparent,
                ),
                trailingIcon = if (editing == null && onSchedule != null) {
                    {
                        // Send later, always visible next to the text.
                        IconButton(onClick = { scheduling = true }, enabled = canSchedule) {
                            Icon(Icons.Outlined.Schedule, "Send later")
                        }
                    }
                } else {
                    null
                },
                modifier = Modifier.weight(1f).contentReceiver(fileReceiver),
            )
            Spacer(Modifier.width(6.dp))
            // Empty box: the button records a voice message instead (as in Signal/WhatsApp).
            val micMode = editing == null && text.isBlank() && outgoingFiles.isEmpty()
            val canSend = enabled && (text.isNotBlank() || outgoingFiles.isNotEmpty()) && outgoingFiles.none { it.file == null }
            val active = if (micMode) enabled else canSend
            Surface(
                shape = CircleShape,
                color = if (active) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surfaceContainerHighest,
                modifier = Modifier
                    .padding(bottom = 4.dp)
                    .size(48.dp)
                    .clip(CircleShape)
                    .combinedClickable(
                        enabled = active,
                        onClick = { if (micMode) requestRecording() else send() },
                        onLongClick = { if (editing == null && !micMode && canSchedule) scheduling = true },
                        onLongClickLabel = if (editing == null && canSchedule) "Send later" else null,
                    ),
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(
                        when {
                            editing != null -> Icons.Filled.Done
                            micMode -> Icons.Filled.Mic
                            else -> Icons.AutoMirrored.Filled.Send
                        },
                        when {
                            editing != null -> "Save edit"
                            micMode -> "Record voice message"
                            canSchedule -> "Send (hold to send later)"
                            else -> "Send"
                        },
                        tint = if (active) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.outline,
                    )
                }
            }
        }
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
                onSchedule?.invoke(outgoing(), at) { if (text == scheduled) text = "" }
            },
        )
    }
}

/** A location bubble: map preview with the pin, then its label. Tap opens a map app. */
@Composable
private fun LocationContent(body: MessageBody.Location, textColor: Color) {
    Column {
        val point = body.point
        if (point != null) {
            OsmMap(
                center = point,
                zoom = 15,
                modifier = Modifier.size(width = 240.dp, height = 150.dp).clip(RoundedCornerShape(12.dp)),
            )
            Spacer(Modifier.height(6.dp))
        }
        Text(
            body.description ?: if (body.isSenderLocation) "Shared location" else "Pinned location",
            style = MaterialTheme.typography.bodyLarge,
            color = textColor,
        )
        if (point == null) {
            Text(body.body, style = MaterialTheme.typography.bodySmall, color = textColor.copy(alpha = 0.7f))
        }
    }
}

/**
 * "Send via" for a linked contact's merged chat. Follows the network they
 * last wrote on until you pick one; a reply always goes to the quoted
 * message's network.
 */
@Composable
private fun NetworkSwitcher(
    options: List<SendRoute>,
    current: SendRoute?,
    lockedByReply: Boolean,
    onChoose: (String?) -> Unit,
) {
    var open by remember { mutableStateOf(false) }
    Row(
        Modifier.fillMaxWidth().padding(start = 16.dp, end = 8.dp, top = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            if (lockedByReply) "Replying on" else "Sending on",
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.width(8.dp))
        Box {
            Row(
                Modifier
                    .clip(RoundedCornerShape(50))
                    .clickable(enabled = !lockedByReply, onClickLabel = "Change network") { open = true },
                verticalAlignment = Alignment.CenterVertically,
            ) {
                current?.let { NetworkChip(it.network) }
                if (!lockedByReply) Icon(Icons.Filled.ArrowDropDown, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
                DropdownMenuItem(
                    text = {
                        Column {
                            Text("Automatic")
                            Text(
                                "Where they last messaged you",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    },
                    trailingIcon = { if (current?.automatic == true) Icon(Icons.Filled.Check, "Selected") },
                    onClick = {
                        open = false
                        onChoose(null)
                    },
                )
                options.forEach { option ->
                    DropdownMenuItem(
                        text = { Text(option.network.label) },
                        leadingIcon = { NetworkBadge(option.network, size = 20.dp) },
                        trailingIcon = {
                            if (current?.automatic == false && current.roomId == option.roomId) Icon(Icons.Filled.Check, "Selected")
                        },
                        onClick = {
                            open = false
                            onChoose(option.roomId)
                        },
                    )
                }
            }
        }
        if (current?.automatic == true && !lockedByReply) {
            Spacer(Modifier.width(6.dp))
            Text("auto", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.outline)
        }
    }
}

package app.nectar.desktop.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.VerticalScrollbar
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.rememberScrollbarAdapter
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Chat
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.PermMedia
import androidx.compose.material.icons.filled.PlayCircle
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.nectar.core.matrix.MatrixSession
import app.nectar.core.matrix.contacts.Network
import app.nectar.core.matrix.media.MediaLoader
import app.nectar.core.matrix.search.ChatFind
import app.nectar.core.matrix.search.ChatSearchState
import app.nectar.core.matrix.search.ChatSection
import app.nectar.core.matrix.search.MessageTarget
import app.nectar.core.matrix.search.SearchQuery
import app.nectar.core.matrix.timeline.AttachmentKind
import app.nectar.core.matrix.timeline.TimelineEntry
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch

/** The chat header's buttons for the panel beside the chat. Both open the same one. */
enum class ChatPanel(val label: String, val icon: ImageVector) {
    /** Ready to type. */
    Search("Search this chat", Icons.Default.Search),
    Media("Media, links, polls and pinned", Icons.Default.PermMedia),
}

/**
 * Searches one chat, and looks through its media: a search box, sections that
 * narrow it down, and what was found. Images and videos show as a grid.
 */
@Composable
fun ChatSearchPanel(
    session: MatrixSession,
    rooms: List<Pair<String, Network?>>,
    opened: ChatPanel,
    /** The found message the chat is at, to mark it. */
    openMessage: MessageTarget?,
    onOpenMessage: (MessageTarget) -> Unit,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
) {
    // Linked rooms reorder with every message; only start again when the set changes.
    val search = remember(session, rooms.toMap()) { session.chatSearch(rooms) }
    DisposableEffect(search) { onDispose { search.close() } }
    val state by search.state.collectAsState()
    var query by remember(search) { mutableStateOf("") }
    var section by remember(search) { mutableStateOf(ChatSection.All) }
    val focus = remember { FocusRequester() }
    val scope = rememberCoroutineScope()
    var status by remember(search) { mutableStateOf<String?>(null) }
    var viewing by remember(search) { mutableStateOf<TimelineEntry.Message?>(null) }

    LaunchedEffect(opened) { if (opened == ChatPanel.Search) runCatching { focus.requestFocus() } }

    ChatSearchContent(
        state = state,
        media = session.media,
        query = query,
        section = section,
        status = status,
        openMessage = openMessage,
        focus = focus,
        onQuery = {
            query = it
            search.setQuery(it)
        },
        onSection = {
            section = it
            search.setSection(it)
        },
        onLoadMore = search::loadMore,
        onLookFurther = search::lookFurther,
        onOpenMessage = onOpenMessage,
        onOpenAttachment = { find ->
            val message = find.message
            val body = find.attachment
            when {
                message?.picture() != null -> viewing = message
                body?.kind == AttachmentKind.Video -> {
                    status = "Opening ${body.filename}…"
                    scope.launch { status = openPhoto(session, body) }
                }
                else -> onOpenMessage(find.target)
            }
        },
        onClose = onClose,
        modifier = modifier,
    )

    viewing?.let { shown ->
        ImageViewer(
            message = shown,
            images = remember(state.items) { state.items.asReversed().mapNotNull { f -> f.message?.takeIf { it.picture() != null } } },
            load = session.media::content,
            onShow = { viewing = it },
            onSave = { picture, report ->
                chooseSaveFile(picture.filename)?.let { file ->
                    report("Saving…")
                    scope.launch { report(saveAttachment(session, picture, file)) }
                }
            },
            onOpenElsewhere = { openPhoto(session, it) },
            onDismiss = { viewing = null },
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ChatSearchContent(
    state: ChatSearchState,
    /** Null draws no pictures, for tests. */
    media: MediaLoader?,
    query: String,
    section: ChatSection,
    /** How opening a video went. */
    status: String?,
    openMessage: MessageTarget?,
    focus: FocusRequester,
    onQuery: (String) -> Unit,
    onSection: (ChatSection) -> Unit,
    onLoadMore: () -> Unit,
    onLookFurther: () -> Unit,
    onOpenMessage: (MessageTarget) -> Unit,
    onOpenAttachment: (ChatFind) -> Unit,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val grid = rememberLazyGridState()
    val uriHandler = LocalUriHandler.current
    LaunchedEffect(query, section) { grid.scrollToItem(0) }
    LaunchedEffect(grid, state.searching, state.items.size) {
        snapshotFlow {
            val last = grid.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0
            last >= grid.layoutInfo.totalItemsCount - 12
        }.distinctUntilChanged().collect { nearEnd -> if (nearEnd) onLoadMore() }
    }

    Column(
        modifier.fillMaxHeight().background(MaterialTheme.colorScheme.surfaceContainerLow).onPreviewKeyEvent { e ->
            if (e.key == Key.Escape && e.type == KeyEventType.KeyDown) {
                onClose()
                true
            } else {
                false
            }
        },
    ) {
        Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 4.dp, top = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("Search and media", style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
            IconButton(onClick = onClose) { Icon(Icons.Default.Close, contentDescription = "Close") }
        }
        OutlinedTextField(
            value = query,
            onValueChange = onQuery,
            placeholder = { Text(if (section == ChatSection.All) "Search this chat" else "Search ${section.inWords}", maxLines = 1) },
            leadingIcon = { Icon(Icons.Default.Search, contentDescription = null) },
            trailingIcon = {
                if (query.isNotEmpty()) IconButton(onClick = { onQuery("") }) { Icon(Icons.Default.Close, contentDescription = "Clear search") }
            },
            singleLine = true,
            shape = RoundedCornerShape(24.dp),
            modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp).focusRequester(focus),
        )
        // Wraps instead of scrolling sideways, which a mouse can't do.
        FlowRow(Modifier.fillMaxWidth().padding(horizontal = 12.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            ChatSection.entries.forEach { s ->
                FilterChip(selected = s == section, onClick = { onSection(s) }, label = { Text(s.label) })
            }
        }
        status?.let { Text(it, style = MaterialTheme.typography.labelMedium, modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp)) }
        val asGrid = state.section == ChatSection.Images || state.section == ChatSection.Videos
        Box(Modifier.weight(1f).fillMaxWidth()) {
            LazyVerticalGrid(
                columns = GridCells.Fixed(3),
                state = grid,
                horizontalArrangement = Arrangement.spacedBy(3.dp),
                verticalArrangement = Arrangement.spacedBy(if (asGrid) 3.dp else 0.dp),
                modifier = Modifier.fillMaxSize().padding(start = 6.dp, end = 10.dp),
            ) {
                if (asGrid) {
                    items(state.items, key = { it.key }) { find ->
                        MediaTile(find, media, onOpen = { onOpenAttachment(find) }, onShowInChat = { onOpenMessage(find.target) })
                    }
                } else {
                    items(state.items, key = { it.key }, span = { GridItemSpan(maxLineSpan) }) { find ->
                        FindRow(
                            find,
                            state.query,
                            media,
                            selected = openMessage?.eventId == find.target.eventId,
                            onClick = {
                                val link = find.link
                                if (link == null) onOpenMessage(find.target) else runCatching { uriHandler.openUri(link) }
                            },
                            onOpenAttachment = { onOpenAttachment(find) },
                            onShowInChat = { onOpenMessage(find.target) },
                        )
                    }
                }
                item(key = "status", span = { GridItemSpan(maxLineSpan) }) { Status(state, onLookFurther) }
            }
            VerticalScrollbar(
                adapter = rememberScrollbarAdapter(grid),
                modifier = Modifier.align(Alignment.CenterEnd).fillMaxHeight().padding(vertical = 4.dp, horizontal = 2.dp),
            )
        }
    }
}

private val ChatSection.inWords: String
    get() = when (this) {
        ChatSection.All -> "messages"
        ChatSection.Images -> "images"
        ChatSection.Videos -> "videos"
        ChatSection.Links -> "links"
        ChatSection.Polls -> "polls"
        ChatSection.Pinned -> "pinned messages"
    }

@Composable
private fun Status(state: ChatSearchState, onLookFurther: () -> Unit) {
    Column {
        when {
            state.failed -> {
                Hint("Couldn't load older messages. Check your connection.")
                TextButton(onClick = onLookFurther) { Text("Try again") }
            }
            state.paused -> {
                Hint("That's all in the more recent messages.")
                TextButton(onClick = onLookFurther) { Text("Look further back") }
            }
            !state.endReached -> Hint("Searching…")
            state.items.isEmpty() -> Hint(
                if (SearchQuery.isSearchable(state.query)) "No ${state.section.inWords} match." else if (state.section == ChatSection.All) "Nothing shared here yet." else "No ${state.section.inWords} here.",
            )
        }
        if (state.indexing) Hint("Nectar is still going through your older messages, so this may take longer.")
    }
}

@Composable
private fun MediaTile(find: ChatFind, media: MediaLoader?, onOpen: () -> Unit, onShowInChat: () -> Unit) {
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    Box(Modifier.fillMaxWidth().aspectRatio(1f).hoverable(interaction).clickable(onClickLabel = "Open", onClick = onOpen)) {
        Thumbnail(find, media, Modifier.fillMaxSize())
        if (hovered) Box(Modifier.align(Alignment.TopEnd).padding(4.dp)) { ShowInChat(onShowInChat) }
    }
}

@Composable
private fun ShowInChat(onClick: () -> Unit) {
    RailTooltip("Show in chat") {
        Surface(
            shape = RoundedCornerShape(8.dp),
            color = MaterialTheme.colorScheme.surface.copy(alpha = 0.85f),
            modifier = Modifier.clip(RoundedCornerShape(8.dp)).clickable(onClick = onClick),
        ) { Icon(Icons.AutoMirrored.Filled.Chat, contentDescription = "Show in chat", modifier = Modifier.padding(4.dp).size(18.dp)) }
    }
}

@Composable
private fun Thumbnail(find: ChatFind, media: MediaLoader?, modifier: Modifier) {
    val body = find.attachment ?: return
    val isVideo = body.kind == AttachmentKind.Video
    // Videos only have a picture if the sender attached a thumbnail.
    val ref = if (isVideo) body.thumbnail else body.thumbnail ?: body.media
    val px = with(LocalDensity.current) { 110.dp.roundToPx() }
    val image = media?.let { rememberMatrixImage(it, ref, px, px) }
    Box(modifier.background(MaterialTheme.colorScheme.surfaceContainerHighest), contentAlignment = Alignment.Center) {
        if (image != null) Image(image, contentDescription = body.caption ?: body.filename, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
        if (isVideo) {
            Icon(
                Icons.Default.PlayCircle,
                contentDescription = "Video",
                modifier = Modifier.size(32.dp),
                tint = if (image != null) Color.White else MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun FindRow(
    find: ChatFind,
    query: String,
    media: MediaLoader?,
    selected: Boolean,
    onClick: () -> Unit,
    onOpenAttachment: () -> Unit,
    onShowInChat: () -> Unit,
) {
    val name = if (find.isOwn) "You" else find.senderName ?: find.senderId
    Row(
        Modifier
            .fillMaxWidth()
            .padding(vertical = 1.dp)
            .clip(RoundedCornerShape(10.dp))
            .background(if (selected) MaterialTheme.colorScheme.secondaryContainer else Color.Transparent)
            .clickable(onClick = onClick)
            .padding(horizontal = 8.dp, vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (media != null) {
            Box {
                Avatar(name, find.senderAvatarUrl, media, size = 34.dp)
                find.network?.takeIf { it != Network.Matrix }?.let {
                    NetworkIcon(it, size = 14.dp, modifier = Modifier.align(Alignment.BottomEnd).offset(x = 3.dp, y = 3.dp))
                }
            }
            Spacer(Modifier.width(10.dp))
        }
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    name,
                    style = MaterialTheme.typography.titleSmall,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                Spacer(Modifier.width(6.dp))
                Text(
                    formatListTimestamp(find.target.timestampMillis),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                )
            }
            find.link?.let {
                Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
            // Under a link, only if the message says more than that.
            if (find.text.trim() != find.link) Text(
                highlighted(find.text, query),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = if (find.link == null) 3 else 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        val kind = find.attachment?.kind
        if (find.link != null) {
            Spacer(Modifier.width(6.dp))
            ShowInChat(onShowInChat)
        } else if (kind == AttachmentKind.Image || kind == AttachmentKind.Video) {
            Spacer(Modifier.width(8.dp))
            Thumbnail(find, media, Modifier.size(44.dp).clip(RoundedCornerShape(6.dp)).clickable(onClickLabel = "Open", onClick = onOpenAttachment))
        }
    }
}

@Composable
private fun highlighted(text: String, query: String): AnnotatedString {
    val match = SpanStyle(fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.primary)
    return remember(text, query, match) {
        val snippet = SearchQuery.snippet(text, query)
        buildAnnotatedString {
            append(snippet)
            SearchQuery.highlights(snippet, query).forEach { addStyle(match, it.first, it.last + 1) }
        }
    }
}

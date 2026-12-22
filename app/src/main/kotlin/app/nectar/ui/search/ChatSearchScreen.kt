package app.nectar.ui.search

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.Chat
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.outlined.Image
import androidx.compose.material.icons.outlined.Link
import androidx.compose.material.icons.outlined.Movie
import androidx.compose.material.icons.outlined.PermMedia
import androidx.compose.material.icons.outlined.PlayCircle
import androidx.compose.material.icons.outlined.Poll
import androidx.compose.material.icons.outlined.PushPin
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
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
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.nectar.core.matrix.MatrixSession
import app.nectar.core.matrix.contacts.ContactsState
import app.nectar.core.matrix.contacts.Network
import app.nectar.core.matrix.search.ChatFind
import app.nectar.core.matrix.search.ChatSearch
import app.nectar.core.matrix.search.ChatSearchState
import app.nectar.core.matrix.search.ChatSection
import app.nectar.core.matrix.search.MessageTarget
import app.nectar.core.matrix.search.SearchQuery
import app.nectar.core.matrix.timeline.AttachmentKind
import app.nectar.core.matrix.timeline.MessageBody
import app.nectar.ui.components.BadgedAvatar
import app.nectar.ui.components.ConversationWidth
import app.nectar.ui.components.readableWidth
import app.nectar.ui.formatListTimestamp
import app.nectar.ui.media.LocalMediaLoader
import app.nectar.ui.media.MediaViewer
import app.nectar.ui.media.downloadToCache
import app.nectar.ui.media.openFile
import app.nectar.ui.media.rememberMatrixBitmap
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/** One chat's search with what's typed and how far you'd scrolled, kept while a found message is on top. */
@Stable
class ChatSearchHolder internal constructor(val search: ChatSearch, section: ChatSection?) {
    var query by mutableStateOf("")
        private set
    var section by mutableStateOf(section ?: ChatSection.All)
        private set
    internal val grid = LazyGridState()

    /** Whether to bring up the keyboard, once. */
    internal var typeFirst = section == null

    init {
        search.setSection(this.section)
    }

    fun type(text: String) {
        query = text
        search.setQuery(text)
        grid.requestScrollToItem(0)
    }

    fun pick(section: ChatSection) {
        this.section = section
        search.setSection(section)
        grid.requestScrollToItem(0)
    }
}

/** Searches the chat [roomId], with every linked room if [merge]; closed when it leaves composition. */
@Composable
fun rememberChatSearch(session: MatrixSession, roomId: String, section: ChatSection?, merge: Boolean): ChatSearchHolder {
    fun rooms(contacts: ContactsState): List<Pair<String, Network?>> {
        val person = if (merge) contacts.personForRoom(roomId) else null
        return (listOf(roomId) + (person?.roomIds.orEmpty() - roomId)).map { id ->
            id to person?.identities?.firstOrNull { id in it.roomIds }?.network
        }
    }
    val rooms by remember(session, roomId, merge) {
        session.contacts.state.map(::rooms).distinctUntilChanged { a, b -> a.toMap() == b.toMap() }
    }.collectAsState(remember(session, roomId, merge) { rooms(session.contacts.state.value) })
    val roomSet = rooms.toMap()
    val holder = remember(session, roomSet) { ChatSearchHolder(session.chatSearch(rooms), section) }
    DisposableEffect(holder) { onDispose { holder.search.close() } }
    return holder
}

val ChatSection.icon: ImageVector
    get() = when (this) {
        ChatSection.All -> Icons.Outlined.PermMedia
        ChatSection.Images -> Icons.Outlined.Image
        ChatSection.Videos -> Icons.Outlined.Movie
        ChatSection.Links -> Icons.Outlined.Link
        ChatSection.Polls -> Icons.Outlined.Poll
        ChatSection.Pinned -> Icons.Outlined.PushPin
    }

/**
 * Searching one chat, and looking through its media: a search box, sections
 * that narrow it down, and what was found. Images and videos show as a grid.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ChatSearchScreen(holder: ChatSearchHolder, onBack: () -> Unit, onOpenMessage: (MessageTarget) -> Unit) {
    val state by holder.search.state.collectAsStateWithLifecycle()
    val grid = holder.grid
    val context = LocalContext.current
    val loader = LocalMediaLoader.current
    val uriHandler = LocalUriHandler.current
    val scope = rememberCoroutineScope()
    val snackbar = remember { SnackbarHostState() }
    val focus = remember { FocusRequester() }
    var viewing by remember { mutableStateOf<ChatFind?>(null) }

    LaunchedEffect(holder) {
        if (holder.typeFirst) runCatching { focus.requestFocus() }
        holder.typeFirst = false
    }
    LaunchedEffect(grid, state.searching, state.items.size) {
        snapshotFlow {
            val last = grid.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0
            last >= grid.layoutInfo.totalItemsCount - 12
        }.distinctUntilChanged().collect { nearEnd -> if (nearEnd) holder.search.loadMore() }
    }

    suspend fun download(body: MessageBody.Attachment) =
        downloadToCache(context, loader ?: error("Not signed in"), body.media, body.filename)

    fun open(find: ChatFind) {
        val body = find.attachment ?: return onOpenMessage(find.target)
        if (body.kind == AttachmentKind.Image || body.kind == AttachmentKind.Sticker) {
            viewing = find
            return
        }
        scope.launch {
            val opening = launch { snackbar.showSnackbar("Opening ${body.filename}…") }
            try {
                val file = download(body)
                opening.cancel()
                if (!openFile(context, file, body.mimetype)) snackbar.showSnackbar("No app on this phone can open ${body.filename}")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                opening.cancel()
                snackbar.showSnackbar("Couldn't download: ${e.message ?: e}")
            }
        }
    }

    viewing?.let { find ->
        find.attachment?.let { body ->
            MediaViewer(
                attachment = body,
                download = { download(body) },
                onError = { scope.launch { snackbar.showSnackbar(it) } },
                onDismiss = { viewing = null },
                onShowInChat = {
                    viewing = null
                    onOpenMessage(find.target)
                },
            )
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") } },
                title = {
                    TextField(
                        value = holder.query,
                        onValueChange = holder::type,
                        placeholder = {
                            Text(
                                if (holder.section == ChatSection.All) "Search this chat" else "Search ${holder.section.inWords}",
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        },
                        singleLine = true,
                        trailingIcon = if (holder.query.isEmpty()) null else {
                            { IconButton(onClick = { holder.type("") }) { Icon(Icons.Filled.Close, "Clear search") } }
                        },
                        colors = TextFieldDefaults.colors(
                            focusedContainerColor = Color.Transparent,
                            unfocusedContainerColor = Color.Transparent,
                            focusedIndicatorColor = Color.Transparent,
                            unfocusedIndicatorColor = Color.Transparent,
                        ),
                        modifier = Modifier.fillMaxWidth().focusRequester(focus),
                    )
                },
            )
        },
        snackbarHost = { SnackbarHost(snackbar) },
        modifier = Modifier.imePadding(),
    ) { padding ->
        Column(Modifier.padding(padding).consumeWindowInsets(padding).fillMaxSize().readableWidth(ConversationWidth)) {
            Row(
                Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 16.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                ChatSection.entries.forEach { section ->
                    FilterChip(
                        selected = section == holder.section,
                        onClick = { holder.pick(section) },
                        label = { Text(section.label) },
                        leadingIcon = { Icon(section.icon, null, Modifier.size(18.dp)) },
                    )
                }
            }
            val asGrid = state.section == ChatSection.Images || state.section == ChatSection.Videos
            LazyVerticalGrid(
                columns = GridCells.Adaptive(110.dp),
                state = grid,
                horizontalArrangement = Arrangement.spacedBy(3.dp),
                verticalArrangement = Arrangement.spacedBy(if (asGrid) 3.dp else 0.dp),
                modifier = Modifier.weight(1f).fillMaxWidth(),
            ) {
                if (asGrid) {
                    items(state.items, key = { it.key }) { find ->
                        MediaTile(find, onOpen = { open(find) }, onShowInChat = { onOpenMessage(find.target) })
                    }
                } else {
                    items(state.items, key = { it.key }, span = { GridItemSpan(maxLineSpan) }) { find ->
                        FindRow(
                            find,
                            state.query,
                            onClick = {
                                val link = find.link
                                if (link == null) onOpenMessage(find.target) else runCatching { uriHandler.openUri(link) }
                            },
                            onOpenAttachment = { open(find) },
                            onShowInChat = { onOpenMessage(find.target) },
                        )
                    }
                }
                item(key = "status", span = { GridItemSpan(maxLineSpan) }) {
                    Status(state, onLookFurther = holder.search::lookFurther)
                }
            }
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
    Column(Modifier.fillMaxWidth().padding(16.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        @Composable
        fun note(text: String) = Text(
            text,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
        when {
            state.failed -> {
                note("Couldn't load older messages. Check your connection.")
                TextButton(onClick = onLookFurther) { Text("Try again") }
            }
            state.paused -> {
                note("That's all in the more recent messages.")
                TextButton(onClick = onLookFurther) { Text("Look further back") }
            }
            !state.endReached -> CircularProgressIndicator(Modifier.size(24.dp))
            state.items.isEmpty() -> note(
                if (SearchQuery.isSearchable(state.query)) "No ${state.section.inWords} match" else if (state.section == ChatSection.All) "Nothing shared here yet" else "No ${state.section.inWords} here",
            )
        }
        if (state.indexing) note("Nectar is still going through your older messages, so this may take longer.")
    }
}

/** A square picture: tap to open it, hold to go to its message. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun MediaTile(find: ChatFind, onOpen: () -> Unit, onShowInChat: () -> Unit) {
    Box(
        Modifier
            .fillMaxWidth()
            .aspectRatio(1f)
            .combinedClickable(onClickLabel = "Open", onClick = onOpen, onLongClickLabel = "Show in chat", onLongClick = onShowInChat),
    ) { Thumbnail(find, Modifier.fillMaxSize()) }
}

@Composable
private fun Thumbnail(find: ChatFind, modifier: Modifier) {
    val body = find.attachment ?: return
    val isVideo = body.kind == AttachmentKind.Video
    // Videos only have a picture if the sender attached a thumbnail.
    val ref = if (isVideo) body.thumbnail else body.thumbnail ?: body.media
    val px = with(LocalDensity.current) { 140.dp.roundToPx() }
    val bitmap = rememberMatrixBitmap(ref, px, px)
    Box(modifier.background(MaterialTheme.colorScheme.surfaceContainerHighest), contentAlignment = Alignment.Center) {
        if (bitmap != null) Image(bitmap, contentDescription = body.caption ?: body.filename, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
        if (isVideo) Icon(Icons.Outlined.PlayCircle, "Video", Modifier.size(36.dp), tint = if (bitmap != null) Color.White else MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun FindRow(find: ChatFind, query: String, onClick: () -> Unit, onOpenAttachment: () -> Unit, onShowInChat: () -> Unit) {
    val name = if (find.isOwn) "You" else find.senderName ?: find.senderId
    Row(
        Modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        BadgedAvatar(name, find.senderAvatarUrl, listOfNotNull(find.network), size = 40.dp)
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    name,
                    style = MaterialTheme.typography.titleSmall,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    formatListTimestamp(find.target.timestampMillis),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            find.link?.let {
                Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.primary, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
            // Under a link, only if the message says more than that.
            if (find.text.trim() != find.link) Text(
                highlighted(find.text, query),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = if (find.link == null) 3 else 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        val kind = find.attachment?.kind
        when {
            find.link != null -> IconButton(onClick = onShowInChat) { Icon(Icons.AutoMirrored.Outlined.Chat, "Show in chat") }
            kind == AttachmentKind.Image || kind == AttachmentKind.Video -> {
                Spacer(Modifier.width(12.dp))
                Thumbnail(find, Modifier.size(52.dp).clip(RoundedCornerShape(8.dp)).clickable(onClickLabel = "Open", onClick = onOpenAttachment))
            }
        }
    }
}

@Composable
private fun highlighted(text: String, query: String) = SpanStyle(fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.primary).let { match ->
    remember(text, query, match) {
        val snippet = SearchQuery.snippet(text, query)
        buildAnnotatedString {
            append(snippet)
            SearchQuery.highlights(snippet, query).forEach { addStyle(match, it.first, it.last + 1) }
        }
    }
}

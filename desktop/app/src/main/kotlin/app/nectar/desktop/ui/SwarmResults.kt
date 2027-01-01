package app.nectar.desktop.ui

import androidx.compose.foundation.VerticalScrollbar
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollbarAdapter
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.outlined.Description
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.outlined.SmartToy
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import app.nectar.core.matrix.search.SearchQuery
import app.nectar.core.matrix.swarm.SwarmHit
import app.nectar.core.matrix.swarm.SwarmKind
import app.nectar.core.matrix.swarm.SwarmLibrary
import app.nectar.core.matrix.swarm.SwarmLockedException
import app.nectar.core.matrix.swarm.SwarmPage
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.launch

/** The words of [query] in [text], picked out. */
@Composable
private fun marked(text: String, query: String): AnnotatedString {
    val style = SpanStyle(fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.primary)
    return remember(text, query, style) {
        buildAnnotatedString {
            append(text)
            SearchQuery.highlights(text, query).forEach { addStyle(style, it.first, it.last + 1) }
        }
    }
}

@Composable
internal fun SwarmHitRow(hit: SwarmHit, query: String, onClick: () -> Unit) {
    val text = remember(hit, query) { hit.part?.let { SearchQuery.snippet(hit.item.parts[it].text, query) }.orEmpty() }
    Row(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 6.dp, vertical = 1.dp)
            .clip(RoundedCornerShape(10.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 8.dp, vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Surface(shape = CircleShape, color = MaterialTheme.colorScheme.tertiaryContainer, modifier = Modifier.size(42.dp)) {
            val icon = when (hit.item.kind) {
                SwarmKind.Project -> Icons.Outlined.Folder
                SwarmKind.Doc -> Icons.Outlined.Description
                SwarmKind.Chat -> Icons.Outlined.SmartToy
            }
            Icon(icon, null, Modifier.padding(10.dp), tint = MaterialTheme.colorScheme.onTertiaryContainer)
        }
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    marked(hit.item.title, query),
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                if (hit.at > 0) {
                    Spacer(Modifier.width(6.dp))
                    Text(formatListTimestamp(hit.at), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
                }
            }
            Text(hit.place, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (text.isNotEmpty()) {
                Text(
                    marked(text, query),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

/** Shown while searching, until they set it up or say no. */
@Composable
internal fun SwarmOffer(onSetUp: () -> Unit, onDismiss: () -> Unit) {
    Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f).padding(vertical = 8.dp)) {
            Text("Search your Swarm projects here too", style = MaterialTheme.typography.bodyMedium)
            Text("They're encrypted, so this needs your recovery key once.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        TextButton(onClick = onSetUp) { Text("Set up") }
        IconButton(onClick = onDismiss) { Icon(Icons.Default.Close, "Don't offer this again") }
    }
}

@Composable
internal fun SwarmUnlockDialog(library: SwarmLibrary, onDismiss: () -> Unit) {
    var key by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    AlertDialog(
        onDismissRequest = { if (!busy) onDismiss() },
        title = { Text("Search Swarm") },
        text = {
            Column(Modifier.widthIn(max = 460.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    "Nectar will download your Swarm projects, docs and chats from your server and search them on this PC. " +
                        "Enter your account's recovery key to open them. Nectar doesn't keep it.",
                )
                OutlinedTextField(
                    value = key,
                    onValueChange = { key = it; error = null },
                    label = { Text("Recovery key or passphrase") },
                    singleLine = true,
                    enabled = !busy,
                    visualTransformation = PasswordVisualTransformation(),
                    modifier = Modifier.fillMaxWidth(),
                )
                error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            }
        },
        confirmButton = {
            TextButton(
                enabled = !busy && key.isNotBlank(),
                onClick = {
                    busy = true
                    scope.launch {
                        try {
                            library.unlock(key)
                            onDismiss()
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: SwarmLockedException) {
                            error = e.message
                        } catch (e: Exception) {
                            error = "Couldn't reach your server. Try again."
                        }
                        busy = false
                    }
                },
            ) { Text(if (busy) "Opening…" else "Open") }
        },
        dismissButton = { TextButton(onClick = onDismiss, enabled = !busy) { Text("Cancel") } },
    )
}

/** A project, doc or chat from Swarm to read, from where the words were found. */
@Composable
internal fun SwarmReaderDialog(hit: SwarmHit, query: String, onDismiss: () -> Unit) {
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(shape = RoundedCornerShape(16.dp), modifier = Modifier.padding(32.dp).widthIn(max = 760.dp).heightIn(max = 900.dp).fillMaxSize()) {
            SwarmReader(hit, query, onDismiss)
        }
    }
}

@Composable
internal fun SwarmReader(hit: SwarmHit, query: String, onClose: () -> Unit) {
    val page = remember(hit, query) { SwarmPage.of(hit, query) }
    val list = rememberLazyListState(initialFirstVisibleItemIndex = page.target)
    Column {
        Row(Modifier.padding(start = 20.dp, end = 8.dp, top = 8.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(hit.item.title, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text("${hit.place}, from Swarm", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            IconButton(onClick = onClose) { Icon(Icons.Default.Close, "Close") }
        }
        HorizontalDivider()
        Box(Modifier.weight(1f)) {
            SelectionContainer {
                LazyColumn(state = list, modifier = Modifier.fillMaxSize(), contentPadding = PaddingValues(horizontal = 20.dp, vertical = 12.dp)) {
                    items(page.blocks) { block ->
                        Column {
                            block.speaker?.let {
                                Text(it, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(top = 12.dp, bottom = 2.dp))
                            }
                            Text(marked(block.text, query), style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(bottom = 10.dp))
                        }
                    }
                }
            }
            VerticalScrollbar(
                adapter = rememberScrollbarAdapter(list),
                modifier = Modifier.align(Alignment.CenterEnd).fillMaxHeight().padding(vertical = 4.dp, horizontal = 2.dp),
            )
        }
    }
}

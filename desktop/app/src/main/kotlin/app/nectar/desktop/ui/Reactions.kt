package app.nectar.desktop.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.VerticalScrollbar
import androidx.compose.foundation.border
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
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.rememberScrollbarAdapter
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AddReaction
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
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
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import app.nectar.core.matrix.media.MediaLoader
import app.nectar.core.matrix.timeline.EmojiCatalog
import app.nectar.core.matrix.timeline.EmojiGroup
import app.nectar.core.matrix.timeline.ReactionGroup
import app.nectar.core.matrix.timeline.ReactionRules
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** How many people a reaction's tooltip names before "and 5 others". */
private const val NAMED = 6

/**
 * The reactions under a message. A click adds or takes back yours, and
 * pointing at one says who reacted.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ReactionChips(
    reactions: List<ReactionGroup>,
    media: MediaLoader,
    ownUserId: String,
    /** A person's name in the message's chat. */
    nameOf: suspend (userId: String) -> String,
    onReact: (String) -> Unit,
    /** The "+" chip, as in Discord; null where you can't react. */
    onMore: (() -> Unit)?,
) {
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
        modifier = Modifier.padding(top = 3.dp),
    ) {
        reactions.forEach { r ->
            val pointer = remember { MutableInteractionSource() }
            val hovered by pointer.collectIsHoveredAsState()
            // Only once it's asked for: names can take a request to the server.
            val who by produceState("", r.senders, hovered) {
                if (hovered) value = r.who(r.senders.take(NAMED).map { if (it == ownUserId) "You" else nameOf(it) })
            }
            RailTooltip(who) {
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = if (r.reactedByMe) MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.surfaceVariant,
                    modifier = Modifier
                        .hoverable(pointer)
                        .clip(RoundedCornerShape(12.dp))
                        .then(if (r.reactedByMe) Modifier.border(1.dp, MaterialTheme.colorScheme.primary, RoundedCornerShape(12.dp)) else Modifier)
                        .clickable(enabled = onMore != null) { onReact(r.key) },
                ) {
                    Row(Modifier.padding(horizontal = 8.dp, vertical = 2.dp), verticalAlignment = Alignment.CenterVertically) {
                        val px = with(LocalDensity.current) { 18.dp.roundToPx() }
                        val picture = rememberMatrixImage(media, r.picture, px, px)
                        if (picture != null) {
                            Image(picture, contentDescription = "Custom emoji", modifier = Modifier.size(18.dp))
                            Text(" ${r.count}")
                        } else {
                            Text("${r.text} ${r.count}")
                        }
                    }
                }
            }
        }
        if (onMore != null) {
            Surface(
                shape = RoundedCornerShape(12.dp),
                color = MaterialTheme.colorScheme.surfaceVariant,
                modifier = Modifier.clip(RoundedCornerShape(12.dp)).clickable(onClick = onMore),
            ) {
                Icon(Icons.Default.AddReaction, contentDescription = "Add reaction", modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp).size(18.dp))
            }
        }
    }
}

@Composable
internal fun NotPassedOn(modifier: Modifier = Modifier) {
    Text(
        "This network may not show your reaction to the other person.",
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = modifier,
    )
}

/** Every emoji the chat's network takes, with a search box. Enter picks the first one found. */
@Composable
internal fun EmojiPicker(rules: ReactionRules, initialQuery: String = "", onPick: (String) -> Unit) {
    var query by remember { mutableStateOf(initialQuery) }
    val all by produceState<List<EmojiGroup>?>(null) { value = withContext(Dispatchers.IO) { EmojiCatalog.groups } }
    val groups = remember(all, query, rules) { all?.let { EmojiCatalog.find(query, rules, it) } }
    val focus = remember { FocusRequester() }
    val grid = rememberLazyGridState()
    LaunchedEffect(Unit) { focus.requestFocus() }
    LaunchedEffect(query) { grid.scrollToItem(0) }
    // A fixed size, because a menu measures its content in a way lazy lists can't answer.
    Column(Modifier.size(380.dp, 400.dp).padding(horizontal = 10.dp)) {
        OutlinedTextField(
            value = query,
            onValueChange = { query = it },
            placeholder = { Text("Search emoji") },
            leadingIcon = { Icon(Icons.Default.Search, contentDescription = null) },
            singleLine = true,
            shape = RoundedCornerShape(12.dp),
            modifier = Modifier.fillMaxWidth().focusRequester(focus).onPreviewKeyEvent { e ->
                val first = groups?.firstOrNull()?.emoji?.firstOrNull()
                if (query.isNotBlank() && first != null && e.type == KeyEventType.KeyDown && (e.key == Key.Enter || e.key == Key.NumPadEnter)) {
                    onPick(first.text)
                    true
                } else {
                    false
                }
            },
        )
        if (!rules.passedOn) NotPassedOn(Modifier.padding(top = 6.dp))
        if (groups?.isEmpty() == true) {
            Text("No emoji found", color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(12.dp))
        }
        Box(Modifier.weight(1f).fillMaxWidth().padding(top = 6.dp)) {
            LazyVerticalGrid(GridCells.Adaptive(38.dp), Modifier.fillMaxWidth().padding(end = 10.dp), state = grid) {
                groups.orEmpty().forEach { group ->
                    item(key = group.name, span = { GridItemSpan(maxLineSpan) }) {
                        Text(
                            group.name,
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(start = 6.dp, top = 6.dp, bottom = 2.dp),
                        )
                    }
                    items(group.emoji, key = { it.text }) { emoji ->
                        Box(
                            Modifier.size(38.dp).clip(RoundedCornerShape(8.dp)).clickable { onPick(emoji.text) }
                                .semantics { contentDescription = emoji.name },
                            contentAlignment = Alignment.Center,
                        ) { Text(emoji.text, style = MaterialTheme.typography.titleLarge) }
                    }
                }
            }
            VerticalScrollbar(rememberScrollbarAdapter(grid), Modifier.align(Alignment.CenterEnd).fillMaxHeight())
        }
    }
}

package app.nectar.ui.conversation

import android.graphics.Paint
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.nectar.core.matrix.timeline.EmojiCatalog
import app.nectar.core.matrix.timeline.EmojiGroup
import app.nectar.core.matrix.timeline.MemberInfo
import app.nectar.core.matrix.timeline.ReactionGroup
import app.nectar.core.matrix.timeline.ReactionRules
import app.nectar.core.matrix.timeline.TimelineEntry
import app.nectar.ui.media.Avatar
import app.nectar.ui.media.rememberMatrixBitmap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** The reactions under a message: a tap adds or takes back yours, holding one shows who reacted. */
@OptIn(ExperimentalLayoutApi::class, ExperimentalFoundationApi::class)
@Composable
internal fun ReactionChips(message: TimelineEntry.Message, viewModel: ConversationViewModel, onReact: (String) -> Unit, modifier: Modifier = Modifier) {
    var showingWho by rememberSaveable(message.key) { mutableStateOf(false) }
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
        modifier = modifier,
    ) {
        message.reactions.forEach { reaction ->
            val mine = reaction.reactedByMe
            Surface(
                shape = RoundedCornerShape(12.dp),
                color = if (mine) MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.surfaceContainerHighest,
                border = if (mine) BorderStroke(1.dp, MaterialTheme.colorScheme.primary) else null,
                modifier = Modifier
                    .clip(RoundedCornerShape(12.dp))
                    .combinedClickable(
                        onClickLabel = if (mine) "Take back your reaction" else "React with this too",
                        onLongClickLabel = "See who reacted",
                        onLongClick = { showingWho = true },
                        onClick = { onReact(reaction.key) },
                    ),
            ) {
                Row(Modifier.padding(horizontal = 8.dp, vertical = 2.dp), verticalAlignment = Alignment.CenterVertically) {
                    ReactionEmoji(reaction, MaterialTheme.typography.labelMedium, pictureSize = 16.dp)
                    if (reaction.count > 1) Text(" ${reaction.count}", style = MaterialTheme.typography.labelMedium)
                }
            }
        }
    }
    if (showingWho) {
        if (message.reactions.isEmpty()) showingWho = false else ReactedSheet(message.reactions, viewModel) { showingWho = false }
    }
}

/** The emoji, or the picture of a network's own one. */
@Composable
private fun ReactionEmoji(reaction: ReactionGroup, style: TextStyle, pictureSize: Dp) {
    val px = with(LocalDensity.current) { pictureSize.roundToPx() }
    val picture = rememberMatrixBitmap(reaction.picture, px, px)
    when {
        picture != null -> Image(picture, contentDescription = "Custom emoji", modifier = Modifier.size(pictureSize))
        reaction.picture != null -> Text(reaction.text, style = style, modifier = Modifier.semantics { contentDescription = "Custom emoji" })
        else -> Text(reaction.text, style = style, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ReactedSheet(reactions: List<ReactionGroup>, viewModel: ConversationViewModel, onDismiss: () -> Unit) {
    val rows = remember(reactions) { reactions.flatMap { r -> r.senders.map { it to r } } }
    ModalBottomSheet(onDismissRequest = onDismiss) {
        // Lazy, because a big group can have hundreds.
        LazyColumn(Modifier.fillMaxWidth(), contentPadding = PaddingValues(bottom = 24.dp)) {
            item {
                Text("Reactions", style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(horizontal = 24.dp, vertical = 8.dp))
            }
            items(rows) { (id, reaction) ->
                val member by produceState(MemberInfo(id, null, null), id) { value = viewModel.member(id) }
                Row(Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Avatar(member.name, member.avatarUrl, size = 36.dp)
                    Spacer(Modifier.width(16.dp))
                    Text(
                        if (viewModel.isMe(id)) "You" else member.name,
                        style = MaterialTheme.typography.bodyLarge,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    Spacer(Modifier.width(16.dp))
                    ReactionEmoji(reaction, MaterialTheme.typography.titleLarge, pictureSize = 24.dp)
                }
            }
        }
    }
}

/** What the bridge says about reactions to [message]; any are fine until it has answered. */
@Composable
internal fun rememberReactionRules(message: TimelineEntry.Message, viewModel: ConversationViewModel): ReactionRules =
    produceState(ReactionRules.ANY, message.id) { value = viewModel.reactionRules(message.id) }.value

@Composable
internal fun NotPassedOn(modifier: Modifier = Modifier) {
    Text(
        "This network may not show your reaction to the other person.",
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = modifier,
    )
}

/** Every emoji this phone can draw and the chat's network takes, with a search box. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun EmojiPickerSheet(rules: ReactionRules, onPick: (String) -> Unit, onDismiss: () -> Unit) {
    var query by rememberSaveable { mutableStateOf("") }
    val drawable by produceState<List<EmojiGroup>?>(null) { value = withContext(Dispatchers.Default) { drawableEmoji } }
    val groups = remember(drawable, query, rules) { drawable?.let { EmojiCatalog.find(query, rules, it) } }
    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 12.dp)) {
            OutlinedTextField(
                value = query,
                onValueChange = { query = it },
                placeholder = { Text("Search emoji") },
                leadingIcon = { Icon(Icons.Outlined.Search, null) },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
            if (!rules.passedOn) NotPassedOn(Modifier.padding(top = 8.dp))
            if (groups?.isEmpty() == true) {
                Text("No emoji found", color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(16.dp))
            }
            LazyVerticalGrid(
                GridCells.Adaptive(48.dp),
                Modifier.fillMaxWidth().heightIn(max = 420.dp),
                contentPadding = PaddingValues(vertical = 8.dp),
            ) {
                groups.orEmpty().forEach { group ->
                    item(key = group.name, span = { GridItemSpan(maxLineSpan) }) {
                        Text(
                            group.name,
                            style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(start = 8.dp, top = 8.dp, bottom = 4.dp),
                        )
                    }
                    items(group.emoji, key = { it.text }) { emoji ->
                        Box(
                            Modifier
                                .size(48.dp)
                                .clip(CircleShape)
                                .clickable(onClickLabel = "React") {
                                    onPick(emoji.text)
                                    onDismiss()
                                }
                                .semantics { contentDescription = emoji.name },
                            contentAlignment = Alignment.Center,
                        ) { Text(emoji.text, fontSize = 26.sp) }
                    }
                }
            }
        }
    }
}

/** Older phones don't have the newer emoji, and would show a box. */
private val drawableEmoji: List<EmojiGroup> by lazy {
    val paint = Paint()
    EmojiCatalog.groups.map { g -> g.copy(emoji = g.emoji.filter { paint.hasGlyph(it.text) }) }.filter { it.emoji.isNotEmpty() }
}

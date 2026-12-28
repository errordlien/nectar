package app.nectar.desktop.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.nectar.core.matrix.media.MediaLoader
import app.nectar.core.matrix.mentions.MentionCandidate
import app.nectar.core.matrix.mentions.Mentions
import app.nectar.core.matrix.timeline.MessageBody
import app.nectar.core.matrix.timeline.TextStyle

/** The people an "@…" in the message box could be. Up and Down move [selected]; Enter or Tab picks it. */
@Composable
internal fun MentionPicker(people: List<MentionCandidate>, selected: Int, media: MediaLoader, onPick: (MentionCandidate) -> Unit) {
    val list = rememberLazyListState()
    LaunchedEffect(selected, people) {
        // Only scroll when it isn't fully in view, so the list doesn't jump.
        val view = list.layoutInfo
        val row = view.visibleItemsInfo.firstOrNull { it.index == selected }
        if (row == null || row.offset < 0 || row.offset + row.size > view.viewportEndOffset) list.scrollToItem(selected)
    }
    Surface(
        color = MaterialTheme.colorScheme.surfaceContainer,
        shape = RoundedCornerShape(12.dp),
        modifier = Modifier.fillMaxWidth().padding(bottom = 6.dp),
    ) {
        LazyColumn(state = list, modifier = Modifier.heightIn(max = 240.dp)) {
            itemsIndexed(people, key = { _, person -> person.userId }) { i, person ->
                Row(
                    Modifier
                        .fillMaxWidth()
                        .background(if (i == selected) MaterialTheme.colorScheme.secondaryContainer else Color.Transparent)
                        .clickable { onPick(person) }
                        .padding(horizontal = 12.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Avatar(person.name, person.avatarUrl, media, size = 28.dp)
                    Spacer(Modifier.width(10.dp))
                    Text(person.name, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
                    // Ids are noise, unless they're all that tells two people apart.
                    val detail = when {
                        person.isEveryone -> "Notify everyone in this chat"
                        people.any { it.name == person.name && it.userId != person.userId } -> person.userId
                        else -> null
                    }
                    detail?.let {
                        Spacer(Modifier.width(8.dp))
                        Text(
                            it,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        }
    }
}

/** A text message with the people mentioned in it standing out. */
internal fun withMentions(body: MessageBody.Text, color: Color): AnnotatedString = buildAnnotatedString {
    if (body.style == TextStyle.Emote) append("* ")
    val start = length
    append(body.body)
    for (mention in Mentions.inMessage(body)) {
        addStyle(SpanStyle(color = color, fontWeight = FontWeight.SemiBold), start + mention.start, start + mention.end)
    }
}

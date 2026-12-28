package app.nectar.ui.conversation

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.saveable.Saver
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.nectar.core.matrix.mentions.MentionCandidate
import app.nectar.core.matrix.mentions.MentionDraft
import app.nectar.core.matrix.mentions.MentionSpan
import app.nectar.core.matrix.mentions.MentionText
import app.nectar.ui.media.Avatar

/** The people an "@…" in the message box could be, shown above it. */
@Composable
internal fun MentionPicker(people: List<MentionCandidate>, onPick: (MentionCandidate) -> Unit) {
    Surface(color = MaterialTheme.colorScheme.surfaceContainer, modifier = Modifier.fillMaxWidth()) {
        LazyColumn(Modifier.heightIn(max = 220.dp)) {
            items(people, key = { it.userId }) { person ->
                Row(
                    Modifier.fillMaxWidth().clickable(onClickLabel = "Mention") { onPick(person) }.padding(horizontal = 16.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Avatar(person.name, person.avatarUrl, size = 32.dp)
                    Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f)) {
                        Text(person.name, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        // Ids are noise, unless they're all that tells two people apart.
                        val detail = when {
                            person.isEveryone -> "Notify everyone in this chat"
                            people.any { it.name == person.name && it.userId != person.userId } -> person.userId
                            else -> null
                        }
                        detail?.let {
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
}

/** Keeps who's mentioned along with the text when the screen is turned. */
internal val MentionDraftSaver: Saver<MentionDraft, Any> = Saver(
    save = { draft ->
        val message = draft.current
        arrayListOf(message.text).apply { message.mentions.forEach { add("${it.start} ${it.end} ${it.userId}") } }
    },
    restore = { saved ->
        val lines = (saved as List<*>).map { it as String }
        MentionDraft(
            MentionText(
                lines.first(),
                lines.drop(1).map { line -> line.split(' ', limit = 3).let { (start, end, id) -> MentionSpan(start.toInt(), end.toInt(), id) } },
            ),
        )
    },
)

package app.nectar.ui.conversation

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckBox
import androidx.compose.material.icons.filled.CheckBoxOutlineBlank
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.EmojiEvents
import androidx.compose.material.icons.filled.RadioButtonChecked
import androidx.compose.material.icons.filled.RadioButtonUnchecked
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import app.nectar.ui.components.MessageKeyboard
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import app.nectar.core.matrix.timeline.MessageBody

private const val MAX_ANSWERS = 20

/** A poll in a bubble: tap an answer to vote; counts show once you've voted (or it ends). */
@Composable
internal fun PollContent(
    poll: MessageBody.Poll,
    textColor: Color,
    canVote: Boolean,
    onVote: (List<String>) -> Unit,
    /** Set for your own open poll. */
    onEnd: (() -> Unit)?,
) {
    Column(Modifier.width(260.dp)) {
        Text(poll.question, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold, color = textColor)
        Text(
            when {
                poll.isEnded -> "Final results"
                poll.maxSelections > 1 -> "Choose up to ${poll.maxSelections}"
                else -> "Choose one"
            } + if (poll.isAnonymous) " · anonymous" else "",
            style = MaterialTheme.typography.labelSmall,
            color = textColor.copy(alpha = 0.7f),
        )
        Spacer(Modifier.height(6.dp))
        val total = poll.options.sumOf { it.votes }.coerceAtLeast(1)
        poll.options.forEach { option ->
            val winner = poll.isEnded && option.votes > 0 && option.votes == poll.topVotes
            Column(
                Modifier
                    .fillMaxWidth()
                    .clickable(enabled = canVote && !poll.isEnded) { poll.selectionAfterTap(option.id)?.let(onVote) }
                    .padding(vertical = 6.dp),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    val icon = when {
                        winner -> Icons.Filled.EmojiEvents
                        poll.maxSelections > 1 -> if (option.votedByMe) Icons.Filled.CheckBox else Icons.Filled.CheckBoxOutlineBlank
                        else -> if (option.votedByMe) Icons.Filled.RadioButtonChecked else Icons.Filled.RadioButtonUnchecked
                    }
                    Icon(
                        icon,
                        contentDescription = if (option.votedByMe) "Your vote" else null,
                        tint = if (option.votedByMe || winner) MaterialTheme.colorScheme.primary else textColor.copy(alpha = 0.6f),
                        modifier = Modifier.size(20.dp),
                    )
                    Spacer(Modifier.width(8.dp))
                    Text(
                        option.text,
                        style = MaterialTheme.typography.bodyLarge,
                        fontWeight = if (winner) FontWeight.SemiBold else FontWeight.Normal,
                        color = textColor,
                        modifier = Modifier.weight(1f),
                    )
                    if (poll.showResults) {
                        Text("${option.votes}", style = MaterialTheme.typography.labelMedium, color = textColor.copy(alpha = 0.8f))
                    }
                }
                if (poll.showResults) {
                    Spacer(Modifier.height(4.dp))
                    LinearProgressIndicator(
                        progress = { option.votes.toFloat() / total },
                        modifier = Modifier.fillMaxWidth().padding(start = 28.dp),
                    )
                }
            }
        }
        Spacer(Modifier.height(4.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                when {
                    poll.isAnonymous && !poll.isEnded -> "${poll.voterCount} voted · results when it ends"
                    poll.voterCount == 1 -> "1 vote"
                    else -> "${poll.voterCount} votes"
                },
                style = MaterialTheme.typography.labelSmall,
                color = textColor.copy(alpha = 0.7f),
                modifier = Modifier.weight(1f),
            )
            if (onEnd != null && !poll.isEnded && canVote) {
                TextButton(onClick = onEnd) { Text("End poll") }
            }
        }
    }
}

/** New poll: question, 2–20 answers, multiple choice and anonymous switches. */
@Composable
internal fun CreatePollDialog(
    onCreate: (question: String, answers: List<String>, multipleChoice: Boolean, anonymous: Boolean) -> Unit,
    onDismiss: () -> Unit,
) {
    var question by rememberSaveable { mutableStateOf("") }
    val answers = remember { mutableStateListOf("", "") }
    var multiple by rememberSaveable { mutableStateOf(false) }
    var anonymous by rememberSaveable { mutableStateOf(false) }
    val filled = answers.map { it.trim() }.filter { it.isNotEmpty() }
    val valid = question.isNotBlank() && filled.size >= 2 && filled.distinct().size == filled.size

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("New poll") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = question,
                    onValueChange = { question = it.take(340) },
                    label = { Text("Question") },
                    keyboardOptions = MessageKeyboard,
                    modifier = Modifier.fillMaxWidth(),
                )
                answers.forEachIndexed { i, answer ->
                    OutlinedTextField(
                        value = answer,
                        onValueChange = { answers[i] = it.take(140) },
                        label = { Text("Option ${i + 1}") },
                        keyboardOptions = MessageKeyboard,
                        singleLine = true,
                        trailingIcon = if (answers.size > 2) {
                            { IconButton(onClick = { answers.removeAt(i) }) { Icon(Icons.Filled.Close, "Remove option") } }
                        } else {
                            null
                        },
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
                if (answers.size < MAX_ANSWERS) {
                    TextButton(onClick = { answers.add("") }) { Text("Add option") }
                }
                SwitchRow("Allow multiple answers", multiple) { multiple = it }
                SwitchRow("Anonymous (results shown when it ends)", anonymous) { anonymous = it }
            }
        },
        confirmButton = {
            TextButton(onClick = { onCreate(question, filled, multiple, anonymous) }, enabled = valid) { Text("Create") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

@Composable
private fun SwitchRow(label: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable { onChange(!checked) }.padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(label, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
        Switch(checked = checked, onCheckedChange = onChange)
    }
}

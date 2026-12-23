package app.nectar.ui.conversation

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Translate
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import app.nectar.core.matrix.timeline.EventRef
import app.nectar.core.matrix.timeline.Forwarding
import app.nectar.core.matrix.timeline.MessageBody
import app.nectar.core.matrix.timeline.TimelineEntry
import app.nectar.translation.ChatTranslations
import app.nectar.translation.Languages
import app.nectar.translation.MessageTranslation
import app.nectar.translation.MessageTranslator
import app.nectar.translation.TranslationQuestion
import app.nectar.translation.TranslationText
import app.nectar.ui.translation.LanguagePickerDialog

/** The words of this message that could be translated: its text, or a photo's caption. Null if there are none. */
internal fun TimelineEntry.Message.translatableText(): String? {
    val text = when (val b = body) {
        // Some apps put the message they reply to in the text as well.
        is MessageBody.Text -> Forwarding.withoutReplyFallback(b).body
        is MessageBody.Attachment -> b.caption
        else -> null
    }
    return text?.takeIf { TranslationText.words(it).isNotEmpty() }
}

/** Names this message among the chat's translations: the same wherever it's shown, unlike its timeline key. */
internal val TimelineEntry.Message.translationKey: String
    get() = when (val ref = id) {
        is EventRef.Remote -> ref.eventId
        is EventRef.Local -> ref.transactionId
    }

/** The translation under a message. Tap the last line if it got the language wrong. */
@Composable
internal fun TranslationBlock(translation: MessageTranslation, textColor: Color, onFixLanguage: () -> Unit) {
    val faint = textColor.copy(alpha = 0.7f)
    Column(Modifier.padding(top = 6.dp)) {
        HorizontalDivider(color = textColor.copy(alpha = 0.2f))
        Spacer(Modifier.size(6.dp))
        when (translation) {
            is MessageTranslation.Working -> Row(verticalAlignment = Alignment.CenterVertically) {
                CircularProgressIndicator(Modifier.size(14.dp), strokeWidth = 2.dp, color = faint)
                Spacer(Modifier.width(8.dp))
                Text("Translating…", style = MaterialTheme.typography.bodyMedium, color = faint)
            }
            is MessageTranslation.Done -> {
                Text(rememberLinkified(translation.text), style = MaterialTheme.typography.bodyLarge, color = textColor)
                // Google's terms ask for its name next to what it translated.
                Text(
                    "Translated from ${Languages.name(translation.from)} by Google Translate",
                    style = MaterialTheme.typography.labelSmall,
                    color = faint,
                    modifier = Modifier
                        .clickable(onClickLabel = "Change language", onClick = onFixLanguage)
                        .padding(vertical = 4.dp),
                )
            }
        }
    }
}

/** What has to be settled before a message can be translated. */
@Composable
internal fun TranslationQuestionDialog(question: TranslationQuestion, translations: ChatTranslations, downloaded: Set<String>) {
    when (question) {
        is TranslationQuestion.Download -> AlertDialog(
            onDismissRequest = translations::dismissQuestion,
            icon = { Icon(Icons.Outlined.Translate, null) },
            title = { Text("Download ${Languages.names(question.languages)}?") },
            text = {
                Text(
                    "About ${question.languages.size * MessageTranslator.LANGUAGE_MB} MB, once. After that Nectar translates on " +
                        "this phone, and your messages aren't sent to anyone. Google does get usage figures, like which languages you use.",
                )
            },
            confirmButton = { TextButton(onClick = { translations.download(question) }) { Text("Download") } },
            dismissButton = { TextButton(onClick = translations::dismissQuestion) { Text("Cancel") } },
        )
        is TranslationQuestion.Language -> LanguagePickerDialog(
            title = "What language is this in?",
            note = question.detected?.let { "It looks like ${Languages.name(it)}." } ?: "Nectar couldn't tell.",
            selected = question.detected,
            downloaded = downloaded,
            onPick = { translations.translateFrom(question, it) },
            onDismiss = translations::dismissQuestion,
        )
    }
}

/** Above the message box when auto-translate needs [languages] that aren't on the phone. */
@Composable
internal fun TranslationDownloadBar(languages: Set<String>, downloading: Set<String>, onDownload: () -> Unit, onDecline: () -> Unit) {
    val names = Languages.names(languages)
    val busy = downloading.containsAll(languages)
    Surface(color = MaterialTheme.colorScheme.secondaryContainer, modifier = Modifier.fillMaxWidth()) {
        Row(Modifier.padding(start = 16.dp, end = 8.dp, top = 4.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            if (busy) {
                CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
            } else {
                Icon(Icons.Outlined.Translate, null, Modifier.size(18.dp))
            }
            Spacer(Modifier.width(8.dp))
            Text(
                if (busy) "Downloading $names…" else "Download $names to translate? About ${languages.size * MessageTranslator.LANGUAGE_MB} MB",
                style = MaterialTheme.typography.labelLarge,
                modifier = Modifier.weight(1f).padding(vertical = 8.dp),
            )
            if (!busy) {
                TextButton(onClick = onDecline) { Text("Not now") }
                TextButton(onClick = onDownload) { Text("Download") }
            }
        }
    }
}

package app.nectar.ui.translation

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.Storage
import androidx.compose.material.icons.outlined.Translate
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.nectar.prefs.AppPrefs
import app.nectar.translation.Languages
import app.nectar.translation.MessageTranslator
import app.nectar.ui.components.ActionRunner
import app.nectar.ui.components.SettingsRow

/** Settings for translating messages: the language, what's downloaded, and the small print. */
@Composable
internal fun TranslationSettings(store: AppPrefs, runner: ActionRunner) {
    val prefs by store.state.collectAsStateWithLifecycle()
    val onPhone by MessageTranslator.downloaded.collectAsStateWithLifecycle()
    val downloaded = onPhone.orEmpty()
    // English is built in, so there's nothing to delete.
    val removable = (downloaded - Languages.ENGLISH).sortedBy { Languages.name(it) }
    LaunchedEffect(Unit) { runCatching { MessageTranslator.refresh() } }
    var picking by remember { mutableStateOf(false) }
    var managing by remember { mutableStateOf(false) }
    var explaining by remember { mutableStateOf(false) }

    val phoneLanguage = remember { Languages.ofPhone(MessageTranslator.supported) }
    val target = prefs.translateTo ?: phoneLanguage
    SettingsRow(Icons.Outlined.Translate, "Translate messages to", Languages.name(target), onClick = { picking = true })
    if (removable.isNotEmpty()) {
        SettingsRow(
            Icons.Outlined.Storage,
            "Downloaded languages",
            "${Languages.names(removable)} · about ${removable.size * MessageTranslator.LANGUAGE_MB} MB",
            onClick = { managing = true },
        )
    }
    SettingsRow(Icons.Outlined.Info, "About translation", "Done on this phone, by Google Translate", onClick = { explaining = true })

    if (picking) {
        LanguagePickerDialog(
            title = "Translate messages to",
            note = null,
            selected = target,
            downloaded = downloaded,
            onPick = { language ->
                picking = false
                // The phone's own language keeps following the phone.
                store.update { it.copy(translateTo = language.takeIf { l -> l != phoneLanguage }) }
            },
            onDismiss = { picking = false },
        )
    }
    if (managing && removable.isNotEmpty()) {
        AlertDialog(
            onDismissRequest = { managing = false },
            title = { Text("Downloaded languages") },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    removable.forEach { language ->
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(Languages.name(language), Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
                            IconButton(onClick = {
                                runner.run("Couldn't delete ${Languages.name(language)}") { MessageTranslator.delete(language) }
                            }) { Icon(Icons.Outlined.Delete, "Delete ${Languages.name(language)}") }
                        }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { managing = false }) { Text("Close") } },
        )
    }
    if (explaining) {
        val uriHandler = LocalUriHandler.current
        AlertDialog(
            onDismissRequest = { explaining = false },
            title = { Text("About translation") },
            text = { Text(ABOUT, Modifier.verticalScroll(rememberScrollState())) },
            confirmButton = { TextButton(onClick = { explaining = false }) { Text("Close") } },
            dismissButton = {
                TextButton(onClick = { runCatching { uriHandler.openUri("https://translate.google.com") } }) { Text("Google Translate") }
            },
        )
    }
}

/** The last paragraph is Google's, word for word, as its attribution rules require. */
private const val ABOUT =
    "Messages are translated on this phone by Google Translate, through Google's ML Kit. Their text isn't sent to Google or anyone " +
        "else.\n\nML Kit does send Google usage figures: details of your phone and of Nectar, which languages you translate, how long " +
        "it takes and any errors.\n\nIt's fine for everyday chat, but weak on slang, so check anything that matters.\n\n" +
        "THIS SERVICE MAY CONTAIN TRANSLATIONS POWERED BY GOOGLE. GOOGLE DISCLAIMS ALL WARRANTIES RELATED TO THE TRANSLATIONS, " +
        "EXPRESS OR IMPLIED, INCLUDING ANY WARRANTIES OF ACCURACY, RELIABILITY, AND ANY IMPLIED WARRANTIES OF MERCHANTABILITY, " +
        "FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT."

/** Every language that can be translated, those already on the phone first. */
@Composable
internal fun LanguagePickerDialog(
    title: String,
    note: String?,
    selected: String?,
    downloaded: Set<String>,
    onPick: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    val languages = remember(downloaded) {
        MessageTranslator.supported.sortedWith(compareBy({ it !in downloaded }, { Languages.name(it) }))
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column {
                note?.let { Text(it, modifier = Modifier.padding(bottom = 8.dp)) }
                LazyColumn(Modifier.heightIn(max = 400.dp)) {
                    items(languages, key = { it }) { language ->
                        Row(
                            Modifier.fillMaxWidth().clickable { onPick(language) }.padding(vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(Modifier.weight(1f)) {
                                Text(Languages.name(language), style = MaterialTheme.typography.bodyLarge)
                                if (language in downloaded) {
                                    Text("On this phone", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                            }
                            if (language == selected) Icon(Icons.Filled.Check, "Selected")
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

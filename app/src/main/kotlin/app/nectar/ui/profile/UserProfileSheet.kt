package app.nectar.ui.profile

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Chat
import androidx.compose.material.icons.outlined.Block
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.Link
import androidx.compose.material.icons.outlined.VerifiedUser
import app.nectar.ui.security.LocalSecurityActions
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.nectar.core.matrix.MatrixSession
import app.nectar.core.matrix.account.UserProfile
import app.nectar.core.matrix.contacts.Network
import app.nectar.ui.components.ActionTile
import app.nectar.ui.contacts.LinkContactDialog
import app.nectar.ui.components.BadgedAvatar
import app.nectar.ui.components.NetworkChip
import app.nectar.ui.components.SettingsRow
import app.nectar.ui.components.rememberActionRunner

/**
 * Someone's profile: name, id, which networks they're on (merged contact),
 * and actions to message, copy their id, or block them.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun UserProfileSheet(
    session: MatrixSession,
    userId: String,
    onOpenRoom: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    val runner = rememberActionRunner()
    val clipboard = LocalClipboardManager.current
    val contacts by session.contacts.state.collectAsStateWithLifecycle()
    val ignored by session.account.ignoredUsers.collectAsStateWithLifecycle()
    var profile by remember(userId) { mutableStateOf(UserProfile(userId, null, null)) }
    LaunchedEffect(userId) { runCatching { profile = session.account.profile(userId) } }
    val person = contacts.personForUser(userId)
    val network = person?.identities?.firstOrNull { it.userId == userId }?.network
        ?: Network.fromUserId(userId, session.userId.substringAfter(':', ""))
    val blocked = userId in ignored
    var linking by remember { mutableStateOf(false) }

    if (linking && person != null) {
        LinkContactDialog(
            exclude = person,
            people = contacts.people,
            onPick = { other ->
                linking = false
                runner.run("Couldn't link") {
                    session.contacts.merge(person, other)
                    runner.toast("Linked ${person.name} and ${other.name}")
                }
            },
            onDismiss = { linking = false },
        )
    }

    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(
            Modifier.fillMaxWidth().padding(horizontal = 24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            BadgedAvatar(profile.name, profile.avatarUrl, listOf(network), size = 88.dp)
            Text(person?.name ?: profile.name, style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.SemiBold, textAlign = TextAlign.Center)
            Text(userId, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            val networks = person?.networks ?: listOf(network)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) { networks.forEach { NetworkChip(it) } }
            if (person != null && person.identities.size > 1) {
                Text(
                    "Linked contact: ${person.identities.size} accounts",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.primary,
                )
            }
        }
        Row(Modifier.fillMaxWidth().padding(vertical = 12.dp), horizontalArrangement = Arrangement.SpaceEvenly) {
            if (userId != session.userId) {
                ActionTile(Icons.AutoMirrored.Outlined.Chat, "Message", onClick = {
                    runner.run("Couldn't open the chat") { onOpenRoom(session.startDirectChat(userId)) }
                })
            }
            val security = LocalSecurityActions.current
            if (security != null && userId != session.userId && network == Network.Matrix) {
                ActionTile(Icons.Outlined.VerifiedUser, "Verify", onClick = {
                    onDismiss()
                    security.verifyUser(userId)
                })
            }
            if (person != null && userId != session.userId) {
                ActionTile(Icons.Outlined.Link, "Link", onClick = { linking = true })
            }
            ActionTile(Icons.Outlined.ContentCopy, "Copy ID", onClick = {
                clipboard.setText(AnnotatedString(userId))
                runner.toast("Copied $userId")
            })
        }
        if (userId != session.userId) {
            SettingsRow(
                Icons.Outlined.Block,
                if (blocked) "Unblock" else "Block",
                if (blocked) "Their messages are hidden" else "Hide their messages and invites everywhere",
                tint = MaterialTheme.colorScheme.error,
                titleColor = MaterialTheme.colorScheme.error,
                onClick = {
                    runner.run(if (blocked) "Couldn't unblock" else "Couldn't block") {
                        if (blocked) session.account.unignore(userId) else session.account.ignore(userId)
                    }
                },
            )
        }
        SnackbarHost(runner.snackbar)
        Spacer(Modifier.size(24.dp))
    }
}

package app.nectar.desktop.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedCard
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.nectar.core.matrix.honeycomb.LeftoverAccount
import app.nectar.core.matrix.honeycomb.LeftoverChat
import app.nectar.core.matrix.honeycomb.LeftoverChats
import app.nectar.core.matrix.honeycomb.Leftovers
import app.nectar.core.matrix.media.MediaLoader
import app.nectar.ui.shared.formatDay
import app.nectar.ui.shared.formatListTimestamp
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.launch

/** Finds the chats that disconnected bridge accounts left behind, and removes the ones you pick. */
@Composable
fun LeftoversDialog(leftovers: LeftoverChats, media: MediaLoader, onDismiss: () -> Unit) {
    val scope = rememberCoroutineScope()
    var look by remember { mutableStateOf(0) }
    var found by remember { mutableStateOf<Leftovers?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var open by remember { mutableStateOf<LeftoverAccount?>(null) }
    /** What's being done, and how far along it is. */
    var working by remember { mutableStateOf<Pair<String, Float>?>(null) }
    var result by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(look) {
        found = null
        error = null
        working = "Looking through your chats…" to 0f
        try {
            found = leftovers.find { done, of -> working = "Checked $done of $of chats…" to if (of == 0) 1f else done.toFloat() / of }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            error = e.message ?: "Couldn't look for old chats"
        }
        working = null
    }

    fun remove(account: LeftoverAccount, chats: List<LeftoverChat>) {
        open = null
        working = "Removing ${chatCount(chats.size)}…" to 0f
        scope.launch {
            val failed = leftovers.remove(account, chats) { working = "Removed $it of ${chats.size}…" to it.toFloat() / chats.size }
            result = "Removed ${chatCount(chats.size - failed.size)}." +
                if (failed.isEmpty()) "" else " ${chatCount(failed.size)} couldn't be removed. Try those again."
            look++
        }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Old chats") },
        text = {
            Column(Modifier.width(520.dp).heightIn(max = 560.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                result?.let { Text(it) }
                error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                working?.let { (what, part) ->
                    Text(what)
                    LinearProgressIndicator(progress = { part }, modifier = Modifier.fillMaxWidth())
                }
                found?.takeIf { working == null }?.let { LeftoverAccounts(it, onOpen = { account -> open = account }) }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Close") } },
        dismissButton = { if (working == null) TextButton(onClick = { result = null; look++ }) { Text("Look again") } },
    )
    open?.let { account -> PickLeftovers(account, media, onRemove = { remove(account, it) }, onDismiss = { open = null }) }
}

@Composable
internal fun LeftoverAccounts(found: Leftovers, onOpen: (LeftoverAccount) -> Unit) {
    val small = MaterialTheme.typography.bodySmall
    if (found.accounts.isEmpty()) {
        Text("No old chats found.")
    } else {
        Text("These came from accounts you're no longer signed in with, so they don't get new messages. Nothing is removed until you choose it.")
        LazyColumn(Modifier.heightIn(max = 320.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            items(found.accounts, key = { it.key }) { account ->
                OutlinedCard(onClick = { onOpen(account) }, modifier = Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text("${account.networkName}: ${chatCount(account.chats.size)}", style = MaterialTheme.typography.titleSmall)
                        account.chats.firstOrNull()?.room?.lastMessageTimestampMillis?.let { Text("Last message ${formatDay(it)}", style = small) }
                        account.loginId?.let { Text("Account $it", style = small, maxLines = 1, overflow = TextOverflow.Ellipsis) }
                        account.doubt?.let { Text(doubtText(it), style = small, color = MaterialTheme.colorScheme.error) }
                    }
                }
            }
        }
    }
    if (found.unreachable.isNotEmpty()) {
        Text("Couldn't ask ${found.unreachable.joinToString()}, so there may be more.", style = small, color = MaterialTheme.colorScheme.error)
    }
    if (found.unchecked > 0) Text("${chatCount(found.unchecked)} couldn't be checked just now.", style = small, color = MaterialTheme.colorScheme.error)
    Text("Missing one? An account that only needs a new login still counts as yours. If you don't want it any more, disconnect it under Bridges first.", style = small)
}

private fun doubtText(doubt: LeftoverAccount.Doubt) = when (doubt) {
    LeftoverAccount.Doubt.UnknownBridge -> "Honeycomb doesn't run this bridge, so these may still be in use."
    LeftoverAccount.Doubt.UnknownAccount -> "The bridge can't say for sure that these aren't in use. Check the date of the last message."
}

private fun chatCount(n: Int) = if (n == 1) "1 chat" else "$n chats"

@Composable
private fun PickLeftovers(account: LeftoverAccount, media: MediaLoader, onRemove: (List<LeftoverChat>) -> Unit, onDismiss: () -> Unit) {
    var picked by remember(account) { mutableStateOf(if (account.doubt == null) account.chats.toSet() else emptySet()) }
    var sure by remember(account) { mutableStateOf(false) }
    if (sure) {
        val alone = picked.count { !it.hasCurrent }
        AlertDialog(
            onDismissRequest = { sure = false },
            title = { Text("Remove ${chatCount(picked.size)}?") },
            text = {
                Text(
                    "They go from Nectar on all your devices, with their messages, and you can't get them back. Nothing changes in ${account.networkName} itself." +
                        if (alone == 0) "" else "\n\n$alone of them have no current chat with the same name.",
                )
            },
            confirmButton = {
                TextButton(onClick = { onRemove(account.chats.filter { it in picked }) }) { Text("Remove", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = { TextButton(onClick = { sure = false }) { Text("Cancel") } },
        )
        return
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("${account.networkName}: ${chatCount(account.chats.size)}") },
        text = { LeftoverPicker(account.chats, picked, { picked = it }) { Avatar(it.room.name, it.room.avatarUrl, media, size = 32.dp) } },
        confirmButton = {
            TextButton(enabled = picked.isNotEmpty(), onClick = { sure = true }) { Text("Remove ${chatCount(picked.size)}…", color = MaterialTheme.colorScheme.error) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

@Composable
internal fun LeftoverPicker(
    chats: List<LeftoverChat>,
    picked: Set<LeftoverChat>,
    onPick: (Set<LeftoverChat>) -> Unit,
    avatar: @Composable (LeftoverChat) -> Unit,
) {
    val row = Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp))
    Column(Modifier.width(480.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        fun all(now: Boolean) = onPick(if (now) chats.toSet() else emptySet())
        val everything = picked.size == chats.size
        Row(row.clickable { all(!everything) }.padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("All of them", Modifier.weight(1f), style = MaterialTheme.typography.titleSmall)
            Checkbox(checked = everything, onCheckedChange = ::all)
        }
        LazyColumn(Modifier.fillMaxWidth().height(360.dp)) {
            items(chats, key = { it.room.roomId }) { chat ->
                fun set(now: Boolean) = onPick(if (now) picked + chat else picked - chat)
                Row(
                    row.clickable { set(chat !in picked) }.padding(horizontal = 4.dp, vertical = 2.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    avatar(chat)
                    Column(Modifier.weight(1f)) {
                        Text(chat.room.name, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        val about = listOfNotNull(
                            chat.room.lastMessageTimestampMillis?.let(::formatListTimestamp),
                            if (chat.hasCurrent) null else "No current chat with this name",
                        )
                        if (about.isNotEmpty()) {
                            Text(about.joinToString(" · "), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                    Checkbox(checked = chat in picked, onCheckedChange = ::set)
                }
            }
        }
    }
}

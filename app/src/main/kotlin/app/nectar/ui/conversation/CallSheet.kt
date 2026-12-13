package app.nectar.ui.conversation

import android.content.ActivityNotFoundException
import android.content.Context
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Call
import androidx.compose.material.icons.outlined.Phone
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import app.nectar.calls.ChatCallOption
import app.nectar.ui.components.NetworkBadge

/**
 * What the call button does: with one way to call, go straight there; with a
 * linked contact (several networks) or a missing app, let the user pick.
 * Returns true if it launched something, false if the picker should show.
 */
fun placeCallDirectly(context: Context, options: List<ChatCallOption>): Boolean {
    val apps = options.filter { !it.isPhone }
    val only = apps.singleOrNull()?.takeIf { it.available } ?: return false
    return launch(context, only)
}

private fun launch(context: Context, option: ChatCallOption): Boolean = try {
    option.intent?.let { context.startActivity(it); true } ?: false
} catch (_: ActivityNotFoundException) {
    false
} catch (_: SecurityException) {
    false
}

/** Picker for linked contacts: one row per network, then phone numbers. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CallPickerSheet(
    context: Context,
    name: String,
    options: List<ChatCallOption>,
    onError: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(Modifier.verticalScroll(rememberScrollState()).padding(bottom = 24.dp)) {
            Text("Call $name with", style = MaterialTheme.typography.titleLarge, modifier = Modifier.padding(horizontal = 24.dp, vertical = 8.dp))
            if (options.isEmpty()) {
                Text(
                    "None of this chat's networks support calls that Nectar can hand off to.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 24.dp, vertical = 8.dp),
                )
            }
            options.forEach { option ->
                Row(
                    Modifier
                        .fillMaxWidth()
                        .clickable(enabled = option.available) {
                            if (launch(context, option)) onDismiss() else onError("Couldn't open ${option.label}")
                        }
                        .padding(horizontal = 24.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(16.dp),
                ) {
                    Box(Modifier.size(32.dp), contentAlignment = Alignment.Center) {
                        val network = option.network
                        if (network != null) NetworkBadge(network, size = 28.dp) else Icon(Icons.Outlined.Phone, null)
                    }
                    Column(Modifier.weight(1f)) {
                        Text(option.label, style = MaterialTheme.typography.titleMedium)
                        val detail = if (option.available) option.detail else "Not installed"
                        detail?.let {
                            Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                    if (option.available) {
                        Icon(Icons.Outlined.Call, null, tint = MaterialTheme.colorScheme.primary)
                    } else {
                        option.installIntent?.let { install ->
                            TextButton(onClick = {
                                try {
                                    context.startActivity(install)
                                } catch (_: ActivityNotFoundException) {
                                    onError("No app store found")
                                }
                            }) { Text("Get app") }
                        }
                    }
                }
            }
            Spacer(Modifier.width(0.dp))
            Text(
                "Bridges can't carry call audio, so calls open in the network's own app.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 24.dp, vertical = 8.dp),
            )
        }
    }
}

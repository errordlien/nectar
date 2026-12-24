package app.nectar.ui.profiles

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.nectar.core.matrix.profiles.ProfileEntry
import app.nectar.ui.components.ScrollingSheet
import app.nectar.ui.components.SettingsRow

/** What [app.nectar.core.matrix.profiles.Profile.color] picks from. Dark enough for white letters. */
private val ProfileColors = listOf(
    "Amber" to Color(0xFF8A5100),
    "Blue" to Color(0xFF1F5FA8),
    "Green" to Color(0xFF2E6B3A),
    "Purple" to Color(0xFF6A4A9C),
    "Red" to Color(0xFFA63A3A),
    "Teal" to Color(0xFF00696D),
)

internal val PROFILE_COLOR_COUNT = ProfileColors.size

@Composable
fun ProfileDot(title: String, color: Int, size: Dp = 40.dp) {
    Box(Modifier.size(size).clip(CircleShape).background(ProfileColors[color.mod(ProfileColors.size)].second), Alignment.Center) {
        Text(
            title.trimStart('@').take(1).uppercase(),
            color = Color.White,
            style = if (size >= 40.dp) MaterialTheme.typography.titleMedium else MaterialTheme.typography.labelMedium,
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ProfileColorPicker(selected: Int, onPick: (Int) -> Unit) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        ProfileColors.forEachIndexed { i, (name, color) ->
            Box(
                Modifier
                    .size(40.dp)
                    .clip(CircleShape)
                    .background(color)
                    .then(if (i == selected) Modifier.border(3.dp, MaterialTheme.colorScheme.onSurface, CircleShape) else Modifier)
                    .selectable(selected = i == selected, role = Role.RadioButton) { onPick(i) }
                    .semantics { contentDescription = name },
                Alignment.Center,
            ) {
                if (i == selected) Icon(Icons.Filled.Check, contentDescription = null, tint = Color.White)
            }
        }
    }
}

/** Every profile on this device: tap one to switch to it. */
@Composable
fun ProfileSwitcherSheet(
    entries: List<ProfileEntry>,
    onSelect: (ProfileEntry) -> Unit,
    /** Only offered for the account on screen. */
    onEdit: (ProfileEntry) -> Unit,
    onAdd: () -> Unit,
    onDismiss: () -> Unit,
) {
    val account = entries.firstOrNull { it.isCurrent }?.userId
    ScrollingSheet(onDismiss) {
        Text("Profiles", style = MaterialTheme.typography.titleLarge, modifier = Modifier.padding(horizontal = 24.dp, vertical = 8.dp))
        entries.forEach { entry ->
            Row(
                Modifier
                    .fillMaxWidth()
                    .selectable(selected = entry.isCurrent, role = Role.RadioButton) { onSelect(entry) }
                    .padding(start = 24.dp, end = 12.dp, top = 8.dp, bottom = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                ProfileDot(entry.title, entry.profile.color)
                Spacer(Modifier.width(16.dp))
                Column(Modifier.weight(1f)) {
                    Text(entry.title, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(
                        entry.userId,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                if (entry.isCurrent) Icon(Icons.Filled.Check, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                if (entry.userId == account) {
                    IconButton(onClick = { onEdit(entry) }) { Icon(Icons.Outlined.Edit, "Edit ${entry.title}") }
                }
            }
        }
        SettingsRow(
            Icons.Outlined.Add,
            "Add a profile",
            "Keep work and home apart, with this Matrix login or another",
            onClick = onAdd,
        )
    }
}

/** Name, colour, and whether it uses the Matrix login on screen ([userId]) or one of its own. */
@Composable
fun AddProfileDialog(
    userId: String,
    /** The one after the colours in use. */
    firstColor: Int,
    onAdd: (name: String, color: Int, newLogin: Boolean) -> Unit,
    onDismiss: () -> Unit,
) {
    var name by remember { mutableStateOf("") }
    var color by remember { mutableIntStateOf(firstColor.mod(PROFILE_COLOR_COUNT)) }
    var newLogin by remember { mutableStateOf(false) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Add a profile") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                OutlinedTextField(
                    name,
                    { name = it },
                    label = { Text("Name") },
                    placeholder = { Text("Work") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                ProfileColorPicker(color) { color = it }
                Column {
                    LoginChoice("Same Matrix login", "Uses $userId. You pick which bridges it shows.", !newLogin) { newLogin = false }
                    LoginChoice("Different Matrix login", "Another account, on this server or a different one, with its own bridges.", newLogin) { newLogin = true }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = { onAdd(name.trim(), color, newLogin) }, enabled = name.isNotBlank()) {
                Text(if (newLogin) "Sign in" else "Add")
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

@Composable
private fun LoginChoice(title: String, detail: String, selected: Boolean, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().selectable(selected = selected, role = Role.RadioButton, onClick = onClick).padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RadioButton(selected = selected, onClick = null)
        Spacer(Modifier.width(12.dp))
        Column {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            Text(detail, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

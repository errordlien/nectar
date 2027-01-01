package app.nectar.ui.settings

import app.nectar.ui.components.readableWidth
import android.content.Intent
import app.nectar.core.matrix.swarm.SwarmAccess
import app.nectar.core.matrix.swarm.SwarmLibrary
import app.nectar.ui.rooms.SwarmUnlockDialog
import kotlinx.coroutines.launch
import androidx.compose.material.icons.outlined.Search
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.LaunchedEffect
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Logout
import androidx.compose.material.icons.outlined.Block
import androidx.compose.material.icons.outlined.Code
import androidx.compose.material.icons.outlined.DarkMode
import androidx.compose.material.icons.outlined.Devices
import androidx.compose.material.icons.outlined.Hub
import androidx.compose.material.icons.outlined.DoneAll
import androidx.compose.material.icons.outlined.EmojiEmotions
import androidx.compose.material.icons.outlined.Gavel
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.Keyboard
import androidx.compose.material.icons.outlined.Link
import androidx.compose.material.icons.outlined.Notifications
import androidx.compose.material.icons.outlined.People
import androidx.compose.material.icons.outlined.PhotoCamera
import androidx.compose.material.icons.outlined.Screenshot
import androidx.compose.material.icons.outlined.Security
import androidx.compose.material.icons.outlined.SwitchAccount
import androidx.compose.material.icons.outlined.Sync
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import androidx.compose.runtime.produceState
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.nectar.NectarApplication
import app.nectar.core.matrix.AppState
import app.nectar.core.matrix.MatrixSession
import app.nectar.core.matrix.settings.forSettings
import app.nectar.lock.AppLockSettings
import app.nectar.prefs.AppPrefs
import app.nectar.prefs.ThemeMode
import app.nectar.ui.components.SectionHeader
import app.nectar.ui.components.SettingsRow
import app.nectar.ui.components.SwitchRow
import app.nectar.ui.components.rememberActionRunner
import app.nectar.ui.media.Avatar
import app.nectar.ui.translation.TranslationSettings
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * App settings, grouped like Signal's: profile, notifications, privacy,
 * security, appearance, contacts, about, sign out.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(
    account: AppState.LoggedIn,
    session: MatrixSession,
    onOpenNotifications: () -> Unit,
    /** Null until the encryption settings screen is available. */
    onOpenSecurity: (() -> Unit)?,
    onOpenProfiles: () -> Unit,
    /** Bridge logins, shown when the server runs Honeycomb. */
    onOpenBridges: () -> Unit,
    onLogout: () -> Unit,
) {
    val context = LocalContext.current
    val prefsStore = AppPrefs.get(context)
    val prefs by prefsStore.state.collectAsStateWithLifecycle()
    val profile by session.account.profile.collectAsStateWithLifecycle()
    val ignored by session.account.ignoredUsers.collectAsStateWithLifecycle()
    val runner = rememberActionRunner()
    // Only servers that run Honeycomb get the Bridges row.
    val honeycomb by produceState<String?>(null, session) { value = session.honeycomb.discover() }

    // Worth naming only when there's a choice.
    val accounts = (context.applicationContext as NectarApplication).accounts
    val slots by accounts.slots.collectAsStateWithLifecycle()
    val settingsSlot by remember(accounts) { accounts.forSettings }.collectAsStateWithLifecycle(null)
    val settingsAccount = settingsSlot?.userId?.takeIf { slots.size > 1 }

    var editingName by remember { mutableStateOf(false) }
    var pickingTheme by remember { mutableStateOf(false) }
    var showBlocked by remember { mutableStateOf(false) }
    var confirmLogout by remember { mutableStateOf(false) }

    val pickAvatar = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri != null) {
            runner.run("Couldn't change your picture", onSuccess = { runner.toast("Profile picture updated") }) {
                val (mime, bytes) = withContext(Dispatchers.IO) {
                    val resolver = context.contentResolver
                    (resolver.getType(uri) ?: "image/jpeg") to (resolver.openInputStream(uri)?.use { it.readBytes() } ?: error("can't read"))
                }
                session.account.setAvatar(mime, bytes)
            }
        }
    }

    if (editingName) {
        var name by remember { mutableStateOf(profile.displayName.orEmpty()) }
        AlertDialog(
            onDismissRequest = { editingName = false },
            title = { Text("Display name") },
            text = { OutlinedTextField(name, { name = it }, singleLine = true, modifier = Modifier.fillMaxWidth()) },
            confirmButton = {
                TextButton(onClick = {
                    editingName = false
                    runner.run("Couldn't change your name") { session.account.setDisplayName(name) }
                }, enabled = name.isNotBlank()) { Text("Save") }
            },
            dismissButton = { TextButton(onClick = { editingName = false }) { Text("Cancel") } },
        )
    }
    if (pickingTheme) {
        AlertDialog(
            onDismissRequest = { pickingTheme = false },
            title = { Text("Theme") },
            text = {
                Column {
                    ThemeMode.entries.forEach { mode ->
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .selectable(selected = prefs.theme == mode, onClick = {
                                    prefsStore.update { it.copy(theme = mode) }
                                    pickingTheme = false
                                })
                                .padding(vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            RadioButton(selected = prefs.theme == mode, onClick = null)
                            Spacer(Modifier.width(12.dp))
                            Text(mode.label)
                        }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { pickingTheme = false }) { Text("Close") } },
        )
    }
    if (showBlocked) {
        AlertDialog(
            onDismissRequest = { showBlocked = false },
            title = { Text("Blocked people") },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    if (ignored.isEmpty()) Text("You haven't blocked anyone.")
                    ignored.forEach { id ->
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(id, modifier = Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
                            TextButton(onClick = { runner.run("Couldn't unblock") { session.account.unignore(id) } }) { Text("Unblock") }
                        }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { showBlocked = false }) { Text("Close") } },
        )
    }
    if (confirmLogout) {
        AlertDialog(
            onDismissRequest = { confirmLogout = false },
            title = { Text("Sign out?") },
            text = {
                Text(
                    "Make sure your encryption keys are backed up first, or you'll lose access to your encrypted message history on this device.",
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    confirmLogout = false
                    onLogout()
                }) { Text("Sign out", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = { TextButton(onClick = { confirmLogout = false }) { Text("Cancel") } },
        )
    }

    Scaffold(
        topBar = { TopAppBar(title = { Text("Settings", fontWeight = FontWeight.SemiBold) }) },
        snackbarHost = { SnackbarHost(runner.snackbar) },
    ) { padding ->
        Column(
            Modifier
                .padding(padding)
                .fillMaxSize()
                .readableWidth()
                .verticalScroll(rememberScrollState()),
        ) {
            // Profile card.
            Row(
                Modifier
                    .fillMaxWidth()
                    .clickable { editingName = true }
                    .padding(horizontal = 24.dp, vertical = 16.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Surface(
                    shape = androidx.compose.foundation.shape.CircleShape,
                    onClick = { pickAvatar.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) },
                ) {
                    Avatar(profile.name, profile.avatarUrl, size = 72.dp)
                }
                Spacer(Modifier.width(16.dp))
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(profile.displayName ?: account.userId, style = MaterialTheme.typography.titleLarge)
                    Text(account.userId, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Text(
                        "Tap to edit name · tap picture to change it",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.primary,
                    )
                }
                Icon(Icons.Outlined.PhotoCamera, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            HorizontalDivider()

            SectionHeader("Account")
            SettingsRow(
                Icons.Outlined.SwitchAccount,
                "Profiles",
                "Switch, add or change profiles, and pick the bridges each one shows",
                onClick = onOpenProfiles,
            )
            SwitchRow(
                Icons.Outlined.Devices,
                "Sync settings",
                "Keep the theme, chat and privacy settings the same in your other Hive apps, through " +
                    "${settingsAccount?.let { "$it's" } ?: "your"} Matrix account. App lock and other settings for this phone stay here.",
                prefs.syncSettings,
            ) { v -> prefsStore.update { it.copy(syncSettings = v) } }
            SettingsRow(Icons.Outlined.Notifications, "Notifications", "Push via Google, or a UnifiedPush app", onClick = onOpenNotifications)
            SettingsRow(
                Icons.Outlined.Security,
                "Security & encryption",
                "Verify this device, recovery key, key backup",
                onClick = onOpenSecurity,
            )
            if (honeycomb != null) {
                SettingsRow(
                    Icons.Outlined.Hub,
                    "Bridges",
                    "Connect WhatsApp, Signal, Messenger, Instagram and more",
                    onClick = onOpenBridges,
                )
            }
            SettingsRow(
                Icons.Outlined.Sync,
                "Sync",
                "${account.homeserver} · ${account.syncState?.name?.lowercase() ?: "starting"} · device ${session.account.deviceId}",
            )

            SectionHeader("Privacy")
            SwitchRow(
                Icons.Outlined.DoneAll,
                "Read receipts",
                "Let people see when you've read their messages. Off sends private receipts, which still sync your devices.",
                prefs.sendReadReceipts,
            ) { v -> prefsStore.update { it.copy(sendReadReceipts = v) } }
            SwitchRow(
                Icons.Outlined.Keyboard,
                "Typing indicators",
                "Let people see when you're typing",
                prefs.sendTypingNotifications,
            ) { v -> prefsStore.update { it.copy(sendTypingNotifications = v) } }
            SwitchRow(
                Icons.Outlined.Link,
                "Link previews",
                "Ask your homeserver for previews of links. The server fetches the page, not your phone.",
                prefs.showLinkPreviews,
            ) { v -> prefsStore.update { it.copy(showLinkPreviews = v) } }
            if (prefs.showLinkPreviews) {
                SwitchRow(
                    Icons.Outlined.Link,
                    "Link previews in encrypted chats",
                    "Your homeserver then sees the links in those chats, which it otherwise can't",
                    prefs.previewsInEncryptedChats,
                ) { v -> prefsStore.update { it.copy(previewsInEncryptedChats = v) } }
            }
            AppLockSettings(prefsStore)
            SwitchRow(
                Icons.Outlined.Screenshot,
                "Screen security",
                "Hide Nectar in recent apps and block screenshots",
                prefs.screenSecurity,
            ) { v -> prefsStore.update { it.copy(screenSecurity = v) } }
            SettingsRow(
                Icons.Outlined.Block,
                "Blocked people",
                if (ignored.isEmpty()) "Nobody" else "${ignored.size} blocked",
                onClick = { showBlocked = true },
            )

            SectionHeader("Chats")
            SwitchRow(
                Icons.Outlined.People,
                "Group linked contacts in the chat list",
                "One chat list row per person, with every network they're on",
                prefs.mergeContactsInChatList,
            ) { v -> prefsStore.update { it.copy(mergeContactsInChatList = v) } }
            SwitchRow(
                Icons.Outlined.EmojiEmotions,
                "Emoticons to emoji",
                "Turn :) :P :D ;) and friends into emoji as you type. Code and links are left alone.",
                prefs.autoEmoji,
            ) { v -> prefsStore.update { it.copy(autoEmoji = v) } }
            TranslationSettings(prefsStore, runner)
            SwarmSearchSetting(session.swarm)
            SettingsRow(Icons.Outlined.DarkMode, "Theme", prefs.theme.label, onClick = { pickingTheme = true })

            SectionHeader("About")
            val version = remember {
                runCatching { context.packageManager.getPackageInfo(context.packageName, 0).versionName }.getOrNull() ?: "?"
            }
            SettingsRow(Icons.Outlined.Info, "Version", "Nectar $version")
            SettingsRow(
                Icons.Outlined.Code,
                "Source code",
                "github.com/errordlien/nectar",
                onClick = {
                    runCatching {
                        context.startActivity(Intent(Intent.ACTION_VIEW, "https://github.com/errordlien/nectar".toUri()))
                    }
                },
            )
            SettingsRow(
                Icons.Outlined.Gavel,
                "Licence",
                "GNU AGPL-3.0. Built on matrix-rust-sdk; some patterns adapted from Element X (AGPL-3.0).",
            )

            HorizontalDivider(Modifier.padding(top = 8.dp))
            SettingsRow(
                Icons.AutoMirrored.Outlined.Logout,
                if (account.signingOut) "Signing out…" else "Sign out",
                tint = MaterialTheme.colorScheme.error,
                titleColor = MaterialTheme.colorScheme.error,
                onClick = if (account.signingOut) null else ({ confirmLogout = true }),
            )
            Spacer(Modifier.size(32.dp))
        }
    }
}

private val ThemeMode.label: String
    get() = when (this) {
        ThemeMode.System -> "Follow system"
        ThemeMode.Light -> "Light"
        ThemeMode.Dark -> "Dark"
    }

/** Only there for someone whose server has something from Swarm on it. */
@Composable
private fun SwarmSearchSetting(library: SwarmLibrary) {
    val swarm by library.state.collectAsStateWithLifecycle()
    LaunchedEffect(library) { library.refresh() }
    var unlocking by remember { mutableStateOf(false) }
    var confirmOff by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    when (swarm.access) {
        SwarmAccess.Open -> SettingsRow(Icons.Outlined.Search, "Search Swarm", "On: ${swarm.items.size} projects, docs and chats", onClick = { confirmOff = true })
        SwarmAccess.Locked -> SettingsRow(Icons.Outlined.Search, "Search Swarm", "Off. Needs your recovery key once.", onClick = { unlocking = true })
        SwarmAccess.Unknown, SwarmAccess.Nothing -> {}
    }
    if (unlocking) SwarmUnlockDialog(library) { unlocking = false }
    if (confirmOff) {
        AlertDialog(
            onDismissRequest = { confirmOff = false },
            title = { Text("Stop searching Swarm?") },
            text = { Text("Nectar removes its copies from this phone. Nothing changes in Swarm or on your server.") },
            confirmButton = { TextButton(onClick = { confirmOff = false; scope.launch { library.lock() } }) { Text("Stop") } },
            dismissButton = { TextButton(onClick = { confirmOff = false }) { Text("Cancel") } },
        )
    }
}

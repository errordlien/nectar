package app.nectar.ui.bridges

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.nectar.BridgesRequest
import app.nectar.core.matrix.MatrixSession
import app.nectar.core.matrix.honeycomb.BridgeLoginSession
import app.nectar.core.matrix.honeycomb.BridgeWhoami
import app.nectar.core.matrix.honeycomb.CookieCollector
import app.nectar.core.matrix.honeycomb.HoneycombBridge
import app.nectar.core.matrix.honeycomb.LoginFlow
import app.nectar.core.matrix.honeycomb.LoginState
import app.nectar.core.matrix.honeycomb.LoginStep
import app.nectar.ui.shared.Waiting
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch

/** A bridge and what its whoami said (or why it couldn't be read). */
private data class BridgeRow(val bridge: HoneycombBridge, val whoami: BridgeWhoami?, val error: String?)

/**
 * Settings > Bridges, on servers that run Honeycomb: every bridge the
 * server offers, the accounts connected to each, and logins without
 * leaving Nectar. Cookie logins (Messenger, Instagram, LinkedIn) open the
 * network's own sign-in page in [WebSignInActivity].
 *
 * [request] comes from a tapped bridge alert, and can name a bridge to start
 * signing in to right away. [onRequestTaken] says it's been dealt with.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BridgesScreen(session: MatrixSession, onBack: () -> Unit, request: BridgesRequest? = null, onRequestTaken: () -> Unit = {}) {
    val honeycomb = session.honeycomb
    val scope = rememberCoroutineScope()
    val profiles by session.profiles.view.collectAsState()
    val accountName = session.account.profile.collectAsState().value.name
    /** The accounts a bridge had when a login on it began, to spot the new one. */
    var before by remember { mutableStateOf<Pair<String, Set<String>>?>(null) }
    /** Just connected: which profiles should show it? */
    var assign by remember { mutableStateOf<Pair<String, String>?>(null) }
    var rows by remember { mutableStateOf<List<BridgeRow>?>(null) }
    var loadError by remember { mutableStateOf<String?>(null) }
    var reload by remember { mutableStateOf(0) }
    var login by remember { mutableStateOf<BridgeLoginSession?>(null) }
    var confirmLogout by remember { mutableStateOf<Pair<HoneycombBridge, String>?>(null) }

    fun connect(row: BridgeRow, flows: List<LoginFlow>) {
        before = row.bridge.id to row.whoami?.accounts.orEmpty().mapNotNullTo(HashSet()) { it.sourceKey }
        login = BridgeLoginSession(honeycomb, row.bridge, flows, scope) { _ ->
            login = null
            reload++
        }
    }

    // The screen may already be open, with what it knew before the alert.
    val currentRequest by rememberUpdatedState(request)
    LaunchedEffect(request) {
        val signInTo = request?.signInTo
        val open = login
        when {
            request == null -> {}
            open != null && (signInTo == null || open.bridge.id == signInTo) -> onRequestTaken()
            open != null -> open.cancel() // which loads the list again
            rows != null || loadError != null -> reload++
        }
    }
    LaunchedEffect(reload) {
        loadError = null
        try {
            val bridges = honeycomb.bridges()
            rows = coroutineScope {
                bridges.map { b ->
                    async {
                        runCatching { honeycomb.whoami(b.id) }
                            .fold({ BridgeRow(b, it, null) }, { BridgeRow(b, null, it.message ?: "Couldn't reach this bridge") })
                    }
                }.awaitAll()
            }
            before?.let { (bridge, had) ->
                before = null
                val row = rows?.firstOrNull { it.bridge.id == bridge }
                val new = row?.whoami?.accounts.orEmpty().firstOrNull { it.sourceKey != null && it.sourceKey !in had }
                if (new != null) {
                    if (session.profiles.view.value.set.profiles.size > 1) assign = new.sourceKey!! to "${row!!.bridge.title} ${new.name}"
                    scope.launch { session.profiles.refreshSources() }
                }
            }
            currentRequest?.signInTo?.let { wanted ->
                val row = rows?.firstOrNull { it.bridge.id == wanted }
                val accounts = row?.whoami?.accounts.orEmpty()
                // Some ways to log in only renew an account the bridge still has.
                val flows = row?.whoami?.flows.orEmpty().filter { accounts.isNotEmpty() || !it.reloginOnly }
                // An account that's fine again, or a bridge that can't be reached, is for the list to show.
                val signedOut = accounts.isEmpty() || accounts.any { it.state == LoginState.NeedsLogin }
                if (row != null && login == null && signedOut && flows.isNotEmpty()) connect(row, flows)
            }
            if (currentRequest != null) onRequestTaken()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            loadError = e.message ?: "Couldn't reach Honeycomb"
        }
    }

    val active = login
    if (active != null) {
        LoginPane(active)
        return
    }

    assign?.let { (source, label) ->
        val here = profiles.profile
        fun showIn(only: Set<String>) {
            assign = null
            scope.launch { runCatching { session.profiles.showOnlyIn(source, only) }.onFailure { loadError = "Couldn't save the profile: ${it.message}" } }
        }
        AlertDialog(
            onDismissRequest = { assign = null },
            title = { Text("Which profiles should show it?") },
            text = { Text("$label is connected. You can change this later under Profiles.") },
            confirmButton = { TextButton(onClick = { showIn(setOf(here.id)) }) { Text("Only ${here.name.ifBlank { accountName }}") } },
            dismissButton = { TextButton(onClick = { assign = null }) { Text("Every profile") } },
        )
    }

    confirmLogout?.let { (bridge, account) ->
        AlertDialog(
            onDismissRequest = { confirmLogout = null },
            title = { Text("Disconnect this account?") },
            text = { Text("${bridge.title} stops bridging this account. Its chats stay in Nectar but get no new messages until you connect again.") },
            confirmButton = {
                TextButton(onClick = {
                    confirmLogout = null
                    scope.launch {
                        runCatching { honeycomb.logout(bridge.id, account) }.onFailure { loadError = it.message }
                        reload++
                    }
                }) { Text("Disconnect") }
            },
            dismissButton = { TextButton(onClick = { confirmLogout = null }) { Text("Cancel") } },
        )
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Bridges") },
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") } },
                actions = { IconButton(onClick = { reload++ }) { Icon(Icons.Outlined.Refresh, "Refresh") } },
            )
        },
    ) { padding ->
        Column(
            Modifier.padding(padding).fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                "Connect your other chat apps to your server. Their chats then show up in Nectar next to everything else.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            loadError?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            val list = rows
            when {
                list == null && loadError == null -> CircularProgressIndicator(Modifier.align(Alignment.CenterHorizontally))
                list != null && list.isEmpty() -> Text("Your server has no bridges turned on yet. Ask whoever runs it to add some in Honeycomb.")
                else -> list?.forEach { row ->
                    BridgeCard(
                        row,
                        shownIn = { key ->
                            val set = profiles.set
                            if (set.profiles.size < 2) null else set.profilesFor(key).joinToString { it.name.ifBlank { accountName } }
                        },
                        onConnect = { flows -> connect(row, flows ?: row.whoami?.flows.orEmpty()) },
                        onLogout = { account -> confirmLogout = row.bridge to account },
                    )
                }
            }
        }
    }
}

@Composable
private fun BridgeCard(row: BridgeRow, shownIn: (sourceKey: String) -> String?, onConnect: (flows: List<LoginFlow>?) -> Unit, onLogout: (String) -> Unit) {
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(row.bridge.title, style = MaterialTheme.typography.titleMedium)
            row.bridge.loginHint?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
            row.error?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
            row.whoami?.accounts?.forEach { a ->
                HorizontalDivider()
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(a.name)
                        val tone = when (a.state) {
                            LoginState.Connected -> MaterialTheme.colorScheme.primary
                            LoginState.Connecting, LoginState.Unknown -> MaterialTheme.colorScheme.onSurfaceVariant
                            else -> MaterialTheme.colorScheme.error
                        }
                        Text(
                            a.state.label + if (a.reason.isNotBlank() && a.state != LoginState.Connected) " · ${a.reason}" else "",
                            color = tone,
                            style = MaterialTheme.typography.bodySmall,
                        )
                        a.sourceKey?.let(shownIn)?.let {
                            Text("Shown in $it", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                    if (a.state == LoginState.NeedsLogin) {
                        TextButton(onClick = { onConnect(row.whoami?.flows) }) { Text("Log in again") }
                    }
                    TextButton(onClick = { onLogout(a.id) }) { Text("Disconnect") }
                }
            }
            val flows = row.whoami?.flows.orEmpty().filter { !it.reloginOnly }
            if (flows.isNotEmpty()) {
                Button(onClick = { onConnect(flows) }) {
                    Text(if (row.whoami?.accounts.isNullOrEmpty()) "Connect" else "Connect another account")
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun LoginPane(login: BridgeLoginSession) {
    val state by login.state.collectAsState()
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Connect ${login.bridge.title}") },
                navigationIcon = { IconButton(onClick = login::cancel) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Cancel") } },
            )
        },
    ) { padding ->
        Column(
            Modifier.padding(padding).fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            val step = state.step
            if (step == null) {
                Text("How do you want to log in?", style = MaterialTheme.typography.titleMedium)
                for (f in login.flows) {
                    OutlinedButton(onClick = { login.start(f) }, enabled = !state.working, modifier = Modifier.fillMaxWidth()) {
                        Column(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
                            Text(f.name)
                            if (f.description.isNotBlank()) Text(f.description, style = MaterialTheme.typography.bodySmall)
                        }
                    }
                }
            } else {
                if (step.instructions.isNotBlank()) Text(step.instructions)
                when (step.type) {
                    LoginStep.TYPE_DISPLAY -> DisplayStep(step)
                    LoginStep.TYPE_USER_INPUT -> InputStep(step, login, state.working)
                    LoginStep.TYPE_COOKIES -> CookieStep(step, login, state.working)
                    else -> Text("This login needs a step Nectar can't do yet (${step.type}). Try another way to log in, or use Honeycomb's web page.")
                }
            }
            if (state.working) CircularProgressIndicator()
            state.error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        }
    }
}

@Composable
private fun ColumnScope.DisplayStep(step: LoginStep) {
    val d = step.display ?: return
    val clipboard = LocalClipboardManager.current
    when (d.type) {
        "qr" -> {
            val data = d.data ?: return
            val qr = remember(data) { qrBitmap(data) }
            Image(
                qr,
                "QR code",
                filterQuality = FilterQuality.None,
                modifier = Modifier.size(280.dp).background(Color.White).padding(12.dp).align(Alignment.CenterHorizontally),
            )
            Text(
                "Scan this with the app on another device. If the app is on this phone, go back and pick a pairing code instead, where there is one.",
                style = MaterialTheme.typography.bodySmall,
            )
        }
        "code" -> {
            val code = d.data ?: return
            Text(code, fontFamily = FontFamily.Monospace, fontSize = 32.sp, modifier = Modifier.align(Alignment.CenterHorizontally))
            TextButton(onClick = { clipboard.setText(AnnotatedString(code)) }) { Text("Copy code") }
        }
        "emoji" -> Text(d.data.orEmpty(), fontSize = 40.sp)
        else -> {}
    }
    Row(verticalAlignment = Alignment.CenterVertically) {
        CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
        Spacer(Modifier.size(8.dp))
        Text("Waiting…", style = MaterialTheme.typography.bodySmall)
    }
}

@Composable
private fun InputStep(step: LoginStep, login: BridgeLoginSession, working: Boolean) {
    val values = remember(step.stepId) { mutableStateMapOf<String, String>().apply { step.inputFields.forEach { put(it.id, it.defaultValue) } } }
    for (f in step.inputFields) {
        if (f.options.isNotEmpty()) {
            Text(f.name, style = MaterialTheme.typography.labelLarge)
            for ((value, label) in f.options) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    androidx.compose.material3.RadioButton(selected = values[f.id] == value, onClick = { values[f.id] = value })
                    Text(label)
                }
            }
        } else {
            OutlinedTextField(
                value = values[f.id].orEmpty(),
                onValueChange = { values[f.id] = it },
                label = { Text(f.name) },
                placeholder = { Text(f.placeholder.ifBlank { if (f.type == "phone_number") "+61 4xx xxx xxx" else "" }) },
                supportingText = f.description.takeIf { it.isNotBlank() }?.let { { Text(it) } },
                visualTransformation = if (f.type == "password") PasswordVisualTransformation() else androidx.compose.ui.text.input.VisualTransformation.None,
                keyboardOptions = KeyboardOptions(
                    keyboardType = when (f.type) {
                        "phone_number" -> KeyboardType.Phone
                        "email" -> KeyboardType.Email
                        "2fa_code" -> KeyboardType.Number
                        "password" -> KeyboardType.Password
                        else -> KeyboardType.Text
                    },
                ),
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
    val ready = step.inputFields.all { it.optional || !values[it.id].isNullOrBlank() }
    Button(onClick = { login.submit(values.toMap()) }, enabled = ready && !working) { Text("Continue") }
}

@Composable
private fun CookieStep(step: LoginStep, login: BridgeLoginSession, working: Boolean) {
    val ck = step.cookies ?: return
    var pasting by remember(step.stepId) { mutableStateOf(false) }
    var pasted by remember(step.stepId) { mutableStateOf("") }
    val launcher = rememberLauncherForActivityResult(WebSignInActivity.Contract()) { values ->
        if (values != null) login.submit(values)
    }
    Text("Sign in on ${hostOf(ck.url)} as usual. Nectar picks up the login and hands it to your server, then closes the page.")
    Button(
        onClick = { launcher.launch(WebSignInActivity.Contract.Input("Sign in to ${login.bridge.title}", ck.url, ck.userAgent, ck.fields)) },
        enabled = !working,
    ) { Text("Open sign-in page") }
    TextButton(onClick = { pasting = !pasting }) { Text(if (pasting) "Hide" else "Paste cookies from a computer instead") }
    if (pasting) {
        OutlinedTextField(
            value = pasted,
            onValueChange = { pasted = it },
            label = { Text("cURL command or Cookie header") },
            minLines = 3,
            modifier = Modifier.fillMaxWidth(),
        )
        val collector = remember(pasted) { CookieCollector.fromPasted(ck.fields, pasted) }
        if (pasted.isNotBlank() && !collector.complete) {
            Text("Still missing: ${collector.missing().joinToString { it.id }}", color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
        }
        Button(onClick = { login.submit(collector.values()) }, enabled = collector.complete && !working) { Text("Log in") }
    }
    Spacer(Modifier.height(4.dp))
}

private fun hostOf(url: String) = runCatching { java.net.URI(url).host }.getOrNull() ?: url

private fun qrBitmap(data: String): ImageBitmap {
    val m = QRCodeWriter().encode(data, BarcodeFormat.QR_CODE, 0, 0, mapOf(EncodeHintType.MARGIN to 0))
    val bmp = android.graphics.Bitmap.createBitmap(m.width, m.height, android.graphics.Bitmap.Config.ARGB_8888)
    for (x in 0 until m.width) for (y in 0 until m.height) {
        bmp.setPixel(x, y, if (m.get(x, y)) android.graphics.Color.BLACK else android.graphics.Color.WHITE)
    }
    return bmp.asImageBitmap()
}

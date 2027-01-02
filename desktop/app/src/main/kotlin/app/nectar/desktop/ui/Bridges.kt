package app.nectar.desktop.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.nectar.core.matrix.MatrixSession
import app.nectar.core.matrix.honeycomb.BridgeLoginSession
import app.nectar.core.matrix.honeycomb.BridgeWhoami
import app.nectar.core.matrix.honeycomb.CookieCollector
import app.nectar.core.matrix.honeycomb.HoneycombBridge
import app.nectar.core.matrix.honeycomb.LoginState
import app.nectar.core.matrix.honeycomb.LoginStep
import app.nectar.ui.shared.Waiting
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import java.awt.Desktop
import java.net.URI
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch

private data class BridgeRow(val bridge: HoneycombBridge, val whoami: BridgeWhoami?, val error: String?)

/**
 * Bridge logins through Honeycomb, like Android's Settings > Bridges. Cookie
 * logins open the network's page in the browser; the person then pastes a
 * "Copy as cURL" of a request from it (Windows has no web view Nectar can
 * read cookies from).
 */
@Composable
fun BridgesDialog(session: MatrixSession, onDismiss: () -> Unit) {
    val honeycomb = session.honeycomb
    val profiles by session.profiles.view.collectAsState()
    val accountName = session.account.profile.collectAsState().value.name
    /** The accounts a bridge had when a login on it began, to spot the new one. */
    var before by remember { mutableStateOf<Pair<String, Set<String>>?>(null) }
    /** Just connected: which profiles should show it? */
    var assign by remember { mutableStateOf<Pair<String, String>?>(null) }
    val scope = rememberCoroutineScope()
    var rows by remember { mutableStateOf<List<BridgeRow>?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var reload by remember { mutableStateOf(0) }
    var login by remember { mutableStateOf<BridgeLoginSession?>(null) }
    var cleaningUp by remember { mutableStateOf(false) }
    if (cleaningUp) {
        LeftoversDialog(session.leftovers, session.media, onDismiss = { cleaningUp = false })
        return
    }

    LaunchedEffect(reload) {
        error = null
        runCatching {
            val bridges = honeycomb.bridges()
            coroutineScope {
                bridges.map { b ->
                    async {
                        runCatching { honeycomb.whoami(b.id) }
                            .fold({ BridgeRow(b, it, null) }, { BridgeRow(b, null, it.message ?: "Couldn't reach this bridge") })
                    }
                }.awaitAll()
            }
        }.onSuccess { list ->
            rows = list
            before?.let { (bridge, had) ->
                before = null
                val row = list.firstOrNull { it.bridge.id == bridge }
                val new = row?.whoami?.accounts.orEmpty().firstOrNull { it.sourceKey != null && it.sourceKey !in had }
                if (new != null) {
                    if (session.profiles.view.value.set.profiles.size > 1) assign = new.sourceKey!! to "${row!!.bridge.title} ${new.name}"
                    scope.launch { session.profiles.refreshSources() }
                }
            }
        }.onFailure { error = it.message ?: "Couldn't reach Honeycomb" }
    }

    assign?.let { (source, label) ->
        val here = profiles.profile
        AlertDialog(
            onDismissRequest = { assign = null },
            title = { Text("Which profiles should show it?") },
            text = { Text("$label is connected. You can change this later under Profiles.") },
            confirmButton = {
                TextButton(onClick = {
                    assign = null
                    scope.launch {
                        runCatching { session.profiles.showOnlyIn(source, setOf(here.id)) }.onFailure { error = "Couldn't save the profile: ${it.message}" }
                    }
                }) { Text("Only ${here.name.ifBlank { accountName }}") }
            },
            dismissButton = { TextButton(onClick = { assign = null }) { Text("Every profile") } },
        )
        return
    }

    val active = login
    AlertDialog(
        onDismissRequest = { active?.cancel(); onDismiss() },
        title = { Text(if (active == null) "Bridges" else "Connect ${active.bridge.title}") },
        text = {
            Column(
                Modifier.widthIn(min = 420.dp, max = 560.dp).heightIn(max = 560.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                if (active != null) {
                    LoginPane(active)
                } else {
                    Text("Connect your other chat apps to your server. Their chats then show up in Nectar next to everything else.")
                    error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                    val list = rows
                    if (list == null && error == null) CircularProgressIndicator()
                    if (list != null && list.isEmpty()) Text("Your server has no bridges turned on yet.")
                    list?.forEach { row ->
                        HorizontalDivider()
                        Text(row.bridge.title, style = MaterialTheme.typography.titleMedium)
                        row.bridge.loginHint?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
                        row.error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                        row.whoami?.accounts?.forEach { a ->
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Column(Modifier.weight(1f)) {
                                    Text(a.name)
                                    Text(
                                        a.state.label + if (a.reason.isNotBlank() && a.state != LoginState.Connected) " · ${a.reason}" else "",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = if (a.state == LoginState.Connected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error,
                                    )
                                }
                                TextButton(onClick = {
                                    scope.launch {
                                        runCatching { honeycomb.logout(row.bridge.id, a.id) }.onFailure { error = it.message }
                                        reload++
                                    }
                                }) { Text("Disconnect") }
                            }
                        }
                        val flows = row.whoami?.flows.orEmpty()
                        if (flows.isNotEmpty()) {
                            Button(onClick = {
                                before = row.bridge.id to row.whoami?.accounts.orEmpty().mapNotNullTo(HashSet()) { it.sourceKey }
                                login = BridgeLoginSession(honeycomb, row.bridge, flows, scope) { _ ->
                                    login = null
                                    reload++
                                }
                            }) { Text(if (row.whoami?.accounts.isNullOrEmpty()) "Connect" else "Connect another account") }
                        }
                    }
                    if (!list.isNullOrEmpty()) {
                        HorizontalDivider()
                        Text("Old chats", style = MaterialTheme.typography.titleMedium)
                        Text(
                            "An account you've disconnected, or connected again as a new one, leaves its old chats behind.",
                            style = MaterialTheme.typography.bodySmall,
                        )
                        OutlinedButton(onClick = { cleaningUp = true }) { Text("Find old chats") }
                    }
                }
            }
        },
        confirmButton = {
            if (active != null) TextButton(onClick = { active.cancel() }) { Text("Back") }
            else TextButton(onClick = onDismiss) { Text("Close") }
        },
        dismissButton = { if (active == null) TextButton(onClick = { reload++ }) { Text("Refresh") } },
    )
}

@Composable
private fun LoginPane(login: BridgeLoginSession) {
    val state by login.state.collectAsState()
    val step = state.step
    if (step == null) {
        Text("How do you want to log in?")
        for (f in login.flows.filter { !it.reloginOnly }) {
            OutlinedButton(onClick = { login.start(f) }, enabled = !state.working, modifier = Modifier.fillMaxWidth()) {
                Column(Modifier.fillMaxWidth()) {
                    Text(f.name)
                    if (f.description.isNotBlank()) Text(f.description, style = MaterialTheme.typography.bodySmall)
                }
            }
        }
    } else {
        if (step.instructions.isNotBlank()) Text(step.instructions)
        when (step.type) {
            LoginStep.TYPE_DISPLAY -> Display(step)
            LoginStep.TYPE_USER_INPUT -> Inputs(step, login, state.working)
            LoginStep.TYPE_COOKIES -> Cookies(step, login, state.working)
            else -> Text("This login needs a step Nectar can't do yet (${step.type}). Try another way to log in.")
        }
    }
    if (state.working) CircularProgressIndicator()
    state.error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
}

@Composable
private fun Display(step: LoginStep) {
    val d = step.display ?: return
    val clipboard = LocalClipboardManager.current
    when (d.type) {
        "qr" -> d.data?.let { data ->
            val matrix = remember(data) { QRCodeWriter().encode(data, BarcodeFormat.QR_CODE, 0, 0, mapOf(EncodeHintType.MARGIN to 0)) }
            Canvas(Modifier.size(260.dp).background(Color.White).padding(12.dp)) {
                val cell = size.width / matrix.width
                for (x in 0 until matrix.width) for (y in 0 until matrix.height) {
                    if (matrix.get(x, y)) drawRect(Color.Black, Offset(x * cell, y * cell), Size(cell + 0.5f, cell + 0.5f))
                }
            }
            Text("Scan this with the app on your phone.", style = MaterialTheme.typography.bodySmall)
        }
        "code" -> d.data?.let { code ->
            Text(code, fontFamily = FontFamily.Monospace, fontSize = 30.sp)
            TextButton(onClick = { clipboard.setText(AnnotatedString(code)) }) { Text("Copy code") }
        }
        "emoji" -> Text(d.data.orEmpty(), fontSize = 36.sp)
        else -> {}
    }
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
        Text("Waiting…", style = MaterialTheme.typography.bodySmall)
    }
}

@Composable
private fun Inputs(step: LoginStep, login: BridgeLoginSession, working: Boolean) {
    val values = remember(step.stepId) { mutableStateMapOf<String, String>().apply { step.inputFields.forEach { put(it.id, it.defaultValue) } } }
    for (f in step.inputFields) {
        if (f.options.isNotEmpty()) {
            Text(f.name)
            for ((value, label) in f.options) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    RadioButton(selected = values[f.id] == value, onClick = { values[f.id] = value })
                    Text(label)
                }
            }
        } else {
            OutlinedTextField(
                value = values[f.id].orEmpty(),
                onValueChange = { values[f.id] = it },
                label = { Text(f.name) },
                placeholder = { Text(f.placeholder.ifBlank { if (f.type == "phone_number") "+61 4xx xxx xxx" else "" }) },
                visualTransformation = if (f.type == "password") PasswordVisualTransformation() else VisualTransformation.None,
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
    val ready = step.inputFields.all { it.optional || !values[it.id].isNullOrBlank() }
    Button(onClick = { login.submit(values.toMap()) }, enabled = ready && !working) { Text("Continue") }
}

@Composable
private fun Cookies(step: LoginStep, login: BridgeLoginSession, working: Boolean) {
    val ck = step.cookies ?: return
    var pasted by remember(step.stepId) { mutableStateOf("") }
    val collector = remember(pasted) { CookieCollector.fromPasted(ck.fields, pasted) }
    Text(
        "1. Open the sign-in page and log in.\n" +
            "2. Press F12, open the Network tab, reload, right-click any request to the site and choose Copy > Copy as cURL (bash).\n" +
            "3. Paste it here.",
    )
    OutlinedButton(onClick = { runCatching { Desktop.getDesktop().browse(URI(ck.url)) } }) { Text("Open sign-in page") }
    OutlinedTextField(
        value = pasted,
        onValueChange = { pasted = it },
        label = { Text("cURL command or Cookie header") },
        minLines = 3,
        modifier = Modifier.fillMaxWidth(),
    )
    if (pasted.isNotBlank() && !collector.complete) {
        Text("Still missing: ${collector.missing().joinToString { it.id }}", color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
    }
    Button(onClick = { login.submit(collector.values()) }, enabled = collector.complete && !working) { Text("Log in") }
}

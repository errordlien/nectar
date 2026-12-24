package app.nectar.desktop.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.Image
import app.nectar.core.matrix.AppState
import app.nectar.core.matrix.LoginStep
import app.nectar.core.matrix.SessionController

@Composable
fun LoginScreen(
    state: AppState.LoggedOut,
    controller: SessionController,
    title: String = "Sign in to Nectar",
    /** Back to the accounts already signed in; null when there are none. */
    onLeave: (() -> Unit)? = null,
) {
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Surface(
            tonalElevation = 2.dp,
            shape = MaterialTheme.shapes.extraLarge,
            modifier = Modifier.width(440.dp).padding(24.dp),
        ) {
            Column(
                Modifier.padding(32.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Image(painterResource("nectar.png"), contentDescription = null, modifier = Modifier.size(40.dp))
                    Spacer(Modifier.width(12.dp))
                    Text(title, style = MaterialTheme.typography.headlineSmall)
                }
                when (val step = state.step) {
                    LoginStep.ChooseServer -> ServerStep(state.busy, controller)
                    is LoginStep.ChooseMethod -> MethodStep(step, state.busy, controller)
                    is LoginStep.AwaitingBrowser -> BrowserStep(step, state.busy, controller)
                }
                state.error?.let {
                    Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium)
                }
                if (onLeave != null) TextButton(onClick = onLeave) { Text("Go back without signing in") }
            }
        }
    }
}

@Composable
private fun ServerStep(busy: Boolean, controller: SessionController) {
    var server by rememberSaveable { mutableStateOf("") }
    Text("Your homeserver, or your full Matrix ID.", style = MaterialTheme.typography.bodyMedium)
    OutlinedTextField(
        value = server,
        onValueChange = { server = it },
        label = { Text("Homeserver") },
        placeholder = { Text("example.org") },
        singleLine = true,
        enabled = !busy,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Go),
        keyboardActions = KeyboardActions(onGo = { controller.discover(server) }),
        modifier = Modifier.fillMaxWidth(),
    )
    BusyButton("Continue", busy) { controller.discover(server) }
}

@Composable
private fun MethodStep(step: LoginStep.ChooseMethod, busy: Boolean, controller: SessionController) {
    Text(step.homeserver, style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
    if (step.oauth) {
        Text("Your server signs you in on its own web page.", style = MaterialTheme.typography.bodyMedium)
        BusyButton("Continue in browser", busy) { controller.startOauth() }
    }
    if (step.sso) {
        if (step.identityProviders.isEmpty()) {
            BusyButton("Continue with single sign-on", busy) { controller.startSso(null) }
        } else {
            step.identityProviders.forEach { idp ->
                OutlinedButton(onClick = { controller.startSso(idp.id) }, enabled = !busy, modifier = Modifier.fillMaxWidth()) {
                    Text("Continue with ${idp.name}")
                }
            }
        }
    }
    if (step.password) {
        if (step.oauth || step.sso) HorizontalDivider()
        var username by rememberSaveable { mutableStateOf("") }
        var password by rememberSaveable { mutableStateOf("") }
        OutlinedTextField(
            value = username,
            onValueChange = { username = it },
            label = { Text("Username") },
            singleLine = true,
            enabled = !busy,
            modifier = Modifier.fillMaxWidth(),
        )
        OutlinedTextField(
            value = password,
            onValueChange = { password = it },
            label = { Text("Password") },
            singleLine = true,
            enabled = !busy,
            visualTransformation = PasswordVisualTransformation(),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, imeAction = ImeAction.Go),
            keyboardActions = KeyboardActions(onGo = { controller.loginWithPassword(username, password) }),
            modifier = Modifier.fillMaxWidth(),
        )
        BusyButton("Sign in", busy) { controller.loginWithPassword(username, password) }
    }
    TextButton(onClick = controller::changeServer, enabled = !busy) { Text("Use a different server") }
}

@Composable
private fun BrowserStep(step: LoginStep.AwaitingBrowser, busy: Boolean, controller: SessionController) {
    Text(step.homeserver, style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
    Row(verticalAlignment = Alignment.CenterVertically) {
        CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
        Spacer(Modifier.width(12.dp))
        Text("Finish signing in in your browser. Nectar picks it up automatically.")
    }
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedButton(onClick = controller::reopenBrowser, enabled = !busy) { Text("Open browser again") }
        TextButton(onClick = controller::cancelOauth, enabled = !busy) { Text("Cancel") }
    }
}

@Composable
private fun BusyButton(label: String, busy: Boolean, onClick: () -> Unit) {
    Button(onClick = onClick, enabled = !busy, modifier = Modifier.fillMaxWidth().height(44.dp)) {
        if (busy) CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp) else Text(label)
    }
}

@Composable
fun MissingSdkScreen() {
    Box(Modifier.fillMaxSize().padding(32.dp), contentAlignment = Alignment.Center) {
        Text(
            "Nectar couldn't find matrix_sdk_ffi.dll. Reinstall Nectar, or when running from source " +
                "put the library in desktop/app/resources/windows-x64 or point NECTAR_SDK_LIB_DIR at it.",
            style = MaterialTheme.typography.bodyLarge,
        )
    }
}

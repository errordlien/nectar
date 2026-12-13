package app.nectar.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedSecureTextField
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.nectar.AppState
import app.nectar.SessionController

@Composable
fun NectarApp(controller: SessionController) {
    val state by controller.state.collectAsStateWithLifecycle()
    Surface(Modifier.fillMaxSize()) {
        Box(
            Modifier
                .safeDrawingPadding()
                .imePadding()
                .padding(24.dp),
        ) {
            when (val s = state) {
                AppState.Loading -> CircularProgressIndicator(Modifier.align(Alignment.Center))
                is AppState.LoggedOut -> LoginScreen(s, onLogin = controller::login)
                is AppState.LoggedIn -> SignedInScreen(s, onLogout = controller::logout)
            }
        }
    }
}

@Composable
fun LoginScreen(
    state: AppState.LoggedOut,
    onLogin: (server: String, username: String, password: String) -> Unit,
) {
    var server by rememberSaveable { mutableStateOf("") }
    var username by rememberSaveable { mutableStateOf("") }
    // Deliberately not saveable: keeps the password out of the saved-state Bundle.
    val password = remember { TextFieldState() }

    Column(
        Modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text("Nectar", style = MaterialTheme.typography.displaySmall)
        Text(
            "Sign in to your Matrix homeserver.",
            style = MaterialTheme.typography.bodyLarge,
        )
        OutlinedTextField(
            value = server,
            onValueChange = { server = it },
            label = { Text("Homeserver (e.g. matrix.example.com)") },
            singleLine = true,
            enabled = !state.busy,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Next),
            modifier = Modifier.fillMaxWidth(),
        )
        OutlinedTextField(
            value = username,
            onValueChange = { username = it },
            label = { Text("Username") },
            singleLine = true,
            enabled = !state.busy,
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Next),
            modifier = Modifier.fillMaxWidth(),
        )
        OutlinedSecureTextField(
            state = password,
            label = { Text("Password") },
            enabled = !state.busy,
            modifier = Modifier.fillMaxWidth(),
        )
        state.error?.let {
            Text(it, color = MaterialTheme.colorScheme.error)
        }
        Button(
            onClick = { onLogin(server, username, password.text.toString()) },
            enabled = !state.busy,
            modifier = Modifier.fillMaxWidth(),
        ) {
            if (state.busy) CircularProgressIndicator(Modifier.padding(2.dp)) else Text("Sign in")
        }
    }
}

@Composable
fun SignedInScreen(state: AppState.LoggedIn, onLogout: () -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text("Signed in", style = MaterialTheme.typography.headlineMedium)
        Text(state.userId, style = MaterialTheme.typography.titleMedium)
        Text(state.homeserver, style = MaterialTheme.typography.bodyMedium)
        Text("Sync: ${state.syncState?.name?.lowercase() ?: "starting"}")
        OutlinedButton(onClick = onLogout, enabled = !state.signingOut) {
            Text(if (state.signingOut) "Signing out…" else "Sign out")
        }
    }
}

@Preview(showBackground = true)
@Composable
private fun LoginPreview() {
    NectarTheme { LoginScreen(AppState.LoggedOut(), onLogin = { _, _, _ -> }) }
}

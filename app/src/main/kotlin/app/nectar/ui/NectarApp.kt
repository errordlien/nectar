package app.nectar.ui

import androidx.activity.compose.BackHandler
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
import androidx.compose.foundation.text.KeyboardActions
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
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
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
import app.nectar.core.matrix.AppState
import app.nectar.core.matrix.LoginStep
import app.nectar.core.matrix.SessionController
import app.nectar.core.matrix.MatrixSession
import app.nectar.core.matrix.accounts.Accounts
import app.nectar.core.matrix.profiles.ProfileSwitcher
import app.nectar.ui.components.cutoutPadding
import app.nectar.ui.components.readableWidth
import app.nectar.ui.security.SecurityGate

@Composable
fun NectarApp(accounts: Accounts, profiles: ProfileSwitcher) {
    val slot by accounts.current.collectAsStateWithLifecycle()
    // Nothing on screen may carry over from one account to another.
    key(slot.id) { AccountContent(slot.controller, adding = if (accounts.canCancelAdd()) profiles else null, slot.id) }
}

@Composable
private fun AccountContent(controller: SessionController, adding: ProfileSwitcher?, slotId: String) {
    val state by controller.state.collectAsStateWithLifecycle()
    val session by controller.session.collectAsStateWithLifecycle()
    Surface(Modifier.fillMaxSize()) {
        Box(Modifier.fillMaxSize().cutoutPadding()) { AppContent(controller, state, session, adding, slotId) }
    }
}

@Composable
private fun AppContent(
    controller: SessionController,
    state: AppState,
    session: MatrixSession?,
    /** Set while others are signed in, so there's a way back from the sign-in screen. */
    adding: ProfileSwitcher?,
    slotId: String,
) {
    (state as? AppState.LoggedIn)?.let {
        // Signed-in screens use Scaffold, which handles insets itself.
        val signedIn = @Composable {
            val profile = session?.profiles?.view?.collectAsStateWithLifecycle()?.value?.profile
            // Nor from one profile to another.
            key(profile?.id) {
                SignedInRoot(
                    it,
                    session,
                    onLogout = { force -> controller.logout(force) },
                    onDismissLogoutWarning = controller::dismissLogoutWarning,
                )
            }
        }
        // Verification / recovery prompts (encrypted messages can't decrypt without them).
        val active = session
        if (active != null) SecurityGate(active) { signedIn() } else signedIn()
        return
    }
    Box(
        Modifier
            .fillMaxSize()
            .safeDrawingPadding()
            .imePadding()
            .padding(24.dp),
    ) {
        when (val s = state) {
            AppState.Loading -> CircularProgressIndicator(Modifier.align(Alignment.Center))
            is AppState.LoggedOut -> LoginScreen(
                state = s,
                title = adding?.pendingName(slotId)?.let { "Sign in for $it" } ?: "Nectar",
                onLeave = adding?.let { it::cancelAdd },
                onDiscover = controller::discover,
                onChangeServer = controller::changeServer,
                onPasswordLogin = controller::loginWithPassword,
                onOauthLogin = controller::startOauth,
                onSsoLogin = controller::startSso,
                onReopenBrowser = controller::reopenBrowser,
                onCancelOauth = controller::cancelOauth,
            )
            is AppState.LoggedIn -> Unit
        }
    }
}

@Composable
fun LoginScreen(
    state: AppState.LoggedOut,
    title: String = "Nectar",
    /** Back to the accounts already signed in; null when there are none. */
    onLeave: (() -> Unit)? = null,
    onDiscover: (server: String) -> Unit,
    onChangeServer: () -> Unit,
    onPasswordLogin: (username: String, password: String) -> Unit,
    onOauthLogin: () -> Unit,
    onSsoLogin: (idpId: String?) -> Unit,
    onReopenBrowser: () -> Unit,
    onCancelOauth: () -> Unit,
) {
    BackHandler(enabled = onLeave != null) { onLeave?.invoke() }
    Column(
        Modifier
            .readableWidth(480.dp)
            .verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(title, style = MaterialTheme.typography.displaySmall)
        when (val step = state.step) {
            LoginStep.ChooseServer -> ServerStep(state.busy, onDiscover)
            is LoginStep.ChooseMethod -> MethodStep(step, state.busy, onChangeServer, onPasswordLogin, onOauthLogin, onSsoLogin)
            is LoginStep.AwaitingBrowser -> BrowserStep(step, state.busy, onReopenBrowser, onCancelOauth)
        }
        state.error?.let {
            Text(it, color = MaterialTheme.colorScheme.error)
        }
        if (onLeave != null) TextButton(onClick = onLeave) { Text("Go back without signing in") }
    }
}

@Composable
private fun ServerStep(busy: Boolean, onDiscover: (String) -> Unit) {
    var server by rememberSaveable { mutableStateOf("") }
    Text("Which Matrix server is your account on?", style = MaterialTheme.typography.bodyLarge)
    OutlinedTextField(
        value = server,
        onValueChange = { server = it },
        label = { Text("Server or domain (e.g. example.com)") },
        supportingText = { Text("Your domain is enough: Nectar finds the homeserver from it.") },
        singleLine = true,
        enabled = !busy,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Go),
        keyboardActions = KeyboardActions(onGo = { onDiscover(server) }),
        modifier = Modifier.fillMaxWidth(),
    )
    BusyButton("Continue", busy) { onDiscover(server) }
}

@Composable
private fun MethodStep(
    step: LoginStep.ChooseMethod,
    busy: Boolean,
    onChangeServer: () -> Unit,
    onPasswordLogin: (String, String) -> Unit,
    onOauthLogin: () -> Unit,
    onSsoLogin: (String?) -> Unit,
) {
    Text("Sign in to ${step.homeserver}", style = MaterialTheme.typography.bodyLarge)
    if (step.oauth) {
        // OAuth (MAS) first when offered: it's where Matrix is heading, and it
        // supports SSO, passkeys and 2FA that password login can't.
        BusyButton("Continue in browser", busy, onOauthLogin)
    }
    if (step.sso) {
        // Legacy Matrix SSO (Synapse oidc_providers, SAML, CAS): one button per
        // provider, or one generic button when the server doesn't list them.
        if (step.identityProviders.isEmpty()) {
            BusyButton("Continue with single sign-on", busy) { onSsoLogin(null) }
        } else {
            for (idp in step.identityProviders) {
                BusyButton("Continue with ${idp.name}", busy) { onSsoLogin(idp.id) }
            }
        }
    }
    if ((step.oauth || step.sso) && step.password) {
        Text("or use a password", style = MaterialTheme.typography.labelLarge)
    }
    if (step.password) {
        var username by rememberSaveable { mutableStateOf("") }
        // Deliberately not saveable: keeps the password out of the saved-state Bundle.
        val password = remember { TextFieldState() }
        OutlinedTextField(
            value = username,
            onValueChange = { username = it },
            label = { Text("Username") },
            singleLine = true,
            enabled = !busy,
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Next),
            modifier = Modifier.fillMaxWidth(),
        )
        OutlinedSecureTextField(
            state = password,
            label = { Text("Password") },
            enabled = !busy,
            modifier = Modifier.fillMaxWidth(),
        )
        if (step.oauth || step.sso) {
            OutlinedButton(
                onClick = { onPasswordLogin(username, password.text.toString()) },
                enabled = !busy,
                modifier = Modifier.fillMaxWidth(),
            ) { Text("Sign in with password") }
        } else {
            BusyButton("Sign in", busy) { onPasswordLogin(username, password.text.toString()) }
        }
    }
    TextButton(onClick = onChangeServer, enabled = !busy) { Text("Use a different server") }
}

@Composable
private fun BrowserStep(
    step: LoginStep.AwaitingBrowser,
    busy: Boolean,
    onOpenAgain: () -> Unit,
    onCancel: () -> Unit,
) {
    Text(
        "Finish signing in to ${step.homeserver} in your browser. You'll come back here automatically.",
        style = MaterialTheme.typography.bodyLarge,
    )
    if (busy) CircularProgressIndicator()
    OutlinedButton(onClick = onOpenAgain, enabled = !busy, modifier = Modifier.fillMaxWidth()) {
        Text("Open browser again")
    }
    TextButton(onClick = onCancel, enabled = !busy) { Text("Cancel") }
}

@Composable
private fun BusyButton(label: String, busy: Boolean, onClick: () -> Unit) {
    Button(onClick = onClick, enabled = !busy, modifier = Modifier.fillMaxWidth()) {
        if (busy) CircularProgressIndicator(Modifier.padding(2.dp)) else Text(label)
    }
}

@Preview(showBackground = true)
@Composable
private fun LoginPreview() {
    NectarTheme {
        LoginScreen(
            AppState.LoggedOut(step = LoginStep.ChooseMethod("https://matrix.example.org", password = true, oauth = true)),
            onDiscover = {},
            onChangeServer = {},
            onPasswordLogin = { _, _ -> },
            onOauthLogin = {},
            onSsoLogin = {},
            onReopenBrowser = {},
            onCancelOauth = {},
        )
    }
}

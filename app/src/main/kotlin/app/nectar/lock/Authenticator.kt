package app.nectar.lock

import android.app.Activity
import android.app.KeyguardManager
import android.content.Context
import android.content.Intent
import android.hardware.biometrics.BiometricManager.Authenticators.BIOMETRIC_WEAK
import android.hardware.biometrics.BiometricManager.Authenticators.DEVICE_CREDENTIAL
import android.hardware.biometrics.BiometricPrompt
import android.os.Build
import android.os.CancellationSignal
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.RequiresApi
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.platform.LocalContext

/** The phone has a PIN, pattern or password, which the app lock relies on. */
fun hasScreenLock(context: Context): Boolean = context.getSystemService(KeyguardManager::class.java).isDeviceSecure

/**
 * Asks for the phone's own fingerprint, face, PIN, pattern or password.
 * Nectar never sees any of them, and has no PIN of its own to forget.
 */
class Authenticator internal constructor(
    private val context: Context,
    private val openCredentialScreen: (Intent) -> Unit,
    private val onSuccess: () -> Unit,
) {
    private var prompt: CancellationSignal? = null

    /** A prompt is up and hasn't been answered. */
    val isAsking: Boolean get() = prompt != null

    /** False if the phone has no screen lock to ask for. */
    fun ask(title: String): Boolean {
        if (!hasScreenLock(context)) return false
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            showPrompt(title)
        } else {
            // Before Android 11 this is the only prompt that takes both. It offers the fingerprint too.
            @Suppress("DEPRECATION")
            val intent = context.getSystemService(KeyguardManager::class.java).createConfirmDeviceCredentialIntent(title, null)
                ?: return false
            openCredentialScreen(intent)
        }
        return true
    }

    fun cancel() {
        prompt?.cancel()
        prompt = null
    }

    @RequiresApi(Build.VERSION_CODES.R)
    private fun showPrompt(title: String) {
        cancel()
        val signal = CancellationSignal()
        prompt = signal
        BiometricPrompt.Builder(context)
            .setTitle(title)
            .setAllowedAuthenticators(BIOMETRIC_WEAK or DEVICE_CREDENTIAL)
            .setConfirmationRequired(false)
            .build()
            .authenticate(
                signal,
                context.mainExecutor,
                object : BiometricPrompt.AuthenticationCallback() {
                    override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                        if (prompt !== signal) return
                        prompt = null
                        onSuccess()
                    }

                    // Cancelled, or too many tries. The prompt has already said why.
                    override fun onAuthenticationError(errorCode: Int, errString: CharSequence) {
                        if (prompt === signal) prompt = null
                    }
                },
            )
    }
}

@Composable
fun rememberAuthenticator(onSuccess: () -> Unit): Authenticator {
    val context = LocalContext.current
    val succeeded by rememberUpdatedState(onSuccess)
    val credentialScreen = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        if (it.resultCode == Activity.RESULT_OK) succeeded()
    }
    val authenticator = remember(context) { Authenticator(context, { credentialScreen.launch(it) }, { succeeded() }) }
    DisposableEffect(authenticator) { onDispose { authenticator.cancel() } }
    return authenticator
}

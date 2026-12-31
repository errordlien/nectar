package app.nectar.core.matrix.security

import app.nectar.core.matrix.push.PhoneWaker
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.matrix.rustcomponents.sdk.AuthData
import org.matrix.rustcomponents.sdk.AuthDataPasswordDetails
import org.matrix.rustcomponents.sdk.BackupState
import org.matrix.rustcomponents.sdk.BackupStateListener
import org.matrix.rustcomponents.sdk.Client
import org.matrix.rustcomponents.sdk.CrossSigningResetAuthType
import org.matrix.rustcomponents.sdk.EnableRecoveryProgress
import org.matrix.rustcomponents.sdk.EnableRecoveryProgressListener
import org.matrix.rustcomponents.sdk.IdentityResetHandle
import org.matrix.rustcomponents.sdk.RecoveryState
import org.matrix.rustcomponents.sdk.RecoveryStateListener
import org.matrix.rustcomponents.sdk.TaskHandle
import org.matrix.rustcomponents.sdk.VerificationState
import org.matrix.rustcomponents.sdk.VerificationStateListener

/** Whether this device is trusted by the account's cross-signing identity. */
enum class DeviceTrust { Unknown, Verified, Unverified }

/**
 * Recovery (secret storage holding the cross-signing and backup keys, unlocked
 * by the recovery key). [Incomplete] means it exists but this device hasn't
 * got the secrets yet: entering the recovery key fixes it.
 */
enum class Recovery { Unknown, Enabled, Disabled, Incomplete }

/** Server-side key storage (room key backup). */
enum class KeyStorage { Unknown, On, Off, Busy }

data class SecurityState(
    val device: DeviceTrust = DeviceTrust.Unknown,
    val recovery: Recovery = Recovery.Unknown,
    val keyStorage: KeyStorage = KeyStorage.Unknown,
    /** Another signed-in, verified device exists that could verify this one. Null until known. */
    val hasOtherDevices: Boolean? = null,
    /** The user chose "Skip for now" on the post-login prompt (this run only). */
    val promptSkipped: Boolean = false,
) {
    /** Show the "confirm it's you" prompt after login. */
    val needsVerification: Boolean get() = device == DeviceTrust.Unverified && !promptSkipped

    /** Recovery key would restore keys on this device. */
    val recoveryOutOfSync: Boolean get() = device == DeviceTrust.Verified && recovery == Recovery.Incomplete

    /** Verified, but nothing would let a future device read history. */
    val recoveryMissing: Boolean get() = device == DeviceTrust.Verified && recovery == Recovery.Disabled
}

/** How an identity reset must be approved. */
sealed interface ResetApproval {
    /** Re-enter the account password. */
    data object Password : ResetApproval

    /** Approve in the browser (Matrix Authentication Service), then call [IdentityReset.confirm]. */
    data class Browser(val url: String) : ResetApproval
}

/** A started identity reset. Finish with [confirm] or drop with [cancel]. */
class IdentityReset internal constructor(
    private val handle: IdentityResetHandle,
    private val userId: String,
    val approval: ResetApproval,
    private val session: String?,
) {
    suspend fun confirm(password: String? = null) = withContext(Dispatchers.IO) {
        when (approval) {
            ResetApproval.Password -> handle.reset(
                AuthData.Password(
                    AuthDataPasswordDetails(
                        identifier = userId,
                        password = password.orEmpty(),
                        session = session.orEmpty(),
                    ),
                ),
            )
            is ResetApproval.Browser -> handle.reset(AuthData.OAuth(session.orEmpty()))
        }
    }

    suspend fun cancel() = withContext(Dispatchers.IO) {
        runCatching { handle.cancel() }
        handle.close()
    }
}

/**
 * End-to-end encryption housekeeping for one account: device verification
 * state, recovery (secret storage) and key backup, plus interactive
 * verification via [verification]. Modelled on Element X's post-login
 * "confirm your identity" flow.
 */
class SecurityManager(private val client: Client) : AutoCloseable {

    private val encryption = client.encryption()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val handles = mutableListOf<TaskHandle>()

    @Volatile private var initialised = false

    private val _state = MutableStateFlow(SecurityState())
    val state: StateFlow<SecurityState> = _state.asStateFlow()

    private val phones = PhoneWaker(client)

    /** Interactive (emoji) verification of this device or another user. */
    val verification = VerificationFlow(client, scope, phones::wake)

    fun start() {
        _state.update {
            it.copy(
                device = encryption.verificationState().toTrust(),
                recovery = encryption.recoveryState().toRecovery(),
                keyStorage = encryption.backupState().toKeyStorage(),
            )
        }
        handles += encryption.verificationStateListener(object : VerificationStateListener {
            override fun onUpdate(status: VerificationState) {
                _state.update { it.copy(device = status.toTrust()) }
                // The account's identity may only have arrived now.
                scope.launch { verification.attach() }
            }
        })
        handles += encryption.recoveryStateListener(object : RecoveryStateListener {
            override fun onUpdate(status: RecoveryState) {
                _state.update { it.copy(recovery = status.toRecovery()) }
            }
        })
        handles += encryption.backupStateListener(object : BackupStateListener {
            override fun onUpdate(status: BackupState) {
                _state.update { it.copy(keyStorage = status.toKeyStorage()) }
            }
        })
        scope.launch {
            // Identity, recovery and backup state are only settled after these.
            runCatching { encryption.waitForE2eeInitializationTasks() }
            initialised = true
            _state.update { it.copy(keyStorage = encryption.backupState().toKeyStorage()) }
            refreshOtherDevices()
            verification.attach()
            // Phones ignore a request from a device they haven't heard of. Waking them
            // now lets them hear of this one before the person gets round to asking.
            if (_state.first { it.device != DeviceTrust.Unknown }.device == DeviceTrust.Unverified) phones.wake()
        }
    }

    suspend fun refreshOtherDevices() {
        try {
            val has = encryption.hasDevicesToVerifyAgainst()
            _state.update { it.copy(hasOtherDevices = has) }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
        }
    }

    fun skipPrompt() = _state.update { it.copy(promptSkipped = true) }

    /**
     * Unlocks recovery with the recovery key (or the passphrase, for older
     * setups): verifies this device and downloads its keys from backup.
     */
    suspend fun recover(keyOrPassphrase: String) = withContext(Dispatchers.IO) {
        encryption.recover(keyOrPassphrase.trim())
    }

    /** Sets up recovery and key storage. Returns the new recovery key to show once. */
    suspend fun enableRecovery(onProgress: (String) -> Unit = {}): String = withContext(Dispatchers.IO) {
        if (encryption.backupState() != BackupState.ENABLED) {
            runCatching { encryption.enableBackups() }
        }
        encryption.enableRecovery(
            waitForBackupsToUpload = false,
            key = null,
            progressListener = object : EnableRecoveryProgressListener {
                override fun onUpdate(status: EnableRecoveryProgress) {
                    onProgress(
                        when (status) {
                            EnableRecoveryProgress.Starting -> "Starting…"
                            EnableRecoveryProgress.CreatingBackup -> "Creating key storage…"
                            EnableRecoveryProgress.CreatingRecoveryKey -> "Creating recovery key…"
                            is EnableRecoveryProgress.BackingUp ->
                                "Backing up keys (${status.backedUpCount}/${status.totalCount})…"
                            EnableRecoveryProgress.RoomKeyUploadError -> "Some keys couldn't be uploaded yet."
                            is EnableRecoveryProgress.Done -> "Done"
                        },
                    )
                }
            },
        )
    }

    /** Replaces the recovery key. The old one stops working. */
    suspend fun changeRecoveryKey(): String = withContext(Dispatchers.IO) { encryption.resetRecoveryKey() }

    /** Turns off key storage and recovery; other devices can no longer fetch history from the server. */
    suspend fun turnOffKeyStorage() = withContext(Dispatchers.IO) { encryption.disableRecovery() }

    /**
     * Starts resetting the cryptographic identity: the last resort when no
     * other device or recovery key is available. Old encrypted history becomes
     * unreadable and contacts see a "identity changed" warning.
     */
    suspend fun startIdentityReset(): IdentityReset? = withContext(Dispatchers.IO) {
        val handle = encryption.resetIdentity() ?: return@withContext null
        when (val type = handle.authType()) {
            is CrossSigningResetAuthType.Uiaa ->
                IdentityReset(handle, client.userId(), ResetApproval.Password, type.info.session)
            is CrossSigningResetAuthType.OAuth ->
                IdentityReset(handle, client.userId(), ResetApproval.Browser(type.info.approvalUrl), type.info.session)
        }
    }

    /** This device's fingerprint (Ed25519 key), formatted in groups for comparing by eye. */
    suspend fun deviceFingerprint(): String? = withContext(Dispatchers.IO) {
        runCatching { encryption.ed25519Key() }.getOrNull()?.chunked(4)?.joinToString(" ")
    }

    fun deviceId(): String? = runCatching { client.deviceId() }.getOrNull()

    override fun close() {
        handles.forEach { it.cancel() }
        handles.clear()
        verification.close()
        scope.cancel()
    }

    private fun VerificationState.toTrust() = when (this) {
        VerificationState.UNKNOWN -> DeviceTrust.Unknown
        VerificationState.VERIFIED -> DeviceTrust.Verified
        VerificationState.UNVERIFIED -> DeviceTrust.Unverified
    }

    private fun RecoveryState.toRecovery() = when (this) {
        RecoveryState.UNKNOWN -> Recovery.Unknown
        RecoveryState.ENABLED -> Recovery.Enabled
        RecoveryState.DISABLED -> Recovery.Disabled
        RecoveryState.INCOMPLETE -> Recovery.Incomplete
    }

    private fun BackupState.toKeyStorage() = when (this) {
        // The SDK has no "off" state: once start-up has settled, unknown means no backup.
        BackupState.UNKNOWN -> if (initialised) KeyStorage.Off else KeyStorage.Unknown
        BackupState.ENABLED, BackupState.DOWNLOADING -> KeyStorage.On
        BackupState.CREATING, BackupState.ENABLING, BackupState.RESUMING, BackupState.DISABLING -> KeyStorage.Busy
    }
}

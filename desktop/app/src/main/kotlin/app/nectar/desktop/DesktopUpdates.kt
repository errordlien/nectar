package app.nectar.desktop

import app.nectar.desktop.update.GitHubReleases
import app.nectar.desktop.update.UpdateState
import app.nectar.desktop.update.Updater
import app.nectar.desktop.update.WindowsInstaller
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch

/**
 * In-app updates for the installed Windows app: runs the [Updater] in the
 * background, says when a new version is ready, and restarts into it when
 * asked. The repo is private for now, so it needs a read-only GitHub key; once
 * it's public the same code works without one.
 */
class DesktopUpdates private constructor(
    private val scope: CoroutineScope,
    private val updater: Updater,
    private val key: SecretFile,
    private val notifier: DesktopNotifier,
    private val calls: DesktopCalls,
) {
    val currentVersion: String get() = updater.currentVersion
    val state: StateFlow<UpdateState> get() = updater.state
    val hasKey: Boolean get() = key.read() != null

    /** The last install's failure, to explain why the old version came back. */
    val lastFailure: String? = updater.lastInstall?.takeIf { !it.succeeded }?.let {
        "Nectar ${it.version} couldn't be installed (Windows Installer code ${it.exitCode}), so you're still on $currentVersion."
    }

    private val quit = Channel<Unit>(Channel.CONFLATED)

    /** The app must close so the installer can replace it. */
    val quitRequests: Flow<Unit> = quit.receiveAsFlow()

    private fun start() {
        scope.launch { updater.run() }
        scope.launch {
            var announced: String? = null
            updater.state.collect { state ->
                val version = (state as? UpdateState.Ready)?.update?.version ?: return@collect
                if (version == announced) return@collect
                announced = version
                if (System.getProperty("nectar.update.autoInstall") == "true") {
                    install()
                } else {
                    notifier.showAppNotice("Nectar $version is ready", "Open Nectar and choose Restart to update.")
                }
            }
        }
    }

    fun check() {
        scope.launch { updater.check() }
    }

    fun setKey(value: String?) {
        key.write(value?.trim())
        check()
    }

    /** Installs the ready update and restarts Nectar, unless a call is on. */
    fun install() {
        if (calls.current.value != null) return
        scope.launch { if (updater.install()) quit.send(Unit) }
    }

    companion object {
        private const val REPO = "errordlien/nectar"

        /** SHA-256 of the certificate that signs our builds, the same one as the APK's. */
        private const val SIGNER = "88a350f0cd6f1929d7d1c7f3381e12f7de7fb1f1b3185e00f440aa62ea0e0920"

        /**
         * Null unless this is an installed release build. The nectar.update.*
         * properties exist for desktop/scripts/test-update.ps1, which sets them
         * in the installed Nectar.cfg.
         */
        fun create(scope: CoroutineScope, dirs: AppDirs, notifier: DesktopNotifier, calls: DesktopCalls): DesktopUpdates? {
            if (!isWindows) return null
            val exe = System.getProperty("jpackage.app-path")?.let(::File)?.takeIf { it.isFile } ?: return null
            val version = System.getProperty("nectar.version") ?: return null
            val channel = System.getProperty("nectar.update.channel")?.takeIf { it.isNotBlank() } ?: return null
            val key = SecretFile(File(dirs.data, "github-key.dpapi"))
            val updater = Updater(
                currentVersion = version,
                channel = channel,
                releases = GitHubReleases(REPO, key::read, System.getProperty("nectar.update.api") ?: "https://api.github.com"),
                installer = WindowsInstaller(exe, dirs.updates),
                signerSha256 = System.getProperty("nectar.update.signer") ?: SIGNER,
                dir = dirs.updates,
            )
            return DesktopUpdates(scope, updater, key, notifier, calls).also { it.start() }
        }
    }
}

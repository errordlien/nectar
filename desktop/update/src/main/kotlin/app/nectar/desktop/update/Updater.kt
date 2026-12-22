package app.nectar.desktop.update

import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.time.LocalDateTime
import java.time.temporal.ChronoUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** A downloaded, verified update. */
data class ReadyUpdate(val version: String, val pageUrl: String, val msi: File, val sha256: String)

sealed interface UpdateState {
    /** Not checked yet since Nectar started. */
    data object Idle : UpdateState
    data object Checking : UpdateState
    data object UpToDate : UpdateState
    data class Downloading(val version: String, val percent: Int) : UpdateState
    data class Ready(val update: ReadyUpdate) : UpdateState
    data class Installing(val version: String) : UpdateState

    /** The repo is private and no key is set, or GitHub refused the one that is. */
    data class NeedsKey(val rejected: Boolean) : UpdateState
    data class Failed(val message: String) : UpdateState
}

/**
 * Keeps the app up to date the way browsers do: checks in the background,
 * downloads without asking, then waits in [UpdateState.Ready] for the user to
 * restart. Only installs builds that are newer, on the same [channel] and
 * signed by our build key ([signerSha256]).
 */
class Updater(
    val currentVersion: String,
    private val channel: String,
    private val releases: GitHubReleases,
    private val installer: Installer,
    private val signerSha256: String,
    private val dir: File,
) {
    private val _state = MutableStateFlow<UpdateState>(UpdateState.Idle)
    val state: StateFlow<UpdateState> = _state.asStateFlow()

    /** How the install that led to this start went, if there was one. */
    val lastInstall: InstallResult? = installer.takeResult()

    private val busy = Mutex()
    private var ready: ReadyUpdate? = null

    init {
        lastInstall?.let {
            log(if (it.succeeded) "Updated to ${it.version}, running $currentVersion" else "Installing ${it.version} failed with code ${it.exitCode}")
        }
    }

    /** Checks shortly after start and then every few hours, for as long as Nectar runs. */
    suspend fun run() {
        delay(FIRST_CHECK_MS)
        while (true) {
            check()
            delay(CHECK_EVERY_MS)
        }
    }

    /** Looks for a newer build and downloads it. Does nothing if a check is already running. */
    suspend fun check() {
        if (!busy.tryLock()) return
        try {
            // Keep offering an update that's ready while looking for a newer one.
            if (ready == null) _state.value = UpdateState.Checking
            _state.value = try {
                withContext(Dispatchers.IO) { findAndDownload() }
            } catch (e: CancellationException) {
                throw e
            } catch (e: KeyNeededException) {
                ready?.let(UpdateState::Ready) ?: UpdateState.NeedsKey(e.rejected)
            } catch (e: Exception) {
                log("Check failed: $e")
                ready?.let(UpdateState::Ready) ?: UpdateState.Failed(describe(e))
            }
        } finally {
            busy.unlock()
        }
    }

    /**
     * Starts installing the ready update. True means the app must quit now;
     * it reopens by itself when the install is done.
     */
    suspend fun install(): Boolean = busy.withLock {
        val update = ready ?: return false
        _state.value = UpdateState.Installing(update.version)
        try {
            withContext(Dispatchers.IO) {
                // The file has sat on disk since it was checked.
                if (!update.msi.isFile || sha256(update.msi) != update.sha256) {
                    update.msi.delete()
                    ready = null
                    throw IOException("The downloaded update was changed or removed. Check for updates to get it again.")
                }
                log("Installing ${update.version} over $currentVersion")
                installer.start(update.msi, update.version)
            }
            true
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            log("Install didn't start: $e")
            _state.value = UpdateState.Failed(describe(e))
            false
        }
    }

    private suspend fun findAndDownload(): UpdateState {
        val nothingNew = ready?.let(UpdateState::Ready) ?: UpdateState.UpToDate
        val release = releases.current(channel) ?: return nothingNew
        // The manifest is uploaded last, so a release without one is still being built.
        val manifestUrl = release.assets[UpdateManifest.ASSET] ?: return nothingNew
        val signatureUrl = release.assets[UpdateManifest.SIGNATURE_ASSET] ?: return nothingNew
        val manifest = UpdateManifest.verify(releases.readSmall(manifestUrl), releases.readSmall(signatureUrl), signerSha256)
        if (manifest.channel != channel) throw UntrustedUpdateException("The update is for another release channel.")
        if (!isNewer(manifest.version, ready?.version ?: currentVersion)) {
            if (ready == null) removeDownloadsExcept(null)
            return nothingNew
        }
        val installerUrl = release.assets[manifest.file] ?: throw IOException("The release has no ${manifest.file}")
        val msi = download(manifest, installerUrl)
        removeDownloadsExcept(msi)
        log("Downloaded ${manifest.version}")
        return UpdateState.Ready(ReadyUpdate(manifest.version, release.pageUrl, msi, manifest.sha256).also { ready = it })
    }

    private suspend fun download(manifest: UpdateManifest, url: String): File {
        dir.mkdirs()
        val target = File(dir, "nectar-${manifest.version}.msi")
        // Downloaded before an earlier quit.
        if (target.isFile && sha256(target) == manifest.sha256) return target
        val part = File(dir, "${target.name}.part")
        val context = currentCoroutineContext()
        val digest = MessageDigest.getInstance("SHA-256")
        _state.value = UpdateState.Downloading(manifest.version, 0)
        try {
            var done = 0L
            releases.open(url) { input, _ ->
                part.outputStream().use { output ->
                    val buffer = ByteArray(256 * 1024)
                    while (true) {
                        context.ensureActive()
                        val n = input.read(buffer)
                        if (n < 0) break
                        done += n
                        if (done > manifest.size) throw UntrustedUpdateException("The download is larger than it should be.")
                        output.write(buffer, 0, n)
                        digest.update(buffer, 0, n)
                        _state.value = UpdateState.Downloading(manifest.version, (done * 100 / manifest.size).toInt())
                    }
                }
            }
            if (done < manifest.size) throw IOException("The download was cut off.")
            if (digest.digest().toHex() != manifest.sha256) throw UntrustedUpdateException("The download doesn't match its signature.")
            target.delete()
            if (!part.renameTo(target)) throw IOException("Couldn't save the update in $dir")
            return target
        } finally {
            part.delete()
        }
    }

    private fun removeDownloadsExcept(keep: File?) {
        dir.listFiles { f -> f.name.endsWith(".msi") && f != keep }?.forEach { it.delete() }
    }

    private fun sha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(256 * 1024)
            while (true) {
                val n = input.read(buffer)
                if (n < 0) break
                digest.update(buffer, 0, n)
            }
        }
        return digest.digest().toHex()
    }

    private fun describe(e: Exception): String = when (e) {
        is UntrustedUpdateException -> "${e.message} It wasn't installed."
        is java.net.UnknownHostException, is java.net.ConnectException, is java.net.SocketTimeoutException ->
            "Couldn't reach GitHub. Nectar will try again later."
        else -> e.message ?: e.toString()
    }

    private fun log(line: String) {
        runCatching {
            dir.mkdirs()
            val file = File(dir, "update.log")
            if (file.length() > 256 * 1024) file.delete()
            file.appendText("${LocalDateTime.now().truncatedTo(ChronoUnit.SECONDS)} $line\n")
        }
    }

    companion object {
        private const val FIRST_CHECK_MS = 10_000L
        private const val CHECK_EVERY_MS = 2 * 60 * 60 * 1000L
    }
}

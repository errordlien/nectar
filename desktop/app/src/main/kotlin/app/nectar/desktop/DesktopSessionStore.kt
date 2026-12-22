package app.nectar.desktop

import app.nectar.core.matrix.SessionStore
import app.nectar.core.matrix.StoredSession
import java.io.File

/**
 * Keeps the session (access token, device id, store paths) on disk.
 *
 * On Windows it's encrypted with DPAPI, tied to the Windows user account, the
 * same protection browsers use for saved passwords. Elsewhere (running from
 * source on Linux or macOS) it's stored readable only by the user; that's for
 * development, not a supported platform.
 */
class DesktopSessionStore(dataDir: File) : SessionStore {

    private val file = SecretFile(File(dataDir, if (isWindows) "session.dpapi" else "session.json"))

    @Synchronized
    override fun load(): StoredSession? {
        val stored = runCatching { file.read()?.let(StoredSession::fromJson) }.getOrNull()
        // Different Windows user, or a corrupt file: start fresh.
        if (stored == null) file.write(null)
        return stored
    }

    @Synchronized
    override fun save(stored: StoredSession) = file.write(stored.toJson())

    @Synchronized
    override fun clear() = file.write(null)
}

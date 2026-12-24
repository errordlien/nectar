package app.nectar.desktop

import app.nectar.core.matrix.SessionStore
import app.nectar.core.matrix.StoredSession
import app.nectar.core.matrix.accounts.Accounts
import com.sun.jna.platform.win32.Crypt32Util
import java.io.File
import java.nio.file.Files
import java.nio.file.attribute.PosixFilePermissions

/**
 * Keeps the session (access token, device id, store paths) on disk.
 *
 * On Windows it's encrypted with DPAPI, tied to the Windows user account, the
 * same protection browsers use for saved passwords. Elsewhere (running from
 * source on Linux or macOS) it's stored readable only by the user; that's for
 * development, not a supported platform.
 */
class DesktopSessionStore(
    private val dataDir: File,
    /** The account's slot; see [Accounts]. */
    slotId: String = Accounts.FIRST,
) : SessionStore {

    private val file = File(dataDir, if (slotId == Accounts.FIRST) "session$SUFFIX" else "$PREFIX$slotId$SUFFIX")

    @Synchronized
    override fun load(): StoredSession? {
        if (!file.exists()) return null
        return runCatching {
            val bytes = file.readBytes()
            val plain = if (isWindows) Crypt32Util.cryptUnprotectData(bytes) else bytes
            relocated(StoredSession.fromJson(plain.decodeToString()))
        }.getOrElse {
            // Different Windows user, or a corrupt file: start fresh.
            file.delete()
            null
        }
    }

    /** The data folder moved out of the roaming profile (see [AppDirs]); follow it. */
    private fun relocated(stored: StoredSession): StoredSession {
        val old = File(stored.dataPath)
        val now = File(dataDir, "sessions/${old.name}")
        return if (!old.exists() && now.exists()) stored.copy(dataPath = now.path) else stored
    }

    @Synchronized
    override fun save(stored: StoredSession) {
        val plain = stored.toJson().encodeToByteArray()
        val bytes = if (isWindows) Crypt32Util.cryptProtectData(plain) else plain
        val tmp = File(file.parentFile, "${file.name}.tmp")
        tmp.writeBytes(bytes)
        if (!isWindows) {
            runCatching { Files.setPosixFilePermissions(tmp.toPath(), PosixFilePermissions.fromString("rw-------")) }
        }
        Files.move(tmp.toPath(), file.toPath(), java.nio.file.StandardCopyOption.REPLACE_EXISTING)
    }

    @Synchronized
    override fun clear() {
        file.delete()
    }

    companion object {
        private const val PREFIX = "session-"
        private val SUFFIX = if (isWindows) ".dpapi" else ".json"

        /** Slots with a saved session, the first account and then the others in the order they were added. */
        fun savedSlots(dataDir: File): List<String> {
            val names = dataDir.list().orEmpty()
            val others = names.filter { it.startsWith(PREFIX) && it.endsWith(SUFFIX) }
                .map { it.removePrefix(PREFIX).removeSuffix(SUFFIX) }
                .sorted()
            return listOfNotNull(Accounts.FIRST.takeIf { "session$SUFFIX" in names }) + others
        }
    }
}

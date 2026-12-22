package app.nectar.desktop

import com.sun.jna.platform.win32.Crypt32Util
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.nio.file.attribute.PosixFilePermissions

/**
 * One small secret on disk. On Windows it's encrypted with DPAPI, so only this
 * Windows user can read it. Elsewhere (development only) it's a plain file
 * readable only by the user.
 */
class SecretFile(private val file: File) {
    @Synchronized
    fun read(): String? = runCatching {
        if (!file.exists()) return null
        val bytes = file.readBytes()
        (if (isWindows) Crypt32Util.cryptUnprotectData(bytes) else bytes).decodeToString()
    }.getOrNull()

    @Synchronized
    fun write(value: String?) {
        if (value.isNullOrBlank()) {
            file.delete()
            return
        }
        val plain = value.encodeToByteArray()
        val tmp = File(file.parentFile, "${file.name}.tmp")
        tmp.writeBytes(if (isWindows) Crypt32Util.cryptProtectData(plain) else plain)
        if (!isWindows) {
            runCatching { Files.setPosixFilePermissions(tmp.toPath(), PosixFilePermissions.fromString("rw-------")) }
        }
        Files.move(tmp.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING)
    }
}

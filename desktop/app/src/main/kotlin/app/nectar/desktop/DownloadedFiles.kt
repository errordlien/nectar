package app.nectar.desktop

import java.io.File
import java.util.UUID
import java.util.concurrent.TimeUnit

/**
 * Writes a file somebody sent and marks it as downloaded from the internet,
 * as browsers do ("Mark of the Web"). Windows then warns before running it,
 * and Office opens it in Protected View. Returns whether it could be marked:
 * a USB stick formatted as FAT, for example, can't hold the mark.
 */
internal fun saveReceived(file: File, bytes: ByteArray): Boolean {
    file.writeBytes(bytes)
    if (!isWindows) return true
    return runCatching {
        // An alternate data stream of the file; 3 is the Internet zone.
        File("${file.path}:Zone.Identifier").writeText("[ZoneTransfer]\r\nZoneId=3\r\n", Charsets.US_ASCII)
    }.isSuccess
}

/**
 * A fresh folder called [name] under the system temp folder, for files that
 * have to be on disk for a while. They are decrypted, so the caller deletes it
 * when done; folders left by an earlier run that ended before that are removed here.
 */
internal fun freshTempDir(name: String): File {
    val root = File(System.getProperty("java.io.tmpdir"), name).apply { mkdirs() }
    val cutoff = System.currentTimeMillis() - TimeUnit.HOURS.toMillis(1)
    root.listFiles()?.filter { it.lastModified() < cutoff }?.forEach { it.deleteRecursively() }
    return File(root, UUID.randomUUID().toString()).apply { mkdirs() }
}

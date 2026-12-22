package app.nectar.desktop

import java.io.File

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

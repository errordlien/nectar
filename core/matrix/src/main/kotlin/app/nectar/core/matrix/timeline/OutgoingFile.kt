package app.nectar.core.matrix.timeline

import java.io.File

/** A file to send, with what's known about it. */
data class OutgoingFile(val file: File, val mimetype: String?, val width: Int?, val height: Int?)

/** Sending several files stopped: the first [sent] went out, the rest didn't. */
class AttachmentsNotSent(val sent: Int, cause: Exception) : Exception(cause.message ?: cause.toString(), cause)

package app.nectar.share

import android.content.ContentResolver
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.OpenableColumns
import androidx.core.content.IntentCompat
import androidx.core.content.pm.ShortcutManagerCompat
import app.nectar.shortcuts.ChatShortcuts
import java.io.File
import java.util.UUID
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async

/** A file another app shared, already copied into Nectar's cache. */
data class SharedFile(val file: File, val mimetype: String?)

/**
 * Something shared into Nectar with "Share via": text or a link, and/or files.
 *
 * Files are copied into the cache as soon as the share arrives (in
 * [files]), because the sending app's permission to read them ends when this
 * activity does, and the person may take a while to pick a chat.
 */
class IncomingShare(
    /** Text or a link; goes into the composer so it can be edited first. */
    val text: String?,
    /** MIME type of each shared file, in order; for the preview line. */
    val fileTypes: List<String?>,
    val files: Deferred<List<SharedFile>>,
    /** Set when the person picked a chat right in Android's share sheet (Direct Share). */
    val roomId: String?,
    /** Forwarded from another Nectar chat rather than shared in from another app. */
    val isForward: Boolean = false,
) {
    val hasFiles: Boolean get() = fileTypes.isNotEmpty()

    /** "2 photos", "a video", "3 files"… for the picker and the send bar. */
    fun describeFiles(): String = describe(fileTypes)

    /** Throws the copies away (share discarded). */
    @OptIn(ExperimentalCoroutinesApi::class)
    fun discard() {
        if (files.isCompleted && !files.isCancelled) {
            runCatching { files.getCompleted().forEach { it.file.parentFile?.deleteRecursively() } }
        } else {
            files.cancel()
        }
    }

    companion object {
        fun describe(types: List<String?>): String {
            val n = types.size
            val kind = when {
                types.all { it?.startsWith("image/") == true } -> "photo"
                types.all { it?.startsWith("video/") == true } -> "video"
                types.all { it?.startsWith("audio/") == true } -> "audio file"
                else -> "file"
            }
            return when (n) {
                0 -> ""
                1 -> if (kind == "audio file") "an audio file" else "a $kind"
                else -> "$n ${kind}s"
            }
        }
    }
}

object IncomingShares {

    fun isShare(intent: Intent?): Boolean =
        intent?.action == Intent.ACTION_SEND || intent?.action == Intent.ACTION_SEND_MULTIPLE

    /**
     * Reads a SEND / SEND_MULTIPLE intent and starts copying its files on
     * [scope]. Null if it carries nothing Nectar can send.
     */
    fun parse(context: Context, intent: Intent, scope: CoroutineScope): IncomingShare? {
        if (!isShare(intent)) return null
        val app = context.applicationContext
        val text = intent.getCharSequenceExtra(Intent.EXTRA_TEXT)?.toString()?.takeIf { it.isNotBlank() }
            ?: intent.getStringExtra(Intent.EXTRA_SUBJECT)?.takeIf { it.isNotBlank() }
        val uris = streams(intent).filter { isReadable(app, it) }.distinct()
        if (text == null && uris.isEmpty()) return null
        val resolver = app.contentResolver
        val types = uris.map { resolver.getType(it) ?: intent.type?.takeUnless { t -> t.endsWith("/*") } }
        val files = scope.async(Dispatchers.IO) {
            val dir = File(app.cacheDir, DIR).apply { mkdirs() }
            prune(dir)
            uris.mapIndexedNotNull { i, uri -> runCatching { copy(resolver, uri, types[i], dir) }.getOrNull() }
        }
        val roomId = intent.getStringExtra(ShortcutManagerCompat.EXTRA_SHORTCUT_ID)?.let(ChatShortcuts::roomIdOf)
        return IncomingShare(text, types, files, roomId)
    }

    private fun streams(intent: Intent): List<Uri> {
        val listed = when (intent.action) {
            Intent.ACTION_SEND_MULTIPLE ->
                IntentCompat.getParcelableArrayListExtra(intent, Intent.EXTRA_STREAM, Uri::class.java).orEmpty()
            else -> listOfNotNull(IntentCompat.getParcelableExtra(intent, Intent.EXTRA_STREAM, Uri::class.java))
        }
        if (listed.isNotEmpty()) return listed
        // Some apps only put the files in ClipData.
        val clip = intent.clipData ?: return emptyList()
        return (0 until clip.itemCount).mapNotNull { clip.getItemAt(it).uri }
    }

    /**
     * Only content:// URIs. Of our own providers, only the attachment cache
     * (`<package>.files`, `shared/`: things downloaded from a chat to share,
     * see ConversationViewModel.downloadToCache) is allowed, so sharing a
     * Nectar photo back into another Nectar chat works. A file:// URI or any
     * other provider of ours could trick Nectar into sending private files.
     */
    internal fun isReadable(context: Context, uri: Uri): Boolean {
        if (uri.scheme != ContentResolver.SCHEME_CONTENT) return false
        val authority = uri.authority ?: return false
        if (!authority.startsWith(context.packageName)) return true
        return authority == "${context.packageName}.files" &&
            uri.pathSegments.firstOrNull() == "shared" &&
            uri.pathSegments.none { it == ".." }
    }

    private fun copy(resolver: ContentResolver, uri: Uri, mimetype: String?, dir: File): SharedFile {
        val name = resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
            if (cursor.moveToFirst()) cursor.getString(0) else null
        }?.takeIf { it.isNotBlank() } ?: fallbackName(mimetype)
        // Own directory per file so the original name is kept and can't collide.
        val file = File(File(dir, UUID.randomUUID().toString()).apply { mkdirs() }, name.replace('/', '_'))
        resolver.openInputStream(uri)?.use { input -> file.outputStream().use { input.copyTo(it) } }
            ?: error("Couldn't read $uri")
        return SharedFile(file, mimetype)
    }

    private fun fallbackName(mimetype: String?): String {
        val ext = mimetype?.substringAfter('/', "")?.takeIf { it.isNotBlank() && it != "*" }
        return if (ext != null) "shared.$ext" else "shared"
    }

    /** Shares nobody sent (or that were sent long ago) don't need their copies. */
    private fun prune(dir: File) {
        val cutoff = System.currentTimeMillis() - TimeUnit.DAYS.toMillis(2)
        dir.listFiles()?.filter { it.lastModified() < cutoff }?.forEach { it.deleteRecursively() }
    }

    private const val DIR = "incoming-shares"
}

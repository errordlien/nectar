package app.nectar.desktop

import java.io.File
import java.io.IOException
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/**
 * Where Nectar keeps its files. On Windows: the session and message stores in
 * %LOCALAPPDATA%\NectarData, caches and logs in %LOCALAPPDATA%\Nectar. Up to
 * 0.0.1 the stores were in %APPDATA%\Nectar, which managed PCs may copy to a
 * server; they're moved at the first start. Elsewhere the XDG equivalents, so it also runs from
 * source on Linux or macOS for development.
 */
class AppDirs private constructor(val data: File, val cache: File) {
    /**
     * Downloaded updates. Next to the cache rather than in it: the app itself
     * is installed in %LOCALAPPDATA%\Nectar, which the installer is replacing.
     */
    val updates: File get() = File(cache.parentFile, "${cache.name}Updates")
    val logs: File get() = File(cache, "logs")
    val scheduled: File get() = File(data, "scheduled")

    companion object {
        fun forCurrentUser(): AppDirs {
            System.getenv("NECTAR_HOME")?.takeIf { it.isNotBlank() }?.let {
                return AppDirs(File(it, "data"), File(it, "cache")).also(AppDirs::create)
            }
            val home = System.getProperty("user.home")
            val dirs = if (isWindows) {
                val roaming = System.getenv("APPDATA") ?: "$home\\AppData\\Roaming"
                val local = System.getenv("LOCALAPPDATA") ?: "$home\\AppData\\Local"
                AppDirs(moveData(File(roaming, "Nectar"), File(local, "NectarData")), File(local, "Nectar"))
            } else {
                val data = System.getenv("XDG_DATA_HOME") ?: "$home/.local/share"
                val cache = System.getenv("XDG_CACHE_HOME") ?: "$home/.cache"
                AppDirs(File(data, "nectar"), File(cache, "nectar"))
            }
            return dirs.also(AppDirs::create)
        }

        /**
         * Moves [old] to [new] and returns the folder to use: [old] when it
         * can't be moved now (another Nectar has it open), to try again at the
         * next start.
         */
        internal fun moveData(old: File, new: File): File {
            if (!old.isDirectory || !new.list().isNullOrEmpty()) return new
            return try {
                new.delete()
                try {
                    Files.move(old.toPath(), new.toPath(), StandardCopyOption.ATOMIC_MOVE)
                } catch (_: AtomicMoveNotSupportedException) {
                    // Another drive, or a profile redirected to the network.
                    val partial = File(new.parentFile, "${new.name}.partial")
                    partial.deleteRecursively()
                    if (!old.copyRecursively(partial)) return old
                    Files.move(partial.toPath(), new.toPath(), StandardCopyOption.ATOMIC_MOVE)
                    old.deleteRecursively()
                }
                new
            } catch (_: IOException) {
                old
            }
        }

        private fun create(dirs: AppDirs) {
            dirs.data.mkdirs()
            dirs.cache.mkdirs()
            dirs.logs.mkdirs()
        }
    }
}

val isWindows: Boolean = System.getProperty("os.name").orEmpty().startsWith("Windows", ignoreCase = true)

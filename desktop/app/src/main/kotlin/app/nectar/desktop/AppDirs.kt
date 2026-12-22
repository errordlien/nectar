package app.nectar.desktop

import java.io.File

/**
 * Where Nectar keeps its files. On Windows: the session and message stores in
 * %APPDATA%\Nectar (roams with the profile), caches and logs in
 * %LOCALAPPDATA%\Nectar. Elsewhere the XDG equivalents, so it also runs from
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
                AppDirs(File(roaming, "Nectar"), File(local, "Nectar"))
            } else {
                val data = System.getenv("XDG_DATA_HOME") ?: "$home/.local/share"
                val cache = System.getenv("XDG_CACHE_HOME") ?: "$home/.cache"
                AppDirs(File(data, "nectar"), File(cache, "nectar"))
            }
            return dirs.also(AppDirs::create)
        }

        private fun create(dirs: AppDirs) {
            dirs.data.mkdirs()
            dirs.cache.mkdirs()
            dirs.logs.mkdirs()
        }
    }
}

val isWindows: Boolean = System.getProperty("os.name").orEmpty().startsWith("Windows", ignoreCase = true)

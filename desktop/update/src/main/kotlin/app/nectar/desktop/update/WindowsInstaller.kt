package app.nectar.desktop.update

import java.io.File

/** How the last install went, read at the next start. */
data class InstallResult(val version: String, val exitCode: Int) {
    /** 3010 and 1641 mean installed, with a Windows restart wanted. */
    val succeeded: Boolean get() = exitCode == 0 || exitCode == 3010 || exitCode == 1641
}

/** Installs an update over the running app. */
interface Installer {
    /** Starts the install. The app must quit right after; it's reopened when done. */
    fun start(msi: File, version: String)

    /** The result of the last [start], once. */
    fun takeResult(): InstallResult?
}

/**
 * Windows can't replace files in use, so a small PowerShell script outlives
 * Nectar: it waits for the app to quit, runs the MSI and opens the app again.
 * The install is per-user, so there's no administrator prompt.
 */
class WindowsInstaller(private val appExe: File, private val dir: File) : Installer {
    private val resultFile = File(dir, "result.txt")

    override fun start(msi: File, version: String) {
        val script = File(dir, "install-update.ps1")
        dir.mkdirs()
        resultFile.delete()
        script.writeBytes(checkNotNull(javaClass.getResourceAsStream("/install-update.ps1")).use { it.readBytes() })
        val powershell = File(System.getenv("SystemRoot") ?: "C:\\Windows", "System32\\WindowsPowerShell\\v1.0\\powershell.exe")
        ProcessBuilder(
            powershell.path, "-NoProfile", "-NonInteractive", "-ExecutionPolicy", "Bypass", "-WindowStyle", "Hidden",
            "-File", script.path,
            "-Msi", msi.path,
            "-App", appExe.path,
            "-Version", version,
            "-Result", resultFile.path,
            "-Log", File(dir, "install.log").path,
        ).apply {
            // Not the install folder, which would keep it locked.
            directory(dir)
            // Set by the app's launcher for its own child; the reopened app must start clean.
            environment().remove("_JPACKAGE_LAUNCHER")
            redirectErrorStream(true)
            redirectOutput(File(dir, "install-script.log"))
        }.start()
    }

    override fun takeResult(): InstallResult? {
        val text = runCatching { resultFile.readText() }.getOrNull() ?: return null
        resultFile.delete()
        val (version, code) = text.trim().split(' ').takeIf { it.size == 2 } ?: return null
        return InstallResult(version, code.toIntOrNull() ?: return null)
    }
}

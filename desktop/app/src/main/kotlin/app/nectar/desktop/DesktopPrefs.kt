package app.nectar.desktop

import java.util.prefs.Preferences

/** Small per-user settings (the Windows registry under HKCU\Software\JavaSoft\Prefs). */
object DesktopPrefs {
    private val prefs: Preferences by lazy { Preferences.userRoot().node("app/nectar/desktop") }

    /** A KLIPY key the user entered in Settings, replacing the built-in one. */
    var klipyKeyOverride: String?
        get() = runCatching { prefs.get(KEY_KLIPY, null) }.getOrNull()?.takeIf { it.isNotBlank() }
        set(value) {
            runCatching {
                if (value.isNullOrBlank()) prefs.remove(KEY_KLIPY) else prefs.put(KEY_KLIPY, value)
                prefs.flush()
            }
        }

    /** Built into the installer by CI from the NECTAR_KLIPY_KEY secret, if set. */
    val bundledKlipyKey: String? by lazy {
        System.getenv("NECTAR_KLIPY_KEY")?.takeIf { it.isNotBlank() }
            ?: DesktopPrefs::class.java.getResourceAsStream("/klipy.key")
                ?.use { it.readBytes().decodeToString().trim() }
                ?.takeIf { it.isNotBlank() }
    }

    /** The key GIF search uses, or null when there isn't one. */
    val klipyKey: String? get() = klipyKeyOverride ?: bundledKlipyKey

    /** Turn typed emoticons like :P or :) into emoji in the composer. On unless turned off. */
    var autoEmoji: Boolean
        get() = runCatching { prefs.getBoolean(KEY_AUTO_EMOJI, true) }.getOrDefault(true)
        set(value) {
            runCatching {
                prefs.putBoolean(KEY_AUTO_EMOJI, value)
                prefs.flush()
            }
        }

    /** "Not now" on the offer to set up updates; Settings → Updates still has it. */
    var updateSetupDismissed: Boolean
        get() = runCatching { prefs.getBoolean(KEY_UPDATE_SETUP_DISMISSED, false) }.getOrDefault(false)
        set(value) {
            runCatching {
                prefs.putBoolean(KEY_UPDATE_SETUP_DISMISSED, value)
                prefs.flush()
            }
        }

    private const val KEY_UPDATE_SETUP_DISMISSED = "update_setup_dismissed"
    private const val KEY_KLIPY = "klipy_key"
    private const val KEY_AUTO_EMOJI = "auto_emoji"
}

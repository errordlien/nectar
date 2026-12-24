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

    /** The account that was on screen last, by slot. */
    var currentAccount: String?
        get() = text(KEY_ACCOUNT)
        set(value) = setText(KEY_ACCOUNT, value)

    /** The name picked for a profile whose Matrix account hasn't signed in yet, by slot. */
    fun pendingProfile(slotId: String): String? = text("$KEY_PROFILE$slotId")
    fun setPendingProfile(slotId: String, value: String?) = setText("$KEY_PROFILE$slotId", value)

    private fun text(key: String): String? = runCatching { prefs.get(key, null) }.getOrNull()

    private fun setText(key: String, value: String?) {
        runCatching {
            if (value == null) prefs.remove(key) else prefs.put(key, value)
            prefs.flush()
        }
    }

    private const val KEY_ACCOUNT = "account"
    private const val KEY_PROFILE = "profile_name_"
    private const val KEY_KLIPY = "klipy_key"
    private const val KEY_AUTO_EMOJI = "auto_emoji"
}

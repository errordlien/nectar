package app.nectar.desktop

import java.util.prefs.Preferences
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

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

    private val _general by lazy { MutableStateFlow(readGeneral()) }

    /** The settings with a switch or choice of their own. */
    val general: StateFlow<GeneralSettings> get() = _general.asStateFlow()

    /** Returns the settings as they are then. */
    @Synchronized
    fun update(change: (GeneralSettings) -> GeneralSettings): GeneralSettings {
        val next = change(_general.value)
        runCatching {
            prefs.putBoolean(KEY_SYNC, next.syncSettings)
            prefs.put(KEY_THEME, next.theme.id)
            prefs.putBoolean(KEY_AUTO_EMOJI, next.autoEmoji)
            prefs.putBoolean(KEY_READ_RECEIPTS, next.sendReadReceipts)
            prefs.flush()
        }
        _general.value = next
        return next
    }

    private fun readGeneral() = runCatching {
        GeneralSettings(
            syncSettings = prefs.getBoolean(KEY_SYNC, true),
            theme = ThemeMode.of(prefs.get(KEY_THEME, null)),
            autoEmoji = prefs.getBoolean(KEY_AUTO_EMOJI, true),
            sendReadReceipts = prefs.getBoolean(KEY_READ_RECEIPTS, true),
        )
    }.getOrDefault(GeneralSettings())

    /** The account that was on screen last, by slot. */
    var currentAccount: String?
        get() = text(KEY_ACCOUNT)
        set(value) = setText(KEY_ACCOUNT, value)

    /** Offer to search Swarm until it's set up or turned down. About this PC only. */
    var offerSwarmSearch: Boolean
        get() = text(KEY_OFFER_SWARM) != "no"
        set(value) = setText(KEY_OFFER_SWARM, if (value) null else "no")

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
    private const val KEY_OFFER_SWARM = "offer_swarm_search"
    private const val KEY_KLIPY = "klipy_key"
    private const val KEY_AUTO_EMOJI = "auto_emoji"
    private const val KEY_SYNC = "sync_settings"
    private const val KEY_THEME = "theme"
    private const val KEY_READ_RECEIPTS = "send_read_receipts"
}

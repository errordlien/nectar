package app.nectar.desktop

import app.nectar.core.matrix.settings.SettingName
import app.nectar.core.matrix.settings.SyncedSettings
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn

enum class ThemeMode(val id: String, val label: String) {
    System("system", "Follow Windows"),
    Light("light", "Light"),
    Dark("dark", "Dark"),
    ;

    companion object {
        /** Anything else is the default. */
        fun of(id: Any?): ThemeMode = entries.firstOrNull { it.id == id } ?: System
    }
}

data class GeneralSettings(
    /** Keep the settings in [synced] the same on the person's other devices. */
    val syncSettings: Boolean = true,
    val theme: ThemeMode = ThemeMode.System,
    /** Turn typed emoticons like :P or :) into emoji in the composer. */
    val autoEmoji: Boolean = true,
    /** Tell others when you've read their messages. Off = private receipts. */
    val sendReadReceipts: Boolean = true,
) {
    /** What syncs, as in the shared format. Null is the default. */
    fun synced(): Map<SettingName, Any?> = mapOf(
        SettingName.THEME to theme.id.takeIf { theme != ThemeMode.System },
        SettingName.AUTO_EMOJI to false.takeIf { !autoEmoji },
        SettingName.READ_RECEIPTS to false.takeIf { !sendReadReceipts },
    )

    /** With a setting changed on another device. What can't be used becomes the default. */
    fun with(name: SettingName, value: Any?): GeneralSettings = when (name) {
        SettingName.THEME -> copy(theme = ThemeMode.of(value))
        SettingName.AUTO_EMOJI -> copy(autoEmoji = value as? Boolean ?: true)
        SettingName.READ_RECEIPTS -> copy(sendReadReceipts = value as? Boolean ?: true)
        else -> this
    }
}

/** The part of [DesktopPrefs] that follows the person's Matrix account. */
class DesktopPrefsSync(scope: CoroutineScope) : SyncedSettings {
    override val enabled: StateFlow<Boolean> =
        DesktopPrefs.general.map { it.syncSettings }.stateIn(scope, SharingStarted.Eagerly, DesktopPrefs.general.value.syncSettings)

    override val changes: Flow<*> = DesktopPrefs.general

    override fun current(): Map<SettingName, Any?> = DesktopPrefs.general.value.synced()

    override fun apply(changes: Map<SettingName, Any?>): Map<SettingName, Any?> =
        DesktopPrefs.update { changes.entries.fold(it) { s, (name, value) -> s.with(name, value) } }.synced()
}

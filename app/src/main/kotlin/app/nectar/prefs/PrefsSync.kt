package app.nectar.prefs

import app.nectar.core.matrix.settings.SettingName
import app.nectar.core.matrix.settings.SyncedSettings
import app.nectar.translation.MessageTranslator
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn

/** The part of [prefs] that follows the person's Matrix account. */
class PrefsSync(private val prefs: AppPrefs, scope: CoroutineScope) : SyncedSettings {
    override val enabled: StateFlow<Boolean> =
        prefs.state.map { it.syncSettings }.stateIn(scope, SharingStarted.Eagerly, prefs.state.value.syncSettings)

    override val changes: Flow<*> = prefs.state

    override fun current(): Map<SettingName, Any?> = prefs.state.value.synced()

    override fun apply(changes: Map<SettingName, Any?>): Map<SettingName, Any?> = prefs.update { old ->
        changes.entries.fold(old) { p, (name, value) -> p.with(name, value, MessageTranslator.supported) }
    }.synced()
}

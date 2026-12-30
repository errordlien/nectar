package app.nectar.core.matrix.settings

import app.nectar.core.matrix.AppState
import app.nectar.core.matrix.MatrixSession
import app.nectar.core.matrix.accounts.AccountSlot
import app.nectar.core.matrix.accounts.Accounts
import java.io.File
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch

/**
 * The account the app's settings sync with. They're the same for the whole
 * app, so with several accounts it's the one that has been signed in longest.
 * Null while that isn't known, or with nobody signed in.
 */
@OptIn(ExperimentalCoroutinesApi::class)
val Accounts.forSettings: Flow<AccountSlot?>
    get() = slots.flatMapLatest { all ->
        combine(all.map { it.state }) { states ->
            // One that's still starting counts, or a quicker one would take its place.
            val first = states.indexOfFirst { it !is AppState.LoggedOut }
            all.getOrNull(first)?.takeIf { states[first] is AppState.LoggedIn }
        }
    }.distinctUntilChanged()

/** Keeps [settings] in step with [forSettings], until it's cancelled. */
@OptIn(ExperimentalCoroutinesApi::class)
suspend fun Accounts.syncSettings(settings: SyncedSettings, file: File): Unit = coroutineScope {
    launch { signedOut.collect { SettingsSync.forget(file, it.userId) } }
    val session: Flow<MatrixSession?> = forSettings.flatMapLatest { it?.session ?: flowOf(null) }
    combine(settings.enabled, session, ::Pair).collectLatest { (on, session) ->
        when {
            !on -> SettingsSync.forget(file)
            session != null -> SettingsSync(session.userId, settings, session.settings, file).run()
        }
    }
}

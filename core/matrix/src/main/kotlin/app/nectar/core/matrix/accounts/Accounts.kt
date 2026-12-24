package app.nectar.core.matrix.accounts

import app.nectar.core.matrix.AppState
import app.nectar.core.matrix.MatrixSession
import app.nectar.core.matrix.SessionController
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/** A place for one Matrix account: signed in, or with its sign-in screen open. */
class AccountSlot(
    /** Names its saved session on this device. Says nothing about whose it is. */
    val id: String,
    val controller: SessionController,
    val state: StateFlow<AppState> = controller.state,
) {
    val session: StateFlow<MatrixSession?> get() = controller.session

    /** Null while signed out or starting. */
    val userId: String? get() = (state.value as? AppState.LoggedIn)?.userId
}

/** An account that has just signed out. */
data class SignedOutAccount(val slotId: String, val userId: String)

/**
 * Every Matrix account signed in on this device. They all stay connected, so
 * messages and calls arrive for each; [current] is the one on screen.
 *
 * There's always at least one slot: with nobody signed in, it shows the
 * sign-in screen.
 */
class Accounts(
    private val scope: CoroutineScope,
    /** Ids with a saved session, oldest first. */
    saved: List<String>,
    /** The account that was on screen last. */
    lastCurrent: String?,
    private val rememberCurrent: (String) -> Unit,
    private val newId: () -> String = { System.currentTimeMillis().toString(36) },
    /** Makes a slot. `mayUse` says whether a user id may sign in there. */
    private val create: (slotId: String, mayUse: (String) -> Boolean) -> AccountSlot,
) {
    private val _slots: MutableStateFlow<List<AccountSlot>>
    val slots: StateFlow<List<AccountSlot>>

    private val _current: MutableStateFlow<AccountSlot>
    val current: StateFlow<AccountSlot>

    private val _signedOut = MutableSharedFlow<SignedOutAccount>(extraBufferCapacity = 16)

    /** Each account as it signs out, to clean up after it. */
    val signedOut: SharedFlow<SignedOutAccount> = _signedOut.asSharedFlow()

    /** Where cancelling a new sign-in goes back to. */
    private var before: String? = null

    init {
        val first = saved.ifEmpty { listOf(FIRST) }.map(::open)
        _slots = MutableStateFlow(first)
        slots = _slots.asStateFlow()
        _current = MutableStateFlow(first.firstOrNull { it.id == lastCurrent } ?: first.first())
        current = _current.asStateFlow()
        first.forEach { watch(it, restoring = true) }
    }

    private fun open(id: String): AccountSlot =
        create(id) { userId -> slots.value.none { it.id != id && it.userId == userId } }

    /** Puts an account on screen. */
    @Synchronized
    fun select(slotId: String) {
        val slot = _slots.value.firstOrNull { it.id == slotId } ?: return
        _current.value = slot
        if (slot.userId != null) rememberCurrent(slot.id)
    }

    /** Opens the sign-in screen for another account, and returns its slot. */
    @Synchronized
    fun add(): AccountSlot {
        val open = _slots.value.firstOrNull { it.state.value is AppState.LoggedOut }
        if (_current.value !== open) before = _current.value.id
        val slot = open ?: this.open(newId()).also {
            _slots.value += it
            watch(it, restoring = false)
        }
        _current.value = slot
        return slot
    }

    /** Whether the sign-in screen on show can be left for an account that's signed in. */
    fun canCancelAdd(): Boolean = _slots.value.any { it.userId != null }

    /** Leaves the sign-in screen without signing in. */
    @Synchronized
    fun cancelAdd() {
        val slot = _current.value
        if (slot.userId != null || !canCancelAdd()) return
        slot.controller.abandonLogin()
        drop(slot)
    }

    private fun drop(slot: AccountSlot) {
        val rest = _slots.value.filter { it !== slot }
        if (rest.isEmpty()) return
        // First off the screen, so nothing shows a slot that's gone.
        if (_current.value === slot) {
            val next = rest.firstOrNull { it.id == before && it.userId != null } ?: rest.firstOrNull { it.userId != null } ?: rest.first()
            _current.value = next
            if (next.userId != null) rememberCurrent(next.id)
        }
        _slots.value = rest
    }

    private fun watch(slot: AccountSlot, restoring: Boolean) {
        scope.launch {
            // A saved session that can't be opened: no sign-in screen for it while others work.
            if (restoring && slot.state.first { it !is AppState.Loading } is AppState.LoggedOut) {
                started()
                synchronized(this@Accounts) { if (canCancelAdd() && slot.userId == null) drop(slot) }
            }
            var userId: String? = null
            slot.state.collect { state ->
                when (state) {
                    is AppState.LoggedIn -> if (userId == null) {
                        userId = state.userId
                        if (_current.value === slot) rememberCurrent(slot.id)
                    }
                    is AppState.LoggedOut -> userId?.let { was ->
                        userId = null
                        // With other accounts signed in, there's no reason to ask for this one again.
                        synchronized(this@Accounts) { if (canCancelAdd()) drop(slot) }
                        _signedOut.emit(SignedOutAccount(slot.id, was))
                    }
                    AppState.Loading -> Unit
                }
            }
        }
    }

    /** The slot [userId] is signed in to, if it has started. */
    fun find(userId: String): AccountSlot? = _slots.value.firstOrNull { it.userId == userId }

    fun slot(id: String?): AccountSlot? = _slots.value.firstOrNull { it.id == id }

    /** Like [find], but waits for the saved accounts to start first (a notification can start the app). */
    suspend fun await(userId: String, timeoutMillis: Long = START_WAIT_MS): AccountSlot? {
        find(userId)?.let { return it }
        withTimeoutOrNull(timeoutMillis) { started() }
        return find(userId)
    }

    /** Waits until every saved account is signed in again (or turned out not to be). */
    suspend fun started() = _slots.value.forEach { slot -> slot.state.first { it !is AppState.Loading } }

    /** The session of [userId], once it's up; null if they aren't signed in or it takes too long. */
    suspend fun awaitSession(userId: String, timeoutMillis: Long = START_WAIT_MS): MatrixSession? =
        withTimeoutOrNull(timeoutMillis) { await(userId, timeoutMillis)?.session?.filterNotNull()?.first() }

    /** The account that has [roomId], when nothing says which: the one on screen if it does. */
    suspend fun whoHas(roomId: String): AccountSlot? {
        withTimeoutOrNull(START_WAIT_MS) { started() }
        val signedIn = _slots.value.filter { it.userId != null }
        if (signedIn.size <= 1) return signedIn.firstOrNull()
        val order = signedIn.sortedByDescending { it === _current.value }
        return order.firstOrNull { slot ->
            withTimeoutOrNull(START_WAIT_MS) { slot.session.filterNotNull().first() }?.hasRoom(roomId) == true
        } ?: order.first()
    }

    /** True while at least one account is signed in, null until that's known. */
    @OptIn(ExperimentalCoroutinesApi::class)
    val anySignedIn: Flow<Boolean?> = slots.flatMapLatest { all ->
        combine(all.map { it.state }) { states ->
            when {
                states.any { it is AppState.LoggedIn } -> true
                states.any { it is AppState.Loading } -> null
                else -> false
            }
        }
    }

    /** Runs [block] for every account, those added later too, until it's removed. */
    suspend fun forEach(block: suspend CoroutineScope.(AccountSlot) -> Unit): Unit = coroutineScope {
        val running = HashMap<AccountSlot, Job>()
        slots.collect { now ->
            running.keys.filter { it !in now }.forEach { running.remove(it)?.cancel() }
            now.filter { it !in running }.forEach { slot -> running[slot] = launch { block(slot) } }
        }
    }

    companion object {
        /** The slot every install starts with. Its files keep the names they had before there were others. */
        const val FIRST = "main"
        private const val START_WAIT_MS = 20_000L
    }
}

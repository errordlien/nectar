package app.nectar.core.matrix.profiles

import app.nectar.core.matrix.MatrixSession
import app.nectar.core.matrix.accounts.AccountSlot
import app.nectar.core.matrix.accounts.Accounts
import app.nectar.core.matrix.accounts.ChatKey
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.withTimeoutOrNull

/** One line of the profile switcher. */
data class ProfileEntry(
    val slotId: String,
    /** The Matrix account it's in. */
    val userId: String,
    val profile: Profile,
    /** Its name, or the account's until it has one. */
    val title: String,
    val avatarUrl: String?,
    /** On screen now. */
    val isCurrent: Boolean,
)

/** Every profile of every Matrix account on this device, as one list to pick from. */
class ProfileSwitcher(
    private val accounts: Accounts,
    /** Keeps the name picked for a new account until it has signed in; null forgets it. */
    private val loadPending: (slotId: String) -> String?,
    private val savePending: (slotId: String, pending: String?) -> Unit,
) {
    @OptIn(ExperimentalCoroutinesApi::class)
    val entries: Flow<List<ProfileEntry>> = combine(accounts.slots, accounts.current) { slots, current -> slots to current }
        .flatMapLatest { (slots, current) ->
            combine(slots.map { slot -> entriesOf(slot, slot === current) }) { it.toList().flatten() }
        }

    @OptIn(ExperimentalCoroutinesApi::class)
    private fun entriesOf(slot: AccountSlot, onScreen: Boolean): Flow<List<ProfileEntry>> =
        combine(slot.state, slot.session) { _, session -> session }.flatMapLatest { session ->
            val userId = slot.userId
            when {
                userId == null -> flowOf(emptyList())
                // Still starting: it can be switched to all the same.
                session == null -> flowOf(listOf(ProfileEntry(slot.id, userId, ProfileSet.DEFAULT, userId, null, onScreen)))
                else -> combine(session.profiles.view, session.account.profile) { view, account ->
                    view.set.profiles.map {
                        ProfileEntry(slot.id, userId, it, it.name.ifBlank { account.name }, account.avatarUrl, onScreen && it.id == view.profile.id)
                    }
                }
            }
        }

    /** Puts a profile on screen, and its account with it. */
    fun select(entry: ProfileEntry) {
        val slot = accounts.slot(entry.slotId) ?: return
        slot.session.value?.selectProfile(entry.profile.id)
        accounts.select(slot.id)
    }

    /**
     * Puts the chat's account on screen, and a profile that shows it: the
     * account's active one if it does. Null if the account isn't signed in.
     */
    suspend fun reveal(chat: ChatKey): String? {
        val slot = accounts.await(chat.accountId) ?: return null
        val session = accounts.awaitSession(chat.accountId)
        val profileId = session?.let { reveal(it, chat.roomId) }
        accounts.select(slot.id)
        return profileId
    }

    private suspend fun reveal(session: MatrixSession, roomId: String): String {
        val active = session.profiles.view.value.profile.id
        val showing = session.profilesFor(roomId).map { it.id }
        if (active in showing || showing.isEmpty()) return active
        session.selectProfile(showing.first())
        // The screens follow this, and the chat is opened on them.
        withTimeoutOrNull(1_000) { session.profiles.view.first { it.profile.id == showing.first() } }
        return showing.first()
    }

    /** Which profile a chat's notification is for. Null when there's only one, or several show it. */
    suspend fun labelFor(chat: ChatKey): String? {
        val signedIn = accounts.slots.value.filter { it.userId != null }
        val session = signedIn.firstOrNull { it.userId == chat.accountId }?.session?.value ?: return null
        val all = session.profiles.view.value.set.profiles
        if (signedIn.size <= 1 && all.size <= 1) return null
        val profile = (if (all.size == 1) all else session.profilesFor(chat.roomId)).singleOrNull() ?: return null
        return profile.name.ifBlank { session.account.profile.value.name }
    }

    /** Opens the sign-in screen for a profile with a Matrix account of its own. */
    fun addWithNewAccount(name: String, color: Int) {
        savePending(accounts.add().id, "$color|${name.trim()}")
    }

    /** The name picked for the sign-in screen on show. */
    fun pendingName(slotId: String): String? = loadPending(slotId)?.substringAfter('|')?.ifBlank { null }

    /** Goes back to where [addWithNewAccount] was called. */
    fun cancelAdd() {
        val slot = accounts.current.value
        accounts.cancelAdd()
        if (accounts.current.value !== slot) savePending(slot.id, null)
    }

    /** Gives new accounts' first profiles the names picked for them. Runs until it's cancelled. */
    suspend fun nameNewAccounts() = accounts.forEach { slot ->
        slot.session.filterNotNull().collect { session ->
            val pending = loadPending(slot.id) ?: return@collect
            // The first sync brings the profiles the account may already have, which win.
            session.rooms.everyProfile.first { it.loaded }
            runCatching { session.profiles.nameFirst(pending.substringAfter('|'), pending.substringBefore('|').toIntOrNull() ?: 0) }
                .onSuccess { savePending(slot.id, null) }
        }
    }
}

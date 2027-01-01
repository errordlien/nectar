package app.nectar.core.matrix.honeycomb

import app.nectar.core.matrix.contacts.BridgeLookup
import app.nectar.core.matrix.contacts.BridgeLookup.Lookup
import app.nectar.core.matrix.contacts.Identifiers
import app.nectar.core.matrix.contacts.PortalLink
import app.nectar.core.matrix.profiles.BridgeSpaces
import app.nectar.core.matrix.profiles.BridgedAccount
import app.nectar.core.matrix.rooms.RoomListRepository
import app.nectar.core.matrix.rooms.RoomSummary
import java.io.IOException
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import org.matrix.rustcomponents.sdk.Client
import org.matrix.rustcomponents.sdk.Membership

/** A chat that an account you've signed out of left behind. */
data class LeftoverChat(
    val room: RoomSummary,
    /** One of the same bridge's current chats has this name or number. */
    val hasCurrent: Boolean,
)

/** What one old account left behind. */
data class LeftoverAccount(
    val key: String,
    val networkName: String,
    /** The bridge's id for the account; null if the chats don't say. */
    val loginId: String?,
    /** Most recent first. */
    val chats: List<LeftoverChat>,
    /** Spaces the bridge kept for the account. */
    val spaceIds: List<String>,
    /** Why these might still be in use; null if the bridge itself says the account is gone. */
    val doubt: Doubt?,
) {
    enum class Doubt {
        /** Honeycomb doesn't run this bridge, so there's nobody to ask. */
        UnknownBridge,

        /** The bridge can't say which chats its accounts have, or these don't say which account they're from. */
        UnknownAccount,
    }
}

data class Leftovers(
    /** Most chats first. */
    val accounts: List<LeftoverAccount>,
    /** Bridges that didn't answer. What they may have left behind isn't in [accounts]. */
    val unreachable: List<String>,
    /** Chats the server wouldn't tell about just now. */
    val unchecked: Int,
)

/**
 * Chats from bridge accounts you're signed out of. Connecting an account as a
 * new one, rather than signing the old one in again, makes a bridge start over
 * with new chats. The old ones stay, and never get another message.
 *
 * A chat only counts as left behind if no bridge that claims it has you signed
 * in with the account it came from, and it's in none of your accounts' spaces.
 */
class LeftoverChats internal constructor(
    /** Your server's name. Rooms bridged by someone else's server are never yours to clean up. */
    private val ownServer: String,
    private val bridges: suspend () -> List<HoneycombBridge>,
    private val whoami: suspend (bridge: String) -> BridgeWhoami,
    private val links: suspend (roomId: String) -> Lookup<List<PortalLink>>,
    private val spaces: BridgeSpaces,
    private val joinedChats: suspend () -> List<RoomSummary>,
    private val leave: suspend (roomId: String) -> Unit,
    private val scope: CoroutineScope,
) {
    internal constructor(client: Client, honeycomb: Honeycomb, lookup: BridgeLookup, rooms: RoomListRepository, scope: CoroutineScope) : this(
        ownServer = client.userId().substringAfter(':'),
        bridges = honeycomb::bridges,
        whoami = honeycomb::whoami,
        links = lookup::portalLinks,
        spaces = BridgeSpaces(client, lookup),
        joinedChats = {
            rooms.summaries(client.rooms().mapNotNull { room -> room.use { if (it.membership() == Membership.JOINED && !it.isSpace()) it.id() else null } })
        },
        leave = { id ->
            (client.getRoom(id) ?: throw IOException("Nectar doesn't have this chat any more")).use { room ->
                room.leave()
                try {
                    // Only stops the server from listing it as a chat you've left.
                    room.forget()
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                }
            }
        },
        scope = scope,
    )

    /** Looks for them. [onProgress] gets how many chats are checked, of how many. Throws if the server or Honeycomb can't be asked. */
    suspend fun find(onProgress: (done: Int, of: Int) -> Unit = { _, _ -> }): Leftovers {
        val unreachable = ArrayList<String>()
        val answers = bridges().mapNotNull { bridge ->
            try {
                whoami(bridge.id).also { if (it.bridgeBot == null) unreachable += bridge.title }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                unreachable += bridge.title
                null
            }
        }
        val bots = answers.mapNotNullTo(HashSet()) { it.bridgeBot }
        val signedIn = answers.flatMap { it.accounts }.mapNotNullTo(HashSet()) { it.sourceKey }

        // The chats in your accounts' spaces are in use, whatever they say
        // themselves: a bridge update can change an account's id.
        val inUse = HashMap<String, String>() // chat to bridge bot
        val withoutSpace = HashSet<String>()
        answers.forEach { answer ->
            val bot = answer.bridgeBot ?: return@forEach
            answer.accounts.forEach { account ->
                if (account.spaceRoom == null) {
                    withoutSpace += bot
                } else {
                    val inside = spaces.chatsIn(account.spaceRoom) ?: throw IOException(NO_ANSWER)
                    // You left the space, or it's only just been made.
                    if (inside.isEmpty()) withoutSpace += bot
                    inside.forEach { inUse[it] = bot }
                }
            }
        }
        val currentSpaces = answers.flatMap { it.accounts }.mapNotNullTo(HashSet()) { it.spaceRoom }
        val oldSpaces = (spaces.accountSpaces() ?: throw IOException(NO_ANSWER))
            .filterKeys { it !in signedIn }
            .mapValues { (_, ids) -> ids.filter { it !in currentSpaces } }

        val chats = joinedChats().filter { !it.isInvite }
        val toCheck = chats.filter { it.roomId !in inUse }
        var done = 0
        onProgress(0, toCheck.size)
        val permits = Semaphore(CONCURRENCY)
        val answered = coroutineScope {
            toCheck.map { room ->
                async {
                    val result = permits.withPermit { links(room.roomId) }
                    synchronized(permits) { onProgress(++done, toCheck.size) }
                    room to result
                }
            }.awaitAll()
        }

        val old = LinkedHashMap<String, MutableList<Pair<RoomSummary, PortalLink>>>()
        answered.forEach { (room, result) ->
            val claims = (result as? Lookup.Found)?.value.orEmpty()
            val current = claims.firstOrNull { it.loginId != null && key(it) in signedIn }
            val strange = claims.firstOrNull { it.bridgeBot !in bots }
            when {
                claims.isEmpty() -> Unit
                current != null -> inUse[room.roomId] = current.bridgeBot
                claims.any { it.bridgeBot.substringAfter(':') != ownServer } -> Unit
                // One of the bridges that didn't answer may still be using it.
                strange != null && unreachable.isNotEmpty() -> Unit
                // Filed under the claim there's most doubt about.
                else -> (strange ?: claims.firstOrNull { it.loginId == null } ?: claims.first()).let { old.getOrPut(key(it)) { ArrayList() } += room to it }
            }
        }

        val currentNames = HashMap<String, MutableSet<String>>()
        chats.forEach { room -> inUse[room.roomId]?.let { bot -> currentNames.getOrPut(bot) { HashSet() } += nameKey(room.name) } }
        val accounts = old.map { (key, found) ->
            val link = found.first().second
            LeftoverAccount(
                key = key,
                networkName = link.networkName.ifBlank { link.bridgeBot },
                loginId = link.loginId,
                chats = found.map { (room, _) -> LeftoverChat(room, nameKey(room.name) in currentNames[link.bridgeBot].orEmpty()) }
                    .sortedByDescending { it.room.lastMessageTimestampMillis ?: 0 },
                spaceIds = oldSpaces[key].orEmpty(),
                doubt = when {
                    link.bridgeBot !in bots -> LeftoverAccount.Doubt.UnknownBridge
                    link.loginId == null || link.bridgeBot in withoutSpace -> LeftoverAccount.Doubt.UnknownAccount
                    else -> null
                },
            )
        }
        return Leftovers(accounts.sortedByDescending { it.chats.size }, unreachable, answered.count { it.second == Lookup.Failed })
    }

    /**
     * Leaves [chats] of [account], and its spaces if that's all of them. They
     * can't be opened again. Carries on if the screen that asked is closed.
     * Returns the ones that couldn't be left.
     */
    suspend fun remove(account: LeftoverAccount, chats: Collection<LeftoverChat>, onProgress: (done: Int) -> Unit = {}): List<LeftoverChat> = scope.async {
        val failed = ArrayList<LeftoverChat>()
        chats.forEachIndexed { i, chat ->
            if (!tryLeave(chat.room.roomId)) failed += chat
            onProgress(i + 1)
        }
        if (failed.isEmpty() && chats.size == account.chats.size) account.spaceIds.forEach { tryLeave(it) }
        failed
    }.await()

    private suspend fun tryLeave(roomId: String): Boolean = try {
        leave(roomId)
        true
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        false
    }

    private fun key(link: PortalLink) = BridgedAccount.key(link.bridgeBot, link.loginId.orEmpty())

    internal companion object {
        private const val CONCURRENCY = 4
        private const val NO_ANSWER = "Your server didn't answer. Try again in a moment."
        private const val LOCAL_DIGITS = 8

        /** The same for "0400 000 000" and "+61 400 000 000", and for names that only differ in case or accents. */
        fun nameKey(name: String): String {
            val digits = name.filter { it.isDigit() }
            if (digits.length >= LOCAL_DIGITS && name.none { it.isLetter() }) return digits.takeLast(LOCAL_DIGITS)
            return Identifiers.name(name) ?: name.trim().lowercase()
        }
    }
}

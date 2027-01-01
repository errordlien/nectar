package app.nectar.core.matrix.profiles

import app.nectar.core.matrix.contacts.BridgeLookup
import app.nectar.core.matrix.contacts.BridgeLookup.Lookup
import app.nectar.core.matrix.contacts.Network
import org.matrix.rustcomponents.sdk.Client
import org.matrix.rustcomponents.sdk.Membership

/** What a bridge says about the space it keeps one account's chats in. */
internal data class AccountSpace(val bridgeBot: String, val loginId: String, val network: Network, val networkName: String)

/** A space you're in. */
internal data class JoinedSpace(val roomId: String, val name: String)

/**
 * Finds out which bridged account each chat belongs to.
 *
 * mautrix bridges keep a space for every account you sign in ("WhatsApp
 * (+61 400 000 000)", on by default) with that account's chats in it, some
 * inside further spaces, such as WhatsApp communities.
 */
internal class BridgeSpaces(
    private val joinedSpaces: suspend () -> List<JoinedSpace>,
    private val accountSpace: suspend (roomId: String) -> Lookup<AccountSpace>,
    private val children: suspend (roomId: String) -> Lookup<Set<String>>,
) {
    constructor(client: Client, lookup: BridgeLookup) : this(
        joinedSpaces = {
            client.rooms().mapNotNull { room ->
                room.use {
                    if (it.membership() != Membership.JOINED || !it.isSpace()) null else JoinedSpace(it.id(), it.displayName().orEmpty())
                }
            }
        },
        accountSpace = lookup::accountSpace,
        children = lookup::spaceChildren,
    )

    /** Null if the server couldn't be asked: what was known before still stands. */
    suspend fun find(): ChatSources? {
        val spaces = joinedSpaces()
        val ids = spaces.mapTo(HashSet()) { it.roomId }
        val accounts = spaces.mapNotNull { space ->
            val info = when (val result = accountSpace(space.roomId)) {
                is Lookup.Found -> result.value
                Lookup.None -> return@mapNotNull null
                Lookup.Failed -> return null
            }
            BridgedAccount(
                key = BridgedAccount.key(info.bridgeBot, info.loginId),
                network = info.network,
                networkName = info.networkName,
                name = accountName(space.name, info),
                roomIds = chatsIn(space.roomId, ids) ?: return null,
            )
        }
        // Signed out and in again, a bridge may have left an older space behind.
        return ChatSources(accounts.groupBy { it.key }.map { (_, same) -> same.last().copy(roomIds = same.flatMapTo(LinkedHashSet()) { it.roomIds }) })
    }

    /** The spaces of bridged accounts you're in, by [BridgedAccount.key], or null if the server couldn't be asked. */
    suspend fun accountSpaces(): Map<String, List<String>>? {
        val found = LinkedHashMap<String, MutableList<String>>()
        joinedSpaces().forEach { space ->
            when (val result = accountSpace(space.roomId)) {
                is Lookup.Found -> found.getOrPut(BridgedAccount.key(result.value.bridgeBot, result.value.loginId)) { ArrayList() } += space.roomId
                Lookup.None -> Unit
                Lookup.Failed -> return null
            }
        }
        return found
    }

    /** The chats in [space], however deep, or null if the server couldn't be asked. */
    suspend fun chatsIn(space: String): Set<String>? = chatsIn(space, joinedSpaces().mapTo(HashSet()) { it.roomId })

    private suspend fun chatsIn(space: String, spaces: Set<String>): Set<String>? {
        val chats = LinkedHashSet<String>()
        val seen = hashSetOf(space)
        val open = ArrayDeque(listOf(space))
        while (open.isNotEmpty()) {
            when (val result = children(open.removeFirst())) {
                is Lookup.Found -> result.value.forEach { if (it !in spaces) chats += it else if (seen.add(it)) open += it }
                Lookup.None -> Unit
                Lookup.Failed -> return null
            }
        }
        return chats
    }

    internal companion object {
        /** The space is called "WhatsApp (+61 400 000 000)". */
        fun accountName(spaceName: String, info: AccountSpace): String {
            val prefix = "${info.networkName} ("
            return if (spaceName.startsWith(prefix) && spaceName.endsWith(")")) {
                spaceName.removePrefix(prefix).removeSuffix(")").ifBlank { info.loginId }
            } else {
                spaceName.ifBlank { info.loginId }
            }
        }
    }
}

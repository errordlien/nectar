package app.nectar.core.matrix.profiles

import app.nectar.core.matrix.contacts.Network
import app.nectar.core.matrix.honeycomb.objects
import app.nectar.core.matrix.honeycomb.optStringOrNull
import app.nectar.core.matrix.rooms.RoomSummary
import org.json.JSONArray
import org.json.JSONObject

/** One account signed in on a bridge, such as one of your WhatsApp numbers, and its chats. */
data class BridgedAccount(
    val key: String,
    val network: Network,
    /** What the bridge calls the network; also for ones Nectar doesn't know. */
    val networkName: String,
    /** The number or name it's signed in as. */
    val name: String,
    val roomIds: Set<String>,
) {
    companion object {
        /** [loginId] is the bridge's own id for the account. */
        fun key(bridgeBot: String, loginId: String) = "$bridgeBot|$loginId"
    }
}

/** Something a profile can show or leave out: a bridged account, a whole network, or your Matrix chats. */
data class ChatSource(val key: String, val network: Network, val title: String, val detail: String?)

/** Tells where a chat comes from. */
data class ChatSources(val accounts: List<BridgedAccount> = emptyList()) {

    private val byRoom: Map<String, List<String>> = buildMap<String, MutableList<String>> {
        accounts.forEach { account -> account.roomIds.forEach { getOrPut(it) { ArrayList() } += account.key } }
    }

    fun isMapped(roomId: String): Boolean = roomId in byRoom

    /**
     * Where [room] comes from. Several for a group that more than one of your
     * accounts is in, and for a chat whose account isn't known (yet): it could
     * be any of that network's.
     */
    fun of(room: RoomSummary, ownUserId: String): List<String> =
        byRoom[room.roomId] ?: ofNetwork(Network.forRoom(room, ownUserId))

    private fun ofNetwork(network: Network?): List<String> {
        if (network == null) return listOf(MATRIX)
        return accounts.filter { it.network == network }.map { it.key }.ifEmpty { listOf(networkKey(network)) }
    }

    /** Everything there is to choose from, given the chats in [rooms]. */
    fun list(rooms: Collection<RoomSummary>, ownUserId: String): List<ChatSource> {
        val bridged = accounts.map { ChatSource(it.key, it.network, it.networkName, it.name.ifBlank { null }) }
        val networks = rooms.filter { !isMapped(it.roomId) }
            .mapNotNullTo(LinkedHashSet()) { Network.forRoom(it, ownUserId) }
            .filter { network -> accounts.none { it.network == network } }
            .map { ChatSource(networkKey(it), it, it.label, "Every account") }
        return listOf(ChatSource(MATRIX, Network.Matrix, "Matrix", "Chats that aren't bridged")) +
            (bridged + networks).sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { "${it.title} ${it.detail}" })
    }

    fun encode(): JSONArray = JSONArray(
        accounts.map {
            JSONObject().put("key", it.key).put("network", it.network.name).put("networkName", it.networkName)
                .put("name", it.name).put("rooms", JSONArray(it.roomIds))
        },
    )

    companion object {
        /** Chats on Matrix itself. */
        const val MATRIX = "matrix"

        /** Every chat of a network whose bridge doesn't say which account a chat belongs to. */
        fun networkKey(network: Network) = "network:${network.name}"

        fun decode(array: JSONArray?): ChatSources = ChatSources(
            array.objects().mapNotNull { o ->
                BridgedAccount(
                    key = o.optStringOrNull("key") ?: return@mapNotNull null,
                    network = Network.entries.firstOrNull { it.name == o.optString("network") } ?: Network.Unknown,
                    networkName = o.optString("networkName"),
                    name = o.optString("name"),
                    roomIds = o.optJSONArray("rooms").strings().toSet(),
                )
            },
        )
    }
}

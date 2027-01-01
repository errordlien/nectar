package app.nectar.core.matrix.contacts

import app.nectar.core.matrix.profiles.AccountSpace
import app.nectar.core.matrix.timeline.ReactionRules
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URI
import java.net.URLEncoder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import org.matrix.rustcomponents.sdk.Client

/** What a bridge ghost's global profile says about it (bridgev2 extra profile fields). */
data class GhostProfile(
    val displayName: String?,
    val avatarUrl: String?,
    val network: Network?,
    val identifiers: Set<String>,
    val isBot: Boolean,
)

/** A portal room's `m.bridge` / `uk.half-shot.bridge` state (MSC2346). */
data class RoomBridge(val network: Network, val channelId: String?)

/** One bridge's claim on a room, from its `m.bridge` state. */
data class PortalLink(
    val bridgeBot: String,
    /** The bridge's id for the account of yours the chat came from. Null for chats its accounts share, and from older bridges. */
    val loginId: String?,
    val networkName: String,
)

/**
 * A bridge's space. [account] is set when it holds every chat of one account
 * you signed in, and says which; null for a group on the network.
 */
internal data class SpaceBridge(val network: Network, val account: String?) {
    companion object {
        /** What a space made by [creator] is, going by that alone; null if that isn't a bridge's bot. */
        fun madeBy(creator: String, ownServer: String): SpaceBridge? =
            if (splitUserId(creator)?.second != ownServer) null else Network.botNetwork(creator)?.let { SpaceBridge(it, creator) }
    }
}

/**
 * Reads bridge metadata the SDK doesn't expose: custom profile fields and
 * custom room state (sliding sync only stores the state types it asked for).
 * Plain client-server API calls with the session's access token.
 *
 * Results: a value, [Lookup.None] (asked, server has nothing; cache it), or
 * [Lookup.Failed] (network/auth trouble; try again later).
 */
internal class BridgeLookup(private val client: Client) {

    sealed interface Lookup<out T> {
        data class Found<T>(val value: T) : Lookup<T>
        data object None : Lookup<Nothing>
        data object Failed : Lookup<Nothing>
    }

    suspend fun profile(userId: String): Lookup<GhostProfile> =
        get("/_matrix/client/v3/profile/${encode(userId)}") { body -> parseProfile(JSONObject(body)) }

    suspend fun roomBridge(roomId: String): Lookup<RoomBridge> =
        get("/_matrix/client/v3/rooms/${encode(roomId)}/state") { body -> parseRoomBridge(JSONArray(body)) }

    /** Every bridge that says [roomId] is one of its chats; empty if none does. */
    suspend fun portalLinks(roomId: String): Lookup<List<PortalLink>> =
        get("/_matrix/client/v3/rooms/${encode(roomId)}/state") { body -> parsePortalLinks(JSONArray(body)) }

    /** Whether the bridge of [roomId] says it passes "@room" on; [Lookup.None] if it doesn't say. */
    suspend fun everyoneMention(roomId: String): Lookup<Boolean> =
        get("/_matrix/client/v3/rooms/${encode(roomId)}/state") { body -> parseEveryoneMention(JSONArray(body)) }

    /** Which reactions the bridge of [roomId] passes on; [Lookup.None] if it doesn't say, or there's no bridge. */
    suspend fun reactionRules(roomId: String): Lookup<ReactionRules> =
        get("/_matrix/client/v3/rooms/${encode(roomId)}/state") { body -> parseReactionRules(JSONArray(body)) }

    /** Whether the bridge of [roomId] says it passes threads on; [Lookup.None] if it doesn't say. */
    suspend fun threads(roomId: String): Lookup<Boolean> =
        get("/_matrix/client/v3/rooms/${encode(roomId)}/state") { body -> parseThreads(JSONArray(body)) }

    /** Whether [roomId] is the space a bridge keeps one of your accounts' chats in. */
    suspend fun accountSpace(roomId: String): Lookup<AccountSpace> =
        get("/_matrix/client/v3/rooms/${encode(roomId)}/state/m.bridge") { body -> parseAccountSpace(JSONObject(body)) }

    /** What the space [roomId] is to the bridge that made it; [Lookup.None] for anyone else's. */
    suspend fun spaceBridge(roomId: String, ownServer: String): Lookup<SpaceBridge> =
        get("/_matrix/client/v3/rooms/${encode(roomId)}/state") { body -> parseSpaceBridge(JSONArray(body), ownServer) }

    /** The rooms and spaces directly in the space [roomId]. */
    suspend fun spaceChildren(roomId: String): Lookup<Set<String>> =
        get("/_matrix/client/v3/rooms/${encode(roomId)}/state") { body -> parseSpaceChildren(JSONArray(body)) }

    private suspend fun <T> get(path: String, parse: (String) -> T?): Lookup<T> = withContext(Dispatchers.IO) {
        val session = try {
            client.session()
        } catch (_: Exception) {
            return@withContext Lookup.Failed
        }
        val connection = try {
            URI(session.homeserverUrl.trimEnd('/') + path).toURL().openConnection() as HttpURLConnection
        } catch (_: Exception) {
            return@withContext Lookup.Failed
        }
        try {
            connection.connectTimeout = TIMEOUT_MS
            connection.readTimeout = TIMEOUT_MS
            connection.setRequestProperty("Authorization", "Bearer ${session.accessToken}")
            connection.setRequestProperty("Accept", "application/json")
            when (connection.responseCode) {
                200 -> {
                    val body = connection.inputStream.bufferedReader().use { it.readText() }
                    val value = try {
                        parse(body)
                    } catch (_: Exception) {
                        null
                    }
                    if (value != null) Lookup.Found(value) else Lookup.None
                }
                // Gone, never existed, or we're not allowed to see it: stop asking.
                403, 404 -> Lookup.None
                else -> Lookup.Failed // 401 (token mid-refresh), 429, 5xx
            }
        } catch (_: IOException) {
            Lookup.Failed
        } finally {
            connection.disconnect()
        }
    }

    companion object {
        private const val TIMEOUT_MS = 15_000

        private fun encode(id: String) = URLEncoder.encode(id, "UTF-8").replace("+", "%20")

        /** Parses a profile response. Fields are bridgev2's `event.BeeperProfileExtra`. */
        fun parseProfile(json: JSONObject): GhostProfile {
            val identifiers = buildSet {
                json.optJSONArray("com.beeper.bridge.identifiers")?.let { array ->
                    for (i in 0 until array.length()) {
                        Identifiers.fromBridgeIdentifier(array.optString(i, ""))?.let(::add)
                    }
                }
            }
            val network = Network.fromBridgeId(json.optString("com.beeper.bridge.service", ""))
                ?: Network.fromBridgeId(json.optString("com.beeper.bridge.network", ""))
            return GhostProfile(
                displayName = json.optString("displayname", "").ifBlank { null },
                avatarUrl = json.optString("avatar_url", "").ifBlank { null },
                network = network,
                identifiers = identifiers,
                isBot = json.optBoolean("com.beeper.bridge.is_bridge_bot", false) ||
                    json.optBoolean("com.beeper.bridge.is_network_bot", false),
            )
        }

        /** Null for the bridge info of anything but a personal space (bridgev2's `spaceBridgeInfo`). */
        fun parseAccountSpace(content: JSONObject): AccountSpace? {
            val channel = content.optJSONObject("channel") ?: return null
            if (channel.optString("id") != "__personal_filtering_space__") return null
            val protocol = content.optJSONObject("protocol")
            val network = Network.fromBridgeId(protocol?.optString("id")) ?: Network.Unknown
            return AccountSpace(
                bridgeBot = content.optString("bridgebot").ifBlank { return null },
                loginId = channel.optString("fi.mau.receiver").ifBlank { return null },
                network = network,
                networkName = protocol?.optString("displayname").orEmpty().ifBlank { network.label },
            )
        }

        /**
         * Tells the space a bridge keeps an account's chats in from a group on
         * its network, such as a WhatsApp community. Bridges from before
         * bridgev2 (Discord's) put no bridge info on the former, so a space the
         * bridge's bot made without any is one.
         */
        fun parseSpaceBridge(state: JSONArray, ownServer: String): SpaceBridge? {
            val events = (0 until state.length()).mapNotNull { state.optJSONObject(it) }
            events.filter { it.optString("type") == "m.bridge" }
                .firstNotNullOfOrNull { event -> event.optJSONObject("content")?.let(::parseAccountSpace) }
                ?.let { return SpaceBridge(it.network, "${it.bridgeBot}|${it.loginId}") }
            parseRoomBridge(state)?.let { return SpaceBridge(it.network, account = null) }
            return events.firstOrNull { it.optString("type") == "m.room.create" }?.let { SpaceBridge.madeBy(it.optString("sender"), ownServer) }
        }

        fun parseSpaceChildren(state: JSONArray): Set<String> = (0 until state.length())
            .mapNotNull { state.optJSONObject(it) }
            // Taking a room out of a space leaves an event without servers behind.
            .filter { it.optString("type") == "m.space.child" && (it.optJSONObject("content")?.optJSONArray("via")?.length() ?: 0) > 0 }
            .mapTo(LinkedHashSet()) { it.optString("state_key") }

        /**
         * Reads "@room" support from the features bridgev2 bridges publish in
         * each room (`event.RoomFeatures` in mautrix-go). Levels above 0 mean
         * it works. Null if none is given: that can also be a bridge that does
         * support it but doesn't say so yet, as WhatsApp's was until v26.12.
         */
        fun parseEveryoneMention(state: JSONArray): Boolean? = (0 until state.length())
            .mapNotNull { state.optJSONObject(it) }
            .filter { it.optString("type") == "com.beeper.room_features" }
            .mapNotNull { it.optJSONObject("content")?.optJSONObject("formatting") }
            .filter { it.has("at_room_mention") }
            .map { it.optInt("at_room_mention") > 0 }
            .takeIf { it.isNotEmpty() }?.any { it }

        /**
         * Reads which reactions work from the same features. There's one event
         * for each of your accounts in the chat, and any of them will do.
         */
        fun parseReactionRules(state: JSONArray): ReactionRules? {
            val features = (0 until state.length())
                .mapNotNull { state.optJSONObject(it) }
                .filter { it.optString("type") == "com.beeper.room_features" }
                .mapNotNull { it.optJSONObject("content") }
                .filter { it.length() > 0 }
            val working = features.filter { it.optInt("reaction") > 0 }
            if (working.isEmpty()) return if (features.isEmpty()) null else ReactionRules(passedOn = false)
            val lists = working.map { f -> f.optJSONArray("allowed_reactions")?.let { a -> (0 until a.length()).map(a::optString) }.orEmpty() }
            return ReactionRules.of(true, if (lists.any { it.isEmpty() }) emptyList() else lists.flatten())
        }

        /** Reads thread support from the same features as [parseEveryoneMention]. Leaving it out means it isn't supported. */
        fun parseThreads(state: JSONArray): Boolean? = (0 until state.length())
            .mapNotNull { state.optJSONObject(it) }
            .filter { it.optString("type") == "com.beeper.room_features" }
            .mapNotNull { it.optJSONObject("content")?.takeIf { c -> c.length() > 0 } }
            .map { it.optInt("thread") > 0 }
            .takeIf { it.isNotEmpty() }?.any { it }

        /** A room can have several: an old bridge's stays behind when another takes the room over. */
        fun parsePortalLinks(state: JSONArray): List<PortalLink> = (0 until state.length())
            .mapNotNull { state.optJSONObject(it) }
            .filter { it.optString("type") == "m.bridge" || it.optString("type") == "uk.half-shot.bridge" }
            .mapNotNull { event ->
                val content = event.optJSONObject("content")?.takeIf { it.length() > 0 } ?: return@mapNotNull null
                val protocol = content.optJSONObject("protocol")
                PortalLink(
                    // Left out by a few older bridges, which still sent the event themselves.
                    bridgeBot = content.optString("bridgebot").ifBlank { event.optString("sender") },
                    loginId = content.optJSONObject("channel")?.optString("fi.mau.receiver")?.ifBlank { null },
                    networkName = protocol?.optString("displayname").orEmpty().ifBlank { protocol?.optString("id").orEmpty() },
                )
            }
            .distinct()

        /** Picks the bridge info out of a full room state array, or null if it isn't a portal. */
        fun parseRoomBridge(state: JSONArray): RoomBridge? {
            for (i in 0 until state.length()) {
                val event = state.optJSONObject(i) ?: continue
                val type = event.optString("type")
                if (type != "m.bridge" && type != "uk.half-shot.bridge") continue
                val content = event.optJSONObject("content") ?: continue
                if (content.length() == 0) continue // removed bridge state
                val protocol = content.optJSONObject("protocol")?.optString("id")
                val channel = content.optJSONObject("channel")?.optString("id", "")?.ifBlank { null }
                return RoomBridge(Network.fromBridgeId(protocol) ?: Network.Unknown, channel)
            }
            return null
        }
    }
}

package app.nectar.core.matrix.contacts

import app.nectar.core.matrix.profiles.ProfileView
import app.nectar.core.matrix.rooms.RoomHero
import app.nectar.core.matrix.rooms.RoomListRepository
import app.nectar.core.matrix.rooms.RoomSummary
import java.util.concurrent.ConcurrentHashMap
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import org.matrix.rustcomponents.sdk.Client

/**
 * The merged contact list for one account.
 *
 * Identities come from the DM rooms the chat list has loaded: the DM partner
 * (bridge bots filtered out), its network from the ghost user id, then
 * enriched in the background with bridgev2 profile fields (phone numbers) and
 * the room's `m.bridge` state. [ContactGraph] does the merging; the user's
 * manual decisions are kept in account data so every device agrees.
 */
class ContactDirectory internal constructor(
    private val client: Client,
    private val rooms: RoomListRepository,
    ownUserId: String,
    /** What the active profile shows: people you only know in another one stay out. */
    private val view: StateFlow<ProfileView>,
) : AutoCloseable {

    private val ownServer = splitUserId(ownUserId)?.second
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val lookup = BridgeLookup(client)
    private val writeLock = Mutex()

    private val _state = MutableStateFlow(ContactsState())
    val state: StateFlow<ContactsState> = _state.asStateFlow()

    /** Null until read from account data. */
    private val decisions = MutableStateFlow<MergeDecisions?>(null)

    /** Our writes the local store hasn't echoed back yet. Guarded by [writeLock]. */
    private val pending = PendingDecisions()

    /** How many shard events the stored copy uses, so shrinking can blank the rest. Guarded by [writeLock]. */
    private var storedShards = 0

    /** The user's own names for people; read before [decisions], so the first list already has them. */
    private val names = MutableStateFlow(ContactNames())

    /** Guarded by [writeLock]. */
    private val pendingNames = PendingNames()

    /**
     * DM rooms seen this session, by room id. Kept when the chat list is
     * filtered or searched so the contact list doesn't shrink with it.
     */
    private val dmRooms = MutableStateFlow<Map<String, RoomSummary>>(emptyMap())

    /**
     * The other person in rooms sync gave no heroes for, from the member
     * list. A null value means "looked, not one-to-one".
     */
    private val memberPartners = MutableStateFlow<Map<String, RoomHero?>>(emptyMap())
    private val ownUserId = ownUserId

    private val profiles = MutableStateFlow<Map<String, GhostProfile>>(emptyMap())
    private val bridges = MutableStateFlow<Map<String, RoomBridge>>(emptyMap())

    // Lookups already answered (found or none) or in flight; failures are retried.
    private val askedProfiles = ConcurrentHashMap.newKeySet<String>()
    private val askedRooms = ConcurrentHashMap.newKeySet<String>()
    /** Rooms whose lookups all finished without a transient failure. */
    private val settled = ConcurrentHashMap.newKeySet<String>()
    private val inFlight = ConcurrentHashMap.newKeySet<String>()
    private val lookups = Channel<RoomSummary>(Channel.UNLIMITED)

    @OptIn(FlowPreview::class)
    internal fun start() {
        scope.launch {
            while (true) {
                reloadNames()
                reloadDecisions()
                // Picks up merges and names made on another device (sync updates the store).
                delay(DECISIONS_REFRESH_MS)
            }
        }
        scope.launch {
            rooms.everyProfile.collect { list ->
                // Heroless rooms stay in as candidates until the member lookup
                // (in enrich) says who they're with, or that they're a group.
                val (dms, others) = list.rooms.partition { it.dmPartner != null || it.needsMemberLookup }
                // Rooms missing from a filtered list are kept; rooms present but
                // no longer a one-to-one DM (someone joined) are dropped.
                val gone = others.mapTo(HashSet()) { it.roomId }
                if (gone.isNotEmpty()) {
                    memberPartners.update { it - gone }
                    settled.removeAll(gone)
                }
                dmRooms.update { (it - gone) + dms.associateBy(RoomSummary::roomId) }
                dms.filter { it.roomId !in settled }.forEach { lookups.trySend(it) }
            }
        }
        scope.launch {
            val permits = Semaphore(LOOKUP_CONCURRENCY)
            for (room in lookups) {
                if (!inFlight.add(room.roomId)) continue
                launch {
                    try {
                        permits.withPermit { enrich(room) }
                    } finally {
                        inFlight.remove(room.roomId)
                    }
                }
            }
        }
        scope.launch {
            // Retry lookups that failed (offline, token refreshing).
            while (true) {
                delay(LOOKUP_RETRY_MS)
                dmRooms.value.values.filter { it.roomId !in settled }.forEach { lookups.trySend(it) }
            }
        }
        scope.launch {
            val shown = combine(dmRooms, view) { dms, view -> dms.filterValues(view::shows) }
            val identities = combine(shown, profiles, bridges, memberPartners) { dms, profiles, bridges, partners ->
                identities(dms.values, profiles, bridges, partners)
            }
            combine(identities, decisions, names) { identities, decisions, names ->
                if (decisions == null) ContactsState(loaded = false) else ContactGraph.build(identities, decisions, names)
            }
                .debounce(REBUILD_DEBOUNCE_MS)
                .collect { _state.value = it }
        }
    }

    /** Merges two people into one, on every device. */
    suspend fun merge(first: Person, second: Person) {
        update { it.merge(first.userIds, second.userIds) }
        carryNames { it.merge(first.userIds, second.userIds) }
    }

    /** Splits one identity off the person it's merged into. */
    suspend fun unmerge(person: Person, userId: String) {
        update { it.unmerge(userId, person.userIds) }
        carryNames { it.unmerge(userId) }
    }

    /**
     * Gives [person] a name only you see, on every device. Null or blank goes
     * back to the name from their network. Throws if the server refuses.
     */
    suspend fun rename(person: Person, name: String?) = rename(person.userIds, name)

    /** The same, for accounts that were only just linked. */
    suspend fun rename(userIds: Set<String>, name: String?) = updateNames { it.rename(userIds, name) }

    /** "Not the same person": hides the suggestion for good. */
    suspend fun dismiss(suggestion: MergeSuggestion) =
        update { it.separate(suggestion.first.userIds, suggestion.second.userIds) }

    suspend fun accept(suggestion: MergeSuggestion) = merge(suggestion.first, suggestion.second)

    /**
     * Read-modify-write against the latest synced copy, so a merge made on
     * another device in the meantime isn't lost. Throws if the server refuses.
     */
    private suspend fun update(change: (MergeDecisions) -> MergeDecisions) = writeLock.withLock {
        // The store only changes when sync echoes our write, so earlier
        // writes still in flight are replayed on top of it. If another
        // device's sharded write is half-synced, build on what we last had.
        val stored = when (val read = readStored()) {
            is MergeDecisionsCodec.Decoded.Ok -> read.decisions.also { storedShards = read.shardCount }
            MergeDecisionsCodec.Decoded.Inconsistent -> decisions.value ?: MergeDecisions()
        }
        val current = pending.effective(stored)
        val next = change(current)
        if (next != current) {
            write(next)
            pending.add(change)
        }
        decisions.value = next
    }

    private suspend fun updateNames(change: (ContactNames) -> ContactNames) = writeLock.withLock {
        val current = pendingNames.effective(ContactNames.decode(client.accountData(ContactNames.EVENT_TYPE)))
        val next = change(current)
        if (next != current) {
            val json = next.encode()
            check(json.toByteArray().size <= MergeDecisionsCodec.MAX_EVENT_BYTES) { "too many renamed contacts" }
            client.setAccountData(ContactNames.EVENT_TYPE, json)
            pendingNames.wrote(current, next)
        }
        names.value = next
    }

    /**
     * Keeps names in step with a link or unlink that has been saved. That
     * stands even if this fails, and the person still has one of their names.
     */
    private suspend fun carryNames(change: (ContactNames) -> ContactNames) {
        try {
            updateNames(change)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
        }
    }

    private suspend fun reloadNames() {
        try {
            writeLock.withLock {
                names.value = pendingNames.effective(ContactNames.decode(client.accountData(ContactNames.EVENT_TYPE)))
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // Store unavailable: keep the names we have; the next refresh catches up.
        }
    }

    private suspend fun readStored(): MergeDecisionsCodec.Decoded =
        MergeDecisionsCodec.decodeAll(client.accountData(MergeDecisions.EVENT_TYPE)) { i ->
            client.accountData(MergeDecisionsCodec.shardType(i))
        }

    /** Shards first, then the index that points at them; then blank leftovers. */
    private suspend fun write(next: MergeDecisions) {
        val encoded = MergeDecisionsCodec.encodeSharded(next)
        encoded.shards.forEachIndexed { i, shard -> client.setAccountData(MergeDecisionsCodec.shardType(i), shard) }
        client.setAccountData(MergeDecisions.EVENT_TYPE, encoded.index)
        // Account data can't be deleted, only emptied.
        for (i in encoded.shards.size until storedShards) {
            runCatching { client.setAccountData(MergeDecisionsCodec.shardType(i), "{}") }
        }
        storedShards = encoded.shards.size
    }

    private suspend fun reloadDecisions() {
        try {
            writeLock.withLock {
                when (val read = readStored()) {
                    is MergeDecisionsCodec.Decoded.Ok -> {
                        storedShards = read.shardCount
                        decisions.value = pending.effective(read.decisions)
                    }
                    // Mid-sync: keep what we have; the next refresh catches up.
                    MergeDecisionsCodec.Decoded.Inconsistent ->
                        if (decisions.value == null) decisions.value = MergeDecisions()
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // Store unavailable: show automatic merges only rather than nothing.
            if (decisions.value == null) decisions.value = MergeDecisions()
        }
    }

    private fun identities(
        dms: Collection<RoomSummary>,
        profiles: Map<String, GhostProfile>,
        bridges: Map<String, RoomBridge>,
        partners: Map<String, RoomHero?>,
    ): List<Identity> = dms
        .sortedByDescending { it.lastMessageTimestampMillis ?: 0L }
        .mapNotNull { room ->
            val partner = room.dmPartner ?: partners[room.roomId] ?: return@mapNotNull null
            val profile = profiles[partner.userId]
            if (profile?.isBot == true) return@mapNotNull null
            val bridge = bridges[room.roomId]
            val fromId = Network.fromUserId(partner.userId, ownServer)
            val network = profile?.network
                ?: bridge?.network
                ?: fromId
            Identity(
                userId = partner.userId,
                network = network,
                displayName = partner.displayName ?: profile?.displayName ?: room.name,
                avatarUrl = partner.avatarUrl ?: profile?.avatarUrl ?: room.avatarUrl,
                identifiers = Identifiers.fromGhostUserId(partner.userId, network) +
                    profile?.identifiers.orEmpty() +
                    Identifiers.fromBridgeChannel(network, bridge?.channelId),
                roomIds = listOf(room.roomId),
            )
        }

    /**
     * Who a heroless room is with, from its members: the one joined human
     * besides us, bridge bots and service members aside. Null if it's a
     * group; throws if the lookup failed (retried later).
     */
    private suspend fun partnerFromMembers(room: RoomSummary): RoomHero? {
        memberPartners.value[room.roomId]?.let { return it }
        if (room.roomId in memberPartners.value) return null
        val people = rooms.otherJoinedMembers(room.roomId, ownUserId)
            .filter { !it.isService && !looksLikeBridgeBot(it.hero.userId) }
        val partner = people.singleOrNull()?.hero
        memberPartners.update { it + (room.roomId to partner) }
        return partner
    }

    private suspend fun enrich(room: RoomSummary) {
        val partner = room.dmPartner ?: if (room.needsMemberLookup) {
            try {
                partnerFromMembers(room)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                return // not settled: retried with the other failed lookups
            }
        } else {
            null
        }
        if (partner == null) {
            settled += room.roomId
            return
        }
        // Ghosts always live on our own homeserver; don't query the world.
        if (splitUserId(partner.userId)?.second != ownServer) {
            settled += room.roomId
            return
        }
        var failed = false
        if (askedProfiles.add(partner.userId)) {
            when (val result = lookup.profile(partner.userId)) {
                is BridgeLookup.Lookup.Found -> profiles.update { it + (partner.userId to result.value) }
                BridgeLookup.Lookup.None -> Unit
                BridgeLookup.Lookup.Failed -> {
                    askedProfiles.remove(partner.userId)
                    failed = true
                }
            }
        }
        // Room state is only worth fetching when the profile didn't say which
        // network this is, or for WhatsApp, where the portal's JID holds the number.
        val known = profiles.value[partner.userId]
        val needsBridge = when {
            failed -> false // try the profile again first
            known?.network == null -> true
            else -> known.network == Network.WhatsApp && known.identifiers.isEmpty()
        }
        if (needsBridge && askedRooms.add(room.roomId)) {
            when (val result = lookup.roomBridge(room.roomId)) {
                is BridgeLookup.Lookup.Found -> bridges.update { it + (room.roomId to result.value) }
                BridgeLookup.Lookup.None -> Unit
                BridgeLookup.Lookup.Failed -> {
                    askedRooms.remove(room.roomId)
                    failed = true
                }
            }
        }
        if (!failed) settled += room.roomId
    }

    override fun close() {
        lookups.close()
        scope.cancel()
    }

    private companion object {
        const val DECISIONS_REFRESH_MS = 30_000L
        const val LOOKUP_RETRY_MS = 5 * 60_000L
        const val LOOKUP_CONCURRENCY = 4
        const val REBUILD_DEBOUNCE_MS = 300L
    }
}

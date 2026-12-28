package app.nectar.core.matrix.rooms

import app.nectar.core.matrix.account.UserProfile
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import org.matrix.rustcomponents.sdk.Client
import uniffi.matrix_sdk_base.EncryptionState
import org.matrix.rustcomponents.sdk.JoinRule
import org.matrix.rustcomponents.sdk.Membership
import org.matrix.rustcomponents.sdk.MembershipState
import org.matrix.rustcomponents.sdk.PowerLevel
import org.matrix.rustcomponents.sdk.ReceiptType
import org.matrix.rustcomponents.sdk.Room
import org.matrix.rustcomponents.sdk.RoomInfo
import org.matrix.rustcomponents.sdk.RoomInfoListener
import org.matrix.rustcomponents.sdk.RoomMember as FfiRoomMember
import org.matrix.rustcomponents.sdk.RoomNotificationMode
import org.matrix.rustcomponents.sdk.TaskHandle

/** How much a room notifies you. */
enum class NotificationLevel { Default, All, MentionsOnly, Mute }

enum class MemberRole { Admin, Moderator, Member }

data class RoomMember(
    val userId: String,
    val displayName: String?,
    val avatarUrl: String?,
    val role: MemberRole,
    val isInvited: Boolean,
    val isIgnored: Boolean,
    /** Bridge bots and other service accounts (MSC4171). */
    val isService: Boolean,
) {
    val name: String get() = displayName?.takeIf { it.isNotBlank() } ?: userId
}

/** Everything the room details screen shows. */
data class RoomDetails(
    val roomId: String,
    val name: String,
    val rawName: String?,
    val topic: String?,
    val avatarUrl: String?,
    val alias: String?,
    val isDirect: Boolean,
    val isEncrypted: Boolean,
    val isPublic: Boolean,
    val isFavourite: Boolean,
    val isLowPriority: Boolean,
    val isInvite: Boolean,
    val isMarkedUnread: Boolean,
    val joinedMembers: Long,
    val invitedMembers: Long,
    val inviter: UserProfile?,
    val heroes: List<RoomHero>,
    val serviceMemberIds: List<String>,
)

/**
 * Actions on one room outside its timeline: details, members, favourites,
 * notifications, invites, leaving. Close it when the screen goes away.
 */
class RoomController internal constructor(
    private val client: Client,
    private val room: Room,
) : AutoCloseable {

    val roomId: String = room.id()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var handle: TaskHandle? = null

    private val _details = MutableStateFlow<RoomDetails?>(null)
    val details: StateFlow<RoomDetails?> = _details.asStateFlow()

    private val _members = MutableStateFlow<List<RoomMember>>(emptyList())
    val members: StateFlow<List<RoomMember>> = _members.asStateFlow()

    private val _notifications = MutableStateFlow(NotificationLevel.Default)
    val notifications: StateFlow<NotificationLevel> = _notifications.asStateFlow()

    internal fun start() {
        handle = room.subscribeToRoomInfoUpdates(object : RoomInfoListener {
            override fun call(roomInfo: RoomInfo) {
                _details.value = roomInfo.toDetails()
                scope.launch { loadNotificationLevel() }
            }
        })
        scope.launch {
            runCatching { _details.value = room.roomInfo().toDetails() }
            loadNotificationLevel()
        }
    }

    /** Loads the member list (fetching it from the server if needed). */
    suspend fun loadMembers() {
        _members.value = room.allMembers().sortedWith(compareBy<RoomMember>({ it.isInvited }, { it.role.ordinal }, { it.name.lowercase() }))
    }

    suspend fun setFavourite(favourite: Boolean) = room.setIsFavourite(favourite, null)
    suspend fun setLowPriority(low: Boolean) = room.setIsLowPriority(low, null)
    suspend fun setMarkedUnread(unread: Boolean) = room.setUnreadFlag(unread)

    /** Marks everything read (and clears a manual unread flag). */
    suspend fun markAsRead() {
        room.markAsRead(ReceiptType.READ)
        if (_details.value?.isMarkedUnread != false) runCatching { room.setUnreadFlag(false) }
    }
    suspend fun setName(name: String) = room.setName(name.trim())
    suspend fun setTopic(topic: String) = room.setTopic(topic.trim())
    suspend fun invite(userId: String) = room.inviteUserById(userId)
    suspend fun kick(userId: String, reason: String? = null) = room.kickUser(userId, reason)
    suspend fun ban(userId: String, reason: String? = null) = room.banUser(userId, reason)

    /** Accepts an invite. */
    suspend fun join() = room.join()

    /** Leaves the room, or declines it if it's an invite. */
    suspend fun leave() = room.leave()

    suspend fun enableEncryption() = room.enableEncryption()

    suspend fun permalink(): String? = runCatching { room.matrixToPermalink() }.getOrNull()

    suspend fun setNotificationLevel(level: NotificationLevel) {
        val settings = client.getNotificationSettings()
        if (level == NotificationLevel.Default) {
            settings.restoreDefaultRoomNotificationMode(roomId)
        } else {
            settings.setRoomNotificationMode(
                roomId,
                when (level) {
                    NotificationLevel.All -> RoomNotificationMode.ALL_MESSAGES
                    NotificationLevel.MentionsOnly -> RoomNotificationMode.MENTIONS_AND_KEYWORDS_ONLY
                    else -> RoomNotificationMode.MUTE
                },
            )
        }
        _notifications.value = level
    }

    private suspend fun loadNotificationLevel() {
        try {
            val mode = client.getNotificationSettings().getUserDefinedRoomNotificationMode(roomId)
            _notifications.value = when (mode) {
                null -> NotificationLevel.Default
                RoomNotificationMode.ALL_MESSAGES -> NotificationLevel.All
                RoomNotificationMode.MENTIONS_AND_KEYWORDS_ONLY -> NotificationLevel.MentionsOnly
                RoomNotificationMode.MUTE -> NotificationLevel.Mute
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // Keep the last known level.
        }
    }

    override fun close() {
        handle?.cancel()
        handle = null
        scope.cancel()
        room.destroy()
    }

    private fun RoomInfo.toDetails() = RoomDetails(
        roomId = id,
        name = displayName ?: id,
        rawName = rawName,
        topic = topic?.takeIf { it.isNotBlank() },
        avatarUrl = avatarUrl,
        alias = canonicalAlias,
        isDirect = isDirect,
        isEncrypted = encryptionState == EncryptionState.ENCRYPTED,
        isPublic = isPublic == true || joinRule == JoinRule.Public,
        isFavourite = isFavourite,
        isLowPriority = isLowPriority,
        isInvite = membership == Membership.INVITED,
        isMarkedUnread = isMarkedUnread,
        joinedMembers = joinedMembersCount.toLong(),
        invitedMembers = invitedMembersCount.toLong(),
        inviter = inviter?.let { UserProfile(it.userId, it.displayName, it.avatarUrl) },
        heroes = heroes.map { RoomHero(it.userId, it.displayName, it.avatarUrl) },
        serviceMemberIds = serviceMembers,
    )
}

/** Everyone in the room or invited to it, fetched from the server if needed. */
internal suspend fun Room.allMembers(): List<RoomMember> = members().use { iterator ->
    val all = ArrayList<RoomMember>()
    while (true) {
        val chunk = iterator.nextChunk(200u) ?: break
        chunk.mapNotNullTo(all) { it.toModel() }
    }
    all
}

private fun FfiRoomMember.toModel(): RoomMember? {
    val invited = when (membership) {
        MembershipState.Join -> false
        MembershipState.Invite -> true
        else -> return null
    }
    val level = when (val p = powerLevel) {
        is PowerLevel.Infinite -> Long.MAX_VALUE
        is PowerLevel.Value -> p.value
    }
    return RoomMember(
        userId = userId,
        displayName = displayName,
        avatarUrl = avatarUrl,
        role = when {
            level >= 100 -> MemberRole.Admin
            level >= 50 -> MemberRole.Moderator
            else -> MemberRole.Member
        },
        isInvited = invited,
        isIgnored = isIgnored,
        isService = isServiceMember,
    )
}

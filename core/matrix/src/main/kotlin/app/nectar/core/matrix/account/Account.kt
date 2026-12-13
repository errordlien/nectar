package app.nectar.core.matrix.account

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
import org.matrix.rustcomponents.sdk.IgnoredUsersListener
import org.matrix.rustcomponents.sdk.ProfileListener
import org.matrix.rustcomponents.sdk.TaskHandle
import org.matrix.rustcomponents.sdk.UserProfile as FfiUserProfile

/** Someone's global Matrix profile. */
data class UserProfile(
    val userId: String,
    val displayName: String?,
    val avatarUrl: String?,
) {
    val name: String get() = displayName?.takeIf { it.isNotBlank() } ?: userId
}

/**
 * The signed-in user's own profile and account-level actions: display name,
 * avatar, blocked (ignored) users, and finding other people.
 */
class Account internal constructor(private val client: Client) : AutoCloseable {

    val userId: String = client.userId()
    val deviceId: String = runCatching { client.deviceId() }.getOrDefault("")
    val homeserver: String = runCatching { client.homeserver() }.getOrDefault("")

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val handles = mutableListOf<TaskHandle>()

    private val _profile = MutableStateFlow(UserProfile(userId, null, null))
    val profile: StateFlow<UserProfile> = _profile.asStateFlow()

    private val _ignored = MutableStateFlow<List<String>>(emptyList())

    /** Users you've blocked. Their messages and invites are hidden by the server. */
    val ignoredUsers: StateFlow<List<String>> = _ignored.asStateFlow()

    internal fun start() {
        runCatching {
            handles += client.subscribeToOwnProfile(object : ProfileListener {
                override fun onUpdate(profile: FfiUserProfile) {
                    _profile.value = profile.toModel()
                }
            })
        }
        runCatching {
            handles += client.subscribeToIgnoredUsers(object : IgnoredUsersListener {
                override fun call(ignoredUserIds: List<String>) {
                    _ignored.value = ignoredUserIds
                }
            })
        }
        scope.launch { refresh() }
    }

    /** Re-reads the profile from the server. */
    suspend fun refresh() {
        try {
            _profile.value = UserProfile(userId, client.displayName(), client.avatarUrl())
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // Offline: keep what we have.
        }
        runCatching { _ignored.value = client.ignoredUsers() }
    }

    suspend fun setDisplayName(name: String) {
        client.setDisplayName(name.trim())
        refresh()
    }

    suspend fun setAvatar(mimeType: String, bytes: ByteArray) {
        client.uploadAvatar(mimeType, bytes)
        refresh()
    }

    suspend fun removeAvatar() {
        client.removeAvatar()
        refresh()
    }

    suspend fun ignore(userId: String) {
        client.ignoreUser(userId)
        refresh()
    }

    suspend fun unignore(userId: String) {
        client.unignoreUser(userId)
        refresh()
    }

    /** Someone else's global profile. */
    suspend fun profile(userId: String): UserProfile = client.getProfile(userId).toModel()

    /**
     * Searches the homeserver's user directory. A full `@user:server` id is
     * always offered first, even if the directory doesn't know it, so you can
     * reach people on other servers.
     */
    suspend fun searchUsers(term: String, limit: Int = 30): List<UserProfile> {
        val query = term.trim()
        if (query.isEmpty()) return emptyList()
        val found = try {
            client.searchUsers(query, limit.toULong()).results.map { it.toModel() }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            emptyList()
        }
        if (!looksLikeUserId(query) || found.any { it.userId == query }) return found
        val exact = try {
            profile(query)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            UserProfile(query, null, null)
        }
        return listOf(exact) + found
    }

    override fun close() {
        handles.forEach { it.cancel() }
        handles.clear()
        scope.cancel()
    }

    companion object {
        fun looksLikeUserId(s: String): Boolean {
            if (!s.startsWith("@")) return false
            val colon = s.indexOf(':')
            return colon > 1 && colon < s.length - 1 && ' ' !in s
        }
    }
}

internal fun FfiUserProfile.toModel() = UserProfile(userId, displayName, avatarUrl)

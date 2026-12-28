package app.nectar.core.matrix.push

import app.nectar.core.matrix.mentions.Mentions
import app.nectar.core.matrix.calls.NotificationCalls
import app.nectar.core.matrix.contacts.customNameOf
import app.nectar.core.matrix.honeycomb.BridgeAlert
import java.net.HttpURLConnection
import java.net.URL
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONObject
import org.matrix.rustcomponents.sdk.Client
import org.matrix.rustcomponents.sdk.HttpPusherData
import org.matrix.rustcomponents.sdk.MessageLikeEventContent
import org.matrix.rustcomponents.sdk.MessageType
import org.matrix.rustcomponents.sdk.NotificationClient
import org.matrix.rustcomponents.sdk.NotificationEvent
import org.matrix.rustcomponents.sdk.NotificationItem
import org.matrix.rustcomponents.sdk.NotificationProcessSetup
import org.matrix.rustcomponents.sdk.NotificationStatus
import org.matrix.rustcomponents.sdk.PushFormat
import org.matrix.rustcomponents.sdk.PusherIdentifiers
import org.matrix.rustcomponents.sdk.PusherKind
import org.matrix.rustcomponents.sdk.SyncNotificationListener
import org.matrix.rustcomponents.sdk.SyncService
import org.matrix.rustcomponents.sdk.TimelineEventContent

/**
 * Push for one signed-in account: registers the homeserver pusher and turns
 * pushed event ids into decrypted [PushNotification]s.
 *
 * Push and the UI share one process (UnifiedPush delivers to a bound service
 * in the app), so the notification client runs in single-process mode on the
 * app's sync service and shares its crypto store safely.
 */
class MatrixPush(
    private val client: Client,
    private val syncService: SyncService,
) : AutoCloseable {

    val userId: String = client.userId()

    private val mutex = Mutex()
    private var notificationClient: NotificationClient? = null
    @Volatile private var closed = false

    /**
     * Tells the homeserver to push to [pushkey] (a UnifiedPush endpoint or an
     * FCM token) through [gatewayUrl], under [appId]. `event_id_only` keeps
     * message content off the gateway, Google and the push server: the app
     * fetches and decrypts the event itself.
     */
    suspend fun registerPusher(
        pushkey: String,
        gatewayUrl: String,
        deviceName: String,
        lang: String,
        appId: String = APP_ID,
        /** Comes back with every push, to tell this device's accounts apart. Google sees it, so it must not say whose it is. */
        slotId: String? = null,
    ) {
        client.setPusher(
            identifiers = PusherIdentifiers(pushkey = pushkey, appId = appId),
            kind = PusherKind.Http(HttpPusherData(url = gatewayUrl, format = PushFormat.EVENT_ID_ONLY, defaultPayload = slotId?.let { JSONObject().put(PushPayload.KEY_SLOT, it).toString() })),
            appDisplayName = APP_NAME,
            deviceDisplayName = deviceName,
            profileTag = null,
            lang = lang,
            // Several accounts on this phone share the endpoint; false would remove the
            // others' pushers. Signing out removes an account's own.
            append = true,
        )
    }

    /** Stops pushes to [pushkey]. Already gone counts as success. */
    suspend fun removePusher(pushkey: String, appId: String = APP_ID) {
        client.deletePusher(PusherIdentifiers(pushkey = pushkey, appId = appId))
    }

    /** The homeserver's base URL, for guessing where its push gateway lives. */
    val homeserverUrl: String get() = client.homeserver()

    /**
     * Fetches and decrypts the event a push pointed at. Null when it shouldn't
     * notify after all (push rules filtered it, or it was redacted), or for
     * event types Nectar doesn't show. An event the SDK can't find still gets a
     * [PushNotification.Fallback]: the homeserver said something is new, and a
     * vague notification beats a silently lost one. Throws on network or SDK
     * errors, which the caller also turns into a fallback.
     */
    suspend fun fetch(roomId: String, eventId: String): PushNotification? {
        val notifications = notifications() ?: return PushNotification.Fallback(roomId, eventId)
        val item = when (val status = notifications.getNotification(roomId, eventId)) {
            is NotificationStatus.Event -> status.item
            NotificationStatus.EventNotFound -> return PushNotification.Fallback(roomId, eventId)
            else -> return null // Filtered out by push rules, or redacted.
        }
        return toNotification(item, roomId, eventId)?.let { named(it) }
    }

    /**
     * [notification] with the name you gave whoever it's from, if any. [fetch]
     * does this itself; for [watchSync], call it off the SDK's callback thread.
     */
    suspend fun named(notification: PushNotification): PushNotification = when (notification) {
        is PushNotification.Message -> client.customNameOf(notification.senderId)?.let(notification::withSenderNamed) ?: notification
        is PushNotification.Call -> PushNotification.Call(notification.signal.copy(customName = client.customNameOf(notification.signal.callerId)))
        else -> notification
    }

    /**
     * Whether [roomId] is tagged low priority (`m.lowpriority`), from the
     * local store. Null when the room isn't known yet or the store can't say.
     */
    suspend fun isLowPriority(roomId: String): Boolean? = withContext(Dispatchers.IO) {
        if (closed) return@withContext null
        runCatching { client.getRoom(roomId)?.use { it.roomInfo().isLowPriority } }.getOrNull()
    }

    /**
     * Notifies from sync too, not only from push: while the app is running,
     * every event the account's push rules say should notify is handed to
     * [onNotification]. This keeps notifications working when push is broken
     * or not set up; when push works too, the notifier drops the duplicate.
     * Senders have their network's name; see [named].
     * Calls are left out: the call watcher already rings for them from sync.
     */
    suspend fun watchSync(onNotification: (PushNotification, timestampMillis: Long?) -> Unit) {
        client.registerNotificationHandler(object : SyncNotificationListener {
            override fun onNotification(notification: NotificationItem, roomId: String) {
                if (closed) return
                val raw = runCatching { JSONObject(notification.rawEvent) }.getOrNull()
                val eventId = raw?.optString("event_id")?.ifBlank { null }
                    ?: (notification.event as? NotificationEvent.Timeline)?.event?.eventId()
                    ?: return
                val timestamp = raw?.optLong("origin_server_ts", 0L)?.takeIf { it > 0 }
                val result = runCatching { toNotification(notification, roomId, eventId) }.getOrNull() ?: return
                if (result is PushNotification.Call) return
                onNotification(result, timestamp)
            }
        })
    }

    /**
     * The pushers the homeserver holds for this account (`GET /pushers`), to
     * check that this phone's registration is really there. The SDK has no
     * call for it, so this is a plain authenticated request.
     */
    suspend fun pushers(): List<ServerPusher> = withContext(Dispatchers.IO) {
        val token = client.session().accessToken
        val base = client.homeserver().trimEnd('/')
        val connection = URL("$base/_matrix/client/v3/pushers").openConnection() as HttpURLConnection
        try {
            connection.connectTimeout = 15_000
            connection.readTimeout = 15_000
            connection.setRequestProperty("Authorization", "Bearer $token")
            val code = connection.responseCode
            if (code != 200) error("The homeserver answered $code")
            val body = connection.inputStream.bufferedReader().use { it.readText() }
            ServerPusher.parseList(body)
        } finally {
            connection.disconnect()
        }
    }

    /** How the account's default rule for ordinary messages notifies (see [MessageRule]). */
    suspend fun messageRule(): MessageRule = withContext(Dispatchers.IO) {
        val (code, body) = request("GET", MessageRule.RULE_PATH)
        if (code != 200) error("The homeserver answered $code")
        MessageRule.parse(body)
    }

    /**
     * Makes ordinary messages notify with a sound, so their pushes go high
     * priority and arrive straight away while the phone is idle. This is an
     * account setting: other Matrix apps will make a sound for them too.
     */
    suspend fun makeMessageRuleLoud() = withContext(Dispatchers.IO) {
        val (code, body) = request("PUT", MessageRule.RULE_PATH + "/actions", MessageRule.loudActions())
        if (code !in 200..299) error("The homeserver answered $code: ${body.take(200)}")
        // A rule switched off stays off until enabled again.
        val (enabledCode, enabledBody) = request("PUT", MessageRule.RULE_PATH + "/enabled", """{"enabled":true}""")
        if (enabledCode !in 200..299) error("The homeserver answered $enabledCode: ${enabledBody.take(200)}")
    }

    /** A plain authenticated client-server API call, for endpoints the SDK doesn't wrap. */
    private fun request(method: String, path: String, body: String? = null): Pair<Int, String> {
        val token = client.session().accessToken
        val base = client.homeserver().trimEnd('/')
        val connection = URL("$base/_matrix/client/v3/$path").openConnection() as HttpURLConnection
        try {
            connection.connectTimeout = 15_000
            connection.readTimeout = 15_000
            connection.requestMethod = method
            connection.setRequestProperty("Authorization", "Bearer $token")
            if (body != null) {
                connection.doOutput = true
                connection.setRequestProperty("Content-Type", "application/json")
                connection.outputStream.use { it.write(body.toByteArray()) }
            }
            val code = connection.responseCode
            val stream = if (code in 200..299) connection.inputStream else connection.errorStream
            return code to (stream?.bufferedReader()?.use { it.readText() } ?: "")
        } finally {
            connection.disconnect()
        }
    }

    private suspend fun notifications(): NotificationClient? = mutex.withLock {
        if (closed) return null
        notificationClient ?: client.notificationClient(NotificationProcessSetup.SingleProcess(syncService))
            .also { notificationClient = it }
    }

    private fun toNotification(item: NotificationItem, roomId: String, eventId: String): PushNotification? {
        val room = item.roomInfo
        val sender = item.senderInfo
        return when (val event = item.event) {
            is NotificationEvent.Invite -> PushNotification.Invite(
                roomId = roomId,
                eventId = eventId,
                roomName = room.displayName,
                isDirect = room.isDirect,
                inviterName = sender.displayName ?: event.sender,
            )
            is NotificationEvent.Timeline -> {
                NotificationCalls.signalOf(item, roomId, userId)?.let { return PushNotification.Call(it) }
                val timelineEvent = event.event
                val senderId = timelineEvent.senderId()
                if (senderId == userId) return null
                val content = (timelineEvent.content() as? TimelineEventContent.MessageLike)?.content ?: return null
                val body = preview(content) ?: return null
                PushNotification.Message(
                    roomId = roomId,
                    eventId = eventId,
                    roomName = room.displayName,
                    roomAvatarUrl = room.avatarUrl,
                    isDirect = room.isDirect,
                    senderId = senderId,
                    senderName = sender.displayName ?: senderId,
                    senderAvatarUrl = sender.avatarUrl,
                    body = body,
                    timestampMillis = timelineEvent.timestamp().toLong(),
                    isNoisy = item.isNoisy ?: true,
                    mentionsMe = item.hasMention ?: false,
                    bridgeAlert = BridgeAlert.parse(item.rawEvent, senderId, userId),
                )
            }
        }
    }

    override fun close() {
        closed = true
        notificationClient?.close()
        notificationClient = null
    }

    companion object {
        /** UnifiedPush pusher app id. Stays the same across builds so re-registering replaces, not duplicates. */
        const val APP_ID = "app.nectar.android"

        /**
         * Google (FCM) pusher app id. Separate from [APP_ID] because the push
         * gateway (Sygnal) picks the Firebase project by app id: its config
         * needs an `apps:` entry with exactly this key.
         */
        const val APP_ID_FCM = "app.nectar.android.fcm"

        /** Every app id Nectar registers pushers under. */
        val APP_IDS = setOf(APP_ID, APP_ID_FCM)
        private const val APP_NAME = "Nectar"

        /** Plain-text preview of [content], or null if it isn't worth a notification. */
        internal fun preview(content: MessageLikeEventContent): String? = when (content) {
            is MessageLikeEventContent.RoomMessage -> when (val type = content.messageType) {
                is MessageType.Text -> Mentions.readable(type.content.body)
                is MessageType.Notice -> Mentions.readable(type.content.body)
                is MessageType.Emote -> "* ${Mentions.readable(type.content.body)}"
                is MessageType.Image -> "Sent a photo"
                is MessageType.Video -> "Sent a video"
                is MessageType.Audio -> "Sent an audio message"
                is MessageType.File -> "Sent a file"
                is MessageType.Gallery -> "Sent some photos"
                is MessageType.Location -> "Shared a location"
                else -> "Sent a message"
            }
            is MessageLikeEventContent.Poll -> "Poll: ${content.question}"
            MessageLikeEventContent.Sticker -> "Sent a sticker"
            MessageLikeEventContent.RoomEncrypted -> "Sent an encrypted message"
            MessageLikeEventContent.CallInvite -> "Calling…"
            else -> null
        }
    }
}

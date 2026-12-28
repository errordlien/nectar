package app.nectar.core.matrix.scheduling

import app.nectar.core.matrix.mentions.MentionDraft
import app.nectar.core.matrix.mentions.MentionSpan
import app.nectar.core.matrix.mentions.MentionText
import java.io.File
import java.security.MessageDigest
import java.util.UUID
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import org.matrix.rustcomponents.sdk.Client
import org.matrix.rustcomponents.sdk.ClientException
import org.matrix.rustcomponents.sdk.DelayedEventUpdateAction
import org.matrix.rustcomponents.sdk.Room

/** Thrown when an edit, cancel or send-now finds the message already went out. */
class AlreadySentException : IllegalStateException("That message has already been sent.")

/** A send that retrying won't fix (e.g. you've left the chat). */
class PermanentSendException(message: String) : IllegalStateException(message)

/**
 * Send-later for one account.
 *
 * Scheduling first asks the homeserver to hold the message as an MSC4140
 * delayed event, so it goes out even if the phone is off. If the server can't
 * (feature off, delay longer than it allows, per-user cap hit, offline), the
 * message is kept on the device and [DeviceScheduler] wakes the app to send it.
 *
 * Every operation runs under one lock, so an edit, cancel, send-now and the
 * background job can't interleave: whichever runs second sees the first's
 * result. Records are saved before any job is queued for them.
 *
 * Both paths send a plain-text `m.room.message`. The SDK's Markdown helper
 * returns an opaque content object, not JSON, so formatting isn't carried
 * over yet; only mentions are.
 */
class MessageScheduler internal constructor(
    private val client: Client,
    storeDir: File,
    private val device: DeviceScheduler,
    private val now: () -> Long = System::currentTimeMillis,
) : AutoCloseable {

    private val file = File(storeDir.apply { mkdirs() }, "${sha256(client.userId())}.json")
    private val lock = Mutex()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val _messages = MutableStateFlow(load())
    /** Everything still waiting to go out, soonest first. */
    val messages: StateFlow<List<ScheduledMessage>> = _messages.asStateFlow()

    /** Null until the first attempt; false once the server has said it doesn't do delayed events. */
    @Volatile private var serverSupported: Boolean? = null

    /** Set on logout; no new scheduling after that. Guarded by [lock]. */
    private var shutDown = false

    init {
        // Re-arm on-device jobs, then keep dropping server-held messages whose time has passed.
        rearm()
        scope.launch {
            while (isActive) {
                lock.withLock { mutate { list -> list.filterNot { ScheduleTiming.isSettled(it, now()) } } }
                delay(30_000)
            }
        }
    }

    /**
     * Re-registers on-device jobs, e.g. after the user allows exact alarms.
     * Cheap and idempotent; doesn't disturb a job that's already running.
     */
    fun rearm() {
        _messages.value.forEach { if (it.delivery is ScheduledMessage.Delivery.Device) device.ensure(it.id, it.sendAtMillis) }
    }

    /**
     * Schedules [text], naming the people in [mentions], for [roomId] at [sendAtMillis]. Sends straight away if
     * that's in the past or within a few seconds. Throws if nothing was
     * scheduled or sent, so the caller can keep the draft.
     */
    suspend fun schedule(
        roomId: String,
        text: String,
        sendAtMillis: Long,
        mentions: List<MentionSpan> = emptyList(),
    ): ScheduledMessage? = lock.withLock {
        scheduleLocked(roomId, MentionText(text, mentions), sendAtMillis)
    }

    /** Changes the text and/or time. People still named in the text stay mentioned. Server-held messages can't be edited in place, so they're cancelled and re-scheduled. */
    suspend fun update(id: String, text: String, sendAtMillis: Long): ScheduledMessage? = lock.withLock {
        val existing = find(id)
        val body = MentionDraft(MentionText(existing.body, existing.mentions)).apply { sync(text) }.current.trimmed()
        require(body.text.isNotEmpty()) { "Nothing to send" }
        when (val d = existing.delivery) {
            is ScheduledMessage.Delivery.Server -> {
                cancelOnServer(id, d.delayId)
                mutate { list -> list.filterNot { it.id == id } }
                scheduleLocked(existing.roomId, body, sendAtMillis)
            }
            is ScheduledMessage.Delivery.Device -> {
                val updated = existing.copy(body = body.text, mentions = body.mentions, sendAtMillis = sendAtMillis, lastError = null)
                mutate { list -> list.map { if (it.id == id) updated else it } }
                if (ScheduleTiming.shouldSendNow(sendAtMillis, now())) {
                    sendDeviceLocked(updated)
                    device.cancel(id)
                    null
                } else {
                    device.enqueue(id, sendAtMillis)
                    updated
                }
            }
        }
    }

    suspend fun cancel(id: String) = lock.withLock {
        val existing = find(id)
        when (val d = existing.delivery) {
            is ScheduledMessage.Delivery.Server -> cancelOnServer(id, d.delayId)
            is ScheduledMessage.Delivery.Device -> device.cancel(id)
        }
        mutate { list -> list.filterNot { it.id == id } }
    }

    suspend fun sendNow(id: String) = lock.withLock {
        val existing = find(id)
        when (val d = existing.delivery) {
            is ScheduledMessage.Delivery.Server -> {
                try {
                    client.updateDelayedEvent(d.delayId, DelayedEventUpdateAction.SEND)
                } catch (e: ClientException) {
                    if (e.isNotFound()) {
                        mutate { list -> list.filterNot { it.id == id } }
                        throw AlreadySentException()
                    }
                    throw e
                }
                mutate { list -> list.filterNot { it.id == id } }
            }
            is ScheduledMessage.Delivery.Device -> {
                sendDeviceLocked(existing)
                device.cancel(id)
            }
        }
    }

    /**
     * Called by the background job. Sends an on-device message if it's due;
     * returns quietly if it was cancelled, already sent, or moved later (a
     * stale alarm). Throws on failure so the job retries, or
     * [PermanentSendException] when retrying won't help.
     */
    suspend fun sendDue(id: String) = lock.withLock {
        val message = _messages.value.firstOrNull { it.id == id } ?: return@withLock
        if (message.delivery !is ScheduledMessage.Delivery.Device) return@withLock
        if (!ScheduleTiming.isDue(message.sendAtMillis, now())) return@withLock
        sendDeviceLocked(message)
    }

    /**
     * Before logout: cancels server-held messages while the token still works
     * and stops local jobs. Messages the server couldn't cancel (offline, say)
     * are kept, and their count returned, so the caller can warn that they'll
     * still go out.
     */
    suspend fun cancelAllForLogout(): Int = lock.withLock {
        shutDown = true
        var failed = 0
        val remaining = _messages.value.filter { m ->
            when (val d = m.delivery) {
                is ScheduledMessage.Delivery.Device -> {
                    device.cancel(m.id)
                    false
                }
                is ScheduledMessage.Delivery.Server -> try {
                    client.updateDelayedEvent(d.delayId, DelayedEventUpdateAction.CANCEL)
                    false
                } catch (e: CancellationException) {
                    throw e
                } catch (e: ClientException) {
                    // Not found means it already went out: nothing left to cancel.
                    if (e.isNotFound()) false else true.also { failed++ }
                } catch (e: Exception) {
                    failed++
                    true
                }
            }
        }
        mutate { remaining }
        failed
    }

    /** Re-opens scheduling if the user backs out of logging out. */
    suspend fun resume() = lock.withLock { shutDown = false }

    /** After logout: forget everything, including the file. */
    suspend fun forget() = lock.withLock {
        shutDown = true
        _messages.value.forEach { if (it.delivery is ScheduledMessage.Delivery.Device) device.cancel(it.id) }
        _messages.value = emptyList()
        withContext(Dispatchers.IO) { file.delete() }
    }

    override fun close() {
        scope.cancel()
    }

    // --- internals, all called with [lock] held ---

    private suspend fun scheduleLocked(roomId: String, text: MentionText, sendAtMillis: Long): ScheduledMessage? {
        check(!shutDown) { "Signing out, so nothing new can be scheduled." }
        val body = text.trimmed()
        require(body.text.isNotEmpty()) { "Nothing to send" }
        val room = room(roomId)
        if (ScheduleTiming.shouldSendNow(sendAtMillis, now())) {
            sendRaw(room, body)
            return null
        }
        val message = place(room, roomId, body, sendAtMillis)
        // Save first, so a job that starts straight away finds the record.
        mutate { it + message }
        if (message.delivery is ScheduledMessage.Delivery.Device) device.enqueue(message.id, sendAtMillis)
        return message
    }

    private suspend fun place(room: Room, roomId: String, body: MentionText, sendAtMillis: Long): ScheduledMessage {
        val id = UUID.randomUUID().toString()
        val name = room.displayName() ?: roomId
        val delivery: ScheduledMessage.Delivery = if (serverSupported == false) {
            ScheduledMessage.Delivery.Device(UNSUPPORTED)
        } else {
            try {
                val delayId = room.sendDelayedEvent(
                    eventType = MESSAGE_TYPE,
                    content = textContent(body),
                    delayMs = ScheduleTiming.delayMs(sendAtMillis, now()).toULong(),
                )
                serverSupported = true
                ScheduledMessage.Delivery.Server(delayId)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (e is ClientException.MatrixApi && e.code == "M_UNRECOGNIZED") serverSupported = false
                ScheduledMessage.Delivery.Device(e.fallbackReason())
            }
        }
        return ScheduledMessage(id, roomId, name, body.text, sendAtMillis, delivery, mentions = body.mentions)
    }

    private suspend fun sendDeviceLocked(message: ScheduledMessage) {
        try {
            sendRaw(room(message.roomId), MentionText(message.body, message.mentions))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            mutate { list -> list.map { if (it.id == message.id) it.copy(lastError = e.describe()) else it } }
            throw e
        }
        mutate { list -> list.filterNot { it.id == message.id } }
    }

    private suspend fun cancelOnServer(id: String, delayId: String) {
        try {
            client.updateDelayedEvent(delayId, DelayedEventUpdateAction.CANCEL)
        } catch (e: ClientException) {
            if (e.isNotFound()) {
                mutate { list -> list.filterNot { it.id == id } }
                throw AlreadySentException()
            }
            throw e
        }
    }

    private suspend fun sendRaw(room: Room, body: MentionText) {
        room.sendRaw(MESSAGE_TYPE, textContent(body))
    }

    private fun room(roomId: String): Room =
        client.getRoom(roomId) ?: throw PermanentSendException("You're no longer in that chat.")

    private fun find(id: String): ScheduledMessage =
        _messages.value.firstOrNull { it.id == id } ?: throw AlreadySentException()

    private suspend fun mutate(change: (List<ScheduledMessage>) -> List<ScheduledMessage>) {
        val before = _messages.value
        val after = change(before).sortedBy { it.sendAtMillis }
        if (after == before) return
        withContext(Dispatchers.IO) {
            val tmp = File(file.path + ".tmp")
            tmp.writeText(ScheduledMessageCodec.encode(after))
            check(tmp.renameTo(file)) { "Couldn't save scheduled messages" }
        }
        _messages.value = after
    }

    private fun load(): List<ScheduledMessage> =
        runCatching { if (file.exists()) ScheduledMessageCodec.decode(file.readText()) else emptyList() }
            .getOrDefault(emptyList())
            .sortedBy { it.sendAtMillis }

    internal companion object {
        private const val MESSAGE_TYPE = "m.room.message"
        private const val UNSUPPORTED = "Your server doesn't support scheduled sending"

        fun textContent(message: MentionText): String {
            val content = JSONObject().put("msgtype", "m.text").put("body", message.text)
            message.html()?.let { content.put("format", "org.matrix.custom.html").put("formatted_body", it) }
            if (message.mentions.isNotEmpty()) {
                val who = JSONObject()
                if (message.userIds.isNotEmpty()) who.put("user_ids", JSONArray(message.userIds))
                if (message.mentionsEveryone) who.put("room", true)
                content.put("m.mentions", who)
            }
            return content.toString()
        }

        private fun sha256(s: String): String =
            MessageDigest.getInstance("SHA-256").digest(s.toByteArray()).joinToString("") { "%02x".format(it) }

        private fun ClientException.isNotFound(): Boolean = this is ClientException.MatrixApi && code == "M_NOT_FOUND"

        private fun Exception.fallbackReason(): String = when {
            this is ClientException.MatrixApi -> when (code) {
                "M_UNRECOGNIZED" -> UNSUPPORTED
                "M_MAX_DELAY_EXCEEDED" -> "Further ahead than your server will hold messages"
                else -> "Your server couldn't hold it ($code)"
            }
            else -> "Couldn't reach your server"
        }

        private fun Exception.describe(): String = when (this) {
            is ClientException.MatrixApi -> msg.ifBlank { code }
            else -> message ?: toString()
        }
    }
}

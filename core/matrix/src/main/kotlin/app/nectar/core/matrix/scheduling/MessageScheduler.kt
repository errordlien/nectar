package app.nectar.core.matrix.scheduling

import java.io.File
import java.security.MessageDigest
import java.util.UUID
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
import org.json.JSONObject
import org.matrix.rustcomponents.sdk.Client
import org.matrix.rustcomponents.sdk.ClientException
import org.matrix.rustcomponents.sdk.DelayedEventUpdateAction
import org.matrix.rustcomponents.sdk.Room

/** Thrown when an edit, cancel or send-now finds the server already sent the message. */
class AlreadySentException : IllegalStateException("That message has already been sent.")

/**
 * Send-later for one account.
 *
 * Scheduling first asks the homeserver to hold the message as an MSC4140
 * delayed event, so it goes out even if the phone is off. If the server can't
 * (feature off, delay longer than it allows, per-user cap hit, offline), the
 * message is kept on the device and [DeviceScheduler] wakes the app to send it.
 *
 * Both paths send a plain-text `m.room.message`. The SDK's Markdown helper
 * returns an opaque content object, not JSON, so formatting isn't carried
 * over yet.
 */
class MessageScheduler internal constructor(
    private val client: Client,
    storeDir: File,
    private val device: DeviceScheduler,
    private val now: () -> Long = System::currentTimeMillis,
) : AutoCloseable {

    private val file = File(storeDir.apply { mkdirs() }, "${sha256(client.userId())}.json")
    private val mutex = Mutex()
    // One on-device send at a time, so the alarm and the backup job can't both send.
    private val sendMutex = Mutex()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val _messages = MutableStateFlow(load())
    /** Everything still waiting to go out, soonest first. */
    val messages: StateFlow<List<ScheduledMessage>> = _messages.asStateFlow()

    /** Null until the first attempt; false once the server has said it doesn't do delayed events. */
    @Volatile private var serverSupported: Boolean? = null

    init {
        // Re-arm on-device jobs, then keep dropping server-held messages whose time has passed.
        rearm()
        scope.launch {
            while (isActive) {
                mutex.withLock { mutate { list -> list.filterNot { ScheduleTiming.isSettled(it, now()) } } }
                delay(30_000)
            }
        }
    }

    /**
     * Re-registers on-device jobs, e.g. after the user allows exact alarms.
     * Cheap and idempotent.
     */
    fun rearm() {
        _messages.value.forEach { if (it.delivery is ScheduledMessage.Delivery.Device) device.ensure(it.id, it.sendAtMillis) }
    }

    fun forRoom(roomId: String): List<ScheduledMessage> = _messages.value.filter { it.roomId == roomId }

    /**
     * Schedules [text] for [roomId] at [sendAtMillis]. Sends straight away if
     * that's in the past or within a few seconds.
     */
    suspend fun schedule(roomId: String, text: String, sendAtMillis: Long): ScheduledMessage? {
        val body = text.trim()
        require(body.isNotEmpty()) { "Nothing to send" }
        val room = room(roomId)
        if (ScheduleTiming.shouldSendNow(sendAtMillis, now())) {
            sendRaw(room, body)
            return null
        }
        val message = place(room, roomId, body, sendAtMillis)
        mutex.withLock { mutate { it + message } }
        return message
    }

    /** Changes the text and/or time. Server-held messages can't be edited in place, so they're cancelled and re-scheduled. */
    suspend fun update(id: String, text: String, sendAtMillis: Long): ScheduledMessage? {
        val existing = find(id)
        val body = text.trim()
        require(body.isNotEmpty()) { "Nothing to send" }
        when (val d = existing.delivery) {
            is ScheduledMessage.Delivery.Server -> {
                cancelOnServer(id, d.delayId)
                mutex.withLock { mutate { list -> list.filterNot { it.id == id } } }
                return schedule(existing.roomId, body, sendAtMillis)
            }
            is ScheduledMessage.Delivery.Device -> {
                if (ScheduleTiming.shouldSendNow(sendAtMillis, now())) {
                    mutex.withLock { mutate { list -> list.map { if (it.id == id) it.copy(body = body) else it } } }
                    sendDue(id)
                    device.cancel(id)
                    return null
                }
                val updated = existing.copy(body = body, sendAtMillis = sendAtMillis, lastError = null)
                mutex.withLock { mutate { list -> list.map { if (it.id == id) updated else it } } }
                device.enqueue(id, sendAtMillis)
                return updated
            }
        }
    }

    suspend fun cancel(id: String) {
        val existing = find(id)
        when (val d = existing.delivery) {
            is ScheduledMessage.Delivery.Server -> cancelOnServer(id, d.delayId)
            is ScheduledMessage.Delivery.Device -> device.cancel(id)
        }
        mutex.withLock { mutate { list -> list.filterNot { it.id == id } } }
    }

    suspend fun sendNow(id: String) {
        val existing = find(id)
        when (val d = existing.delivery) {
            is ScheduledMessage.Delivery.Server -> {
                try {
                    client.updateDelayedEvent(d.delayId, DelayedEventUpdateAction.SEND)
                } catch (e: ClientException) {
                    if (e.isNotFound()) {
                        mutex.withLock { mutate { list -> list.filterNot { it.id == id } } }
                        throw AlreadySentException()
                    }
                    throw e
                }
                mutex.withLock { mutate { list -> list.filterNot { it.id == id } } }
            }
            is ScheduledMessage.Delivery.Device -> {
                // Send first: if the background job is mid-send, this waits for it
                // and then finds nothing left to do.
                sendDue(id)
                device.cancel(id)
            }
        }
    }

    /**
     * Sends an on-device message now. Called by the background job; throws on
     * failure so the job retries. Returns quietly if the message was cancelled
     * or already sent.
     */
    suspend fun sendDue(id: String) = sendMutex.withLock {
        val message = _messages.value.firstOrNull { it.id == id } ?: return@withLock
        if (message.delivery !is ScheduledMessage.Delivery.Device) return@withLock
        try {
            sendRaw(room(message.roomId), message.body)
        } catch (e: Exception) {
            mutex.withLock {
                mutate { list -> list.map { if (it.id == id) it.copy(lastError = e.describe()) else it } }
            }
            throw e
        }
        mutex.withLock { mutate { list -> list.filterNot { it.id == id } } }
    }

    /** On logout: cancel what we can on the server, stop local jobs, forget everything. */
    suspend fun discardAll() {
        val all = _messages.value
        all.forEach { m ->
            when (val d = m.delivery) {
                is ScheduledMessage.Delivery.Server -> runCatching {
                    client.updateDelayedEvent(d.delayId, DelayedEventUpdateAction.CANCEL)
                }
                is ScheduledMessage.Delivery.Device -> device.cancel(m.id)
            }
        }
        mutex.withLock {
            _messages.value = emptyList()
            withContext(Dispatchers.IO) { file.delete() }
        }
    }

    override fun close() {
        scope.cancel()
    }

    // --- internals ---

    private suspend fun place(room: Room, roomId: String, body: String, sendAtMillis: Long): ScheduledMessage {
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
            } catch (e: Exception) {
                if (e is ClientException.MatrixApi && e.code == "M_UNRECOGNIZED") serverSupported = false
                ScheduledMessage.Delivery.Device(e.fallbackReason())
            }
        }
        if (delivery is ScheduledMessage.Delivery.Device) device.enqueue(id, sendAtMillis)
        return ScheduledMessage(id, roomId, name, body, sendAtMillis, delivery)
    }

    private suspend fun cancelOnServer(id: String, delayId: String) {
        try {
            client.updateDelayedEvent(delayId, DelayedEventUpdateAction.CANCEL)
        } catch (e: ClientException) {
            if (e.isNotFound()) {
                mutex.withLock { mutate { list -> list.filterNot { it.id == id } } }
                throw AlreadySentException()
            }
            throw e
        }
    }

    private suspend fun sendRaw(room: Room, body: String) {
        room.sendRaw(MESSAGE_TYPE, textContent(body))
    }

    private fun room(roomId: String): Room =
        client.getRoom(roomId) ?: throw IllegalStateException("You're no longer in that chat.")

    private fun find(id: String): ScheduledMessage =
        _messages.value.firstOrNull { it.id == id } ?: throw AlreadySentException()

    /** Called with [mutex] held. */
    private suspend fun mutate(change: (List<ScheduledMessage>) -> List<ScheduledMessage>) {
        val before = _messages.value
        val after = change(before).sortedBy { it.sendAtMillis }
        if (after == before) return
        _messages.value = after
        withContext(Dispatchers.IO) {
            val tmp = File(file.path + ".tmp")
            tmp.writeText(ScheduledMessageCodec.encode(after))
            tmp.renameTo(file)
        }
    }

    private fun load(): List<ScheduledMessage> =
        runCatching { if (file.exists()) ScheduledMessageCodec.decode(file.readText()) else emptyList() }
            .getOrDefault(emptyList())
            .sortedBy { it.sendAtMillis }

    private companion object {
        const val MESSAGE_TYPE = "m.room.message"
        const val UNSUPPORTED = "Your server doesn't support scheduled sending"

        fun textContent(body: String): String =
            JSONObject().put("msgtype", "m.text").put("body", body).toString()

        fun sha256(s: String): String =
            MessageDigest.getInstance("SHA-256").digest(s.toByteArray()).joinToString("") { "%02x".format(it) }

        fun ClientException.isNotFound(): Boolean = this is ClientException.MatrixApi && code == "M_NOT_FOUND"

        fun Exception.fallbackReason(): String = when {
            this is ClientException.MatrixApi -> when (code) {
                "M_UNRECOGNIZED" -> UNSUPPORTED
                "M_MAX_DELAY_EXCEEDED" -> "Further ahead than your server will hold messages"
                else -> "Your server couldn't hold it ($code)"
            }
            else -> "Couldn't reach your server"
        }

        fun Exception.describe(): String = when (this) {
            is ClientException.MatrixApi -> msg.ifBlank { code }
            else -> message ?: toString()
        }
    }
}

package app.nectar.core.matrix.calls

import java.security.SecureRandom
import java.util.Base64
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

/** One of someone's devices in the call. */
data class CallDevice(val userId: String, val deviceId: String)

/** What's being shared, as far as the browser engine says. */
data class ShareSource(
    val kind: Kind,
    /** A screen's number, or a window's handle, on Windows. */
    val id: Long? = null,
) {
    enum class Kind { Screen, Window, Tab }

    companion object {
        /**
         * Chromium names a shared screen's track after what it shows:
         * `screen:0:0`, `window:132456:0`.
         */
        fun of(label: String, surface: String): ShareSource {
            val parts = label.split(':')
            val id = parts.getOrNull(1)?.toLongOrNull()
            return when {
                parts[0] == "screen" -> ShareSource(Kind.Screen, id)
                parts[0] == "window" -> ShareSource(Kind.Window, id)
                surface == "browser" -> ShareSource(Kind.Tab)
                surface == "window" -> ShareSource(Kind.Window)
                else -> ShareSource(Kind.Screen)
            }
        }
    }
}

/** Someone who sees your screen in Nectar, so they can draw on it and ask to control it. */
data class ShareViewer(val device: CallDevice, val name: String)

/** The screen you're sharing. */
data class MyShare(
    val source: ShareSource,
    val viewers: List<ShareViewer> = emptyList(),
    /** Others may draw on it. */
    val drawing: Boolean = true,
    val control: Control = Control.Possible,
    /** Wants to control it. One at a time. */
    val asking: ShareViewer? = null,
    /** Controls it now. */
    val controller: ShareViewer? = null,
) {
    enum class Control {
        Possible,

        /** This device can't be controlled, or not what's shared. */
        Unsupported,

        /** Without encryption the server could take part, so nobody gets the keyboard. */
        NotEncrypted,
    }
}

/** A line someone drew on your screen. Points are x, y pairs, each a part of the picture's size. */
data class ShareStroke(
    val by: Int,
    val id: Int,
    val name: String,
    /** 0xRRGGBB */
    val color: Int,
    val points: List<Float>,
    val changedAt: Long,
)

/**
 * Drawing on a shared screen and controlling it, between people who are both
 * in the call with Nectar. Element's apps can't take part, but see the screen
 * as usual.
 *
 * The sharing side decides everything. Each viewer says hello in an encrypted
 * Matrix message, which proves who they are, and gets a [ShareLine] of their
 * own back. Control goes to one viewer at a time, only by [allow] or
 * [giveControl] on the sharing side, and ends with the share, when either side
 * says so, or when the viewer goes quiet or leaves.
 *
 * No SDK or platform types, so it's tested on the JVM. Safe to call from any
 * thread; [tick] once a second.
 */
class ScreenSharing internal constructor(
    private val me: CallDevice,
    private val encrypted: Boolean,
    private val line: Line,
    private val clock: () -> Long = { System.nanoTime() / 1_000_000 },
) {
    /** The way out. Must not block or call back. */
    internal interface Line {
        /** Sends a private Matrix message, encrypted if the chat is. */
        fun toDevice(to: CallDevice, content: JSONObject)
        fun toPage(message: JSONObject)
        fun isInCall(userId: String): Boolean

        /** Answer with [ScreenSharing.named], or not at all. */
        fun lookUpName(userId: String)
    }

    /** What the platform must do to its own screen, in order. */
    sealed interface ControlEvent {
        data class Started(val source: ShareSource, val by: ShareViewer) : ControlEvent
        data class Input(val input: RemoteInput) : ControlEvent
        data object Stopped : ControlEvent
    }

    /** Whether this device lets others control such a source. Set before the page loads. */
    @Volatile var canControl: (ShareSource) -> Boolean = { false }

    private val _mine = MutableStateFlow<MyShare?>(null)
    /** What you're sharing now, if anything. */
    val mine: StateFlow<MyShare?> = _mine.asStateFlow()

    private val _strokes = MutableStateFlow<List<ShareStroke>>(emptyList())
    /** What to draw over the screen you're sharing. */
    val strokes: StateFlow<List<ShareStroke>> = _strokes.asStateFlow()

    private val controlEvents = Channel<ControlEvent>(Channel.UNLIMITED)
    /** For one collector. */
    val control: Flow<ControlEvent> = controlEvents.receiveAsFlow()

    private class Viewer(val device: CallDevice, val number: Int, val lineId: ByteArray, val key: ByteArray) {
        val line = ShareLine(lineId, key, sharer = true)
        var name = device.userId.removePrefix("@").substringBefore(':')
        var heardAt = 0L

        /** Can hear the call's own data channel. */
        var fast = false
        var answer = NONE
        val color get() = COLORS[number % COLORS.size]
        fun shown() = ShareViewer(device, name)
    }

    /** Someone else's screen you're looking at. */
    private class Watching(val device: CallDevice, var nextHello: Long) {
        var hellos = 0
        var lineId: ByteArray? = null
        var line: ShareLine? = null
        var heardAt = 0L
        var state: JSONObject? = null
        val controlling get() = state?.optString("you") == GRANTED
    }

    private val random = SecureRandom()
    private val viewers = LinkedHashMap<CallDevice, Viewer>()
    private var nextNumber = 1
    private var askedAt = 0L

    /** When you said no, by Matrix id: coming back as a new viewer or device doesn't undo it. */
    private val refusedAt = mutableMapOf<String, Long>()
    private var letGo = false
    private var watching: Watching? = null
    private val linesUsed = mutableSetOf<String>()
    private var fast = false

    // --- From the page ---

    /** A message from Nectar's own script in the call page. */
    @Synchronized
    internal fun onPage(message: JSONObject) {
        when (message.optString("nectar")) {
            "share-started" -> start(ShareSource.of(message.optString("label"), message.optString("surface")))
            "share-ended" -> end()
            "share-link" -> setFast(message.optBoolean("open"))
            "share-watch" -> watch(CallDevice(message.optString("user"), message.optString("device")))
            "share-unwatch" -> unwatch()
            "share-ask" -> watching?.takeIf { it.line != null }?.let { tell(it.device, "ask") }
            "share-release" -> watching?.let { tell(it.device, "release") }
            "share-input" -> watching?.let { w -> message.optJSONArray("events")?.let { send(w, it) } }
            "share-packet" -> decode(message.optString("data"))?.let(::onPacket)
        }
    }

    private fun start(source: ShareSource) {
        end()
        val control = when {
            !canControl(source) -> MyShare.Control.Unsupported
            !encrypted -> MyShare.Control.NotEncrypted
            else -> MyShare.Control.Possible
        }
        _mine.value = MyShare(source, control = control)
    }

    private fun end() {
        if (_mine.value == null) return
        stopControl()
        viewers.keys.forEach { tell(it, "gone") }
        viewers.clear()
        nextNumber = 1
        _strokes.value = emptyList()
        _mine.value = null
    }

    private fun watch(device: CallDevice) {
        if (watching?.device == device || device == me) return
        unwatch()
        watching = Watching(device, clock()).also(::hello)
    }

    private fun unwatch() {
        val old = watching ?: return
        watching = null
        if (old.line != null) tell(old.device, "bye")
        showView(null)
    }

    private fun setFast(open: Boolean) {
        if (fast == open) return
        fast = open
        // The other end has to know how to reach us.
        watching?.let { if (it.line != null) hello(it) }
    }

    // --- From other people ---

    /** @param sender proven by Matrix's encryption; everything in [content] is only what they say */
    @Synchronized
    internal fun onToDevice(sender: String, content: JSONObject) {
        val from = CallDevice(sender, content.optString("from"))
        if (from.deviceId.isEmpty() || from == me) return
        when (content.optString("kind")) {
            "hello" -> onHello(from, content.optBoolean("fast"), content.optBoolean("fresh"))
            "ask" -> viewers[from]?.let(::onAsk)
            "release" -> viewers[from]?.let { if (isController(it)) stopControl() else withdraw(it) }
            "bye" -> viewers[from]?.let(::remove)
            "packet" -> decode(content.optString("data"))?.let(::onPacket)
            "state" -> onState(from, content)
            "gone" -> watching?.takeIf { it.device == from && it.line != null }?.let {
                watching = Watching(from, clock() + HELLO_AGAIN_MS[0])
                showView(null)
            }
        }
    }

    /** @param fresh they have no line from us yet, or lost it */
    private fun onHello(from: CallDevice, theirFast: Boolean, fresh: Boolean) {
        if (_mine.value == null || !line.isInCall(from.userId)) return
        // A line is never started over: its numbers may only rise.
        if (fresh) viewers[from]?.let(::remove)
        val share = _mine.value ?: return
        val viewer = viewers[from] ?: run {
            if (viewers.size >= MAX_VIEWERS) return
            Viewer(from, nextNumber++, bytes(ShareLine.ID_BYTES), bytes(ShareLine.KEY_BYTES)).also {
                viewers[from] = it
                _mine.value = share.copy(viewers = viewers.values.map(Viewer::shown))
                line.lookUpName(from.userId)
            }
        }
        viewer.heardAt = clock()
        viewer.fast = theirFast
        sendState(viewer)
    }

    private fun onAsk(viewer: Viewer) {
        val share = _mine.value ?: return
        viewer.heardAt = clock()
        val refused = refusedAt[viewer.device.userId]
        when {
            isController(viewer) || share.asking?.device == viewer.device -> Unit
            share.control != MyShare.Control.Possible || !line.isInCall(viewer.device.userId) -> viewer.answer = REFUSED
            // Nobody gets to wear you down.
            refused != null && clock() - refused < ASK_AGAIN_MS -> viewer.answer = REFUSED
            share.asking != null || share.controller != null -> viewer.answer = BUSY
            else -> {
                viewer.answer = ASKED
                askedAt = clock()
                _mine.value = share.copy(asking = viewer.shown())
            }
        }
        sendState(viewer)
    }

    private fun withdraw(viewer: Viewer) {
        val share = _mine.value ?: return
        if (share.asking?.device == viewer.device) _mine.value = share.copy(asking = null)
        viewer.answer = NONE
        sendState(viewer)
    }

    private fun remove(viewer: Viewer) {
        if (isController(viewer)) stopControl()
        viewers.remove(viewer.device)
        val share = _mine.value ?: return
        _mine.value = share.copy(
            viewers = viewers.values.map(Viewer::shown),
            asking = share.asking?.takeIf { it.device != viewer.device },
        )
    }

    private fun onState(from: CallDevice, content: JSONObject) {
        val current = watching?.takeIf { it.device == from } ?: return
        val id = decode(content.optString("line"))?.takeIf { it.size == ShareLine.ID_BYTES } ?: return
        val key = decode(content.optString("key"))?.takeIf { it.size == ShareLine.KEY_BYTES } ?: return
        // The same line again must keep counting, or the sharer would drop what we send.
        if (current.lineId?.contentEquals(id) != true) {
            if (!linesUsed.add(ShareLine.name(id))) return // An old answer, arriving late.
            current.lineId = id
            current.line = ShareLine(id, key, sharer = false)
        }
        current.heardAt = clock()
        current.hellos = 0
        current.nextHello = clock() + HELLO_EVERY_MS
        current.state = content
        showView(
            JSONObject()
                .put("draw", content.optBoolean("draw"))
                .put("control", content.optBoolean("control"))
                .put("you", content.optString("you"))
                .put("color", content.optString("color")),
        )
    }

    /** Says who somebody is; see [Line.lookUpName]. */
    @Synchronized
    internal fun named(userId: String, name: String) {
        viewers.values.filter { it.device.userId == userId }.forEach { it.name = name }
        val share = _mine.value ?: return
        fun ShareViewer.renamed() = viewers[device]?.shown() ?: this
        _mine.value = share.copy(
            viewers = viewers.values.map(Viewer::shown),
            asking = share.asking?.renamed(),
            controller = share.controller?.renamed(),
        )
    }

    // --- Drawing and input ---

    private fun onPacket(packet: ByteArray) {
        val id = ShareLine.idOf(packet) ?: return
        val viewer = viewers.values.firstOrNull { ShareLine.name(it.lineId) == id }
        if (viewer != null) {
            val events = viewer.line.open(packet)?.let(::events) ?: return
            viewer.heardAt = clock()
            letGo = false
            events.forEach { onViewerEvent(viewer, it) }
            return
        }
        val sharer = watching?.takeIf { w -> w.lineId?.let(ShareLine::name) == id } ?: return
        val events = sharer.line?.open(packet) ?: return
        line.toPage(JSONObject().put("nectar", "share-events").put("events", JSONArray(events)))
    }

    private fun events(text: String): List<JSONObject>? = try {
        JSONArray(text).let { list -> (0 until minOf(list.length(), MAX_EVENTS)).mapNotNull(list::optJSONObject) }
    } catch (_: JSONException) {
        null
    }

    private fun onViewerEvent(viewer: Viewer, event: JSONObject) {
        when (event.optString("t")) {
            "draw" -> if (_mine.value?.drawing == true) {
                addStroke(viewer.number, viewer.name, viewer.color, event.optInt("id"), points(event), except = viewer)
            }
            "clear" -> clearStrokes(viewer.number, except = viewer)
            else -> if (isController(viewer)) input(event)?.let { controlEvents.trySend(ControlEvent.Input(it)) }
        }
    }

    private fun points(event: JSONObject): List<Float> {
        val list = event.optJSONArray("p") ?: return emptyList()
        return (0 until minOf(list.length(), MAX_POINTS) / 2 * 2).map { place(list.optDouble(it)).toFloat() }
    }

    private fun place(value: Double) = if (value.isNaN()) 0.0 else value.coerceIn(0.0, 1.0)

    private fun input(event: JSONObject): RemoteInput? {
        val x = place(event.optDouble("x"))
        val y = place(event.optDouble("y"))
        return when (event.optString("t")) {
            "move" -> RemoteInput.Move(x, y)
            "button" -> RemoteInput.Button.entries.getOrNull(event.optInt("b", -1))
                ?.let { RemoteInput.Press(it, event.optBoolean("down"), x, y) }
            "wheel" -> RemoteInput.Wheel(x, y, notches(event, "dx"), notches(event, "dy"))
            "key" -> RemoteKeys.input(event.optString("code"), event.optString("key"), event.optBoolean("down"))
            "text" -> event.optString("s").filterNot(Char::isISOControl).take(MAX_TEXT).ifEmpty { null }?.let(RemoteInput::Text)
            "up" -> RemoteInput.LetGo
            else -> null
        }
    }

    private fun notches(event: JSONObject, name: String) = event.optInt(name).coerceIn(-MAX_WHEEL, MAX_WHEEL)

    private fun addStroke(by: Int, name: String, color: Int, id: Int, points: List<Float>, except: Viewer? = null) {
        if (points.isEmpty()) return
        val strokes = _strokes.value
        val old = strokes.firstOrNull { it.by == by && it.id == id }
        _strokes.value = if (old != null) {
            if (old.points.size + points.size > MAX_POINTS) return
            strokes.map { if (it === old) it.copy(points = it.points + points, changedAt = clock()) else it }
        } else {
            strokes.takeLast(MAX_STROKES - 1) + ShareStroke(by, id, name, color, points, clock())
        }
        val event = JSONObject().put("t", "draw").put("by", by).put("name", name).put("color", css(color)).put("id", id)
            .put("p", JSONArray(points.map { it.toDouble() }))
        viewers.values.forEach { if (it !== except) send(it, JSONArray().put(event)) }
    }

    /** @param by null for everyone's */
    private fun clearStrokes(by: Int?, except: Viewer? = null) {
        _strokes.value = if (by == null) emptyList() else _strokes.value.filter { it.by != by }
        val event = JSONObject().put("t", "clear").apply { if (by != null) put("by", by) }
        viewers.values.forEach { if (it !== except) send(it, JSONArray().put(event)) }
    }

    // --- What the person sharing can do ---

    /** Draws on your own screen. [points] continue the line [id] or start it. */
    @Synchronized
    fun draw(id: Int, points: List<Float>) {
        if (_mine.value != null) addStroke(0, "", COLORS[0], id, points)
    }

    /** Wipes all drawings, for everyone. */
    @Synchronized
    fun clear() = clearStrokes(null)

    /** Whether others may draw. */
    @Synchronized
    fun setDrawing(allowed: Boolean) {
        val share = _mine.value ?: return
        _mine.value = share.copy(drawing = allowed)
        if (!allowed) _strokes.value.map { it.by }.distinct().filter { it != 0 }.forEach { clearStrokes(it) }
        viewers.values.forEach(::sendState)
    }

    /** Yes to whoever is [MyShare.asking]; [viewer] is who the question on screen was about. */
    @Synchronized
    fun allow(viewer: ShareViewer) {
        if (_mine.value?.asking?.device == viewer.device) giveControl(viewer)
    }

    /** No to whoever is [MyShare.asking]. */
    @Synchronized
    fun refuse(viewer: ShareViewer) = refuse(viewer.device, deliberate = true)

    private fun refuse(device: CallDevice, deliberate: Boolean) {
        val share = _mine.value ?: return
        if (share.asking?.device != device) return
        _mine.value = share.copy(asking = null)
        val viewer = viewers[device] ?: return
        viewer.answer = REFUSED
        if (deliberate) refusedAt[device.userId] = clock()
        sendState(viewer)
    }

    /** Hands [viewer] the mouse and keyboard, and takes them from anyone who has them. */
    @Synchronized
    fun giveControl(viewer: ShareViewer) {
        stopControl()
        val share = _mine.value ?: return
        val to = viewers[viewer.device] ?: return
        if (share.control != MyShare.Control.Possible) return
        share.asking?.takeIf { it.device != to.device }?.let { refuse(it.device, deliberate = false) }
        to.answer = GRANTED
        refusedAt.remove(to.device.userId)
        to.heardAt = clock()
        letGo = false
        _mine.value = _mine.value?.copy(asking = null, controller = to.shown())
        controlEvents.trySend(ControlEvent.Started(share.source, to.shown()))
        sendState(to)
    }

    /** Takes control back. */
    @Synchronized
    fun stopControl() {
        val share = _mine.value ?: return
        val controller = share.controller ?: return
        _mine.value = share.copy(controller = null)
        controlEvents.trySend(ControlEvent.Stopped)
        viewers[controller.device]?.let {
            it.answer = NONE
            sendState(it)
        }
    }

    /** Stops sharing the screen altogether. */
    @Synchronized
    fun stopSharing() {
        if (_mine.value == null) return
        line.toPage(JSONObject().put("nectar", "share-stop"))
        // Doesn't wait for the page to agree.
        end()
    }

    private fun isController(viewer: Viewer) = _mine.value?.controller?.device == viewer.device

    // --- Time passing ---

    @Synchronized
    internal fun tick() {
        val now = clock()
        val share = _mine.value
        if (share != null) {
            viewers.values.filter { now - it.heardAt > GONE_MS || !line.isInCall(it.device.userId) }.forEach(::remove)
            share.controller?.let { viewers[it.device] }?.let {
                if (now - it.heardAt > CONTROLLER_GONE_MS) {
                    stopControl()
                } else if (now - it.heardAt > LET_GO_MS && !letGo) {
                    letGo = true
                    controlEvents.trySend(ControlEvent.Input(RemoteInput.LetGo))
                }
            }
            if (share.asking != null && now - askedAt > ASK_FOR_MS) refuse(share.asking.device, deliberate = false)
            val fresh = _strokes.value.filter { now - it.changedAt < STROKE_MS }
            if (fresh.size != _strokes.value.size) _strokes.value = fresh
        }
        watching?.let {
            if (it.line != null && now - it.heardAt > GONE_MS) {
                it.line = null
                it.lineId = null
                it.state = null
                showView(null)
            }
            if (now >= it.nextHello) hello(it)
            // Shows the sharer we're still here, so the keyboard isn't taken away.
            if (it.controlling) send(it, JSONArray().put(JSONObject().put("t", "here")))
        }
    }

    private fun hello(to: Watching) {
        // The first may come before their Nectar knows about the share, and
        // Element never answers.
        to.nextHello = clock() + if (to.line != null) HELLO_EVERY_MS else HELLO_AGAIN_MS[minOf(to.hellos, HELLO_AGAIN_MS.size - 1)]
        to.hellos++
        line.toDevice(to.device, message("hello").put("fast", fast).put("fresh", to.line == null))
    }

    /** The end of the call. */
    @Synchronized
    internal fun close() {
        end()
        unwatch()
    }

    // --- Sending ---

    private fun message(kind: String) = JSONObject().put("kind", kind).put("from", me.deviceId)

    private fun tell(to: CallDevice, kind: String) = line.toDevice(to, message(kind))

    private fun sendState(viewer: Viewer) {
        val share = _mine.value ?: return
        line.toDevice(
            viewer.device,
            message("state")
                .put("line", encode(viewer.lineId))
                .put("key", encode(viewer.key))
                .put("draw", share.drawing)
                .put("control", share.control == MyShare.Control.Possible)
                .put("you", viewer.answer)
                .put("color", css(viewer.color)),
        )
    }

    private fun send(to: Viewer, events: JSONArray) = send(to.device, to.line, to.fast, events)

    private fun send(to: Watching, events: JSONArray) {
        // Whoever shares publishes to the call, so they always have a data channel.
        to.line?.let { send(to.device, it, theirFast = true, events) }
    }

    private fun send(to: CallDevice, via: ShareLine, theirFast: Boolean, events: JSONArray) {
        val packet = encode(via.seal(events.toString()))
        if (fast && theirFast) {
            line.toPage(JSONObject().put("nectar", "share-send").put("data", packet))
        } else {
            // Slower, but it always arrives.
            line.toDevice(to, message("packet").put("data", packet))
        }
    }

    private fun showView(view: JSONObject?) {
        line.toPage(JSONObject().put("nectar", "share-view").put("view", view ?: JSONObject.NULL))
    }

    private fun bytes(count: Int) = ByteArray(count).also(random::nextBytes)

    internal companion object {
        /** The private Matrix message type all of this uses. */
        const val EVENT = "io.github.errordlien.nectar.screen_share"

        // What a viewer is told about controlling, as `you`.
        const val NONE = "none"
        const val ASKED = "asked"
        const val GRANTED = "granted"
        const val REFUSED = "refused"
        const val BUSY = "busy"

        /** Yours first, then the viewers' in turn. */
        val COLORS = listOf(0xFF3B30, 0x34C759, 0x0A84FF, 0xFFCC00, 0xBF5AF2, 0xFF9500, 0x64D2FF, 0xFF2D92)

        /** Lines fade so they don't cover what's changed underneath. The page uses the same time. */
        const val STROKE_MS = 10_000L
        const val ASK_FOR_MS = 30_000L
        const val ASK_AGAIN_MS = 30_000L
        const val HELLO_EVERY_MS = 25_000L
        val HELLO_AGAIN_MS = longArrayOf(1_500, 3_000, 5_000, 10_000, 30_000)
        const val GONE_MS = 80_000L
        const val LET_GO_MS = 3_000L
        const val CONTROLLER_GONE_MS = 12_000L

        private const val MAX_VIEWERS = 50
        private const val MAX_EVENTS = 200
        private const val MAX_POINTS = 4_000
        private const val MAX_STROKES = 200
        private const val MAX_TEXT = 200
        private const val MAX_WHEEL = 1_200

        fun css(color: Int) = "#%06x".format(color)
        fun encode(bytes: ByteArray): String = Base64.getEncoder().encodeToString(bytes)
        fun decode(text: String): ByteArray? = try {
            Base64.getDecoder().decode(text).takeIf { it.isNotEmpty() }
        } catch (_: IllegalArgumentException) {
            null
        }
    }
}

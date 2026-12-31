package app.nectar.core.matrix.calls

import app.nectar.core.matrix.calls.ScreenSharing.ControlEvent
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Several copies of Nectar in one call, wired to each other without a server. */
class ScreenSharingTest {

    private var now = 1_000L
    private val inCall = mutableSetOf<String>()
    private val everyone = mutableListOf<Person>()

    /** On its way. Arrives before anyone looks at or does anything. */
    private val mail = ArrayDeque<() -> Unit>()

    private fun deliver() {
        while (mail.isNotEmpty()) mail.removeFirst()()
    }

    private inner class Person(val user: String, encrypted: Boolean = true, controllable: Boolean = true) : ScreenSharing.Line {
        val device = CallDevice(user, "DEV${user.length}$user".uppercase().filter(Char::isLetterOrDigit))
        val page = mutableListOf<JSONObject>()
        val sent = mutableListOf<Pair<CallDevice, JSONObject>>()

        /** Matrix messages, or packets, that never arrive. */
        var offline = false
        private val real = ScreenSharing(device, encrypted, this) { now }.apply { canControl = { controllable } }
        val sharing get() = real.also { deliver() }

        init {
            everyone += this
            inCall += user
        }

        override fun toDevice(to: CallDevice, content: JSONObject) {
            sent += to to content
            val other = everyone.firstOrNull { it.device == to } ?: return
            if (!offline) mail += { other.real.onToDevice(user, JSONObject(content.toString())) }
        }

        override fun toPage(message: JSONObject) {
            // The media server gives everyone every packet.
            if (message.optString("nectar") == "share-send") {
                if (offline) return
                everyone.filter { it !== this }.forEach { mail += { it.real.onPage(JSONObject().put("nectar", "share-packet").put("data", message.getString("data"))) } }
            } else {
                page += message
            }
        }

        override fun isInCall(userId: String) = userId in inCall
        override fun lookUpName(userId: String) {
            mail += { real.named(userId, userId.removePrefix("@").substringBefore(':').replaceFirstChar(Char::uppercase)) }
        }

        fun says(what: String, vararg more: Pair<String, Any>) =
            sharing.onPage(JSONObject().put("nectar", what).apply { more.forEach { (k, v) -> put(k, v) } })

        fun share(label: String = "screen:0:0") = says("share-started", "label" to label, "surface" to "monitor")
        fun watch(who: Person) = says("share-watch", "user" to who.user, "device" to who.device.deviceId)
        fun does(vararg events: String) = says("share-input", "events" to JSONArray(events.map(::JSONObject)))

        val view: JSONObject? get() = deliver().let { page }.lastOrNull { it.optString("nectar") == "share-view" }?.optJSONObject("view")
        val drawings get() = deliver().let { page }.filter { it.optString("nectar") == "share-events" }.flatMap { m -> m.getJSONArray("events").let { list -> (0 until list.length()).map(list::getJSONObject) } }

        fun control(): List<ControlEvent> = runBlocking {
            deliver()
            generateSequence { runBlocking { withTimeoutOrNull(20) { sharing.control.first() } } }.toList()
        }
    }

    private val anna = Person("@anna:x")
    private val dana = Person("@dana:x")

    private fun danaInControl() {
        anna.share()
        dana.watch(anna)
        dana.says("share-ask")
        anna.sharing.allow(anna.sharing.mine.value!!.asking!!)
        assertEquals("granted", dana.view!!.getString("you"))
        anna.control()
    }

    @Test
    fun `a viewer appears by name and may draw, but not control`() {
        anna.share("window:4242:0")
        dana.watch(anna)
        val share = anna.sharing.mine.value!!
        assertEquals(ShareSource(ShareSource.Kind.Window, 4242), share.source)
        assertEquals(listOf("Dana"), share.viewers.map { it.name })
        assertTrue(dana.view!!.getBoolean("draw"))
        assertTrue(dana.view!!.getBoolean("control"))
        assertEquals("none", dana.view!!.getString("you"))

        dana.does("""{"t":"move","x":0.5,"y":0.5}""", """{"t":"button","b":0,"down":true,"x":0.5,"y":0.5}""", """{"t":"text","s":"rm"}""")
        assertEquals(emptyList<ControlEvent>(), anna.control())
    }

    @Test
    fun `control is asked for, allowed, used and taken back`() {
        anna.share()
        dana.watch(anna)
        dana.says("share-ask")
        assertEquals("asked", dana.view!!.getString("you"))
        val asking = anna.sharing.mine.value!!.asking!!
        assertEquals("Dana", asking.name)
        anna.sharing.allow(asking)
        assertEquals("Dana", anna.sharing.mine.value!!.controller!!.name)

        dana.does(
            """{"t":"move","x":0.25,"y":2}""",
            """{"t":"button","b":2,"down":true,"x":0.25,"y":0.5}""",
            """{"t":"key","code":"KeyY","key":"z","down":true}""",
            """{"t":"text","s":"h\u0007i"}""",
        )
        assertEquals(
            listOf(
                ControlEvent.Started(ShareSource(ShareSource.Kind.Screen, 0), asking),
                ControlEvent.Input(RemoteInput.Move(0.25, 1.0)),
                ControlEvent.Input(RemoteInput.Press(RemoteInput.Button.Right, true, 0.25, 0.5)),
                ControlEvent.Input(RemoteInput.Key('Z'.code, false, true)),
                ControlEvent.Input(RemoteInput.Text("hi")),
            ),
            anna.control(),
        )

        anna.sharing.stopControl()
        assertEquals("none", dana.view!!.getString("you"))
        dana.does("""{"t":"text","s":"more"}""")
        assertEquals(listOf(ControlEvent.Stopped), anna.control())
    }

    @Test
    fun `an answer only counts for whoever was asked about`() {
        val sam = Person("@sam:x")
        anna.share()
        dana.watch(anna)
        sam.watch(anna)
        dana.says("share-ask")
        val dana1 = anna.sharing.mine.value!!.asking!!
        sam.says("share-ask")
        assertEquals("busy", sam.view!!.getString("you"))
        dana.says("share-release")
        sam.says("share-ask")
        // Clicked just as the question changed from Dana to Sam.
        anna.sharing.allow(dana1)
        assertNull(anna.sharing.mine.value!!.controller)
        assertEquals("Sam", anna.sharing.mine.value!!.asking!!.name)
    }

    @Test
    fun `only one person has control, and others can't use it`() {
        val sam = Person("@sam:x")
        danaInControl()
        sam.watch(anna)
        sam.does("""{"t":"text","s":"hi"}""")
        sam.says("share-ask")
        assertEquals("busy", sam.view!!.getString("you"))
        assertEquals(emptyList<ControlEvent>(), anna.control())
        anna.sharing.giveControl(anna.sharing.mine.value!!.viewers.single { it.name == "Sam" })
        assertEquals("none", dana.view!!.getString("you"))
        dana.does("""{"t":"text","s":"still me?"}""")
        assertEquals(listOf("Stopped", "Started"), anna.control().map { it::class.simpleName })
    }

    @Test
    fun `a refusal sticks for a while, and silence is a no`() {
        anna.share()
        dana.watch(anna)
        dana.says("share-ask")
        anna.sharing.refuse(anna.sharing.mine.value!!.asking!!)
        dana.says("share-ask")
        assertEquals("refused", dana.view!!.getString("you"))
        assertNull(anna.sharing.mine.value!!.asking)
        // Nor does leaving and coming back help.
        dana.says("share-unwatch")
        dana.watch(anna)
        dana.says("share-ask")
        assertEquals("refused", dana.view!!.getString("you"))
        assertNull(anna.sharing.mine.value!!.asking)

        now += ScreenSharing.ASK_AGAIN_MS + 1
        dana.says("share-ask")
        assertNotNull(anna.sharing.mine.value!!.asking)
        now += ScreenSharing.ASK_FOR_MS + 1
        anna.sharing.tick()
        assertNull(anna.sharing.mine.value!!.asking)
        assertEquals("refused", dana.view!!.getString("you"))
    }

    @Test
    fun `control ends with the share, and a new share starts without it`() {
        danaInControl()
        anna.share("window:7:0")
        assertEquals(listOf(ControlEvent.Stopped), anna.control())
        assertNull(anna.sharing.mine.value!!.controller)
        assertNull(dana.view)
        now += 2_000
        dana.sharing.tick()
        assertEquals("none", dana.view!!.getString("you"))
        dana.does("""{"t":"text","s":"hi"}""")
        assertEquals(emptyList<ControlEvent>(), anna.control())
    }

    @Test
    fun `control ends when they go quiet or leave the call`() {
        danaInControl()
        dana.offline = true
        now += ScreenSharing.LET_GO_MS + 1
        anna.sharing.tick()
        anna.sharing.tick()
        assertEquals(listOf(ControlEvent.Input(RemoteInput.LetGo)), anna.control())
        now += ScreenSharing.CONTROLLER_GONE_MS
        anna.sharing.tick()
        assertEquals(listOf(ControlEvent.Stopped), anna.control())

        dana.offline = false
        anna.sharing.giveControl(anna.sharing.mine.value!!.viewers.single())
        anna.control()
        inCall -= dana.user
        anna.sharing.tick()
        assertEquals(listOf(ControlEvent.Stopped), anna.control())
        assertEquals(emptyList<ShareViewer>(), anna.sharing.mine.value!!.viewers)
    }

    @Test
    fun `someone with nothing to say keeps control`() {
        danaInControl()
        repeat(30) {
            now += 1_000
            dana.sharing.tick()
            anna.sharing.tick()
        }
        assertNotNull(anna.sharing.mine.value!!.controller)
        assertEquals(emptyList<ControlEvent>(), anna.control())
    }

    @Test
    fun `no control without encryption, or of something that can't be controlled`() {
        val open = Person("@open:x", encrypted = false)
        val phone = Person("@phone:x", controllable = false)
        for ((who, why) in listOf(open to MyShare.Control.NotEncrypted, phone to MyShare.Control.Unsupported)) {
            who.share()
            dana.watch(who)
            assertFalse(dana.view!!.getBoolean("control"))
            assertEquals(why, who.sharing.mine.value!!.control)
            dana.says("share-ask")
            who.sharing.giveControl(who.sharing.mine.value!!.viewers.single())
            assertNull(who.sharing.mine.value!!.controller)
            dana.says("share-unwatch")
        }
    }

    @Test
    fun `strangers get no answer`() {
        val eve = Person("@eve:x")
        inCall -= eve.user
        anna.share()
        eve.watch(anna)
        assertEquals(emptyList<Pair<CallDevice, JSONObject>>(), anna.sent)
        // Nor can they pass themselves off as the one who shares.
        dana.watch(anna)
        val before = dana.view!!.toString()
        dana.sharing.onToDevice(eve.user, JSONObject(anna.sent.last().second.toString()).put("you", "granted"))
        assertEquals(before, dana.view!!.toString())
    }

    @Test
    fun `packets can't be repeated, changed or sent by someone else`() {
        danaInControl()
        listOf(anna, dana).forEach { it.says("share-link", "open" to true) }
        // The same key as Dana's, by way of what Anna sent her.
        val state = anna.sent.last { it.first == dana.device && it.second.getString("kind") == "state" }.second
        val line = ShareLine(ScreenSharing.decode(state.getString("line"))!!, ScreenSharing.decode(state.getString("key"))!!, sharer = false)
        repeat(100) { line.seal("[]") }
        val packet = line.seal("""[{"t":"text","s":"once"}]""")
        repeat(2) { anna.says("share-packet", "data" to ScreenSharing.encode(packet)) }
        assertEquals(1, anna.control().size)

        val changed = line.seal("""[{"t":"text","s":"twice"}]""").also { it[it.size - 1] = (it[it.size - 1] + 1).toByte() }
        anna.says("share-packet", "data" to ScreenSharing.encode(changed))
        val wrongKey = ShareLine(ScreenSharing.decode(state.getString("line"))!!, ByteArray(ShareLine.KEY_BYTES), sharer = false)
        repeat(200) { wrongKey.seal("[]") }
        anna.says("share-packet", "data" to ScreenSharing.encode(wrongKey.seal("""[{"t":"text","s":"no"}]""")))
        assertEquals(emptyList<ControlEvent>(), anna.control())
    }

    @Test
    fun `everyone sees what anyone draws, until it fades or is wiped`() {
        val sam = Person("@sam:x")
        anna.share()
        dana.watch(anna)
        sam.watch(anna)
        sam.says("share-link", "open" to true) // Sam has the fast way, the others don't.
        dana.does("""{"t":"draw","id":5,"p":[0.1,0.1,0.2,0.2]}""")
        dana.does("""{"t":"draw","id":5,"p":[0.3,0.3]}""")
        val stroke = anna.sharing.strokes.value.single()
        assertEquals("Dana", stroke.name)
        assertEquals(listOf(0.1f, 0.1f, 0.2f, 0.2f, 0.3f, 0.3f), stroke.points)
        assertEquals(2, sam.drawings.size)
        assertEquals("Dana", sam.drawings[0].getString("name"))
        assertEquals("she has drawn that herself", 0, dana.drawings.size)

        anna.sharing.draw(1, listOf(0.5f, 0.5f))
        assertEquals(1, dana.drawings.size)
        dana.does("""{"t":"clear"}""")
        assertEquals(listOf(0), anna.sharing.strokes.value.map { it.by })
        now += ScreenSharing.STROKE_MS
        anna.sharing.tick()
        assertEquals(emptyList<ShareStroke>(), anna.sharing.strokes.value)

        anna.sharing.setDrawing(false)
        assertFalse(dana.view!!.getBoolean("draw"))
        dana.does("""{"t":"draw","id":6,"p":[0.1,0.1]}""")
        assertEquals(emptyList<ShareStroke>(), anna.sharing.strokes.value)
    }

    @Test
    fun `a viewer finds a share that Nectar hears about later, and comes back after losing track`() {
        dana.watch(anna)
        assertNull(dana.view)
        anna.share()
        now += ScreenSharing.HELLO_AGAIN_MS[0]
        dana.sharing.tick()
        assertNotNull(dana.view)

        dana.offline = true
        now += ScreenSharing.GONE_MS + 1
        anna.sharing.tick()
        dana.sharing.tick()
        assertEquals(0, anna.sharing.mine.value!!.viewers.size)
        assertNull(dana.view)
        dana.offline = false
        now += ScreenSharing.HELLO_AGAIN_MS.last()
        dana.sharing.tick()
        assertNotNull(dana.view)
        dana.does("""{"t":"draw","id":1,"p":[0.1,0.1]}""")
        assertEquals(1, anna.sharing.strokes.value.size)
    }

    @Test
    fun `chromium's names for what's shared`() {
        assertEquals(ShareSource(ShareSource.Kind.Screen, 1), ShareSource.of("screen:1:0", "monitor"))
        assertEquals(ShareSource(ShareSource.Kind.Window, 132456), ShareSource.of("window:132456:0", "window"))
        assertEquals(ShareSource(ShareSource.Kind.Tab), ShareSource.of("web-contents-media-stream://3:1", "browser"))
        assertEquals(ShareSource(ShareSource.Kind.Window), ShareSource.of("Some title", "window"))
    }

    @Test
    fun `private messages go through the SDK's widget line`() {
        val text = WidgetMessages.sendToDevice("w", "id", ScreenSharing.EVENT, dana.device, JSONObject().put("kind", "ask"))
        assertTrue("the SDK needs the action first", text.indexOf("\"action\"") < text.indexOf("\"data\""))
        val request = JSONObject(text)
        assertEquals("fromWidget", request.getString("api"))
        val content = request.getJSONObject("data").getJSONObject("messages").getJSONObject(dana.user).getJSONObject(dana.device.deviceId)
        assertEquals("ask", content.getString("kind"))

        fun incoming(type: String) = """{"api":"toWidget","widgetId":"w","requestId":"r","action":"send_to_device","data":{"type":"$type","sender":"@dana:x","content":{"kind":"ask"},"encrypted":true}}"""
        assertEquals("@dana:x", WidgetMessages.privateMessage(incoming(ScreenSharing.EVENT), ScreenSharing.EVENT)!!.sender)
        assertNull("Element Call's own keys", WidgetMessages.privateMessage(incoming("io.element.call.encryption_keys"), ScreenSharing.EVENT))
    }
}

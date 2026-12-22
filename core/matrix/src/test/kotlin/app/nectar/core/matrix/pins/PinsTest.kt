package app.nectar.core.matrix.pins

import app.nectar.core.matrix.timeline.EventRef
import app.nectar.core.matrix.timeline.MessageBody
import app.nectar.core.matrix.timeline.ReplyPreview
import app.nectar.core.matrix.timeline.SendState
import app.nectar.core.matrix.timeline.TextStyle
import app.nectar.core.matrix.timeline.TimelineEntry
import java.io.IOException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PinsTest {

    private val me = "@me:x.org"
    private val scope = CoroutineScope(Job() + Dispatchers.Default)

    @After
    fun stop() = scope.cancel()

    private fun notice(
        body: String,
        at: Long,
        about: String? = "\$a",
        sender: String = "@whatsapp_61400000000:x.org",
        style: TextStyle = TextStyle.Notice,
    ) = TimelineEntry.Message(
        "k$at", EventRef.Remote("\$n$at"), sender, null, null, sender == me, at, MessageBody.Text(body, style), false, emptyList(), SendState.Sent,
        inReplyTo = about?.let { ReplyPreview(it, null, null, null, ReplyPreview.State.Loading) },
    )

    private fun pinned(vararg entries: TimelineEntry) = PinNotices.read(entries.toList(), me).pinned

    private fun records(vararg r: Pair<String, PinRecord>) = PinRecords(mapOf(*r))

    @Test
    fun readsBridgeNotices() {
        assertEquals(setOf("\$a"), pinned(notice("Pinned a message", 1)))
        assertEquals(setOf("\$a"), pinned(notice("Pinned a message", 1, sender = "@signal_abc:x.org")))
        // Pinned from your own phone.
        assertEquals(setOf("\$a"), pinned(notice("Pinned a message", 1, sender = me)))
        assertEquals(emptySet<String>(), pinned(notice("Pinned a message", 1), notice("Unpinned a message", 2)))
        assertEquals(setOf("\$a"), pinned(notice("Pinned a message", 3), notice("Unpinned a message", 2)))
    }

    @Test
    fun ignoresWhatIsNotABridgeNotice() {
        assertEquals(emptySet<String>(), pinned(notice("Pinned a message", 1, style = TextStyle.Normal)))
        assertEquals(emptySet<String>(), pinned(notice("Pinned a message", 1, about = null)))
        assertEquals(emptySet<String>(), pinned(notice("Pinned a message", 1, sender = "@friend:x.org")))
        assertEquals(emptySet<String>(), pinned(notice("Pinned a message", 1, sender = "@whatsapp_1:evil.example")))
        assertEquals(emptySet<String>(), pinned(notice("Pinned a message to the fridge", 1)))
    }

    @Test
    fun latestChangeWinsInAnyOrder() {
        val pin = records("\$a" to PinRecord(true, 5))
        val unpin = records("\$a" to PinRecord(false, 9))
        assertEquals(emptySet<String>(), pin.merge(unpin).pinned)
        assertEquals(emptySet<String>(), unpin.merge(pin).pinned)
        // The same second.
        val same = records("\$a" to PinRecord(false, 5))
        assertEquals(pin.merge(same), same.merge(pin))
        assertEquals(emptySet<String>(), pin.merge(same).pinned)
    }

    @Test
    fun yourChangeBeatsAFastClock() {
        val ahead = records("\$a" to PinRecord(true, 1_000))
        assertEquals(emptySet<String>(), ahead.merge(ahead.change("\$a", pinned = false, nowMillis = 10)).pinned)
    }

    @Test
    fun keepsTheNewestWhenThereAreTooMany() {
        val many = PinRecords((1..PinRecords.MAX_PINNED + 5).associate { "\$$it" to PinRecord(true, it.toLong()) })
        val kept = PinRecords().merge(many)
        assertEquals(PinRecords.MAX_PINNED, kept.byEvent.size)
        assertTrue("\$1" !in kept.pinned)
        // Seeing the dropped ones again changes nothing, so it isn't saved over and over.
        assertEquals(kept, kept.merge(many))
        assertTrue(kept.encode().toByteArray().size < 48_000)
    }

    @Test
    fun survivesEncoding() {
        val r = records("\$a" to PinRecord(true, 5), "\$b" to PinRecord(false, 6))
        assertEquals(r, PinRecords.decode(r.encode()))
        assertEquals(PinRecords(), PinRecords.decode(null))
        assertEquals(PinRecords(), PinRecords.decode("not json"))
        assertEquals(PinRecords(), PinRecords.decode("""{"events":{"a":3,"b":{}}}"""))
    }

    @Test
    fun savingKeepsWhatAnotherDeviceSaved() = runBlocking {
        var stored: String? = records("\$other" to PinRecord(true, 5)).encode()
        val pins = RoomPins({ stored }, { stored = it }, scope)
        pins.set("\$a", pinned = true)
        assertEquals(setOf("\$other", "\$a"), PinRecords.decode(stored).pinned)
        assertEquals(setOf("\$other", "\$a"), pins.records.value.pinned)
        pins.set("\$other", pinned = false)
        assertEquals(setOf("\$a"), pins.records.value.pinned)
    }

    @Test
    fun aChangeThatIsNotSavedIsNotShown() = runBlocking {
        val pins = RoomPins({ null }, { throw IOException("offline") }, scope)
        assertTrue(runCatching { pins.set("\$a", pinned = true) }.isFailure)
        assertEquals(emptySet<String>(), pins.records.value.pinned)
        // One read from the chat is shown regardless: it's a fact, not a request.
        pins.observe(records("\$b" to PinRecord(true, 5)))
        assertEquals(setOf("\$b"), pins.records.value.pinned)
    }
}

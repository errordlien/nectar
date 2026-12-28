package app.nectar.core.matrix.scheduling

import app.nectar.core.matrix.mentions.MentionSpan
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ScheduledMessageTest {

    private val server = ScheduledMessage("a", "!r:x", "Room", "hi", 1_000_000, ScheduledMessage.Delivery.Server("syd123"))
    private val device = ScheduledMessage(
        "b", "!r:x", "Room", "multi\nline \"quoted\"", 2_000_000,
        ScheduledMessage.Delivery.Device("Couldn't reach your server"), lastError = "timeout",
    )

    @Test
    fun codecRoundTrips() {
        val decoded = ScheduledMessageCodec.decode(ScheduledMessageCodec.encode(listOf(server, device)))
        assertEquals(listOf(server, device), decoded)
    }

    @Test
    fun mentionsSurvive() {
        val m = server.copy(body = "@Ana hi", mentions = listOf(MentionSpan(0, 4, "@ana:x")))
        assertEquals(listOf(m), ScheduledMessageCodec.decode(ScheduledMessageCodec.encode(listOf(m))))
    }

    @Test
    fun codecSkipsBrokenEntriesAndEmptyFiles() {
        assertEquals(emptyList<ScheduledMessage>(), ScheduledMessageCodec.decode(""))
        val json = """{"version":1,"messages":[{"id":"x"},${ScheduledMessageCodec.encode(listOf(server)).substringAfter("[").substringBeforeLast("]")}]}"""
        assertEquals(listOf(server), ScheduledMessageCodec.decode(json))
    }

    @Test
    fun nullReasonSurvives() {
        val m = device.copy(delivery = ScheduledMessage.Delivery.Device(null), lastError = null)
        assertEquals(listOf(m), ScheduledMessageCodec.decode(ScheduledMessageCodec.encode(listOf(m))))
    }

    @Test
    fun timing() {
        assertTrue(ScheduleTiming.shouldSendNow(sendAtMillis = 1_000, nowMillis = 2_000))
        assertTrue(ScheduleTiming.shouldSendNow(sendAtMillis = 5_000, nowMillis = 1_000))
        assertFalse(ScheduleTiming.shouldSendNow(sendAtMillis = 60_000, nowMillis = 1_000))
        assertEquals(0, ScheduleTiming.delayMs(1_000, 2_000))
        assertEquals(59_000, ScheduleTiming.delayMs(60_000, 1_000))
    }

    @Test
    fun staleJobsAreNotDue() {
        assertTrue(ScheduleTiming.isDue(sendAtMillis = 10_000, nowMillis = 10_000))
        assertTrue(ScheduleTiming.isDue(sendAtMillis = 10_000, nowMillis = 6_000))
        // An alarm for the old time after the message was moved an hour later.
        assertFalse(ScheduleTiming.isDue(sendAtMillis = 3_600_000, nowMillis = 10_000))
    }

    @Test
    fun onlyServerMessagesSettleAfterGrace() {
        assertFalse(ScheduleTiming.isSettled(server, server.sendAtMillis + 1))
        assertTrue(ScheduleTiming.isSettled(server, server.sendAtMillis + ScheduleTiming.SERVER_GRACE_MS + 1))
        assertFalse(ScheduleTiming.isSettled(device, device.sendAtMillis + 10 * ScheduleTiming.SERVER_GRACE_MS))
    }
}

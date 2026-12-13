package app.nectar.core.matrix.scheduling

/** Pure timing rules, split out so they can be unit tested without the SDK. */
internal object ScheduleTiming {
    /**
     * Anything due within this window is sent straight away instead of being
     * scheduled: a delayed event that short isn't worth the round trip.
     */
    const val SEND_NOW_THRESHOLD_MS = 5_000L

    /** How long after its send time a server-held message is assumed delivered. */
    const val SERVER_GRACE_MS = 60_000L

    fun delayMs(sendAtMillis: Long, nowMillis: Long): Long = (sendAtMillis - nowMillis).coerceAtLeast(0)

    fun shouldSendNow(sendAtMillis: Long, nowMillis: Long): Boolean =
        delayMs(sendAtMillis, nowMillis) < SEND_NOW_THRESHOLD_MS

    /** How early a background job may send (alarms and jobs can fire a touch before time). */
    const val EARLY_TOLERANCE_MS = 5_000L

    /** False for a job left over from before the message was moved later. */
    fun isDue(sendAtMillis: Long, nowMillis: Long): Boolean = nowMillis >= sendAtMillis - EARLY_TOLERANCE_MS

    /**
     * Server-held messages drop off the list once their time has passed; the
     * real event then shows up in the timeline. On-device ones stay until the
     * job has actually sent them.
     */
    fun isSettled(message: ScheduledMessage, nowMillis: Long): Boolean =
        message.delivery is ScheduledMessage.Delivery.Server &&
            nowMillis > message.sendAtMillis + SERVER_GRACE_MS
}

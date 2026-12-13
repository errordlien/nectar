package app.nectar.core.matrix.scheduling

/**
 * Wakes the app to send an on-device scheduled message. Implemented in :app
 * (WorkManager, plus an exact alarm when the user allows one) so this module
 * stays free of Android job plumbing.
 */
interface DeviceScheduler {
    /** Schedules [id], replacing any earlier schedule for it (new message or edited time). */
    fun enqueue(id: String, sendAtMillis: Long)

    /** Makes sure [id] is scheduled without disturbing a job that's already queued or running. */
    fun ensure(id: String, sendAtMillis: Long)

    fun cancel(id: String)
}

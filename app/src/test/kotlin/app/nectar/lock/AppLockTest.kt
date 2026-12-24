package app.nectar.lock

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AppLockTest {

    private var enabled = true
    private var after = LockAfter.Immediately
    private var time = 1_000L
    private fun lock() = AppLock({ enabled }, { after }, { time })

    private fun AppLock.open() {
        onStarted()
        onResumed()
    }

    private fun AppLock.leaveFor(millis: Long) {
        onStopped(changingConfiguration = false)
        time += millis
        open()
    }

    private fun unlocked() = lock().apply {
        open()
        unlock()
    }

    @Test
    fun `starts locked only when turned on`() {
        assertTrue(lock().locked.value)
        enabled = false
        assertFalse(lock().locked.value)
    }

    @Test
    fun `locks as soon as you leave`() {
        val lock = unlocked()
        lock.leaveFor(0)
        assertTrue(lock.locked.value)
    }

    @Test
    fun `waits as long as asked to`() {
        after = LockAfter.OneMinute
        val lock = unlocked()
        lock.leaveFor(59_999)
        assertFalse(lock.locked.value)
        lock.leaveFor(60_000)
        assertTrue(lock.locked.value)
    }

    @Test
    fun `never locks when turned off`() {
        enabled = false
        val lock = lock()
        lock.open()
        lock.leaveFor(1_000_000)
        assertFalse(lock.locked.value)
    }

    @Test
    fun `rotating isn't leaving`() {
        val lock = unlocked()
        lock.onStopped(changingConfiguration = true)
        lock.open()
        assertFalse(lock.locked.value)
    }

    @Test
    fun `moving between Nectar's own screens isn't leaving`() {
        val lock = unlocked()
        lock.open()
        lock.onStopped(changingConfiguration = false)
        lock.open()
        lock.onStopped(changingConfiguration = false)
        assertFalse(lock.locked.value)
    }

    @Test
    fun `picking a photo doesn't lock, unless it takes too long`() {
        val lock = unlocked()
        lock.onLaunchForResult()
        lock.leaveFor(AppLock.RESULT_GRACE_MS - 1)
        assertFalse(lock.locked.value)
        lock.onLaunchForResult()
        lock.leaveFor(AppLock.RESULT_GRACE_MS)
        assertTrue(lock.locked.value)
    }

    @Test
    fun `the grace for picking a photo is used up by coming back`() {
        val lock = unlocked()
        lock.onLaunchForResult()
        lock.leaveFor(1_000)
        lock.leaveFor(1_000)
        assertTrue(lock.locked.value)
    }

    @Test
    fun `asks once by itself, then again after leaving`() {
        val lock = lock()
        lock.open()
        assertTrue(lock.takePrompt())
        assertFalse(lock.takePrompt())
        lock.leaveFor(1_000)
        assertTrue(lock.takePrompt())
    }

    @Test
    fun `cancelling Android's PIN screen doesn't bring it straight back`() {
        val lock = lock()
        lock.open()
        assertTrue(lock.takePrompt())
        lock.onLaunchForResult()
        lock.leaveFor(1_000)
        assertTrue(lock.locked.value)
        assertFalse(lock.takePrompt())
    }

    @Test
    fun `signed out, there's nothing to lock`() {
        val lock = lock()
        lock.signedOut = true
        assertFalse(lock.locked.value)
        lock.open()
        lock.leaveFor(1_000)
        assertFalse(lock.locked.value)
        lock.signedOut = false
        lock.leaveFor(1_000)
        assertTrue(lock.locked.value)
    }

    @Test
    fun `closes in the background once the time is up`() {
        after = LockAfter.OneMinute
        val lock = unlocked()
        assertFalse(lock.isClosed)
        lock.onStopped(changingConfiguration = false)
        lock.lockIfDue()
        assertEquals(60_000L, lock.lockDueIn)
        assertFalse(lock.isClosed)
        time += 60_000
        assertTrue(lock.isClosed)
        assertFalse(lock.locked.value)
        lock.lockIfDue()
        assertTrue(lock.locked.value)
        assertTrue(lock.takePrompt())
    }

    @Test
    fun `isn't closed while in use, picking a photo or turned off`() {
        val lock = unlocked()
        time += 1_000_000
        assertFalse(lock.isClosed)
        lock.onLaunchForResult()
        lock.onStopped(changingConfiguration = false)
        assertFalse(lock.isClosed)
        lock.open()
        enabled = false
        lock.onStopped(changingConfiguration = false)
        assertFalse(lock.isClosed)
    }
}

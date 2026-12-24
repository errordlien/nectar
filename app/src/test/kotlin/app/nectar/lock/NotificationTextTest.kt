package app.nectar.lock

import app.nectar.prefs.NotificationText
import app.nectar.prefs.Prefs
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class NotificationTextTest {

    @Test
    fun `hidden only while locked, unless told otherwise`() {
        assertTrue(Prefs().hidesNotificationText(locked = true))
        assertFalse(Prefs().hidesNotificationText(locked = false))
    }

    @Test
    fun `a choice holds whether or not it's locked`() {
        for (locked in listOf(true, false)) {
            assertFalse(Prefs(notificationText = NotificationText.AlwaysShow).hidesNotificationText(locked))
            assertTrue(Prefs(notificationText = NotificationText.AlwaysHide).hidesNotificationText(locked))
        }
    }
}

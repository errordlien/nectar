package app.nectar.prefs

import app.nectar.core.matrix.contacts.ChatListSort
import app.nectar.core.matrix.settings.SettingName
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SyncedPrefsTest {
    private fun Prefs.with(name: SettingName, value: Any?) = with(name, value, setOf("en", "de"))

    @Test
    fun `every synced setting comes back the same`() {
        val changed = Prefs(
            theme = ThemeMode.Dark,
            sendReadReceipts = false,
            sendTypingNotifications = false,
            showLinkPreviews = false,
            autoEmoji = false,
            mergeContactsInChatList = false,
            chatListSort = ChatListSort.NameAscending,
            translateTo = "de",
        )
        assertTrue(changed.synced().values.none { it == null })
        assertEquals(changed, changed.synced().entries.fold(Prefs()) { p, (name, value) -> p.with(name, value) })
        assertEquals(Prefs(), Prefs().synced().entries.fold(changed) { p, (name, value) -> p.with(name, value) })
        assertTrue(Prefs().synced().values.all { it == null })
    }

    @Test
    fun `what this phone can't use becomes the default`() {
        val dark = Prefs(theme = ThemeMode.Dark, translateTo = "de")
        assertEquals(ThemeMode.System, dark.with(SettingName.THEME, "sepia").theme)
        assertEquals(ThemeMode.System, dark.with(SettingName.THEME, true).theme)
        assertNull(dark.with(SettingName.TRANSLATE_TO, "tlh").translateTo)
    }

    @Test
    fun `the server can't get at links in encrypted chats`() {
        val off = Prefs(showLinkPreviews = false, previewsInEncryptedChats = true)
        assertFalse(off.with(SettingName.LINK_PREVIEWS, true).previewsInEncryptedChats)
        assertFalse(off.with(SettingName.LINK_PREVIEWS, null).previewsInEncryptedChats)
        // Already on here, so nothing changes.
        assertTrue(Prefs(previewsInEncryptedChats = true).with(SettingName.LINK_PREVIEWS, true).previewsInEncryptedChats)
    }
}

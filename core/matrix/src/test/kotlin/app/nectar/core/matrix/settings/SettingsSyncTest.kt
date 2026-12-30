package app.nectar.core.matrix.settings

import java.io.File
import java.io.IOException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SettingsSyncTest {
    private val files = ArrayList<File>()

    @After
    fun tidy() = files.forEach { it.delete() }

    private var clock = 1_000L

    /** One account's data on the server. Every device sees a change at once. */
    private class Server : SettingsStore {
        val data = HashMap<String, String>()
        var offline = false
        var writes = 0
        var fetches = 0
        var onFetch: () -> Unit = {}

        override suspend fun cached(section: String) = data[section]
        override suspend fun fetch(section: String): String? {
            if (offline) throw IOException("offline")
            fetches++
            return data[section].also { onFetch() }
        }
        override suspend fun store(section: String, json: String) {
            if (offline) throw IOException("offline")
            writes++
            data[section] = json
        }

        fun value(name: SettingName) = SettingsDoc.parse(data[name.section])[name.name]
    }

    private inner class Device(val server: Server, val user: String = "@me:x", vararg start: Pair<SettingName, Any?>) : SyncedSettings {
        override val enabled = MutableStateFlow(true)
        override val changes = MutableStateFlow(mapOf(THEME to null, EMOJI to null) + start)
        val file = File.createTempFile("settings", ".json").also { it.delete(); files += it }
        var sync = open()

        fun open(server: Server = this.server, user: String = this.user) = SettingsSync(user, this, server, file, now = { clock++ }, jitterMs = 0)
        override fun current(): Map<SettingName, Any?> = changes.value
        override fun apply(changes: Map<SettingName, Any?>): Map<SettingName, Any?> {
            // This app only knows two themes.
            this.changes.value += changes.mapValues { (name, value) -> value.takeIf { name != THEME || it == "dark" || it == "light" } }
            return current()
        }

        operator fun get(name: SettingName) = current()[name]
        operator fun set(name: SettingName, value: Any?) { changes.value += name to value }
    }

    @Test
    fun `a change reaches the other device, and so does going back to the default`() = runBlocking {
        val server = Server()
        val phone = Device(server)
        val pc = Device(server)
        phone.sync.sync(); pc.sync.sync()
        assertEquals(0, server.writes)

        phone[THEME] = "dark"
        phone.sync.sync(); pc.sync.sync()
        assertEquals("dark", pc[THEME])

        pc[THEME] = null
        pc.sync.sync(); phone.sync.sync()
        assertNull(phone[THEME])
    }

    @Test
    fun `a new device takes what the account has, and adds what it lacks`() = runBlocking {
        val server = Server()
        val phone = Device(server, start = arrayOf(THEME to "dark"))
        phone.sync.sync()
        val pc = Device(server, start = arrayOf(THEME to "light", EMOJI to false))
        pc.sync.sync(); phone.sync.sync()
        assertEquals("dark", pc[THEME])
        assertEquals(false, phone[EMOJI])
    }

    @Test
    fun `another account doesn't get this one's settings`() = runBlocking {
        val device = Device(Server(), start = arrayOf(THEME to "dark"))
        device.sync.sync()
        SettingsSync.forget(device.file, "@someone:else")
        assertTrue("docs" in device.file.readText())
        SettingsSync.forget(device.file, "@me:x")
        assertFalse("docs" in device.file.readText())

        val work = Server()
        val sync = device.open(work, "@work:x")
        sync.sync()
        assertEquals(0, work.writes)
        // What the person changes from now on is for the new account.
        device[EMOJI] = false
        sync.sync()
        assertEquals(false, work.value(EMOJI))
        assertNull(work.value(THEME))
    }

    @Test
    fun `changes made offline or while closed go out later`() = runBlocking {
        val server = Server()
        val phone = Device(server)
        phone.sync.sync()
        server.offline = true
        phone[THEME] = "dark"
        phone.sync.sync()
        phone.sync = phone.open()
        phone[EMOJI] = false
        phone.sync.sync()
        assertEquals(0, server.writes)
        server.offline = false
        phone.sync.sync()
        assertEquals("dark", server.value(THEME))
        assertEquals(false, server.value(EMOJI))
    }

    @Test
    fun `an overwritten change is put back`() = runBlocking {
        val server = Server()
        val phone = Device(server)
        val pc = Device(server)
        phone.sync.sync(); pc.sync.sync()
        val before = server.data[THEME.section]
        phone[THEME] = "dark"
        phone.sync.sync()
        // The PC wrote at the same moment, knowing nothing of it.
        server.data[THEME.section] = SettingsDoc.parse(before).set("language", "en-AU", clock++).encode()
        phone.sync.sync()
        assertEquals("dark", server.value(THEME))
        assertEquals("en-AU", SettingsDoc.parse(server.data[THEME.section])["language"])
    }

    @Test
    fun `a value from a newer app shows as the default and stays stored`() = runBlocking {
        val server = Server()
        server.data[THEME.section] = SettingsDoc.EMPTY.set("theme", "sepia", 1).encode()
        val phone = Device(server)
        phone.sync.sync(); phone.sync.sync()
        assertNull(phone[THEME])
        assertEquals("sepia", server.value(THEME))
        assertEquals(0, server.writes)
    }

    @Test
    fun `a change made while asking the server isn't undone`() = runBlocking {
        val server = Server()
        val phone = Device(server)
        phone.sync.sync()
        server.data[THEME.section] = SettingsDoc.EMPTY.set("theme", "dark", 1).encode()
        server.onFetch = { phone[THEME] = "light" }
        phone.sync.sync()
        assertEquals("light", phone[THEME])
        assertEquals("light", server.value(THEME))
    }

    @Test
    fun `a newer format is never written`() = runBlocking {
        val server = Server()
        val newer = """{"version":2,"entries":{}}"""
        server.data[THEME.section] = newer
        val phone = Device(server)
        phone[THEME] = "dark"
        phone.sync.sync(); phone.sync.sync()
        assertEquals(newer, server.data[THEME.section])
        assertEquals("dark", phone[THEME])
    }

    @Test
    fun `asks the server only when something changed`() = runBlocking {
        val server = Server()
        val phone = Device(server)
        phone.sync.sync()
        val before = server.fetches
        repeat(3) { phone.sync.sync() }
        assertEquals(before, server.fetches)
    }

    private companion object {
        val THEME = SettingName.THEME
        val EMOJI = SettingName.AUTO_EMOJI
    }
}

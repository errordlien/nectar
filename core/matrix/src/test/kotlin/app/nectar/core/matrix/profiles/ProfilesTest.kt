package app.nectar.core.matrix.profiles

import app.nectar.core.matrix.contacts.Network
import app.nectar.core.matrix.rooms.RoomListState
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ProfilesTest {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
    private val file = File.createTempFile("profiles", ".json").apply { delete() }

    /** The synced copy: only changes when sync brings a write back. */
    private var store: String? = null
    private val written = ArrayList<String>()
    private var found: ChatSources? = ChatSources(listOf(BridgedAccount("bot|1", Network.WhatsApp, "WhatsApp", "+61 1", setOf("!a"))))

    @After
    fun tidy() {
        scope.cancel()
        file.delete()
    }

    private fun profiles() = Profiles("@me:x", { store }, { _, json -> written += json }, { found }, file, scope)

    @Test
    fun `changes build on each other before sync brings them back`() = runBlocking {
        val profiles = profiles()
        val work = profiles.add("Work", 1)
        profiles.setShown("bot|1", work.id, false)
        val last = ProfileSet.decode(written.last())
        assertEquals(listOf("main", work.id), last.profiles.map { it.id })
        assertFalse(last.shows(work.id, "bot|1"))
    }

    @Test
    fun `another device's change isn't lost`() = runBlocking {
        val profiles = profiles()
        profiles.add("Work", 1)
        // Synced: ours, plus one added on the PC.
        store = ProfileSet.decode(written.last()).add(Profile("pc", "PC")).encode()
        profiles.add("Club", 2)
        assertEquals(listOf("", "Work", "PC", "Club"), ProfileSet.decode(written.last()).profiles.map { it.name })
    }

    @Test
    fun `just signed in, waits for the account's own profiles before changing them`() = runBlocking {
        val profiles = profiles()
        val rooms = MutableStateFlow(RoomListState(emptyList(), loaded = false))
        profiles.start(rooms)
        val adding = async(Dispatchers.Default) { profiles.add("Club", 2) }
        delay(100)
        assertTrue(written.isEmpty())
        store = ProfileSet().add(Profile("work", "Work")).encode()
        rooms.value = RoomListState(emptyList(), loaded = true)
        withTimeout(5_000) { adding.await() }
        assertEquals(listOf("", "Work", "Club"), ProfileSet.decode(written.last()).profiles.map { it.name })
    }

    @Test
    fun `remembers this device's profile, and hides the right chats from the start`() = runBlocking {
        val before = profiles()
        val work = before.add("Work", 1)
        before.setShown("bot|1", work.id, false)
        assertTrue(before.refreshSources())
        before.select(work.id)
        withTimeout(5_000) { while (!file.exists() || work.id !in org.json.JSONObject(file.readText()).optString("active")) delay(10) }

        val view = profiles().view.value
        assertEquals("Work", view.profile.name)
        assertTrue(view.ready)
        assertFalse(view.shows(room("!a")))
        assertTrue(view.shows(room("!b")))
    }

    @Test
    fun `a profile removed on another device gives way to the first`() = runBlocking {
        val profiles = profiles()
        val work = profiles.add("Work", 1)
        profiles.select(work.id)
        assertEquals(work.id, profiles.view.first { it.profile.id == work.id }.profile.id)
        profiles.remove(work.id)
        assertEquals("main", profiles.view.first { it.profile.id != work.id }.profile.id)
    }

    @Test
    fun `a server that can't say which account is which leaves it to the network`() = runBlocking {
        found = null
        val profiles = profiles()
        assertFalse(profiles.refreshSources())
        assertEquals(ChatSources(), profiles.view.first { it.sources != null }.sources)
    }
}

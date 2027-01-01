package app.nectar.core.matrix.swarm

import java.io.File
import java.io.IOException
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class SwarmLibraryTest {
    @get:Rule
    val temp = TemporaryFolder()

    private fun resource(name: String) = JSONObject(checkNotNull(javaClass.getResource("/$name")).readText())

    /** Made by Swarm's own code: a project with a doc and a chat in it, a deleted project, and a deleted doc. */
    private val fixture = resource("swarm-store.json")
    private val vector = resource("settings-sync-vectors.json").getJSONObject("secretStorage")
    private val keys = SwarmKeys.of(bytes64(fixture.getString("settingsKey"))!!)

    private inner class Fake : SwarmSource {
        override val userId: String = fixture.getString("user")
        val items = fixture.getJSONObject("items").let { all -> all.keys().asSequence().associateWith { bytes64(all.getString(it))!! } }.toMutableMap()
        val account = HashMap<String, JSONObject>()
        var tag = "t1"
        var down = false
        val asked = java.util.Collections.synchronizedList(ArrayList<String>())

        override suspend fun get(name: String): ByteArray? {
            if (down) throw IOException("offline")
            asked += name
            if (name.isNotEmpty()) return items[name]
            val list = JSONObject()
            items.forEach { (n, b) -> list.put(n, JSONObject().put("tag", tag).put("size", b.size)) }
            return JSONObject().put("at", "x").put("items", list).toString().encodeToByteArray()
        }

        override suspend fun accountData(type: String): JSONObject? = account[type]
    }

    private val source = Fake()
    private var saved: String? = null
    private var time = 0L
    private val folder by lazy { File(temp.root, "swarm") }
    private fun library() = SwarmLibrary(source, SwarmFiles(folder, { saved }, { saved = it })) { time }

    /** Starting and finishing can both be over before anyone looks, so this waits for the outcome instead. */
    private fun SwarmLibrary.lookFor(what: (SwarmState) -> Boolean): SwarmState = runBlocking {
        time += 60_000
        withTimeout(5_000) {
            // The last look may be just finishing, and then the first call does nothing.
            val asking = launch { while (true) { refresh(); delay(10) } }
            state.first { !it.loading && what(it) }.also { asking.cancel() }
        }
    }

    @Test
    fun `reads what Swarm stored`() {
        saved = keys.save()
        library().use { library ->
            val items = library.lookFor { it.access == SwarmAccess.Open }.items
            assertEquals(listOf("Project:p1", "Doc:p1/network.md", "Chat:c1"), items.map { it.key })

            val (project, doc, chat) = items
            assertEquals("Weekend", project.title)
            assertEquals(listOf("Keep it cheap", "Files: network.md, menu.pdf"), project.parts.map { it.text })
            assertEquals("Weekend", doc.project)
            assertTrue("Fortigate" in doc.parts.single().text)
            assertEquals("Café plans", chat.title)
            assertEquals("Weekend", chat.project)
            assertEquals("only the version Swarm shows", listOf(true, false), chat.parts.map { it.isOwn })
            assertEquals("Looking at Brisbane restaurants\n\nTry New Farm.", chat.parts[1].text)
        }
    }

    @Test
    fun `finds words in titles, docs and messages`() {
        saved = keys.save()
        library().use { library ->
            val items = library.lookFor { it.access == SwarmAccess.Open }.items
            fun find(q: String) = SwarmSearch.find(items, q).map { it.item.key to it.part }
            assertEquals(listOf("Doc:p1/network.md" to 0), find("fortig"))
            assertEquals(listOf("Chat:c1" to 1), find("farm new"))
            assertEquals("from the start of a word", emptyList<Any>(), find("risbane"))
            assertEquals("the title comes first", listOf("Doc:p1/network.md" to 0, "Project:p1" to 1), find("network"))
            assertEquals(listOf("Chat:c1" to null), find("café"))
            assertEquals(emptyList<Any>(), find("superseded"))
            assertEquals(emptyList<Any>(), find("a"))
        }
    }

    @Test
    fun `opens at the paragraph with the words`() {
        val item = SwarmItem("c", SwarmKind.Chat, "Trip", "Weekend", 1, listOf(SwarmPart("Hi\n\nthere", 1, true), SwarmPart("One\n \nTwo beaches\n\n\nThree", 2, false)))
        val hit = SwarmSearch.find(listOf(item), "beach").single()
        val page = SwarmPage.of(hit, "beach")
        assertEquals(listOf("You" to "Hi", null to "there", "AI" to "One", null to "Two beaches", null to "Three"), page.blocks.map { it.speaker to it.text })
        assertEquals(3, page.target)
        assertEquals("Chat in Weekend", hit.place)
    }

    @Test
    fun `fetches only what changed, and keeps copies encrypted`() {
        saved = keys.save()
        library().use { it.lookFor { s -> s.access == SwarmAccess.Open } }
        assertEquals(4, source.asked.size)
        assertEquals(3, folder.listFiles()!!.size)
        assertFalse(folder.listFiles()!!.any { "Fortigate" in it.readBytes().toString(Charsets.ISO_8859_1) })

        source.asked.clear()
        library().use { library ->
            library.lookFor { it.access == SwarmAccess.Open }
            assertEquals("a new start reads this device's copies", listOf(""), source.asked.toList())

            source.items.keys.removeAll { it.startsWith("c-") }
            assertEquals(2, library.lookFor { it.items.size == 2 }.items.size)
        }
        assertEquals("and what's gone there goes here", 2, folder.listFiles()!!.size)
    }

    @Test
    fun `keeps what it has when the server can't be reached`() {
        saved = keys.save()
        library().use { library ->
            library.lookFor { it.access == SwarmAccess.Open }
            source.down = true
            assertEquals(3, library.lookFor { it.problem != null }.items.size)
            source.down = false
            assertNull(library.lookFor { it.problem == null }.problem)
        }
    }

    @Test
    fun `says when there's nothing, or no key for it`() {
        library().use { assertEquals(emptyList<Any>(), it.lookFor { s -> s.access == SwarmAccess.Locked }.items) }
        saved = SwarmKeys.of(ByteArray(32)).save()
        library().use { it.lookFor { s -> s.access == SwarmAccess.Locked } }
        saved = null
        source.items.clear()
        library().use { it.lookFor { s -> s.access == SwarmAccess.Nothing } }
    }

    @Test
    fun `a file passed off as another is refused`() {
        val (rest, chat) = listOf('m', 'c').map { k -> source.items.keys.first { keys.made(it, k) } }
        assertNotNull(keys.open(source.userId, chat, source.items[chat]!!))
        assertNull(keys.open(source.userId, rest, source.items[chat]!!))
        assertNull(keys.open("@eve:example.org", chat, source.items[chat]!!))
    }

    @Test
    fun `the recovery key opens it, and isn't kept`() = runBlocking {
        val id = vector.getString("keyId")
        val typed = vector.getString("recoveryKey")
        library().use { library ->
            assertThrows(SwarmLockedException::class.java) { runBlocking { library.unlock(typed) } }
            source.account["m.secret_storage.default_key"] = JSONObject().put("key", id)
            source.account["m.secret_storage.key.$id"] = vector.getJSONObject("keyDescription")
            val nothing = assertThrows(SwarmLockedException::class.java) { runBlocking { library.unlock(typed) } }
            assertTrue("Swarm hasn't saved" in nothing.message!!)
            val wrong = assertThrows(SwarmLockedException::class.java) { runBlocking { library.unlock(typed.replace("EsTt", "EsTu")) } }
            assertTrue("isn't the recovery key" in wrong.message!!)
            assertNull(saved)

            source.account["net.hive.settings.key"] = vector.getJSONObject("secret")
            library.unlock(" $typed\n")
            assertEquals(SwarmKeys.of(bytes64(vector.getString("settingsKey"))!!).save(), saved)
            assertFalse("the settings key itself opens more than Nectar needs", vector.getString("settingsKey") in saved!!)
            library.lock()
            assertNull(saved)
            assertFalse(folder.exists())
        }
    }

    @Test
    fun `reads the key that verified devices share`() {
        val signing = bytes64(fixture.getString("signingKey"))!!
        assertArrayEquals(bytes64(fixture.getString("settingsKey")), DeviceEntry.open(fixture.getJSONObject("devices"), signing, source.userId))
        assertNull(DeviceEntry.open(fixture.getJSONObject("devices"), ByteArray(32), source.userId))
    }
}

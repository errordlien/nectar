package app.nectar.desktop.core

import app.nectar.core.matrix.MatrixSession
import app.nectar.core.matrix.MatrixSessionManager
import app.nectar.core.matrix.SessionStore
import app.nectar.core.matrix.StoredSession
import app.nectar.core.matrix.scheduling.DeviceScheduler
import app.nectar.core.matrix.timeline.ConversationTimeline
import app.nectar.core.matrix.timeline.MessageBody
import app.nectar.core.matrix.timeline.SendState
import app.nectar.core.matrix.timeline.TimelineEntry
import java.io.File
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.matrix.rustcomponents.sdk.Client
import org.matrix.rustcomponents.sdk.LogLevel
import org.matrix.rustcomponents.sdk.OAuthConfiguration
import org.matrix.rustcomponents.sdk.SyncService
import org.matrix.rustcomponents.sdk.TracingConfiguration
import org.matrix.rustcomponents.sdk.initPlatform

/**
 * Two people talk over a real Synapse, end-to-end encrypted, through the same
 * core code the apps use. Run by desktop/scripts/live-test.sh, in two steps:
 *
 * - "first" signs both in and leaves their data on disk;
 * - "upgrade" opens that data again. CI runs "first" with the Matrix SDK from
 *   main and "upgrade" with the pull request's, because the SDK converts its
 *   databases when it opens them and people can't go back afterwards.
 *
 * Skipped unless NECTAR_LIVE_STEP is set.
 */
class LiveServerTest {
    private val dir = File(System.getenv("NECTAR_LIVE_DIR") ?: "")

    @Test
    fun signInAndTalk() = step("first") {
        val alice = Person("alice").signIn()
        val bob = Person("bob").signIn()
        val roomId = alice.session.startDirectChat("@bob:live.test")
        dir.resolve("room").writeText(roomId)
        waitFor("bob to get the invite") {
            bob.session.rooms.state.first { s -> s.rooms.any { it.roomId == roomId && it.isInvite } }
        }
        bob.session.joinRoom(roomId)
        talk(alice, bob, roomId, "Laksa on Friday?", "Friday works")
        alice.close()
        bob.close()
    }

    @Test
    fun existingSignInStillWorks() = step("upgrade") {
        val roomId = dir.resolve("room").readText()
        val alice = Person("alice").reopen()
        val bob = Person("bob").reopen()
        for (person in listOf(alice, bob)) {
            waitFor("${person.name}'s chat list") {
                person.session.rooms.state.first { s -> s.rooms.any { it.roomId == roomId && it.isEncrypted } }
            }
            val chat = person.session.openConversation(roomId)
            chat.paginateBackwards()
            person.waitForMessage(chat, "Laksa on Friday?")
            person.waitForMessage(chat, "Friday works")
            chat.close()
        }
        talk(alice, bob, roomId, "Still on for Friday?", "See you there")
        alice.close()
        bob.close()
    }

    private suspend fun talk(alice: Person, bob: Person, roomId: String, question: String, answer: String) {
        val aliceChat = alice.session.openConversation(roomId)
        val bobChat = bob.session.openConversation(roomId)
        // Wait for bob, or alice's message isn't encrypted for his device.
        waitFor("alice to see bob join") { aliceChat.info.first { it.memberCount == 2L } }
        aliceChat.sendText(question)
        bob.waitForMessage(bobChat, question)
        bobChat.sendText(answer)
        alice.waitForMessage(aliceChat, answer)
        // Nothing may be left in a send queue when the data is closed.
        for ((who, chat) in listOf(alice to aliceChat, bob to bobChat)) {
            waitFor("${who.name}'s messages to be sent") {
                chat.entries.first { list ->
                    list.filterIsInstance<TimelineEntry.Message>().filter { it.isOwn }.let { own ->
                        own.isNotEmpty() && own.none { it.sendState == SendState.Sending }
                    }
                }
            }
            chat.close()
        }
    }

    private fun step(name: String, block: suspend () -> Unit) {
        assumeTrue("NECTAR_LIVE_STEP isn't $name", System.getenv("NECTAR_LIVE_STEP") == name)
        System.setProperty("jna.library.path", System.getenv("NECTAR_SDK_LIB_DIR"))
        initPlatform(TracingConfiguration(LogLevel.WARN, emptyList(), emptyList(), true, null, null), false)
        runBlocking { block() }
    }

    private suspend fun <T : Any> waitFor(what: String, block: suspend () -> T): T =
        withTimeoutOrNull(60_000) { block() } ?: throw AssertionError("Timed out waiting for $what")

    private suspend fun Person.waitForMessage(chat: ConversationTimeline, text: String) {
        val found = withTimeoutOrNull(60_000) {
            chat.entries.first { list -> list.any { ((it as? TimelineEntry.Message)?.body as? MessageBody.Text)?.body == text } }
        }
        if (found == null) {
            throw AssertionError("$name never saw \"$text\"; the chat shows: " + chat.entries.value.joinToString("\n"))
        }
    }

    private inner class Person(val name: String) {
        private val home = dir.resolve(name)
        private val manager = MatrixSessionManager(
            filesDir = home.resolve("files"),
            cacheDir = home.resolve("cache"),
            oauthConfiguration = OAuthConfiguration(
                clientName = "Nectar",
                redirectUri = "http://127.0.0.1/",
                clientUri = "https://example.org",
                logoUri = null,
                tosUri = null,
                policyUri = null,
                staticRegistrations = emptyMap(),
            ),
            ssoRedirectUri = "http://127.0.0.1/",
            sessionStore = PlainStore(home.resolve("session.json")),
            deviceName = "Nectar live test",
        )
        private lateinit var client: Client
        private lateinit var sync: SyncService
        lateinit var session: MatrixSession

        suspend fun signIn() = apply {
            val pending = manager.discover("http://localhost:18450")
            start(manager.loginWithPassword(pending, name, "$name-password"))
        }

        suspend fun reopen() = apply {
            start(checkNotNull(manager.restore()) { "$name has no saved sign-in" })
        }

        // As SessionController does it.
        private suspend fun start(client: Client) {
            this.client = client
            sync = client.syncService().withOfflineMode().finish()
            sync.start()
            session = MatrixSession.start(client, sync, home.resolve("scheduled"), NoScheduler, manager.searchIndexFiles(), manager.storageEncrypted())
        }

        suspend fun close() {
            session.close()
            sync.stop()
            delay(500)
            client.close()
        }
    }

    private class PlainStore(private val file: File) : SessionStore {
        override fun load() = file.takeIf { it.isFile }?.let { StoredSession.fromJson(it.readText()) }
        override fun save(stored: StoredSession) {
            file.parentFile.mkdirs()
            file.writeText(stored.toJson())
        }
        override fun clear() {
            file.delete()
        }
    }

    private object NoScheduler : DeviceScheduler {
        override fun enqueue(id: String, sendAtMillis: Long) = Unit
        override fun ensure(id: String, sendAtMillis: Long) = Unit
        override fun cancel(id: String) = Unit
    }
}

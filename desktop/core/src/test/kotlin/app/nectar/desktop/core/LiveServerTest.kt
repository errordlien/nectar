package app.nectar.desktop.core

import app.nectar.core.matrix.MatrixSession
import app.nectar.core.matrix.MatrixSessionManager
import app.nectar.core.matrix.SessionStore
import app.nectar.core.matrix.StoredSession
import app.nectar.core.matrix.push.MatrixPush
import app.nectar.core.matrix.push.PushGateway
import app.nectar.core.matrix.push.PushPayload
import app.nectar.core.matrix.scheduling.DeviceScheduler
import app.nectar.core.matrix.security.DeviceTrust
import app.nectar.core.matrix.security.VerificationStep
import app.nectar.core.matrix.timeline.ConversationTimeline
import app.nectar.core.matrix.timeline.MessageBody
import app.nectar.core.matrix.timeline.SendState
import app.nectar.core.matrix.timeline.TimelineEntry
import com.sun.net.httpserver.HttpServer
import java.io.File
import java.net.InetSocketAddress
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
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
 * core code the apps use. Run by desktop/scripts/live-test.sh, in steps:
 *
 * - "first" signs both in and leaves their data on disk;
 * - "upgrade" opens that data again. CI runs "first" with the Matrix SDK from
 *   main and "upgrade" with the pull request's, because the SDK converts its
 *   databases when it opens them and people can't go back afterwards.
 *
 * "verify" is on its own: someone's PC asks their phone to verify it.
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

    /** A new sign-in asks the phone to verify it while Nectar is open there. */
    @Test
    fun verifyWithOpenPhone() = step("verify") {
        val phone = Person("carol", "phone").signIn()
        val pc = Person("carol", "pc").signIn()
        pc.askToVerify()
        phone.waitForRequest()
        phone.close()
        pc.close()
    }

    /** Nectar isn't running on the phone when the request is sent. */
    @Test
    fun verifyWithClosedPhone() = step("verify") {
        val phone = Person("dave", "phone").signIn()
        // As people have it. With a recovery key, start-up takes longer to settle.
        phone.session.security.enableRecovery()
        val pc = Person("dave", "pc").signIn()
        delay(3_000)
        phone.close()
        pc.askToVerify()
        phone.reopen().waitForRequest()
        phone.close()
        pc.close()
    }

    /**
     * Android has paused Nectar on the phone since before the PC signed in.
     * The phone then hears of the PC and of its request at the same moment,
     * and drops the request; asking again gets through.
     */
    @Test
    fun verifyWithPausedPhone() = step("verify") {
        val phone = Person("erin", "phone").signIn()
        delay(3_000)
        phone.pause()
        val pc = Person("erin", "pc").signIn()
        pc.askToVerify()
        phone.resume()
        delay(5_000)
        if (phone.session.security.verification.step.value !is VerificationStep.Incoming) {
            pc.session.security.verification.askAgain()
        }
        phone.waitForRequest()
        phone.close()
        pc.close()
    }

    /**
     * The same, but the phone gets pushes. The request itself wakes it, and is
     * repeated by itself once the phone knows the PC. Then it's seen through.
     */
    @Test
    fun verifyWithPhoneWokenByPush() = step("verify") {
        val phone = Person("frank", "phone").signIn()
        val pushes = MutableStateFlow(emptyList<PushPayload>())
        val gateway = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
            createContext(PushGateway.NOTIFY_PATH) { call ->
                PushPayload.parse(call.requestBody.readBytes().decodeToString())?.let { payload -> pushes.update { it + payload } }
                val answer = """{"rejected":[]}""".toByteArray()
                call.sendResponseHeaders(200, answer.size.toLong())
                call.responseBody.use { it.write(answer) }
            }
            start()
        }
        try {
            phone.push().registerPusher("phone", "http://127.0.0.1:${gateway.address.port}${PushGateway.NOTIFY_PATH}", "Phone", "en", slotId = "main")
            delay(3_000)
            phone.pause()
            val pc = Person("frank", "pc").signIn()
            waitFor("the push that the PC is there") { pushes.first { it.any(PushPayload::wakesToVerify) } }
            // As if that one got lost.
            pc.askToVerify()
            waitFor("the push that the PC asks") { pushes.first { it.count(PushPayload::wakesToVerify) >= 2 } }
            check(pushes.value.all { it.slotId == "main" }) { "Pushes: ${pushes.value}" }
            phone.push().reconnect()
            phone.waitForRequest()

            val here = phone.session.security.verification
            val there = pc.session.security.verification
            here.accept()
            val shown = listOf(here, there).map { flow -> waitFor("the emojis") { flow.step.first { it is VerificationStep.Compare } } }
            check(shown[0] == shown[1]) { "Different emojis: $shown" }
            here.confirm()
            there.confirm()
            waitFor("the PC to be verified") { pc.session.security.state.first { it.device == DeviceTrust.Verified } }
            phone.close()
            pc.close()
        } finally {
            gateway.stop(0)
        }
    }

    private suspend fun Person.askToVerify() {
        waitFor("$name's PC to know it isn't verified") {
            session.security.state.first { it.device == DeviceTrust.Unverified && it.hasOtherDevices == true }
        }
        session.security.verification.verifyThisDevice()
        // Long enough for the request to have left.
        delay(3_000)
        check(session.security.verification.step.value is VerificationStep.Requesting) {
            "The PC shows ${session.security.verification.step.value}"
        }
    }

    private suspend fun Person.waitForRequest() {
        withTimeoutOrNull(20_000) { session.security.verification.step.first { it is VerificationStep.Incoming } }
            ?: throw AssertionError("$name's phone never showed the request; it shows ${session.security.verification.step.value}")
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
        sdkReady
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

    private inner class Person(val name: String, device: String = "") {
        private val home = dir.resolve(name + device)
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
            session = MatrixSession.start(client, sync, home.resolve("scheduled"), NoScheduler, manager.searchIndexFiles(), manager.storageEncrypted())
        }

        fun push() = MatrixPush(client, sync)

        suspend fun pause() = sync.stop()

        suspend fun resume() = sync.start()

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

    private companion object {
        /** The SDK can only be set up once per process. */
        val sdkReady by lazy {
            System.setProperty("jna.library.path", System.getenv("NECTAR_SDK_LIB_DIR"))
            initPlatform(TracingConfiguration(LogLevel.WARN, emptyList(), emptyList(), true, null, null), false)
        }
    }

    private object NoScheduler : DeviceScheduler {
        override fun enqueue(id: String, sendAtMillis: Long) = Unit
        override fun ensure(id: String, sendAtMillis: Long) = Unit
        override fun cancel(id: String) = Unit
    }
}

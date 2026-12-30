package app.nectar.core.matrix.accounts

import app.nectar.core.matrix.AppState
import app.nectar.core.matrix.MatrixSessionManager
import app.nectar.core.matrix.SessionController
import app.nectar.core.matrix.SessionStore
import app.nectar.core.matrix.StoredSession
import app.nectar.core.matrix.scheduling.DeviceScheduler
import app.nectar.core.matrix.settings.forSettings
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.matrix.rustcomponents.sdk.OAuthConfiguration

class AccountsTest {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
    private val states = HashMap<String, MutableStateFlow<AppState>>()
    private val mayUse = HashMap<String, (String) -> Boolean>()
    private var remembered: String? = null

    @After
    fun stop() = scope.cancel()

    private fun accounts(vararg saved: String, last: String? = null): Accounts {
        var next = 0
        return Accounts(scope, saved.toList(), last, { remembered = it }, { "new${next++}" }) { id, allowed ->
            mayUse[id] = allowed
            AccountSlot(id, idleController(), states.getOrPut(id) { MutableStateFlow(AppState.Loading) })
        }
    }

    private fun signIn(slot: String, userId: String) {
        states.getValue(slot).value = AppState.LoggedIn(userId, "https://example.org")
    }

    private fun signOut(slot: String) {
        states.getValue(slot).value = AppState.LoggedOut()
    }

    @Test
    fun `a fresh install asks to sign in`() {
        val accounts = accounts()
        signOut(Accounts.FIRST)
        assertEquals(Accounts.FIRST, accounts.current.value.id)
        assertFalse(accounts.canCancelAdd())
    }

    @Test
    fun `starts with the account that was on screen last`() {
        assertEquals("b", accounts("a", "b", last = "b").current.value.id)
        assertEquals("a", accounts("a", "b", last = "gone").current.value.id)
    }

    @Test
    fun `settings sync with the account signed in longest, even if another starts quicker`() {
        val accounts = accounts("a", "b")
        val seen = ArrayList<String?>()
        scope.launch { accounts.forSettings.collect { seen += it?.id } }
        signIn("b", "@b:x")
        assertEquals(listOf(null), seen)
        signIn("a", "@a:x")
        signOut("a")
        assertEquals(listOf(null, "a", "b"), seen)
    }

    @Test
    fun `adding an account can be cancelled`() {
        val accounts = accounts("a", "b", last = "b")
        signIn("a", "@a:x")
        signIn("b", "@b:x")
        val new = accounts.add()
        signOut(new.id)
        assertEquals(new, accounts.current.value)
        assertEquals("asked twice, still one sign-in screen", new, accounts.add())
        accounts.cancelAdd()
        assertEquals("b", accounts.current.value.id)
        assertEquals(2, accounts.slots.value.size)
    }

    @Test
    fun `cancelling does nothing once signed in`() {
        val accounts = accounts("a")
        signIn("a", "@a:x")
        accounts.cancelAdd()
        assertEquals("a", accounts.current.value.id)
    }

    @Test
    fun `an account can only sign in once`() {
        val accounts = accounts("a")
        signIn("a", "@a:x")
        val new = accounts.add()
        assertFalse(mayUse.getValue(new.id)("@a:x"))
        assertTrue(mayUse.getValue(new.id)("@b:x"))
        assertTrue("its own", mayUse.getValue("a")("@a:x"))
    }

    @Test
    fun `signing out shows another account, and says who left`() {
        val accounts = accounts("a", "b", last = "a")
        val gone = ArrayList<SignedOutAccount>()
        scope.launch(start = CoroutineStart.UNDISPATCHED) { accounts.signedOut.collect { gone += it } }
        signIn("a", "@a:x")
        signIn("b", "@b:x")
        signOut("a")
        assertEquals("b", accounts.current.value.id)
        assertEquals("b", remembered)
        assertEquals(listOf(SignedOutAccount("a", "@a:x")), gone)
        assertNull(accounts.find("@a:x"))
        assertNotNull(accounts.find("@b:x"))
    }

    @Test
    fun `the last account to sign out leaves its sign-in screen`() {
        val accounts = accounts("a")
        signIn("a", "@a:x")
        signOut("a")
        assertEquals(listOf("a"), accounts.slots.value.map { it.id })
    }

    @Test
    fun `a saved account that can't be opened doesn't get in the way`() {
        val accounts = accounts("a", "b", last = "a")
        signOut("a")
        assertEquals("not before the others have started", 2, accounts.slots.value.size)
        signIn("b", "@b:x")
        assertEquals(listOf("b"), accounts.slots.value.map { it.id })
        assertEquals("b", accounts.current.value.id)
    }

    /** Never signs in: the tests set the state themselves. */
    private fun idleController() = SessionController(
        MatrixSessionManager(
            filesDir = File("unused"),
            cacheDir = File("unused"),
            oauthConfiguration = OAuthConfiguration("", "", "", null, null, null, emptyMap()),
            ssoRedirectUri = "",
            sessionStore = object : SessionStore {
                override fun load(): StoredSession? = null
                override fun save(stored: StoredSession) = Unit
                override fun clear() = Unit
            },
            deviceName = "",
        ),
        scope,
        File("unused"),
        object : DeviceScheduler {
            override fun enqueue(id: String, sendAtMillis: Long) = Unit
            override fun ensure(id: String, sendAtMillis: Long) = Unit
            override fun cancel(id: String) = Unit
        },
    )
}

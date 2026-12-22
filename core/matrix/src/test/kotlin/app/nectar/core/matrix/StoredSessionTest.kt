package app.nectar.core.matrix

import java.util.Base64
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.matrix.rustcomponents.sdk.Session
import org.matrix.rustcomponents.sdk.SlidingSyncVersion

class StoredSessionTest {
    private val session = Session(
        accessToken = "token",
        refreshToken = null,
        userId = "@alice:example.org",
        deviceId = "DEVICE",
        homeserverUrl = "https://example.org",
        oauthData = null,
        slidingSyncVersion = SlidingSyncVersion.STABLE,
    )

    @Test
    fun `keeps the store key`() {
        val stored = StoredSession(session, "/data", "/cache", MatrixSessionManager.newStoreKey())
        assertEquals(stored, StoredSession.fromJson(stored.toJson()))
    }

    @Test
    fun `sign-ins from before store keys have none`() {
        val old = StoredSession(session, "/data", "/cache").toJson().replace(",\"storeKey\":null", "")
        assertNull(StoredSession.fromJson(old).storeKey)
    }

    @Test
    fun `store keys are 32 random bytes`() {
        val a = MatrixSessionManager.newStoreKey()
        assertEquals(32, Base64.getDecoder().decode(a).size)
        assertNotEquals(a, MatrixSessionManager.newStoreKey())
    }
}

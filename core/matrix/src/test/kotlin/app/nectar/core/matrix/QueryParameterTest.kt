package app.nectar.core.matrix

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class QueryParameterTest {
    private fun param(url: String, name: String) = MatrixSessionManager.queryParameter(url, name)

    @Test
    fun readsFromPrivateUseSchemeAndLoopbackRedirects() {
        assertEquals("abc", param("io.github.errordlien.nectar:/oauth-callback?code=1&state=abc", "state"))
        assertEquals("abc", param("http://127.0.0.1:53124/oauth-callback?code=1&state=abc", "state"))
    }

    @Test
    fun decodesValues() {
        assertEquals("a b/c", param("http://127.0.0.1/cb?state=a%20b%2Fc", "state"))
        assertEquals("a b", param("http://127.0.0.1/cb?state=a+b", "state"))
    }

    @Test
    fun missingOrUnparseable() {
        assertNull(param("http://127.0.0.1/cb?code=1", "state"))
        assertNull(param("http://127.0.0.1/cb", "state"))
        assertNull(param("not a url", "state"))
        assertEquals("", param("http://127.0.0.1/cb?state", "state"))
    }

    @Test
    fun firstValueWins() {
        assertEquals("1", param("http://127.0.0.1/cb?state=1&state=2", "state"))
    }
}

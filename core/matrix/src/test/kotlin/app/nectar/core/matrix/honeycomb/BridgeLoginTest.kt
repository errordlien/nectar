package app.nectar.core.matrix.honeycomb

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BridgeLoginTest {

    private val metaCookies = LoginStep.parse(
        JSONObject(
            """
            {"login_id":"L1","step_id":"fi.mau.meta.cookies","type":"cookies","instructions":"Log in to Messenger",
             "cookies":{"url":"https://www.messenger.com/","user_agent":"Mozilla/5.0 Test",
               "fields":[
                 {"id":"xs","required":true,"sources":[{"type":"cookie","name":"xs","cookie_domain":"messenger.com"}]},
                 {"id":"c_user","required":true,"sources":[{"type":"cookie","name":"c_user","cookie_domain":"messenger.com"}]},
                 {"id":"datr","required":false,"sources":[{"type":"cookie","name":"datr","cookie_domain":"messenger.com"}]},
                 {"id":"csrf","required":true,"sources":[
                    {"type":"request_header","name":"X-Csrf-Token","request_url_regex":"^https://www\\.linkedin\\.com/voyager/"},
                    {"type":"local_storage","name":"csrf"}]}
               ]}}
            """,
        ),
    )

    @Test fun parsesCookieStep() {
        val c = metaCookies.cookies!!
        assertEquals("cookies", metaCookies.type)
        assertEquals("Log in to Messenger", metaCookies.instructions)
        assertEquals("Mozilla/5.0 Test", c.userAgent)
        assertEquals(4, c.fields.size)
        assertEquals("messenger.com", c.fields[0].sources[0].cookieDomain)
    }

    @Test fun collectsCookiesStorageAndHeaders() {
        val col = CookieCollector(metaCookies.cookies!!.fields)
        assertEquals(listOf("https://www.messenger.com/", "https://messenger.com/"), col.cookieUrls("https://www.messenger.com/"))
        assertEquals(listOf("csrf"), col.storageKeys)
        col.addCookieHeader("xs=abc%3A1; c_user=100; other=1")
        assertFalse(col.complete)
        assertEquals(listOf("csrf"), col.missing().map { it.id })
        col.addRequest("https://example.com/voyager/api", mapOf("x-csrf-token" to "nope"))
        assertFalse(col.complete)
        col.addRequest("https://www.linkedin.com/voyager/api/me", mapOf("x-csrf-token" to "ajax:1"))
        assertTrue(col.complete)
        assertEquals(mapOf("xs" to "abc%3A1", "c_user" to "100", "csrf" to "ajax:1"), col.values())
    }

    @Test fun localStorageFillsWhenNoHeader() {
        val col = CookieCollector(metaCookies.cookies!!.fields)
        col.addLocalStorage("csrf", "t0k")
        assertEquals("t0k", col.values()["csrf"])
    }

    @Test fun readsPastedCurl() {
        val curl = """curl 'https://www.linkedin.com/voyager/api/me' -H 'csrf-token: ajax:9' -H 'cookie: li_at=AQ; JSESSIONID="ajax:9"' --compressed"""
        val fields = listOf(
            CookieField("li_at", true, listOf(CookieSource("cookie", "li_at", "www.linkedin.com", null))),
            CookieField("jsessionid", true, listOf(CookieSource("cookie", "JSESSIONID", "www.linkedin.com", null))),
            CookieField("csrf", false, listOf(CookieSource("request_header", "Csrf-Token", null, null))),
        )
        val col = CookieCollector.fromPasted(fields, curl)
        assertEquals(mapOf("li_at" to "AQ", "jsessionid" to "\"ajax:9\"", "csrf" to "ajax:9"), col.values())
        assertEquals(mapOf("li_at" to "x"), CookieCollector.fromPasted(fields.take(1), "li_at=x; y=z").values())
    }

    @Test fun parsesWhoamiAndStates() {
        val w = BridgeWhoami.parse(
            JSONObject(
                """
                {"network":{"displayname":"WhatsApp"},
                 "login_flows":[{"id":"qr","name":"QR code","description":{"en":"Scan it"}},{"id":"phone","name":"Pairing code","description":"Type it"}],
                 "logins":[{"id":"61400","name":"","state":{"state_event":"CONNECTED"},"profile":{"phone":"+61 400"}},
                           {"id":"2","state_event":"BAD_CREDENTIALS","state_reason":"logged out from phone"}]}
                """,
            ),
        )
        assertEquals("WhatsApp", w.networkName)
        assertEquals(listOf("qr", "phone"), w.flows.map { it.id })
        assertEquals("Scan it", w.flows[0].description)
        assertEquals(LoginState.Connected, w.accounts[0].state)
        assertEquals("+61 400", w.accounts[0].name)
        assertEquals(LoginState.NeedsLogin, w.accounts[1].state)
        assertEquals("logged out from phone", w.accounts[1].reason)
        assertEquals(LoginState.Error, BridgeWhoami.loginState("UNKNOWN_ERROR"))
    }

    @Test fun parsesDisplayAndForm() {
        val qr = LoginStep.parse(JSONObject("""{"login_id":"a","step_id":"s","type":"display_and_wait","display_and_wait":{"type":"qr","data":"2@abc"}}"""))
        assertEquals("qr", qr.display!!.type)
        assertEquals("2@abc", qr.display!!.data)
        assertNull(qr.display!!.imageUrl)
        val form = LoginStep.parse(
            JSONObject(
                """{"login_id":"a","step_id":"p","type":"user_input","user_input":{"fields":[
                    {"type":"phone_number","id":"phone","name":"Phone number"},
                    {"type":"select","id":"dc","name":"Server","options":["a",{"value":"b","label":"Bee"}]}]}}""",
            ),
        )
        assertEquals(listOf("phone", "dc"), form.inputFields.map { it.id })
        assertEquals(listOf("a" to "a", "b" to "Bee"), form.inputFields[1].options)
        assertTrue(LoginStep.parse(JSONObject("""{"type":"complete"}""")).isComplete)
    }
}

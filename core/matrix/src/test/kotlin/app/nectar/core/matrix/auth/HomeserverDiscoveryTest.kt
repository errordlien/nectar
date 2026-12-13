package app.nectar.core.matrix.auth

import app.nectar.core.matrix.auth.HomeserverDiscovery.WellKnown
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HomeserverDiscoveryTest {

    @Test fun `input is trimmed and a Matrix ID gives its server`() {
        assertEquals("example.com", HomeserverDiscovery.normalizeInput("  example.com/ "))
        assertEquals("example.com", HomeserverDiscovery.normalizeInput("@alice:example.com"))
        assertEquals("example.com:8448", HomeserverDiscovery.normalizeInput("@alice:example.com:8448"))
        assertEquals("https://matrix.example.com", HomeserverDiscovery.normalizeInput("https://matrix.example.com/"))
    }

    @Test fun `well-known URL keeps the authority`() {
        assertEquals("https://example.com/.well-known/matrix/client", HomeserverDiscovery.wellKnownUrl("example.com"))
        assertEquals(
            "https://example.com/.well-known/matrix/client",
            HomeserverDiscovery.wellKnownUrl("https://example.com/some/path"),
        )
    }

    @Test fun `fallbacks are base_url then matrix subdomain, without repeats`() {
        assertEquals(
            listOf("https://hs.example.com", "https://matrix.example.com"),
            HomeserverDiscovery.fallbackCandidates("example.com", "https://hs.example.com/"),
        )
        assertEquals(
            listOf("https://matrix.example.com"),
            HomeserverDiscovery.fallbackCandidates("example.com", "https://matrix.example.com"),
        )
        assertEquals(emptyList<String>(), HomeserverDiscovery.fallbackCandidates("matrix.example.com", null))
        assertEquals(
            listOf("https://matrix.example.com"),
            HomeserverDiscovery.fallbackCandidates("https://example.com", null),
        )
    }

    @Test fun `well-known parses base_url and explains problems`() {
        assertEquals(
            WellKnown.Found("https://matrix.example.com"),
            HomeserverDiscovery.parseWellKnown("""{"m.homeserver":{"base_url":"https://matrix.example.com/"}}"""),
        )
        assertEquals(
            WellKnown.Found("https://matrix.example.com"),
            HomeserverDiscovery.parseWellKnown("﻿ {\"m.homeserver\":{\"base_url\":\"https://matrix.example.com\"}}"),
        )
        assertTrue(HomeserverDiscovery.parseWellKnown("<html>nope</html>") is WellKnown.Problem)
        assertTrue(HomeserverDiscovery.parseWellKnown("{}") is WellKnown.Problem)
        assertTrue(HomeserverDiscovery.parseWellKnown("""{"m.homeserver":{"base_url":"matrix.example.com"}}""") is WellKnown.Problem)
    }

    @Test fun `login flows find SSO providers`() {
        val flows = HomeserverDiscovery.parseLoginFlows(
            """
            {"flows":[
              {"type":"m.login.sso","identity_providers":[
                {"id":"oidc-authentik","name":"Authentik","icon":"mxc://x/y"},
                {"id":"oidc-google","name":"Google","brand":"google"}
              ]},
              {"type":"m.login.token"},
              {"type":"m.login.password"}
            ]}
            """.trimIndent(),
        )
        assertTrue(flows.password)
        assertTrue(flows.sso)
        assertEquals(listOf("oidc-authentik", "oidc-google"), flows.identityProviders.map { it.id })
        assertEquals("Authentik", flows.identityProviders[0].name)
        assertEquals("google", flows.identityProviders[1].brand)
    }

    @Test fun `login flows accept the unstable provider field and SSO without providers`() {
        val unstable = HomeserverDiscovery.parseLoginFlows(
            """{"flows":[{"type":"m.login.sso","org.matrix.msc2858.identity_providers":[{"id":"saml","name":""}]}]}""",
        )
        assertEquals(listOf(IdentityProvider("saml", "saml")), unstable.identityProviders)
        assertFalse(unstable.password)

        val bare = HomeserverDiscovery.parseLoginFlows("""{"flows":[{"type":"m.login.sso"}]}""")
        assertTrue(bare.sso)
        assertTrue(bare.identityProviders.isEmpty())
    }
}

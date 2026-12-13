package app.nectar

import org.matrix.rustcomponents.sdk.OAuthConfiguration

/**
 * How Nectar registers itself with OAuth servers (Matrix Authentication
 * Service) through dynamic client registration.
 *
 * Matrix requires a native client's private-use redirect scheme to be the
 * reverse-DNS form of the host in `client_uri`, and any logo/policy/ToS URIs to
 * sit on that same host. So everything here hangs off errordlien.github.io.
 * If the project moves to its own domain, change [CLIENT_URI], [REDIRECT_SCHEME]
 * and the matching intent filter in AndroidManifest.xml together.
 */
object OAuthClient {
    const val CLIENT_URI = "https://errordlien.github.io/nectar"
    const val REDIRECT_SCHEME = "io.github.errordlien.nectar"
    const val REDIRECT_URI = "$REDIRECT_SCHEME:/oauth-callback"

    /**
     * Where legacy Matrix SSO (`m.login.sso`) sends the browser back, with a
     * `loginToken` query parameter. Same scheme, so the same intent filter
     * catches it. Synapse shows a "continue to your app" page first unless the
     * prefix is in `sso.client_whitelist`.
     */
    const val SSO_REDIRECT_URI = "$REDIRECT_SCHEME:/sso-callback"

    val configuration = OAuthConfiguration(
        clientName = "Nectar",
        redirectUri = REDIRECT_URI,
        clientUri = CLIENT_URI,
        logoUri = null,
        tosUri = null,
        policyUri = null,
        staticRegistrations = emptyMap(),
    )

    fun isCallback(uri: String?): Boolean = uri != null && uri.startsWith("$REDIRECT_SCHEME:")
}

package ai.impo.data

import ai.impo.appString
import ai.impo.R
import ai.impo.AppLocale
import ai.impo.BuildConfig
import ai.impo.client.ImpoClient
import ai.impo.client.TokenProvider
import ai.impo.client.apiBaseUrlAllowed

/**
 * The one rule for how this build reaches the Impo API and its signed upload URLs (android/README.md, Developer
 * connection). A Debug build may use cleartext HTTP to a local server whoever is signed in: a fixed development
 * identity or a Clerk account. "Local" is the client's host set (loopback, the emulator host 10.0.2.2, private
 * addresses); the Debug network security config then lets cleartext reach only localhost, 127.0.0.1 and 10.0.2.2.
 * A Release build is HTTPS only. Every [ImpoClient] the app makes comes from [client].
 */
internal object ApiTransport {
    /** Whether cleartext HTTP to a local host is allowed: Debug builds only, never decided by the identity. */
    fun localHttp(debug: Boolean = BuildConfig.DEBUG): Boolean = debug

    /**
     * Why this build cannot use [baseUrl], or null when it can. The sign-in state shows it in place of an account, so
     * no account with a refused URL reaches the code that builds clients.
     */
    fun problem(baseUrl: String, debug: Boolean = BuildConfig.DEBUG): String? = when {
        baseUrl.isBlank() -> appString(R.string.api_transport_configure_the_impo_api_url)
        apiBaseUrlAllowed(baseUrl, localHttp(debug)) -> null
        debug -> appString(R.string.api_transport_this_build_cant_connect_to, baseUrl)
        else -> appString(R.string.api_transport_this_build_cant_connect_to_1, baseUrl)
    }

    /** A client for [baseUrl]; throws only for a URL that [problem] refuses. Signed uploads follow the same rule. */
    fun client(baseUrl: String, tokens: TokenProvider, owner: String? = null, debug: Boolean = BuildConfig.DEBUG, localMainChat: () -> Boolean = { false }): ImpoClient =
        ImpoClient(baseUrl, tokens, allowInsecureLocalhost = localHttp(debug), owner = owner, language = { AppLocale.language() }, localMainChat = localMainChat)
}

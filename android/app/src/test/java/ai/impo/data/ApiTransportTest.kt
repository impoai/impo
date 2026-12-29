package ai.impo.data

import ai.impo.client.StaticTokenProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ApiTransportTest {
    @get:org.junit.Rule val translations: org.junit.rules.TestRule = ai.impo.TestAppCatalog()
    private val tokens = StaticTokenProvider("token", "account")
    // The two identities a Debug build signs in with: a fixed development identity and a Clerk account (impo.test.ticket).
    private val fixture = Account("development:alice:http://10.0.2.2:3001", "Developer", "Local development", "http://10.0.2.2:3001", development = true)
    private val clerk = Account("user_2abc", "Jian", "jian@example.com", "http://127.0.0.1:3071", development = false, sessionId = "sess_1")
    private val Account.public get() = copy(baseUrl = "http://api.example.com")
    private val Account.https get() = copy(baseUrl = "https://api.impo.ai")
    private fun usable(account: Account, debug: Boolean) = ApiTransport.problem(account.baseUrl, debug) == null

    @Test fun debugAllowsLocalHttpWhoeverSignedIn() {
        for (account in listOf(fixture, clerk)) {
            assertTrue(account.id, usable(account, debug = true))
            assertTrue(account.id, ApiTransport.localHttp(debug = true))
        }
    }

    @Test fun releaseIsHttpsOnlyWhoeverSignedIn() {
        for (account in listOf(fixture, clerk)) {
            assertFalse(account.id, usable(account, debug = false))
            assertTrue(account.id, usable(account.https, debug = false))
        }
        assertFalse(ApiTransport.localHttp(debug = false))
    }

    @Test fun publicHttpIsRefusedInEveryBuild() {
        for (account in listOf(fixture, clerk)) for (debug in listOf(true, false)) assertFalse("${account.id} $debug", usable(account.public, debug))
    }

    @Test fun aRefusedUrlIsAMessageAndTheOnlyCaseInWhichAClientThrows() {
        assertEquals("This build can't connect to http://api.example.com. Use HTTPS, or HTTP to localhost, 127.0.0.1 or 10.0.2.2.",
            ApiTransport.problem("http://api.example.com", debug = true))
        assertEquals("This build can't connect to http://127.0.0.1:3071. It needs an HTTPS URL.", ApiTransport.problem("http://127.0.0.1:3071", debug = false))
        assertEquals("Configure the Impo API URL for this build.", ApiTransport.problem("", debug = true))
        assertNull(ApiTransport.problem("https://api.impo.ai", debug = false))
        // The sign-in state refuses exactly the URLs a client would throw for, so no account crashes a collector.
        for (account in listOf(fixture, clerk).flatMap { listOf(it, it.public, it.https) }) for (debug in listOf(true, false))
            assertEquals("${account.baseUrl} $debug", usable(account, debug),
                runCatching { ApiTransport.client(account.baseUrl, tokens, account.context?.ownerId, debug) }.isSuccess)
    }
}

package ai.impo.client

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import org.junit.Assert.*
import org.junit.Test
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/** The app's login on a cold start offline: kept on the device, while sign-in cannot start and no token can be read. */
internal class SignInUnavailable(private val key: String) : TokenProvider {
    val tokenReads = AtomicInteger()
    @Volatile var shown = true
    override suspend fun token(): SessionToken {
        tokenReads.incrementAndGet()
        throw ApiException(503, "session_token_unavailable", "Couldn't connect to sign-in services.", retryable = true)
    }
    override suspend fun refresh(rejected: SessionToken): SessionToken = token()
    override fun keptAccountId(): String { if (!shown) throw AccountChangedException(); return key }
}

internal fun offlineClient(baseUrl: String, tokens: TokenProvider) = ImpoClient(baseUrl, tokens, true,
    OkHttpClient.Builder().retryOnConnectionFailure(false).connectTimeout(1, TimeUnit.SECONDS).readTimeout(5, TimeUnit.SECONDS).build())

class KeptLoginTest {
    private val key = "alice|personal"

    private fun message(sequence: Int, role: String) = ConversationMessage("m$sequence", role, sequence, "Message $sequence", "completed", "2026-12-08T00:00:00Z")

    @Test fun theOwnerCheckReadsTheKeptLoginWithoutAToken() {
        val tokens = SignInUnavailable(key)
        val client = offlineClient("http://127.0.0.1:9/", tokens)
        assertEquals(key, runBlocking { client.currentAccountId() })
        assertEquals("no token is needed to know the owner", 0, tokens.tokenReads.get())
        tokens.shown = false
        assertThrows("a login that is no longer shown stops the work", AccountChangedException::class.java) { runBlocking { client.currentAccountId() } }
    }

    @Test fun aProviderWithoutAKeptLoginStillAsksForAToken() {
        val client = offlineClient("http://127.0.0.1:9/", StaticTokenProvider("token", key))
        assertEquals(key, runBlocking { client.currentAccountId() })
    }

    @Test fun anOfflineColdStartShowsTheKeptChatAtOnce() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val caches = MemoryConversationCacheStore()
            caches.open(key, null).apply { setConversationId("main"); store(listOf(message(1, "user"), message(2, "assistant"))) }
            val chat = ConversationSession(offlineClient("http://127.0.0.1:9/", SignInUnavailable(key)), key, store = MemoryConversationOutboxStore(), scope = scope, cacheStore = caches)
            chat.refresh()
            val state = chat.state.value
            assertEquals("the kept prompt and reply show", listOf("m1", "m2"), state.messages.map { it.id })
            assertTrue("the read that failed without sign-in marks the chat not connected", state.connectionLost)
            assertFalse("the read that failed ends the loading row", state.loading)
            assertTrue("the read that failed still counts as the history check", state.historyChecked)
            chat.close()
        } finally { scope.cancel() }
    }
}

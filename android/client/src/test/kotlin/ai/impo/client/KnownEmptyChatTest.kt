package ai.impo.client

import kotlinx.coroutines.*
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** A space's empty Main Chat, read once, opens at once on a return while its history reads again. */
class KnownEmptyChatTest {
    @get:Rule val temporary = TemporaryFolder()
    private val cedar = "alice|owner:cedar"
    private val smiths = "alice|owner:smiths"

    private fun message(sequence: Int, text: String = "Message $sequence", status: String = "completed") =
        ConversationMessage("m$sequence", "assistant", sequence, text, status, "2026-12-05T00:00:00Z")
    /** As in the app, the token provider of a space answers with that space's data key, which keys its stored chat. */
    private fun client(server: MockWebServer, key: String) = ImpoClient(server.url("/").toString(), StaticTokenProvider("token", key), true,
        OkHttpClient.Builder().retryOnConnectionFailure(false).readTimeout(5, TimeUnit.SECONDS).build())

    /** One history server. While [held] is set, each read waits for it; [arrived] counts reads the server received. */
    private class History(val server: MockWebServer) {
        @Volatile var messages: List<ConversationMessage> = emptyList()
        @Volatile var failure: MockResponse? = null
        @Volatile var held: CountDownLatch? = null
        @Volatile var arrived = CountDownLatch(1)
        init {
            server.dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse {
                    arrived.countDown()
                    held?.await(5, TimeUnit.SECONDS)
                    failure?.let { return it }
                    val page = messages.sortedBy { it.sequence }
                    return MockResponse().setBody("""{"conversationId":"main","messages":[${page.joinToString(",") { ProtocolJson.encodeToString(ConversationMessage.serializer(), it) }}],
                        "activeSubmissions":[],"hasMore":false,"nextAfterSequence":${page.lastOrNull()?.sequence ?: 0},"nextBeforeSequence":${page.firstOrNull()?.sequence ?: 0}}""")
                }
            }
        }
        fun hold(): CountDownLatch = CountDownLatch(1).also { held = it; arrived = CountDownLatch(1) }
    }

    private fun session(server: MockWebServer, key: String, store: ConversationCacheStore, scope: CoroutineScope) =
        ConversationSession(client(server, key), key, store = MemoryConversationOutboxStore(), scope = scope, cacheStore = store)

    /** Opens [key] while the history read is held and returns the state before the answer, then lets the read answer. */
    private suspend fun returnTo(history: History, key: String, store: ConversationCacheStore, scope: CoroutineScope,
        answered: suspend (ConversationSession) -> Unit = {}): ConversationState {
        val release = history.hold()
        val chat = session(history.server, key, store, scope)
        val reading = scope.launch { chat.refreshGroupChat() }
        assertTrue("the read reached the server", withContext(Dispatchers.IO) { history.arrived.await(5, TimeUnit.SECONDS) })
        val before = chat.state.value
        release.countDown(); history.held = null
        reading.join()
        answered(chat)
        chat.close()
        return before
    }

    private fun test(block: suspend (History, CoroutineScope) -> Unit) = runBlocking {
        val server = MockWebServer(); server.start(); val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try { block(History(server), scope) } finally { scope.cancel(); server.shutdown() }
    }

    private suspend fun visitEmpty(history: History, key: String, store: ConversationCacheStore, scope: CoroutineScope) {
        val first = session(history.server, key, store, scope)
        first.refreshGroupChat()
        assertTrue(first.state.value.historyChecked); assertTrue(first.state.value.messages.isEmpty())
        first.close()
    }

    @Test fun aKnownEmptyChatShowsItsOpeningAtOnceOnReturnEvenAfterTheProcessEnds() = test { history, scope ->
        val directory = temporary.newFolder()
        visitEmpty(history, cedar, FileConversationCacheStore(directory), scope)
        val before = returnTo(history, cedar, FileConversationCacheStore(directory), scope) { chat ->
            assertTrue(chat.state.value.historyChecked); assertFalse(chat.state.value.keptEmpty)
            assertTrue(chat.state.value.messages.isEmpty())
        }
        assertTrue("kept empty before the answer", before.keptEmpty)
        assertFalse(before.historyChecked); assertFalse(before.loading); assertFalse(before.hasOlder)
        assertEquals("main", before.conversationId)
        assertTrue(FileConversationCacheStore(directory).open(cedar, null).knownEmpty())
    }

    @Test fun aFirstVisitStillLoads() = test { history, scope ->
        val before = returnTo(history, cedar, MemoryConversationCacheStore(), scope)
        assertFalse("never answered: nothing kept", before.keptEmpty)
        assertFalse(before.historyChecked)
    }

    @Test fun aNewMessageReplacesTheKeptEmptyChat() = test { history, scope ->
        val store = MemoryConversationCacheStore()
        visitEmpty(history, cedar, store, scope)
        history.messages = listOf(message(1, "Hello Cedar"))
        val before = returnTo(history, cedar, store, scope) { chat ->
            assertEquals(listOf("Hello Cedar"), chat.state.value.messages.map { it.text })
            assertFalse(chat.state.value.keptEmpty)
        }
        assertTrue(before.keptEmpty)
        assertFalse(store.open(cedar, null).knownEmpty())
        val next = returnTo(history, cedar, store, scope)
        assertFalse("the stored message shows instead", next.keptEmpty)
        assertEquals(listOf("Hello Cedar"), next.messages.map { it.text })
    }

    @Test fun aChatWhoseOnlyMessageWasUnfinishedIsNotKeptEmpty() = test { history, scope ->
        val store = MemoryConversationCacheStore()
        history.messages = listOf(message(1, "", status = "running"))
        val first = session(history.server, cedar, store, scope)
        first.refreshGroupChat(); first.close()
        assertTrue("nothing finished was stored", store.open(cedar, null).latest().isEmpty())
        assertFalse(store.open(cedar, null).knownEmpty())
        assertFalse(returnTo(history, cedar, store, scope).keptEmpty)
    }

    @Test fun aRefusalClearsTheKeptEmptyChatAndAFailedReadKeepsIt() = test { history, scope ->
        val store = MemoryConversationCacheStore()
        visitEmpty(history, cedar, store, scope)
        history.failure = MockResponse().setResponseCode(503)
        returnTo(history, cedar, store, scope) { chat ->
            assertTrue("a server failure keeps it", chat.state.value.keptEmpty)
            assertTrue(chat.state.value.connectionLost)
        }
        assertTrue(store.open(cedar, null).knownEmpty())
        history.failure = MockResponse().setResponseCode(403)
            .setBody("""{"error":{"code":"owner_unavailable","message":"You are no longer in this group."}}""")
        returnTo(history, cedar, store, scope) { chat -> assertFalse("a refusal clears it", chat.state.value.keptEmpty) }
        assertFalse(store.open(cedar, null).knownEmpty())
        history.failure = null
        visitEmpty(history, cedar, store, scope)
        store.deleteAccount(cedar)
        assertFalse("a lost Group's stored copy is deleted", returnTo(history, cedar, store, scope).keptEmpty)
    }

    @Test fun aKeptEmptyChatNeverShowsInAnotherSpaceOrAccount() = test { history, scope ->
        val directory = temporary.newFolder()
        val store = FileConversationCacheStore(directory)
        visitEmpty(history, cedar, store, scope)
        assertFalse("another Group", returnTo(history, smiths, store, scope).keptEmpty)
        assertFalse("Personal", returnTo(history, "alice", store, scope).keptEmpty)
        assertFalse("another account", returnTo(history, "bob|owner:cedar", store, scope).keptEmpty)
        store.removeAll()
        assertFalse("another account signed in on this device", returnTo(history, cedar, store, scope).keptEmpty)
    }
}

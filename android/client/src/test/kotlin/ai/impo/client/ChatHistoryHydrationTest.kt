package ai.impo.client

import kotlinx.coroutines.*
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.Assert.*
import org.junit.Test
import java.util.concurrent.atomic.AtomicInteger

class ChatHistoryHydrationTest {
    private fun page(text: String = "", parts: String = "[]") = """{"conversationId":"main","messages":[{"id":"reply","role":"assistant","sequence":1,"text":"$text","status":"completed","createdAt":"2026-10-16T00:00:00Z","parts":$parts}],"activeSubmissions":[],"hasMore":false,"nextAfterSequence":1}"""
    private fun session(server: MockWebServer, scope: CoroutineScope) = ConversationSession(
        ImpoClient(server.url("/").toString(), StaticTokenProvider("alice", "alice"), true), "alice",
        store = MemoryConversationOutboxStore(), scope = scope)

    @Test fun completedEmptyHistoryRefetchesAndShowsTheReadyReplyWithoutRestart() = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setBody(page()))
            server.enqueue(MockResponse().setBody(page("Recovered history")))
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            val chat = session(server, scope)
            try {
                chat.refresh()
                assertTrue(chat.state.value.historyHydrating)
                withTimeout(5000) { while (chat.state.value.historyHydrating) delay(10) }
                assertEquals("Recovered history", chat.state.value.messages.single().text)
                assertFalse(chat.state.value.connectionLost)
                assertEquals(2, server.requestCount)
            } finally { chat.close(); scope.cancel() }
        }
    }

    @Test fun backgroundStopsHydrationAndPersistentMissingContentEndsWithRetry() = runBlocking {
        MockWebServer().use { server ->
            val reads = AtomicInteger()
            server.dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse { reads.incrementAndGet(); return MockResponse().setBody(page()) }
            }
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            val chat = session(server, scope)
            try {
                chat.refresh(); chat.setForeground(false)
                delay(650)
                assertEquals(1, reads.get())
                assertFalse(chat.state.value.historyHydrating)
                chat.setForeground(true); chat.refresh()
                withTimeout(5000) { while (chat.state.value.historyHydrating) delay(10) }
                assertTrue(chat.state.value.connectionLost)
                assertFalse(chat.state.value.loading)
                assertEquals(5, reads.get()) // Initial read, explicit foreground read, three bounded retries.
                delay(600)
                assertEquals(5, reads.get())
            } finally { chat.close(); scope.cancel() }
        }
    }

    @Test fun trulyEmptyAndToolOnlyHistoryDoNotStartHydration() = runBlocking {
        val histories = listOf("""{"conversationId":"main","messages":[],"activeSubmissions":[],"hasMore":false,"nextAfterSequence":0}""",
            page(parts = """[{"type":"dynamic-tool","toolName":"impo_open_link","state":"output-available","output":{"kind":"client_action"}}]"""))
        for (history in histories) MockWebServer().use { server ->
            server.enqueue(MockResponse().setBody(history))
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            val chat = session(server, scope)
            try {
                chat.refresh()
                assertFalse(chat.state.value.historyHydrating)
                assertFalse(chat.state.value.connectionLost)
                delay(600)
                assertEquals(1, server.requestCount)
            } finally { chat.close(); scope.cancel() }
        }
    }
}

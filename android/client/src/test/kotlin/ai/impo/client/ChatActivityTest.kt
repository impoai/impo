package ai.impo.client

import kotlinx.coroutines.*
import okhttp3.mockwebserver.*
import org.junit.Assert.*
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

class ChatActivityTest {
    private val idle = """{"conversationId":"main","messages":[],"activeSubmissions":[],"hasMore":false,"nextAfterSequence":0}"""
    private val active = """{"conversationId":"main","messages":[],"activeSubmissions":[{"submissionId":"run","messageId":"reply","status":"running"}],"hasMore":false,"nextAfterSequence":0}"""

    @Test fun historyReadsStayIdleUntilAnActiveRunIsConfirmedAndTerminalSyncReturnsToIdle() = runBlocking {
        val server = MockWebServer()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val history = AtomicInteger()
        val running = AtomicBoolean()
        val gates = List(4) { CountDownLatch(1) }
        val streamGate = CountDownLatch(1)
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                if (request.path!!.endsWith("/stream")) {
                    check(streamGate.await(10, TimeUnit.SECONDS))
                    running.set(false)
                    val events = listOf(
                        """{"type":"start","messageId":"reply"}""",
                        """{"type":"data-instant-submission","data":{"schemaVersion":1,"submissionId":"run","status":"completed"}}""",
                        """{"type":"finish"}""", "[DONE]").joinToString("") { "data: $it\n\n" }
                    return MockResponse().setHeader("Content-Type", "text/event-stream")
                        .setHeader("x-vercel-ai-ui-message-stream", "v1").setBody(events)
                }
                check(request.method == "GET" && request.path!!.startsWith("/api/v1/conversation?"))
                val index = history.getAndIncrement()
                check(gates[index].await(10, TimeUnit.SECONDS))
                return MockResponse().setBody(if (running.get()) active else idle)
            }
        }
        server.start()
        val client = ImpoClient(server.url("/").toString(), StaticTokenProvider("token", "alice"), true)
        val session = ConversationSession(client, "alice", store = MemoryConversationOutboxStore(), scope = scope)
        suspend fun awaitHistory(count: Int) = withTimeout(5_000) { while (history.get() < count) delay(10) }
        try {
            repeat(2) { index ->
                val read = launch { session.refresh() }
                awaitHistory(index + 1)
                assertTrue(session.state.value.loading)
                assertFalse(session.state.value.busy)
                assertTrue(session.state.value.activeSubmissionIds.isEmpty())
                gates[index].countDown(); read.join()
                assertFalse(session.state.value.loading)
                assertFalse(session.state.value.busy)
            }
            running.set(true)
            val resume = launch { session.refresh() }
            awaitHistory(3)
            assertFalse(session.state.value.busy)
            gates[2].countDown(); resume.join()
            assertTrue(session.state.value.busy)
            assertEquals(setOf("run"), session.state.value.activeSubmissionIds)
            streamGate.countDown()
            awaitHistory(4)
            assertTrue(session.state.value.loading)
            assertFalse(session.state.value.busy)
            assertTrue(session.state.value.activeSubmissionIds.isEmpty())
            gates[3].countDown()
            withTimeout(5_000) { while (session.state.value.loading) delay(10) }
            assertFalse(session.state.value.connectionLost)
        } finally {
            gates.forEach { it.countDown() }; streamGate.countDown()
            session.close(); scope.cancel(); server.shutdown()
        }
    }
}

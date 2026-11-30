package ai.impo.client

import kotlinx.coroutines.*
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.*
import org.junit.Assert.*
import org.junit.Test
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/** Auto read (contracts/message-actions.md) reads only the reply to a message this device sent. */
class ReplyEndSentHereTest {
    private fun message(id: String, role: String, sequence: Int, text: String) =
        """{"id":"$id","role":"$role","sequence":$sequence,"text":"$text","status":"completed","createdAt":"2026-11-19T00:00:00Z"}"""
    private fun page(messages: String, active: Boolean) = """{"conversationId":"main","messages":[$messages],"activeSubmissions":[${
        if (active) """{"submissionId":"run","messageId":"assistant","status":"running"}""" else ""}],"hasMore":false,"nextAfterSequence":0}"""
    private fun stream(submission: String, reply: String, text: String) = listOf("""{"type":"start","messageId":"$reply"}""", """{"type":"text-start","id":"text"}""",
        """{"type":"text-delta","id":"text","delta":"$text"}""", """{"type":"text-end","id":"text"}""",
        """{"type":"data-instant-submission","data":{"schemaVersion":1,"submissionId":"$submission","status":"completed"}}""", """{"type":"finish"}""", "[DONE]")
        .joinToString("") { "data: $it\n\n" }
    private fun events(body: String) = MockResponse().setHeader("Content-Type", "text/event-stream").setHeader("x-vercel-ai-ui-message-stream", "v1").setBody(body)

    @Test fun aReplyRunningAtOpenIsNotSentHereAndTheReplyToThisSessionsSendIs() = runBlocking {
        val server = MockWebServer(); server.start()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val firstStreamed = AtomicBoolean(false)
        val sent = AtomicBoolean(false)
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.path!!
                return when {
                    path == "/api/v1/conversation/messages" -> { sent.set(true); MockResponse().setResponseCode(202).setBody("""{"messageId":"user2","submissionId":"run2"}""") }
                    path == "/api/v1/submissions/run/stream" -> { firstStreamed.set(true); events(stream("run", "assistant", "Already running")) }
                    path == "/api/v1/submissions/run2/stream" -> events(stream("run2", "assistant2", "Your answer"))
                    path.startsWith("/api/v1/submissions/") -> MockResponse().setBody("""{"submissionId":"run2","messageId":"assistant2","status":"completed"}""")
                    path.startsWith("/api/v1/conversation?") -> MockResponse().setBody(when {
                        sent.get() -> page(message("assistant", "assistant", 1, "Already running") + "," + message("user2", "user", 2, "Hello") + "," +
                            message("assistant2", "assistant", 3, "Your answer"), active = false)
                        firstStreamed.get() -> page(message("assistant", "assistant", 1, "Already running"), active = false)
                        else -> page("", active = true)
                    })
                    else -> MockResponse().setResponseCode(404)
                }
            }
        }
        val client = ImpoClient(server.url("/").toString(), StaticTokenProvider("token", "alice"), true,
            OkHttpClient.Builder().retryOnConnectionFailure(false).readTimeout(2, TimeUnit.SECONDS).build())
        val session = ConversationSession(client, "alice", store = MemoryConversationOutboxStore(), scope = scope)
        try {
            session.refresh()
            withTimeout(5000) { while (session.state.value.replyEnded == null) delay(10) }
            assertEquals(ReplyEnd("assistant", failed = false, sentHere = false), session.state.value.replyEnded)
            session.send("Hello")
            withTimeout(5000) { while (session.state.value.replyEnded?.messageId != "assistant2") delay(10) }
            assertEquals(ReplyEnd("assistant2", failed = false, sentHere = true), session.state.value.replyEnded)
        } finally { session.close(); scope.cancel(); server.shutdown() }
    }
}

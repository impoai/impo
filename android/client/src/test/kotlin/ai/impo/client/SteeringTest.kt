package ai.impo.client

import kotlinx.coroutines.*
import kotlinx.serialization.json.*
import okhttp3.mockwebserver.*
import org.junit.Assert.*
import org.junit.Test
import java.util.concurrent.CopyOnWriteArrayList

class SteeringTest {
    @Test fun mainAcceptsTypedAndSpokenCorrectionsWhileReplyIsActive() = exercise(null)
    @Test fun taskAcceptsAnotherMessageBeforeThePreviousReplyEnds() = exercise("task")

    private fun exercise(taskId: String?) = runBlocking {
        val server = MockWebServer()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val requests = CopyOnWriteArrayList<JsonObject>()
        val path = if (taskId == null) "/conversation" else "/tasks/task"
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val route = request.requestUrl!!.encodedPath.removePrefix("/api/v1")
                if (route.endsWith("/stream")) return MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE)
                if (request.method == "POST" && (route.endsWith("/messages") || route.endsWith("/voice-messages"))) {
                    val body = ProtocolJson.parseToJsonElement(request.body.readUtf8()).jsonObject
                    requests.add(body)
                    return MockResponse().setResponseCode(202).setBody("""{"messageId":"user${requests.size}","submissionId":"run${requests.size}","text":"spoken correction"}""")
                }
                val n = requests.size
                if (route.startsWith("/submissions/")) return MockResponse().setBody("""{"submissionId":"run$n","messageId":"reply$n","status":"running"}""")
                if (route == path || route == "$path/conversation") {
                    val messages = requests.mapIndexed { i, body -> """{"id":"user${i+1}","role":"user","sequence":${i*2+1},"text":${body["text"] ?: JsonPrimitive("spoken correction")},"status":"completed","createdAt":"2026-10-14T00:00:00Z"}""" }.joinToString(",")
                    return MockResponse().setBody("""{"taskId":"task","title":"Steering","conversationId":"main","messages":[$messages],"activeSubmissions":[{"submissionId":"run$n","messageId":"reply$n","status":"running"}],"hasMore":false,"nextAfterSequence":${n*2+1},"nextBeforeSequence":1}""")
                }
                return MockResponse().setResponseCode(404)
            }
        }
        server.start()
        val session = ConversationSession(ImpoClient(server.url("/").toString(), StaticTokenProvider("token", "alice"), true),
            "alice", taskId = taskId, store = MemoryConversationOutboxStore(), scope = scope)
        suspend fun admitted() = withTimeout(5000) { while (session.state.value.hasPendingMessage || session.state.value.loading) delay(10) }
        try {
            session.refresh()
            assertTrue(session.state.value.busy)
            session.send("Keep the original goal, but make it shorter")
            admitted()
            assertTrue(session.state.value.busy)
            assertFalse(session.state.value.sending)
            session.send("Also use English")
            admitted()
            if (taskId == null) {
                assertTrue(session.sendVoice(VoiceClip.fromBytes(byteArrayOf(42), "audio/wav")))
                admitted()
            }
            assertEquals(if (taskId == null) 3 else 2, requests.size)
            assertTrue(requests.all { it["steer"] == JsonPrimitive(true) })
            assertEquals(requests.size, requests.map { it["clientMessageId"] }.distinct().size)
            assertFalse(session.state.value.connectionLost)
        } finally { session.close(); scope.cancel(); server.shutdown() }
    }
}

package ai.impo.client

import kotlinx.coroutines.*
import kotlinx.serialization.json.*
import okhttp3.mockwebserver.*
import org.junit.Assert.*
import org.junit.Test
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicReference
import java.nio.file.Files

class SteeringTest {
    @Test fun mainAcceptsTypedCorrectionsWhileReplyIsActive() = exercise(null)
    @Test fun taskAcceptsAnotherMessageBeforeThePreviousReplyEnds() = exercise("task")

    @Test fun mainRetryKeepsTheOriginalSteeringFlagWhileANewerRunIsActive() = replayWhileNewerRunIsActive(null, true)
    @Test fun taskRetryKeepsTheOriginalSteeringFlagWhileANewerRunIsActive() = replayWhileNewerRunIsActive("task", true)
    @Test fun legacyQueuedRetryDoesNotBecomeASteeringRequestAfterHistoryRefresh() = replayWhileNewerRunIsActive(null, false)

    private fun replayWhileNewerRunIsActive(taskId: String?, steer: Boolean) = runBlocking {
        val directory = Files.createTempDirectory("steering-replay").toFile()
        val server = MockWebServer(); val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val requests = CopyOnWriteArrayList<String>(); val cancellations = CopyOnWriteArrayList<String>()
        val active = AtomicReference("older-run")
        val historyPath = if (taskId == null) "/conversation" else "/tasks/task/conversation"
        val messagePath = if (taskId == null) "/conversation/messages" else "/tasks/task/messages"
        val command = MessageCommand("original-command", "Frozen correction", ClientContext("UTC", "2026-11-27T10:00:00Z"), listOf("original-file"), steer)
        val original = OutboxEntry(PendingMessage("alice", command, taskId = taskId, deviceId = if (taskId == null) "original-device" else null))
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val route = request.requestUrl!!.encodedPath.removePrefix("/api/v1")
                if (route.endsWith("/cancel")) { cancellations += route; return MockResponse().setResponseCode(202) }
                if (route == messagePath && request.method == "POST") {
                    requests += request.body.readUtf8()
                    return if (requests.size == 1) MockResponse().setResponseCode(503).setBody("""{"error":{"code":"agent_unavailable","message":"Signal failed after commit","retryable":true}}""")
                        else MockResponse().setResponseCode(202).setBody("""{"messageId":"original-user","submissionId":"original-receipt"}""")
                }
                if (route.endsWith("/stream")) return MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE)
                if (route == historyPath) return MockResponse().setBody("""{"taskId":"task","title":"Steering","conversationId":"conversation","messages":[],"activeSubmissions":[{"submissionId":"${active.get()}","messageId":"active-reply","status":"running"}],"hasMore":false,"nextAfterSequence":0,"nextBeforeSequence":0}""")
                if (route == "/submissions/original-receipt") return MockResponse().setBody("""{"submissionId":"original-receipt","messageId":"original-reply","status":"completed"}""")
                return MockResponse().setResponseCode(404)
            }
        }
        server.start()
        fun session(store: ConversationOutboxStore) = ConversationSession(ImpoClient(server.url("/").toString(), StaticTokenProvider("token", "alice"), true),
            "alice", taskId = taskId, store = store, scope = scope, deviceId = { error("Retry must keep its original preparation") })
        var store = FileConversationOutboxStore(directory); store.save(original)
        val first = session(store); var reopened: ConversationSession? = null
        try {
            first.refresh()
            assertTrue(first.state.value.busy); assertTrue(requests.isEmpty())
            first.retryPending()
            assertEquals(1, requests.size); assertTrue(first.state.value.outgoing.single().delivery.canRetry)
            assertEquals(command, store.load("alice", taskId)!!.pending!!.command)
            active.set("newer-run"); first.close()
            store = FileConversationOutboxStore(directory)
            val second = session(store); reopened = second
            second.refresh()
            assertEquals(1, requests.size); assertTrue("newer-run" in second.state.value.activeSubmissionIds)
            assertEquals(command, store.load("alice", taskId)!!.pending!!.command)
            second.retryPending()
            assertEquals(2, requests.size); assertEquals(requests[0], requests[1])
            val body = ProtocolJson.parseToJsonElement(requests[1]).jsonObject
            assertEquals(JsonPrimitive(command.clientMessageId), body["clientMessageId"])
            if (steer) assertEquals(JsonPrimitive(true), body["steer"]) else assertFalse(body.containsKey("steer"))
            second.refresh()
            assertEquals("newer-run", active.get()); assertTrue("newer-run" in second.state.value.activeSubmissionIds)
            assertTrue(cancellations.isEmpty()); assertEquals("accepted", second.state.value.outgoing.single().delivery.phase)
            second.retryPending()
            assertEquals(2, requests.size); assertTrue(cancellations.isEmpty())
        } finally { first.close(); reopened?.close(); scope.cancel(); server.shutdown(); directory.deleteRecursively() }
    }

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
            assertEquals(2, requests.size)
            assertTrue(requests.all { it["steer"] == JsonPrimitive(true) })
            assertEquals(requests.size, requests.map { it["clientMessageId"] }.distinct().size)
            val sent = requests.map { it.getValue("clientMessageId").jsonPrimitive.content }
            val entries = session.state.value.entries
            assertEquals("each message sent during a reply is one row, in tap order", sent, entries.filter { it.kind == TimelineKind.Message }.map { it.key })
            assertTrue("a reply row belongs to one of the two asks", entries.filter { it.kind == TimelineKind.Reply }.all { it.key in sent.map { id -> ChatTimeline.replyKey(id) } })
            assertFalse(session.state.value.connectionLost)
        } finally { session.close(); scope.cancel(); server.shutdown() }
    }
}

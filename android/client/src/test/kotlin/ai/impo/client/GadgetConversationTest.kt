package ai.impo.client

import kotlinx.coroutines.*
import kotlinx.serialization.json.JsonElement
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.*
import org.junit.Assert.*
import org.junit.Test
import java.time.Instant
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

class GadgetConversationTest {
    private fun part(data: String) = ProtocolJson.decodeFromString<JsonElement>("""{"type":"data-impo-gadget","data":$data}""")
    private fun message(role: String, text: String = "", status: String = "completed", parts: String = "[]") =
        ProtocolJson.decodeFromString<ConversationMessage>("""{"id":"m","role":"$role","sequence":1,"text":"$text","status":"$status","parts":$parts}""")

    @Test fun decodesEveryOrigin() {
        assertEquals(GadgetOrigin.Voice, GadgetOrigin.fromPart(part("""{"origin":"voice"}""")))
        assertEquals(GadgetOrigin.Spoken, GadgetOrigin.fromPart(part("""{"origin":"spoken"}""")))
        assertEquals(GadgetOrigin.Event("picked_up", "Lifted from the desk."), GadgetOrigin.fromPart(part("""{"origin":"event","name":"picked_up","label":"Lifted from the desk."}""")))
        val live = GadgetOrigin.fromPart(part("""{"origin":"live_session","startedAt":"2026-10-24T10:00:00Z","endedAt":"2026-10-24T10:06:00Z",
            "transcript":[{"who":"person","text":"How long?"},{"who":"gadget","text":"Nine minutes."},{"who":"robot","text":"skipped"},{"who":"person"}]}"""))
        assertEquals(GadgetOrigin.LiveSession(Instant.parse("2026-10-24T10:00:00Z"), Instant.parse("2026-10-24T10:06:00Z"),
            listOf(GadgetOrigin.LiveLine(true, "How long?"), GadgetOrigin.LiveLine(false, "Nine minutes."))), live)
    }

    @Test fun unknownOrMalformedOriginsRenderAsBefore() {
        assertNull(GadgetOrigin.fromPart(part("""{"origin":"live_request"}""")))
        assertNull(GadgetOrigin.fromPart(part("""{"origin":"event","name":"shaken"}""")))
        assertNull(GadgetOrigin.fromPart(part("""{"origin":"live_session","startedAt":"soon","endedAt":"2026-10-24T10:06:00Z","transcript":[]}""")))
        assertNull(GadgetOrigin.fromPart(part("false")))
        assertNull(GadgetOrigin.fromPart(ProtocolJson.decodeFromString("""{"type":"text","text":"hi"}""")))
        assertNull(message("user", "hi", parts = """[{"type":"text","text":"hi"}]""").gadget)
        assertEquals(GadgetOrigin.Voice, message("user", "hi", parts = """[{"type":"text","text":"hi"},{"type":"data-impo-gadget","data":{"origin":"voice"}}]""").gadget)
    }

    @Test fun liveMinutesRoundToTheNearestMinuteAndAreAtLeastOne() {
        fun minutes(seconds: Long) = GadgetOrigin.LiveSession(Instant.EPOCH, Instant.EPOCH.plusSeconds(seconds), emptyList()).minutes
        assertEquals(1, minutes(0)); assertEquals(1, minutes(20)); assertEquals(1, minutes(89))
        assertEquals(2, minutes(90)); assertEquals(6, minutes(360)); assertEquals(6, minutes(389))
    }

    @Test fun aReplyWithNothingToShowHasNoRow() {
        assertTrue(message("assistant").isEmptyReply)
        assertTrue(message("assistant", parts = """[{"type":"data-impo-gadget","data":{"origin":"spoken"}}]""").isEmptyReply)
        assertTrue("Thinking… stands for a running reply before its first content", message("assistant", status = "running").isEmptyReply)
        assertTrue(message("assistant", status = "queued").isEmptyReply)
        assertFalse(message("assistant", "Hi").isEmptyReply)
        assertFalse(message("assistant", "Hi", status = "running").isEmptyReply)
        assertFalse(message("assistant", status = "failed").isEmptyReply)
        assertFalse(message("assistant", status = "cancelled").isEmptyReply)
        assertFalse(message("user").isEmptyReply)
        assertFalse(message("assistant", status = "running", parts = """[{"type":"data-instant-file","id":"f1","data":{"schemaVersion":1,"fileId":"f1","name":"a.pdf","mediaType":"application/pdf","sizeBytes":1}}]""").isEmptyReply)
    }

    @Test fun aStreamedFileKeepsTheGadgetOriginFromHistory() = runBlocking {
        val server = MockWebServer(); server.start()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val reads = AtomicInteger()
            val observed = CopyOnWriteArrayList<ConversationMessage>()
            val spoken = """{"type":"data-impo-gadget","data":{"origin":"spoken"}}"""
            val events = listOf("""{"type":"start","messageId":"assistant"}""",
                """{"type":"data-instant-file","id":"f1","data":{"schemaVersion":1,"fileId":"f1","name":"a.pdf","mediaType":"application/pdf","sizeBytes":1}}""",
                """{"type":"text-start","id":"text"}""", """{"type":"text-delta","id":"text","delta":"Here"}""", """{"type":"text-end","id":"text"}""",
                """{"type":"finish"}""", "[DONE]").joinToString("") { "data: $it\n\n" }
            server.dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse = when {
                    request.path!!.endsWith("/stream") -> MockResponse().setHeader("Content-Type", "text/event-stream")
                        .setHeader("x-vercel-ai-ui-message-stream", "v1").setBody(events).throttleBody(64, 30, TimeUnit.MILLISECONDS)
                    reads.incrementAndGet() == 1 -> MockResponse().setBody("""{"conversationId":"c","messages":[{"id":"assistant","role":"assistant","sequence":1,"text":"","status":"running","createdAt":"2026-10-24T00:00:00Z","parts":[$spoken]}],"activeSubmissions":[{"submissionId":"run","messageId":"assistant","status":"running"}]}""")
                    else -> MockResponse().setBody("""{"conversationId":"c","messages":[{"id":"assistant","role":"assistant","sequence":1,"text":"Here","status":"completed","createdAt":"2026-10-24T00:00:00Z","parts":[$spoken]}]}""")
                }
            }
            val client = ImpoClient(server.url("/").toString(), StaticTokenProvider("token", "alice"), true,
                OkHttpClient.Builder().retryOnConnectionFailure(false).readTimeout(2, TimeUnit.SECONDS).build())
            val session = ConversationSession(client, "alice", store = MemoryConversationOutboxStore(), scope = scope)
            val collector = scope.launch(start = CoroutineStart.UNDISPATCHED) {
                session.state.collect { state -> state.messages.firstOrNull { it.id == "assistant" }?.let { observed += it } }
            }
            session.refresh()
            withTimeout(5000) { while (session.state.value.messages.none { it.status == "completed" }) delay(10) }
            val streamed = observed.filter { it.files.isNotEmpty() }
            assertTrue("The streamed file must be observed", streamed.isNotEmpty())
            assertTrue(streamed.all { it.gadget == GadgetOrigin.Spoken })
            collector.cancelAndJoin(); session.close()
        } finally { scope.cancel(); server.shutdown() }
    }
}

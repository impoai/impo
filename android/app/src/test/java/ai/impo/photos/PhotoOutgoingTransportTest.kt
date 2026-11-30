package ai.impo.photos

import ai.impo.client.*
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.flow.toList
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.*
import org.junit.Assert.*
import org.junit.Test
import java.time.Instant
import java.time.ZoneId
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean

class PhotoOutgoingTransportTest {
    @Test fun samePhotoRequestRetriesItsOriginalPersonalDeviceAndAcceptedReceiptOnlyReconnects() = runBlocking {
        val server = MockWebServer(); val accepted = AtomicBoolean(false); val bodies = CopyOnWriteArrayList<String>()
        val chunks = listOf("""{"type":"start","messageId":"answer"}""", """{"type":"finish"}""", "[DONE]").joinToString("") { "data: $it\n\n" }
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = if (request.path == "/api/v1/conversation/messages") {
                assertNull(request.getHeader("Impo-Owner"))
                bodies += request.body.readUtf8()
                if (!accepted.get()) MockResponse().setResponseCode(503).setBody("""{"error":{"code":"agent_unavailable","message":"Signal failed","retryable":true}}""")
                else MockResponse().setResponseCode(202).setBody("""{"messageId":"user","submissionId":"run"}""")
            } else MockResponse().setHeader("Content-Type", "text/event-stream").setHeader("x-vercel-ai-ui-message-stream", "v1").setBody(chunks)
        }
        server.start()
        try {
            val client = ImpoClient(server.url("/").toString(), StaticTokenProvider("token", "alice"), true,
                OkHttpClient.Builder().retryOnConnectionFailure(false).build())
            val transport = LivePhotoLifeTransport(client)
            val message = PhotoAskCommand.create("Where did I eat?", ZoneId.of("UTC"), Instant.parse("2026-11-27T10:00:00Z"))
            var command = PhotoQuestionCommand("alice/personal", message, "original-device", OutgoingDelivery("alice/personal", message.clientMessageId, message.text))
            try { transport.ask(command).toList(); fail("Admission must be uncertain") } catch (_: ApiException) {}
            accepted.set(true)
            val response = transport.ask(command).toList()
            command = command.copy(receipt = response.firstNotNullOf { it.receipt })
            assertEquals(2, bodies.size); assertEquals(bodies[0], bodies[1])
            assertTrue(bodies[0].contains(message.clientMessageId)); assertTrue(bodies[0].contains("original-device"))
            transport.ask(command).toList()
            assertEquals(2, bodies.size)
        } finally { server.shutdown() }
    }
}

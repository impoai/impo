package ai.impo.client

import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.*
import org.junit.Test

class ContentReportTest {
    private val message = "0e7a1f44-0000-4000-8000-0000000000b2"
    private val group = "0e7a1f44-0000-4000-8000-000000000001"
    private val receipt = """{"report":{"id":"r1","createdAt":"2026-12-12T10:00:00Z"}}"""

    @Test fun aMessageReportPostsInTheGroupScope() = runBlocking {
        val server = MockWebServer(); server.start()
        try {
            val client = ImpoClient(server.url("/").toString(), StaticTokenProvider("token", "alice"), true, owner = group)
            server.enqueue(MockResponse().setResponseCode(201).setBody(receipt))
            assertEquals(ContentReportReceipt(ContentReport("r1", "2026-12-12T10:00:00Z")), client.report(ContentReportReason.Harassment, "  Rude  ", message))
            val request = server.takeRequest()
            assertEquals("POST", request.method)
            assertEquals("/api/v1/reports", request.path)
            assertEquals(group, request.getHeader(OWNER_HEADER))
            assertNull(request.getHeader(SYSTEM_MESSAGES_HEADER))
            assertEquals("""{"reason":"harassment","note":"Rude","messageId":"$message"}""", request.body.readUtf8())
        } finally { server.shutdown() }
    }

    @Test fun aPersonalReplyReportSendsNoOwnerAndAGroupReportNoMessage() = runBlocking {
        val server = MockWebServer(); server.start()
        try {
            val client = ImpoClient(server.url("/").toString(), StaticTokenProvider("token", "alice"), true, owner = group)
            server.enqueue(MockResponse().setResponseCode(201).setBody(receipt))
            server.enqueue(MockResponse().setResponseCode(201).setBody(receipt))
            client.personal().report(ContentReportReason.Spam, "", message)
            val personal = server.takeRequest()
            assertNull(personal.getHeader(OWNER_HEADER))
            assertEquals("""{"reason":"spam","messageId":"$message"}""", personal.body.readUtf8())
            client.report(ContentReportReason.Other, "", null)
            assertEquals("""{"reason":"other"}""", server.takeRequest().body.readUtf8())
        } finally { server.shutdown() }
    }

    @Test fun aRefusalKeepsTheServerMessage() = runBlocking {
        val server = MockWebServer(); server.start()
        try {
            val client = ImpoClient(server.url("/").toString(), StaticTokenProvider("token", "alice"), true, owner = group)
            server.enqueue(MockResponse().setResponseCode(429).setHeader("Retry-After", "60")
                .setBody("""{"error":{"code":"rate_limited","message":"Too many reports. Try again later."}}"""))
            val failure = runCatching { client.report(ContentReportReason.Spam, "", message) }.exceptionOrNull()
            assertTrue(failure is ApiException)
            assertEquals("rate_limited", (failure as ApiException).code)
        } finally { server.shutdown() }
    }

    @Test fun syncReadsAndTheStreamAskForSystemLines() = runBlocking {
        val server = MockWebServer(); server.start()
        try {
            val client = ImpoClient(server.url("/").toString(), StaticTokenProvider("token", "alice"), true)
            server.enqueue(MockResponse().setBody("{}"))
            runCatching { client.messageSync(0) }
            val sync = server.takeRequest()
            assertEquals("1", sync.getHeader(MESSAGE_SYNC_HEADER))
            assertEquals("1", sync.getHeader(SYSTEM_MESSAGES_HEADER))
            server.enqueue(MockResponse().setResponseCode(503))
            runCatching { client.events(messageSync = true).collect { } }
            val stream = server.takeRequest()
            assertEquals("1", stream.getHeader(MESSAGE_SYNC_HEADER))
            assertEquals("1", stream.getHeader(SYSTEM_MESSAGES_HEADER))
        } finally { server.shutdown() }
    }
}

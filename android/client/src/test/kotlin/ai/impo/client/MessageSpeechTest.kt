package ai.impo.client

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.encodeToString
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.*
import org.junit.Test

/** Read aloud links and the admin usage line (`contracts/message-actions.md`). */
class MessageSpeechTest {
    @Test fun usageLineFollowsTheContractExample() {
        val usage = MessageUsage("gpt-5.6-luna", 12_400, 10_100, 850, 120, 3, 0.03)
        assertEquals("gpt-5.6-luna · 12.4k in (10.1k cached) · 850 out (120 reasoning) · 3 credits · $0.03", usage.summary)
    }
    @Test fun usageLineOmitsZeroPartsAndUnknownCredits() {
        assertEquals("gpt-5.6-luna · 999 in · 40 out", MessageUsage("gpt-5.6-luna", 999, 0, 40, 0, null, null).summary)
        assertEquals("2.0M in (1.5M cached) · 1.0k out · 1 credit · $0.01", MessageUsage(null, 2_000_000, 1_500_000, 1_000, 0, 1, 0.01).summary)
    }
    @Test fun compactCountsUseOneDecimal() {
        assertEquals(listOf("0", "999", "1.0k", "12.4k", "999.9k", "1.0M", "3.2M"),
            listOf(0L, 999, 1_000, 12_449, 999_949, 999_950, 3_249_000).map(::compactCount))
    }
    @Test fun messagesDecodeWithAndWithoutUsageAndKeepItWhenCached() {
        val plain = ProtocolJson.decodeFromString<ConversationMessage>("""{"id":"m","role":"assistant","sequence":2,"text":"Hi","status":"completed"}""")
        assertNull(plain.usage)
        val admin = ProtocolJson.decodeFromString<ConversationMessage>(
            """{"id":"m","role":"assistant","sequence":2,"text":"Hi","status":"completed","usage":{"model":null,"inputTokens":10,"cachedInputTokens":0,"outputTokens":5,"reasoningTokens":0,"credits":null,"costUsd":null,"future":1}}""")
        assertEquals(MessageUsage(null, 10, 0, 5, 0, null, null), admin.usage)
        assertEquals(admin, ProtocolJson.decodeFromString<ConversationMessage>(ProtocolJson.encodeToString(admin)))
        assertEquals(plain, ProtocolJson.decodeFromString<ConversationMessage>(ProtocolJson.encodeToString(plain)))
    }
    @Test fun traceLineShowsTheTurnIdOrTheSubmissionAndDecodesWithoutUsage() {
        val sent = MessageTrace("turn_01JABC", "sub_1")
        assertEquals("turn_01JABC", sent.copyValue)
        val unsent = MessageTrace(null, "sub_2")
        assertEquals("sub_2", unsent.copyValue)
        val message = ProtocolJson.decodeFromString<ConversationMessage>(
            """{"id":"m","role":"assistant","sequence":2,"text":"Hi","status":"failed","trace":{"turnId":null,"submissionId":"sub_2","future":1}}""")
        assertEquals(unsent, message.trace); assertNull(message.usage)
        assertEquals(message, ProtocolJson.decodeFromString<ConversationMessage>(ProtocolJson.encodeToString(message)))
        assertNull(ProtocolJson.decodeFromString<ConversationMessage>("""{"id":"m","role":"assistant","sequence":2,"text":"Hi","status":"completed"}""").trace)
    }
    @Test fun speechLinkIsRequestedWithTheTokenAndResolvedAgainstTheApiOrigin() = runBlocking {
        val server = MockWebServer(); server.start()
        try {
            val client = ImpoClient(server.url("/").toString(), StaticTokenProvider("token", "alice"), true)
            server.enqueue(MockResponse().setBody("""{"url":"/api/v1/speech/abc.def","mimeType":"audio/mpeg","expiresAt":"2026-10-18T22:10:00.000Z"}"""))
            val speech = client.messageSpeech("reply")
            val request = server.takeRequest()
            assertEquals("POST", request.method); assertEquals("/api/v1/messages/reply/speech", request.path)
            assertEquals("Bearer token", request.getHeader("Authorization"))
            assertEquals(server.url("/api/v1/speech/abc.def").toString(), client.speechUrl(speech))
            for (url in listOf("https://elsewhere.example/api/v1/speech/a.b", "/api/v1/messages/x", "/api/v1/speech/../a", "//evil/api/v1/speech/a.b"))
                assertThrows(ProtocolException::class.java) { client.speechUrl(speech.copy(url = url)) }
        } finally { server.shutdown() }
    }
}

package ai.impo.client

import kotlinx.coroutines.*
import kotlinx.serialization.json.*
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.*
import org.junit.Test
import java.util.Base64
import java.util.concurrent.TimeUnit

class VoiceEndpointTest {
    private val audio = byteArrayOf(0, 1, -1, 42)
    private val receipt = """{"messageId":"user-voice","submissionId":"run-voice","text":"你好 👋 — hello","future":true}"""
    private fun client(server: MockWebServer, provider: TokenProvider = StaticTokenProvider("secret", "alice")) =
        ImpoClient(server.url("/instant").toString(), provider, true, OkHttpClient.Builder().readTimeout(2, TimeUnit.SECONDS).build())

    @Test fun aSavedCommandHoldsCanonicalAudioOfAtMostTwoMiB() {
        val maxBytes = 2 * 1024 * 1024
        val command = savedVoiceCommand(audio = audio)
        assertArrayEquals(audio, Base64.getDecoder().decode(command.audio))
        assertEquals(maxBytes, Base64.getDecoder().decode(savedVoiceCommand(audio = ByteArray(maxBytes), mimeType = "audio/wav").audio).size)
        assertThrows(IllegalArgumentException::class.java) { savedVoiceCommand(audio = ByteArray(maxBytes + 1)) }
        assertThrows(IllegalArgumentException::class.java) { savedVoiceCommand(audio = byteArrayOf()) }
        assertThrows(IllegalArgumentException::class.java) { savedVoiceCommand(mimeType = "text/plain") }
        assertThrows(IllegalArgumentException::class.java) { VoiceMessageCommand("saved-voice", "YQ", "audio/mp4") }
        assertThrows(IllegalArgumentException::class.java) { VoiceMessageCommand("saved-voice", "YQ==\n", "audio/mp4") }
        for (mime in listOf("audio/mp4", "audio/m4a", "audio/aac", "audio/mpeg", "audio/wav", "audio/ogg", "audio/webm", "audio/flac"))
            assertEquals(mime, savedVoiceCommand(mimeType = mime).mimeType)
        assertFalse(command.toString().contains(command.audio))
    }

    @Test fun aSavedClipIsSentWithItsFrozenAudioContextAndDeviceAcrossAuthRefresh() = runBlocking {
        MockWebServer().use { server ->
            val provider = object : TokenProvider {
                var current = SessionToken("alice", "old")
                override suspend fun token() = current
                override suspend fun refresh(rejected: SessionToken): SessionToken { current = SessionToken("alice", "new"); return current }
            }
            server.enqueue(MockResponse().setResponseCode(401))
            server.enqueue(MockResponse().setResponseCode(202).setBody(receipt))
            val command = savedVoiceCommand(audio = audio)
            val result = client(server, provider).sendVoiceMessage(command, "device")
            assertEquals("你好 👋 — hello", result.text)
            val first = server.takeRequest(); val second = server.takeRequest()
            val exact = first.body.readUtf8()
            assertEquals(exact, second.body.readUtf8())
            assertEquals("POST", first.method)
            assertEquals("/instant/api/v1/conversation/voice-messages", first.path)
            assertEquals("Bearer old", first.getHeader("Authorization"))
            assertEquals("Bearer new", second.getHeader("Authorization"))
            val body = ProtocolJson.parseToJsonElement(exact).jsonObject
            assertEquals(setOf("clientMessageId", "audio", "mimeType", "clientContext", "deviceId"), body.keys)
            assertEquals(command.clientMessageId, body.getValue("clientMessageId").jsonPrimitive.content)
            assertArrayEquals(audio, Base64.getDecoder().decode(body.getValue("audio").jsonPrimitive.content))
            assertEquals("2026-10-01T01:02:03.123Z", body.getValue("clientContext").jsonObject.getValue("currentDate").jsonPrimitive.content)
        }
    }

    @Test fun aVoiceMessageCarriesTheFilesAttachedBeforeTheHold() = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setResponseCode(202).setBody(receipt))
            val command = savedVoiceCommand(audio = audio, attachmentIds = listOf("6f0d3c1e-4b7a-4c55-9d1e-2a3b4c5d6e7f"))
            client(server).sendVoiceMessage(command)
            val body = ProtocolJson.parseToJsonElement(server.takeRequest().body.readUtf8()).jsonObject
            assertEquals(listOf("6f0d3c1e-4b7a-4c55-9d1e-2a3b4c5d6e7f"), body.getValue("attachmentIds").jsonArray.map { it.jsonPrimitive.content })
        }
    }

    @Test fun malformedAcceptanceNeverProvidesAUsableReceipt() = runBlocking {
        MockWebServer().use { server ->
            val client = client(server)
            for (body in listOf("""{"messageId":"user","submissionId":"run"}""", """{"messageId":"user","submissionId":"run","text":" "}""", """{"messageId":"","submissionId":"run","text":"Hello"}""")) {
                server.enqueue(MockResponse().setResponseCode(202).setBody(body))
                try { client.sendVoiceMessage(savedVoiceCommand(audio = audio)); fail("Expected malformed receipt") }
                catch (_: ProtocolException) { }
            }
        }
    }
}

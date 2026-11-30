package ai.impo.client

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.*
import org.junit.Test
import java.time.Instant

class EchoSessionsTest {
    @Test fun completenessFieldsAreOptionalAndDoNotInventFailedBatchIds() {
        val legacy = ProtocolJson.decodeFromString<EchoSession>("""{"id":"s","startedAt":"t","status":"empty"}""")
        assertNull(legacy.missingBatchCount); assertNull(legacy.chaptersIncomplete)
        val unknown = ProtocolJson.decodeFromString<EchoSession>("""{"id":"s","startedAt":"t","status":"empty","missingBatchCount":null,"chaptersIncomplete":null,"transcriptionIncomplete":null}""")
        assertNull(unknown.missingBatchCount); assertNull(unknown.chaptersIncomplete); assertNull(unknown.transcriptionIncomplete)
        val partial = ProtocolJson.decodeFromString<EchoSession>("""{"id":"s","startedAt":"t","status":"empty","missingBatchCount":2,"transcriptionIncomplete":true,"chaptersIncomplete":true,"speakers":{"status":"fallback","fallbackReason":"empty_second_pass"}}""")
        assertEquals(2, partial.missingBatchCount); assertEquals(true, partial.transcriptionIncomplete)
        assertEquals(true, partial.chaptersIncomplete); assertEquals("empty_second_pass", partial.speakers?.fallbackReason)
        assertTrue(partial.failedBatchIds.isEmpty())
    }

    @Test fun startAndEndSendTheSessionIdTimesAndReasonAndDecodeTheSession() = runBlocking {
        MockWebServer().use { server ->
            val client = ImpoClient(server.url("/").toString(), StaticTokenProvider("alice", "alice"), true)
            val id = "6d3f7a9e-2b4c-4d8e-9f10-1a2b3c4d5e6f"
            server.enqueue(MockResponse().setBody("""{"session":{"id":"$id","startedAt":"2026-10-13T10:00:00.000Z","plannedEndAt":"2026-10-13T12:00:00.000Z","endedAt":null,"endReason":null,"status":"recording","recordingCount":0,"noteId":null,"timeZone":"Asia/Shanghai"}}"""))
            val started = client.startEchoSession(id, Instant.parse("2026-10-13T10:00:00Z"), Instant.parse("2026-10-13T12:00:00Z"), "Asia/Shanghai")
            assertEquals("recording", started.status); assertNull(started.noteId)
            val request = server.takeRequest()
            assertEquals("/api/v1/listening/sessions", request.path)
            val body = Json.parseToJsonElement(request.body.readUtf8()).jsonObject
            assertEquals(id, body["sessionId"]!!.jsonPrimitive.content)
            assertEquals("2026-10-13T10:00:00.000Z", body["startedAt"]!!.jsonPrimitive.content)
            assertEquals("2026-10-13T12:00:00.000Z", body["plannedEndAt"]!!.jsonPrimitive.content)
            assertEquals("Asia/Shanghai", body["timeZone"]!!.jsonPrimitive.content)
            assertNull("Initial registration omits the additive update flag", body["existingOnly"])

            server.enqueue(MockResponse().setBody("""{"session":{"id":"$id","startedAt":"2026-10-13T10:00:00.000Z","plannedEndAt":"2026-10-13T12:00:00.000Z","endedAt":"2026-10-13T11:00:00.000Z","endReason":"manual","status":"ended","recordingCount":3,"noteId":null,"timeZone":"Asia/Shanghai"}}"""))
            val ended = client.endEchoSession(id, Instant.parse("2026-10-13T11:00:00Z"), EchoSessionEndReason.MANUAL)
            assertEquals("ended", ended.status); assertEquals("manual", ended.endReason); assertEquals(3, ended.recordingCount)
            val end = server.takeRequest()
            assertEquals("/api/v1/listening/sessions/$id/end", end.path)
            val endBody = Json.parseToJsonElement(end.body.readUtf8()).jsonObject
            assertEquals("manual", endBody["reason"]!!.jsonPrimitive.content)
            assertEquals("2026-10-13T11:00:00.000Z", endBody["endedAt"]!!.jsonPrimitive.content)

            server.enqueue(MockResponse().setResponseCode(409).setBody("""{"error":{"code":"session_conflict","message":"Different values","retryable":false}}"""))
            try { client.startEchoSession(id, Instant.parse("2026-10-13T09:00:00Z"), Instant.parse("2026-10-13T12:00:00Z"), "UTC"); fail("conflict expected") }
            catch (expected: ApiException) { assertEquals("session_conflict", expected.code) }
        }
    }
    @Test fun existingOnlyIsSerializedWithoutChangingTheSessionIdentity() = runBlocking {
        MockWebServer().use { server ->
            val client = ImpoClient(server.url("/").toString(), StaticTokenProvider("alice", "alice"), true)
            val id = "6d3f7a9e-2b4c-4d8e-9f10-1a2b3c4d5e6f"
            server.enqueue(MockResponse().setBody("""{"session":{"id":"$id","startedAt":"2026-11-06T10:00:00Z","status":"ended"}}"""))
            client.startEchoSession(id, Instant.parse("2026-11-06T10:00:00Z"), Instant.parse("2026-11-06T11:00:00Z"), "UTC", existingOnly = true)
            val request = server.takeRequest()
            assertEquals("POST", request.method); assertEquals("/api/v1/listening/sessions", request.path)
            val body = Json.parseToJsonElement(request.body.readUtf8()).jsonObject
            assertEquals(true, body["existingOnly"]!!.jsonPrimitive.boolean)
            assertEquals(id, body["sessionId"]!!.jsonPrimitive.content)
        }
    }

    @Test fun notesAndRecordsCarryTheOptionalSessionId() {
        val note = ProtocolJson.decodeFromString<EchoNote>("""{"id":"a","sessionId":"a","status":"ready","title":"T","startedAt":"x","endedAt":"y","updatedAt":"z"}""")
        assertEquals("a", note.sessionId)
        assertNull(ProtocolJson.decodeFromString<EchoNote>("""{"id":"a","status":"ready","title":"T","startedAt":"x","endedAt":"y","updatedAt":"z"}""").sessionId)
        val record = ProtocolJson.decodeFromString<EchoRecord>("""{"id":"r","clientSegmentId":"c","sessionId":"s","startedAt":"x","endedAt":"y","status":"transcribed"}""")
        assertEquals("s", record.sessionId)
    }
    @Test fun speakerSuggestionsDecodeAndAreOptional() {
        val labels = ProtocolJson.decodeFromString<EchoSpeakerLabels>("""{"revision":2,"passRevision":5,"items":[{"speaker":"S0","displayName":"Speaker 1","sample":"Hi","suggestion":{"name":"凌凌","evidence":"凌凌，今天谢谢你给我拍照。"}},{"speaker":"S1","name":"Alex","sample":"Hello"}]}""")
        assertEquals(EchoSpeakerSuggestion("凌凌", "凌凌，今天谢谢你给我拍照。"), labels.items[0].suggestion)
        assertNull(labels.items[1].suggestion)
    }
    @Test fun completeTranscriptionAndSpeakerRevisionsArePreserved() = runBlocking {
        MockWebServer().use { server ->
            val client = ImpoClient(server.url("/").toString(), StaticTokenProvider("alice", "alice"), true)
            val body = """{"session":{"id":"session","startedAt":"2026-10-15T10:00:00Z","status":"summarized","title":"A conversation","noteId":"session","transcriptionIncomplete":true,"failedBatchIds":["batch"],"speakerLabels":{"revision":4,"passRevision":2,"items":[{"speaker":"S0","name":"Alex","sample":"Hello"}]},"transcription":[{"id":"uncited","recordingId":"record","speaker":"S0","speakerName":"Alex","isSelf":false,"excludedFromMemory":false,"text":"An uncited line","startedAt":"2026-10-15T10:00:01Z","endedAt":"2026-10-15T10:00:02Z","timePrecision":"utterance"}]}}"""
            server.enqueue(MockResponse().setBody(body))
            val session = client.echoSession("session")
            assertEquals("An uncited line", session.transcription!!.single().text)
            assertEquals("Alex", session.transcription!!.single().speakerName)
            assertEquals(listOf("batch"), session.failedBatchIds)
            assertEquals(true, session.transcriptionIncomplete)
            server.takeRequest()
            server.enqueue(MockResponse().setBody(body))
            client.nameEchoSpeaker("session", "S0", null, 4, 2)
            val request = server.takeRequest()
            assertEquals("PATCH", request.method)
            assertEquals("/api/v1/listening/sessions/session/speaker-names", request.path)
            val mutation = Json.parseToJsonElement(request.body.readUtf8()).jsonObject
            assertEquals(JsonNull, mutation["name"])
            assertEquals(4, mutation["revision"]!!.jsonPrimitive.int)
            assertEquals(2, mutation["passRevision"]!!.jsonPrimitive.int)
        }
    }

}

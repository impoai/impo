package ai.impo.client

import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.*
import org.junit.Test
import java.time.Instant

class RewindAudioTest {
    @Test fun theProfileChoiceIsOptionalAndIsSentAlone() = runBlocking {
        MockWebServer().use { server ->
            val client = ImpoClient(server.url("/").toString(), StaticTokenProvider("token", "alice"), true)
            server.enqueue(MockResponse().setBody("""{"onboarded":true}"""))
            assertNull(client.profile().rewindAudio)
            server.takeRequest()
            server.enqueue(MockResponse().setBody("""{"onboarded":true,"rewindAudio":null}"""))
            assertNull(client.profile().rewindAudio)
            server.takeRequest()

            server.enqueue(MockResponse().setBody("""{"onboarded":true,"rewindAudio":"keep"}"""))
            assertEquals(RewindAudio.KEEP, client.setRewindAudio(RewindAudio.KEEP).rewindAudio)
            val request = server.takeRequest()
            assertEquals("PATCH", request.method); assertEquals("/api/v1/profile", request.path)
            assertEquals("""{"rewindAudio":"keep"}""", request.body.readUtf8())

            server.enqueue(MockResponse().setBody("""{"onboarded":true,"rewindAudio":"delete"}"""))
            assertEquals(RewindAudio.DELETE, client.updateProfile(ProfileUpdate(rewindAudio = RewindAudio.DELETE)).rewindAudio)
            assertEquals("""{"rewindAudio":"delete"}""", server.takeRequest().body.readUtf8())

            assertThrows(IllegalArgumentException::class.java) { runBlocking { client.setRewindAudio("forever") } }
            assertThrows(IllegalArgumentException::class.java) { ProfileUpdate(rewindAudio = "forever") }
            assertEquals(RewindAudio.DELETE, (ProfileUpdate(rewindAudio = RewindAudio.KEEP) + ProfileUpdate(rewindAudio = RewindAudio.DELETE)).rewindAudio)
            assertEquals(RewindAudio.KEEP, (ProfileUpdate(rewindAudio = RewindAudio.KEEP) + ProfileUpdate(mode = "Balanced")).rewindAudio)
        }
    }

    @Test fun aSessionWithoutTheAudioFieldsHasNoAudio() {
        val older = ProtocolJson.decodeFromString<EchoSession>("""{"id":"s","startedAt":"t","status":"summarized"}""")
        assertNull(older.audioRetention); assertFalse(older.audioAvailable)
        val unset = ProtocolJson.decodeFromString<EchoSession>("""{"id":"s","startedAt":"t","status":"summarized","audioRetention":null,"audioAvailable":true}""")
        assertNull(unset.audioRetention); assertTrue(unset.audioAvailable)
        val deleted = ProtocolJson.decodeFromString<EchoSession>("""{"id":"s","startedAt":"t","status":"summarized","audioRetention":"delete","audioAvailable":false}""")
        assertEquals(RewindAudio.DELETE, deleted.audioRetention); assertFalse(deleted.audioAvailable)
    }

    @Test fun thePlaylistKeepsCaptureOrderAndMakesEverySegmentAddressAbsolute() = runBlocking {
        MockWebServer().use { server ->
            val client = ImpoClient(server.url("/").toString(), StaticTokenProvider("token", "alice"), true)
            server.enqueue(MockResponse().setBody("""{"sessionId":"s1","expiresAt":"2026-12-01T11:00:00.000Z","segments":[
                {"id":"a","recordingId":"r1","startedAt":"2026-12-01T09:00:00.000Z","endedAt":"2026-12-01T09:05:00.000Z","mimeType":"audio/mp4","url":"/api/v1/listening/audio/tok.one"},
                {"id":"b","recordingId":"r2","startedAt":"2026-12-01T09:07:00.000Z","endedAt":"2026-12-01T09:09:00.000Z","mimeType":"audio/wav","url":"/api/v1/listening/audio/tok.two","later":true}]}"""))
            val playlist = client.echoSessionAudio("s1")
            val request = server.takeRequest()
            assertEquals("GET", request.method); assertEquals("/api/v1/listening/sessions/s1/audio", request.path)
            assertEquals("Bearer token", request.getHeader("Authorization"))
            assertEquals("s1", playlist.sessionId); assertEquals("2026-12-01T11:00:00.000Z", playlist.expiresAt)
            assertEquals(listOf("a", "b"), playlist.segments.map { it.id })
            assertEquals(listOf("r1", "r2"), playlist.segments.map { it.recordingId })
            assertEquals(server.url("/api/v1/listening/audio/tok.one").toString(), playlist.segments[0].url)
            assertEquals(server.url("/api/v1/listening/audio/tok.two").toString(), playlist.segments[1].url)
            assertEquals("audio/wav", playlist.segments[1].mimeType)

            server.enqueue(MockResponse().setBody("""{"sessionId":"s1","expiresAt":"2026-12-01T11:00:00.000Z"}"""))
            assertTrue(client.echoSessionAudio("s1").segments.isEmpty())
        }
    }

    @Test fun aSegmentAddressOutsideThisApiIsRefused() = runBlocking {
        MockWebServer().use { server ->
            val client = ImpoClient(server.url("/").toString(), StaticTokenProvider("token", "alice"), true)
            for (url in listOf("https://elsewhere.example/api/v1/listening/audio/t", "/api/v1/listening/sessions/s1", "/api/v1/listening/audio/../t", "//evil/api/v1/listening/audio/t", "/api/v1/listening/audio/t?x=1")) {
                server.enqueue(MockResponse().setBody("""{"sessionId":"s1","expiresAt":"2026-12-01T11:00:00.000Z","segments":[{"id":"a","recordingId":"r1","startedAt":"2026-12-01T09:00:00.000Z","endedAt":"2026-12-01T09:05:00.000Z","mimeType":"audio/mp4","url":"$url"}]}"""))
                try { client.echoSessionAudio("s1"); fail("refusal expected for $url") } catch (_: ProtocolException) {}
            }
        }
    }

    @Test fun aRewindWithNothingToPlayAnswersAudioUnavailable() = runBlocking {
        MockWebServer().use { server ->
            val client = ImpoClient(server.url("/").toString(), StaticTokenProvider("token", "alice"), true)
            server.enqueue(MockResponse().setResponseCode(404).setBody("""{"error":{"code":"audio_unavailable","message":"No audio is kept for this Rewind","retryable":false}}"""))
            try { client.echoSessionAudio("s1"); fail("audio_unavailable expected") }
            catch (expected: ApiException) { assertEquals(404, expected.statusCode); assertEquals("audio_unavailable", expected.code) }
        }
    }

    @Test fun aRewindLinkNamesTheSessionAndTheMoment() {
        val link = RewindLink.parse("ai.impo://rewind/6d3f7a9e-2b4c-4d8e-9f10-1a2b3c4d5e6f?at=2026-12-01T10%3A42%3A07.000Z")!!
        assertEquals("6d3f7a9e-2b4c-4d8e-9f10-1a2b3c4d5e6f", link.sessionId)
        assertEquals(Instant.parse("2026-12-01T10:42:07Z"), link.at)
        assertEquals(Instant.parse("2026-12-01T02:42:07Z"), RewindLink.parse("ai.impo://rewind/s1?at=2026-12-01T10%3A42%3A07%2B08%3A00")!!.at)
        assertEquals("an unencoded offset keeps its plus sign", Instant.parse("2026-12-01T02:42:07Z"), RewindLink.parse("ai.impo://rewind/s1?at=2026-12-01T10:42:07+08:00")!!.at)
        assertEquals(Instant.parse("2026-12-01T10:42:07Z"), RewindLink.parse("<AI.IMPO://Rewind/s1?x=1&at=2026-12-01T10:42:07Z>")!!.at)
        assertNull("no time opens the transcript at its start", RewindLink.parse("ai.impo://rewind/s1")!!.at)
        assertNull(RewindLink.parse("ai.impo://rewind/s1?at=yesterday")!!.at)
        for (other in listOf("ai.impo://reply", "ai.impo://rewind", "ai.impo://rewind/", "ai.impo://rewind/a/b?at=2026-12-01T10:42:07Z", "ai.impo://rewinds/s1",
            "https://impo.ai/rewind/s1", "ai.impo://rewind/s%201", "ai.impo://photos/d/1", "not a link"))
            assertNull(other, RewindLink.parse(other))
    }
}

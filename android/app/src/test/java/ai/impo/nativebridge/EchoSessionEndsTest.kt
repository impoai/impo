package ai.impo.nativebridge

import ai.impo.client.EchoSessionEndReason
import java.time.Instant
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class EchoSessionEndsTest {
    private var stored: String? = null
    private val ends = PendingSessionEnds({ stored }, { stored = it })

    @Test fun anUnsentEndIsKeptUntilTheServerAcceptsItAndNeverSentTwice() = runBlocking<Unit> {
        val endedAt = Instant.parse("2026-10-13T10:00:00Z")
        ends.record("session-a", endedAt, EchoSessionEndReason.DURATION)
        ends.record("session-b", endedAt.plusSeconds(60), EchoSessionEndReason.MANUAL)
        assertEquals(listOf("session-a", "session-b"), ends.pending.map { it.sessionId })
        val sent = mutableListOf<Triple<String, Instant, EchoSessionEndReason>>()
        ends.flush { id, at, reason -> if (id == "session-b") error("offline") else sent += Triple(id, at, reason) }
        assertEquals(listOf(Triple("session-a", endedAt, EchoSessionEndReason.DURATION)), sent)
        assertEquals(listOf("session-b"), ends.pending.map { it.sessionId })
        ends.flush { id, at, reason -> sent += Triple(id, at, reason) }
        assertEquals(2, sent.size); assertEquals(EchoSessionEndReason.MANUAL, sent[1].third)
        assertTrue(ends.pending.isEmpty()); assertNull(stored)
        ends.flush { _, _, _ -> fail("nothing left to send") }
    }

    @Test fun aRepeatedStopForTheSameSessionKeepsTheLatestReasonAndBadEntriesAreDropped() = runBlocking<Unit> {
        ends.record("session-a", Instant.parse("2026-10-13T10:00:00Z"), EchoSessionEndReason.DURATION)
        ends.record("session-a", Instant.parse("2026-10-13T10:00:01Z"), EchoSessionEndReason.MANUAL)
        assertEquals(1, ends.pending.size); assertEquals("manual", ends.pending.single().reason)
        stored = """[{"sessionId":"x","endedAt":1,"reason":"unknown"}]"""
        ends.flush { _, _, _ -> fail("an unknown reason is never sent") }
        assertTrue(ends.pending.isEmpty())
        stored = "not json"
        assertTrue(ends.pending.isEmpty())
    }

    @Test fun aRefusedEndIsDroppedAndAFailedOneStays() = runBlocking<Unit> {
        ends.record("session-a", Instant.parse("2026-10-13T10:00:00Z"), EchoSessionEndReason.MANUAL)
        ends.record("session-b", Instant.parse("2026-10-13T10:00:00Z"), EchoSessionEndReason.MANUAL)
        val refusal = IllegalArgumentException("gone")
        assertFalse(ends.flush(refused = { it === refusal }) { id, _, _ -> if (id == "session-a") throw refusal else error("offline") })
        assertEquals(listOf("session-b"), ends.pending.map { it.sessionId })
        assertTrue(ends.flush { _, _, _ -> })
        assertNull(stored)
    }

    @Test fun anEndWaitsWhileItsSessionStillHasQueuedAudio() = runBlocking<Unit> {
        ends.record("session-a", Instant.parse("2026-12-05T10:00:00Z"), EchoSessionEndReason.MANUAL)
        ends.record("session-b", Instant.parse("2026-12-05T10:00:00Z"), EchoSessionEndReason.MANUAL)
        val sent = mutableListOf<String>()
        assertTrue(ends.flush(held = { it == "session-a" }) { id, _, _ -> sent += id })
        assertEquals(listOf("session-b"), sent)
        assertEquals(listOf("session-a"), ends.pending.map { it.sessionId })
        assertTrue(ends.flush { id, _, _ -> sent += id })
        assertEquals(listOf("session-b", "session-a"), sent)
    }
}

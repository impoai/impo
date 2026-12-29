package ai.impo.nativebridge

import ai.impo.client.ApiException
import ai.impo.client.BatchReceipt
import ai.impo.client.EchoSessionEndReason
import ai.impo.client.RewindAudio
import java.io.IOException
import java.nio.file.Files
import java.time.Instant
import java.util.UUID
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.*
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class RewindRecordFirstTest {
    @get:org.junit.Rule val translations: org.junit.rules.TestRule = ai.impo.TestAppCatalog()
    private val root = Files.createTempDirectory("impo-rewind-record-first").toFile()
    private val startedAt = Instant.parse("2026-12-05T09:00:00Z")
    private val plannedEndAt = startedAt.plusSeconds(3600)
    private val endedAt = startedAt.plusSeconds(300)
    private val stream = UUID.randomUUID().toString()
    private var storedEnds: String? = null
    private val ends = PendingSessionEnds({ storedEnds }, { storedEnds = it })
    private val reports = mutableListOf<Pair<String, String?>>()
    private val changes = mutableListOf<LocalRewind>()
    private val transport = Transport()
    @After fun clean() { root.deleteRecursively() }

    private data class Start(val sessionId: String, val startedAt: Instant, val plannedEndAt: Instant, val timeZone: String)

    private class Transport : RewindTransport {
        val saveFailures = ArrayDeque<Throwable>()
        val startFailures = ArrayDeque<Throwable>()
        var startDelay = 0L
        var open = true
        var abandoned: AbandonedRewind? = null
        var upload: suspend (PendingAudio) -> BatchReceipt = { part -> part.manifest.batch.let { BatchReceipt(it.batchId, it.streamId, it.sequence, "accepted") } }
        val calls = mutableListOf<String>()
        val starts = mutableListOf<Start>()
        val uploads = mutableListOf<String>()
        val ends = mutableListOf<Triple<String, Instant, EchoSessionEndReason>>()

        override suspend fun saveAudio(value: String) {
            calls += "saveAudio:$value"
            saveFailures.removeFirstOrNull()?.let { throw it }
        }
        override suspend fun start(sessionId: String, startedAt: Instant, plannedEndAt: Instant, timeZone: String): Boolean {
            calls += "start"; starts += Start(sessionId, startedAt, plannedEndAt, timeZone)
            delay(startDelay)
            startFailures.removeFirstOrNull()?.let { throw it }
            return open
        }
        override suspend fun upload(part: PendingAudio): BatchReceipt {
            calls += "upload"; uploads += part.manifest.batch.batchId
            return upload.invoke(part)
        }
        override suspend fun end(sessionId: String, endedAt: Instant, reason: EchoSessionEndReason) {
            calls += "end"; ends += Triple(sessionId, endedAt, reason)
        }
        override suspend fun abandoned(sessionId: String) = abandoned
    }

    private fun report(code: String, cause: Throwable?, detail: String?) { reports += code to detail }

    private fun session(account: String = "alice", audio: String? = null, delivery: RewindDelivery = RewindDelivery.WAITING): RewindSession {
        val store = EchoBatchStore.open(root, account, UUID.randomUUID().toString(), FakeSpeechEncoder())
        store.saveRecord(LocalRewind(store.sessionId, startedAt.toEpochMilli(), plannedEndAt.toEpochMilli(), "Europe/Berlin", audio, delivery))
        return RewindSession(store, transport, ends, ::report, {}, { changes += it })
    }

    private fun queue(account: String = "alice") = RewindQueue(root, account, FakeSpeechEncoder(), transport, ends, ::report)

    private fun seal(session: RewindSession, at: Instant = startedAt): String {
        val journal = session.store.begin(stream, at)
        session.store.pcmFile(journal.batchId).writeBytes(ByteArray(32000))
        val batchId = checkNotNull(session.store.seal(journal))
        session.partSealed()
        return batchId
    }

    private fun refusal(status: Int, code: String) = ApiException(status, code, "Synthetic refusal")
    private fun codes() = reports.map { it.first }

    @Test fun captureStartsBeforeRegistrationAnswersAndPartsWaitForIt() = runTest {
        transport.startDelay = 10_000
        val session = session()
        val identity = checkNotNull(session.store.record())
        assertEquals(startedAt.toEpochMilli(), identity.startedAt)
        assertEquals(plannedEndAt.toEpochMilli(), identity.plannedEndAt)
        assertEquals(RewindDelivery.WAITING, identity.delivery)
        backgroundScope.launch { session.deliverWhileRecording { fail("not refused") } }
        runCurrent()
        val parts = listOf(seal(session), seal(session, startedAt.plusSeconds(2)), seal(session, startedAt.plusSeconds(4)))
        advanceTimeBy(9_999); runCurrent()
        assertEquals("parts stay on the device until the session is open", listOf("start"), transport.calls)
        assertEquals(3, session.store.pendingCount())
        assertFalse(session.record.registered)
        advanceTimeBy(1); runCurrent()
        assertEquals(listOf("start", "upload", "upload", "upload"), transport.calls)
        assertEquals("in sequence order", parts, transport.uploads)
        assertTrue(session.record.registered)
        assertEquals(RewindDelivery.REGISTERED, session.store.record()?.delivery)
        assertEquals(listOf(Start(session.sessionId, startedAt, plannedEndAt, "Europe/Berlin")), transport.starts)
        assertTrue(changes.any { it.registered })
    }

    @Test fun aFailedRegistrationIsRetriedWithTheSameValuesAfterBackoffOrWhenTheNetworkReturns() = runTest {
        transport.startFailures += IOException("offline")
        transport.startFailures += refusal(429, "rate_limited")
        val session = session()
        backgroundScope.launch { session.deliverWhileRecording { fail("not refused") } }
        runCurrent()
        seal(session)
        assertEquals(1, transport.starts.size)
        advanceTimeBy(RewindRetry.FIRST_MS - 1); runCurrent()
        assertEquals(1, transport.starts.size)
        advanceTimeBy(1); runCurrent()
        assertEquals("after the first backoff", 2, transport.starts.size)
        advanceTimeBy(RewindRetry.FIRST_MS); runCurrent()
        assertEquals("the second backoff is longer", 2, transport.starts.size)
        session.nudge(); runCurrent()
        assertEquals("the network came back", 3, transport.starts.size)
        assertEquals(1, transport.starts.toSet().size)
        assertTrue(session.record.registered)
        assertEquals(1, transport.uploads.size)
        assertEquals("one report per outage", listOf("rewind_start_failed"), codes())
    }

    @Test fun retryTimesGrowToFiveMinutesAndStartOverAfterSuccess() {
        val retry = RewindRetry()
        assertEquals(listOf(30_000L, 60_000L, 120_000L, 240_000L, 300_000L, 300_000L), (1..6).map { retry.failed() })
        retry.reset()
        assertEquals(30_000L, retry.failed())
    }

    @Test fun aChangedAudioChoiceIsSavedBeforeRegistrationWhileTheMicrophoneRecords() = runTest {
        transport.saveFailures += IOException("offline")
        val session = session(audio = RewindAudio.DELETE)
        backgroundScope.launch { session.deliverWhileRecording { fail("not refused") } }
        runCurrent()
        assertEquals("no registration before the choice is saved", listOf("saveAudio:${RewindAudio.DELETE}"), transport.calls)
        seal(session); seal(session, startedAt.plusSeconds(3))
        assertEquals("recording goes on meanwhile", 2, session.store.pendingCount())
        assertEquals(RewindAudio.DELETE, session.store.record()?.audio)
        advanceTimeBy(RewindRetry.FIRST_MS); runCurrent()
        assertEquals(listOf("saveAudio:${RewindAudio.DELETE}", "saveAudio:${RewindAudio.DELETE}", "start", "upload", "upload"), transport.calls)
        assertNull("saved once: a later retry does not save it again", session.store.record()?.audio)
        assertEquals(listOf("rewind_audio_save_failed"), codes())
    }

    @Test fun aSavedChoiceIsNotSavedAgainWhenOnlyTheRegistrationFailed() = runTest {
        transport.startFailures += IOException("offline")
        val session = session(audio = RewindAudio.KEEP)
        assertTrue(session.register() is RewindRegistration.Retry)
        assertTrue(session.register() is RewindRegistration.Registered)
        assertEquals(listOf("saveAudio:${RewindAudio.KEEP}", "start", "start"), transport.calls)
    }

    @Test fun aStopBeforeRegistrationKeepsTheAudioAndTheStopTimeThenDeliversInOrder() = runTest {
        transport.startFailures += IOException("offline")
        val session = session()
        assertTrue(session.register() is RewindRegistration.Retry)
        val parts = listOf(seal(session), seal(session, startedAt.plusSeconds(5)))
        val finish = session.finish(EchoSessionEndReason.DURATION, endedAt)
        assertEquals(RewindFinish(endSent = false, endPending = false, droppedParts = 0, kept = true), finish)
        assertEquals(listOf("start"), transport.calls)
        assertTrue(session.store.directory.exists())
        assertEquals(endedAt.toEpochMilli(), session.store.record()?.endedAt)
        assertEquals("duration", session.store.record()?.reason)
        assertTrue("the end waits for the audio", ends.pending.isEmpty())
        assertTrue(queue().deliver())
        assertEquals(listOf("start", "start", "upload", "upload", "end"), transport.calls)
        assertEquals(parts, transport.uploads)
        assertEquals(listOf(Triple(session.sessionId, endedAt, EchoSessionEndReason.DURATION)), transport.ends)
        assertEquals(1, transport.starts.toSet().size)
        assertFalse(session.store.directory.exists())
    }

    @Test fun queuedAudioSurvivesRelaunchAndBelongsToItsAccountOnly() = runTest {
        val session = session("alice")
        val parts = listOf(seal(session), seal(session, startedAt.plusSeconds(5)))
        session.finish(EchoSessionEndReason.MANUAL, endedAt)
        EchoBatchStore.purge(root)
        assertTrue("a new process keeps queued audio", session.store.directory.exists())
        val bob = queue("bob")
        assertTrue(bob.records().isEmpty())
        assertTrue(bob.deliver())
        assertFalse(bob.delete(session.sessionId))
        assertTrue("another account never sends it", transport.calls.isEmpty())
        val alice = queue("alice")
        assertEquals(listOf(session.sessionId), alice.records().map { it.sessionId })
        transport.startFailures += IOException("offline")
        assertFalse("retry later", alice.deliver())
        assertEquals(listOf("start"), transport.calls)
        assertTrue(alice.deliver())
        assertEquals(listOf("start", "start", "upload", "upload", "end"), transport.calls)
        assertEquals(parts, transport.uploads)
        assertTrue(alice.records().isEmpty())
    }

    @Test fun aRewindInterruptedByProcessDeathIsRecoveredWithItsReadableAudioAndDelivered() = runTest {
        val session = session(delivery = RewindDelivery.REGISTERED)
        val sealed = seal(session)
        val open = session.store.begin(stream, startedAt.plusSeconds(10))
        session.store.pcmFile(open.batchId).writeBytes(ByteArray(16_001))
        session.alive(startedAt.plusSeconds(5))
        session.store.detach()
        val queue = queue()
        assertEquals(1, queue.recover())
        val record = queue.records().single()
        assertEquals("the end of the last audio", startedAt.plusMillis(10_500).toEpochMilli(), record.endedAt)
        assertEquals("manual", record.reason)
        assertTrue("rewind_process_died" in codes())
        assertEquals("found once", 0, queue.recover())
        assertTrue(queue.deliver())
        assertEquals("registered before the process died: no second registration", listOf("upload", "upload", "end"), transport.calls)
        assertEquals(listOf(sealed, open.batchId), transport.uploads)
        assertEquals(startedAt.plusMillis(10_500), transport.ends.single().second)
    }

    @Test fun anInterruptedRewindWithoutAudioEndsAtItsLastSignOfLife() {
        val record = LocalRewind("s", startedAt.toEpochMilli(), plannedEndAt.toEpochMilli(), "UTC", aliveAt = startedAt.plusSeconds(90).toEpochMilli())
        assertEquals(startedAt.plusSeconds(90), record.interruptedEnd(null))
        assertEquals(startedAt.plusSeconds(120), record.interruptedEnd(startedAt.plusSeconds(120)))
        assertEquals("never after the planned end", plannedEndAt, record.interruptedEnd(plannedEndAt.plusSeconds(60)))
        assertEquals(startedAt, record.copy(aliveAt = 0).interruptedEnd(null))
    }

    @Test fun aConsentOrPlanRefusalStopsCaptureAndKeepsTheAudioPrivateOnTheDevice() = runTest {
        for ((failure, expected) in listOf(refusal(403, "ai_consent_required") to RewindRefusal.CONSENT,
            refusal(402, "subscription_required") to RewindRefusal.PLAN)) {
            transport.calls.clear()
            transport.startFailures += failure
            val session = session()
            val parts = listOf(seal(session))
            val refused = mutableListOf<RewindRefusal>()
            session.deliverWhileRecording { refused += it }
            assertEquals(listOf(expected), refused)
            assertEquals(expected.message, rewindStopMessage(expected.stop, null, 0))
            assertEquals(RewindDelivery.UNAVAILABLE, session.store.record()?.delivery)
            assertEquals(expected, session.store.record()?.refusal)
            val finish = session.finish(expected.stop.reason, endedAt)
            assertTrue(finish.kept)
            assertEquals(parts, session.store.pendingBatchIds())
            assertTrue(queue().deliver())
            assertEquals("never uploaded, never retried", listOf("start"), transport.calls)
            assertTrue(transport.ends.isEmpty())
        }
    }

    @Test fun aRegistrationThatAnswersWithAClosedSessionKeepsTheAudio() = runTest {
        transport.open = false
        val session = session()
        seal(session)
        val refused = mutableListOf<RewindRefusal>()
        session.deliverWhileRecording { refused += it }
        assertEquals(listOf(RewindRefusal.UNSYNCED), refused)
        assertEquals(RewindCopy.UNSYNCED, RewindRefusal.UNSYNCED.message)
        session.finish(EchoSessionEndReason.MANUAL, endedAt)
        assertEquals(1, session.store.pendingCount())
        assertTrue(transport.uploads.isEmpty())
    }

    @Test fun aSessionTheServerClosedMeanwhileKeepsItsQueuedAudio() = runTest {
        val session = session()
        seal(session); seal(session, startedAt.plusSeconds(5))
        session.finish(EchoSessionEndReason.MANUAL, endedAt)
        transport.upload = { throw refusal(410, "batch_deleted") }
        val queue = queue()
        assertTrue("nothing left to retry", queue.deliver())
        assertEquals(listOf("start", "upload"), transport.calls)
        assertTrue(queue.records().single().unavailable)
        assertEquals("nothing deleted", 2, session.store.pendingCount())
        assertTrue(transport.ends.isEmpty())
        assertTrue(queue.deliver())
        assertEquals(listOf("start", "upload"), transport.calls)
    }

    @Test fun audioTheServerClosedARewindWithoutBecomesARewindOfItsOwnOnce() = runTest {
        val session = session(delivery = RewindDelivery.REGISTERED)
        seal(session); seal(session, startedAt.plusSeconds(5))
        val now = plannedEndAt.plusSeconds(3600)
        val rest = checkNotNull(session.store.splitUnsent(RewindAudio.DELETE, now))
        assertFalse(session.store.directory.exists())
        assertTrue(rest.sessionId != session.sessionId); assertTrue(rest.recovered)
        assertEquals(startedAt.toEpochMilli(), rest.startedAt)
        assertEquals(rest.plannedEndAt, rest.endedAt)
        assertTrue(queue().deliver())
        assertEquals(listOf("saveAudio:${RewindAudio.DELETE}", "start", "upload", "upload", "end"), transport.calls)
        assertEquals(listOf(rest.sessionId), transport.starts.map { it.sessionId })

        val again = session(delivery = RewindDelivery.REGISTERED)
        seal(again)
        val late = plannedEndAt.plus(java.time.Duration.ofDays(8))
        assertNull("the server takes no registration after seven days", again.store.splitUnsent(null, late))
        assertTrue(again.store.directory.exists())
        val moved = checkNotNull(again.store.splitUnsent(null, now))
        val store = EchoBatchStore.open(root, "alice", moved.sessionId, FakeSpeechEncoder())
        assertNull("only once on its own", store.splitUnsent(null, now))
        assertEquals(1, store.pendingCount())
    }

    @Test fun onlyAudioThatCanNoLongerSyncCanBeDeletedFromTheDevice() = runTest {
        transport.startFailures += refusal(403, "ai_consent_required")
        val refused = session()
        seal(refused)
        refused.deliverWhileRecording { }
        refused.finish(EchoSessionEndReason.MANUAL, endedAt)
        val waiting = session()
        seal(waiting)
        waiting.finish(EchoSessionEndReason.MANUAL, endedAt)
        val queue = queue()
        assertFalse("audio that can still sync stays", queue.delete(waiting.sessionId))
        assertTrue(waiting.store.directory.exists())
        assertTrue(queue.delete(refused.sessionId))
        assertFalse(refused.store.directory.exists())
        assertEquals(listOf(waiting.sessionId), queue.records().map { it.sessionId })
        assertFalse(queue.delete(refused.sessionId))
    }

    @Test fun aRunningRewindIsNeitherRecoveredNorDeliveredByTheQueue() = runTest {
        val running = session()
        seal(running)
        val queue = queue()
        assertEquals(0, queue.recover())
        assertTrue(queue.deliver())
        assertTrue(transport.calls.isEmpty())
        assertNull(running.store.record()?.endedAt)
    }

    @Test fun purgeKeepsSessionsWithARecordAndRemovesTheRest() {
        val kept = session()
        seal(kept)
        kept.store.detach()
        val account = kept.store.directory.parentFile
        val stray = java.io.File(account, UUID.randomUUID().toString()).apply { mkdirs(); java.io.File(this, "${UUID.randomUUID()}.batch.json").writeText("{}") }
        assertEquals(1, EchoBatchStore.purge(root))
        assertTrue(kept.store.directory.exists())
        assertFalse(stray.exists())
    }

    @Test fun refusalsAreReadFromTheServerAnswer() {
        assertEquals(RewindRefusal.PLAN, rewindRefusal(refusal(402, "subscription_required")))
        assertEquals(RewindRefusal.CONSENT, rewindRefusal(refusal(403, "ai_consent_required")))
        assertEquals(RewindRefusal.UNSYNCED, rewindRefusal(refusal(403, "forbidden")))
        assertEquals(RewindRefusal.UNSYNCED, rewindRefusal(refusal(409, "session_conflict")))
        assertNull(rewindRefusal(refusal(429, "rate_limited")))
        assertNull(rewindRefusal(refusal(503, "unavailable")))
        assertNull(rewindRefusal(IOException("offline")))
        assertTrue(rewindClosed(refusal(410, "batch_deleted")))
        assertFalse(rewindClosed(refusal(409, "session_unknown")))
    }
}

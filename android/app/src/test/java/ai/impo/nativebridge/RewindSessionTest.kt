package ai.impo.nativebridge

import ai.impo.client.ApiException
import ai.impo.client.BatchReceipt
import ai.impo.client.EchoSessionEndReason
import java.io.IOException
import java.nio.file.Files
import java.time.Instant
import java.util.UUID
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.*
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class RewindSessionTest {
    @get:org.junit.Rule val translations: org.junit.rules.TestRule = ai.impo.TestAppCatalog()
    private val root = Files.createTempDirectory("impo-rewind-session").toFile()
    private val startedAt = Instant.parse("2026-11-30T10:00:00Z")
    private val plannedEndAt = startedAt.plusSeconds(3600)
    private val endedAt = startedAt.plusSeconds(600)
    private var storedEnds: String? = null
    private val ends = PendingSessionEnds({ storedEnds }, { storedEnds = it })
    private val reports = mutableListOf<Pair<String, String?>>()
    private val failing = mutableListOf<Boolean>()
    private val transport = FakeTransport()
    @After fun clean() { root.deleteRecursively() }

    private class FakeTransport : RewindTransport {
        var startFailure: Throwable? = null
        var startDelay = 0L
        var upload: suspend (PendingAudio) -> BatchReceipt = { accepted(it) }
        var endFailure: Throwable? = null
        var endDelay = 0L
        val starts = mutableListOf<String>()
        val uploads = mutableListOf<String>()
        val ends = mutableListOf<Triple<String, Instant, EchoSessionEndReason>>()
        val calls = mutableListOf<String>()

        override suspend fun saveAudio(value: String) { calls += "saveAudio" }
        override suspend fun start(sessionId: String, startedAt: Instant, plannedEndAt: Instant, timeZone: String): Boolean {
            calls += "start"; starts += sessionId
            delay(startDelay)
            startFailure?.let { throw it }
            return true
        }
        override suspend fun upload(part: PendingAudio): BatchReceipt {
            calls += "upload"; uploads += part.manifest.batch.batchId
            return upload.invoke(part)
        }
        override suspend fun end(sessionId: String, endedAt: Instant, reason: EchoSessionEndReason) {
            calls += "end"; ends += Triple(sessionId, endedAt, reason)
            delay(endDelay)
            endFailure?.let { throw it }
        }
        companion object {
            fun accepted(part: PendingAudio) = part.manifest.batch.let { BatchReceipt(it.batchId, it.streamId, it.sequence, "accepted") }
        }
    }

    private fun session(): RewindSession {
        val store = EchoBatchStore.open(root, "alice", UUID.randomUUID().toString(), FakeSpeechEncoder())
        store.saveRecord(LocalRewind(store.sessionId, startedAt.toEpochMilli(), plannedEndAt.toEpochMilli(), "UTC", delivery = RewindDelivery.REGISTERED))
        return RewindSession(store, transport, ends, { code, _, detail -> reports += code to detail }, { failing += it })
    }

    private fun seal(session: RewindSession): String {
        val journal = session.store.begin(UUID.randomUUID().toString(), startedAt)
        session.store.pcmFile(journal.batchId).writeBytes(ByteArray(32000))
        val batchId = checkNotNull(session.store.seal(journal))
        session.partSealed()
        return batchId
    }

    private fun refusal(status: Int, code: String) = ApiException(status, code, "Synthetic refusal")
    private fun thrown(answer: Throwable) = answer.cause?.takeIf { it.javaClass == answer.javaClass && it.message == answer.message } ?: answer
    private fun codes() = reports.map { it.first }

    @Test fun theMessagesAreTheAgreedCopy() {
        assertEquals("Impo Free records up to 1 hour. Choose 1 hour, or upgrade to Impo Pro for longer Rewinds.", RewindCopy.PLAN)
        assertEquals("Allow AI processing in Impo to use Rewind.", RewindCopy.CONSENT)
        assertEquals("Audio queued to sync.", RewindCopy.QUEUED)
        assertEquals("30 seconds of audio didn't reach Impo and weren't saved.", rewindUnsaved(1, 30_000))
        assertEquals("About 2 minutes of audio didn't reach Impo and weren't saved.", rewindUnsaved(4, 118_000))
        assertEquals("This Rewind couldn’t sync. Audio is still on this device.", RewindCopy.UNSYNCED)
        assertEquals("Some audio didn't reach Impo before you stopped and wasn't saved.", RewindCopy.DROPPED)
    }

    @Test fun aRegisteredSessionNeedsNoSecondRegistration() = runTest {
        val session = session()
        assertEquals(RewindRegistration.Registered, session.register())
        assertTrue(transport.calls.isEmpty())
        seal(session)
        assertEquals(1, session.sealedParts)
    }

    @Test fun eachSealedPartUploadsRightAwayWhileRecording() = runTest {
        val session = session()
        backgroundScope.launch { session.uploadWhileRecording() }
        runCurrent()
        val first = seal(session); runCurrent()
        assertEquals(listOf(first), transport.uploads); assertEquals(0, session.store.pendingCount())
        val second = seal(session); runCurrent()
        assertEquals(listOf(first, second), transport.uploads)
        assertEquals(2, session.uploadedParts); assertEquals(0L, currentTime)
        assertTrue(failing.isEmpty()); assertTrue(reports.isEmpty())
    }

    @Test fun aFailingConnectionIsShownOncePerOutageAndClearsWhenAPartGetsThrough() = runTest {
        val session = session()
        var online = false
        transport.upload = { if (online) FakeTransport.accepted(it) else throw IOException("offline") }
        backgroundScope.launch { session.uploadWhileRecording() }
        seal(session); runCurrent()
        assertEquals(listOf(true), failing)
        seal(session); runCurrent()
        advanceTimeBy(RewindSession.RETRY_MS * 2); runCurrent()
        assertEquals(listOf(true), failing)
        assertEquals(listOf("rewind_upload_failed"), codes())
        assertEquals(2, session.store.pendingCount())
        online = true
        advanceTimeBy(RewindSession.RETRY_MS); runCurrent()
        assertEquals(listOf(true, false), failing)
        assertEquals(0, session.store.pendingCount()); assertEquals(2, session.uploadedParts)
        online = false
        seal(session); runCurrent()
        assertEquals(listOf(true, false, true), failing)
        assertEquals(listOf("rewind_upload_failed", "rewind_upload_failed"), codes())
    }

    @Test fun aPartRefusedAfterEndIsDroppedAndNeverSentAgain() = runTest {
        val session = session()
        var refused: String? = null
        transport.upload = { part -> if (part.manifest.batch.batchId == refused) throw refusal(410, "batch_deleted") else FakeTransport.accepted(part) }
        backgroundScope.launch { session.uploadWhileRecording() }
        runCurrent()
        val first = session.store.begin(UUID.randomUUID().toString(), startedAt)
        refused = first.batchId
        session.store.pcmFile(first.batchId).writeBytes(ByteArray(32000)); session.store.seal(first); session.partSealed()
        runCurrent()
        val second = seal(session); runCurrent()
        advanceTimeBy(RewindSession.RETRY_MS * 4); runCurrent()
        assertEquals(listOf(first.batchId, second), transport.uploads)
        assertEquals(0, session.store.pendingCount())
        assertTrue(session.store.directory.listFiles().orEmpty().none { it.name.startsWith(first.batchId) })
        assertEquals(listOf("rewind_part_refused" to "status=410 code=batch_deleted"), reports)
        assertTrue(failing.isEmpty())
        val finish = session.finish(EchoSessionEndReason.MANUAL, endedAt)
        assertEquals(1, finish.droppedParts)
        assertEquals(RewindCopy.DROPPED, rewindStopMessage(RewindStop.USER, "1 hour", finish.droppedParts))
    }

    @Test fun stopUploadsWhatIsLeftThenSendsEndThenDeletesTheAudio() = runTest {
        val session = session()
        val parts = listOf(seal(session), seal(session))
        val finish = session.finish(EchoSessionEndReason.MANUAL, endedAt)
        assertEquals(listOf("upload", "upload", "end"), transport.calls)
        assertEquals(parts.toSet(), transport.uploads.toSet())
        assertEquals(listOf(Triple(session.sessionId, endedAt, EchoSessionEndReason.MANUAL)), transport.ends)
        assertEquals(RewindFinish(endSent = true, endPending = false, droppedParts = 0), finish)
        assertFalse(session.store.directory.exists())
        assertTrue(ends.pending.isEmpty()); assertTrue(reports.isEmpty())
        assertNull(rewindStopMessage(RewindStop.USER, "1 hour", finish.droppedParts))
    }

    @Test fun stopKeepsTheAudioWhenUploadsNeverAnswerWithinTheBound() = runTest {
        val session = session()
        val parts = listOf(seal(session), seal(session))
        transport.upload = { awaitCancellation() }
        val finish = session.finish(EchoSessionEndReason.DURATION, endedAt)
        assertEquals(RewindSession.DRAIN_MS, currentTime)
        assertTrue(RewindSession.DRAIN_MS <= 20_000)
        assertEquals(RewindFinish(endSent = false, endPending = false, droppedParts = 0, kept = true), finish)
        assertTrue("the end waits for the last part", transport.ends.isEmpty()); assertTrue(ends.pending.isEmpty())
        assertEquals(parts.toSet(), session.store.pendingBatchIds().toSet())
        assertEquals(endedAt.toEpochMilli(), session.store.record()?.endedAt)
        assertEquals("duration", session.store.record()?.reason)
        assertEquals("rewind_parts_kept" to "parts=2 sealed=2 uploaded=0", reports.last())
    }

    @Test fun stopTriesEachPartOnceAndKeepsWhatFailed() = runTest {
        val session = session()
        val parts = listOf(seal(session), seal(session), seal(session))
        transport.upload = { throw IOException("offline") }
        val finish = session.finish(EchoSessionEndReason.MANUAL, endedAt)
        assertEquals(0L, currentTime)
        assertEquals(3, transport.uploads.size); assertEquals(parts.toSet(), transport.uploads.toSet())
        assertTrue(finish.kept); assertEquals(0, finish.droppedParts); assertTrue(transport.ends.isEmpty())
        assertEquals(3, session.store.pendingCount())
        assertEquals(listOf("rewind_upload_failed", "rewind_parts_kept"), codes())
        assertTrue("The recording is over, so nothing is shown as failing", failing.none { it })
    }

    @Test fun anEndThatFailsIsKeptWithoutAudioAndSentLater() = runTest {
        val session = session()
        seal(session)
        transport.endFailure = IOException("offline")
        val finish = session.finish(EchoSessionEndReason.MANUAL, endedAt)
        assertEquals(RewindFinish(endSent = false, endPending = true, droppedParts = 0), finish)
        assertFalse(session.store.directory.exists())
        assertEquals(listOf(PendingSessionEnd(session.sessionId, endedAt.toEpochMilli(), "manual")), ends.pending)
        assertTrue("rewind_end_failed" in codes())
        val later = mutableListOf<Triple<String, Instant, EchoSessionEndReason>>()
        assertTrue(ends.flush { id, at, reason -> later += Triple(id, at, reason) })
        assertEquals(listOf(Triple(session.sessionId, endedAt, EchoSessionEndReason.MANUAL)), later)
        assertNull(storedEnds)
    }

    @Test fun anEndWithNoAnswerStopsWaitingAtItsBound() = runTest {
        val session = session()
        seal(session)
        transport.endDelay = 120_000
        val finish = session.finish(EchoSessionEndReason.MANUAL, endedAt)
        assertEquals(RewindSession.END_TIMEOUT_MS, currentTime)
        assertTrue(finish.endPending); assertFalse(finish.endSent)
        assertEquals(1, ends.pending.size)
        assertFalse(session.store.directory.exists())
    }

    @Test fun anEndTheServerRefusesIsNotKept() = runTest {
        val session = session()
        transport.endFailure = refusal(404, "not_found")
        val finish = session.finish(EchoSessionEndReason.MANUAL, endedAt)
        assertEquals(RewindFinish(endSent = false, endPending = false, droppedParts = 0), finish)
        assertTrue(ends.pending.isEmpty())
        assertEquals(listOf("rewind_end_refused" to "status=404 code=not_found"), reports)
    }

    @Test fun theEndIsOnRecordBeforeAnyNetworkCallOfTheStop() = runTest {
        val session = session()
        seal(session)
        var recordedWhenUploading: List<PendingSessionEnd>? = null
        transport.upload = { recordedWhenUploading = ends.pending; FakeTransport.accepted(it) }
        session.finish(EchoSessionEndReason.MANUAL, endedAt)
        assertEquals(listOf(session.sessionId), recordedWhenUploading?.map { it.sessionId })
        assertTrue(ends.pending.isEmpty())
    }

    @Test fun nothingCanBeAddedOrEndedAgainAfterTheEnd() = runTest {
        val session = session()
        session.finish(EchoSessionEndReason.MANUAL, endedAt)
        assertThrows(IllegalStateException::class.java) { session.store.begin(UUID.randomUUID().toString(), startedAt) }
        var second: Throwable? = null
        try { session.finish(EchoSessionEndReason.MANUAL, endedAt) } catch (failure: IllegalStateException) { second = failure }
        assertNotNull(second)
        assertEquals(1, transport.ends.size)
    }

    @Test fun aDiscardedSessionSendsNothingAndKeepsNoAudio() = runTest {
        val session = session()
        seal(session)
        session.discard()
        assertFalse(session.store.directory.exists())
        assertTrue(transport.calls.isEmpty()); assertTrue(ends.pending.isEmpty())
    }

    @Test fun everyStopHasAReasonTheServerAcceptsAndASentenceWhenItWasNotTheUser() {
        val refusals = RewindRefusal.entries.map { it.stop }
        for (stop in RewindStop.entries) {
            assertTrue(stop.reason in setOf(EchoSessionEndReason.MANUAL, EchoSessionEndReason.DURATION))
            if (stop == RewindStop.USER || stop == RewindStop.LENGTH) { assertNull(stop.code); continue }
            assertTrue(stop.name, checkNotNull(stop.code).startsWith("rewind_"))
            if (stop in refusals) assertEquals(RewindRefusal.entries.first { it.stop == stop }.message, rewindStopMessage(stop, "1 hour", 0))
            else assertTrue(stop.name, checkNotNull(rewindStopMessage(stop, "1 hour", 0)).startsWith("Rewind stopped"))
        }
        assertEquals(RewindStop.entries.size - 2, RewindStop.entries.mapNotNull { it.code }.toSet().size)
        assertEquals(EchoSessionEndReason.DURATION, RewindStop.LENGTH.reason)
        assertEquals("Rewind stopped after 2 hours.", rewindStopMessage(RewindStop.LENGTH, "2 hours", 0))
        assertEquals("${RewindStop.MICROPHONE.message} ${RewindCopy.DROPPED}", rewindStopMessage(RewindStop.MICROPHONE, null, 1))
        val failure = CaptureFailure(RewindStop.VAD, IllegalStateException("private"), "stage=load")
        assertEquals("rewind_capture_vad", failure.message); assertEquals("stage=load", failure.detail)
    }

    @Test fun theRecordingStateSaysWhenAudioWaitsToSync() {
        val recording = EchoRecordingState(status = "recording", message = "Microphone temporarily unavailable.", uploadFailing = true)
        assertEquals(RewindCopy.QUEUED, recording.notice)
        assertEquals(RewindCopy.QUEUED, recording.copy(status = "paused").notice)
        assertEquals(RewindCopy.QUEUED, recording.copy(uploadFailing = false, offline = true).notice)
        assertEquals(RewindCopy.QUEUED, recording.copy(queued = true).notice)
        assertEquals("Microphone temporarily unavailable.", recording.copy(uploadFailing = false).notice)
        assertEquals(RewindCopy.QUEUED, recording.copy(uploadFailing = false, queued = true).notice)
        assertNull(EchoRecordingState(status = "stopping", queued = true).syncStatus)
        assertEquals(RewindCopy.DROPPED, EchoRecordingState(message = RewindCopy.DROPPED, uploadFailing = true).notice)
        assertTrue(EchoRecordingState(status = "starting").isStarting); assertFalse(EchoRecordingState(status = "starting").isActive)
        assertTrue(EchoRecordingState(status = "stopping").isStopping); assertFalse(EchoRecordingState(status = "stopping").isActive)
    }
}

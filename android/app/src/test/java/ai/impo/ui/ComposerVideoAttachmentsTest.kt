package ai.impo.ui

import ai.impo.client.AttachmentVideo
import ai.impo.client.UploadedAttachment
import ai.impo.client.isVideo
import ai.impo.data.FileDraft
import ai.impo.data.PreparedSource
import ai.impo.data.VideoUnusable
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test
import java.io.File

@OptIn(ExperimentalCoroutinesApi::class)
class ComposerVideoAttachmentsTest {
    private val description = AttachmentVideo(20_000, 1280, 720)
    private fun TestScope.store() = ComposerAttachments(StandardTestDispatcher(testScheduler), "alice")
    private fun prepared(id: String) = FileDraft(id, "Video-$id.mp4", "video/mp4", ByteArray(0),
        prepared = PreparedSource(File("$id.mp4"), 2048, description, null))
    private fun uploaded(draft: FileDraft) = UploadedAttachment(draft.id, draft.name, draft.type, 2048, "ready", video = draft.prepared?.video)

    @Test fun aVideoBlocksSendWhileItIsPreparedThenUploadsWithItsDescription() = runTest {
        val store = store()
        val ready = CompletableDeferred<Unit>()
        val work = VideoWork(prepare = { report -> report(.5f); ready.await(); prepared("a") }, upload = { uploaded(it) })
        assertTrue(store.addVideo(PreparingVideo("a", "Video-a.mp4"), work))
        runCurrent()
        assertEquals(.5f, store.videos.single().progress)
        assertEquals(1, store.count)
        assertTrue(store.sendBlocked)
        assertEquals(listOf("a"), store.order.toList())
        ready.complete(Unit)
        advanceUntilIdle()
        assertTrue(store.videos.isEmpty())
        assertFalse(store.sendBlocked)
        assertEquals(description, store.files.single().video)
        assertTrue(store.files.single().deliveredFile.isVideo)
    }

    @Test fun aCapturedVideoUploadGoesToTheOutboxAsAVideo() = runTest {
        val store = store()
        store.addVideo(PreparingVideo("a", "Video-a.mp4"), VideoWork(prepare = { prepared("a") }, upload = { awaitCancellation() }))
        advanceUntilIdle()
        val snapshot = store.snapshot()
        assertEquals(listOf("a"), snapshot.ids)
        assertEquals(description, snapshot.uploads.single().attachment.video)
        assertEquals(2048, snapshot.uploads.single().attachment.sizeBytes)
        assertTrue(snapshot.files.single().isVideo)
        store.clear()
    }

    @Test fun removingAVideoWhilePreparingCancelsItAndDiscardsTheRecording() = runTest {
        val store = store()
        var discarded = 0
        var cancelled = false
        val work = VideoWork(prepare = { try { awaitCancellation() } finally { cancelled = true } }, upload = { uploaded(it) }, discard = { discarded++ })
        store.addVideo(PreparingVideo("a", "Video-a.mp4"), work)
        runCurrent()
        store.remove("a")
        advanceUntilIdle()
        assertTrue(cancelled)
        assertEquals(1, discarded)
        assertEquals(0, store.count)
        assertTrue(store.order.isEmpty())
        assertFalse(store.blocked)
    }

    @Test fun aFailedPreparationSaysWhyAndRetryPreparesAgain() = runTest {
        val store = store()
        var attempts = 0
        val work = VideoWork(prepare = { if (attempts++ == 0) throw VideoUnusable("Couldn't use that video.") else prepared("a") },
            upload = { uploaded(it) })
        store.addVideo(PreparingVideo("a", "Video-a.mp4"), work)
        advanceUntilIdle()
        assertTrue(store.videos.single().failed)
        assertEquals("Couldn't use that video.", store.videos.single().problem)
        assertNull(store.notice)
        assertTrue(store.sendBlocked)
        store.retry("a") { error("the photo uploader must not upload a video") }
        advanceUntilIdle()
        assertEquals(2, attempts)
        assertEquals(listOf("a"), store.files.map { it.id })
    }

    @Test fun aFailedVideoUploadRetriesWithTheVideoUploader() = runTest {
        val store = store()
        var uploads = 0
        val work = VideoWork(prepare = { prepared("a") }, upload = { if (uploads++ == 0) error("offline") else uploaded(it) })
        store.addVideo(PreparingVideo("a", "Video-a.mp4"), work)
        advanceUntilIdle()
        assertTrue(store.drafts.single().failed)
        store.retry("a") { error("the photo uploader must not upload a video") }
        advanceUntilIdle()
        assertEquals(2, uploads)
        assertEquals(listOf("a"), store.files.map { it.id })
    }

    @Test fun aPreparingVideoCountsTowardTheLimit() = runTest {
        val store = store()
        val never: suspend (FileDraft) -> UploadedAttachment = { awaitCancellation() }
        repeat(ComposerAttachmentLimit - 1) { assertTrue(store.add(FileDraft("$it", "$it.jpg", "image/jpeg", byteArrayOf(1)), never)) }
        assertTrue(store.addVideo(PreparingVideo("v", "Video-v.mp4"), VideoWork(prepare = { awaitCancellation() }, upload = never)))
        assertFalse(store.add(FileDraft("ninth", "ninth.jpg", "image/jpeg", byteArrayOf(1)), never))
        assertEquals(AttachmentLimitNotice, store.notice)
        store.clear()
    }
}

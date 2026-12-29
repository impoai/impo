package ai.impo.ui

import ai.impo.data.FileDraft

import ai.impo.TestAppCatalog
import ai.impo.client.UploadedAttachment
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestRule

@OptIn(ExperimentalCoroutinesApi::class)
class ComposerAttachmentsTest {
    @get:Rule val translations: TestRule = TestAppCatalog()

    private fun draft(id: String) = FileDraft(id, "$id.jpg", "image/jpeg", byteArrayOf(1, 2, 3))
    private fun uploaded(draft: FileDraft) = UploadedAttachment(draft.id, draft.name, draft.type, draft.bytes.size.toLong(), "ready")
    private fun TestScope.store(owner: String = "alice") = ComposerAttachments(StandardTestDispatcher(testScheduler), owner)
    private fun TestScope.stores() = ComposerAttachmentStores(StandardTestDispatcher(testScheduler))

    @Test fun aLateCaptureConsumesOnlyItsSnapshotAfterRecreationAndKeepsTheLaterUploadAndNotice() = runTest {
        val stores = stores()
        val key = "task" to ("alice" to "task-1")
        val first = stores.get(key, "alice"); stores.hold(first)
        first.add(draft("original"), { uploaded(it) })
        runCurrent()
        first.notice = "Original share notice"
        val captured = first.files; val capturedNotice = first.notice
        stores.release(key, first, keep = true)
        val recreated = stores.get(key, "alice"); stores.hold(recreated)
        val finishLater = CompletableDeferred<Unit>()
        recreated.add(draft("later"), { finishLater.await(); uploaded(it) })
        recreated.notice = "Later share notice"
        runCurrent()
        first.sent(captured, capturedNotice, 7)
        assertTrue(recreated.files.isEmpty())
        assertEquals(listOf("later"), recreated.drafts.map { it.id })
        assertEquals(listOf("later"), recreated.order.toList())
        assertEquals("Later share notice", recreated.notice)
        assertEquals(7, recreated.consumedDraftRevision)
        finishLater.complete(Unit); runCurrent()
        first.sent(captured, capturedNotice, 7)
        assertEquals(listOf("later"), recreated.files.map { it.id })
        assertEquals("Later share notice", recreated.notice)
    }

    @Test fun aRecordingTakesOnlyTheFilesOfItsPressThatAreStillThere() = runTest {
        val store = store()
        listOf("photo", "removed").forEach { store.add(draft(it), { file -> uploaded(file) }) }
        runCurrent()
        val pressed = store.snapshot()
        store.sentIds(listOf("removed"), null, null)
        store.add(draft("later"), { uploaded(it) })
        runCurrent()
        val taken = pressed.only(store.order)
        assertEquals(listOf("photo"), taken.ids)
        assertEquals(listOf("photo.jpg"), taken.files.map { it.name })
        store.sentIds(taken.ids, store.notice, null)
        assertEquals("a file added during the hold stays", listOf("later"), store.files.map { it.id })
        assertEquals(listOf("later"), store.order.toList())
    }

    @Test fun uploadsFinishingInTheSameFrameKeepEveryFile() = runTest {
        val store = store()
        val finish = CompletableDeferred<Unit>()
        val upload: suspend (FileDraft) -> UploadedAttachment = { finish.await(); uploaded(it) }
        listOf("a", "b", "c", "d").forEach { assertTrue(store.add(draft(it), upload)) }
        runCurrent()
        assertTrue(store.blocked)
        finish.complete(Unit)
        runCurrent()
        assertEquals(setOf("a", "b", "c", "d"), store.files.map { it.id }.toSet())
        assertTrue(store.drafts.isEmpty())
        assertFalse(store.blocked)
    }

    @Test fun theRowKeepsTheOrderFilesWereAddedWhenUploadsFinishOutOfOrder() = runTest {
        val store = store()
        val gates = listOf("a", "b", "c").associateWith { CompletableDeferred<Unit>() }
        gates.keys.forEach { id -> store.add(draft(id), { gates.getValue(id).await(); uploaded(it) }) }
        runCurrent()
        listOf("c", "a", "b").forEach { gates.getValue(it).complete(Unit); runCurrent() }
        assertEquals(listOf("c", "a", "b"), store.files.map { it.id })
        assertEquals(listOf("a", "b", "c"), composerOrder(store.files, store.order.toList()) { it.id }.map { it.id })
    }

    @Test fun aShareNoticeStaysWhenItsUploadsFinish() = runTest {
        val store = store()
        store.add(draft("a"), { uploaded(it) })
        store.add(draft("b"), { uploaded(it) })
        store.notice = "One file was too large to share."
        advanceUntilIdle()
        assertEquals(listOf("a", "b"), store.files.map { it.id })
        assertEquals("One file was too large to share.", store.notice)
    }

    @Test fun aFailedUploadBlocksSendUntilItsRetryFinishes() = runTest {
        val store = store()
        var attempts = 0
        val upload: suspend (FileDraft) -> UploadedAttachment = { if (attempts++ == 0) error("offline") else uploaded(it) }
        store.add(draft("a"), upload)
        advanceUntilIdle()
        assertTrue(store.drafts.single().failed)
        assertEquals(UploadFailedNotice, store.notice)
        assertTrue(store.blocked)
        store.retry("a", upload)
        advanceUntilIdle()
        assertEquals(listOf("a"), store.files.map { it.id })
        assertNull(store.notice)
        assertFalse(store.blocked)
    }

    @Test fun removingAnUploadDropsItsResultAndThumbnailState() = runTest {
        val store = store()
        val finish = CompletableDeferred<Unit>()
        store.add(draft("a"), { finish.await(); uploaded(it) }, { null })
        runCurrent()
        assertEquals(true, store.undecodable["a"])
        store.remove("a")
        finish.complete(Unit)
        advanceUntilIdle()
        assertEquals(0, store.count)
        assertTrue(store.order.isEmpty())
        assertTrue(store.undecodable.isEmpty())
    }

    @Test fun theNinthFileIsRefusedWithTheLimitNotice() = runTest {
        val store = store()
        val never: suspend (FileDraft) -> UploadedAttachment = { awaitCancellation() }
        repeat(ComposerAttachmentLimit) { assertTrue(store.add(draft("$it"), never)) }
        assertFalse(store.add(draft("ninth"), never))
        assertEquals(AttachmentLimitNotice, store.notice)
        assertEquals(ComposerAttachmentLimit, store.count)
        store.clear()
    }

    @Test fun aRecreatedComposerGetsItsAttachmentsAndUploadsBack() = runTest {
        val stores = stores()
        val key = "task" to ("alice" to "task-1")
        val first = stores.get(key, "alice")
        stores.hold(first)
        val finish = CompletableDeferred<Unit>()
        first.add(draft("a"), { uploaded(it) })
        first.add(draft("b"), { finish.await(); uploaded(it) })
        first.notice = "One file was too large to share."
        runCurrent()
        stores.release(key, first, keep = true)
        val recreated = stores.get("task" to ("alice" to "task-1"), "alice")
        stores.hold(recreated)
        assertSame(first, recreated)
        assertEquals(listOf("a"), recreated.files.map { it.id })
        assertEquals(listOf("b"), recreated.drafts.map { it.id })
        finish.complete(Unit)
        advanceUntilIdle()
        assertEquals(listOf("a", "b"), recreated.files.map { it.id })
        assertEquals("One file was too large to share.", recreated.notice)
    }

    @Test fun leavingTheComposerCancelsItsUploads() = runTest {
        val stores = stores()
        val key = "newTask" to ("alice" to "newTask")
        val first = stores.get(key, "alice")
        stores.hold(first)
        val finish = CompletableDeferred<Unit>()
        first.add(draft("a"), { finish.await(); uploaded(it) })
        runCurrent()
        stores.release(key, first, keep = false)
        finish.complete(Unit)
        advanceUntilIdle()
        assertEquals(0, first.count)
        val next = stores.get(key, "alice")
        assertNotSame(first, next)
        assertEquals(0, next.count)
    }

    @Test fun aComposerThatLeavesWhileTheSameConversationShowsAgainKeepsTheStore() = runTest {
        val stores = stores()
        val key = "task" to ("alice" to "task-1")
        val leaving = stores.get(key, "alice")
        stores.hold(leaving)
        val finish = CompletableDeferred<Unit>()
        leaving.add(draft("a"), { finish.await(); uploaded(it) })
        runCurrent()
        val arriving = stores.get(key, "alice")
        stores.hold(arriving)
        stores.release(key, leaving, keep = false)
        finish.complete(Unit)
        advanceUntilIdle()
        assertSame(leaving, arriving)
        assertEquals(listOf("a"), arriving.files.map { it.id })
        stores.release(key, arriving, keep = false)
        assertEquals(0, arriving.count)
        assertNotSame(arriving, stores.get(key, "alice"))
    }

    @Test fun anotherAccountClearsTheFormerAccountsComposers() = runTest {
        val stores = stores()
        val alice = stores.get("chat" to ("alice" to "session"), "alice")
        val finish = CompletableDeferred<Unit>()
        alice.add(draft("a"), { finish.await(); uploaded(it) })
        runCurrent()
        val bob = stores.get("chat" to ("bob" to "session"), "bob")
        finish.complete(Unit)
        advanceUntilIdle()
        assertEquals(0, alice.count)
        assertEquals(0, bob.count)
        assertSame(bob, stores.get("chat" to ("bob" to "session"), "bob"))
    }

    @Test fun aRetainedComposerKeepsThePhotosItIsStillReadingAndUploadsThemWhenItOpensAgain() = runTest {
        val stores = stores()
        val key = "chat" to ("alice" to "session")
        val first = stores.get(key, "alice", retain = true); stores.hold(first)
        val picture = CompletableDeferred<FileDraft>()
        val uploads = mutableListOf<String>()
        first.reserve(listOf("a"))
        first.read { first.add(picture.await(), { uploads += it.id; uploaded(it) }); first.release(listOf("a")) }
        stores.release(key, first, keep = false)
        picture.complete(draft("a"))
        advanceUntilIdle()
        assertEquals(listOf("a"), first.drafts.map { it.id })
        assertTrue(uploads.isEmpty())
        val again = stores.get(key, "alice", retain = true); stores.hold(again)
        assertSame(first, again)
        again.resume { uploads += it.id; uploaded(it) }
        advanceUntilIdle()
        assertEquals(listOf("a"), uploads)
        assertEquals(listOf("a"), again.files.map { it.id })
    }

    @Test fun readingBlocksSendUntilItEndsOrIsCancelled() = runTest {
        val store = store()
        val done = CompletableDeferred<Unit>()
        store.read { done.await() }
        assertTrue(store.reading)
        assertTrue(store.blocked)
        done.complete(Unit)
        advanceUntilIdle()
        assertFalse(store.reading)
        store.read { awaitCancellation() }
        assertTrue(store.reading)
        store.clear()
        advanceUntilIdle()
        assertFalse(store.reading)
        assertFalse(store.blocked)
    }
}

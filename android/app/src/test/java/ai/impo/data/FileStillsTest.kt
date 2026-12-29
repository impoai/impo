package ai.impo.data

import ai.impo.client.DeliveredFile
import ai.impo.client.ImagePreview
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.io.IOException

class FileStillsTest {
    private fun file(name: String, type: String, bytes: Long, id: String = "binding_artifact_1") = DeliveredFile(id, name, type, bytes)

    @Test fun aVideoWithoutAPosterMayLoadUpToTheProductLimit() {
        val limit = 100L * 1024 * 1024
        assertTrue(FileStillRules.canMake(file("clip.mp4", "video/mp4", 1_300_000)))
        assertTrue(FileStillRules.canMake(file("clip.mp4", "application/octet-stream", limit)))
        assertFalse(FileStillRules.canMake(file("clip.mp4", "video/mp4", limit + 1)))
        assertFalse(FileStillRules.canMake(file("clip.wmv", "video/x-ms-wmv", 1_000)))
        assertTrue(FileStillRules.canMake(file("clip.wmv", "video/x-ms-wmv", 1_000).copy(preview = ImagePreview("poster", 640, 360))))
        assertTrue(FileStillRules.canMake(file("plan", "application/pdf", 1_000)))
        assertTrue(FileStillRules.canMake(file("report.docx", "application/octet-stream", 1_000)))
        assertTrue(FileStillRules.canMake(file("notes.txt", "text/plain", 1_000)))
        assertFalse(FileStillRules.canMake(file("report.docx", "application/octet-stream", 33L * 1024 * 1024)))
        assertFalse(FileStillRules.canMake(file("report.doc", "application/msword", 1_000)))
    }

    @Test fun onlyAVideoUploadHasAStreamLink() {
        val upload = "upload_0f8fad5b-d9cb-469f-a165-70867728950e"
        assertTrue(FileStillRules.streams(file("clip.mp4", "video/mp4", 1_000, upload)))
        assertFalse(FileStillRules.streams(file("clip.mp4", "application/octet-stream", 1_000, upload)))
        assertFalse(FileStillRules.streams(file("clip.mp4", "video/mp4", 1_000)))
    }

    @Test fun twoReadersShareOneDownloadAndAFailureCanBeRetried() = runBlocking {
        supervisorScope {
            val work = SharedFileWork(this)
            val gate = CompletableDeferred<Unit>()
            var starts = 0
            val load: suspend () -> File = { starts++; gate.await(); File("shared") }
            val leaving = launch { work.value("file", load) }
            val readers = List(2) { async { work.value("file", load) } }
            yield(); yield()
            leaving.cancelAndJoin()
            gate.complete(Unit)
            assertEquals(listOf(File("shared"), File("shared")), readers.awaitAll())
            assertEquals(1, starts)
            assertTrue(runCatching { work.value("failed") { throw IOException() } }.isFailure)
            assertEquals(File("again"), work.value("failed") { File("again") })
        }
    }
}

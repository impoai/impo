package ai.impo.nativebridge

import ai.impo.client.BatchReceipt
import ai.impo.client.ImpoClient
import ai.impo.client.StaticTokenProvider
import java.nio.file.Files
import java.time.Instant
import java.util.UUID
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.encodeToString
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.*
import org.junit.Test

class EchoSessionAuthorizationTest {
    @Test fun receiptForAnotherPendingBatchCannotSelectItsFileForCleanup() = runBlocking {
        val root = Files.createTempDirectory("rewind-receipt-").toFile()
        try {
            val store = EchoBatchStore.open(root, "alice", UUID.randomUUID().toString(), FakeSpeechEncoder())
            val pending = (1..2).map {
                val journal = store.begin(UUID.randomUUID().toString(), Instant.parse("2026-11-06T12:00:00Z"))
                store.pcmFile(journal.batchId).writeBytes(ByteArray(32000))
                store.seal(journal)
                store.loadPending(journal.batchId)
            }
            val requested = pending[0].manifest.batch
            val other = pending[1].manifest.batch
            val otherReceipt = BatchReceipt(other.batchId, other.streamId, other.sequence, "accepted")
            assertThrows(IllegalArgumentException::class.java) {
                requireMatchingRewindReceipt(otherReceipt, requested)
                store.acknowledge(otherReceipt)
            }
            for (ticketStatus in listOf("accepted", "uploaded")) {
                val paths = mutableListOf<String>()
                val http = OkHttpClient.Builder().addInterceptor { chain ->
                    val request = chain.request(); paths.add(request.url.encodedPath)
                    val complete = request.url.encodedPath.endsWith("/complete")
                    val receiptJSON = nativeJson.encodeToString(otherReceipt)
                    val body = if (complete) receiptJSON else if (ticketStatus == "accepted")
                        "{\"status\":\"accepted\",\"receipt\":$receiptJSON}" else "{\"status\":\"uploaded\"}"
                    Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(if (complete) 202 else 200)
                        .message("Synthetic receipt").body(body.toResponseBody("application/json".toMediaType())).build()
                }.build()
                try {
                    val api = ImpoClient("https://receipt.invalid", StaticTokenProvider("synthetic", "alice"), httpClient = http)
                    try {
                        val receipt = uploadRewindBatch(api, pending[0])
                        store.acknowledge(receipt)
                        fail("The $ticketStatus path accepted another pending batch's receipt")
                    } catch (_: IllegalArgumentException) { }
                    assertEquals(ticketStatus == "uploaded", paths.any { it.endsWith("/complete") })
                    pending.forEach { assertArrayEquals(it.bytes, store.loadPending(it.manifest.batch.batchId).bytes) }
                } finally { http.dispatcher.executorService.shutdown(); http.connectionPool.evictAll() }
            }
            pending.forEach { assertArrayEquals(it.bytes, store.loadPending(it.manifest.batch.batchId).bytes) }
            val matching = BatchReceipt(requested.batchId, requested.streamId, requested.sequence, "accepted")
            for (invalid in listOf(matching.copy(status = "uploaded"), matching.copy(streamId = other.streamId), matching.copy(sequence = matching.sequence + 1))) {
                assertThrows(IllegalArgumentException::class.java) { requireMatchingRewindReceipt(invalid, requested) }
            }
            requireMatchingRewindReceipt(matching, requested)
            store.acknowledge(matching)
            assertEquals(listOf(other.batchId), store.pendingBatchIds())
        } finally { root.deleteRecursively() }
    }

    @Test fun aRefusalIsFinalAndEverythingElseMayBeTriedAgain() {
        fun response(status: Int, code: String) = ai.impo.client.ApiException(status, code, "Synthetic failure")
        assertTrue(rewindRefused(response(410, "batch_deleted")))
        assertTrue(rewindRefused(response(410, "session_deleted")))
        assertTrue(rewindRefused(response(403, "ai_consent_required")))
        assertTrue(rewindRefused(response(404, "not_found")))
        assertTrue(rewindRefused(response(409, "session_conflict")))
        for (status in listOf(401, 408, 425, 429, 500, 502, 503)) assertFalse("$status", rewindRefused(response(status, "any")))
        assertFalse(rewindRefused(response(403, "upload_http_error")))
        assertFalse(rewindRefused(java.io.IOException("offline")))
        assertFalse(rewindRefused(RewindSignedOut()))
        assertEquals("status=410 code=batch_deleted", failureDetail(response(410, "batch_deleted")))
        assertEquals("cause=java.io.IOException", failureDetail(java.io.IOException("notes.m4a?token=secret")))
        assertNull(failureDetail(null))
    }

    @Test fun delayedStartCannotAcquireTheMicrophoneAfterSwitchingAccounts() {
        val initiating = EchoCaptureSession("alice")
        val queuedStart = initiating.token
        val current = EchoCaptureSession("bob")
        assertTrue(initiating.accepts(queuedStart, initiating))
        assertFalse(current.accepts(queuedStart, current))
        assertFalse(initiating.accepts(queuedStart, current))
        assertFalse(initiating.accepts(queuedStart, null))
    }

    @Test fun sameUserReauthenticationInvalidatesCaptureAndNotificationControls() {
        val earlier = EchoCaptureSession("alice")
        val restored = EchoCaptureSession("alice")
        assertEquals(earlier.accountId, restored.accountId) // Durable audio ownership remains unchanged.
        assertNotEquals(earlier.token, restored.token)
        assertFalse(earlier.isCurrent(restored))
        assertFalse(restored.accepts(earlier.token, restored))
        assertTrue(restored.accepts(restored.token, restored))
    }

    @Test fun missingOrForgedIntentAuthorizationNeverStartsCapture() {
        val session = EchoCaptureSession("alice")
        assertFalse(session.accepts(null, session))
        assertFalse(session.accepts("", session))
        assertFalse(session.accepts("alice", session))
        assertTrue(session.isCurrent(session))
        assertFalse(session.isCurrent(null))
    }
}

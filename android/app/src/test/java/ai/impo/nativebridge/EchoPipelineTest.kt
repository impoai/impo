package ai.impo.nativebridge

import ai.impo.client.BatchReceipt
import ai.impo.client.SealedBatch
import ai.impo.client.wireTimestamp
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files
import java.time.Instant
import java.util.Base64
import java.util.UUID
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.After
import org.junit.Test

class EchoPipelineTest {
    private val root = Files.createTempDirectory("impo-echo-test").toFile()
    private val start = Instant.parse("2026-09-01T10:00:00Z")
    @After fun clean() { root.deleteRecursively() }
    private fun id() = UUID.randomUUID().toString()
    private val encoder = FakeSpeechEncoder()
    private fun store(account: String = "account-a") = EchoBatchStore(root, account, encoder)
    private fun audio(pending: PendingAudio) =
        Base64.getDecoder().decode(nativeJson.decodeFromString<SealedBatch>(pending.bytes.toString(Charsets.UTF_8)).items.single().audio)

    @Test fun silenceAndShortTransientsNeverCreateDurableAudio() {
        val store = store()
        val segmenter = SpeechSegmenter()
        SpeechJournalWriter(store, id(), id(), start, EchoLocationHistory()) {}.use { writer ->
            repeat(500) { frame ->
                segmenter.consume(ShortArray(512), if (frame % 6 < 4) .99f else .01f).forEach(writer::accept)
            }
            segmenter.finish().forEach(writer::accept)
        }
        assertEquals(0, store.pendingCount())
        assertTrue(store.directory.listFiles().orEmpty().isEmpty())
    }

    @Test fun speechSurvivesProcessDeathWithoutStartingARecorder() {
        val store = store()
        val journal = store.begin(id(), id(), start)
        // Simulate a killed process after synchronized PCM plus one torn sample.
        store.pcmFile(journal.batchId).writeBytes(ByteArray(32001) { 42 })
        EchoBatchStore.releaseJournal(store.pcmFile(journal.batchId))
        assertTrue(EchoBatchStore(root, "account-a", encoder).recover().isEmpty())
        val pending = store.pending().single()
        val batch = nativeJson.decodeFromString<SealedBatch>(pending.bytes.toString(Charsets.UTF_8))
        assertEquals(wireTimestamp(start.plusSeconds(1)), batch.items.single().endedAt)
        assertEquals(journal.batchId, batch.batchId)
        // The torn sample is not encoded.
        assertArrayEquals(ByteArray(32000) { 42 }, FakeSpeechEncoder.pcm(Base64.getDecoder().decode(batch.items.single().audio)))
        assertFalse(store.pcmFile(journal.batchId).exists())
        val unchanged = pending.bytes
        store.recover()
        assertArrayEquals(unchanged, store.pending().single().bytes)
        assertEquals(1, encoder.calls)
    }

    @Test fun interruptedSpeechSealsBeforeTheGapAndResumesWithTheSameSessionAndCorrectTime() {
        val store = store()
        val segmenter = SpeechSegmenter()
        val stream = id(); val session = id()
        SpeechJournalWriter(store, stream, session, start, EchoLocationHistory()) {}.use { writer ->
            repeat(10) { segmenter.consume(ShortArray(512) { 12345 }, .95f).forEach(writer::accept) }
            segmenter.skip(512).forEach(writer::accept)
            assertEquals(1, store.pendingCount())
            assertFalse(segmenter.isSpeaking)
            repeat(999) { assertTrue(segmenter.skip(512).isEmpty()) }
            assertEquals("Unavailable input must not create audio", 1, store.pendingCount())
            repeat(10) { segmenter.consume(ShortArray(512) { 23456 }, .95f).forEach(writer::accept) }
            segmenter.finish().forEach(writer::accept)
        }
        val batches = store.pending().map { nativeJson.decodeFromString<SealedBatch>(it.bytes.toString(Charsets.UTF_8)) }
        assertEquals(listOf(1, 2), batches.map { it.sequence })
        assertTrue(batches.all { it.sessionId == session && it.streamId == stream })
        val first = batches[0].items.single(); val resumed = batches[1].items.single()
        assertEquals(wireTimestamp(start.plusMillis(320)), first.endedAt)
        assertEquals(wireTimestamp(start.plusMillis(32320)), resumed.startedAt)
        assertEquals(wireTimestamp(start.plusMillis(32640)), resumed.endedAt)
        val pcm = ByteBuffer.wrap(FakeSpeechEncoder.pcm(Base64.getDecoder().decode(resumed.audio))).order(ByteOrder.LITTLE_ENDIAN)
        assertTrue(pcm.hasRemaining())
        while (pcm.hasRemaining()) assertEquals(23456.toShort(), pcm.short)
    }

    @Test fun interruptionDiscardsUnconfirmedSpeechAndRequiresFreshSpeechAfterTheGap() {
        val segmenter = SpeechSegmenter()
        repeat(4) { assertTrue(segmenter.consume(ShortArray(512) { 12345 }, .95f).isEmpty()) }
        assertTrue(segmenter.skip(16000).isEmpty())
        repeat(4) { assertTrue(segmenter.consume(ShortArray(512) { 23456 }, .95f).isEmpty()) }
        val begin = segmenter.consume(ShortArray(512) { 23456 }, .95f).single() as SpeechSegmenter.Event.Begin
        assertEquals(4L * 512 + 16000, begin.sample)
        assertEquals(5 * 512, begin.audio.size)
        assertTrue(begin.audio.all { it == 23456.toShort() })
    }

    @Test fun longSpeechCreatesBoundedImmutableExactByteBatches() {
        val store = store()
        val segmenter = SpeechSegmenter()
        val stream = id(); val session = id()
        SpeechJournalWriter(store, stream, session, start, EchoLocationHistory()) {}.use { writer ->
            repeat(4000) { segmenter.consume(ShortArray(512) { 12345 }, .95f).forEach(writer::accept) }
            segmenter.finish().forEach(writer::accept)
        }
        val batches = store.pending()
        assertTrue(batches.size >= 5)
        assertEquals(batches.indices.map { it + 1 }, batches.map { it.manifest.batch.sequence })
        var precedingEnd: Instant? = null
        batches.forEach { pending ->
            assertEquals(pending.bytes.size, pending.manifest.byteLength)
            assertEquals(sha256(pending.bytes), pending.manifest.sha256)
            assertTrue(pending.bytes.size <= 1_500_000)
            val item = pending.manifest.batch.items.single()
            assertTrue(item.audioBytes in (FakeSpeechEncoder.HEADER + 2)..(FakeSpeechEncoder.HEADER + EchoBatchStore.MAX_PCM_BYTES))
            assertEquals(stream, pending.manifest.batch.streamId)
            assertEquals(session, pending.manifest.batch.sessionId)
            assertTrue(Instant.parse(item.endedAt) > Instant.parse(item.startedAt))
            precedingEnd?.let { assertEquals(it, Instant.parse(item.startedAt)) }
            precedingEnd = Instant.parse(item.endedAt)
        }
        assertEquals(start.plusNanos(4000L * 512 * 1_000_000_000 / 16000), precedingEnd)
        val before = batches.map { it.bytes.toList() }
        assertEquals(before, store.pending().map { it.bytes.toList() })
    }

    @Test fun mismatchedReceiptsNeverRemoveBytesAndAcceptanceIsDurable() {
        val store = store()
        val journal = store.begin(id(), id(), start)
        store.pcmFile(journal.batchId).writeBytes(ByteArray(32000))
        store.seal(journal)
        val original = store.pending().single().bytes
        val receipt = BatchReceipt(journal.batchId, journal.streamId, journal.sequence, "accepted")
        for (bad in listOf(receipt.copy(streamId = id()), receipt.copy(sequence = 2), receipt.copy(status = "uploaded"))) {
            assertThrows(IllegalArgumentException::class.java) { store.acknowledge(bad) }
            assertArrayEquals(original, store.pending().single().bytes)
        }
        store.acknowledge(receipt)
        store.acknowledge(receipt)
        assertEquals(0, store.pendingCount())
        assertTrue(File(store.directory, "${journal.batchId}.receipt.json").exists())
    }

    @Test fun acceptedReceiptReconcilesCrashBeforeFileCleanup() {
        val store = store()
        val journal = store.begin(id(), id(), start)
        store.pcmFile(journal.batchId).writeBytes(ByteArray(32000))
        store.seal(journal)
        val savedBatch = store.pending().single().bytes
        store.acknowledge(BatchReceipt(journal.batchId, journal.streamId, journal.sequence, "accepted"))
        File(store.directory, "${journal.batchId}.batch.json").writeBytes(savedBatch)
        assertTrue(store.recover().isEmpty())
        assertEquals(0, store.pendingCount())
    }

    @Test fun queuesRemainAccountIsolatedIncludingMaliciousPathLikeIds() {
        val store = store("../../some-account")
        val journal = store.begin(id(), id(), start)
        store.pcmFile(journal.batchId).writeBytes(ByteArray(32000)); store.seal(journal)
        assertEquals(1, store.pendingCount())
        assertEquals(0, store("another-account").pendingCount())
        assertEquals(root.canonicalFile, store.directory.parentFile.canonicalFile)
        assertThrows(IllegalArgumentException::class.java) { store("another-account").seal(journal) }
    }

    @Test fun explicitServerDeletionRetiresOnlyThatBatch() {
        val store = store()
        val journals = (1..2).map { store.begin(id(), id(), start) }
        journals.forEach { store.pcmFile(it.batchId).writeBytes(ByteArray(32000)); store.seal(it) }
        store.markDeleted(journals.first().batchId)
        assertEquals(journals.last().batchId, store.pending().single().manifest.batch.batchId)
        assertTrue(File(store.directory, "${journals.first().batchId}.deleted").exists())
    }

    @Test fun corruptCheckpointIsRetainedAndReported() {
        val store = store()
        val journal = store.begin(id(), id(), start)
        store.pcmFile(journal.batchId).writeBytes(ByteArray(EchoBatchStore.MAX_PCM_BYTES + 2))
        EchoBatchStore.releaseJournal(store.pcmFile(journal.batchId))
        assertEquals(1, store.recover().size)
        assertTrue(store.pcmFile(journal.batchId).exists())
        assertEquals(0, store.pendingCount())
    }

    @Test fun sealedSpeechIsEncodedOnceAndCarriesTheEncodersType() {
        val aac = FakeSpeechEncoder("audio/aac")
        val store = EchoBatchStore(root, "account-a", aac)
        val journal = store.begin(id(), id(), start)
        val pcm = ByteArray(32000) { (it % 251).toByte() }
        store.pcmFile(journal.batchId).writeBytes(pcm)
        store.seal(journal)
        val pending = store.pending().single()
        assertEquals("audio/aac", pending.manifest.batch.items.single().mimeType)
        assertArrayEquals(pcm, FakeSpeechEncoder.pcm(audio(pending)))
        assertEquals(1, aac.calls)
        // The encoder's scratch file is the batch's own, in the account's directory, and gone.
        assertEquals(store.directory, aac.scratchFiles.single().parentFile)
        assertTrue(aac.scratchFiles.single().name.startsWith(journal.batchId))
        assertEquals(listOf("${journal.batchId}.batch.json"), store.directory.listFiles().orEmpty().map { it.name }
            .filter { it.startsWith(journal.batchId) })
    }

    @Test fun aSealRepeatedAfterProcessDeathKeepsTheSealedBytesAndNeverEncodesAgain() {
        val store = store()
        val journal = store.begin(id(), id(), start)
        store.pcmFile(journal.batchId).writeBytes(ByteArray(32000) { 7 })
        store.seal(journal)
        val sealed = store.pending().single().bytes
        // The process died after the batch was written but before its journal and PCM were removed.
        store.checkpoint(journal)
        store.pcmFile(journal.batchId).writeBytes(ByteArray(32000) { 7 })
        EchoBatchStore.releaseJournal(store.pcmFile(journal.batchId))
        assertTrue(EchoBatchStore(root, "account-a", encoder).recover().isEmpty())
        assertArrayEquals(sealed, store.pending().single().bytes)
        assertEquals(1, encoder.calls)
        assertFalse(store.pcmFile(journal.batchId).exists())
        assertFalse(File(store.directory, "${journal.batchId}.capture.json").exists())
    }

    @Test fun aJournalThatDisagreesWithItsSealedBatchIsRetainedAndReported() {
        val store = store()
        val journal = store.begin(id(), id(), start)
        store.pcmFile(journal.batchId).writeBytes(ByteArray(32000))
        store.seal(journal)
        val sealed = store.pending().single().bytes
        val other = journal.copy(segmentId = id())
        store.checkpoint(other)
        store.pcmFile(other.batchId).writeBytes(ByteArray(32000))
        EchoBatchStore.releaseJournal(store.pcmFile(other.batchId))
        assertEquals(1, store.recover().size)
        assertTrue(store.pcmFile(other.batchId).exists())
        assertArrayEquals(sealed, store.pending().single().bytes)
    }

    @Test fun anEncoderFailureKeepsTheSpeechForRecovery() {
        val failing = object : SpeechEncoder {
            override val mimeType = "audio/mp4"
            override fun encode(pcm: ByteArray, scratch: File): ByteArray = throw IllegalStateException("The AAC encoder stalled")
        }
        val broken = EchoBatchStore(root, "account-a", failing)
        val journal = broken.begin(id(), id(), start)
        broken.pcmFile(journal.batchId).writeBytes(ByteArray(32000) { 3 })
        assertThrows(IllegalStateException::class.java) { broken.seal(journal) }
        val store = store()
        assertTrue(store.pcmFile(journal.batchId).exists())
        assertEquals(0, store.pendingCount())
        EchoBatchStore.releaseJournal(store.pcmFile(journal.batchId))
        assertTrue(store.recover().isEmpty())
        assertArrayEquals(ByteArray(32000) { 3 }, FakeSpeechEncoder.pcm(audio(store.pending().single())))
    }

    @Test fun newBatchesSealCanonicalMillisecondsWithoutReencodingExistingFiles() {
        val store = store()
        val started = start.plusNanos(123456789)
        val journal = store.begin(id(), id(), started)
        assertEquals("2026-09-01T10:00:00.123Z", journal.startedAt)
        store.pcmFile(journal.batchId).writeBytes(ByteArray(32000)); store.seal(journal)
        val pending = store.pending().single()
        assertEquals("2026-09-01T10:00:00.123Z", pending.manifest.batch.items.single().startedAt)
        assertEquals("2026-09-01T10:00:01.123Z", pending.manifest.batch.items.single().endedAt)
        // Simulate an earlier release's already sealed bytes. Loading/retry must
        // retain that representation and checksum, never silently normalize it.
        val legacy = pending.bytes.toString(Charsets.UTF_8).replace("00.123Z", "00.123456789Z").toByteArray()
        val file = File(store.directory, "${journal.batchId}.batch.json")
        file.writeBytes(legacy)
        val reloaded = store.pending().single()
        assertArrayEquals(legacy, reloaded.bytes)
        assertEquals(sha256(legacy), reloaded.manifest.sha256)
        assertArrayEquals(legacy, file.readBytes())
    }

    @Test fun locationSpansAreFreshClippedBoundedAndContainNoCoordinates() {
        val history = EchoLocationHistory()
        history.add(PlaceFix(start, 20.0, "San Francisco", "United States", "Sunset"), start)
        history.pause(start.plusSeconds(10))
        history.add(PlaceFix(start.plusSeconds(20), 800.0, "San Francisco", "United States", "Sunset"), start.plusSeconds(20))
        val spans = history.spans(start.plusSeconds(5), start.plusSeconds(200))
        assertEquals(2, spans.size)
        assertEquals(wireTimestamp(start.plusSeconds(5)), spans[0].jsonObject["from"]!!.jsonPrimitive.content)
        assertEquals(wireTimestamp(start.plusSeconds(10)), spans[0].jsonObject["to"]!!.jsonPrimitive.content)
        assertEquals(wireTimestamp(start.plusSeconds(140)), spans[1].jsonObject["to"]!!.jsonPrimitive.content)
        assertEquals("city", spans[1].jsonObject["granularity"]!!.jsonPrimitive.content)
        assertNull(spans[1].jsonObject["district"])
        assertFalse(spans.toString().contains("latitude")); assertFalse(spans.toString().contains("longitude"))
    }

    @Test fun invalidFutureAndOutOfOrderPlacesStayUnknown() {
        val history = EchoLocationHistory()
        for (fix in listOf(PlaceFix(start.plusSeconds(1), 1.0, "City", "Country"),
            PlaceFix(start.minusSeconds(121), 1.0, "City", "Country"), PlaceFix(start, Double.NaN, "City", "Country"),
            PlaceFix(start, 5001.0, "City", "Country"), PlaceFix(start, 1.0, "\u0000", "Country"))) history.add(fix, start)
        assertTrue(history.spans(start, start.plusSeconds(100)).isEmpty())
        history.add(PlaceFix(start, 1.0, "City", "Country"), start)
        history.add(PlaceFix(start.minusSeconds(1), 1.0, "Wrong", "Country"), start)
        assertEquals(1, history.spans(start, start.plusSeconds(100)).size)
    }
}

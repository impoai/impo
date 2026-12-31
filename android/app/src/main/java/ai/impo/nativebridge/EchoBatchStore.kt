package ai.impo.nativebridge

import ai.impo.client.*
import java.io.File
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files
import java.time.Duration
import java.time.Instant
import java.util.Base64
import java.util.UUID
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

internal val nativeJson = Json { ignoreUnknownKeys = true; encodeDefaults = true; explicitNulls = false }

@Serializable internal data class CaptureJournal(
    val accountId: String, val batchId: String, val streamId: String, val sessionId: String,
    val segmentId: String, val sequence: Int, val startedAt: String,
    val locations: List<EchoLocationSpan> = emptyList(),
)
@Serializable internal data class StreamSequence(val streamId: String, val next: Int)

data class PendingAudio(val accountId: String, val manifest: UploadManifest, val bytes: ByteArray)

internal data class RecoveredAudio(val sealed: Int, val lost: Int)

internal class SpeechEncodingFailure(cause: Throwable) : Exception("Speech encoding failed", cause)

class EchoBatchStore internal constructor(root: File, val accountId: String, val sessionId: String, private val encoder: SpeechEncoder) {
    internal val directory = File(accountDirectory(root, accountId), validId(sessionId)).apply { mkdirs() }
    private var closed = false

    @Synchronized internal fun begin(streamId: String, startedAt: Instant): CaptureJournal {
        check(!closed) { "This Rewind has ended" }
        UUID.fromString(streamId)
        val sequenceFile = File(directory, "stream-$streamId.json")
        val state = if (sequenceFile.exists()) nativeJson.decodeFromString<StreamSequence>(sequenceFile.readText())
                    else StreamSequence(streamId, 1)
        require(state.streamId == streamId && state.next in 1 until Int.MAX_VALUE)
        atomicWrite(sequenceFile, nativeJson.encodeToString(state.copy(next = state.next + 1)).toByteArray())
        val journal = CaptureJournal(accountId, UUID.randomUUID().toString(), streamId, sessionId,
            UUID.randomUUID().toString(), state.next, wireTimestamp(startedAt))
        atomicWrite(journalFile(journal.batchId), nativeJson.encodeToString(journal).toByteArray())
        return journal
    }

    internal fun pcmFile(batchId: String): File = File(directory, "${validId(batchId)}.pcm")
    private fun journalFile(batchId: String) = File(directory, "${validId(batchId)}.capture.json")
    private fun batchFile(batchId: String) = File(directory, "${validId(batchId)}.batch.json")
    private fun scratchFile(batchId: String) = File(directory, "${validId(batchId)}.encoding")
    private val recordFile get() = File(directory, RECORD)

    @Synchronized internal fun record(): LocalRewind? = readRecord(directory)?.takeIf { it.sessionId == sessionId }

    @Synchronized internal fun saveRecord(record: LocalRewind) {
        check(!closed) { "This Rewind has ended" }
        require(record.sessionId == sessionId)
        atomicWrite(recordFile, nativeJson.encodeToString(record).toByteArray())
    }

    @Synchronized internal fun hasCaptures(): Boolean =
        directory.listFiles()?.any { it.name.endsWith(".capture.json") } ?: true

    @Synchronized internal fun hasPendingAudio(includeCaptures: Boolean = true): Boolean =
        directory.listFiles()?.any { it.name.endsWith(".batch.json") || includeCaptures && it.name.endsWith(".capture.json") } ?: true

    @Synchronized internal fun sealInterrupted(): RecoveredAudio {
        var sealed = 0
        var lost = 0
        for (file in directory.listFiles().orEmpty().filter { it.name.endsWith(".capture.json") }.sortedBy { it.lastModified() }) {
            try {
                val journal = nativeJson.decodeFromString<CaptureJournal>(file.readText())
                if (journal.accountId != accountId || journal.sessionId != sessionId || file != journalFile(journal.batchId)) {
                    lost++
                    continue
                }
                if (seal(journal) != null) sealed++
            } catch (_: Exception) {
                continue
            }
        }
        return RecoveredAudio(sealed, lost)
    }

    @Synchronized internal fun lastAudioEnd(): Instant? = pendingBatchIds().lastOrNull()
        ?.let { batchId -> runCatching { nativeJson.decodeFromString<SealedBatch>(batchFile(batchId).readText()).items.maxOf { Instant.parse(it.endedAt) } }.getOrNull() }

    @Synchronized internal fun checkpoint(journal: CaptureJournal) {
        check(!closed) { "This Rewind has ended" }
        require(journal.accountId == accountId && journal.sessionId == sessionId)
        atomicWrite(journalFile(journal.batchId), nativeJson.encodeToString(journal).toByteArray())
    }

    @Synchronized internal fun seal(journal: CaptureJournal): String? {
        check(!closed) { "This Rewind has ended" }
        require(journal.accountId == accountId && journal.sessionId == sessionId)
        val pcm = pcmFile(journal.batchId)
        if (!Files.notExists(batchFile(journal.batchId).toPath())) {
            loadPending(journal.batchId)
            journalFile(journal.batchId).delete(); pcm.delete()
            return journal.batchId
        }
        if (Files.notExists(pcm.toPath()) || Files.size(pcm.toPath()) < 2) {
            pcm.delete(); journalFile(journal.batchId).delete(); return null
        }
        require(pcm.length() <= MAX_PCM_BYTES) { "Audio checkpoint exceeds batch limit" }
        // A torn final sample is excluded; all preceding complete samples survive.
        val raw = pcm.readBytes().let { it.copyOf(it.size - it.size % 2) }
        val start = Instant.parse(journal.startedAt)
        val end = start.plusNanos(raw.size.toLong() / 2 * 1_000_000_000 / SAMPLE_RATE)
        require(Instant.parse(wireTimestamp(end)) > Instant.parse(wireTimestamp(start))) { "Audio checkpoint is too short" }
        val locations = journal.locations.map { span -> span.copy(
            from = wireTimestamp(Instant.parse(span.from)), to = wireTimestamp(Instant.parse(span.to)),
            capturedAt = wireTimestamp(Instant.parse(span.capturedAt)))
        }.filter { Instant.parse(it.from) >= Instant.parse(wireTimestamp(start)) &&
            Instant.parse(it.to) <= Instant.parse(wireTimestamp(end)) && Instant.parse(it.to) > Instant.parse(it.from) }
        val audio = try { encoder.encode(raw, scratchFile(journal.batchId)) }
            catch (failure: Exception) { throw SpeechEncodingFailure(failure) }
        val batch = SealedBatch(journal.batchId, journal.streamId, journal.sequence, journal.sessionId,
            listOf(AudioItem(journal.segmentId, wireTimestamp(start), wireTimestamp(end), encoder.mimeType,
                Base64.getEncoder().encodeToString(audio), locations.takeIf { it.isNotEmpty() })))
        val bytes = nativeJson.encodeToString(batch).toByteArray(Charsets.UTF_8)
        require(bytes.size <= 1_500_000)
        atomicWrite(batchFile(journal.batchId), bytes)
        journalFile(journal.batchId).delete(); pcm.delete()
        return journal.batchId
    }

    @Synchronized fun pendingBatchIds(): List<String> = directory.listFiles().orEmpty()
        .filter { it.name.endsWith(".batch.json") }
        .sortedWith(compareBy<File>({ batchSequence(it) }, { it.lastModified() })).map { it.name.removeSuffix(".batch.json") }

    @Synchronized fun loadPending(batchId: String): PendingAudio {
            val file = batchFile(batchId)
            require(file.length() in 1..1_500_000)
            val bytes = file.readBytes()
            require(bytes.size <= 1_500_000)
            val batch = nativeJson.decodeFromString<SealedBatch>(bytes.toString(Charsets.UTF_8))
            require(file == batchFile(batch.batchId) && batch.sessionId == sessionId && batch.items.size in 1..16 && batch.sequence > 0)
            val items = batch.items.map { item ->
                ManifestItem(item.segmentId, item.startedAt, item.endedAt, item.mimeType,
                    Base64.getDecoder().decode(item.audio).size, item.locations)
            }
            require(items.sumOf { it.audioBytes } <= 1_048_576)
            return PendingAudio(accountId, UploadManifest(ManifestBatch(batch.batchId, batch.streamId, batch.sequence,
                batch.sessionId, items), sha256(bytes), bytes.size), bytes)
    }

    @Synchronized fun pending(): List<PendingAudio> = pendingBatchIds().map(::loadPending)
        .sortedWith(compareBy({ it.manifest.batch.items.first().startedAt }, { it.manifest.batch.sequence }))

    @Synchronized fun acknowledge(receipt: BatchReceipt) {
        val batchPath = batchFile(receipt.batchId)
        if (!batchPath.exists()) return
        val batch = nativeJson.decodeFromString<SealedBatch>(batchPath.readText())
        require(receipt.status == "accepted" && receipt.batchId == batch.batchId &&
            receipt.streamId == batch.streamId && receipt.sequence == batch.sequence) { "Mismatched receipt" }
        Files.deleteIfExists(pcmFile(receipt.batchId).toPath())
        Files.deleteIfExists(journalFile(receipt.batchId).toPath())
        batchPath.delete()
    }

    @Synchronized internal fun unsentMs(): Long = pendingBatchIds().sumOf(::audioMs) +
        directory.listFiles().orEmpty().filter { it.name.endsWith(".pcm") }.sumOf { it.length() * 1_000 / (SAMPLE_RATE * 2) }

    @Synchronized internal fun audioMs(batchId: String): Long = runCatching {
        nativeJson.decodeFromString<SealedBatch>(batchFile(batchId).readText()).items
            .sumOf { Duration.between(Instant.parse(it.startedAt), Instant.parse(it.endedAt)).toMillis() }
    }.getOrDefault(0)

    @Synchronized fun drop(batchId: String) { batchFile(batchId).delete() }

    fun pendingCount(): Int = directory.listFiles().orEmpty().count { it.name.endsWith(".batch.json") }

    @Synchronized internal fun splitUnsent(audio: String?, now: Instant = Instant.now()): LocalRewind? {
        check(!closed) { "This Rewind has ended" }
        val current = record() ?: return null
        if (hasCaptures()) return null
        val parts = pendingBatchIds().map {
            val batch = runCatching { nativeJson.decodeFromString<SealedBatch>(batchFile(it).readText()) }.getOrNull() ?: return null
            if (batch.batchId != it || batch.sessionId != sessionId) return null
            batch
        }
        val items = parts.flatMap { it.items }
        val first = items.minOfOrNull { Instant.parse(it.startedAt) } ?: return null
        val last = items.maxOf { Instant.parse(it.endedAt) }
        if (current.recovered || last <= first || now >= last.plus(REGISTRATION_WINDOW)) return null
        val id = UUID.randomUUID().toString()
        val stream = UUID.randomUUID().toString()
        val target = File(checkNotNull(directory.parentFile), id).apply { mkdirs() }
        parts.forEachIndexed { index, part ->
            val moved = part.copy(batchId = UUID.randomUUID().toString(), streamId = stream, sequence = index + 1, sessionId = id,
                items = part.items.map { it.copy(segmentId = UUID.randomUUID().toString()) })
            atomicWrite(File(target, "${moved.batchId}.batch.json"), nativeJson.encodeToString(moved).toByteArray(Charsets.UTF_8))
        }
        val rest = LocalRewind(id, first.toEpochMilli(), last.toEpochMilli(), current.timeZone, audio = audio,
            endedAt = last.toEpochMilli(), reason = current.reason, recovered = true, legacyApproved = current.legacyApproved)
        atomicWrite(File(target, RECORD), nativeJson.encodeToString(rest).toByteArray())
        close()
        return rest
    }

    @Synchronized internal fun close(): Int {
        closed = true
        val unsent = directory.listFiles().orEmpty().count { it.name.endsWith(".batch.json") || (it.name.endsWith(".pcm") && it.length() >= 2) }
        release(this)
        return unsent
    }

    @Synchronized internal fun detach() {
        closed = true
        forget(this)
    }

    companion object {
        private val live = HashSet<String>()
        const val SAMPLE_RATE = 16000
        const val MAX_PCM_BYTES = SAMPLE_RATE * 2 * 30
        private val REGISTRATION_WINDOW: Duration = Duration.ofDays(7).minusHours(1)
        private const val RECORD = "session.json"

        private fun validId(id: String): String { require(UUID.fromString(id).toString() == id); return id }
        private val sequencePattern = Regex("\"sequence\":(\\d+)")

        private fun batchSequence(file: File): Int = runCatching {
            val head = ByteArray(256)
            val read = file.inputStream().use { it.read(head) }
            sequencePattern.find(String(head, 0, maxOf(0, read), Charsets.UTF_8))?.groupValues?.get(1)?.toInt()
        }.getOrNull() ?: Int.MAX_VALUE

        @Synchronized internal fun open(root: File, accountId: String, sessionId: String, encoder: SpeechEncoder): EchoBatchStore =
            EchoBatchStore(root, accountId, sessionId, encoder).also { live.add(it.directory.absolutePath) }

        @Synchronized internal fun openIdle(root: File, accountId: String, sessionId: String, encoder: SpeechEncoder): EchoBatchStore? {
            val directory = File(accountDirectory(root, accountId), validId(sessionId))
            if (directory.absolutePath in live || !directory.isDirectory) return null
            return open(root, accountId, sessionId, encoder)
        }

        internal fun pendingFiles(root: File, accountId: String, sessionId: String): Boolean =
            File(accountDirectory(root, accountId), validId(sessionId)).listFiles()?.any {
                it.name.endsWith(".batch.json") || it.name.endsWith(".capture.json") || it.name.endsWith(".pcm")
            } ?: true

        internal fun records(root: File, accountId: String): List<LocalRewind> = accountDirectory(root, accountId).listFiles().orEmpty()
            .filter { it.isDirectory }
            .mapNotNull { directory -> readRecord(directory)?.takeIf { it.sessionId == directory.name } }

        private fun readRecord(directory: File): LocalRewind? = File(directory, RECORD).takeIf { it.isFile }
            ?.let { runCatching { nativeJson.decodeFromString<LocalRewind>(it.readText()) }.getOrNull() }

        @Synchronized private fun forget(store: EchoBatchStore) { live.remove(store.directory.absolutePath) }

        @Synchronized private fun release(store: EchoBatchStore) {
            store.directory.deleteRecursively()
            live.remove(store.directory.absolutePath)
        }

        @Synchronized internal fun purge(root: File): Int {
            var removed = 0
            for (account in root.listFiles().orEmpty()) {
                for (entry in account.listFiles().orEmpty()) {
                    if (entry.absolutePath in live) continue
                    if (!entry.isFile && !Files.notExists(File(entry, RECORD).toPath())) continue
                    entry.deleteRecursively()
                    removed++
                }
                if (account.listFiles()?.isEmpty() == true) account.delete()
            }
            return removed
        }
    }
}

/** Syncs confirmed speech at most one second apart; never retains silence-only files. */
internal class SpeechJournalWriter(
    private val store: EchoBatchStore, private val streamId: String,
    private val recordingStart: Instant, private val locations: EchoLocationHistory,
    private val onSealed: () -> Unit,
) : AutoCloseable {
    private var journal: CaptureJournal? = null
    private var output: FileOutputStream? = null
    private var writtenSamples = 0L
    private var syncedSamples = 0L

    fun accept(event: SpeechSegmenter.Event) {
        when (event) {
            is SpeechSegmenter.Event.Begin -> {
                check(output == null)
                val start = recordingStart.plusNanos(event.sample * 1_000_000_000 / EchoBatchStore.SAMPLE_RATE)
                journal = store.begin(streamId, start)
                output = FileOutputStream(store.pcmFile(journal!!.batchId))
                writtenSamples = 0; syncedSamples = 0
                append(event.audio)
            }
            is SpeechSegmenter.Event.Append -> append(event.audio)
            is SpeechSegmenter.Event.End -> closeSegment()
        }
    }

    private fun append(audio: ShortArray) {
        val bytes = ByteBuffer.allocate(audio.size * 2).order(ByteOrder.LITTLE_ENDIAN)
        audio.forEach { bytes.putShort(it) }
        check(writtenSamples * 2 + bytes.capacity() <= EchoBatchStore.MAX_PCM_BYTES)
        checkNotNull(output).write(bytes.array()); writtenSamples += audio.size
        if (writtenSamples - syncedSamples >= EchoBatchStore.SAMPLE_RATE) checkpoint()
    }

    private fun checkpoint() {
        val current = journal ?: return
        output?.fd?.sync(); syncedSamples = writtenSamples
        val start = Instant.parse(current.startedAt)
        val end = start.plusNanos(writtenSamples * 1_000_000_000 / EchoBatchStore.SAMPLE_RATE)
        journal = current.copy(locations = nativeJson.decodeFromJsonElement(kotlinx.serialization.builtins.ListSerializer(EchoLocationSpan.serializer()), locations.spans(start, end)))
        store.checkpoint(journal!!)
    }

    private fun closeSegment() {
        if (output == null) return
        checkpoint(); output?.close(); output = null
        val sealed = store.seal(checkNotNull(journal)); journal = null
        if (sealed != null) onSealed()
    }
    override fun close() {
        try { closeSegment() }
        finally { output?.close(); output = null }
    }
}

package ai.impo.nativebridge

import ai.impo.client.ProtocolJson
import ai.impo.client.RewindAudioPlaylist
import ai.impo.client.RewindAudioSegment
import ai.impo.client.wireTimestamp
import android.content.Context
import android.net.Uri
import java.io.File
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.time.Instant
import java.util.UUID
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString

@Serializable internal enum class PhoneStage { CAPTURING, REPAIR, PENDING, RUNNING, MODEL, UNSUPPORTED, FAILED, READY, SILENT, EMPTY }
@Serializable internal enum class CopyStage { PENDING, WAITING, UNSUPPORTED, FAILED, SYNCED, CLEANING, REMOVING }

@Serializable
internal data class PhoneCopy(
    val id: String,
    val summary: Boolean,
    val first: Int,
    val count: Int,
    val stage: CopyStage = CopyStage.PENDING,
    val registered: Boolean = false,
    val sent: Int = 0,
    val attempted: Boolean = false,
    val consentRequired: Boolean = false,
    val series: Int = 0,
) {
    val removing get() = stage == CopyStage.REMOVING || stage == CopyStage.CLEANING
    val pending get() = stage != CopyStage.SYNCED && stage != CopyStage.FAILED
}

@Serializable
internal data class PhoneTranscript(val language: String, val revision: String?)

@Serializable
internal data class PhoneSummary(val id: String, val series: Int, val first: Int)

@Serializable
internal data class PhoneRewind(
    val id: String,
    val start: Long,
    val zone: String,
    val language: String,
    val end: Long? = null,
    val stoppedBy: String? = null,
    val stage: PhoneStage = PhoneStage.CAPTURING,
    val count: Int = 0,
    val processed: Int = 0,
    val summaries: List<PhoneSummary> = emptyList(),
    val copies: List<PhoneCopy> = emptyList(),
    val deleting: Boolean = false,
    val hadGap: Boolean = false,
    val audioPartial: Boolean = false,
    val revision: String? = null,
    val previous: PhoneTranscript? = null,
    val incremental: Boolean = false,
    val note: PhoneNote? = null,
    val liveStage: PhoneStage? = null,
) {
    val transcript get() = PhoneTranscript(language, revision)
    val work get() = stage == PhoneStage.PENDING || stage == PhoneStage.RUNNING
    val canShare get() = !deleting && end != null && count > 0 && stage != PhoneStage.REPAIR
    val canKeepSyncedAudio get() = canShare && !work && !audioPartial && (note == null || note.ended || note.stopped) &&
        copies.all { !it.summary && it.stage == CopyStage.SYNCED } && copies.sumOf { it.count } == count
}

internal data class PhoneShelf(val owner: String? = null, val items: List<PhoneRewind> = emptyList(), val error: Boolean = false,
    val pendingAudioDeletes: Set<String> = emptySet(), val notes: NotePolicy = NotePolicy())
internal fun phoneTime(ms: Long) = wireTimestamp(Instant.ofEpochMilli(ms))
internal fun phoneId() = UUID.randomUUID().toString()
private fun checkedId(id: String) = id.also { require(UUID.fromString(it).toString() == it) }

internal data class PhoneClip(val id: String, val start: Long, val end: Long, val file: File) {
    val missing get() = file.extension == "gap"
    val mime get() = if (file.extension == "m4a") "audio/mp4" else "audio/wav"
    fun textFile(transcript: PhoneTranscript): File {
        require(transcript.language in PhoneSpeech.languages)
        val suffix = transcript.revision?.let { "-" + checkedId(it) }.orEmpty()
        return File(file.parentFile, "$id-${transcript.language}$suffix.txt")
    }
    fun segment() = RewindAudioSegment(id, id, phoneTime(start), phoneTime(end), mime, Uri.fromFile(file).toString())
}

internal class PhoneRewindStore(context: Context, val account: NativeAccount) {
    val application = context.applicationContext
    private val root = File(File(context.noBackupFilesDir, "phone-rewinds"), sha256(account.accountId.toByteArray()))
    private val preferences = File(root, "notes.json")
    fun policy(): NotePolicy = if (preferences.exists()) ProtocolJson.decodeFromString<NotePolicy>(preferences.readText()) else NotePolicy()

    fun updatePolicy(transform: (NotePolicy) -> NotePolicy): NotePolicy = synchronized(lock) {
        check(current())
        val old = policy()
        val next = transform(old)
        if (old != next) atomicWrite(preferences, ProtocolJson.encodeToString(next).toByteArray())
        if (current() && shelf.value.owner == account.accountId) shelf.value = shelf.value.copy(notes = next)
        next
    }
    private fun folder(id: String) = File(root, checkedId(id))
    fun data(id: String) = File(folder(id), "data")
    fun summary(id: String, volume: String) = File(data(id), checkedId(volume) + ".summary")
    fun manifest(id: String, volume: String) = File(data(id), checkedId(volume) + ".manifest")
    fun payload(id: String, volume: String) = File(data(id), checkedId(volume) + ".pending")
    fun current() = NativeBridge.account() === account
    private fun metadata(id: String) = File(folder(id), "record.json")

    fun read(id: String): PhoneRewind? {
        val file = metadata(id)
        return if (file.isFile) ProtocolJson.decodeFromString<PhoneRewind>(file.readText()).also {
            require(it.id == id && it.language in PhoneSpeech.languages)
        } else null
    }

    private fun save(record: PhoneRewind) {
        atomicWrite(metadata(record.id), ProtocolJson.encodeToString(record).toByteArray())
    }

    fun change(id: String, transform: (PhoneRewind) -> PhoneRewind): PhoneRewind? = synchronized(lock) {
        if (!current()) return null
        val record = read(id) ?: return null
        val next = transform(record)
        require(next.id == id)
        if (next != record) {
            save(next)
            publish(next)
        }
        next
    }

    private fun publish(next: PhoneRewind) {
        if (!current()) return
        val before = shelf.value
        if (before.owner != account.accountId) return
        shelf.value = before.copy(items = (before.items.filterNot { it.id == next.id } + next).sortedByDescending { it.start })
    }

    fun refresh(): List<PhoneRewind> = synchronized(lock) {
        var error = false
        val entries = root.listFiles()
        if (entries == null && root.exists()) error = true
        val items = entries.orEmpty().filter { it.isDirectory }.mapNotNull { dir ->
            runCatching { read(dir.name) }.onFailure { error = true }.getOrNull().also {
                if (it == null && File(dir, "data").listFiles()?.isNotEmpty() == true) error = true
            }
        }.sortedByDescending { it.start }
        val notes = runCatching { policy() }.onFailure { error = true }.getOrDefault(NotePolicy())
        if (current()) shelf.value = PhoneShelf(account.accountId, items, error || root.exists() && !root.canRead(), audioDeletes(), notes)
        items
    }

    fun reportStorageFailure() = synchronized(lock) {
        if (current() && shelf.value.owner == account.accountId) shelf.value = shelf.value.copy(error = true)
    }

    private fun deletion(volume: String) = File(root, checkedId(volume) + ".remove")
    fun removingAudio(volume: String) = deletion(volume).exists()
    fun audioDeletes(): Set<String> = root.listFiles().orEmpty().filter { it.extension == "remove" }
        .mapTo(mutableSetOf()) { checkedId(it.nameWithoutExtension) }

    fun requestAudioDeletion(context: Context, volume: String) {
        synchronized(lock) {
            check(current())
            atomicWrite(deletion(volume), byteArrayOf(1))
            refresh()
        }
        PhoneCloudWorker.enqueue(context, account.accountId)
    }

    fun audioRemoved(volume: String) = synchronized(lock) {
        if (!current()) return@synchronized
        for (record in refresh()) {
            if (record.copies.none { it.id == volume && !it.summary }) continue
            change(record.id) { row ->
                val remaining = row.copies.filterNot { it.id == volume && !it.summary }
                row.copy(copies = remaining, audioPartial = remaining.any { !it.summary })
            }
            manifest(record.id, volume).delete()
            payload(record.id, volume).delete()
            if (record.deleting) removeLocal(record.id)
        }
        check(!removingAudio(volume) || deletion(volume).delete())
        refresh()
    }

    fun open(id: String, language: String, start: Long, requestedGrant: String?): PhoneCapture = synchronized(lock) {
        check(current() && language in PhoneSpeech.languages)
        check(root.isDirectory || root.mkdirs())
        check(root.usableSpace > RESERVE)
        val zone = java.util.TimeZone.getDefault().id.takeIf { it in java.time.ZoneId.getAvailableZoneIds() } ?: "UTC"
        val grant = requestedGrant?.takeIf { runCatching { policy().grant }.onFailure { reportStorageFailure() }.getOrNull() == it }
        val record = PhoneRewind(id, start, zone, language, incremental = true, note = grant?.let { PhoneNote(it) })
        check(data(id).mkdirs())
        save(record)
        active += id
        publish(record)
        PhoneCapture(data(id), record) {
            val saved = change(id) { row ->
                if (row.stage == PhoneStage.CAPTURING) row.copy(count = row.count + 1) else row
            }
            if (saved != null) PhoneRewindWorker.live(this, id)
        }
    }

    fun finish(id: String, end: Long, reason: RewindStop, gap: Boolean) = synchronized(lock) {
        active.remove(id)
        val record = read(id) ?: return@synchronized
        val done = record.copy(end = maxOf(end, record.start + 1), stoppedBy = reason.name,
            stage = PhoneStage.REPAIR, hadGap = gap)
        save(done)
        publish(done)
        if (done.note?.upload == true && current()) PhoneNotesWorker.enqueue(this, append = true)
    }

    fun interrupted(id: String): Boolean = synchronized(lock) { id !in active }

    fun clips(id: String, includeGaps: Boolean = false): List<PhoneClip> = checkNotNull(data(id).listFiles())
        .filter { it.extension == "m4a" || it.extension == "wav" || includeGaps && it.extension == "gap" }.map { file ->
            val (time, key, duration) = file.nameWithoutExtension.split('_')
            val start = time.toLong()
            PhoneClip(checkedId(key), start, start + duration.toLong(), file)
        }.sortedBy { it.start }

    fun playlist(record: PhoneRewind): RewindAudioPlaylist {
        check(current() && read(record.id)?.deleting == false)
        return RewindAudioPlaylist(record.id, "9999-12-31T23:59:59.000Z", clips(record.id).map { it.segment() })
    }

    fun repair(id: String): PhoneRewind? {
        val before = read(id) ?: return null
        if (before.deleting || !interrupted(id) || before.stage !in setOf(PhoneStage.CAPTURING, PhoneStage.REPAIR)) return before
        val files = checkNotNull(data(id).listFiles())
        var incomplete = false
        for (raw in files.filter { it.extension == "pcm" }) {
            if (!current()) return null
            try { sealPcm(raw) } catch (_: Exception) { incomplete = true }
        }
        val parts = clips(id, includeGaps = true)
        val audioCount = parts.count { !it.missing }
        val end = maxOf(before.end ?: 0, parts.maxOfOrNull { it.end } ?: 0, before.start + 1)
        return change(id) { record ->
            if (record.deleting || record.stage != before.stage) record
            else record.copy(end = end, stoppedBy = record.stoppedBy ?: RewindStop.DESTROYED.name,
                stage = when {
                    incomplete -> PhoneStage.REPAIR
                    audioCount == 0 -> PhoneStage.EMPTY
                    else -> PhoneStage.PENDING
                }, count = audioCount, hadGap = record.hadGap || audioCount < parts.size)
        }
    }

    fun removeLocal(id: String): Unit = synchronized(lock) {
        val record = read(id) ?: return@synchronized
        if (!current() || !record.deleting || id in active) return@synchronized
        check(!data(id).exists() || data(id).deleteRecursively())
        if (record.copies.isEmpty()) {
            check(folder(id).deleteRecursively())
            refresh()
        }
    }

    companion object {
        val shelf = MutableStateFlow(PhoneShelf())
        val lock = Any()
        private val active = mutableSetOf<String>()
        const val RESERVE = 64L * 1024 * 1024

        fun erase(context: Context, accountId: String) = synchronized(lock) {
            val dir = File(File(context.noBackupFilesDir, "phone-rewinds"), sha256(accountId.toByteArray()))
            check(!dir.exists() || dir.deleteRecursively())
            if (shelf.value.owner == accountId) shelf.value = PhoneShelf()
        }
    }
}

internal class PhoneCapture(private val dir: File, val record: PhoneRewind, onSealed: () -> Unit) {
    private var raw: File? = null
    private var output: FileOutputStream? = null
    private var samples = 0
    private var nextMs = record.start
    private var nextSync = 0
    private val buffer = ByteBuffer.allocate(1024).order(ByteOrder.LITTLE_ENDIAN)
    private val queue = Channel<File>(Channel.UNLIMITED)
    private val encoder = NativeBridge.scope.launch {
        for (file in queue) {
            try {
                val audio = file.length() >= 2
                sealPcm(file)
                if (audio) onSealed()
            } catch (_: Exception) { }
        }
    }
    @Volatile var failure: RewindStop? = null
    @Volatile var gap = false
        private set
    private var mutedSamples = 0L

    fun silenced(size: Int) {
        gap = true
        if (mutedSamples == 0L) {
            cut()
            nextMs = maxOf(nextMs, System.currentTimeMillis() - size / 16)
        }
        mutedSamples += size
    }

    private fun endGap() {
        if (mutedSamples == 0L) return
        val duration = (mutedSamples + 15) / 16
        val marker = File(dir, "${nextMs}_${phoneId()}_$duration.gap")
        atomicWrite(marker, byteArrayOf())
        nextMs += duration
        mutedSamples = 0L
    }

    fun write(frame: ShortArray, size: Int) {
        if (output == null) {
            endGap()
            check(dir.usableSpace > PhoneRewindStore.RESERVE)
            val start = maxOf(nextMs, System.currentTimeMillis() - size / 16)
            raw = File(dir, "${start}_${phoneId()}.pcm")
            nextMs = start
            output = FileOutputStream(checkNotNull(raw))
            nextSync = 16_000
        }
        val file = checkNotNull(output)
        buffer.clear()
        buffer.asShortBuffer().put(frame, 0, size)
        file.write(buffer.array(), 0, size * 2)
        samples += size
        if (samples >= nextSync) {
            file.fd.sync()
            nextSync += 16_000
            check(dir.usableSpace > PhoneRewindStore.RESERVE)
        }
        if (samples >= 28 * 16_000) cut()
    }

    fun cut() {
        endGap()
        val file = output ?: return
        output = null
        try { file.use { it.fd.sync() } }
        finally {
            queue.trySend(checkNotNull(raw))
            nextMs += (samples + 15) / 16
            samples = 0
            raw = null
        }
    }

    suspend fun drain() {
        queue.close()
        encoder.join()
    }
}

private fun sealPcm(raw: File) {
    val size = raw.length() / 2 * 2
    if (size == 0L) { raw.delete(); return }
    require(size <= 960_000)
    val base = File(raw.parentFile, raw.nameWithoutExtension + "_" + (size + 31) / 32)
    val aac = File(base.path + ".m4a")
    val wave = File(base.path + ".wav")
    if (!aac.isFile && !wave.isFile) {
        val pcm = raw.readBytes().copyOf(size.toInt())
        val compressed = try {
            AacSpeechEncoder.encode(pcm, File(base.path + ".encoding"))
        } catch (_: Exception) {
            null
        } catch (_: LinkageError) {
            null
        }
        val encoded = compressed?.takeIf { it.size in 1..1_048_576 }
        val bytes = encoded ?: run {
            val wav = ByteBuffer.allocate(44 + pcm.size).order(ByteOrder.LITTLE_ENDIAN)
            wav.put("RIFF".toByteArray()).putInt(36 + pcm.size).put("WAVEfmt ".toByteArray())
                .putInt(16).putShort(1).putShort(1).putInt(16_000).putInt(32_000).putShort(2).putShort(16)
                .put("data".toByteArray()).putInt(pcm.size).put(pcm)
            wav.array()
        }
        synchronized(PhoneRewindStore.lock) {
            if (!raw.isFile) return
            atomicWrite(if (encoded != null) aac else wave, bytes)
        }
    }
    check(raw.delete())
}

package ai.impo.nativebridge

import ai.impo.client.*
import android.content.Context
import android.os.SystemClock
import androidx.work.*
import java.io.File
import java.util.UUID
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString

@Serializable internal data class NotePolicy(
    val grant: String? = null,
    val request: String? = null,
    val revoke: String? = null,
    val localOnly: Boolean = false,
    val unavailable: Boolean = false,
    val deletes: Set<String> = emptySet(),
    val removed: Set<String> = emptySet(),
)

@Serializable internal data class PhoneNote(
    val grant: String,
    val registered: Boolean = false,
    val sent: Set<String> = emptySet(),
    val reserved: Map<String, Int> = emptyMap(),
    val ended: Boolean = false,
    val stopped: Boolean = false,
    val waiting: Boolean = false,
) {
    val upload get() = !ended && !stopped
}

internal fun PhoneRewindStore.chooseNotes(enable: Boolean) {
    updatePolicy {
        if (enable) {
            check(it.revoke == null && it.grant == null)
            it.copy(request = it.request ?: phoneId(), localOnly = false)
        } else {
            it.copy(grant = null, request = null, revoke = it.revoke ?: it.grant ?: it.request, localOnly = true)
        }
    }
    PhoneNotesWorker.enqueue(this, replace = true)
}

internal fun PhoneRewindStore.removeNote(id: String) {
    require(UUID.fromString(id).toString() == id)
    updatePolicy { it.copy(deletes = it.deletes + id, removed = it.removed + id) }
    PhoneNotesWorker.enqueue(this, replace = true)
    stopNote(id)
}

private fun PhoneRewindStore.stopNote(id: String) {
    change(id) { it.copy(note = it.note?.copy(stopped = true, waiting = false)) }
}

internal fun PhoneRewindStore.noteGone(id: String) {
    updatePolicy { it.copy(removed = it.removed + id) }
    stopNote(id)
}

private fun PhoneRewindStore.activeNote(record: PhoneRewind, policy: NotePolicy): Boolean =
    current() && !record.deleting && record.id !in policy.removed &&
        record.note?.let { it.upload && it.grant == policy.grant } == true

private fun PhoneRewindStore.due(record: PhoneRewind): Long? {
    val note = record.note ?: return null
    if (record.end != null) return 0
    var oldest = Long.MAX_VALUE
    var length = 0
    for (clip in clips(record.id)) {
        if (clip.id in note.sent) continue
        val file = clip.textFile(record.transcript)
        if (!file.isFile || file.length() == 0L) continue
        oldest = minOf(oldest, file.lastModified())
        length += file.readText().length
        if (length >= 500) return 0
    }
    if (oldest == Long.MAX_VALUE) return null
    val deadline = oldest + 60_000
    return if (deadline <= System.currentTimeMillis()) 0 else deadline
}

@Serializable private data class NoteBatch(
    val parts: List<DeviceNotePart>,
    val reserved: Map<String, Int>,
)

private fun PhoneRewindStore.nextParts(record: PhoneRewind, note: PhoneNote): NoteBatch {
    val pending = File(data(record.id), "note.pending")
    if (pending.isFile) {
        val batch = ProtocolJson.decodeFromString<NoteBatch>(pending.readText())
        if (batch.parts.none { it.partId in note.sent }) return batch
        check(batch.parts.all { it.partId in note.sent })
    }
    val parts = mutableListOf<DeviceNotePart>()
    val reserved = note.reserved.toMutableMap()
    var sequence = note.sent.size + reserved.size
    var units = 0
    outer@ for (clip in clips(record.id, includeGaps = true)) {
        if (clip.id in note.sent) continue
        if (clip.missing) {
            if (parts.size == 64) break
            parts += DeviceNotePart(clip.id, ++sequence, phoneTime(clip.start), phoneTime(clip.end), "", failed = true)
            continue
        }
        val file = clip.textFile(record.transcript)
        if (!file.isFile) {
            reserved.getOrPut(clip.id) { ++sequence }
            continue
        }
        val text = file.readText()
        var offset = 0
        do {
            var end = minOf(text.length, offset + 40_000)
            if (end < text.length && text[end - 1].isHighSurrogate()) end--
            val id = if (end == text.length) clip.id else UUID.nameUUIDFromBytes((clip.id + "-" + offset).toByteArray()).toString()
            if (id !in note.sent) {
                units += end - offset
                if (parts.size == 64 || units > 160_000) break@outer
                val duration = clip.end - clip.start
                val startAt = clip.start + duration * offset / maxOf(text.length, 1)
                val endAt = if (end == text.length) clip.end else maxOf(startAt + 1, clip.start + duration * end / text.length)
                val number = reserved.remove(clip.id) ?: ++sequence
                parts += DeviceNotePart(id, number, phoneTime(startAt), phoneTime(endAt), text.substring(offset, end))
            }
            offset = end
        } while (offset < text.length)
    }
    val batch = NoteBatch(parts, reserved)
    if (parts.isNotEmpty()) synchronized(PhoneRewindStore.lock) {
        check(activeNote(checkNotNull(read(record.id)), policy()))
        atomicWrite(pending, ProtocolJson.encodeToString(batch).toByteArray())
    }
    return batch
}

private class NotesTransfer(private val store: PhoneRewindStore) {
    private val api = store.account.api
    private val deadline = SystemClock.elapsedRealtime() + 360_000L
    private var retry = false

    private suspend fun syncPolicy(): NotePolicy {
        val before = store.policy()
        before.revoke?.let { id ->
            api.disableNotes(id)
            store.updatePolicy { if (it.revoke == id) it.copy(revoke = null) else it }
        }
        for (id in before.deletes) {
            if (!store.current() || SystemClock.elapsedRealtime() >= deadline) {
                retry = true
                break
            }
            try {
                api.removeNote(id)
                store.updatePolicy { it.copy(deletes = it.deletes - id) }
            } catch (failure: Exception) {
                currentCoroutineContext().ensureActive()
                if (failure is ApiException && failure.statusCode == 429) throw failure
                retry = true
            }
        }
        val expected = store.policy()
        if (!store.current()) throw AccountChangedException()
        val profile = api.profile()
        if (!profile.deviceNotes) {
            retry = retry || expected.grant != null || expected.request != null
            return store.updatePolicy { it.copy(unavailable = true) }
        }
        if (profile.aiConsent != true) {
            return store.updatePolicy {
                if (it != expected) it else it.copy(grant = null, request = null, unavailable = false)
            }
        }
        if (expected.localOnly || expected.revoke != null)
            return store.updatePolicy { it.copy(unavailable = false) }
        if (!store.current()) throw AccountChangedException()
        val request = expected.request
        val remote = if (request == null) api.notesConsent() else try {
            api.enableNotes(request).also { check(it.grantId == request) }
        } catch (failure: ApiException) {
            if (failure.statusCode !in setOf(403, 409, 410)) throw failure
            api.notesConsent()
        }
        val grant = remote.grantId?.also {
            require(UUID.fromString(it).toString() == it && remote.grantedAt != null)
        }
        return store.updatePolicy {
            if (it != expected) it else it.copy(grant = grant, request = null, unavailable = false)
        }
    }

    private suspend fun transfer(record: PhoneRewind) {
        val id = record.id
        fun active() = store.read(id)?.takeIf { store.activeNote(it, store.policy()) }
        fun update(transform: (PhoneNote) -> PhoneNote) = store.change(id) {
            if (store.activeNote(it, store.policy())) it.copy(note = transform(checkNotNull(it.note))) else it
        }
        while (store.current()) {
            currentCoroutineContext().ensureActive()
            if (SystemClock.elapsedRealtime() >= deadline) { retry = true; return }
            val row = active() ?: return
            val note = checkNotNull(row.note)
            val batch = store.nextParts(row, note)
            val parts = batch.parts
            val finished = row.end != null && row.stage in setOf(PhoneStage.EMPTY, PhoneStage.READY, PhoneStage.SILENT) &&
                row.count == row.processed
            if (parts.isEmpty() && !finished) return
            if (!note.registered) {
                if (active() == null) return
                api.registerNote(id, note.grant, phoneTime(row.start), row.zone)
                update { it.copy(registered = true) }
            }
            if (active() == null) return
            if (parts.isEmpty()) {
                val clips = store.clips(id, includeGaps = true)
                check(note.reserved.isEmpty() && clips.count { !it.missing } == row.count && clips.all { it.id in note.sent })
                api.endNote(id, note.grant, phoneTime(checkNotNull(row.end)), note.sent.size)
                update { it.copy(ended = true, waiting = false, sent = emptySet()) }
                return
            }
            api.sendNoteParts(id, note.grant, parts)
            update { it.copy(sent = it.sent + parts.map(DeviceNotePart::partId), reserved = batch.reserved, waiting = false) }
            File(store.data(id), "note.pending").delete()
            delay(250)
        }
    }

    suspend fun run(): Boolean {
        val policy = syncPolicy()
        if (policy.unavailable) return !retry
        for (record in store.refresh()) {
            if (!store.current()) return true
            if (SystemClock.elapsedRealtime() >= deadline) return false
            if (record.note?.upload != true || record.deleting) continue
            if (!store.activeNote(record, store.policy())) {
                store.stopNote(record.id)
                continue
            }
            try {
                val due = store.due(record) ?: continue
                if (due > 0) PhoneNotesWorker.timer(store, due) else transfer(record)
            } catch (failure: Exception) {
                currentCoroutineContext().ensureActive()
                if (failure is ApiException && failure.statusCode in setOf(400, 403, 409, 410, 413, 422)) {
                    store.stopNote(record.id)
                } else {
                    retry = true
                    store.change(record.id) { it.copy(note = it.note?.copy(waiting = true)) }
                    if (failure is ApiException && (failure.statusCode == 429 || failure.statusCode >= 500)) break
                }
            }
        }
        return !retry
    }
}

class PhoneNotesWorker(context: Context, parameters: WorkerParameters) : CoroutineWorker(context, parameters) {
    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        val account = NativeBridge.account()?.takeIf { sha256(it.accountId.toByteArray()) == inputData.getString("owner") }
            ?: return@withContext Result.success()
        val store = PhoneRewindStore(applicationContext, account)
        try {
            serial.withLock {
                if (!store.current() || NotesTransfer(store).run()) Result.success() else Result.retry()
            }
        } catch (_: Exception) {
            currentCoroutineContext().ensureActive()
            Result.retry()
        }
    }

    companion object {
        private val serial = Mutex()
        private fun name(id: String) = "phone-notes-" + sha256(id.toByteArray())

        internal fun finalized(store: PhoneRewindStore, id: String) {
            try {
                val record = store.read(id) ?: return
                if (!store.activeNote(record, store.policy())) return
                val due = store.due(record) ?: return
                if (due == 0L) enqueue(store) else timer(store, due)
            } catch (_: Exception) {
                store.reportStorageFailure()
            }
        }

        internal fun timer(store: PhoneRewindStore, deadline: Long) = schedule(store, deadline, ExistingWorkPolicy.KEEP)

        internal fun enqueue(store: PhoneRewindStore, replace: Boolean = false, append: Boolean = false) =
            schedule(store, 0, when {
                replace -> ExistingWorkPolicy.REPLACE
                append -> ExistingWorkPolicy.APPEND_OR_REPLACE
                else -> ExistingWorkPolicy.KEEP
            })

        private fun schedule(store: PhoneRewindStore, deadline: Long, policy: ExistingWorkPolicy) {
            if (!store.current()) return
            val id = store.account.accountId
            val job = OneTimeWorkRequestBuilder<PhoneNotesWorker>()
                .setInputData(workDataOf("owner" to sha256(id.toByteArray())))
                .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
                .addTag(name(id))
                .setInitialDelay((deadline - System.currentTimeMillis()).coerceIn(0L, 60_000L), TimeUnit.MILLISECONDS)
                .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS).build()
            val key = if (deadline > 0) name(id) + "-" + deadline else name(id)
            WorkManager.getInstance(store.application).enqueueUniqueWork(key, policy, job)
        }

        internal fun cancel(context: Context, id: String) {
            WorkManager.getInstance(context).cancelAllWorkByTag(name(id))
        }
    }
}

package ai.impo.nativebridge

import ai.impo.client.*
import android.content.Context
import android.os.SystemClock
import androidx.work.*
import java.io.File
import java.io.IOException
import java.util.Base64
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString

@Serializable private data class AuthorizedClip(
    val localId: String, val segmentId: String, val part: DeviceRewindPart, val text: String?,
)

private fun PhoneRewindStore.authorize(record: PhoneRewind, summary: Boolean) {
    check(record.canShare && record.copies.none { it.summary == summary })
    if (summary) check(record.stage == PhoneStage.READY)
    val clips = clips(record.id)
    check(clips.size == record.count)
    val volumes = mutableListOf<PhoneCopy>()
    val items = mutableListOf<AuthorizedClip>()
    var characters = 0
    var first = 0
    fun seal() {
        if (items.isEmpty()) return
        val volume = PhoneCopy(phoneId(), summary, first, items.size, series = record.summaries.size)
        val bytes = ProtocolJson.encodeToString(items.toList()).toByteArray()
        synchronized(PhoneRewindStore.lock) {
            check(current() && read(record.id)?.deleting == false)
            atomicWrite(manifest(record.id, volume.id), bytes)
        }
        volumes += volume
        first += items.size
        items.clear()
        characters = 0
    }
    for (clip in clips) {
        val text = if (summary) clip.textFile(record.transcript).readText() else null
        val length = text?.length ?: 0
        require(length <= 40_000)
        if (items.size >= 4000 || characters + length > 900_000) seal()
        items += AuthorizedClip(clip.id, phoneId(),
            DeviceRewindPart(phoneId(), items.size + 1, phoneTime(clip.start), phoneTime(clip.end)), text)
        characters += length
    }
    seal()
    checkNotNull(change(record.id) { current ->
        check(current.canShare && current.copies.none { it.summary == summary })
        if (summary) check(current.transcript == record.transcript && current.stage == PhoneStage.READY)
        current.copy(copies = current.copies + volumes, audioPartial = summary && current.audioPartial)
    })
}

internal enum class PhoneAction { SUMMARY, AUDIO, REMOVE_SUMMARY, REMOVE_AUDIO, DELETE, DELETE_LOCAL, RETRY_CLOUD, RETRY_LOCAL, RESTORE }

internal class UnconfirmedPhoneAudio : Exception()

internal suspend fun PhoneRewindStore.act(context: Context, id: String, action: PhoneAction, language: String) {
    val record = checkNotNull(read(id))
    check(current() && record.end != null)
    when (action) {
        PhoneAction.DELETE_LOCAL -> {
            if (!record.canKeepSyncedAudio) throw UnconfirmedPhoneAudio()
            for (copy in record.copies) {
                if (!current() || removingAudio(copy.id)) throw UnconfirmedPhoneAudio()
                val session = try {
                    account.api.echoSession(copy.id)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    throw UnconfirmedPhoneAudio()
                }
                if (session.id != copy.id || session.transcriptionRoute != "device" || !session.deviceAudio ||
                    session.deviceSummary || !session.audioAvailable || session.status != "empty" ||
                    session.recordingCount != copy.count) throw UnconfirmedPhoneAudio()
            }
            currentCoroutineContext().ensureActive()
            change(id) {
                if (it != record || it.copies.any { copy -> removingAudio(copy.id) }) throw UnconfirmedPhoneAudio()
                it.copy(deleting = true, copies = emptyList())
            } ?: return
            PhoneRewindWorker.enqueue(context, account.accountId)
            removeLocal(id)
            return
        }
        PhoneAction.RESTORE -> {
            val restored = change(id) {
                check(!it.deleting && !it.work && it.copies.none { copy -> copy.summary })
                val old = checkNotNull(it.previous)
                it.copy(language = old.language, revision = old.revision, previous = null,
                    processed = it.count, stage = PhoneStage.READY)
            }
            if (restored != null && record.transcript != restored.transcript)
                clips(id).forEach { it.textFile(record.transcript).delete() }
            return
        }
        PhoneAction.RETRY_LOCAL -> {
            check(language in PhoneSpeech.languages)
            val next = change(id) {
                check(!it.deleting && !it.work && it.copies.none { copy -> copy.summary })
                val restart = it.language != language || it.stage in setOf(PhoneStage.SILENT, PhoneStage.READY)
                it.copy(language = language, processed = if (restart) 0 else it.processed,
                    revision = if (restart) phoneId() else it.revision,
                    previous = if (it.stage == PhoneStage.READY) it.transcript else it.previous,
                    stage = if (it.stage == PhoneStage.REPAIR) PhoneStage.REPAIR else PhoneStage.PENDING)
            }
            PhoneRewindWorker.enqueue(context, account.accountId)
            if (next != null && record.transcript != next.transcript && record.transcript != next.previous)
                clips(id).forEach { it.textFile(record.transcript).delete() }
            return
        }
        PhoneAction.AUDIO, PhoneAction.SUMMARY -> authorize(record, action == PhoneAction.SUMMARY)
        PhoneAction.DELETE, PhoneAction.REMOVE_AUDIO, PhoneAction.REMOVE_SUMMARY -> {
            val delete = action == PhoneAction.DELETE
            val summary = action == PhoneAction.REMOVE_SUMMARY
            val marked = change(id) {
                it.copy(deleting = it.deleting || delete, copies = it.copies.mapNotNull { copy ->
                    when {
                        !delete && copy.summary != summary -> copy
                        !copy.attempted -> null
                        else -> copy.copy(stage = CopyStage.REMOVING)
                    }
                })
            } ?: return
            if (delete) {
                PhoneRewindWorker.enqueue(context, account.accountId)
                if (marked.copies.isNotEmpty()) PhoneCloudWorker.enqueue(context, account.accountId)
                removeLocal(id)
                return
            }
            record.copies.filter { it.summary == summary }.forEach {
                manifest(id, it.id).delete()
                payload(id, it.id).delete()
            }
        }
        PhoneAction.RETRY_CLOUD -> Unit
    }
    PhoneCloudWorker.enqueue(context, account.accountId)
}

private class GrantWithdrawn : Exception()

private class PhoneTransfer(private val store: PhoneRewindStore, private val record: PhoneRewind, private val grant: PhoneCopy) {
    private val api = store.account.api
    private val id = record.id
    private val volume = grant.id
    private val manifest = store.manifest(id, volume)
    private val pending = store.payload(id, volume)

    private fun authorized(): PhoneCopy {
        if (!store.current() || !grant.summary && store.removingAudio(volume)) throw GrantWithdrawn()
        val current = store.read(id) ?: throw GrantWithdrawn()
        return current.copies.firstOrNull { it.id == volume && it.pending && !it.removing && !current.deleting }
            ?: throw GrantWithdrawn()
    }

    private fun update(fn: (PhoneCopy) -> PhoneCopy) {
        store.change(id) { row ->
            row.copy(copies = row.copies.map { if (it.id == volume && !it.removing && !row.deleting) fn(it) else it })
        }
    }

    private fun checked(session: EchoSession): EchoSession {
        if (session.id != volume || session.transcriptionRoute != "device" ||
            session.deviceSummary != grant.summary || session.deviceAudio == grant.summary)
            throw ProtocolException("Unexpected Rewind authorization")
        return session
    }

    private suspend fun remove() {
        if (!store.current()) return
        api.revokePhoneRewind(volume, grant.summary)
        store.change(id) { row -> row.copy(copies = row.copies.filterNot { it.id == volume }) }
        manifest.delete()
        pending.delete()
        if (store.read(id)?.deleting == true) store.removeLocal(id)
    }

    private fun uploadBody(item: AuthorizedClip, file: PhoneClip): SealedAudioUpload {
        val owner = store.account.accountId
        val part = item.part
        if (pending.exists()) {
            val old = SealedAudioUpload.restore(owner, pending.readBytes())
            val batch = old.manifest.batch
            check(batch.sessionId == volume && batch.streamId == volume)
            if (batch.batchId == part.partId) {
                check(batch.sequence == part.sequence && batch.items.single().segmentId == item.segmentId &&
                    batch.items.single().locations == null)
                return old
            }
            check(batch.sequence < part.sequence)
        }
        require(file.id == item.localId && file.file.length() in 1L..1_048_576L)
        val audio = AudioItem(item.segmentId, part.startedAt, part.endedAt, file.mime,
            Base64.getEncoder().encodeToString(file.file.readBytes()))
        val upload = SealedAudioUpload.create(owner, SealedBatch(part.partId, volume, part.sequence, volume, listOf(audio)))
        synchronized(PhoneRewindStore.lock) {
            authorized()
            atomicWrite(pending, upload.bytes)
        }
        return upload
    }

    private suspend fun audio(item: AuthorizedClip, file: PhoneClip) {
        val upload = uploadBody(item, file)
        authorized()
        val ticket = api.preparePhoneAudio(upload.manifest)
        val receipt = when (ticket.status) {
            "accepted" -> checkNotNull(ticket.receipt)
            "upload", "uploaded" -> {
                if (ticket.status == "upload") {
                    authorized()
                    api.uploadAudio(ticket, upload.bytes)
                }
                authorized()
                api.completePhoneAudio(item.part.partId)
            }
            else -> throw ProtocolException("Unknown device upload status")
        }
        upload.validateMatchingReceipt(receipt)
    }

    private suspend fun send(deadline: Long) {
        authorized()
        val profile = api.profile()
        if (!profile.deviceTranscription) {
            update { it.copy(stage = CopyStage.UNSUPPORTED) }
            return
        }
        if (grant.summary && profile.aiConsent != true) {
            update { it.copy(stage = CopyStage.FAILED, consentRequired = true) }
            return
        }
        val parts = ProtocolJson.decodeFromString<List<AuthorizedClip>>(manifest.readText())
        check(parts.size == grant.count)
        val start = if (grant.first == 0) phoneTime(record.start) else parts.first().part.startedAt
        val end = if (grant.first + grant.count == record.count) phoneTime(checkNotNull(record.end)) else parts.last().part.endedAt
        if (!grant.registered) {
            update { it.copy(attempted = true, stage = CopyStage.PENDING) }
            authorized()
            checked(api.registerPhoneRewind(volume, start, end, record.zone, grant.summary))
            authorized()
            val timed = record.stoppedBy == RewindStop.LENGTH.name && grant.first + grant.count == record.count
            checked(api.endPhoneRewind(volume, end, parts.map { it.part }, timed))
            update { it.copy(registered = true) }
        }
        val clips = if (!grant.summary) store.clips(id) else emptyList()
        for (index in grant.sent until parts.size) {
            currentCoroutineContext().ensureActive()
            if (SystemClock.elapsedRealtime() >= deadline) return
            val item = parts[index]
            authorized()
            if (grant.summary) api.submitPhoneTranscript(volume, item.part, item.segmentId, record.language, checkNotNull(item.text))
            else audio(item, clips[grant.first + index])
            update { it.copy(stage = CopyStage.PENDING, sent = index + 1) }
            if (!grant.summary) pending.delete()
        }
        if (grant.summary && grant.sent != grant.count) delay(3000)
        for (wait in listOf(6000L, 12000L, 0L)) {
            authorized()
            val session = checked(api.echoSession(volume))
            when (session.status) {
                "recording", "ended", "summarizing" -> {
                    update { it.copy(stage = CopyStage.WAITING) }
                    if (wait == 0L || SystemClock.elapsedRealtime() + wait >= deadline) return
                    delay(wait)
                }
                "empty", "summarized" -> {
                    if (grant.summary) {
                        check(session.transcriptionIncomplete != true)
                        val text = if (session.status == "empty") {
                            check(parts.all { it.text.isNullOrBlank() })
                            ""
                        } else checkNotNull(session.summary).also { check(it.isNotBlank()) }
                        val result = listOfNotNull(session.title, text).joinToString("\n\n")
                        synchronized(PhoneRewindStore.lock) {
                            authorized()
                            atomicWrite(store.summary(id, volume), result.toByteArray())
                            store.change(id) { row ->
                                val saved = PhoneSummary(volume, grant.series, grant.first)
                                row.copy(summaries = (row.summaries + saved).distinctBy { it.id }
                                    .sortedWith(compareBy({ it.series }, { it.first })),
                                    copies = row.copies.map { if (it.id == volume) it.copy(stage = CopyStage.CLEANING) else it })
                            }
                        }
                        remove()
                    } else {
                        check(session.audioAvailable && session.recordingCount == grant.count)
                        update { it.copy(stage = CopyStage.SYNCED) }
                        manifest.delete()
                    }
                    return
                }
                else -> {
                    update { it.copy(stage = CopyStage.FAILED) }
                    return
                }
            }
        }
    }

    suspend fun run(deadline: Long) {
        try {
            if (grant.removing) remove() else send(deadline)
        } catch (_: GrantWithdrawn) {
            return
        } catch (failure: Exception) {
            currentCoroutineContext().ensureActive()
            if (!store.current() || grant.removing) return
            val retry = when (failure) {
                is ApiException -> failure.retryable || failure.code in setOf("upload_incomplete", "upload_http_error") ||
                    failure.statusCode in setOf(401, 408, 425, 429) || failure.statusCode >= 500
                is ProtocolException -> false
                else -> failure is IOException
            }
            update { it.copy(stage = if (retry) CopyStage.WAITING else CopyStage.FAILED,
                consentRequired = failure is ApiException && failure.code == "ai_consent_required") }
        }
    }
}

class PhoneCloudWorker(context: Context, parameters: WorkerParameters) : CoroutineWorker(context, parameters) {
    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        val account = NativeBridge.account()?.takeIf { sha256(it.accountId.toByteArray()) == inputData.getString("owner") }
            ?: return@withContext Result.success()
        val store = PhoneRewindStore(applicationContext, account)
        try {
            serial.withLock {
                val deadline = SystemClock.elapsedRealtime() + 360_000L
                for (volume in store.audioDeletes()) {
                    if (!store.current() || SystemClock.elapsedRealtime() >= deadline) break
                    try {
                        account.api.revokePhoneRewind(volume, summary = false)
                        store.audioRemoved(volume)
                    } catch (_: Exception) {
                        currentCoroutineContext().ensureActive()
                    }
                }
                val pending = store.refresh().flatMap { record ->
                    record.copies.filter { it.pending }.map { copy -> record to copy }
                }.sortedByDescending { it.second.removing }
                for ((record, grant) in pending) {
                    if (!store.current() || SystemClock.elapsedRealtime() >= deadline) break
                    PhoneTransfer(store, record, grant).run(deadline)
                }
                when {
                    !store.current() || store.audioDeletes().isEmpty() && store.refresh().none { row -> row.copies.any { it.pending } } -> Result.success()
                    SystemClock.elapsedRealtime() >= deadline -> {
                        enqueue(applicationContext, account.accountId, continueWork = true)
                        Result.success()
                    }
                    else -> Result.retry()
                }
            }
        } catch (_: Exception) {
            currentCoroutineContext().ensureActive()
            Result.retry()
        }
    }

    companion object {
        private val serial = Mutex()
        private fun name(accountId: String) = "phone-cloud-" + sha256(accountId.toByteArray())
        fun enqueue(context: Context, accountId: String, continueWork: Boolean = false) {
            val request = OneTimeWorkRequestBuilder<PhoneCloudWorker>()
                .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
                .setInputData(workDataOf("owner" to sha256(accountId.toByteArray())))
                .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS).build()
            WorkManager.getInstance(context).enqueueUniqueWork(name(accountId),
                if (continueWork) ExistingWorkPolicy.APPEND_OR_REPLACE else ExistingWorkPolicy.REPLACE, request)
        }
        fun cancel(context: Context, accountId: String) {
            WorkManager.getInstance(context).cancelUniqueWork(name(accountId))
        }
    }
}

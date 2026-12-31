package ai.impo.nativebridge

import android.content.Context
import android.os.SystemClock
import androidx.work.*
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

class PhoneRewindWorker(context: Context, parameters: WorkerParameters) : CoroutineWorker(context, parameters) {
    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        val token = inputData.getString(OWNER) ?: return@withContext Result.failure()
        val account = NativeBridge.account()?.takeIf { sha256(it.accountId.toByteArray()) == token }
            ?: return@withContext Result.success()
        val store = PhoneRewindStore(applicationContext, account)
        var retryStorage = false
        try {
            serial.withLock {
                val deadline = SystemClock.elapsedRealtime() + 360_000L
                val rows = store.refresh()
                val pending = mutableListOf<PhoneRewind>()
                for (item in rows) {
                    if (!store.current()) break
                    try {
                        if (item.deleting) store.removeLocal(item.id)
                        else store.repair(item.id)?.let {
                            if (it.work) pending.add(it)
                            if (it.stage == PhoneStage.EMPTY && it.note?.upload == true) PhoneNotesWorker.enqueue(store, append = true)
                        }
                    } catch (_: Exception) {
                        currentCoroutineContext().ensureActive()
                        retryStorage = true
                    }
                }
                for (record in pending) {
                    if (!store.current()) break
                    try {
                        if (!transcribe(store, record, deadline)) {
                            enqueue(applicationContext, account.accountId)
                            break
                        }
                    } catch (_: Exception) {
                        currentCoroutineContext().ensureActive()
                        store.change(record.id) {
                            if (it.work && !it.deleting && it.transcript == record.transcript)
                                it.copy(stage = PhoneStage.FAILED) else it
                        }
                    }
                }
            }
            if (retryStorage && store.current()) {
                store.reportStorageFailure()
                Result.retry()
            } else Result.success()
        } catch (_: Exception) {
            currentCoroutineContext().ensureActive()
            store.reportStorageFailure()
            Result.retry()
        } catch (_: LinkageError) {
            Result.failure()
        }
    }

    companion object {
        private const val OWNER = "owner"
        private val serial = Mutex()
        private val liveRequests = mutableSetOf<String>()
        private fun name(accountId: String) = "phone-asr-" + sha256(accountId.toByteArray())

        internal fun languageReady(context: Context, account: NativeAccount, language: String) {
            val store = PhoneRewindStore(context, account)
            NativeBridge.scope.launch {
                try {
                    if (!store.current()) return@launch
                    val rows = store.refresh()
                    var pending = false
                    for (row in rows) {
                        if (!row.incremental || row.deleting || row.language != language) continue
                        if (row.stage == PhoneStage.CAPTURING && row.processed < row.count) live(store, row.id)
                        if (row.stage !in setOf(PhoneStage.MODEL, PhoneStage.UNSUPPORTED)) continue
                        store.change(row.id) {
                            if (!it.deleting && it.stage == row.stage && it.transcript == row.transcript)
                                it.copy(stage = PhoneStage.PENDING) else it
                        }
                        pending = true
                    }
                    if (pending && store.current()) enqueue(store.application, account.accountId)
                } catch (_: Exception) {
                    store.reportStorageFailure()
                }
            }
        }

        internal fun waitingForLive() = synchronized(liveRequests) { liveRequests.isNotEmpty() }

        internal fun live(store: PhoneRewindStore, id: String) {
            if (!synchronized(liveRequests) { liveRequests.add(id) }) return
            NativeBridge.scope.launch {
                try {
                    serial.withLock {
                        synchronized(liveRequests) { liveRequests.remove(id) }
                        if (!store.current()) return@withLock
                        val record = store.read(id) ?: return@withLock
                        if (record.stage == PhoneStage.CAPTURING && !store.interrupted(id))
                            transcribe(store, record, SystemClock.elapsedRealtime() + 180_000L)
                    }
                } catch (_: Exception) {
                    currentCoroutineContext().ensureActive()
                    store.reportStorageFailure()
                }
            }
        }

        fun enqueue(context: Context, accountId: String) {
            val job = OneTimeWorkRequestBuilder<PhoneRewindWorker>()
                .setInputData(workDataOf(OWNER to sha256(accountId.toByteArray())))
                .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS).build()
            WorkManager.getInstance(context).enqueueUniqueWork(name(accountId), ExistingWorkPolicy.APPEND_OR_REPLACE, job)
        }

        fun cancel(context: Context, accountId: String) {
            WorkManager.getInstance(context).cancelUniqueWork(name(accountId))
        }
    }
}

private suspend fun transcribe(store: PhoneRewindStore, record: PhoneRewind, deadline: Long): Boolean {
    val live = record.stage == PhoneStage.CAPTURING
    fun valid(item: PhoneRewind) = (item.work || live && item.stage in setOf(PhoneStage.CAPTURING, PhoneStage.REPAIR)) &&
        !item.deleting && item.transcript == record.transcript
    fun progress(stage: PhoneStage, done: Int = record.processed) = store.change(record.id) {
        when {
            !valid(it) -> it
            live -> it.copy(liveStage = stage, processed = done)
            else -> it.copy(stage = stage, processed = done, liveStage = null)
        }
    }
    val clips = store.clips(record.id).let { if (live) it.take(record.count) else it }
    if (clips.size != record.count || clips.isEmpty()) {
        progress(PhoneStage.FAILED)
        return true
    }
    if (clips.any { !it.textFile(record.transcript).isFile }) when (PhoneSpeech.model(record.language)) {
        SpeechModel.READY -> Unit
        SpeechModel.DOWNLOAD, SpeechModel.INSTALLING -> { progress(PhoneStage.MODEL); return true }
        SpeechModel.UNSUPPORTED -> { progress(PhoneStage.UNSUPPORTED); return true }
        else -> { progress(PhoneStage.FAILED); return true }
    }
    progress(PhoneStage.RUNNING)
    var done = clips.count { it.textFile(record.transcript).isFile }
    var heard = clips.any { it.textFile(record.transcript).length() > 0 }
    var consecutiveFailures = 0
    for (clip in clips) {
        currentCoroutineContext().ensureActive()
        val text = clip.textFile(record.transcript)
        if (text.isFile) continue
        if (!store.current() || store.read(record.id)?.let(::valid) != true) return true
        if (live && store.interrupted(record.id)) return true
        if (SystemClock.elapsedRealtime() >= deadline || !live && PhoneRewindWorker.waitingForLive()) return false
        val transcript = try {
            PhoneSpeech.recognize(record.language, clip.file)
        } catch (_: LinkageError) {
            progress(PhoneStage.UNSUPPORTED, done)
            return true
        } catch (_: Exception) {
            currentCoroutineContext().ensureActive()
            if (++consecutiveFailures >= 3 && !live) break
            continue
        }
        consecutiveFailures = 0
        synchronized(PhoneRewindStore.lock) {
            if (!store.current() || store.read(record.id)?.let(::valid) != true) return true
            atomicWrite(text, transcript.toByteArray())
            done++
            if (transcript.isNotBlank()) heard = true
            progress(PhoneStage.RUNNING, done)
        }
        if (record.note?.upload == true) PhoneNotesWorker.finalized(store, record.id)
    }
    if (live) {
        if (done != clips.size) progress(PhoneStage.FAILED, done)
        return true
    }
    val stage = when {
        done != record.count -> PhoneStage.FAILED
        heard -> PhoneStage.READY
        else -> PhoneStage.SILENT
    }
    val saved = store.change(record.id) {
        if (!valid(it)) it else it.copy(stage = stage, processed = done,
            previous = it.previous.takeUnless { stage == PhoneStage.READY })
    }
    if (saved?.note?.upload == true) PhoneNotesWorker.enqueue(store, append = true)
    return true
}

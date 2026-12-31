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
                        else store.repair(item.id)?.takeIf { it.work }?.let(pending::add)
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

    private suspend fun transcribe(store: PhoneRewindStore, record: PhoneRewind, deadline: Long): Boolean {
        fun valid(item: PhoneRewind) = item.work && !item.deleting && item.transcript == record.transcript
        fun progress(stage: PhoneStage, done: Int = record.processed) = store.change(record.id) {
            if (valid(it)) it.copy(stage = stage, processed = done) else it
        }
        val clips = store.clips(record.id)
        if (clips.size != record.count || clips.isEmpty()) {
            progress(PhoneStage.FAILED)
            return true
        }
        when (PhoneSpeech.model(record.language)) {
            SpeechModel.READY -> Unit
            SpeechModel.DOWNLOAD, SpeechModel.INSTALLING -> { progress(PhoneStage.MODEL); return true }
            SpeechModel.UNSUPPORTED -> { progress(PhoneStage.UNSUPPORTED); return true }
            else -> { progress(PhoneStage.FAILED); return true }
        }
        progress(PhoneStage.RUNNING)
        var done = 0
        var heard = false
        var consecutiveFailures = 0
        for (clip in clips) {
            currentCoroutineContext().ensureActive()
            val text = clip.textFile(record.transcript)
            if (text.isFile) {
                done++
                if (text.length() > 0) heard = true
                continue
            }
            if (!store.current() || store.read(record.id)?.let(::valid) != true) return true
            if (SystemClock.elapsedRealtime() >= deadline) return false
            val transcript = try {
                PhoneSpeech.recognize(record.language, clip.file)
            } catch (_: LinkageError) {
                progress(PhoneStage.UNSUPPORTED, done)
                return true
            } catch (_: Exception) {
                currentCoroutineContext().ensureActive()
                if (++consecutiveFailures >= 3) break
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
        if (saved?.stage == PhoneStage.READY && saved.transcript == record.transcript)
            record.previous?.let { old -> clips.forEach { it.textFile(old).delete() } }
        return true
    }

    companion object {
        private const val OWNER = "owner"
        private val serial = Mutex()
        private fun name(accountId: String) = "phone-asr-" + sha256(accountId.toByteArray())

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

package ai.impo.nativebridge

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import androidx.work.*
import ai.impo.client.ApiException
import ai.impo.client.BatchReceipt
import ai.impo.client.ManifestBatch
import ai.impo.client.ImpoClient
import ai.impo.client.startEchoSession
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** WorkManager transfers already sealed files. It never owns or starts a microphone. */
class EchoUploadWorker(context: Context, parameters: WorkerParameters) : CoroutineWorker(context, parameters) {
    override suspend fun doWork(): Result = uploadLock.withLock {
        val requested = inputData.getString("accountId")
        val personal = NativeBridge.account() ?: return@withLock Result.retry()
        val current = NativeBridge.uploadAccount(requested) ?: return@withLock Result.success()
        val isPersonal = current === personal
        fun currentCapture() = NativeBridge.uploadAccount(current.accountId)?.captureSession
        if (NativeBridge.wifiOnly(applicationContext, current.accountId) && !onWifi(applicationContext)) return@withLock Result.retry()
        val store = NativeBridge.store(applicationContext, current.accountId)
        try {
            var retry = false
            for (batchId in store.pendingBatchIds()) {
                // The API client is also bound to this account; both boundaries
                // reject an account switch between prepare, PUT and acceptance.
                try {
                    val pending = store.loadPending(batchId)
                    requireCurrentRewindUpload(current.captureSession, currentCapture())
                    // The server has the session before any of its audio (contracts/echo-sessions.md, Starting).
                    val registered = NativeBridge.pendingSessionStarts(applicationContext, current.accountId).confirm(pending.manifest.batch.sessionId) { start ->
                        current.api.startEchoSession(start.sessionId, java.time.Instant.ofEpochMilli(start.startedAt), java.time.Instant.ofEpochMilli(start.plannedEndAt), start.timeZone)
                        requireCurrentRewindUpload(current.captureSession, currentCapture())
                    }
                    if (!registered) { retry = true; continue }
                    requireCurrentRewindUpload(current.captureSession, currentCapture())
                    val receipt = uploadRewindBatch(current.api, pending) { requireCurrentRewindUpload(current.captureSession, currentCapture()) }
                    requireCurrentRewindUpload(current.captureSession, currentCapture())
                    store.acknowledge(receipt)
                } catch (cancelled: CancellationException) { throw cancelled }
                  catch (failure: ApiException) {
                    if (confirmedRewindBatchDeletion(failure, current.captureSession, currentCapture())) store.markDeleted(batchId)
                    else retry = true
                } catch (_: Exception) { retry = true }
                if (!current.captureSession.isCurrent(currentCapture())) return@withLock Result.success()
                if (NativeBridge.wifiOnly(applicationContext, current.accountId) && !onWifi(applicationContext)) {
                    return@withLock Result.retry()
                }
                NativeBridge.refreshPending(applicationContext, current.accountId)
            }
            if (!current.captureSession.isCurrent(currentCapture())) return@withLock Result.success()
            val sessionsSynced = NativeBridge.syncPendingSessions(applicationContext, current)
            if (!current.captureSession.isCurrent(currentCapture())) return@withLock Result.success()
            if (retry || !sessionsSynced) {
                if (isPersonal) NativeBridge.mutableRecording.value = NativeBridge.recording.value.copy(message = "Your Rewind is saved on this phone. Sync will retry when a connection is available.")
                Result.retry()
            } else Result.success()
        } catch (cancelled: CancellationException) { throw cancelled }
          catch (failure: Exception) {
            if (!current.captureSession.isCurrent(currentCapture())) return@withLock Result.success()
            if (isPersonal) NativeBridge.mutableRecording.value = NativeBridge.recording.value.copy(message = "Your Rewind is saved on this phone. Sync will retry when a connection is available.")
            Result.retry()
        }
    }

    companion object {
        private val uploadLock = Mutex()
        suspend fun deleteAccountFiles(context: Context, accountId: String) {
            WorkManager.getInstance(context).cancelUniqueWork("echo_upload_${sha256(accountId.toByteArray())}")
            uploadLock.withLock {
                val directory = NativeBridge.store(context, accountId).directory
                check(!directory.exists() || directory.deleteRecursively()) { "Could not remove local Rewind audio. Reopen Impo to retry." }
            }
        }
        fun enqueue(context: Context, accountId: String, replace: Boolean = false) {
            val constraint = if (NativeBridge.wifiOnly(context, accountId)) NetworkType.UNMETERED else NetworkType.CONNECTED
            val request = OneTimeWorkRequestBuilder<EchoUploadWorker>()
                .setInputData(workDataOf("accountId" to accountId))
                .setConstraints(Constraints.Builder().setRequiredNetworkType(constraint).build())
                .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS).build()
            WorkManager.getInstance(context).enqueueUniqueWork("echo_upload_${sha256(accountId.toByteArray())}",
                if (replace) ExistingWorkPolicy.REPLACE else ExistingWorkPolicy.KEEP, request)
        }
        fun scheduleMaintenance(context: Context) {
            WorkManager.getInstance(context).enqueueUniquePeriodicWork("echo_upload_maintenance", ExistingPeriodicWorkPolicy.KEEP,
                PeriodicWorkRequestBuilder<EchoUploadWorker>(15, TimeUnit.MINUTES)
                    .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()).build())
        }
        private fun onWifi(context: Context): Boolean {
            val manager = context.getSystemService(ConnectivityManager::class.java)
            return manager.getNetworkCapabilities(manager.activeNetwork)?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true
        }
    }
}

/** HTTP status alone is not a deletion receipt; a replaced login cannot authorize cleanup. */
internal fun confirmedRewindBatchDeletion(failure: ApiException, owner: EchoCaptureSession, current: EchoCaptureSession?): Boolean =
    failure.statusCode == 410 && failure.code == "batch_deleted" && owner.isCurrent(current)

/** Shared by every normal acceptance boundary, including same-user reauthentication. */
internal fun requireCurrentRewindUpload(owner: EchoCaptureSession, current: EchoCaptureSession?) {
    check(owner.isCurrent(current)) { "Account login changed" }
}

/** A receipt cannot choose another locally pending batch as its cleanup target. */
internal fun requireMatchingRewindReceipt(receipt: BatchReceipt, requested: ManifestBatch) {
    require(receipt.status == "accepted" && receipt.batchId == requested.batchId &&
        receipt.streamId == requested.streamId && receipt.sequence == requested.sequence) { "Mismatched upload receipt" }
}

/** Both prepare and completion receipts pass the same request-bound check. */
internal suspend fun uploadRewindBatch(api: ImpoClient, pending: PendingAudio, requireCurrent: () -> Unit): BatchReceipt {
    requireCurrent()
    val ticket = api.prepareAudioUpload(pending.manifest)
    requireCurrent()
    val receipt = when (ticket.status) {
        "accepted" -> checkNotNull(ticket.receipt)
        "upload" -> {
            api.uploadAudio(ticket, pending.bytes)
            requireCurrent()
            api.completeAudioUpload(pending.manifest.batch.batchId)
        }
        "uploaded" -> api.completeAudioUpload(pending.manifest.batch.batchId)
        else -> error("Unknown upload status")
    }
    requireCurrent()
    requireMatchingRewindReceipt(receipt, pending.manifest.batch)
    return receipt
}

package ai.impo.nativebridge

import ai.impo.R
import ai.impo.appString
import android.content.Context
import androidx.work.*
import java.util.concurrent.TimeUnit

class EchoUploadWorker(context: Context, parameters: WorkerParameters) : CoroutineWorker(context, parameters) {
    override suspend fun doWork(): Result {
        val requested = inputData.getString("accountId") ?: return Result.success()
        val account = NativeBridge.account()?.takeIf { it.accountId == requested } ?: return Result.success()
        return if (NativeBridge.deliverPending(applicationContext, account)) Result.success() else Result.retry()
    }

    companion object {
        private const val MAINTENANCE = "echo_upload_maintenance"
        private fun name(accountId: String) = "echo_upload_${sha256(accountId.toByteArray())}"

        fun enqueue(context: Context, accountId: String, keep: Boolean = false) {
            val request = OneTimeWorkRequestBuilder<EchoUploadWorker>()
                .setInputData(workDataOf("accountId" to accountId))
                .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
                .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS).build()
            WorkManager.getInstance(context).enqueueUniqueWork(name(accountId), if (keep) ExistingWorkPolicy.KEEP else ExistingWorkPolicy.REPLACE, request)
        }

        fun retireMaintenance(context: Context) { WorkManager.getInstance(context).cancelUniqueWork(MAINTENANCE) }

        fun deleteAccountFiles(context: Context, accountId: String) {
            WorkManager.getInstance(context).cancelUniqueWork(name(accountId))
            val directory = accountDirectory(NativeBridge.audioRoot(context), accountId)
            check(!directory.exists() || directory.deleteRecursively()) { appString(R.string.echo_audio_remove_local_failed) }
        }
    }
}

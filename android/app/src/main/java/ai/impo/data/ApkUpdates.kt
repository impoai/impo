package ai.impo.data

import ai.impo.BuildConfig
import ai.impo.ImpoApplication
import ai.impo.client.AppRelease
import ai.impo.client.AppReleaseDownload
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import androidx.core.content.FileProvider
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

data class ApkIdentity(val packageName: String, val versionCode: Long, val signers: Set<String>)

object ApkVerdict {
    fun accept(release: AppRelease, fileSize: Long, fileSha256: String, archive: ApkIdentity?, installed: ApkIdentity): Boolean =
        release.downloadable && fileSize == release.size && fileSha256 == release.sha256 && archive != null &&
            archive.packageName == installed.packageName && archive.versionCode == release.build.toLong() &&
            archive.versionCode > installed.versionCode && archive.signers.isNotEmpty() && archive.signers == installed.signers

    fun obsolete(build: Int, installedBuild: Long): Boolean = build <= installedBuild
}

internal sealed interface ApkStage {
    val release: AppRelease
    data class Waiting(override val release: AppRelease, val anyNetwork: Boolean) : ApkStage
    data class Downloading(override val release: AppRelease, val percent: Int) : ApkStage
    data class Ready(override val release: AppRelease, val file: File) : ApkStage
    data class Failed(override val release: AppRelease, val rejected: Boolean) : ApkStage
}

internal fun ApkStage?.keep(): ApkKeep? = when (this) {
    null -> null
    is ApkStage.Waiting, is ApkStage.Downloading -> ApkKeep.WAITING
    is ApkStage.Ready -> ApkKeep.READY
    is ApkStage.Failed -> if (rejected) ApkKeep.REJECTED else ApkKeep.FAILED
}

@Serializable internal data class ApkRecord(val release: AppRelease, val keep: ApkKeep, val anyNetwork: Boolean = false)

internal class ApkUpdates(private val context: Context, private val scope: CoroutineScope) {
    enum class Fetched { READY, RETRY, STOPPED }

    private val directory get() = File(context.filesDir, "updates")
    private val download by lazy { AppReleaseDownload() }
    private val lock = Mutex()
    private val preferences = context.getSharedPreferences("impo_app_update", Context.MODE_PRIVATE)
    private val json = Json { ignoreUnknownKeys = true }
    private val stageState = MutableStateFlow(restore())
    val stage = stageState.asStateFlow()

    init {
        scope.launch(Dispatchers.IO) { lock.withLock { clean(stageState.value?.release?.build) } }
    }

    fun schedule(release: AppRelease, anyNetwork: Boolean) {
        if (!release.downloadable || ApkVerdict.obsolete(release.build, BuildConfig.VERSION_CODE.toLong())) return
        val current = stageState.value
        val sameBuild = current?.release?.build == release.build
        if (sameBuild && (current is ApkStage.Ready || current is ApkStage.Downloading)) return
        val queuedAnyNetwork = sameBuild && current is ApkStage.Waiting && current.anyNetwork
        val network = anyNetwork || queuedAnyNetwork
        val keepQueued = sameBuild && current is ApkStage.Waiting && network == queuedAnyNetwork
        record(ApkRecord(release, ApkKeep.WAITING, network))
        stageState.value = ApkStage.Waiting(release, network)
        val request = OneTimeWorkRequestBuilder<ApkUpdateWorker>()
            .setInputData(workDataOf(RELEASE to json.encodeToString(AppRelease.serializer(), release)))
            .setConstraints(Constraints.Builder()
                .setRequiredNetworkType(if (network) NetworkType.CONNECTED else NetworkType.UNMETERED)
                .setRequiresStorageNotLow(true).build())
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 1, TimeUnit.MINUTES).build()
        runCatching {
            WorkManager.getInstance(context).enqueueUniqueWork(WORK, if (keepQueued) ExistingWorkPolicy.KEEP else ExistingWorkPolicy.REPLACE, request)
        }
    }

    fun discard() {
        runCatching { WorkManager.getInstance(context).cancelUniqueWork(WORK) }
        preferences.edit().remove(RECORD).apply()
        stageState.value = null
        scope.launch(Dispatchers.IO) { lock.withLock { clean(null) } }
    }

    suspend fun fetch(release: AppRelease, attempt: Int): Fetched = withContext(Dispatchers.IO) {
        lock.withLock {
            val current = stageState.value
            if (current != null && current.release.build != release.build) return@withLock Fetched.STOPPED
            val network = (current as? ApkStage.Waiting)?.anyNetwork ?: preferencesRecord()?.anyNetwork ?: false
            val installed = installedIdentity() ?: return@withLock Fetched.RETRY
            val size = release.size ?: return@withLock fail(release, rejected = true)
            if (ApkVerdict.obsolete(release.build, installed.versionCode)) {
                preferences.edit().remove(RECORD).apply()
                stageState.value = null
                clean(null)
                return@withLock Fetched.STOPPED
            }
            directory.mkdirs()
            clean(release.build)
            val target = target(release.build)
            val part = File(directory, "${release.build}.part")
            fun accepted(file: File) = file.isFile && file.length() == size &&
                ApkVerdict.accept(release, size, sha256(file), archiveIdentity(file), installed)
            if (accepted(target)) return@withLock ready(release, target)
            target.delete()
            var shown = -1
            fun progress(bytes: Long) {
                val percent = (bytes * 100 / size).toInt().coerceIn(0, 100)
                if (percent != shown && stageState.value?.release?.build == release.build) {
                    shown = percent
                    stageState.value = ApkStage.Downloading(release, percent)
                }
            }
            progress(if (part.isFile) part.length().coerceAtMost(size) else 0L)
            val outcome = try {
                download.fetch(release, part, ::progress)
            } catch (stopped: CancellationException) {
                if (stageState.value is ApkStage.Downloading && stageState.value?.release?.build == release.build) {
                    stageState.value = ApkStage.Waiting(release, network)
                }
                throw stopped
            }
            when (outcome) {
                AppReleaseDownload.Outcome.DONE -> if (accepted(part) && part.renameTo(target)) ready(release, target) else {
                    part.delete()
                    fail(release, rejected = true)
                }
                AppReleaseDownload.Outcome.REJECTED -> {
                    part.delete()
                    fail(release, rejected = true)
                }
                AppReleaseDownload.Outcome.RETRY -> if (attempt + 1 >= MAX_ATTEMPTS) fail(release, rejected = false) else {
                    stageState.value = ApkStage.Waiting(release, network)
                    Fetched.RETRY
                }
            }
        }
    }

    fun canInstall(): Boolean = context.packageManager.canRequestPackageInstalls()

    fun install(activity: Activity, file: File): Boolean = runCatching {
        val uri = FileProvider.getUriForFile(activity, "${activity.packageName}.files", file)
        activity.startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(uri, "application/vnd.android.package-archive")
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))
    }.isSuccess

    private fun ready(release: AppRelease, file: File): Fetched {
        record(ApkRecord(release, ApkKeep.READY))
        stageState.value = ApkStage.Ready(release, file)
        return Fetched.READY
    }

    private fun fail(release: AppRelease, rejected: Boolean): Fetched {
        record(ApkRecord(release, if (rejected) ApkKeep.REJECTED else ApkKeep.FAILED))
        stageState.value = ApkStage.Failed(release, rejected)
        return Fetched.STOPPED
    }

    private fun record(record: ApkRecord) {
        preferences.edit().putString(RECORD, json.encodeToString(ApkRecord.serializer(), record)).commit()
    }

    private fun preferencesRecord(): ApkRecord? =
        preferences.getString(RECORD, null)?.let { runCatching { json.decodeFromString(ApkRecord.serializer(), it) }.getOrNull() }

    private fun restore(): ApkStage? {
        val record = preferencesRecord()?.takeIf { !ApkVerdict.obsolete(it.release.build, BuildConfig.VERSION_CODE.toLong()) }
        val stage = when (record?.keep) {
            null -> null
            ApkKeep.READY -> target(record.release.build).takeIf { it.isFile && it.length() == record.release.size }
                ?.let { ApkStage.Ready(record.release, it) }
            ApkKeep.WAITING -> ApkStage.Waiting(record.release, record.anyNetwork)
            ApkKeep.REJECTED -> ApkStage.Failed(record.release, rejected = true)
            ApkKeep.FAILED -> ApkStage.Failed(record.release, rejected = false)
        }
        if (stage == null) preferences.edit().remove(RECORD).apply()
        return stage
    }

    private fun target(build: Int) = File(directory, "$build.apk")

    private fun clean(keepBuild: Int?) {
        val kept = keepBuild?.let { setOf("$it.apk", "$it.part") }.orEmpty()
        directory.listFiles()?.filter { it.name !in kept }?.forEach { it.deleteRecursively() }
    }

    private fun installedIdentity(): ApkIdentity? = runCatching {
        identity(context.packageManager.getPackageInfo(context.packageName, PackageManager.GET_SIGNING_CERTIFICATES))
    }.getOrNull()

    @Suppress("DEPRECATION")
    private fun archiveIdentity(file: File): ApkIdentity? = runCatching {
        identity(context.packageManager.getPackageArchiveInfo(file.path, PackageManager.GET_SIGNING_CERTIFICATES or PackageManager.GET_SIGNATURES))
    }.getOrNull()

    @Suppress("DEPRECATION")
    private fun identity(info: PackageInfo?): ApkIdentity? {
        if (info == null) return null
        val signers = info.signingInfo?.apkContentsSigners ?: info.signatures ?: return null
        return ApkIdentity(info.packageName, info.longVersionCode, signers.map { hex(MessageDigest.getInstance("SHA-256").digest(it.toByteArray())) }.toSet())
    }

    private fun sha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(64 * 1024)
            while (true) { val read = input.read(buffer); if (read < 0) break; digest.update(buffer, 0, read) }
        }
        return hex(digest.digest())
    }

    private fun hex(bytes: ByteArray) = bytes.joinToString("") { "%02x".format(it) }

    companion object {
        const val WORK = "impo_apk_update"
        const val RELEASE = "release"
        const val MAX_ATTEMPTS = 8
        private const val RECORD = "apk.record"
    }
}

internal class ApkUpdateWorker(context: Context, parameters: WorkerParameters) : CoroutineWorker(context, parameters) {
    override suspend fun doWork(): Result {
        val release = inputData.getString(ApkUpdates.RELEASE)
            ?.let { runCatching { Json.decodeFromString(AppRelease.serializer(), it) }.getOrNull() } ?: return Result.failure()
        return when ((applicationContext as ImpoApplication).updates.downloadInBackground(release, runAttemptCount)) {
            ApkUpdates.Fetched.READY -> Result.success()
            ApkUpdates.Fetched.RETRY -> Result.retry()
            ApkUpdates.Fetched.STOPPED -> Result.failure()
        }
    }
}

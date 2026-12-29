package ai.impo.nativebridge

import ai.impo.appQuantity
import ai.impo.appString
import ai.impo.R
import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import androidx.core.content.ContextCompat
import ai.impo.CrashReporting
import ai.impo.client.RewindAudio
import ai.impo.client.ImpoClient
import ai.impo.client.endEchoSession
import java.io.File
import java.time.Instant
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update

/** A process-local authorization lifetime; persisted recordings remain keyed only by accountId. */
internal class EchoCaptureSession(val accountId: String) {
    val token: String = java.util.UUID.randomUUID().toString()
    fun accepts(commandToken: String?, current: EchoCaptureSession?): Boolean = this === current && commandToken == token
    fun isCurrent(current: EchoCaptureSession?): Boolean = this === current
}
data class NativeAccount(val accountId: String, val api: ImpoClient) {
    internal val captureSession = EchoCaptureSession(accountId)
}
data class EchoRecordingState(
    val status: String = "stopped",
    val message: String? = null, val stopAt: Instant? = null,
    val sessionId: String? = null, val startedAt: Instant? = null,
    val uploadFailing: Boolean = false,
    val queued: Boolean = false,
    val offline: Boolean = false,
) {
    val isRecording get() = status == "recording"; val isPaused get() = status == "paused"
    val isStarting get() = status == "starting"; val isStopping get() = status == "stopping"
    val isActive get() = isRecording || isPaused
    val syncStatus: String? get() = if (isActive && (queued || uploadFailing || offline)) RewindCopy.QUEUED else null
    val notice: String? get() = syncStatus ?: message
}

internal data class DeviceRewinds(val accountId: String? = null, val rewinds: List<LocalRewind> = emptyList())

/** The microphone level and speech flag while Rewind records. They change per audio frame, so they are not in [EchoRecordingState]: only meter views read them. */
data class EchoMeter(val level: Float = 0f, val speech: Boolean = false)

object NativeBridge {
    @Volatile private var provider: () -> NativeAccount? = { null }
    internal val mutableRecording = MutableStateFlow(EchoRecordingState())
    val recording: StateFlow<EchoRecordingState> = mutableRecording
    internal val mutableMeter = MutableStateFlow(EchoMeter())
    val meter: StateFlow<EchoMeter> = mutableMeter
    internal val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val mutableDeviceRewinds = MutableStateFlow(DeviceRewinds())
    internal val deviceRewinds: StateFlow<DeviceRewinds> = mutableDeviceRewinds
    private var identity: String? = null
    @Volatile private var lastEndRetry = -END_RETRY_MS

    fun install(context: Context, accountProvider: () -> NativeAccount?) {
        provider = accountProvider
        val application = context.applicationContext
        scope.launch {
            runCatching { EchoUploadWorker.retireMaintenance(application) }
            runCatching { EchoBatchStore.purge(audioRoot(application)) }
        }
    }
    internal fun account() = provider()
    internal fun accountFor(accountId: String): NativeAccount? = account()?.takeIf { it.accountId == accountId }
    internal fun report(code: String, cause: Throwable? = null, detail: String? = null) = CrashReporting.nonFatal(code, cause, detail)

    fun rewindBelongsTo(accountId: String): Boolean = account()?.accountId == accountId
    internal fun audioRoot(context: Context) = File(context.filesDir, "echo")
    private fun preferences(context: Context) = context.getSharedPreferences("native_preferences", Context.MODE_PRIVATE)
    private fun accountKey(name: String, accountId: String) = "${name}_${sha256(accountId.toByteArray())}"
    suspend fun deleteAccountData(context: Context, accountId: String) {
        EchoRecordingService.finishForDeletion(accountId)
        EchoUploadWorker.deleteAccountFiles(context, accountId)
        preferences(context).edit().apply {
            for (name in listOf("wifi", "location", "length", "session_ends", "session_starts", "active_session")) remove(accountKey(name, accountId))
        }.commit()
    }

    val sessionLengthSeconds = listOf(3600L, 7200L, 10800L, 28800L)
    const val freeMaxLengthSeconds = 3600L
    private const val STOP_WAIT_MS = 40_000L
    private const val END_RETRY_MS = 60_000L
    fun lengthLabel(seconds: Long): String = (seconds / 3600).let { appQuantity(R.plurals.rewind_hours, it.toInt(), it.toInt()) }
    fun sessionLengthSeconds(context: Context, accountId: String? = account()?.accountId): Long {
        val saved = context.getSharedPreferences("native_preferences", Context.MODE_PRIVATE).getLong("length_${accountId?.let { sha256(it.toByteArray()) }}", 3600L)
        return if (saved in sessionLengthSeconds) saved else 3600L
    }
    fun setSessionLengthSeconds(context: Context, seconds: Long) {
        val accountId = account()?.accountId ?: return
        if (seconds !in sessionLengthSeconds) return
        context.getSharedPreferences("native_preferences", Context.MODE_PRIVATE).edit().putLong("length_${sha256(accountId.toByteArray())}", seconds).apply()
    }
    internal fun pendingSessionEnds(context: Context, accountId: String): PendingSessionEnds {
        val preferences = context.getSharedPreferences("native_preferences", Context.MODE_PRIVATE)
        val key = "session_ends_${sha256(accountId.toByteArray())}"
        return PendingSessionEnds({ preferences.getString(key, null) }, { value -> preferences.edit().apply { if (value == null) remove(key) else putString(key, value) }.apply() })
    }
    internal fun rewindQueue(context: Context, account: NativeAccount) = RewindQueue(audioRoot(context), account.accountId, AacSpeechEncoder,
        ApiRewindTransport { accountFor(account.accountId)?.api }, pendingSessionEnds(context, account.accountId), ::report)

    internal suspend fun deliverPending(context: Context, account: NativeAccount): Boolean {
        val queue = rewindQueue(context, account)
        val delivered = queue.deliver()
        readDeviceRewinds(context)
        val ended = pendingSessionEnds(context, account.accountId).flush(
            refused = { failure ->
                val refused = rewindRefused(failure)
                report(if (refused) "rewind_end_refused" else "rewind_end_retry_failed", failure, failureDetail(failure))
                refused
            },
            held = queue::holds,
        ) { id, endedAt, reason -> account.api.endEchoSession(id, endedAt, reason) }
        return delivered && ended
    }

    fun retryPendingEnds(context: Context) {
        val current = account() ?: return
        val now = android.os.SystemClock.elapsedRealtime()
        if (now - lastEndRetry < END_RETRY_MS) return
        lastEndRetry = now
        val application = context.applicationContext
        scope.launch {
            val queued = EchoBatchStore.records(audioRoot(application), current.accountId).any { it.stopped && !it.unavailable }
            if (queued || pendingSessionEnds(application, current.accountId).pending.isNotEmpty())
                EchoUploadWorker.enqueue(application, current.accountId, keep = true)
            readDeviceRewinds(application)
        }
    }

    internal fun refreshDeviceRewinds(context: Context) {
        val application = context.applicationContext
        scope.launch { readDeviceRewinds(application) }
    }

    private fun readDeviceRewinds(context: Context) {
        val current = account()
        val rewinds = current?.let { runCatching { EchoBatchStore.records(audioRoot(context), it.accountId) }.getOrNull() }.orEmpty()
            .sortedByDescending { it.startedAt }
        if (account() === current) mutableDeviceRewinds.value = DeviceRewinds(current?.accountId, rewinds)
    }

    internal fun retryDeviceRewind(context: Context, sessionId: String) {
        val current = account() ?: return
        val application = context.applicationContext
        scope.launch {
            try { if (rewindQueue(application, current).retry(sessionId)) EchoUploadWorker.enqueue(application, current.accountId, keep = true) }
            catch (failure: Exception) { report("rewind_local_retry_failed", failure, failureDetail(failure)) }
            readDeviceRewinds(application)
        }
    }

    internal fun deleteDeviceRewind(context: Context, sessionId: String) {
        val current = account() ?: return
        val application = context.applicationContext
        scope.launch {
            try { rewindQueue(application, current).delete(sessionId) }
            catch (failure: Exception) { report("rewind_local_delete_failed", failure, failureDetail(failure)) }
            readDeviceRewinds(application)
        }
    }

    fun accountChanged(context: Context) {
        val current = account()
        EchoRecordingService.accountChanged()
        val token = current?.captureSession?.token
        synchronized(this) {
            if (identity == token) return
            identity = token
        }
        mutableRecording.value = EchoRecordingState(); mutableMeter.value = EchoMeter()
        mutableDeviceRewinds.value = DeviceRewinds()
        val application = context.applicationContext
        scope.launch {
            runCatching { EchoBatchStore.purge(audioRoot(application)) }
            current ?: return@launch
            val queue = rewindQueue(application, current)
            try { queue.recover() } catch (failure: Exception) { report("rewind_recovery_failed", failure, failureDetail(failure)) }
            readDeviceRewinds(application)
            preferences(application).edit().remove(accountKey("session_starts", current.accountId)).remove(accountKey("wifi", current.accountId))
                .remove(accountKey("active_session", current.accountId)).apply()
            val queued = queue.records().any { it.stopped && !it.unavailable }
            val ends = pendingSessionEnds(application, current.accountId)
            if ((queued || ends.pending.isNotEmpty()) && accountFor(current.accountId) === current) EchoUploadWorker.enqueue(application, current.accountId)
        }
    }

    fun startEcho(context: Context, includeLocation: Boolean = false, lengthSeconds: Long = sessionLengthSeconds(context), audio: String? = null) {
        if (EchoRecordingService.running() && recording.value.let { it.isStarting || it.isStopping || it.isActive }) return
        if (account() == null) { mutableRecording.value = EchoRecordingState(message = appString(R.string.native_bridge_sign_in_to_use_rewind)); return }
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            mutableRecording.value = EchoRecordingState(message = appString(R.string.native_bridge_microphone_access_is_off_enable)); return
        }
        if (lengthSeconds !in sessionLengthSeconds) return
        setSessionLengthSeconds(context, lengthSeconds)
        val capturedAccount = account() ?: return
        if (VoiceMicrophone.inUse.value) {
            mutableRecording.update { it.copy(message = appString(R.string.native_bridge_finish_voice_input_before_starting)) }
            return
        }
        runCatching {
            val intent = Intent(context, EchoRecordingService::class.java).setAction(EchoRecordingService.ACTION_START)
                .putExtra(EchoRecordingService.EXTRA_SESSION, capturedAccount.captureSession.token)
                .putExtra("includeLocation", includeLocation).putExtra(EchoRecordingService.EXTRA_LENGTH_SECONDS, lengthSeconds)
                .putExtra(EchoRecordingService.EXTRA_AUDIO, audio?.takeIf { it in RewindAudio.all })
            ContextCompat.startForegroundService(context, intent)
        }.onFailure { failure ->
            report("rewind_service_start_refused", failure)
            if (account() === capturedAccount) mutableRecording.value = EchoRecordingState(message = appString(R.string.native_bridge_couldnt_start_the_microphone_close))
        }
    }
    fun resumeEcho(context: Context) {
        if (VoiceMicrophone.inUse.value) {
            mutableRecording.update { it.copy(message = appString(R.string.native_bridge_finish_voice_input_before_starting)) }
            return
        }
        if (!EchoRecordingService.control(EchoRecordingService.ACTION_RESUME)) stopEcho(context)
    }
    fun pauseEcho(context: Context) { EchoRecordingService.control(EchoRecordingService.ACTION_PAUSE) }
    suspend fun stopEchoAndWait(context: Context) {
        stopEcho(context)
        withTimeoutOrNull(STOP_WAIT_MS) { recording.first { it.status == "stopped" } }
    }
    fun stopEcho(context: Context) {
        if (!EchoRecordingService.control(EchoRecordingService.ACTION_STOP)) {
            mutableRecording.update { if (it.isStopping) it else it.copy(status = "stopped", uploadFailing = false) }
            mutableMeter.value = EchoMeter()
        }
    }
    fun setRecordingLocation(context: Context, enabled: Boolean) {
        val id = account()?.accountId ?: return
        val preferences = context.getSharedPreferences("native_preferences", Context.MODE_PRIVATE)
        val key = "location_${sha256(id.toByteArray())}"
        if (preferences.getBoolean(key, false) == enabled) return
        preferences.edit().putBoolean(key, enabled).apply()
        if (!enabled) EchoRecordingService.disableLocation()
    }
}

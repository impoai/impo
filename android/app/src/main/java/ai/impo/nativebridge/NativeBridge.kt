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
    val inputSilenced: Boolean = false,
    internal val notesGrant: String? = null,
) {
    val isRecording get() = status == "recording"; val isPaused get() = status == "paused"
    val isStarting get() = status == "starting"; val isStopping get() = status == "stopping"
    val isActive get() = isRecording || isPaused
    val isCapturing get() = isRecording && !inputSilenced
    val canStart get() = !isStarting && !isStopping && !isActive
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
        TinySpeech.attach(application)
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
        PhoneRewindWorker.cancel(context, accountId)
        PhoneCloudWorker.cancel(context, accountId)
        PhoneNotesWorker.cancel(context, accountId)
        withContext(Dispatchers.IO) { PhoneRewindStore.erase(context, accountId) }
        EchoUploadWorker.deleteAccountFiles(context, accountId)
        preferences(context).edit().apply {
            for (name in listOf("wifi", "location", "length", "phone_length", "phone_language", "session_ends", "session_starts", "active_session")) remove(accountKey(name, accountId))
        }.commit()
    }

    val sessionLengthSeconds = listOf(0L, 3600L, 7200L, 10800L, 28800L)
    private const val STOP_WAIT_MS = 40_000L
    private const val END_RETRY_MS = 60_000L
    fun lengthLabel(seconds: Long): String = if (seconds == 0L) appString(R.string.phone_unlimited) else (seconds / 3600).let { appQuantity(R.plurals.rewind_hours, it.toInt(), it.toInt()) }
    fun sessionLengthSeconds(context: Context, accountId: String? = account()?.accountId): Long {
        if (accountId == null) return 0L
        val saved = preferences(context).getLong(accountKey("phone_length", accountId), 0L)
        return if (saved in sessionLengthSeconds) saved else 0L
    }

    internal fun phoneLanguage(context: Context, accountId: String): String =
        preferences(context).getString(accountKey("phone_language", accountId), null)?.takeIf { it in PhoneSpeech.languages }
            ?: PhoneSpeech.defaultLanguage(context.resources.configuration.locales[0])

    internal fun setPhoneLanguage(context: Context, accountId: String, language: String) {
        if (accountFor(accountId) != null && language in PhoneSpeech.languages)
            preferences(context).edit().putString(accountKey("phone_language", accountId), language).apply()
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
            val queued = rewindQueue(application, current).records().any { it.stopped && !it.unavailable }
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
        val rewinds = current?.let { runCatching { rewindQueue(context, it).records() }.getOrNull() }.orEmpty()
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
        PhoneRewindStore.shelf.value = PhoneShelf(current?.accountId)
        val application = context.applicationContext
        scope.launch {
            runCatching { EchoBatchStore.purge(audioRoot(application)) }
            current ?: return@launch
            val phone = PhoneRewindStore(application, current)
            val records = phone.refresh()
            PhoneNotesWorker.enqueue(phone, append = true)
            if (records.any { it.work || it.deleting || it.stage == PhoneStage.CAPTURING || it.stage == PhoneStage.REPAIR })
                PhoneRewindWorker.enqueue(application, current.accountId)
            if (phone.audioDeletes().isNotEmpty() || records.any { row -> row.copies.any { it.pending } })
                PhoneCloudWorker.enqueue(application, current.accountId)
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

    internal fun startUnavailable() {
        mutableRecording.update { if (it.canStart) EchoRecordingState(message = appString(R.string.phone_start_retry)) else it }
    }

    fun startEcho(context: Context, accountId: String, lengthSeconds: Long, language: String, notesGrant: String?) {
        val before = recording.value
        if (!before.canStart) return
        val capturedAccount = accountFor(accountId)
        if (capturedAccount == null || EchoRecordingService.running()) {
            startUnavailable()
            return
        }
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            mutableRecording.value = EchoRecordingState(message = appString(R.string.native_bridge_microphone_access_is_off_enable)); return
        }
        if (lengthSeconds !in sessionLengthSeconds) return
        if (language !in PhoneSpeech.languages) return
        preferences(context).edit().putLong(accountKey("phone_length", accountId), lengthSeconds).apply()
        setPhoneLanguage(context, accountId, language)
        if (VoiceMicrophone.inUse.value) {
            mutableRecording.update { it.copy(message = appString(R.string.native_bridge_finish_voice_input_before_starting)) }
            return
        }
        val starting = EchoRecordingState(status = "starting", sessionId = phoneId(), notesGrant = notesGrant)
        if (!mutableRecording.compareAndSet(before, starting)) return
        runCatching {
            val intent = Intent(context, EchoRecordingService::class.java).setAction(EchoRecordingService.ACTION_START)
                .putExtra(EchoRecordingService.EXTRA_SESSION, capturedAccount.captureSession.token)
                .putExtra(EchoRecordingService.EXTRA_REQUEST, starting.sessionId)
                .putExtra(EchoRecordingService.EXTRA_LENGTH_SECONDS, lengthSeconds)
                .putExtra(EchoRecordingService.EXTRA_LANGUAGE, language)
            ContextCompat.startForegroundService(context, intent)
        }.onFailure { failure ->
            report("rewind_service_start_refused", failure)
            mutableRecording.compareAndSet(starting, EchoRecordingState(message = appString(R.string.native_bridge_couldnt_start_the_microphone_close)))
        }
    }
    internal suspend fun withdrawSummaries(context: Context, current: NativeAccount) = withContext(Dispatchers.IO) {
        if (account() !== current) return@withContext
        PhoneCloudWorker.cancel(context, current.accountId)
        val store = PhoneRewindStore(context, current)
        store.chooseNotes(false)
        val rows = store.refresh()
        for (row in rows) {
            if (!row.deleting && row.copies.any { it.summary && !it.removing })
                runCatching { store.act(context, row.id, PhoneAction.REMOVE_SUMMARY, row.language) }
        }
        if (rows.any { row -> row.copies.any { it.pending } }) PhoneCloudWorker.enqueue(context, current.accountId)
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
}

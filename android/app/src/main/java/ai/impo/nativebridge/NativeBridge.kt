package ai.impo.nativebridge

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import androidx.core.content.ContextCompat
import ai.impo.client.ImpoClient
import ai.impo.client.endEchoSession
import ai.impo.client.startEchoSession
import java.io.File
import java.time.Instant
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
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
    val message: String? = null, val pendingBatches: Int = 0, val stopAt: Instant? = null,
    val sessionId: String? = null, val startedAt: Instant? = null,
) { val isRecording get() = status == "recording"; val isPaused get() = status == "paused" }

/** The microphone level and speech flag while Rewind records. They change per audio frame, so they are not in [EchoRecordingState]: only meter views read them. */
data class EchoMeter(val level: Float = 0f, val speech: Boolean = false)

/** Recovery may finish after recording starts, or after the same account signs in again. */
internal class EchoRecoveryState(private val state: MutableStateFlow<EchoRecordingState>) {
    internal data class Ticket(val accountId: String, val generation: Long, val sessionToken: String)
    private var accountId: String? = null
    private var sessionToken: String? = null
    private var generation = 0L

    @Synchronized fun begin(nextAccountId: String?, nextSessionToken: String? = nextAccountId): Ticket? {
        if (nextAccountId == accountId && nextSessionToken == sessionToken) return null
        accountId = nextAccountId
        sessionToken = nextSessionToken
        generation += 1
        state.value = EchoRecordingState()
        return nextAccountId?.let { Ticket(it, generation, requireNotNull(nextSessionToken)) }
    }

    @Synchronized fun complete(ticket: Ticket, currentAccountId: String?, pendingBatches: Int, message: String?, currentSessionToken: String? = currentAccountId): Boolean {
        if (ticket.generation != generation || ticket.accountId != accountId || ticket.accountId != currentAccountId || ticket.sessionToken != sessionToken || ticket.sessionToken != currentSessionToken) return false
        state.update { current -> current.copy(pendingBatches = pendingBatches, message = current.message ?: message) }
        return true
    }
}

/** The Application installs an account-bound client provider, also used by restarted workers. */
object NativeBridge {
    @Volatile private var provider: () -> NativeAccount? = { null }
    @Volatile private var legacyProvider: () -> NativeAccount? = { null }
    @Volatile private var personalIsOpen: () -> Boolean = { false }
    private lateinit var application: Context
    internal val mutableRecording = MutableStateFlow(EchoRecordingState())
    val recording: StateFlow<EchoRecordingState> = mutableRecording
    internal val mutableMeter = MutableStateFlow(EchoMeter())
    val meter: StateFlow<EchoMeter> = mutableMeter
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val recovery = EchoRecoveryState(mutableRecording)
    private val recoveryJobs = java.util.concurrent.ConcurrentHashMap<String, kotlinx.coroutines.Job>()

    fun install(context: Context, accountProvider: () -> NativeAccount?, legacyProvider: () -> NativeAccount?, personalIsOpen: () -> Boolean) {
        application = context.applicationContext
        provider = accountProvider
        this.legacyProvider = legacyProvider
        this.personalIsOpen = personalIsOpen
        EchoUploadWorker.scheduleMaintenance(application)
    }
    internal fun account() = provider()
    internal fun uploadAccount(accountId: String?): NativeAccount? =
        if (accountId == null) account() else account()?.takeIf { it.accountId == accountId }
            ?: legacyProvider()?.takeIf { it.accountId == accountId }

    internal fun recoverLegacy(context: Context) {
        val legacy = legacyProvider() ?: return
        val id = legacy.accountId
        if (!store(context, id).directory.exists()) return
        val job = scope.launch(start = CoroutineStart.LAZY) {
            store(context, id).recover()
            if (uploadAccount(id) !== legacy) return@launch
            flushSessionEnds(context, legacy)
            EchoUploadWorker.enqueue(context, id, replace = true)
        }
        recoveryJobs.put(id, job)?.cancel()
        job.start()
    }

    fun rewindBelongsTo(accountId: String): Boolean = account()?.accountId == accountId
    internal fun store(context: Context, accountId: String) = EchoBatchStore(File(context.filesDir, "echo"), accountId, AacSpeechEncoder)
    suspend fun deleteAccountData(context: Context, accountId: String) {
        recoveryJobs.remove(accountId)?.join()
        EchoRecordingService.finishForDeletion(accountId)
        EchoUploadWorker.deleteAccountFiles(context, accountId)
        context.getSharedPreferences("native_preferences", Context.MODE_PRIVATE).edit()
            .remove("wifi_${sha256(accountId.toByteArray())}").remove("location_${sha256(accountId.toByteArray())}")
            .remove("length_${sha256(accountId.toByteArray())}").remove("session_ends_${sha256(accountId.toByteArray())}").commit()
    }

    /** Every recording is a session with a length chosen at start (contracts/echo-sessions.md). */
    val sessionLengthSeconds = listOf(3600L, 7200L, 10800L, 28800L)
    /** A Free account records up to an hour (contracts/subscriptions.md). */
    const val freeMaxLengthSeconds = 3600L
    fun lengthLabel(seconds: Long): String = (seconds / 3600).let { if (it == 1L) "1 hour" else "$it hours" }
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
    internal fun pendingSessionStarts(context: Context, accountId: String): PendingSessionStarts {
        val preferences = context.getSharedPreferences("native_preferences", Context.MODE_PRIVATE)
        val key = "session_starts_${sha256(accountId.toByteArray())}"
        return PendingSessionStarts({ preferences.getString(key, null) }, { value -> preferences.edit().apply { if (value == null) remove(key) else putString(key, value) }.apply() })
    }
    /** Local session metadata only; never read another account's pending audio for the library. */
    fun pendingRewindSessions(context: Context, accountId: String): List<ai.impo.client.EchoSession> {
        if (account()?.accountId != accountId) return emptyList()
        val ends = pendingSessionEnds(context, accountId).pending.associateBy { it.sessionId }
        return pendingSessionStarts(context, accountId).pending.map { start ->
            ai.impo.client.EchoSession(id = start.sessionId, startedAt = Instant.ofEpochMilli(start.startedAt).toString(),
                plannedEndAt = Instant.ofEpochMilli(start.plannedEndAt).toString(), endedAt = ends[start.sessionId]?.let { Instant.ofEpochMilli(it.endedAt).toString() },
                status = "local", timeZone = start.timeZone)
        }.sortedByDescending { it.startedAt }
    }
    /** Sends the starts and ends this device still owes for the account; called at start, at stop and on each foreground refresh. */
    fun flushSessionEnds(context: Context, target: NativeAccount? = account()) {
        val current = target ?: return
        scope.launch { syncPendingSessions(context, current) }
    }

    internal suspend fun syncPendingSessions(context: Context, current: NativeAccount): Boolean {
        fun checkLogin() = requireCurrentRewindUpload(current.captureSession, uploadAccount(current.accountId)?.captureSession)
        val starts = pendingSessionStarts(context, current.accountId)
        val ends = pendingSessionEnds(context, current.accountId)
        starts.flush { start ->
            checkLogin()
            current.api.startEchoSession(start.sessionId, Instant.ofEpochMilli(start.startedAt), Instant.ofEpochMilli(start.plannedEndAt), start.timeZone)
            checkLogin()
        }
        ends.flush { id, endedAt, reason ->
            checkLogin()
            current.api.endEchoSession(id, endedAt, reason)
            checkLogin()
        }
        return starts.pending.isEmpty() && ends.pending.isEmpty()
    }

    /** Invoke after restoring or switching identity. Recovery never restarts the microphone. */
    fun accountChanged(context: Context) {
        val current = account()
        EchoRecordingService.accountChanged()
        val ticket = recovery.begin(current?.accountId, current?.captureSession?.token) ?: return
        recoveryJobs[ticket.accountId] = scope.launch {
            val store = store(context, ticket.accountId)
            val errors = store.recover()
            val now = account()
            if (recovery.complete(ticket, now?.accountId, store.pendingCount(), errors.firstOrNull(), now?.captureSession?.token)) {
                EchoUploadWorker.enqueue(context, ticket.accountId)
            }
        }
    }

    fun startEcho(context: Context, includeLocation: Boolean = false, lengthSeconds: Long = sessionLengthSeconds(context)) {
        if (!personalIsOpen()) return
        if (account() == null) { mutableRecording.value = EchoRecordingState(message = "Sign in to use Rewind."); return }
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            mutableRecording.value = EchoRecordingState(message = "Microphone access is off. Enable it in Android settings to start Rewind."); return
        }
        if (lengthSeconds !in sessionLengthSeconds) return
        setSessionLengthSeconds(context, lengthSeconds)
        sendStart(context, EchoRecordingService.ACTION_START, includeLocation, lengthSeconds)
    }
    fun resumeEcho(context: Context) {
        if (recording.value.sessionId != null || personalIsOpen()) sendStart(context, EchoRecordingService.ACTION_RESUME, null)
    }
    fun pauseEcho(context: Context) { EchoRecordingService.control(EchoRecordingService.ACTION_PAUSE) }
    fun stopEcho(context: Context) {
        if (!EchoRecordingService.control(EchoRecordingService.ACTION_STOP))
            mutableRecording.value = recording.value.copy(status = "stopped"); mutableMeter.value = EchoMeter()
    }
    private fun sendStart(context: Context, action: String, location: Boolean?, lengthSeconds: Long? = null) {
        val capturedAccount = account() ?: return
        if (VoiceMicrophone.inUse.value) {
            mutableRecording.update { it.copy(message = "Finish voice input before starting Rewind.") }
            return
        }
        runCatching {
            val intent = Intent(context, EchoRecordingService::class.java).setAction(action)
                .putExtra(EchoRecordingService.EXTRA_SESSION, capturedAccount.captureSession.token)
            location?.let { intent.putExtra("includeLocation", it) }
            lengthSeconds?.let { intent.putExtra(EchoRecordingService.EXTRA_LENGTH_SECONDS, it) }
            ContextCompat.startForegroundService(context, intent)
        }.onFailure { if (account() === capturedAccount) mutableRecording.value = recording.value.copy(status = "paused", message = "Couldn't start the microphone. Close other apps that use the microphone and try again.") }
    }
    fun wifiOnly(context: Context, accountId: String? = account()?.accountId): Boolean = context.getSharedPreferences("native_preferences", Context.MODE_PRIVATE)
        .getBoolean("wifi_${accountId?.let { sha256(it.toByteArray()) }}", false)
    fun setWifiOnly(context: Context, enabled: Boolean) {
        val accountId = account()?.accountId ?: return
        if (wifiOnly(context, accountId) == enabled) return
        context.getSharedPreferences("native_preferences", Context.MODE_PRIVATE).edit()
            .putBoolean("wifi_${sha256(accountId.toByteArray())}", enabled).apply()
        EchoUploadWorker.enqueue(context, accountId, replace = true)
    }
    fun retryUploads(context: Context) { account()?.let { EchoUploadWorker.enqueue(context, it.accountId, replace = true) } }
    fun setRecordingLocation(context: Context, enabled: Boolean) {
        val id = account()?.accountId ?: return
        val preferences = context.getSharedPreferences("native_preferences", Context.MODE_PRIVATE)
        val key = "location_${sha256(id.toByteArray())}"
        if (preferences.getBoolean(key, false) == enabled) return
        preferences.edit().putBoolean(key, enabled).apply()
        if (!enabled) EchoRecordingService.disableLocation()
    }
    internal fun refreshPending(context: Context, accountId: String) {
        val count = store(context, accountId).pendingCount()
        if (account()?.accountId == accountId) mutableRecording.update { it.copy(pendingBatches = count) }
    }
}

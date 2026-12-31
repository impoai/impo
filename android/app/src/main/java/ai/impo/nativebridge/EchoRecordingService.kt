package ai.impo.nativebridge

import ai.impo.appString
import ai.impo.R
import android.Manifest
import android.app.*
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.media.*
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import java.time.Duration
import java.time.Instant
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.sqrt
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

internal class CaptureStats {
    @Volatile var frames = 0L
    @Volatile var silencedFrames = 0L
    @Volatile var silencedReported = false
    val seconds: Long get() = (frames + silencedFrames) * 512 / EchoBatchStore.SAMPLE_RATE
}

/** Explicit user-started foreground capture. START_NOT_STICKY prevents surprise microphone restarts. */
class EchoRecordingService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate +
        CoroutineExceptionHandler { _, failure -> requestStop(RewindStop.CAPTURE, failure) })
    private val transition = Mutex()
    private var capture: Job? = null
    private var closer: Job? = null
    private val deadline = EchoStopDeadline()
    private var stopTimer: Job? = null
    private var closing = false
    private var owner: NativeAccount? = null
    private var session: PhoneCapture? = null
    private lateinit var language: String
    private var sessionId = ""
    private var sessionLength: Duration? = null
    private val stats = CaptureStats()
    @Volatile private var recorder: AudioRecord? = null
    @Volatile private var waitingForMicrophone = false

    override fun onCreate() {
        super.onCreate()
        activeService = java.lang.ref.WeakReference(this)
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(CHANNEL, appString(R.string.common_rewind), NotificationManager.IMPORTANCE_LOW)
                .apply { description = appString(R.string.echo_recording_service_controls_for_the_rewind_you); setSound(null, null) })
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(END_CHANNEL, appString(R.string.echo_recording_service_rewind_stopped), NotificationManager.IMPORTANCE_DEFAULT)
                .apply { description = appString(R.string.echo_recording_service_when_a_rewind_stops_on); setShowBadge(false) })
    }
    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val action = intent?.action
        if (intent != null && action == ACTION_START) { start(intent); return START_NOT_STICKY }
        if (closing) return START_NOT_STICKY
        val holder = owner
        val accepted = holder?.captureSession?.let { it.accepts(intent?.getStringExtra(EXTRA_SESSION), it) } == true
        if (action in setOf(ACTION_RESUME, ACTION_PAUSE, ACTION_STOP) && (holder == null || !accepted)) {
            if (owner == null) stopSelf()
            return START_NOT_STICKY
        }
        when (action) {
            ACTION_RESUME -> scope.launch { transition.withLock { resume(holder ?: return@withLock) } }
            ACTION_PAUSE -> scope.launch { transition.withLock { pause() } }
            ACTION_STOP -> scope.launch { transition.withLock { finish(RewindStop.USER) } }
            ACTION_ACCOUNT_CHANGED -> {
                checkAccount()
                if (owner == null) stopSelf()
            }
            else -> if (owner == null) stopSelf()
        }
        return START_NOT_STICKY
    }

    private fun start(intent: Intent) {
        val account = NativeBridge.account()
        val pending = NativeBridge.recording.value
        val fresh = owner == null && !closing && account != null && pending.isStarting &&
            pending.sessionId != null && pending.sessionId == intent.getStringExtra(EXTRA_REQUEST) &&
            account.captureSession.accepts(intent.getStringExtra(EXTRA_SESSION), account.captureSession)
        if (fresh) {
            sessionId = checkNotNull(pending.sessionId)
            language = intent.getStringExtra(EXTRA_LANGUAGE)?.takeIf { it in PhoneSpeech.languages }
                ?: NativeBridge.phoneLanguage(this, checkNotNull(account).accountId)
        }
        val foreground = enterForeground()
        if (!fresh || account == null) {
            if (owner == null) {
                if (pending.isStarting && pending.sessionId == intent.getStringExtra(EXTRA_REQUEST))
                    NativeBridge.mutableRecording.compareAndSet(pending, EchoRecordingState(message = appString(R.string.phone_start_retry)))
                if (!NativeBridge.recording.value.isStarting) quit()
            }
            return
        }
        if (!foreground) { refuse(appString(R.string.echo_recording_service_open_impo_to_resume_microphone)); return }
        if (VoiceMicrophone.inUse.value) { refuse(appString(R.string.echo_recording_service_finish_voice_input_before_starting)); return }
        if (!hasMicrophonePermission()) { refuse(appString(R.string.echo_recording_service_sign_in_and_allow_microphone)); return }
        owner = account
        sessionLength = intent.getLongExtra(EXTRA_LENGTH_SECONDS, 0L)
            .takeIf { it > 0 && it in NativeBridge.sessionLengthSeconds }?.let(Duration::ofSeconds)
        scope.launch { transition.withLock { withContext(NonCancellable) { begin(account) } } }
    }

    private fun enterForeground(): Boolean = try {
        val microphoneType = if (Build.VERSION.SDK_INT >= 30) ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE else 0
        val types = microphoneType
        if (Build.VERSION.SDK_INT >= 29) startForeground(NOTIFICATION_ID, notification(), types)
        else startForeground(NOTIFICATION_ID, notification())
        true
    } catch (failure: Exception) {
        NativeBridge.report("rewind_foreground_refused", failure)
        false
    }

    private fun refuse(message: String) {
        publish { EchoRecordingState(message = message) }
        quit()
    }

    private fun quit() {
        closing = true
        stopForeground(STOP_FOREGROUND_REMOVE); stopSelf()
    }

    private suspend fun begin(account: NativeAccount) {
        if (closing || NativeBridge.account() !== account) {
            refuse(appString(R.string.echo_recording_service_sign_in_to_use_rewind))
            return
        }
        val startedAt = Instant.now()
        val store = PhoneRewindStore(this, account)
        val candidate = try {
            withContext(Dispatchers.IO) {
                val request = NativeBridge.recording.value.takeIf { it.sessionId == sessionId }
                store.open(sessionId, language, startedAt.toEpochMilli(), request?.notesGrant)
            }
        } catch (_: Exception) {
            refuse(checkNotNull(RewindStop.STORAGE.message))
            return
        }
        session = candidate
        if (closing || NativeBridge.account() !== account) {
            close(RewindStop.ACCOUNT)
            stopSelf()
            return
        }
        deadline.start(startedAt, sessionLength)
        if (sessionLength != null) armStopTimer()
        publish { it.copy(stopAt = deadline.plannedEndAt, startedAt = startedAt) }
        refreshNotification()
        capture = scope.launch(Dispatchers.IO) { record(account, candidate) }
    }

    private fun resume(account: NativeAccount) {
        val active = session ?: return
        if (closing || capture?.isActive == true) return
        if (VoiceMicrophone.inUse.value) {
            publish { it.copy(message = appString(R.string.echo_recording_service_finish_voice_input_before_starting)) }
            refreshNotification()
            return
        }
        if (deadline.expired()) { requestStop(RewindStop.LENGTH); return }
        publish { it.copy(status = "starting", inputSilenced = false, message = null) }
        refreshNotification()
        capture = scope.launch(Dispatchers.IO) { record(account, active) }
    }

    private suspend fun pause() {
        if (closing || session == null) return
        val previous = capture; stopCapture(); previous?.join(); capture = null
        if (closing) return
        NativeBridge.mutableMeter.value = EchoMeter()
        publish { it.copy(status = "paused", inputSilenced = false, message = null) }
        refreshNotification()
    }

    @Suppress("MissingPermission")
    private suspend fun record(account: NativeAccount, session: PhoneCapture) {
        var audio: AudioRecord? = null
        var stop: RewindStop? = null
        var problem: Throwable? = null
        val inputSilenced = AtomicBoolean(false)
        var recordingCallback: AudioManager.AudioRecordingCallback? = null
        val wakeLock = getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "impo:echo")
            .apply { setReferenceCounted(false) }
        var renewedAt = 0L
        try {
            currentCoroutineContext().ensureActive()
            if (!hasMicrophonePermission()) throw CaptureFailure(RewindStop.PERMISSION)
            val opened = openMicrophone()
            audio = opened
            recorder = opened
            if (Build.VERSION.SDK_INT >= 29) {
                val audioSession = opened.audioSessionId
                val callback = object : AudioManager.AudioRecordingCallback() {
                    override fun onRecordingConfigChanged(configurations: MutableList<AudioRecordingConfiguration>) {
                        configurations.firstOrNull { it.clientAudioSessionId == audioSession }?.let { inputSilenced.set(it.isClientSilenced) }
                    }
                }
                opened.registerAudioRecordingCallback(ContextCompat.getMainExecutor(this), callback)
                recordingCallback = callback
            }
            val expired = withContext(Dispatchers.Main.immediate) {
                currentCoroutineContext().ensureActive()
                if (owner !== account || NativeBridge.account() !== account) throw CaptureFailure(RewindStop.ACCOUNT)
                if (VoiceMicrophone.inUse.value) throw CaptureFailure(RewindStop.MICROPHONE, detail = "stage=voice_input")
                if (deadline.expired()) return@withContext true
                try { opened.startRecording() } catch (failure: Exception) { throw CaptureFailure(RewindStop.MICROPHONE, failure, "stage=start") }
                if (Build.VERSION.SDK_INT >= 29) inputSilenced.set(opened.activeRecordingConfiguration?.isClientSilenced == true)
                false
            }
            if (expired) { requestStop(RewindStop.LENGTH); return }
            if (opened.recordingState != AudioRecord.RECORDSTATE_RECORDING) throw CaptureFailure(RewindStop.MICROPHONE, detail = "stage=state")
            val frame = ShortArray(512)
            var firstRead = true
            var levelFrame = 0
            while (currentCoroutineContext().isActive) {
                if (deadline.expired()) { requestStop(RewindStop.LENGTH); break }
                if (android.os.SystemClock.elapsedRealtime() - renewedAt >= 5 * 60_000L || !wakeLock.isHeld) {
                    wakeLock.acquire(10 * 60_000L); renewedAt = android.os.SystemClock.elapsedRealtime()
                }
                if (!hasMicrophonePermission()) throw CaptureFailure(RewindStop.PERMISSION)
                if (NativeBridge.account() !== account) throw CaptureFailure(RewindStop.ACCOUNT)
                val read = opened.read(frame, 0, frame.size, AudioRecord.READ_BLOCKING)
                if (read <= 0) {
                    currentCoroutineContext().ensureActive()
                    throw CaptureFailure(RewindStop.MICROPHONE, detail = "stage=read result=$read")
                }
                val silenced = inputSilenced.get()
                try {
                    if (silenced) {
                        stats.silencedFrames++
                        session.silenced(read)
                    } else session.write(frame, read)
                } catch (failure: Exception) { throw CaptureFailure(RewindStop.STORAGE, failure) }
                currentCoroutineContext().ensureActive()
                if (firstRead || silenced != waitingForMicrophone) {
                    firstRead = false
                    if (silenced && !stats.silencedReported) {
                        stats.silencedReported = true
                        NativeBridge.report("rewind_microphone_silenced", detail = "afterSeconds=${stats.seconds}")
                    }
                    withContext(Dispatchers.Main.immediate) {
                        currentCoroutineContext().ensureActive()
                        waitingForMicrophone = silenced
                        NativeBridge.mutableMeter.value = EchoMeter()
                        publish { it.copy(status = "recording", inputSilenced = silenced,
                            message = if (silenced) appString(R.string.echo_recording_service_microphone_temporarily_unavailable_rewind_will) else null) }
                        refreshNotification()
                    }
                }
                if (silenced) continue
                stats.frames++
                if (++levelFrame % 4 == 0) {
                    var power = 0.0
                    for (index in 0 until read) {
                        val sample = frame[index] / 32768.0
                        power += sample * sample
                    }
                    val rms = sqrt(power / read).toFloat()
                    NativeBridge.mutableMeter.value = EchoMeter((rms * 5).coerceIn(0f, 1f), rms > .015f)
                }
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: CaptureFailure) {
            stop = failure.stop
            problem = failure
        } catch (failure: Exception) {
            if (currentCoroutineContext().isActive) {
                stop = RewindStop.CAPTURE
                problem = failure
            }
        } catch (failure: LinkageError) {
            stop = RewindStop.CAPTURE
            problem = failure
        } finally {
            waitingForMicrophone = false
            if (Build.VERSION.SDK_INT >= 29) recordingCallback?.let { callback -> runCatching { audio?.unregisterAudioRecordingCallback(callback) } }
            runCatching { audio?.stop() }
            runCatching { audio?.release() }
            recorder = null
            NativeBridge.mutableMeter.value = EchoMeter()
            try { session.cut() } catch (failure: Exception) {
                problem = failure
                stop = RewindStop.STORAGE
            }
            session.failure = stop ?: session.failure
            runCatching { if (wakeLock.isHeld) wakeLock.release() }
            stop?.let { requestStop(it, problem) }
        }
    }

    @Suppress("MissingPermission")
    private fun openMicrophone(): AudioRecord {
        val minimum = AudioRecord.getMinBufferSize(16000, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        if (minimum <= 0) throw CaptureFailure(RewindStop.MICROPHONE, detail = "stage=buffer result=$minimum")
        val audio = try {
            AudioRecord.Builder().setAudioSource(MediaRecorder.AudioSource.VOICE_RECOGNITION)
                .setAudioFormat(AudioFormat.Builder().setSampleRate(16000).setChannelMask(AudioFormat.CHANNEL_IN_MONO)
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT).build())
                .setBufferSizeInBytes(maxOf(minimum * 2, 16000 * 2 * 4)).build()
        } catch (failure: Exception) { throw CaptureFailure(RewindStop.MICROPHONE, failure, "stage=open") }
        if (audio.state != AudioRecord.STATE_INITIALIZED) {
            audio.release()
            throw CaptureFailure(RewindStop.MICROPHONE, detail = "stage=initialize")
        }
        return audio
    }

    private fun stopCapture() { capture?.cancel(); runCatching { recorder?.stop() } }

    private fun requestStop(stop: RewindStop, cause: Throwable? = null) {
        scope.launch { transition.withLock { finish(stop, cause) } }
    }

    private suspend fun finish(stop: RewindStop, cause: Throwable? = null) {
        if (closing) return
        close(stop, cause)?.join()
        stopForeground(STOP_FOREGROUND_REMOVE); stopSelf()
    }

    private fun close(stop: RewindStop, cause: Throwable? = null): Job? {
        closer?.let { return it }
        closing = true
        stopTimer?.cancel(); stopTimer = null
        val account = owner
        val active = session
        if (account == null || active == null) {
            publish { if (it.isStarting) EchoRecordingState(message = stop.message) else it }
            if (account != null) stop.code?.let { NativeBridge.report(it, cause, "stage=starting") }
            return null
        }
        val captureJob = capture
        stopCapture()
        NativeBridge.mutableMeter.value = EchoMeter()
        publish { it.copy(status = "stopping", message = null, uploadFailing = false) }
        refreshNotification()
        val length = sessionLength?.seconds?.let(NativeBridge::lengthLabel)
        val context = applicationContext
        val end = System.currentTimeMillis()
        return NativeBridge.scope.launch {
            val lock = context.getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "impo:echo-end")
            var message = stop.message
            try {
                runCatching { lock.acquire(60_000L) }
                captureJob?.join()
                active.drain()
                val reason = active.failure ?: stop
                message = rewindStopMessage(reason, length, 0)
                val store = PhoneRewindStore(context, account)
                store.finish(sessionId, end, reason, active.gap)
                PhoneRewindWorker.enqueue(context, account.accountId)
                reason.code?.let { NativeBridge.report(it, detail = failureDetail(cause)) }
            } catch (_: Exception) {
                message = RewindStop.STORAGE.message
                runCatching { PhoneRewindWorker.enqueue(context, account.accountId) }
            } finally {
                NativeBridge.mutableRecording.update { if (it.sessionId == sessionId) EchoRecordingState(message = message) else it }
                if (message != null && NativeBridge.account() === account)
                    announceEnd(context, appString(R.string.echo_recording_service_rewind_stopped), message.orEmpty())
                runCatching { if (lock.isHeld) lock.release() }
            }
        }.also { closer = it }
    }

    private suspend fun discard() {
        closer?.let { it.join(); capture?.join(); return }
        closing = true
        stopTimer?.cancel(); stopTimer = null
        val captureJob = capture
        stopCapture()
        captureJob?.join()
        session?.drain()
        NativeBridge.mutableRecording.update { if (it.sessionId == sessionId) EchoRecordingState() else it }
        owner?.let { account ->
            withContext(Dispatchers.IO) {
                PhoneRewindStore(applicationContext, account).finish(sessionId, System.currentTimeMillis(), RewindStop.ACCOUNT, false)
            }
        }
        stopForeground(STOP_FOREGROUND_REMOVE); stopSelf()
    }

    private fun armStopTimer() {
        stopTimer?.cancel()
        stopTimer = scope.launch {
            while (isActive) {
                val stop = deadline.plannedEndAt ?: return@launch
                val remaining = Duration.between(Instant.now(), stop).toMillis()
                if (remaining <= 0) { requestStop(RewindStop.LENGTH); return@launch }
                delay(minOf(remaining, 30_000))
            }
        }
    }

    private fun publish(change: (EchoRecordingState) -> EchoRecordingState) {
        NativeBridge.mutableRecording.update { if (it.sessionId == sessionId) change(it) else it }
    }

    private fun hasMicrophonePermission() = ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

    private fun refreshNotification() { runCatching { getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID, notification()) } }

    private fun notification(): Notification {
        val state = NativeBridge.recording.value
        val paused = state.isPaused
        val open = packageManager.getLaunchIntentForPackage(packageName)
        val content = open?.let { PendingIntent.getActivity(this, 0, it, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT) }
        fun control(action: String, request: Int) = PendingIntent.getService(this, request,
            Intent(this, EchoRecordingService::class.java).setAction(action)
                .setData(android.net.Uri.parse("impo-echo://${owner?.captureSession?.token}/$action"))
                .putExtra(EXTRA_SESSION, owner?.captureSession?.token), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val title = if (paused) appString(R.string.echo_recording_service_rewind_paused) else if (waitingForMicrophone) appString(R.string.echo_recording_service_rewind_waiting_for_microphone) else appString(R.string.common_rewind)
        val text = when {
            closing -> appString(R.string.echo_recording_service_saving_your_rewind)
            session == null || state.isStarting -> appString(R.string.echo_recording_service_starting)
            paused -> appString(R.string.echo_recording_service_microphone_paused)
            waitingForMicrophone -> appString(R.string.echo_recording_service_continues_automatically_when_the_microphone)
            else -> appString(R.string.phone_recording)
        }
        val builder = NotificationCompat.Builder(this, CHANNEL).setSmallIcon(ai.impo.R.drawable.rewind_mark)
            .setContentTitle(title).setContentText(text)
            .setContentIntent(content).setOngoing(true).setOnlyAlertOnce(true)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
        if (!closing && session != null) {
            if (!state.isStarting)
                builder.addAction(0, if (paused) appString(R.string.common_resume) else appString(R.string.common_pause), control(if (paused) ACTION_RESUME else ACTION_PAUSE, 1))
            builder.addAction(0, appString(R.string.common_stop), control(ACTION_STOP, 2))
        }
        return builder.build()
    }

    private fun checkAccount() {
        val current = owner ?: return
        if (closing || current === NativeBridge.account()) return
        requestStop(RewindStop.ACCOUNT)
    }

    override fun onDestroy() {
        if (activeService?.get() === this) activeService = null
        if (!closing) close(RewindStop.DESTROYED)
        stopCapture(); scope.cancel()
        runCatching { getSystemService(NotificationManager::class.java).cancel(NOTIFICATION_ID) }
        super.onDestroy()
    }

    companion object {
        const val ACTION_START = "ai.impo.echo.START"
        const val ACTION_PAUSE = "ai.impo.echo.PAUSE"
        const val ACTION_RESUME = "ai.impo.echo.RESUME"
        const val ACTION_STOP = "ai.impo.echo.STOP"
        const val ACTION_ACCOUNT_CHANGED = "ai.impo.echo.ACCOUNT_CHANGED"
        const val EXTRA_SESSION = "recordingSession"
        const val EXTRA_REQUEST = "recordingRequest"
        const val EXTRA_LENGTH_SECONDS = "sessionLengthSeconds"
        const val EXTRA_LANGUAGE = "speechLanguage"
        private const val CHANNEL = "echo_recording"
        private const val NOTIFICATION_ID = 2401
        private const val END_CHANNEL = "echo_stopped"
        private const val END_NOTIFICATION_ID = 2402
        @Volatile private var activeService: java.lang.ref.WeakReference<EchoRecordingService>? = null

        internal fun running(): Boolean = activeService?.get() != null

        internal suspend fun finishForDeletion(accountId: String) = withContext(Dispatchers.Main.immediate) {
            val service = activeService?.get() ?: return@withContext
            if (service.owner?.accountId != accountId) return@withContext
            service.transition.withLock { service.discard() }
        }
        internal fun accountChanged() { activeService?.get()?.let { service -> service.scope.launch { service.checkAccount() } } }
        internal fun control(action: String): Boolean {
            val service = activeService?.get() ?: return false
            val token = NativeBridge.account()?.captureSession?.token
            service.scope.launch { service.onStartCommand(Intent(service, EchoRecordingService::class.java).setAction(action).putExtra(EXTRA_SESSION, token), 0, 0) }
            return true
        }
        private fun announceEnd(context: Context, title: String, body: String) {
            val manager = NotificationManagerCompat.from(context)
            if (!manager.areNotificationsEnabled()) return
            val open = context.packageManager.getLaunchIntentForPackage(context.packageName)
            val content = open?.let { PendingIntent.getActivity(context, 3, it, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT) }
            val alert = NotificationCompat.Builder(context, END_CHANNEL).setSmallIcon(ai.impo.R.drawable.rewind_mark)
                .setContentTitle(title).setContentText(body).setStyle(NotificationCompat.BigTextStyle().bigText(body))
                .setContentIntent(content).setAutoCancel(true)
                .setCategory(NotificationCompat.CATEGORY_STATUS).build()
            try { manager.notify(END_NOTIFICATION_ID, alert) } catch (_: SecurityException) {  }
        }
    }
}

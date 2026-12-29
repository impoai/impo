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
import android.net.ConnectivityManager
import android.net.Network
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import java.time.Duration
import java.time.Instant
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.abs
import kotlin.math.sqrt
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

internal class CaptureStats {
    @Volatile var frames = 0L
    @Volatile var speechFrames = 0L
    @Volatile var silencedFrames = 0L
    @Volatile var peak = 0
    @Volatile var silencedReported = false
    val seconds: Long get() = (frames + silencedFrames) * 512 / EchoBatchStore.SAMPLE_RATE
    fun detail(): String = "frames=$frames speechFrames=$speechFrames silencedFrames=$silencedFrames peakPercent=${peak * 100 / 32768}"
}

/** Explicit user-started foreground capture. START_NOT_STICKY prevents surprise microphone restarts. */
class EchoRecordingService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate +
        CoroutineExceptionHandler { _, failure -> requestStop(RewindStop.CAPTURE, failure) })
    private val transition = Mutex()
    private var capture: Job? = null
    private var uploads: Job? = null
    private var closer: Job? = null
    private val deadline = EchoStopDeadline()
    private var stopTimer: Job? = null
    private var closing = false
    private var owner: NativeAccount? = null
    private var session: RewindSession? = null
    private var startAudio: String? = null
    private var networkCallback: ConnectivityManager.NetworkCallback? = null
    private val streamId = UUID.randomUUID().toString()
    private val sessionId = UUID.randomUUID().toString()
    private var sessionLength: Duration? = null
    private val stats = CaptureStats()
    @Volatile private var includeLocation = false
    @Volatile private var recorder: AudioRecord? = null
    @Volatile private var activeLocation: RecordingLocation? = null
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
        val fresh = owner == null && !closing && account != null &&
            account.captureSession.accepts(intent.getStringExtra(EXTRA_SESSION), account.captureSession)
        if (fresh) {
            includeLocation = intent.getBooleanExtra("includeLocation", false)
            startAudio = intent.getStringExtra(EXTRA_AUDIO)?.takeIf { it in ai.impo.client.RewindAudio.all }
            NativeBridge.mutableRecording.value = EchoRecordingState(status = "starting")
        }
        val foreground = enterForeground()
        if (!fresh || account == null) {
            if (owner == null && !closing) refuse(appString(R.string.echo_recording_service_sign_in_to_use_rewind)) else if (owner == null) quit()
            return
        }
        if (!foreground) { refuse(appString(R.string.echo_recording_service_open_impo_to_resume_microphone)); return }
        if (VoiceMicrophone.inUse.value) { refuse(appString(R.string.echo_recording_service_finish_voice_input_before_starting)); return }
        if (!hasMicrophonePermission()) { refuse(appString(R.string.echo_recording_service_sign_in_and_allow_microphone)); return }
        owner = account
        getSharedPreferences("native_preferences", MODE_PRIVATE).edit()
            .putBoolean("location_${sha256(account.accountId.toByteArray())}", includeLocation).apply()
        sessionLength = intent.getLongExtra(EXTRA_LENGTH_SECONDS, 0L).takeIf { it in NativeBridge.sessionLengthSeconds }?.let(Duration::ofSeconds)
            ?: Duration.ofSeconds(NativeBridge.sessionLengthSeconds(this, account.accountId))
        scope.launch { transition.withLock { begin(account) } }
    }

    private fun enterForeground(): Boolean = try {
        val microphoneType = if (Build.VERSION.SDK_INT >= 30) ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE else 0
        val locationType = if (Build.VERSION.SDK_INT >= 29 && includeLocation && RecordingLocation.hasPermission(this))
            ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION else 0
        val types = microphoneType or locationType
        if (Build.VERSION.SDK_INT >= 29) startForeground(NOTIFICATION_ID, notification(), types)
        else startForeground(NOTIFICATION_ID, notification())
        true
    } catch (failure: Exception) {
        NativeBridge.report("rewind_foreground_refused", failure)
        false
    }

    private fun refuse(message: String) {
        NativeBridge.mutableRecording.value = EchoRecordingState(message = message)
        quit()
    }

    private fun quit() {
        closing = true
        stopForeground(STOP_FOREGROUND_REMOVE); stopSelf()
    }

    private suspend fun begin(account: NativeAccount) {
        val length = sessionLength
        if (closing || length == null) return
        val accountId = account.accountId
        val startedAt = Instant.now()
        val plannedEndAt = startedAt.plus(length)
        val local = LocalRewind(sessionId, startedAt.toEpochMilli(), plannedEndAt.toEpochMilli(), java.util.TimeZone.getDefault().id, audio = startAudio)
        val candidate = try {
            withContext(Dispatchers.IO) {
                val store = EchoBatchStore.open(NativeBridge.audioRoot(applicationContext), accountId, sessionId, AacSpeechEncoder)
                try { store.saveRecord(local) } catch (failure: Exception) { store.close(); throw failure }
                RewindSession(store, ApiRewindTransport { NativeBridge.accountFor(accountId)?.api ?: account.api },
                    NativeBridge.pendingSessionEnds(applicationContext, accountId), NativeBridge::report, ::uploadState, ::deliveryState)
            }
        } catch (cancelled: CancellationException) { throw cancelled }
          catch (failure: Exception) {
            NativeBridge.report(checkNotNull(RewindStop.STORAGE.code), failure)
            refuse(checkNotNull(RewindStop.STORAGE.message))
            return
        }
        if (closing) { withContext(Dispatchers.IO) { candidate.discard() }; return }
        session = candidate
        deadline.start(startedAt, length)
        armStopTimer()
        NativeBridge.mutableRecording.value = EchoRecordingState(status = "recording", stopAt = plannedEndAt, sessionId = sessionId, startedAt = startedAt, queued = true)
        refreshNotification()
        capture = scope.launch(Dispatchers.IO) { record(account, candidate) }
        uploads = scope.launch(Dispatchers.IO) { candidate.deliverWhileRecording { refusal -> requestStop(refusal.stop) } }
        watchNetwork(candidate)
        NativeBridge.refreshDeviceRewinds(applicationContext)
    }

    private fun watchNetwork(active: RewindSession) {
        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) { networkState(offline = false); active.nudge() }
            override fun onLost(network: Network) { networkState(offline = true) }
        }
        try {
            getSystemService(ConnectivityManager::class.java).registerDefaultNetworkCallback(callback)
            networkCallback = callback
        } catch (failure: Exception) {
            NativeBridge.report("rewind_network_watch_failed", failure)
        }
    }

    private fun unwatchNetwork() {
        val callback = networkCallback ?: return
        networkCallback = null
        runCatching { getSystemService(ConnectivityManager::class.java).unregisterNetworkCallback(callback) }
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
        publish { it.copy(status = "recording", message = null) }
        refreshNotification()
        capture = scope.launch(Dispatchers.IO) { record(account, active) }
    }

    private suspend fun pause() {
        if (closing || session == null) return
        val previous = capture; stopCapture(); previous?.join(); capture = null
        if (closing) return
        NativeBridge.mutableMeter.value = EchoMeter()
        publish { it.copy(status = "paused", message = null) }
        refreshNotification()
    }

    @Suppress("MissingPermission")
    private suspend fun record(account: NativeAccount, session: RewindSession) {
        var audio: AudioRecord? = null
        var journal: SpeechJournalWriter? = null
        var vad: SileroVad? = null
        var stop: RewindStop? = null
        var problem: Throwable? = null
        val inputSilenced = AtomicBoolean(false)
        var recordingCallback: AudioManager.AudioRecordingCallback? = null
        val wakeLock = getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "impo:echo")
            .apply { setReferenceCounted(false) }
        var renewedAt = 0L
        val segmenter = SpeechSegmenter()
        val places = EchoLocationHistory()
        var location = if (includeLocation && RecordingLocation.hasPermission(this)) RecordingLocation(this, places) else null
        activeLocation = location
        fun write(events: List<SpeechSegmenter.Event>) {
            val writer = journal ?: return
            try { events.forEach(writer::accept) }
            catch (failure: SpeechEncodingFailure) { throw CaptureFailure(RewindStop.ENCODER, failure.cause) }
            catch (failure: Exception) { throw CaptureFailure(RewindStop.STORAGE, failure) }
        }
        try {
            currentCoroutineContext().ensureActive()
            if (!hasMicrophonePermission()) throw CaptureFailure(RewindStop.PERMISSION)
            val opened = openMicrophone()
            audio = opened
            recorder = opened
            val detector = try { SileroVad(this) }
                catch (failure: Exception) { throw CaptureFailure(RewindStop.VAD, failure, "stage=load") }
                catch (failure: LinkageError) { throw CaptureFailure(RewindStop.VAD, failure, "stage=load") }
            vad = detector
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
            // Identity replacement and microphone acquisition run on the same main dispatcher.
            // Model loading/recovery may have suspended long enough for this account to disappear.
            val expired = withContext(Dispatchers.Main.immediate) {
                currentCoroutineContext().ensureActive()
                if (owner !== account) throw CaptureFailure(RewindStop.ACCOUNT)
                if (VoiceMicrophone.inUse.value) throw CaptureFailure(RewindStop.MICROPHONE, detail = "stage=voice_input")
                if (deadline.expired()) return@withContext true
                try { opened.startRecording() }
                catch (failure: Exception) { throw CaptureFailure(RewindStop.MICROPHONE, failure, "stage=start") }
                if (Build.VERSION.SDK_INT >= 29) inputSilenced.set(opened.activeRecordingConfiguration?.isClientSilenced == true)
                false
            }
            if (expired) { requestStop(RewindStop.LENGTH); return }
            if (opened.recordingState != AudioRecord.RECORDSTATE_RECORDING) throw CaptureFailure(RewindStop.MICROPHONE, detail = "stage=state")
            val writer = try { SpeechJournalWriter(session.store, streamId, Instant.now(), places, session::partSealed) }
                catch (failure: Exception) { throw CaptureFailure(RewindStop.STORAGE, failure) }
            journal = writer
            withContext(Dispatchers.Main) {
                if (includeLocation && activeLocation === location && owner === account) location?.start()
                else location?.stop()
            }
            val frame = ShortArray(512)
            var count = 0
            var levelFrame = 0
            while (currentCoroutineContext().isActive) {
                if (deadline.expired()) { requestStop(RewindStop.LENGTH); break }
                if (android.os.SystemClock.elapsedRealtime() - renewedAt >= 5 * 60_000L || !wakeLock.isHeld) {
                    wakeLock.acquire(10 * 60_000L); renewedAt = android.os.SystemClock.elapsedRealtime()
                }
                if (!hasMicrophonePermission()) throw CaptureFailure(RewindStop.PERMISSION)
                val read = opened.read(frame, count, frame.size - count, AudioRecord.READ_BLOCKING)
                if (!currentCoroutineContext().isActive) break
                if (deadline.expired()) { requestStop(RewindStop.LENGTH); break }
                if (read <= 0) throw CaptureFailure(RewindStop.MICROPHONE, detail = "stage=read result=$read")
                count += read
                if (count < frame.size) continue
                count = 0
                // Android 10+ keeps this AudioRecord alive while a higher-priority app owns
                // the input. Releasing it here would discard the OS's automatic handback.
                val silenced = inputSilenced.get()
                if (silenced) { stats.silencedFrames++; write(segmenter.skip(frame.size)) }
                if (silenced != waitingForMicrophone) {
                    detector.reset()
                    if (silenced && !stats.silencedReported) {
                        stats.silencedReported = true
                        NativeBridge.report("rewind_microphone_silenced", detail = "afterSeconds=${stats.seconds}")
                    }
                    withContext(Dispatchers.Main.immediate) {
                        currentCoroutineContext().ensureActive()
                        waitingForMicrophone = silenced
                        NativeBridge.mutableMeter.value = EchoMeter()
                        publish { it.copy(
                            message = if (silenced) appString(R.string.echo_recording_service_microphone_temporarily_unavailable_rewind_will) else null) }
                        if (silenced) {
                            location?.stop()
                            if (activeLocation === location) activeLocation = null
                            location = null
                        } else if (includeLocation && RecordingLocation.hasPermission(this@EchoRecordingService)) {
                            location = RecordingLocation(this@EchoRecordingService, places)
                            activeLocation = location
                            location?.start()
                        }
                        refreshNotification()
                    }
                }
                // Do not run VAD or save system-silenced samples. The sample clock still
                // advances, so speech after the gap keeps its actual capture timestamps.
                if (silenced) continue
                val probability = try { detector.probability(frame) }
                    catch (failure: Exception) { throw CaptureFailure(RewindStop.VAD, failure, "stage=run") }
                stats.frames++
                if (probability >= .5f) stats.speechFrames++
                val loudest = frame.maxOf { abs(it.toInt()) }
                if (loudest > stats.peak) stats.peak = loudest
                write(segmenter.consume(frame.copyOf(), probability))
                if (++levelFrame % 4 == 0) {
                    val rms = sqrt(frame.sumOf { val value = it.toDouble() / 32768; value * value } / frame.size).toFloat()
                    NativeBridge.mutableMeter.value = EchoMeter((rms * 5).coerceIn(0f, 1f), segmenter.isSpeaking)
                }
            }
        } catch (cancelled: CancellationException) { throw cancelled }
          catch (failure: CaptureFailure) { stop = failure.stop; problem = failure }
          catch (failure: Exception) { stop = RewindStop.CAPTURE; problem = failure }
          catch (failure: LinkageError) { stop = RewindStop.CAPTURE; problem = failure }
          finally {
            waitingForMicrophone = false
            if (Build.VERSION.SDK_INT >= 29) recordingCallback?.let { callback -> runCatching { audio?.unregisterAudioRecordingCallback(callback) } }
            runCatching { audio?.stop() }; audio?.release(); recorder = null
            NativeBridge.mutableMeter.value = EchoMeter()
            location?.stop()
            if (activeLocation === location) activeLocation = null
            try { write(segmenter.finish()); journal?.close() }
            catch (failure: Exception) {
                if (stop == null) {
                    problem = failure as? CaptureFailure ?: CaptureFailure(if (failure is SpeechEncodingFailure) RewindStop.ENCODER else RewindStop.STORAGE, failure.cause ?: failure)
                    stop = (problem as CaptureFailure).stop
                }
            }
            runCatching { vad?.close() }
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
                // Four seconds: this loop also seals each segment, encoding up to 30 s of it to
                // AAC (well under a second), and the sample clock must not lose what arrives meanwhile.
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
            if (NativeBridge.recording.value.isStarting) NativeBridge.mutableRecording.value = EchoRecordingState(message = stop.message)
            if (account != null) stop.code?.let { NativeBridge.report(it, cause, "stage=starting") }
            return null
        }
        unwatchNetwork()
        val captureJob = capture
        val uploadJob = uploads
        stopCapture()
        NativeBridge.mutableMeter.value = EchoMeter()
        publish { it.copy(status = "stopping", message = null, uploadFailing = false) }
        refreshNotification()
        val length = sessionLength?.seconds?.let(NativeBridge::lengthLabel)
        return closeSession(applicationContext, account.accountId, active, stop, cause, captureJob, uploadJob, length, stats).also { closer = it }
    }

    private suspend fun discard() {
        closer?.let { it.join(); capture?.join(); return }
        closing = true
        stopTimer?.cancel(); stopTimer = null
        unwatchNetwork()
        val captureJob = capture
        val uploadJob = uploads
        stopCapture(); captureJob?.join(); uploadJob?.cancelAndJoin()
        val active = session
        withContext(Dispatchers.IO) { active?.discard() }
        stopForeground(STOP_FOREGROUND_REMOVE); stopSelf()
    }

    private fun armStopTimer() {
        stopTimer?.cancel()
        stopTimer = scope.launch {
            while (isActive) {
                val stop = deadline.plannedEndAt ?: return@launch
                val remaining = Duration.between(Instant.now(), stop).toMillis()
                if (remaining <= 0) { requestStop(RewindStop.LENGTH); return@launch }
                val now = Instant.now()
                session?.let { active -> withContext(Dispatchers.IO) { active.alive(now) } }
                delay(minOf(remaining, 30_000))
            }
        }
    }

    private fun deliveryState(record: LocalRewind) {
        scope.launch {
            if (closing) return@launch
            publish { it.copy(queued = !record.registered) }
            refreshNotification()
            NativeBridge.refreshDeviceRewinds(applicationContext)
        }
    }

    private fun uploadState(failing: Boolean) {
        scope.launch {
            if (closing) return@launch
            publish { it.copy(uploadFailing = failing) }
            refreshNotification()
        }
    }

    private fun networkState(offline: Boolean) {
        scope.launch {
            if (closing || NativeBridge.recording.value.offline == offline) return@launch
            publish { it.copy(offline = offline) }
            refreshNotification()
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
            session == null -> appString(R.string.echo_recording_service_starting)
            state.syncStatus != null -> state.syncStatus
            paused -> appString(R.string.echo_recording_service_microphone_paused)
            waitingForMicrophone -> appString(R.string.echo_recording_service_continues_automatically_when_the_microphone)
            else -> appString(R.string.echo_recording_service_uploading_while_rewind_is_on)
        }
        val builder = NotificationCompat.Builder(this, CHANNEL).setSmallIcon(ai.impo.R.drawable.rewind_mark)
            .setContentTitle(title).setContentText(text)
            .setContentIntent(content).setOngoing(true).setOnlyAlertOnce(true)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
        if (!closing && session != null) {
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
        unwatchNetwork()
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
        const val EXTRA_LENGTH_SECONDS = "sessionLengthSeconds"
        const val EXTRA_AUDIO = "rewindAudio"
        private const val CHANNEL = "echo_recording"
        private const val NOTIFICATION_ID = 2401
        private const val END_CHANNEL = "echo_stopped"
        private const val END_NOTIFICATION_ID = 2402
        private const val CAPTURE_JOIN_MS = 5_000L
        private const val NO_PARTS_AFTER_SECONDS = 60L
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
        internal fun disableLocation() {
            activeService?.get()?.let { service ->
                service.includeLocation = false
                service.activeLocation?.stop(); service.activeLocation = null
            }
        }

        private fun closeSession(context: Context, accountId: String, session: RewindSession, stop: RewindStop, cause: Throwable?,
            capture: Job?, uploads: Job?, length: String?, stats: CaptureStats): Job = NativeBridge.scope.launch {
            val endedAt = Instant.now()
            val wakeLock = context.getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "impo:echo-end")
                .apply { setReferenceCounted(false) }
            var message: String? = stop.message
            var unsaved: String? = null
            try {
                wakeLock.acquire(60_000L)
                stop.code?.let { code ->
                    val origin = (cause as? CaptureFailure)?.cause ?: cause?.takeUnless { it is CaptureFailure }
                    val detail = listOfNotNull((cause as? CaptureFailure)?.detail, failureDetail(origin),
                        if (stop == RewindStop.ACCOUNT) "now=${accountNow(accountId)}" else null).joinToString(" ").ifEmpty { null }
                    NativeBridge.report(code, origin, detail)
                }
                uploads?.cancel()
                withTimeoutOrNull(CAPTURE_JOIN_MS) { capture?.join() }
                uploads?.join()
                val keepCapture = stop != RewindStop.ACCOUNT && stop != RewindStop.CONSENT && stop != RewindStop.PLAN
                if (keepCapture && capture != null && !capture.isCompleted) {
                    session.recordStop(stop.reason, endedAt)
                    capture.invokeOnCompletion {
                        session.store.detach()
                        if (!session.record.unavailable) EchoUploadWorker.enqueue(context, accountId)
                        NativeBridge.refreshDeviceRewinds(context)
                    }
                    if (message == null) message = RewindCopy.QUEUED
                    return@launch
                }
                val finish = session.finish(stop.reason, endedAt, keepCapture)
                unsaved = rewindUnsaved(finish.droppedParts, session.droppedMs)
                message = rewindStopMessage(stop, length, finish.droppedParts, session.droppedMs) ?: RewindCopy.QUEUED.takeIf { finish.kept }
                if (session.sealedParts == 0 && stats.seconds >= NO_PARTS_AFTER_SECONDS) NativeBridge.report("rewind_no_parts", detail = stats.detail())
                if (finish.endPending || finish.kept && !session.record.unavailable) EchoUploadWorker.enqueue(context, accountId)
                NativeBridge.refreshDeviceRewinds(context)
            } catch (failure: Exception) {
                NativeBridge.report("rewind_close_failed", failure)
            } finally {
                NativeBridge.mutableRecording.update { if (it.sessionId == session.sessionId) EchoRecordingState(message = message) else it }
                when (stop) {
                    RewindStop.USER -> Unit
                    RewindStop.LENGTH -> announceEnd(context, appString(if (unsaved == null) R.string.echo_recording_service_rewind_saved else R.string.echo_recording_service_rewind_stopped), listOfNotNull(length?.let { appString(R.string.echo_recording_service_it_stopped_after_the_1, it) },
                        unsaved).joinToString(" "))
                    else -> announceEnd(context, appString(R.string.echo_recording_service_rewind_stopped), message.orEmpty())
                }
                runCatching { if (wakeLock.isHeld) wakeLock.release() }
            }
        }

        private fun accountNow(accountId: String): String {
            val now = NativeBridge.account()
            return if (now == null) "signedOut" else if (now.accountId == accountId) "sameAccount" else "otherAccount"
        }

        /**
         * A Rewind that stopped without the person's tap says so (contracts/echo-sessions.md, End alert). The foreground
         * notification goes away with the service, so this one stays; the system decides how it shows while Impo is open.
         */
        private fun announceEnd(context: Context, title: String, body: String) {
            val manager = NotificationManagerCompat.from(context)
            if (!manager.areNotificationsEnabled()) return
            val open = context.packageManager.getLaunchIntentForPackage(context.packageName)
            val content = open?.let { PendingIntent.getActivity(context, 3, it, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT) }
            val alert = NotificationCompat.Builder(context, END_CHANNEL).setSmallIcon(ai.impo.R.drawable.rewind_mark)
                .setContentTitle(title).setContentText(body).setStyle(NotificationCompat.BigTextStyle().bigText(body))
                .setContentIntent(content).setAutoCancel(true)
                .setCategory(NotificationCompat.CATEGORY_STATUS).build()
            try { manager.notify(END_NOTIFICATION_ID, alert) } catch (_: SecurityException) { /* permission withdrawn meanwhile */ }
        }
    }
}

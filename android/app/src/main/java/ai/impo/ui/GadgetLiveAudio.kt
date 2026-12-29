package ai.impo.ui

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.AudioRecordingConfiguration
import android.media.AudioTrack
import android.media.MediaRecorder
import android.media.audiofx.AcousticEchoCanceler
import android.media.audiofx.NoiseSuppressor
import android.os.Build
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.abs
import kotlin.math.max

/**
 * Microphone in, voice out, for a gadget's Live (contracts/client-protocol.md, Gadget Live).
 * 16 kHz 16-bit mono frames of 40 ms leave continuously (silence too, or the brain never hears a
 * turn end) and 24 kHz 16-bit mono audio from the brain plays back to back on one track.
 * The voice-communication source and mode give the system's own echo cancellation and noise
 * suppression where the device has them; echo towards the brain is gated on the gateway.
 */
internal class GadgetLiveAudio(context: Context, private val onLost: () -> Unit = {}, private val onSilenced: (Boolean) -> Unit = {},
    private val onFrame: (ByteArray) -> Unit) {
    private val app = context.applicationContext
    private val manager = app.getSystemService(AudioManager::class.java)
    private val attributes = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build()
    private val route = CallAudioRoute(context)
    private var record: AudioRecord? = null
    private var track: AudioTrack? = null
    private var echo: AcousticEchoCanceler? = null
    private var noise: NoiseSuppressor? = null
    private var focus: AudioFocusRequest? = null
    private var recordings: AudioManager.AudioRecordingCallback? = null
    private var captureThread: Thread? = null
    private var playbackThread: Thread? = null
    private val queue = LinkedBlockingQueue<ByteArray>()
    /** Bytes handed to the track and not yet heard, estimated from its playback head. */
    private val pendingBytes = AtomicInteger(0)
    private val writtenFrames = AtomicInteger(0)
    private var previousMode = AudioManager.MODE_NORMAL
    @Volatile private var running = false
    @Volatile var muted = false
    /** Microphone level 0..1 for the animation; 0 while muted. */
    @Volatile var micLevel = 0f; private set
    @Volatile private var lastVoicePeak = 0f

    /** Voice output level 0..1 while the brain's audio plays. */
    val voiceLevel: Float get() = if (isSpeaking) lastVoicePeak else 0f
    val isSpeaking: Boolean get() = queue.isNotEmpty() || (track?.let { runCatching { it.playbackHeadPosition < writtenFrames.get() }.getOrDefault(false) } ?: false)

    /** Opens the microphone and the player. Throws when the device has no usable microphone route. */
    @SuppressLint("MissingPermission")   // The screen asks for RECORD_AUDIO before starting the audio.
    fun start() {
        val minimum = AudioRecord.getMinBufferSize(CAPTURE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        check(minimum > 0) { "Microphone initialization failed" }
        val recorder = AudioRecord.Builder().setAudioSource(MediaRecorder.AudioSource.VOICE_COMMUNICATION)
            .setAudioFormat(AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_16BIT).setSampleRate(CAPTURE_RATE).setChannelMask(AudioFormat.CHANNEL_IN_MONO).build())
            .setBufferSizeInBytes(max(minimum * 2, FRAME_BYTES * 8)).build()
        check(recorder.state == AudioRecord.STATE_INITIALIZED) { recorder.release(); "Microphone initialization failed" }
        record = recorder
        if (AcousticEchoCanceler.isAvailable()) echo = runCatching { AcousticEchoCanceler.create(recorder.audioSessionId)?.also { it.enabled = true } }.getOrNull()
        if (NoiseSuppressor.isAvailable()) noise = runCatching { NoiseSuppressor.create(recorder.audioSessionId)?.also { it.enabled = true } }.getOrNull()

        val request = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT).setAudioAttributes(attributes).setOnAudioFocusChangeListener { }.build()
        manager.requestAudioFocus(request)
        focus = request
        previousMode = manager.mode
        manager.mode = AudioManager.MODE_IN_COMMUNICATION
        route.start()

        val playback = AudioTrack.Builder().setAudioAttributes(attributes)
            .setAudioFormat(AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_16BIT).setSampleRate(PLAYBACK_RATE).setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
            .setBufferSizeInBytes(max(AudioTrack.getMinBufferSize(PLAYBACK_RATE, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT) * 2, PLAYBACK_RATE * 2 / 2))
            .setTransferMode(AudioTrack.MODE_STREAM).build()
        check(playback.state == AudioTrack.STATE_INITIALIZED) { playback.release(); "Speaker initialization failed" }
        track = playback
        playback.play()
        running = true
        recorder.startRecording()
        check(recorder.recordingState == AudioRecord.RECORDSTATE_RECORDING) { "Microphone is unavailable" }
        watchSilence(recorder)
        captureThread = Thread({ capture(recorder) }, "gadget-live-capture").apply { priority = Thread.MAX_PRIORITY; start() }
        playbackThread = Thread({ drain(playback) }, "gadget-live-playback").apply { priority = Thread.MAX_PRIORITY; start() }
    }

    private fun watchSilence(recorder: AudioRecord) {
        if (Build.VERSION.SDK_INT < 29) return
        val session = recorder.audioSessionId
        val callback = object : AudioManager.AudioRecordingCallback() {
            private var silenced = false
            override fun onRecordingConfigChanged(configurations: MutableList<AudioRecordingConfiguration>) {
                val now = configurations.firstOrNull { it.clientAudioSessionId == session }?.isClientSilenced ?: return
                if (now != silenced) { silenced = now; onSilenced(now) }
            }
        }
        recorder.registerAudioRecordingCallback(app.mainExecutor, callback)
        recordings = callback
        recorder.activeRecordingConfiguration?.let { callback.onRecordingConfigChanged(mutableListOf(it)) }
    }

    private fun capture(recorder: AudioRecord) {
        val frame = ByteArray(FRAME_BYTES)
        val silence = ByteArray(FRAME_BYTES)
        while (running) {
            var count = 0
            while (running && count < FRAME_BYTES) {
                val read = recorder.read(frame, count, FRAME_BYTES - count, AudioRecord.READ_BLOCKING)
                if (read < 0) { if (running) { running = false; onLost() }; return }
                count += read
            }
            if (!running) return
            var peak = 0
            var index = 0
            while (index < FRAME_BYTES) {
                val sample = (frame[index].toInt() and 0xff) or (frame[index + 1].toInt() shl 8)
                peak = max(peak, abs(sample)); index += 2
            }
            val muted = muted
            micLevel = if (muted) 0f else peak / 32_767f
            onFrame(if (muted) silence else frame.copyOf())
        }
    }

    private fun drain(playback: AudioTrack) {
        while (running) {
            val chunk = queue.poll(200, TimeUnit.MILLISECONDS) ?: continue
            var offset = 0
            while (running && offset < chunk.size) {
                val written = playback.write(chunk, offset, chunk.size - offset, AudioTrack.WRITE_BLOCKING)
                if (written < 0) break
                offset += written
                writtenFrames.addAndGet(written / 2)
            }
            pendingBytes.addAndGet(-chunk.size)
        }
    }

    /** Plays 24 kHz 16-bit mono PCM after whatever is already queued. */
    fun play(pcm16: ByteArray) {
        if (!running || pcm16.size < 2) return
        var peak = 0
        var index = 0
        while (index + 1 < pcm16.size) {
            val sample = (pcm16[index].toInt() and 0xff) or (pcm16[index + 1].toInt() shl 8)
            peak = max(peak, abs(sample)); index += 2
        }
        lastVoicePeak = peak / 32_768f
        pendingBytes.addAndGet(pcm16.size)
        queue.add(pcm16)
    }

    /** The person spoke over the voice: drop what was queued and what the track still holds. */
    fun interrupt() {
        queue.clear()
        pendingBytes.set(0)
        val playback = track ?: return
        runCatching { playback.pause(); playback.flush(); writtenFrames.set(0); if (running) playback.play() }
    }

    fun stop() {
        running = false
        queue.clear()
        captureThread?.let { runCatching { it.join(500) } }; captureThread = null
        playbackThread?.let { runCatching { it.join(500) } }; playbackThread = null
        if (Build.VERSION.SDK_INT >= 29) recordings?.let { callback -> runCatching { record?.unregisterAudioRecordingCallback(callback) } }
        recordings = null
        record?.let { runCatching { it.stop() }; it.release() }; record = null
        track?.let { runCatching { it.pause(); it.flush() }; it.release() }; track = null
        echo?.release(); echo = null
        noise?.release(); noise = null
        focus?.let {
            route.stop()
            manager.mode = previousMode
            manager.abandonAudioFocusRequest(it)
        }
        focus = null
        micLevel = 0f
    }

    companion object {
        const val CAPTURE_RATE = 16_000
        const val PLAYBACK_RATE = 24_000
        private const val FRAME_SAMPLES = 640   // 40 ms at 16 kHz
        private const val FRAME_BYTES = FRAME_SAMPLES * 2
    }
}

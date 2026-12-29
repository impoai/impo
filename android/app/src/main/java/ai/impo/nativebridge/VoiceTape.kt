package ai.impo.nativebridge

import com.nomoat.voiceinput.Capture
import com.nomoat.voiceinput.CaptureFactory
import com.nomoat.voiceinput.CaptureSink
import com.nomoat.voiceinput.SAMPLE_RATE
import com.nomoat.voiceinput.frameLevel
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.sqrt
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

internal object VoiceWav {
    const val MEDIA_TYPE = "audio/wav"
    private const val HEADER = 44

    fun of(pcm: ByteArray): ByteArray = ByteBuffer.allocate(HEADER + pcm.size).order(ByteOrder.LITTLE_ENDIAN).run {
        put("RIFF".toByteArray()).putInt(HEADER - 8 + pcm.size).put("WAVEfmt ".toByteArray())
        putInt(16).putShort(1).putShort(1).putInt(SAMPLE_RATE).putInt(SAMPLE_RATE * 2).putShort(2).putShort(16)
        put("data".toByteArray()).putInt(pcm.size).put(pcm)
        array()
    }

    fun pcm(wav: ByteArray): ByteArray {
        require(wav.size > HEADER) { "The recording is empty" }
        return wav.copyOfRange(HEADER, wav.size)
    }
}

internal class VoiceTape(limitMs: Int) {
    private val lock = Any()
    private val limitBytes = limitMs * BYTES_PER_MS
    private val mutableRunning = MutableStateFlow(false)
    private var recorded = ByteArrayOutputStream()
    private var turn = 0
    private var tapped = false
    private var capture: Capture? = null
    val running: StateFlow<Boolean> = mutableRunning.asStateFlow()
    val durationMs: Int get() = synchronized(lock) { recorded.size() / BYTES_PER_MS }

    @Volatile var level = 0f
        private set

    @Volatile var interrupted = false
        private set

    fun start() {
        clear()
        synchronized(lock) { mutableRunning.value = true }
    }

    fun stop() {
        val open = synchronized(lock) {
            mutableRunning.value = false
            level = 0f
            capture.also { capture = null }
        }
        runCatching { open?.stop() }
    }

    fun clear() {
        stop()
        synchronized(lock) {
            turn++
            tapped = false
            recorded = ByteArrayOutputStream()
            interrupted = false
        }
    }

    fun pcm(): ByteArray = synchronized(lock) { recorded.toByteArray() }

    fun tap(source: CaptureFactory) = CaptureFactory { sink ->
        val current = synchronized(lock) { if (tapped || !mutableRunning.value) null else turn.also { tapped = true } }
            ?: return@CaptureFactory source.start(sink)
        val opened = source.start(object : CaptureSink {
            override fun samples(pcm: ShortArray) {
                record(current, pcm)
                sink.samples(pcm)
            }

            override fun interrupted() {
                synchronized(lock) { if (current == turn && mutableRunning.value) interrupted = true }
                sink.interrupted()
            }

            override fun resumed() = sink.resumed()
        })
        val wanted = synchronized(lock) {
            (current == turn && mutableRunning.value).also { if (it) capture = opened }
        }
        if (!wanted) opened.stop()
        Capture { }
    }

    private fun record(current: Int, samples: ShortArray) {
        val full = synchronized(lock) {
            if (current != turn || !mutableRunning.value || samples.isEmpty()) return
            val bytes = ByteArray(minOf(samples.size * 2, limitBytes - recorded.size()))
            var sum = 0.0
            for (sample in samples) sum += sample.toDouble() * sample
            for (i in 0 until bytes.size / 2) {
                bytes[2 * i] = samples[i].toByte()
                bytes[2 * i + 1] = (samples[i].toInt() shr 8).toByte()
            }
            recorded.write(bytes)
            level = frameLevel(sqrt(sum / samples.size))
            recorded.size() >= limitBytes
        }
        if (full) stop()
    }

    private companion object {
        const val BYTES_PER_MS = SAMPLE_RATE * 2 / 1000
    }
}

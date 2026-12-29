package ai.impo.nativebridge

import com.nomoat.voiceinput.Capture
import com.nomoat.voiceinput.CaptureFactory
import com.nomoat.voiceinput.CaptureSink
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

class VoiceTapeTest {
    private class Ears : CaptureSink {
        var samples = 0
        var interruptions = 0
        override fun samples(pcm: ShortArray) { samples += pcm.size }
        override fun interrupted() { interruptions++ }
        override fun resumed() = Unit
    }

    private class Microphone : CaptureFactory {
        val sinks = mutableListOf<CaptureSink>()
        var stops = 0
        var whileOpening: () -> Unit = {}
        override suspend fun start(sink: CaptureSink): Capture {
            sinks += sink
            whileOpening()
            return Capture { stops++ }
        }
    }

    private val tape = VoiceTape(limitMs = 100)
    private val microphone = Microphone()
    private val ears = Ears()
    private fun sound(ms: Int, value: Short = 258) = ShortArray(ms * 16) { value }

    @Test fun oneCaptureFeedsTheTapeAndTheRecognizer() = runTest {
        tape.start()
        tape.tap(microphone).start(ears)
        microphone.sinks.single().samples(sound(20))
        assertEquals(20, tape.durationMs)
        assertEquals(320, ears.samples)
        assertEquals("little endian", listOf<Byte>(2, 1, 2, 1), tape.pcm().take(4))
        assertTrue(tape.level > 0f)
    }

    @Test fun aSavedRecordingIsAPlayableWaveFile() {
        val pcm = ByteArray(640) { it.toByte() }
        val wav = VoiceWav.of(pcm)
        assertEquals("RIFF", wav.decodeToString(0, 4))
        assertEquals("WAVEfmt ", wav.decodeToString(8, 16))
        assertEquals("data", wav.decodeToString(36, 40))
        val header = java.nio.ByteBuffer.wrap(wav).order(java.nio.ByteOrder.LITTLE_ENDIAN)
        assertEquals(wav.size - 8, header.getInt(4))
        assertEquals("mono", 1, header.getShort(22).toInt())
        assertEquals(16_000, header.getInt(24))
        assertEquals(16, header.getShort(34).toInt())
        assertEquals(pcm.size, header.getInt(40))
        assertArrayEquals(pcm, VoiceWav.pcm(wav))
    }

    @Test fun theRecognizerCannotEndTheRecording() = runTest {
        tape.start()
        val session = tape.tap(microphone).start(ears)
        session.stop()
        microphone.sinks.single().samples(sound(10))
        assertEquals(0, microphone.stops)
        assertEquals(10, tape.durationMs)
        tape.stop()
        assertEquals(1, microphone.stops)
        assertFalse(tape.running.value)
        microphone.sinks.single().samples(sound(10))
        assertEquals("a late frame is not recorded", 10, tape.durationMs)
    }

    @Test fun theTapeStopsAtItsLimitAndKeepsWhatItHas() = runTest {
        tape.start()
        tape.tap(microphone).start(ears)
        repeat(3) { microphone.sinks.single().samples(sound(40)) }
        assertEquals(100, tape.durationMs)
        assertEquals(1, microphone.stops)
        assertFalse(tape.running.value)
    }

    @Test fun anInterruptionReachesBoth() = runTest {
        tape.start()
        tape.tap(microphone).start(ears)
        microphone.sinks.single().interrupted()
        assertTrue(tape.interrupted)
        assertEquals(1, ears.interruptions)
        tape.start()
        assertFalse(tape.interrupted)
    }

    @Test fun aMicrophoneThatOpensAfterTheReleaseIsClosed() = runTest {
        tape.start()
        microphone.whileOpening = { tape.stop() }
        tape.tap(microphone).start(ears)
        assertEquals(1, microphone.stops)
    }

    @Test fun framesOfAnEarlierHoldStayOutOfTheNextOne() = runTest {
        tape.start()
        tape.tap(microphone).start(ears)
        tape.start()
        microphone.sinks.single().samples(sound(10))
        assertEquals(0, tape.durationMs)
        assertEquals(1, microphone.stops)
    }

    @Test fun withoutAHoldTheRecognizerOwnsItsCapture() = runTest {
        tape.tap(microphone).start(ears).stop()
        assertEquals(1, microphone.stops)
        assertEquals(0, tape.durationMs)
    }
}

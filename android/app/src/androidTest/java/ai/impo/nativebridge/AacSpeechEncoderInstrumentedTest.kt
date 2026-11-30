package ai.impo.nativebridge

import android.media.MediaExtractor
import android.media.MediaFormat
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AacSpeechEncoderInstrumentedTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext

    /** A tone as the capture journal holds speech: 16 kHz mono 16-bit little-endian. */
    private fun tone(seconds: Double): ByteArray {
        val samples = (EchoBatchStore.SAMPLE_RATE * seconds).toInt()
        val pcm = ByteBuffer.allocate(samples * 2).order(ByteOrder.LITTLE_ENDIAN)
        repeat(samples) { pcm.putShort((sin(2 * PI * 440 * it / EchoBatchStore.SAMPLE_RATE) * 8000).toInt().toShort()) }
        return pcm.array()
    }

    @Test fun aFullSegmentIsAnAacTrackInAnMp4LikeIosWrites() {
        // The longest segment the store seals (MAX_PCM_BYTES), on the capture thread.
        val pcm = tone(30.0)
        assertEquals(EchoBatchStore.MAX_PCM_BYTES, pcm.size)
        val scratch = File(context.cacheDir, "aac-test.encoding")
        val started = System.nanoTime()
        val bytes = AacSpeechEncoder.encode(pcm, scratch)
        val ms = (System.nanoTime() - started) / 1_000_000
        // The capture loop's AudioRecord holds four seconds (EchoRecordingService).
        assertTrue("encoding 30 s took $ms ms", ms < 3_000)
        assertFalse(scratch.exists())
        assertEquals("audio/mp4", AacSpeechEncoder.mimeType)
        assertEquals("ftyp", String(bytes, 4, 4, Charsets.US_ASCII))
        // 24 kbit/s: about 90 KB, where the PCM is 960 KB.
        assertTrue("${bytes.size} bytes", bytes.size in 40_000..160_000)
        val file = File(context.cacheDir, "aac-test.m4a")
        file.writeBytes(bytes)
        val extractor = MediaExtractor()
        try {
            extractor.setDataSource(file.path)
            assertEquals(1, extractor.trackCount)
            val format = extractor.getTrackFormat(0)
            assertEquals(MediaFormat.MIMETYPE_AUDIO_AAC, format.getString(MediaFormat.KEY_MIME))
            assertEquals(16_000, format.getInteger(MediaFormat.KEY_SAMPLE_RATE))
            assertEquals(1, format.getInteger(MediaFormat.KEY_CHANNEL_COUNT))
            val durationUs = format.getLong(MediaFormat.KEY_DURATION)
            // AAC works in 1024-sample frames and the encoder primes; a few frames either way.
            assertTrue("duration $durationUs us", abs(durationUs - 30_000_000) <= 300_000)
        } finally {
            extractor.release()
            file.delete()
        }
    }

    @Test fun aShortClipStillMakesAPlayableFile() {
        // The store seals anything of a millisecond or more.
        val bytes = AacSpeechEncoder.encode(tone(0.05), File(context.cacheDir, "aac-short.encoding"))
        val file = File(context.cacheDir, "aac-short.m4a")
        file.writeBytes(bytes)
        val extractor = MediaExtractor()
        try {
            extractor.setDataSource(file.path)
            assertEquals(1, extractor.trackCount)
            extractor.selectTrack(0)
            assertTrue(extractor.readSampleData(ByteBuffer.allocate(8192), 0) > 0)
        } finally {
            extractor.release()
            file.delete()
        }
    }
}

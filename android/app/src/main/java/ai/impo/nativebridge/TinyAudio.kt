package ai.impo.nativebridge

import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.os.SystemClock
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/** The phone archive holds short, 16 kHz mono AAC clips or PCM WAV recovery clips. */
internal object TinyAudio {
    private const val maxBytes = 16_000 * 2 * 120

    suspend fun samples(file: File): ShortArray {
        val bytes = if (file.extension == "wav") {
            check(file.length() in 45L..(maxBytes.toLong() + 44))
            val wave = file.readBytes()
            val header = ByteBuffer.wrap(wave).order(ByteOrder.LITTLE_ENDIAN)
            check(String(wave, 0, 4, Charsets.US_ASCII) == "RIFF" && String(wave, 36, 4, Charsets.US_ASCII) == "data")
            check(header.getShort(20).toInt() == 1 && header.getShort(22).toInt() == 1 && header.getInt(24) == 16_000)
            check(header.getShort(34).toInt() == 16 && header.getInt(40) == wave.size - 44)
            wave.copyOfRange(44, wave.size)
        } else {
            val extractor = MediaExtractor()
            try {
                extractor.setDataSource(file.absolutePath)
                val index = (0 until extractor.trackCount).first {
                    extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME) == MediaFormat.MIMETYPE_AUDIO_AAC
                }
                extractor.selectTrack(index)
                val format = extractor.getTrackFormat(index)
                val codec = MediaCodec.createDecoderByType(MediaFormat.MIMETYPE_AUDIO_AAC)
                try {
                    codec.configure(format, null, null, 0)
                    codec.start()
                    decode(extractor, codec)
                } finally { codec.release() }
            } finally { extractor.release() }
        }
        check(bytes.isNotEmpty() && bytes.size % 2 == 0)
        val pcm = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
        return ShortArray(pcm.remaining()).also { pcm.get(it) }
    }

    private suspend fun decode(source: MediaExtractor, codec: MediaCodec): ByteArray {
        val output = ByteArrayOutputStream()
        val info = MediaCodec.BufferInfo()
        var ended = false
        val deadline = SystemClock.elapsedRealtime() + 45_000
        while (true) {
            currentCoroutineContext().ensureActive()
            check(SystemClock.elapsedRealtime() < deadline)
            if (!ended) {
                val index = codec.dequeueInputBuffer(10_000)
                if (index >= 0) {
                    val input = checkNotNull(codec.getInputBuffer(index))
                    val count = source.readSampleData(input, 0)
                    if (count < 0) {
                        codec.queueInputBuffer(index, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                        ended = true
                    } else {
                        codec.queueInputBuffer(index, 0, count, source.sampleTime, 0)
                        source.advance()
                    }
                }
            }
            val index = codec.dequeueOutputBuffer(info, 10_000)
            if (index == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                val format = codec.outputFormat
                check(format.getInteger(MediaFormat.KEY_SAMPLE_RATE) == 16_000)
                check(format.getInteger(MediaFormat.KEY_CHANNEL_COUNT) == 1)
                check(!format.containsKey(MediaFormat.KEY_PCM_ENCODING) ||
                    format.getInteger(MediaFormat.KEY_PCM_ENCODING) == AudioFormat.ENCODING_PCM_16BIT)
            } else if (index >= 0) {
                try {
                    if (info.size > 0 && info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0) {
                        check(info.size <= maxBytes - output.size())
                        val bytes = ByteArray(info.size)
                        val buffer = checkNotNull(codec.getOutputBuffer(index))
                        buffer.position(info.offset)
                        buffer.get(bytes)
                        output.write(bytes)
                    }
                } finally { codec.releaseOutputBuffer(index, false) }
                if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) return output.toByteArray()
            }
        }
    }
}

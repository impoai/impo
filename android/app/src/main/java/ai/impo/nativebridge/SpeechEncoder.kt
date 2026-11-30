package ai.impo.nativebridge

import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.MediaMuxer
import java.io.File

/** Turns sealed speech into the bytes a batch uploads. */
internal interface SpeechEncoder {
    /** The upload's media type; one the API accepts for Echo audio (server/src/listening/batch-input.ts). */
    val mimeType: String
    /**
     * [pcm]: 16 kHz mono 16-bit little-endian samples, whole samples only. [scratch]:
     * a private file the encoder may write; it is gone when this returns or throws.
     */
    fun encode(pcm: ByteArray, scratch: File): ByteArray
}

/**
 * Speech as AAC-LC in an MP4 file, as iOS writes it (ListeningSegmentWriter):
 * 16 kHz mono at 24 kbit/s: 3 KB per second of speech where the PCM is 32 KB.
 * MediaMuxer writes only to a file, hence [encode]'s scratch.
 */
internal object AacSpeechEncoder : SpeechEncoder {
    override val mimeType = "audio/mp4"
    private const val BIT_RATE = 24_000
    private const val WAIT_US = 10_000L
    /** 30 s of speech encodes in well under a second; a codec that stalls fails the seal, which recovery retries. */
    private const val DEADLINE_MS = 20_000L
    /** AAC codes 1024 samples a frame, and the codec drops a partial last one. */
    private const val FRAME_BYTES = 1024 * 2

    override fun encode(pcm: ByteArray, scratch: File): ByteArray {
        require(pcm.isNotEmpty() && pcm.size % 2 == 0)
        // The last frame padded with silence, and one silent frame more to bring out what
        // the codec holds: else a clip under a frame (64 ms) encodes to nothing.
        val frames = pcm.copyOf(pcm.size + (FRAME_BYTES - pcm.size % FRAME_BYTES) % FRAME_BYTES + FRAME_BYTES)
        val rate = EchoBatchStore.SAMPLE_RATE
        val format = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, rate, 1).apply {
            setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
            setInteger(MediaFormat.KEY_BIT_RATE, BIT_RATE)
        }
        scratch.delete()
        val codec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC)
        var muxer: MediaMuxer? = null
        try {
            codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            codec.start()
            val output = MediaMuxer(scratch.path, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4).also { muxer = it }
            val info = MediaCodec.BufferInfo()
            val deadline = System.currentTimeMillis() + DEADLINE_MS
            var track = -1
            var offset = 0
            var queuedEnd = false
            var samples = 0
            while (true) {
                check(System.currentTimeMillis() < deadline) { "The AAC encoder stalled" }
                if (!queuedEnd) {
                    val index = codec.dequeueInputBuffer(WAIT_US)
                    if (index >= 0) {
                        val input = checkNotNull(codec.getInputBuffer(index))
                        input.clear()
                        val n = minOf(input.remaining() / 2 * 2, frames.size - offset)
                        input.put(frames, offset, n)
                        val presentationUs = offset.toLong() / 2 * 1_000_000 / rate
                        offset += n
                        queuedEnd = offset == frames.size
                        codec.queueInputBuffer(index, 0, n, presentationUs, if (queuedEnd) MediaCodec.BUFFER_FLAG_END_OF_STREAM else 0)
                    }
                }
                val index = codec.dequeueOutputBuffer(info, WAIT_US)
                if (index == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    check(track < 0) { "The AAC encoder changed format twice" }
                    track = output.addTrack(codec.outputFormat)
                    output.start()
                } else if (index >= 0) {
                    val data = checkNotNull(codec.getOutputBuffer(index))
                    // The codec config (AudioSpecificConfig) is in the track format already.
                    if (info.size > 0 && (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) == 0) {
                        check(track >= 0) { "AAC frames before the format" }
                        data.position(info.offset); data.limit(info.offset + info.size)
                        output.writeSampleData(track, data, info)
                        samples++
                    }
                    codec.releaseOutputBuffer(index, false)
                    if ((info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) break
                }
            }
            check(samples > 0) { "The AAC encoder wrote no audio" }
            output.stop()
            return scratch.readBytes()
        } finally {
            runCatching { codec.stop() }
            codec.release()
            runCatching { muxer?.release() }
            scratch.delete()
        }
    }
}

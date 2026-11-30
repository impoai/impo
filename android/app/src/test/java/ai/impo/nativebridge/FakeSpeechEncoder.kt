package ai.impo.nativebridge

import java.io.File

/**
 * Stands in for MediaCodec, which JVM tests don't have: "FAKE", the call's
 * number, then the PCM as given. Like a real encoder it never answers the
 * same bytes twice, and its scratch file is gone when it returns.
 */
internal class FakeSpeechEncoder(override val mimeType: String = "audio/mp4") : SpeechEncoder {
    var calls = 0
        private set
    val scratchFiles = mutableListOf<File>()

    override fun encode(pcm: ByteArray, scratch: File): ByteArray {
        calls++
        scratchFiles.add(scratch)
        scratch.writeBytes(pcm)
        scratch.delete()
        return MAGIC + byteArrayOf(calls.toByte()) + pcm
    }

    companion object {
        private val MAGIC = "FAKE".toByteArray(Charsets.US_ASCII)
        const val HEADER = 5
        /** The PCM the encoder was given, from what it answered. */
        fun pcm(audio: ByteArray): ByteArray {
            require(audio.size >= HEADER && audio.copyOfRange(0, MAGIC.size).contentEquals(MAGIC))
            return audio.copyOfRange(HEADER, audio.size)
        }
    }
}

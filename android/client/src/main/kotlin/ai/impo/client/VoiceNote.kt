package ai.impo.client

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull
import java.util.Base64

data class VoiceNote(val fileId: String, val durationMs: Int, val mediaType: String, val sizeBytes: Long) {
    val file: DeliveredFile get() = DeliveredFile(fileId, "voice.m4a", mediaType, sizeBytes)

    companion object {
        const val WORDLESS = "🎤"
        const val PartType = "data-impo-voice"

        fun words(text: String): String = text.trim().takeUnless { it == WORDLESS }.orEmpty()

        internal fun isPart(value: JsonElement): Boolean = ((value as? JsonObject)?.get("type") as? JsonPrimitive)?.contentOrNull == PartType

        internal fun fromPart(value: JsonElement): VoiceNote? {
            if (!isPart(value)) return null
            val data = (value as JsonObject)["data"] as? JsonObject ?: return null
            fun text(key: String) = (data[key] as? JsonPrimitive)?.takeIf { it.isString }?.content
            fun number(key: String) = (data[key] as? JsonPrimitive)?.takeIf { !it.isString }
            val fileId = text("fileId")?.takeIf { it.startsWith("upload_") } ?: return null
            val duration = number("durationMs")?.intOrNull?.takeIf { it > 0 } ?: return null
            val size = number("sizeBytes")?.longOrNull?.takeIf { it > 0 } ?: return null
            return VoiceNote(fileId, duration, text("mediaType") ?: return null, size)
        }
    }
}

@Serializable data class VoiceClip(val audio: String, val mimeType: String, val durationMs: Int, val text: String? = null) {
    init {
        requireKeptVoice(mimeType, durationMs, text)
        require(audio.isNotEmpty() && audio.length <= MAX_VOICE_BASE64) { "Voice recording is empty or too large" }
    }

    fun bytes(): ByteArray = Base64.getDecoder().decode(audio)

    internal fun command(message: MessageCommand) = VoiceMessageCommand(message.clientMessageId, audio, mimeType, message.clientContext,
        message.attachmentIds, keepAudio = true, durationMs = durationMs, text = text)

    override fun toString() = "VoiceClip(mimeType=$mimeType, durationMs=$durationMs, audio=<redacted>)"

    companion object {
        const val MAX_DURATION_MS = 120_000

        fun of(bytes: ByteArray, durationMs: Int, text: String? = null, mimeType: String = "audio/mp4") =
            VoiceClip(Base64.getEncoder().encodeToString(bytes), mimeType, durationMs, text?.trim()?.takeIf { it.isNotEmpty() })
    }
}

/** A Group recording before it is encoded: one WAV file staged under the account and Group of [source]. */
@Serializable data class VoiceRecording(val source: OutgoingAttachments, val durationMs: Int, val text: String? = null) {
    init {
        require(source.files.size == 1 && source.ownerId != null) { "A recording is one file of one Group" }
        requireVoiceContent(durationMs, text)
    }

    val file: OutgoingAttachment get() = source.files.single()
}

/** The app's private storage and codec for Group recordings. A recording that is no longer there is a [MissingOutgoingAttachment]. */
interface VoiceRecordings {
    suspend fun save(recording: VoiceRecording, audio: ByteArray)
    suspend fun encode(recording: VoiceRecording): VoiceClip
    suspend fun release(recording: VoiceRecording)
}

internal object NoVoiceRecordings : VoiceRecordings {
    override suspend fun save(recording: VoiceRecording, audio: ByteArray) = throw java.io.IOException("Recordings cannot be saved here")
    override suspend fun encode(recording: VoiceRecording): VoiceClip = throw MissingOutgoingAttachment()
    override suspend fun release(recording: VoiceRecording) = Unit
}

/** The Group recordings this device could not save, each under its account and Group. They end with the app. */
class UnsavedVoices {
    internal class Voice(val entry: OutboxEntry, val audio: ByteArray)

    private val voices = java.util.concurrent.CopyOnWriteArrayList<Voice>()

    internal fun add(entry: OutboxEntry, audio: ByteArray) { voices.add(Voice(entry, audio)) }
    internal fun remove(voice: Voice) { voices.remove(voice) }
    internal fun of(accountId: String): List<Voice> = voices.filter { it.entry.accountId == accountId }
    internal fun find(accountId: String, clientId: String): Voice? = of(accountId).firstOrNull { it.entry.clientMessageId == clientId }
    fun audio(recording: VoiceRecording): ByteArray? = voices.firstOrNull { it.entry.recording == recording }?.audio
    fun clear(matches: (String) -> Boolean) { voices.removeIf { matches(it.entry.accountId) } }
}

/** Why a Group recording waits for Retry although it never left this device. */
object VoiceDelivery {
    /** Only memory has it: it is lost when the app ends. */
    const val UNSAVED = "voice_unsaved"
    const val OVER_LIMIT = "voice_over_limit"
    /** Its Group or its editor closed before the person sent it. */
    const val HELD = "voice_held"
    const val NOT_ENCODED = "voice_not_encoded"

    fun neverSent(delivery: OutgoingDelivery): Boolean = delivery.failureCode in setOf(UNSAVED, OVER_LIMIT, HELD, NOT_ENCODED)
}

internal fun OutboxEntry.held(code: String, retryable: Boolean = true): OutboxEntry =
    copy(delivery = checkNotNull(delivery).copy(phase = "failed", failureCode = code, retryable = retryable))

internal fun requireKeptVoice(mimeType: String, durationMs: Int?, text: String?) {
    require(mimeType == "audio/mp4" || mimeType == "audio/m4a") { "Unsupported voice message format" }
    requireVoiceContent(durationMs, text)
}

private fun requireVoiceContent(durationMs: Int?, text: String?) {
    require(durationMs != null && durationMs in 1..VoiceClip.MAX_DURATION_MS) { "Invalid voice message length" }
    require(text == null || (text.isNotBlank() && text.length <= 32_768 && '\u0000' !in text)) { "Invalid voice message words" }
}

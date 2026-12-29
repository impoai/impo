package ai.impo.client

import kotlinx.serialization.Serializable
import java.util.Base64

/** Freeze identity, bytes and clock context before the first admission attempt. */
@Serializable data class VoiceMessageCommand(
    val clientMessageId: String,
    val audio: String,
    val mimeType: String,
    val clientContext: ClientContext? = null,
    /** Files attached before the hold; they travel with the transcript in one message. */
    @OptIn(kotlinx.serialization.ExperimentalSerializationApi::class)
    @kotlinx.serialization.EncodeDefault(kotlinx.serialization.EncodeDefault.Mode.NEVER)
    val attachmentIds: List<String> = emptyList(),
    @OptIn(kotlinx.serialization.ExperimentalSerializationApi::class)
    @kotlinx.serialization.EncodeDefault(kotlinx.serialization.EncodeDefault.Mode.NEVER)
    val steer: Boolean = false,
    @OptIn(kotlinx.serialization.ExperimentalSerializationApi::class)
    @kotlinx.serialization.EncodeDefault(kotlinx.serialization.EncodeDefault.Mode.NEVER)
    val keepAudio: Boolean = false,
    @OptIn(kotlinx.serialization.ExperimentalSerializationApi::class)
    @kotlinx.serialization.EncodeDefault(kotlinx.serialization.EncodeDefault.Mode.NEVER)
    val durationMs: Int? = null,
    @OptIn(kotlinx.serialization.ExperimentalSerializationApi::class)
    @kotlinx.serialization.EncodeDefault(kotlinx.serialization.EncodeDefault.Mode.NEVER)
    val text: String? = null,
) {
    init {
        require(clientMessageId.isNotBlank() && clientMessageId.length <= 256 && '\u0000' !in clientMessageId)
        require(attachmentIds.size <= 8)
        validateVoiceAudio(audio, mimeType)
        if (keepAudio) requireKeptVoice(mimeType, durationMs, text) else require(durationMs == null && text == null)
    }
    override fun toString() = "VoiceMessageCommand(clientMessageId=$clientMessageId, mimeType=$mimeType, audio=<redacted>)"
}
@Serializable data class VoiceMessageReceipt(val messageId: String, val submissionId: String, val text: String,
    @Serializable(with = SpentUsageOrNull::class) val spentUsage: SpentUsage? = null)
/** [files] are the attachments the clip carries, shown under its pending bubble. */
@Serializable data class PendingVoiceMessage(val accountId: String, val command: VoiceMessageCommand, val deviceId: String? = null, val files: List<DeliveredFile> = emptyList()) {
    init { require(accountId.isNotBlank()) }
    suspend fun send(client: ImpoClient, route: MainChatRoute = MainChatRoute.Agent): VoiceMessageReceipt {
        if (client.currentAccountId() != accountId) throw AccountChangedException()
        return client.sendVoiceMessage(command, deviceId, route)
    }
}
/** Only unacknowledged clips appear here; the accepted user message contains the returned transcript. */
data class PendingVoiceState(val clientMessageId: String, val transcribing: Boolean, val retryable: Boolean = true, val files: List<DeliveredFile> = emptyList())

private const val MAX_VOICE_BYTES = 2 * 1024 * 1024
internal const val MAX_VOICE_BASE64 = ((MAX_VOICE_BYTES + 2) / 3) * 4
private fun validateVoiceAudio(audio: String, mimeType: String) {
    require(mimeType in setOf("audio/mp4", "audio/m4a", "audio/aac", "audio/mpeg", "audio/wav", "audio/ogg", "audio/webm", "audio/flac")) { "Unsupported voice audio format" }
    require(audio.isNotEmpty() && audio.length <= MAX_VOICE_BASE64) { "Voice recording is empty or too large" }
    val decoded = Base64.getDecoder().decode(audio)
    require(decoded.size in 1..MAX_VOICE_BYTES && Base64.getEncoder().encodeToString(decoded) == audio) { "Voice audio must use canonical base64" }
}
internal fun validateVoiceText(text: String): String {
    if (text.isBlank() || text.length > 32_768 || '\u0000' in text) throw ProtocolException("Voice response has no valid transcript")
    return text
}

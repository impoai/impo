package ai.impo.client

import java.util.Base64

internal fun savedVoiceCommand(
    clientMessageId: String = "saved-voice",
    audio: ByteArray = byteArrayOf(0, 1, -1, 42),
    mimeType: String = "audio/mp4",
    clientContext: ClientContext? = ClientContext("Asia/Shanghai", "2026-10-01T01:02:03.123Z"),
    attachmentIds: List<String> = emptyList(),
    steer: Boolean = false,
) = VoiceMessageCommand(clientMessageId, Base64.getEncoder().encodeToString(audio), mimeType, clientContext, attachmentIds, steer)

internal fun savedVoice(accountId: String = "alice", deviceId: String? = null, command: VoiceMessageCommand = savedVoiceCommand(steer = true)) =
    PendingVoiceMessage(accountId, command, deviceId)

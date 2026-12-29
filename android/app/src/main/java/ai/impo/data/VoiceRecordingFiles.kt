package ai.impo.data

import ai.impo.client.ConversationSession
import ai.impo.client.OutgoingAttachment
import ai.impo.client.OutgoingAttachments
import ai.impo.client.VoiceClip
import ai.impo.client.VoiceRecording
import ai.impo.client.VoiceRecordings
import ai.impo.nativebridge.VoiceWav
import ai.impo.ui.RecordedVoice
import java.util.UUID

internal class GroupVoice(val session: ConversationSession, val origin: String, val ownerId: String, val dataKey: String) {
    fun recording(voice: RecordedVoice): VoiceRecording {
        val file = OutgoingAttachment(UUID.randomUUID().toString(), "voice.wav", VoiceWav.MEDIA_TYPE, voice.audio.size)
        return VoiceRecording(OutgoingAttachments(origin, ownerId, listOf(file)), voice.durationMs, voice.text?.takeIf { it.length <= WORDS_LIMIT && '\u0000' !in it })
    }

    private companion object {
        const val WORDS_LIMIT = 32_768
    }
}

internal class VoiceRecordingFiles(private val storage: ChatAttachmentStorage, private val aac: suspend (ByteArray) -> ByteArray) : VoiceRecordings {
    override suspend fun save(recording: VoiceRecording, audio: ByteArray) =
        storage.stage(recording.source, listOf(FileDraft(recording.file.id, recording.file.name, recording.file.mediaType, audio)))

    suspend fun read(recording: VoiceRecording): ByteArray = storage.read(recording.source, recording.file)

    override suspend fun encode(recording: VoiceRecording): VoiceClip =
        VoiceClip.of(aac(VoiceWav.pcm(read(recording))), recording.durationMs, recording.text)

    override suspend fun release(recording: VoiceRecording) = storage.release(recording.source)
}

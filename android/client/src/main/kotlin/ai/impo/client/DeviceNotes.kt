package ai.impo.client

import kotlinx.serialization.Serializable

@Serializable data class DeviceNotesConsent(val grantId: String?, val grantedAt: String?)

@Serializable data class DeviceNote(
    val sessionId: String, val source: String, val startedAt: String, val endedAt: String?,
    val status: String, val title: String?, val summary: String?, val transcriptionIncomplete: Boolean,
    val partCount: Int, val updatedAt: String,
)

@Serializable data class DeviceNotePart(
    val partId: String, val sequence: Int, val startedAt: String, val endedAt: String, val text: String,
    val failed: Boolean = false,
)

@Serializable data class DeviceNotesPage(val sessions: List<DeviceNote>, val nextCursor: String?)
@Serializable data class DeviceNotePartsPage(val parts: List<DeviceNotePart>, val nextCursor: String?)
@Serializable internal data class DeviceNoteResponse(val session: DeviceNote)
@Serializable internal data class DeviceNoteReceipt(val sessionId: String, val accepted: List<String>? = null)

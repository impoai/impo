package ai.impo.client

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.time.Instant

/** One Rewind recording from start to end; its id is also the id of its Note (contracts/echo-sessions.md). */
@Serializable data class EchoSession(
    val id: String, val startedAt: String, val plannedEndAt: String? = null, val endedAt: String? = null,
    val endReason: String? = null, val status: String, val recordingCount: Int = 0, val noteId: String? = null,
    val timeZone: String = "UTC", val title: String? = null, val summary: String? = null,
    val transcription: List<EchoNoteSource>? = null, val transcriptionIncomplete: Boolean = false,
    val failedBatchIds: List<String> = emptyList(), val live: EchoSessionLive? = null,
    val speakers: EchoSessionSpeakers? = null, val speakerLabels: EchoSpeakerLabels? = null,
) { val isProcessing get() = status in setOf("recording", "ended", "summarizing") }
@Serializable data class EchoSessionPage(val sessions: List<EchoSession>, val nextCursor: String? = null)
@Serializable data class EchoSessionLive(val chapters: List<EchoNoteChapter> = emptyList(), val transcription: List<EchoNoteSource> = emptyList(), val coveredUntil: String? = null, val watermark: String? = null)
@Serializable data class EchoSessionSpeakers(val status: String, val count: Int? = null)
@Serializable data class EchoSpeakerName(val id: String, val name: String)
@Serializable data class EchoSpeakerNamesResponse(val names: List<EchoSpeakerName>)
@Serializable data class EchoSpeakerLabel(val speaker: String, val nameId: String? = null, val name: String? = null, val displayName: String? = null, val sample: String = "")
@Serializable data class EchoSpeakerLabels(val revision: Int, val passRevision: Int, val items: List<EchoSpeakerLabel>)
@Serializable data class EchoSessionResponse(val session: EchoSession)

/** Why a session ended, as the server records it. */
enum class EchoSessionEndReason(val wire: String) { DURATION("duration"), MANUAL("manual");
    companion object { fun fromWire(value: String?): EchoSessionEndReason? = entries.firstOrNull { it.wire == value } }
}

suspend fun ImpoClient.startEchoSession(id: String, startedAt: Instant, plannedEndAt: Instant, timeZone: String): EchoSession =
    echoSessionPost(listOf("listening", "sessions"), buildJsonObject {
        put("sessionId", id); put("startedAt", wireTimestamp(startedAt)); put("plannedEndAt", wireTimestamp(plannedEndAt)); put("timeZone", timeZone)
    })

suspend fun ImpoClient.endEchoSession(id: String, endedAt: Instant, reason: EchoSessionEndReason): EchoSession =
    echoSessionPost(listOf("listening", "sessions", id, "end"), buildJsonObject { put("endedAt", wireTimestamp(endedAt)); put("reason", reason.wire) })

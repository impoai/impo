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
    val transcription: List<EchoNoteSource>? = null, val transcriptionIncomplete: Boolean? = null,
    val missingBatchCount: Int? = null, val chaptersIncomplete: Boolean? = null,
    val failedBatchIds: List<String> = emptyList(), val live: EchoSessionLive? = null,
    val transcriptionUsage: RewindTranscriptionUsage? = null,
    val speakers: EchoSessionSpeakers? = null, val speakerLabels: EchoSpeakerLabels? = null,
    /** Who recorded it, in a Family context only (contracts/family.md). */
    val author: MessageAuthor? = null,
) { val isProcessing get() = status in setOf("recording", "ended", "summarizing") }
@Serializable data class EchoSessionPage(val sessions: List<EchoSession>, val nextCursor: String? = null)
@Serializable data class EchoSessionLive(val chapters: List<EchoNoteChapter> = emptyList(), val transcription: List<EchoNoteSource> = emptyList(), val coveredUntil: String? = null, val watermark: String? = null)
@Serializable data class EchoSessionSpeakers(val status: String, val count: Int? = null, val fallbackReason: String? = null)
@Serializable data class EchoSpeakerName(val id: String, val name: String)
@Serializable data class EchoSpeakerNamesResponse(val names: List<EchoSpeakerName>)
/** `suggestion`: a name the model read in the conversation for an unnamed label; only a person's choice names it (contracts/echo-speaker-names.md, Suggestions). */
@Serializable data class EchoSpeakerLabel(val speaker: String, val nameId: String? = null, val name: String? = null, val displayName: String? = null, val sample: String = "",
    val suggestion: EchoSpeakerSuggestion? = null)
@Serializable data class EchoSpeakerSuggestion(val name: String, val evidence: String)
/** A yes/no check under the Note: did the speaker who said `sample` go by `name` (or is it the person, when `owner`)? (contracts/echo-speaker-names.md, Questions) */
@Serializable data class EchoSpeakerQuestion(val speaker: String, val name: String, val sample: String, val owner: Boolean = false)
@Serializable data class EchoSpeakerLabels(val revision: Int, val passRevision: Int, val items: List<EchoSpeakerLabel>, val questions: List<EchoSpeakerQuestion> = emptyList())
@Serializable data class EchoSessionResponse(val session: EchoSession)

/** Why a session ended, as the server records it. */
enum class EchoSessionEndReason(val wire: String) { DURATION("duration"), MANUAL("manual");
    companion object { fun fromWire(value: String?): EchoSessionEndReason? = entries.firstOrNull { it.wire == value } }
}

suspend fun ImpoClient.startEchoSession(id: String, startedAt: Instant, plannedEndAt: Instant, timeZone: String, existingOnly: Boolean = false): EchoSession =
    echoSessionPost(listOf("listening", "sessions"), buildJsonObject {
        put("sessionId", id); put("startedAt", wireTimestamp(startedAt)); put("plannedEndAt", wireTimestamp(plannedEndAt)); put("timeZone", timeZone)
        if (existingOnly) put("existingOnly", true)
    })

suspend fun ImpoClient.endEchoSession(id: String, endedAt: Instant, reason: EchoSessionEndReason): EchoSession =
    echoSessionPost(listOf("listening", "sessions", id, "end"), buildJsonObject { put("endedAt", wireTimestamp(endedAt)); put("reason", reason.wire) })


@Serializable data class RewindTranscriptionUsage(
    val version: Int, val coverage: String, val confirmedMilliseconds: Long, val realtimeMilliseconds: Long,
    val speakerMilliseconds: Long, val confirmedRequests: Int, val unconfirmedMilliseconds: Long,
    val unconfirmedRequests: Int, val rejectedRequests: Int, val unmeasuredRequests: Int, val models: List<String>,
) {
    val displayText: String get() {
        if (coverage == "unavailable") return "Transcription audio: unavailable for this Rewind."
        fun minutes(value: Long) = "%.2f".format(java.util.Locale.ROOT, value / 60_000.0)
        return buildList {
            add("Transcription audio: ${minutes(confirmedMilliseconds)} min confirmed (${minutes(realtimeMilliseconds)} first pass + ${minutes(speakerMilliseconds)} speaker pass; $confirmedRequests requests, including retries)")
            if (coverage == "partial") add("Partial history")
            if (unconfirmedRequests > 0) add("${minutes(unconfirmedMilliseconds)} min unconfirmed ($unconfirmedRequests requests)")
            if (unmeasuredRequests > 0) add("$unmeasuredRequests requests with unknown audio length")
            if (rejectedRequests > 0) add("$rejectedRequests rejected requests")
            if (models.isNotEmpty()) add(models.joinToString(", "))
        }.joinToString(" · ")
    }
}

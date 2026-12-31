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
    /** The audio choice this Rewind started under ([RewindAudio]); null for a Rewind from before the choice existed, or from an older server. */
    val audioRetention: String? = null,
    /** True while [ImpoClient.echoSessionAudio] has audio to play; false from an older server. */
    val audioAvailable: Boolean = false,
    /** True while [retryEchoSession] can transcribe or summarize again; false from an older server. */
    val canRetry: Boolean = false,
    val transcriptionRoute: String? = null,
    val deviceSummary: Boolean = false,
    val deviceAudio: Boolean = false,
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
@Serializable data class EchoSpeakerLabels(val revision: Int, val passRevision: Int = 0, val items: List<EchoSpeakerLabel> = emptyList(), val questions: List<EchoSpeakerQuestion> = emptyList())
@Serializable data class EchoSessionResponse(val session: EchoSession)

/**
 * The stored audio of one Rewind, in capture order (`GET /listening/sessions/:id/audio`). Played one after the
 * other, the segments are the Rewind's speech: the offset `o` in a segment is the moment `startedAt + o`.
 * After [expiresAt], or when a segment answers 403 or 404, the list is read again.
 */
@Serializable data class RewindAudioPlaylist(val sessionId: String, val expiresAt: String, val segments: List<RewindAudioSegment> = emptyList())
/** One stored recording. [url] is absolute and needs no Authorization header; it stops working at the playlist's `expiresAt`. */
@Serializable data class RewindAudioSegment(val id: String, val recordingId: String, val startedAt: String, val endedAt: String, val mimeType: String, val url: String)

/**
 * `[label](ai.impo://rewind/<noteId>?at=<time>)` in a reply: a moment in a Rewind's transcript. The Note id is the
 * session id. [at] is null when the link has no readable time; the transcript then opens at its start.
 */
data class RewindLink(val sessionId: String, val at: Instant?) {
    companion object {
        private val sessionPattern = Regex("[A-Za-z0-9_-]{1,128}")
        fun parse(address: String): RewindLink? {
            val uri = runCatching { java.net.URI(address.trim().removePrefix("<").removeSuffix(">")) }.getOrNull() ?: return null
            if (!uri.scheme.equals("ai.impo", ignoreCase = true) || !uri.host.equals("rewind", ignoreCase = true)) return null
            val id = (uri.rawPath ?: "").split('/').filter { it.isNotEmpty() }.singleOrNull()?.takeIf(sessionPattern::matches) ?: return null
            val time = uri.rawQuery?.split('&')?.firstOrNull { it.substringBefore('=') == "at" }?.let { percentDecode(it.substringAfter('=', "")) }
            return RewindLink(id, FamilyDates.parse(time))
        }
    }
}

/** Why a session ended, as the server records it. */
enum class EchoSessionEndReason(val wire: String) { DURATION("duration"), MANUAL("manual");
    companion object { fun fromWire(value: String?): EchoSessionEndReason? = entries.firstOrNull { it.wire == value } }
}

/**
 * Registers a session with the original capture times. Android records first and sends this in parallel; parts upload
 * only after it answers with an open session. A 402 or 403 stops the recording and keeps its audio on the device
 * (contracts/echo-sessions.md, Starting).
 */
suspend fun ImpoClient.startEchoSession(id: String, startedAt: Instant, plannedEndAt: Instant, timeZone: String): EchoSession =
    echoSessionPost(listOf("listening", "sessions"), buildJsonObject {
        put("sessionId", id); put("startedAt", wireTimestamp(startedAt)); put("plannedEndAt", wireTimestamp(plannedEndAt)); put("timeZone", timeZone)
    })

suspend fun ImpoClient.endEchoSession(id: String, endedAt: Instant, reason: EchoSessionEndReason): EchoSession =
    echoSessionPost(listOf("listening", "sessions", id, "end"), buildJsonObject { put("endedAt", wireTimestamp(endedAt)); put("reason", reason.wire) })

/** Starts the unfinished transcription and the summary again. Send it only while [EchoSession.canRetry]; 409 `nothing_to_retry` when that changed. */
suspend fun ImpoClient.retryEchoSession(id: String): EchoSession = echoSessionPost(listOf("listening", "sessions", id, "retry"), buildJsonObject {})

/** Every field has a default, so a server that stops sending one (the speaker pass is gone) still decodes. */
@Serializable data class RewindTranscriptionUsage(
    val version: Int = 1, val coverage: String = "unavailable", val confirmedMilliseconds: Long = 0, val realtimeMilliseconds: Long = 0,
    val speakerMilliseconds: Long = 0, val confirmedRequests: Int = 0, val unconfirmedMilliseconds: Long = 0,
    val unconfirmedRequests: Int = 0, val rejectedRequests: Int = 0, val unmeasuredRequests: Int = 0, val models: List<String> = emptyList(),
)

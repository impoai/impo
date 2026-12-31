package ai.impo.client

import java.time.Duration
import java.time.Instant
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.*

@Serializable
data class DeviceRewindPart(val partId: String, val sequence: Int, val startedAt: String, val endedAt: String) {
    internal fun transcript(segmentId: String, locale: String, text: String): JsonObject {
        val duration = Duration.between(Instant.parse(startedAt), Instant.parse(endedAt)).toMillis()
        require(duration in 1L..301_000L && text.length <= 40_000)
        return buildJsonObject {
            put("partId", partId)
            put("sequence", sequence)
            put("startedAt", startedAt)
            put("endedAt", endedAt)
            put("status", "transcribed")
            put("locale", locale)
            putJsonArray("segments") {
                addJsonObject {
                    put("segmentId", segmentId)
                    put("startedAt", startedAt)
                    put("endedAt", endedAt)
                }
            }
            putJsonArray("utterances") {
                var position = 0
                while (position < text.length) {
                    var end = minOf(position + 4000, text.length)
                    if (end < text.length && text[end - 1].isHighSurrogate()) end--
                    val words = text.substring(position, end).trim()
                    if (words.isNotEmpty()) addJsonObject {
                        put("startMs", 0)
                        put("endMs", duration)
                        put("text", words)
                    }
                    position = end
                }
            }
        }
    }
}

@Serializable
internal data class DeviceTranscriptReceipt(val partId: String, val sequence: Int, val status: String)

@Serializable data class SyncedRewindAudio(
    val sessionId: String, val source: String, val startedAt: String, val endedAt: String? = null, val complete: Boolean,
)

@Serializable data class SyncedRewindPage(val sessions: List<SyncedRewindAudio>, val nextCursor: String? = null)

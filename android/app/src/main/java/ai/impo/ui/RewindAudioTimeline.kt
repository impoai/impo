package ai.impo.ui

import ai.impo.span
import ai.impo.client.EchoNoteSource
import ai.impo.client.FamilyDates
import ai.impo.client.RewindAudioSegment
import ai.impo.client.RewindLink
import java.time.ZoneId

internal data class RewindAudioPart(val recordingId: String, val url: String, val start: Long, val end: Long, val before: Long) {
    val length: Long get() = end - start
}

internal data class RewindAudioPoint(val index: Int, val offset: Long)

internal class RewindAudioTimeline(val parts: List<RewindAudioPart>) {
    val total: Long = parts.lastOrNull()?.let { it.before + it.length } ?: 0L

    fun time(point: RewindAudioPoint): Long? = parts.getOrNull(point.index)?.let { it.start + point.offset.coerceIn(0L, it.length) }

    fun elapsed(point: RewindAudioPoint): Long = parts.getOrNull(point.index)?.let { it.before + point.offset.coerceIn(0L, it.length) } ?: 0L

    fun atTime(time: Long): RewindAudioPoint? {
        val inside = parts.indexOfFirst { time >= it.start && time < it.end }
        if (inside >= 0) return RewindAudioPoint(inside, time - parts[inside].start)
        val next = parts.indexOfFirst { it.start > time }
        return if (next >= 0) RewindAudioPoint(next, 0L) else null
    }

    fun atRecording(recordingId: String): RewindAudioPoint? =
        parts.indexOfFirst { it.recordingId == recordingId }.takeIf { it >= 0 }?.let { RewindAudioPoint(it, 0L) }

    fun atElapsed(elapsed: Long): RewindAudioPoint? {
        if (parts.isEmpty()) return null
        val target = elapsed.coerceIn(0L, total)
        val index = parts.indexOfLast { it.before <= target }
        return RewindAudioPoint(index, target - parts[index].before)
    }

    companion object {
        fun of(segments: List<RewindAudioSegment>): RewindAudioTimeline {
            var before = 0L
            return RewindAudioTimeline(segments.mapNotNull { segment ->
                val start = FamilyDates.parse(segment.startedAt)?.toEpochMilli() ?: return@mapNotNull null
                val end = FamilyDates.parse(segment.endedAt)?.toEpochMilli() ?: return@mapNotNull null
                if (end <= start) return@mapNotNull null
                RewindAudioPart(segment.recordingId, segment.url, start, end, before).also { before += end - start }
            })
        }
    }
}

internal data class RewindParagraphSpan(val id: String, val start: Long, val end: Long, val recordingId: String, val wholeRecording: Boolean)

internal fun rewindParagraphSpans(paragraphs: List<RewindParagraph>, sources: List<EchoNoteSource>): List<RewindParagraphSpan> {
    val ends = sources.associate { it.id to FamilyDates.parse(it.endedAt)?.toEpochMilli() }
    return paragraphs.mapNotNull { paragraph ->
        val start = FamilyDates.parse(paragraph.source.startedAt)?.toEpochMilli() ?: return@mapNotNull null
        val end = paragraph.sourceIds.mapNotNull { ends[it] }.maxOrNull() ?: start
        RewindParagraphSpan(paragraph.id, start, maxOf(start, end), paragraph.source.recordingId, paragraph.source.timePrecision == "recording")
    }
}

internal fun rewindHighlight(spans: List<RewindParagraphSpan>, time: Long): Int? {
    val spanning = spans.indexOfFirst { time >= it.start && time < it.end }
    if (spanning >= 0) return spanning
    return spans.indexOfLast { it.start <= time }.takeIf { it >= 0 }
}

internal fun RewindAudioTimeline.seekPoint(span: RewindParagraphSpan): RewindAudioPoint? =
    (if (span.wholeRecording) atRecording(span.recordingId) else null) ?: atTime(span.start)

internal fun rewindAudioZone(timeZone: String?, fallback: ZoneId = ZoneId.systemDefault()): ZoneId =
    timeZone?.trim()?.takeIf { it.isNotEmpty() }?.let { runCatching { ZoneId.of(it) }.getOrNull() } ?: fallback

internal fun rewindTranscriptRoute(link: RewindLink): String =
    "echo-transcript/${link.sessionId}" + (link.at?.let { "?at=${it.toEpochMilli()}" } ?: "")

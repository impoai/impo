package ai.impo.ui

import ai.impo.R
import ai.impo.appString
import ai.impo.client.EchoNoteSource
import ai.impo.client.EchoSession
import java.time.Duration
import java.time.Instant

internal fun recordingDuration(start: String, end: String?): String? = runCatching {
    if (end == null) return null
    val milliseconds = Duration.between(Instant.parse(start), Instant.parse(end)).toMillis()
    if (milliseconds < 0) return null
    val seconds = milliseconds / 1000
    val hours = seconds / 3600
    val minutes = seconds / 60 % 60
    when {
        hours > 0 && minutes > 0 -> appString(R.string.rewind_duration_hours_minutes, hours, minutes)
        hours > 0 -> appString(R.string.rewind_duration_hours, hours)
        minutes > 0 && seconds % 60 > 0 -> appString(R.string.echo_duration_minutes_seconds, minutes, seconds % 60)
        minutes > 0 -> appString(R.string.rewind_duration_minutes, minutes)
        else -> appString(R.string.echo_duration_seconds, seconds)
    }
}.getOrNull()

internal data class RewindParagraph(val id: String, val text: String, val source: EchoNoteSource, val sourceIds: List<String>)
private val explicitParagraph = Regex("\\n\\s*\\n")
private fun readableBlocks(text: String): List<String> {
    val result = mutableListOf<String>()
    var rest = text.trim()
    while (rest.length > 320) {
        var split = 0
        for (i in 0 until minOf(320, rest.length)) {
            if (rest[i].isWhitespace() || rest[i] in "。！？；;" || (rest[i] in ".!?" && (i + 1 == rest.length || rest[i + 1].isWhitespace() || rest[i + 1] in "”’\"')"))) split = i + 1
        }
        if (split == 0) break
        result += rest.substring(0, split).trim()
        rest = rest.substring(split).trim()
    }
    if (rest.isNotEmpty()) result += rest
    return result.filter { it.isNotEmpty() }
}
private fun cjk(char: Char?) = char != null && (char.code in 0x3400..0x9fff || char.code in 0x3040..0x30ff || char in "，。！？；：、")

internal fun EchoSession.readableSources() = (transcription ?: live?.transcription.orEmpty())
    .filterNot { it.excludedFromMemory || it.text.isBlank() }

internal fun transcriptParagraphs(session: EchoSession): List<RewindParagraph> {
    val sources = session.readableSources()
    val result = mutableListOf<RewindParagraph>()
    var previous: EchoNoteSource? = null
    for (source in sources) {
        val gap = previous?.let { runCatching { Duration.between(Instant.parse(it.endedAt), Instant.parse(source.startedAt)).toMillis() }.getOrNull() }
        var canJoin = previous?.recordingId == source.recordingId && previous.speaker == source.speaker &&
            gap != null && gap <= 20_000
        var part = 0
        source.text.split(explicitParagraph).forEachIndexed { index, block ->
            if (index > 0) canJoin = false
            for (text in readableBlocks(block)) {
                val last = result.lastOrNull()
                val separator = if (cjk(last?.text?.lastOrNull()) && cjk(text.firstOrNull())) "" else " "
                if (canJoin && last != null && last.text.length + separator.length + text.length <= 320) {
                    result[result.lastIndex] = last.copy(text = last.text + separator + text, sourceIds = (last.sourceIds + source.id).distinct())
                } else result += RewindParagraph("${source.id}:${part++}", text, source, listOf(source.id))
                canJoin = true
            }
        }
        if (source.text.isNotBlank()) previous = source
    }
    return result
}
internal fun transcriptPlainText(session: EchoSession) = transcriptParagraphs(session).joinToString("\n\n") { it.text }

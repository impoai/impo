package ai.impo.client

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.*

/**
 * A widget: an immutable server-validated AGenUI snapshot inside an answer (contracts/generated-ui.md).
 * Unknown catalogs show their summary.
 */
@Serializable
data class GeneratedUI(val schemaVersion: Int, val catalog: String, val surfaceId: String,
                       val summary: String, val document: String) {
    val isSupported get() = (schemaVersion == 1 && catalog == "impo.mobile.v1") || (schemaVersion == 2 && catalog == "impo.native.v2") || (schemaVersion == 3 && catalog == "impo.native.v3") || (schemaVersion == 4 && catalog == "impo.native.v4")
    fun actionURL(event: String): String? = runCatching {
        if (schemaVersion !in 2..4 || event.toByteArray().size > 8192) return null
        val action = Json.parseToJsonElement(event).jsonObject["action"]?.jsonObject ?: return null
        if (action["surfaceId"]?.jsonPrimitive?.content != surfaceId || action["name"]?.jsonPrimitive?.content != "impo.open_url") return null
        val text = action["context"]?.jsonObject?.get("url")?.jsonPrimitive?.content ?: return null
        val uri = java.net.URI(text)
        text.takeIf { it.length <= 4000 && uri.scheme.equals("https", ignoreCase = true) && uri.host != null && uri.rawUserInfo == null }
    }.getOrNull()
    /** A user tap enters the normal message/outbox path, never the native tool dispatcher. */
    fun actionMessage(event: String): String? = runCatching {
        if (event.toByteArray().size > 8192) return null
        val value = Json.parseToJsonElement(event).jsonObject
        val action = (value["action"] ?: value["userAction"] ?: value).jsonObject
        if (action["surfaceId"]?.jsonPrimitive?.content != surfaceId) return null
        val name = action["name"]?.jsonPrimitive?.content?.takeIf { it.isNotBlank() && it.length <= 120 && it != "impo.open_url" } ?: return null
        name + (action["context"]?.let { "\nForm values (user data): $it" } ?: "")
    }.getOrNull()
    companion object {
        private val decoder = Json { ignoreUnknownKeys = true }
        fun from(value: JsonElement?): GeneratedUI? = runCatching {
            val obj = value?.jsonObject ?: return null
            if (obj["kind"]?.jsonPrimitive?.content != "widget") return null
            decoder.decodeFromJsonElement<GeneratedUI>(obj).takeIf {
                it.surfaceId.isNotBlank() && it.summary.isNotBlank() && it.document.toByteArray().size <= 192_000
            }
        }.getOrNull()
    }
}

/** One piece of an answer, in reading order: Markdown text, or a widget written in place. */
sealed interface AnswerSegment {
    data class Markdown(val text: String) : AnswerSegment
    data class Widget(val widget: GeneratedUI) : AnswerSegment
}

private val fenceLine = Regex("""^ {0,3}(`{3,}|~{3,})[ \t]*([^`\s]*)""")
private fun closes(line: String, marker: String) =
    line.trim().let { it.isNotEmpty() && it.all { c -> c == marker.first() } && it.length >= marker.length } && line.length - line.trimStart().length <= 3

/**
 * Widgets (contracts/reply-parts.md, Widgets): the server compiles each widget the model wrote into an
 * `impo-widget` fenced block holding one line of widget JSON, in place. Each such block becomes that widget;
 * one that cannot be read becomes nothing. Every other fenced block stays text, so a widget example in code
 * stays code.
 */
fun answerSegments(text: String): List<AnswerSegment> {
    if (!text.contains("impo-widget", ignoreCase = true)) return if (text.isBlank()) emptyList() else listOf(AnswerSegment.Markdown(text))
    val result = mutableListOf<AnswerSegment>()
    val prose = mutableListOf<String>()
    fun flush() { if (prose.any { it.isNotBlank() }) result += AnswerSegment.Markdown(prose.joinToString("\n").trim('\n')); prose.clear() }
    val lines = text.split('\n')
    var index = 0
    while (index < lines.size) {
        val line = lines[index]
        val open = fenceLine.find(line)
        if (open == null) { prose += line; index++; continue }
        val marker = open.groupValues[1]
        var end = index + 1
        while (end < lines.size && !closes(lines[end], marker)) end++
        if (open.groupValues[2].equals("impo-widget", ignoreCase = true)) {
            flush()
            if (end < lines.size) runCatching { GeneratedUI.from(Json.parseToJsonElement(lines.subList(index + 1, end).joinToString("\n"))) }
                .getOrNull()?.let { result += AnswerSegment.Widget(it) }
        } else prose += lines.subList(index, minOf(end + 1, lines.size))
        index = end + 1
    }
    flush()
    return result
}

/** The answer as plain text for copy, share and quoting: each widget becomes its summary on its own line. */
fun readableAnswer(segments: List<AnswerSegment>): String = segments.joinToString("\n\n") { when (it) {
    is AnswerSegment.Markdown -> it.text
    is AnswerSegment.Widget -> it.widget.summary
} }

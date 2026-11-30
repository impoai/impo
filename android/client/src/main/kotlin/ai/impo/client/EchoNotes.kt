package ai.impo.client

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonElement

@Serializable data class EchoNotePage(val notes: List<EchoNote>, val nextCursor: String? = null)
@Serializable data class EchoNoteResponse(val note: EchoNote)
@Serializable data class EchoNote(
    val id: String, val sessionId: String? = null, val status: String, val title: String, val summary: String? = null,
    val startedAt: String, val endedAt: String, val updatedAt: String,
    val document: EchoNoteDocument? = null, val sources: List<EchoNoteSource> = emptyList(),
)
/** Overview prose, a few highlight bullets, the live timeline as chapters when there was one, then sections by topic (contracts/echo-notes.md). */
@Serializable data class EchoNoteDocument(
    val title: String, val overview: List<EchoNoteParagraph>, val highlights: List<EchoNoteItem> = emptyList(),
    val chapters: List<EchoNoteChapter> = emptyList(), val sections: List<EchoNoteSection>,
) {
    val plainText: String get() = (listOf(title) + overview.map { it.text } + highlights.flatMap { it.plainLines() } +
        chapters.flatMap { listOf(it.heading) + it.bullets.flatMap { item -> item.plainLines() } } +
        sections.flatMap { listOf(it.heading) + it.bullets.flatMap { item -> item.plainLines() } + (it.table?.lines ?: emptyList()) }).joinToString("\n\n")
}
/** One table cell: short text with its citations; empty text is an empty cell. */
@Serializable data class EchoNoteTableCell(val text: String = "", val sourceIds: List<String> = emptyList())
/** A comparison table under a section: items as rows sharing the same few columns (contracts/echo-notes.md). */
@Serializable data class EchoNoteTable(val caption: String? = null, val columns: List<String>, val rows: List<List<EchoNoteTableCell>>) {
    /** A row as one line: the first cell, then each filled column as "column: text". */
    fun rowText(row: List<EchoNoteTableCell>): String {
        val rest = row.drop(1).mapIndexedNotNull { index, cell -> if (cell.text.isEmpty()) null else "${columns.getOrNull(index + 1) ?: ""}: ${cell.text}" }
        val name = row.firstOrNull()?.text ?: ""
        return if (rest.isEmpty()) name else "$name — ${rest.joinToString(" · ")}"
    }
    val lines: List<String> get() = listOfNotNull(caption) + rows.map { "• ${rowText(it)}" }
}
/** One chapter of the timeline written while the session ran: a heading, its capture range and the entries' bullets. */
@Serializable data class EchoNoteChapter(val heading: String, val startedAt: String, val endedAt: String, val items: List<EchoNoteChapterItem> = emptyList()) {
    val bullets: List<EchoNoteItem> get() = items.map { EchoNoteItem(lead = it.lead, text = it.text, sourceIds = it.sourceIds, children = it.children, widget = it.widget) }
}
@Serializable data class EchoNoteChapterItem(
    val lead: String? = null, val text: String, val sourceIds: List<String>, val children: List<EchoNoteItem> = emptyList(), val startedAt: String, val endedAt: String,
    val widget: JsonElement? = null,
)
/** `items` from servers that write bullets; `paragraphs` from older servers, exposed through `bullets` either way. A section with a table draws it, not the rows flattened into `paragraphs`. */
@Serializable data class EchoNoteSection(
    val heading: String, val kind: String, val items: List<EchoNoteItem> = emptyList(), val table: EchoNoteTable? = null, val paragraphs: List<EchoNoteParagraph> = emptyList(),
) {
    val bullets: List<EchoNoteItem> get() = if (table != null) items else items.ifEmpty { paragraphs.map { EchoNoteItem(text = it.text, sourceIds = it.sourceIds) } }
}
@Serializable data class EchoNoteParagraph(val text: String, val sourceIds: List<String>)
/** One bullet: an optional short bold lead, its text, and up to one level of sub-bullets. */
@Serializable data class EchoNoteItem(
    val lead: String? = null, val text: String, val sourceIds: List<String>, val children: List<EchoNoteItem> = emptyList(),
    val widget: JsonElement? = null,
) {
    val line: String get() = if (lead.isNullOrBlank()) text else "$lead: $text"
    fun plainLines(depth: Int = 0): List<String> = listOf("${if (depth == 0) "• " else "  – "}$line") + children.flatMap { it.plainLines(depth + 1) }
}
@Serializable data class EchoNoteSource(
    val id: String, val recordingId: String, val utteranceId: String? = null, val speaker: String? = null,
    val speakerName: String? = null, val isSelf: Boolean, val excludedFromMemory: Boolean, val text: String,
    val startedAt: String, val endedAt: String, val timePrecision: String,
)

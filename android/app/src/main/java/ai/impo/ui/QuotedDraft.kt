package ai.impo.ui

/** Leading Markdown quote as written by Reply and Today's Discuss. The wire draft stays one string. */
internal class QuotedDraft(draft: String) {
    val prefix: String
    val quote: String?
    val body: String
    init {
        val end = draft.indexOf("\n\n")
        if (draft.startsWith('>') && end >= 0 && draft.substring(0, end).split('\n').all { it.startsWith('>') }) {
            prefix = draft.substring(0, end + 2)
            quote = draft.substring(0, end).split('\n').joinToString("\n") { it.drop(if (it.startsWith("> ")) 2 else 1) }
            body = draft.substring(end + 2)
        } else {
            prefix = ""; quote = null; body = draft
        }
    }
    fun withBody(body: String) = prefix + body
    companion object {
        private val blockMarks = Regex("^\\s*(#{1,6}\\s+|[-*+]\\s+|\\d+[.)]\\s+|>\\s?)+")
        fun preview(quote: String): String = plainResponseText(quote.lineSequence().map { it.replace(blockMarks, "").trim() }
            .filter { it.isNotEmpty() && !it.startsWith("```") }.joinToString(" "))
    }
}

package ai.impo.client

import kotlinx.serialization.Serializable
import java.text.Normalizer

@Serializable data class MemberMention(val userId: String, val name: String)

@Serializable data class MessageMention(val userId: String, val name: String = "", val self: Boolean = false)

data class MentionRange(val start: Int, val end: Int, val name: String)

private val mentionStart = Regex("""^(?:[^\p{L}\p{N}_@]|\p{IsHan})$""")
private val latinEnd = Regex("""^[\p{IsLatin}\p{N}_]$""")
private val marks = Regex("""\p{M}""")
private val spaces = Regex("""[\s\p{Z}\uFEFF]+""")

private fun mentionFold(value: String): String = Normalizer.normalize(value, Normalizer.Form.NFKD).replace(marks, "").lowercase()

private fun codePoint(value: Int) = String(Character.toChars(value))

private fun mentionAt(text: String, at: Int, name: String): Boolean {
    if (name.isEmpty() || text[at] != '@' || !text.startsWith(name, at + 1)) return false
    if (at > 0 && !mentionStart.matches(codePoint(Character.codePointBefore(text, at)))) return false
    if (!latinEnd.matches(codePoint(Character.codePointBefore(name, name.length)))) return true
    val after = at + 1 + name.length
    return after >= text.length || !latinEnd.matches(codePoint(Character.codePointAt(text, after)))
}

fun <T> MainChatMentions.memberChoices(members: List<T>, query: String, name: (T) -> String): List<T> {
    val typed = mentionFold(query.trim())
    val named = members.filter { name(it).isNotBlank() }
    if (typed.isEmpty()) return named
    val folded = named.map { mentionFold(name(it)) }
    val starts = folded.map { text -> text.split(spaces).any { it.startsWith(typed) } }
    return named.filterIndexed { index, _ -> starts[index] } + named.filterIndexed { index, _ -> !starts[index] && folded[index].contains(typed) }
}

fun MainChatMentions.mentionRanges(text: String, names: List<String>): List<MentionRange> {
    val ordered = names.filter { it.isNotBlank() }.distinct().sortedByDescending { it.length }
    val ranges = mutableListOf<MentionRange>()
    var at = text.indexOf('@')
    while (at >= 0) {
        val name = ordered.firstOrNull { mentionAt(text, at, it) }
        if (name != null) {
            ranges += MentionRange(at, at + 1 + name.length, name)
            at += name.length
        }
        at = text.indexOf('@', at + 1)
    }
    return ranges
}

fun MainChatMentions.sentMentions(text: String, picked: List<MemberMention>): List<String> {
    val body = text.split("\n").filterNot { it.startsWith(">") }.joinToString("\n")
    val found = mentionRanges(body, picked.map { it.name }).mapTo(mutableSetOf()) { it.name }
    return picked.filter { it.name in found }.map { it.userId }.distinct()
}

fun MainChatMentions.inserting(text: String, name: String): String {
    if (query(text) == "") return complete(text, name)
    val separator = if (text.isEmpty() || text.last().isWhitespace()) "" else " "
    return "$text$separator@$name "
}

fun <M> MainChatMentions.unreadMention(messages: List<M>, lastRead: Int?, seen: Set<String>, id: (M) -> String,
    sequence: (M) -> Int?, mentionsReader: (M) -> Boolean): M? {
    if (lastRead == null || lastRead == Int.MAX_VALUE) return null
    return messages.firstOrNull { message ->
        val at = sequence(message)
        at != null && at > lastRead && mentionsReader(message) && id(message) !in seen
    }
}

sealed interface GroupRowPreview {
    data object Mentioned : GroupRowPreview
    data class Draft(val text: String) : GroupRowPreview
    data object Message : GroupRowPreview

    companion object {
        fun of(mentioned: Boolean, draft: String?): GroupRowPreview {
            if (mentioned) return Mentioned
            val line = draft?.lineSequence()?.filterNot { it.startsWith(">") }?.map { it.trim() }?.firstOrNull { it.isNotEmpty() }
            return line?.let { Draft(it) } ?: Message
        }
    }
}

val ConversationMessage.mentionsReader: Boolean
    get() = (role == "assistant" || role == "user" && author?.let { it.isFamily && !it.self } == true) && mentions.any { it.self }

package ai.impo.client

import java.util.Locale

object SkillCommands {
    private val latin = Regex("""\p{IsLatin}""")
    private val whitespace = Regex("""[\p{Z}\t-\r\uFEFF]""")

    fun matches(text: String, skills: List<DriveSkill>): Boolean {
        if (!text.startsWith('/')) return false
        val word = latin.replace(text.substring(0, firstWordEnd(text))) { it.value.lowercase(Locale.ROOT) }
        return skills.any { it.command == word }
    }

    fun suggestions(draft: String, cursor: Int, skills: List<DriveSkill>): List<DriveSkill> {
        if (!draft.startsWith('/') || cursor !in 1..draft.length || firstWordEnd(draft) != draft.length) return emptyList()
        return skills.asSequence().filter { it.command.startsWith(draft, ignoreCase = true) }.take(6).toList()
    }

    fun insert(command: String): String = "$command "

    private fun firstWordEnd(text: String): Int = whitespace.find(text)?.range?.first ?: text.length
}

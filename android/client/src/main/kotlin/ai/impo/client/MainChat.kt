package ai.impo.client

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@Serializable enum class MainChatRoute { Agent, Members, GroupAgent }

@Serializable enum class GadgetMentionScope {
    @SerialName("personal") Personal,
    @SerialName("family") Group,
}

@Serializable data class GadgetMentionTarget(val pairingId: String, val scope: GadgetMentionScope)

@Serializable data class GroupMessageReceipt(val messageId: String, val sequence: Int, val text: String)

object MainChatMentions {
    const val name = "impo"
    private val agent = Regex("""(?iu)(?:^|[^\p{L}\p{N}_@]|\p{IsHan})@(?:impo|eno)(?![\p{IsLatin}\p{N}_@-])""")
    private val draftMention = Regex("""(?:^|[^\p{L}\p{N}_@]|\p{IsHan})@([^\s@]*)$""")


    fun mentionsAgent(text: String) = text.lineSequence().filterNot { it.startsWith(">") }.any(agent::containsMatchIn)

    fun query(draft: String) = draftMention.find(draft)?.groupValues?.get(1)

    fun complete(draft: String, name: String): String {
        val query = query(draft) ?: return appendAgent(draft, name)
        return draft.dropLast(query.length + 1) + "@$name "
    }

    fun appendAgent(draft: String, name: String): String {
        val last = draft.substringAfterLast('\n')
        val trailing = query(last)
        if (mentionsAgent(draft)) {
            val endsWithAgent = trailing.equals("impo", ignoreCase = true) || trailing.equals("eno", ignoreCase = true)
            return if (!last.startsWith(">") && endsWithAgent) "$draft " else draft
        }
        if (last.startsWith(">")) return "$draft\n@$name "
        if (trailing == "") {
            val completed = complete(draft, name)
            if (mentionsAgent(completed)) return completed
        }
        val separator = if (draft.isNotEmpty() && !draft.last().isWhitespace()) " " else ""
        return "$draft$separator@$name "
    }

    fun hasSelectedGadget(draft: String, name: String) =
        Regex("""(?:^|[^\p{L}\p{N}_@]|\p{IsHan})@${Regex.escape(name)}(?![\p{L}\p{N}_@-])""").containsMatchIn(draft)

    fun route(groupChat: Boolean, text: String, target: GadgetMentionTarget?) = when {
        !groupChat -> MainChatRoute.Agent
        target != null || mentionsAgent(text) -> MainChatRoute.GroupAgent
        else -> MainChatRoute.Members
    }
}

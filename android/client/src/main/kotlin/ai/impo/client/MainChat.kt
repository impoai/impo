package ai.impo.client

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@Serializable enum class MainChatRoute {
    Agent, Members, GroupAgent,
    /** Sent with the Ask Impo switch (or Ask once) on: the Group agent route with `addressedTo: "agent"` and the words as typed. */
    GroupAskAgent;

    /** The Group agent routes, POST /family/main-chat/agent and its voice-messages route (contracts/family-main-chat.md). */
    val isGroupAgent: Boolean get() = this == GroupAgent || this == GroupAskAgent
    /** "agent" only for the Ask Impo switch; a typed @impo goes without it, as before. */
    val addressedTo: String? get() = if (this == GroupAskAgent) ADDRESSED_TO_AGENT else null
}

/** The only `addressedTo` value (contracts/family-main-chat.md): the message was sent to the Group agent with Ask Impo. */
const val ADDRESSED_TO_AGENT = "agent"

@Serializable enum class GadgetMentionScope {
    @SerialName("personal") Personal,
    @SerialName("family") Group,
}

@Serializable data class GadgetMentionTarget(val pairingId: String, val scope: GadgetMentionScope)

@Serializable data class GroupMessageReceipt(val messageId: String, val sequence: Int, val text: String)

fun messageReplyDraft(quote: String, draft: String): String {
    val quoted = quote.take(1500).lines().joinToString("\n") { "> $it" } + (if (quote.length > 1500) "\n> …" else "")
    return "$quoted\n\n$draft"
}

object MainChatMentions {
    const val name = "impo"
    private val agent = Regex("""(?iu)(?:^|[^\p{L}\p{N}_@]|\p{IsHan})@(?:impo|eno)(?![\p{IsLatin}\p{N}_@-])""")
    private val draftMention = Regex("""(?:^|[^\p{L}\p{N}_@]|\p{IsHan})@([^\s@]*)$""")

    fun mentionsAgent(text: String) = text.lineSequence().filterNot { it.startsWith(">") }.any(agent::containsMatchIn)

    /** The words open with @impo or @ENO: the older way to ask the Group agent, still shown with the Ask Impo tag. */
    fun startsWithAgentMention(text: String): Boolean {
        val body = text.trim()
        return body.startsWith("@") && agent.find(body)?.range?.first == 0
    }

    fun query(draft: String) = draftMention.find(draft)?.groupValues?.get(1)

    fun complete(draft: String, name: String): String {
        val query = query(draft) ?: return appendAgent(draft, name)
        return draft.dropLast(query.length + 1) + "@$name "
    }

    fun queryAt(draft: String, cursor: Int): String? =
        if (cursor in 1..draft.length) query(draft.take(cursor)) else null

    fun completeAt(draft: String, cursor: Int, name: String, isAgent: Boolean = false): Pair<String, Int>? {
        val query = queryAt(draft, cursor) ?: return null
        val start = cursor - query.length - 1
        if (isAgent) {
            val token = query + draft.substring(cursor).takeWhile { it.isLetterOrDigit() || it == '-' || it == '_' }
            var end = if (token.equals("impo", true) || token.equals("eno", true)) start + 1 + token.length else cursor
            if ((start == 0 || draft[start - 1].isWhitespace()) && draft.getOrNull(end) == ' ') end++
            return draft.removeRange(start, end) to start
        }
        val replacement = "@$name "
        return draft.replaceRange(start, cursor, replacement) to (start + replacement.length)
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

    /**
     * iOS GroupAskAgentState.route: the Ask Impo switch ([explicit]) sends to the Group agent with `addressedTo`; with it
     * off, a gadget target or a typed @impo still goes to the Group agent, and anything else goes to the members.
     */
    fun route(groupChat: Boolean, explicit: Boolean, text: String, target: GadgetMentionTarget?, skills: List<DriveSkill> = emptyList()) = when {
        !groupChat -> MainChatRoute.Agent
        explicit -> MainChatRoute.GroupAskAgent
        target != null || mentionsAgent(text) || SkillCommands.matches(text, skills) -> MainChatRoute.GroupAgent
        else -> MainChatRoute.Members
    }
}

package ai.impo.client

/**
 * The Ask Impo switch beside a Group's composer (iOS GroupAskAgentState, contracts/family-main-chat.md). It starts off
 * in each Group, stays on after a send, and turns off when it is tapped again, the Group changes, or [idleMillis] pass
 * without a send. Times are wall-clock milliseconds.
 */
data class GroupAskAgent(val group: String? = null, val idleMillis: Long = IDLE_MILLIS, val deadline: Long? = null) {
    val isOn: Boolean get() = deadline != null

    /** The same switch while [group] stays open; another Group, or none, starts off with [idleMillis]. */
    fun inGroup(group: String?, idleMillis: Long = this.idleMillis): GroupAskAgent = if (group == this.group) this else GroupAskAgent(group, idleMillis)

    /** Turning it on starts the idle time; setting the value it already has changes nothing. */
    fun set(on: Boolean, now: Long): GroupAskAgent = if (on == isOn) this else copy(deadline = if (on) now + idleMillis else null)

    fun expire(now: Long): GroupAskAgent = if (deadline != null && deadline <= now) copy(deadline = null) else this

    /** A send while it is on keeps it on for another [idleMillis]. */
    fun sent(now: Long): GroupAskAgent = expire(now).let { if (it.isOn) it.copy(deadline = now + idleMillis) else it }

    fun addressesAgent(once: Boolean, now: Long): Boolean = expire(now).isOn || once

    companion object {
        const val IDLE_MILLIS = 10 * 60_000L
        /** Debug builds only, for hand checks (iOS `--ask-impo-short-idle`). */
        const val SHORT_IDLE_MILLIS = 10_000L
    }
}

/** iOS MainChatComposerMode (contracts/family-main-chat.md, Composer): which Main Chat the composer writes in. */
enum class MainChatComposerMode {
    /** The person's own Main Chat: always the agent look, with a fixed Impo mark. */
    Personal,
    Group;

    fun summonMark(summoned: Boolean): SummonMark = when (this) {
        Personal -> SummonMark.Personal
        Group -> if (summoned) SummonMark.On else SummonMark.Off
    }

    /** The tinted field, the forest hold bar and the forest placeholder. */
    fun usesAgentStyle(summoned: Boolean): Boolean = summonMark(summoned).isOn

    fun summoning(summoned: Boolean): Boolean = this == Group && summoned

    companion object {
        fun of(inGroup: Boolean): MainChatComposerMode = if (inGroup) Group else Personal
    }
}

enum class SummonMark {
    Off, On, Personal;

    val isOn: Boolean get() = this != Off

    /** The switch's accessibility value, On or Off. Personal is an image and has none. */
    val accessibilityOn: Boolean? get() = when (this) {
        Off -> false
        On -> true
        Personal -> null
    }
}

/** The words after a reply's quote ("> " lines, then a blank line), as the bubble shows them. */
internal fun replyBody(text: String): String {
    val end = text.indexOf("\n\n")
    return if (text.startsWith('>') && end >= 0 && text.substring(0, end).split('\n').all { it.startsWith('>') }) text.substring(end + 2) else text
}

/**
 * iOS ChatMessage.isAgentQuestion: a person's message sent with Ask Impo (`addressedTo: "agent"`, or [localAddressedTo]
 * from the outgoing row before the server row has it), or one whose words open with @impo. A sticker never is.
 */
fun ConversationMessage.isAgentQuestion(localAddressedTo: String? = null): Boolean = role == "user" && sticker == null &&
    ((addressedTo ?: localAddressedTo) == ADDRESSED_TO_AGENT || MainChatMentions.startsWithAgentMention(replyBody(text)))

/** iOS ChatMessage.actionText for a person's message: the words without the reply quote, or the file names. */
private val ConversationMessage.questionText: String
    get() = if (text.isBlank()) files.joinToString("\n") { it.name } else replyBody(text)

/**
 * iOS GroupAskAgentState.replyQuestions: the question an agent reply quotes, by the reply's message id. A reply
 * quotes the message it answers only when another row stands between the two.
 */
fun replyQuestions(rows: List<ConversationRow>): Map<String, String> {
    var previousIndex: Int? = null
    val quotes = LinkedHashMap<String, String>()
    rows.forEachIndexed { index, row ->
        val sequence = row.sequence ?: return@forEachIndexed
        val before = previousIndex
        previousIndex = index
        if (row.message.role != "assistant" || row.message.taskResult != null || before == null || before >= index - 1) return@forEachIndexed
        val question = rows[before].message
        if (rows[before].sequence != sequence - 1 || question.role != "user") return@forEachIndexed
        if (!question.isAgentQuestion(rows[before].outgoing?.addressedTo) && !MainChatMentions.mentionsAgent(question.text)) return@forEachIndexed
        question.questionText.takeIf { it.isNotEmpty() }?.let { quotes[row.message.id] = it }
    }
    return quotes
}

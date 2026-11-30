package ai.impo.client

/** A conversation's rows top to bottom: server messages, this device's local rows, then the messages held below them. */
data class ConversationRows(val listed: List<ConversationMessage>, val local: List<OutgoingMessage>, val held: List<ConversationMessage>)

/** True when this server message is the history copy of [row]. */
fun ConversationMessage.represents(row: OutgoingMessage) = author?.self != false &&
    row.delivery.matches(OutgoingDelivery.Message(row.delivery.scope, id, role, clientMessageId))

/**
 * Impo layout order (`contracts/outgoing-delivery.md`). On an equal sequence the person's message comes first. While a
 * row this session sent is in flight, messages newer than the history it was sent after ([sentAfter], by client id)
 * stay below it, so a reply's stream never shows above the message it answers. A failed row holds nothing.
 */
fun conversationRows(messages: List<ConversationMessage>, outgoing: List<OutgoingMessage>, sentAfter: Map<String, Int>): ConversationRows {
    val shown = messages.sortedWith(compareBy({ it.sequence }, { it.role != "user" }))
    val local = outgoing.filter { row -> shown.none { it.represents(row) } }
    val holdAfter = local.filter { it.delivery.phase != "failed" }.mapNotNull { sentAfter[it.delivery.clientId] }.minOrNull()
        ?: return ConversationRows(shown, local, emptyList())
    val (listed, held) = shown.partition { it.sequence <= holdAfter }
    return ConversationRows(listed, local, held)
}

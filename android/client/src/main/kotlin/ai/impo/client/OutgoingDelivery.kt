package ai.impo.client

import kotlinx.serialization.Serializable

@Serializable data class OutgoingDelivery(
    val scope: String, val clientId: String, val text: String,
    val phase: String = "preparing", val attempt: Int = 0,
    val receiptKey: String? = null, val serverMessageId: String? = null,
    val failureCode: String? = null, val retryable: Boolean = false,
) {
    init { require(phase in setOf("preparing", "sending", "failed", "accepted")) }
    val canRetry get() = phase == "failed" && retryable
    /** Still on its way: an indicator beside the bubble shows it, inside the row's height (contracts/outgoing-delivery.md). */
    val sending get() = phase == "preparing" || phase == "sending"
    /** What a row shows for this delivery (contracts/outgoing-delivery.md, "Impo rows keep their height across a send"). */
    enum class Presentation {
        /** Nothing: the message is accepted. */
        None,
        /** A small indicator beside the bubble that adds no height; nothing is drawn under the bubble. */
        Indicator,
        /** A mark in the indicator's place. The reason and Retry open from it; nothing is drawn under the bubble. */
        Failed,
    }
    /** No phase adds a line, so the row has one height from the tap to the end. */
    val presentation get() = when (phase) { "failed" -> Presentation.Failed; "accepted" -> Presentation.None; else -> Presentation.Indicator }
    @Serializable data class Event(
        val type: String, val scope: String, val clientId: String, val attempt: Int? = null,
        val code: String? = null, val retryable: Boolean? = null, val receiptKey: String? = null,
        val serverMessageId: String? = null, val messageId: String? = null, val role: String? = null,
        val messageClientId: String? = null, val messageReceiptKey: String? = null,
    )
    @Serializable data class Message(val scope: String, val id: String, val role: String, val clientId: String? = null, val receiptKey: String? = null)
    @Serializable data class Projection(val localVisible: Boolean, val matchedServerId: String?, val visibleUserRows: Int, val attachedPhase: String?)
    fun matches(message: Message) = message.scope == scope && message.role == "user" &&
        (message.clientId == clientId || (serverMessageId != null && message.id == serverMessageId) || (receiptKey != null && message.receiptKey == receiptKey))
    fun reduced(event: Event): OutgoingDelivery? {
        require(event.type in setOf("attemptStarted", "attemptFailed", "receiptAccepted", "messageObserved", "restored", "dismissed"))
        if (event.scope != scope || event.clientId != clientId) return this
        return when (event.type) {
            "attemptStarted" -> if ((phase == "preparing" || canRetry) && (event.attempt ?: -1) > attempt)
                copy(phase = "sending", attempt = event.attempt!!, failureCode = null, retryable = false) else this
            "attemptFailed" -> if (phase != "accepted" && event.attempt == attempt)
                copy(phase = "failed", failureCode = event.code, retryable = event.retryable == true) else this
            "receiptAccepted" -> if (phase == "accepted") this else copy(phase = "accepted", receiptKey = event.receiptKey,
                serverMessageId = event.serverMessageId ?: serverMessageId, failureCode = null, retryable = false)
            "messageObserved" -> if (matches(Message(event.scope, event.messageId ?: "", event.role ?: "", event.messageClientId, event.messageReceiptKey)))
                copy(serverMessageId = event.messageId) else this
            "restored" -> if (phase in setOf("preparing", "sending")) copy(phase = "failed", failureCode = "unconfirmed", retryable = true) else this
            "dismissed" -> if (phase == "failed") null else this
            else -> error("Unknown delivery event")
        }
    }
    fun event(type: String, attempt: Int? = null, code: String? = null, retryable: Boolean? = null,
        receiptKey: String? = null, serverMessageId: String? = null) = reduced(Event(type, scope, clientId, attempt, code, retryable, receiptKey, serverMessageId)) ?: this
    companion object {
        fun project(activeScope: String, outgoing: OutgoingDelivery?, canonical: List<Message>): Projection {
            val rows = canonical.filter { it.scope == activeScope }
            val visible = outgoing?.takeIf { it.scope == activeScope }
            val matched = visible?.let { value -> rows.firstOrNull(value::matches) }
            val local = visible != null && matched == null
            return Projection(local, matched?.id, rows.count { it.role == "user" } + if (local) 1 else 0, visible?.phase)
        }
    }
}

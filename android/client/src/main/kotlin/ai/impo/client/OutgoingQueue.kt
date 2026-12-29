package ai.impo.client

/** The most unconfirmed messages one conversation holds (contracts/outgoing-delivery.md, Several unsent messages). */
const val UNSENT_MESSAGE_LIMIT = 50

/**
 * contracts/outgoing-delivery.md, Several unsent messages: one conversation's messages in row order. They leave one at
 * a time in capture order; a failed one is set aside and never holds back a later one. [next] may start now, [canSend]
 * says whether Send accepts a new one. Pure: no IDs, time, storage or network.
 */
data class OutgoingQueue(val entries: List<Entry> = emptyList(), val unconfirmedLimit: Int = UNSENT_MESSAGE_LIMIT) {
    data class Entry(val clientId: String, val phase: String, val retryable: Boolean = false) {
        init { require(phase in PHASES) { "Unknown queue phase $phase" } }
    }

    val unconfirmed: Int get() = entries.count { it.phase != "accepted" }
    val canSend: Boolean get() = unconfirmed < unconfirmedLimit
    val next: String? get() = if (entries.any { it.phase == "sending" }) null else entries.firstOrNull { it.phase == "preparing" }?.clientId
    fun canRetry(clientId: String): Boolean = entries.any { it.clientId == clientId && it.phase == "failed" && it.retryable }

    fun capture(clientId: String): OutgoingQueue? =
        if (!canSend || entries.any { it.clientId == clientId }) null else copy(entries = entries + Entry(clientId, "preparing"))
    fun start(clientId: String): OutgoingQueue = if (next != clientId) this else change(clientId) { it.copy(phase = "sending") }
    fun fail(clientId: String, retryable: Boolean = true): OutgoingQueue =
        change(clientId) { if (it.phase == "sending") it.copy(phase = "failed", retryable = retryable) else it }
    fun accept(clientId: String): OutgoingQueue =
        change(clientId) { if (it.phase == "sending" || it.phase == "failed") it.copy(phase = "accepted", retryable = false) else it }
    fun retry(clientId: String): OutgoingQueue =
        if (!canRetry(clientId)) this else copy(entries = entries.filterNot { it.clientId == clientId } + Entry(clientId, "preparing"))
    fun dismiss(clientId: String): OutgoingQueue = copy(entries = entries.filterNot { it.clientId == clientId && it.phase == "failed" })
    fun restore(): OutgoingQueue = copy(entries = entries.map { if (it.phase == "preparing" || it.phase == "sending") it.copy(phase = "failed", retryable = true) else it })

    private fun change(clientId: String, transform: (Entry) -> Entry) = copy(entries = entries.map { if (it.clientId == clientId) transform(it) else it })

    companion object {
        val PHASES = setOf("preparing", "sending", "failed", "accepted")
        val EVENTS = setOf("capture", "start", "fail", "accept", "retry", "dismiss", "restore")
    }
}

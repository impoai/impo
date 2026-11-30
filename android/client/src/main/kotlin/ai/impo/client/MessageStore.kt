package ai.impo.client

import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/** What the store asks the session to do next (contracts/message-store.md). */
sealed interface StoreEffect {
    data class Subscribe(val submissionId: String) : StoreEffect
    /** [reason] is `accepted`, `followed`, `stream-finished`, `stream-broken` or `reconnect`. */
    data class Refresh(val reason: String) : StoreEffect
}
enum class StreamOutcome { Finished, Broken, Aborted }
/** The reducer's view of one reply after a stream event. */
data class StreamSnapshot(val messageId: String, val text: String, val parts: List<JsonElement>, val status: String, val finished: Boolean, val error: String? = null)

/** Parts the stream never sends; history keeps them while a stream writes the message. */
private val HISTORY_ONLY = setOf(GadgetOrigin.PartType, CallRecord.PartType)
private fun JsonElement.partType() = ((this as? JsonObject)?.get("type") as? JsonPrimitive)?.contentOrNull
private val ConversationMessage.unfinished get() = role == "assistant" && status !in TERMINAL_MESSAGE_STATUSES
/** Text placeholders are not content; tool, file and generated UI parts are. */
private val ConversationMessage.hasContent get() = text.isNotBlank() || parts.any { part ->
    part.partType() != "text" || ((part as? JsonObject)?.get("text") as? JsonPrimitive)?.contentOrNull?.isNotBlank() == true
}
/** History can report a reply completed before its content arrives. */
private val ConversationMessage.toRecover get() = unfinished || (role == "assistant" && status == "completed" && !hasContent)

/**
 * One conversation's messages and who may change each one (contracts/message-store.md).
 * No I/O: the session reports every read and stream result and carries out the effects. Not thread-safe.
 */
class MessageStore {
    var messages: List<ConversationMessage> = emptyList(); private set
    var active: List<String> = emptyList(); private set
    /** Null, `reconnecting` or `offline`. */
    var connection: String? = null; private set
    val working get() = active.isNotEmpty()

    private class Read { val messages = mutableSetOf<String>(); val submissions = mutableSetOf<String>(); val finished = mutableSetOf<String>() }
    /** Open streams by submission, with the message each one writes once known. */
    private val streams = linkedMapOf<String, String?>()
    private val broken = mutableMapOf<String, Int>()
    private var failedReads = 0
    private val reads = mutableMapOf<String, Read>()

    /** The next forward read starts below the oldest reply still to recover. */
    fun syncAfter(latestSequence: Int): Int = (messages.filter { it.toRecover }.map { it.sequence - 1 } + latestSequence).min()
    /** Streams of this submission that broke since its last finish or reconnect. */
    fun brokenCount(submissionId: String) = broken[submissionId] ?: 0

    fun restored(cached: List<ConversationMessage>) {
        val shown = messages.mapTo(mutableSetOf()) { it.id }
        place(cached.filter { it.id !in shown })
    }
    fun readStarted(read: String) { reads[read] = Read() }
    fun pageRead(read: String, page: List<ConversationMessage>, activeSubmissions: List<ActiveSubmission>): List<StoreEffect> {
        val changed = endRead(read)
        merge(page, changed)
        val next = activeSubmissions.filter { it.status !in TERMINAL_MESSAGE_STATUSES }.mapTo(linkedSetOf()) { it.submissionId }
        changed.submissions.filter { it in active }.forEach { next += it }
        next -= changed.finished
        active = next.toList()
        failedReads = 0
        connection = if (active.any(::offline)) "offline" else null
        return subscriptions()
    }
    fun olderRead(read: String, page: List<ConversationMessage>) = merge(page, endRead(read))
    fun readFailed(read: String) {
        reads.remove(read)
        failedReads++
        connection = if (failedReads >= 3) "offline" else "reconnecting"
    }
    fun accepted(submissionId: String, messageId: String, text: String, createdAt: String?): List<StoreEffect> {
        if (messages.none { it.id == messageId }) place(listOf(ConversationMessage(messageId, "user", nextSequence(), text, "completed", createdAt)))
        touch(messageId, submissionId)
        if (submissionId !in active) active = active + submissionId
        return listOf(StoreEffect.Subscribe(submissionId), StoreEffect.Refresh("accepted"))
    }
    /** A run this client did not send, such as a device-recovery continuation. */
    fun followed(submissionId: String): List<StoreEffect> {
        reads.values.forEach { it.submissions += submissionId }
        if (submissionId !in active) active = active + submissionId
        return listOf(StoreEffect.Subscribe(submissionId), StoreEffect.Refresh("followed"))
    }
    fun streamOpened(submissionId: String) { streams[submissionId] = null }
    fun streamUpdated(submissionId: String, now: String, snapshot: StreamSnapshot) {
        val id = snapshot.messageId
        streams[submissionId] = id
        val prior = messages.firstOrNull { it.id == id }
        val kept = prior?.parts.orEmpty().filter { it.partType() in HISTORY_ONLY }
        val status = if (!snapshot.finished) "streaming" else if (snapshot.error != null) "failed" else snapshot.status
        val message = ConversationMessage(id, "assistant", prior?.sequence ?: nextSequence(), snapshot.text, status,
            if (prior != null) prior.createdAt else now, snapshot.parts + kept,
            replyError = snapshot.error?.takeIf { it == "content_policy_violation" } ?: prior?.replyError)
        messages = if (prior != null) messages.map { if (it.id == id) message else it } else messages + message
        touch(id, submissionId)
        if (snapshot.finished && status in TERMINAL_MESSAGE_STATUSES) {
            active = active - submissionId
            reads.values.forEach { it.finished += submissionId }
        }
        // Received data proves this subscription is connected. Keep another
        // reply's recovery warning and preserve the bounded retry counts.
        val waiting = active.filter { brokenCount(it) > 0 && streams[it] == null }
        connection = when {
            waiting.any(::offline) -> "offline"
            waiting.isNotEmpty() -> "reconnecting"
            else -> null
        }
    }
    fun streamEnded(submissionId: String, outcome: StreamOutcome): List<StoreEffect> {
        val owned = streams.remove(submissionId)
        if (owned != null) {
            messages = messages.map { if (it.id == owned && it.status == "streaming") it.copy(status = "reconnecting") else it }
            touch(owned, submissionId)
        }
        return when (outcome) {
            StreamOutcome.Finished -> { broken.remove(submissionId); listOf(StoreEffect.Refresh("stream-finished")) }
            StreamOutcome.Broken -> {
                broken[submissionId] = brokenCount(submissionId) + 1
                connection = if (offline(submissionId)) "offline" else "reconnecting"
                listOf(StoreEffect.Refresh("stream-broken"))
            }
            StreamOutcome.Aborted -> emptyList()
        }
    }
    /** The person asked to try again: counts reset and the next read follows every active run. */
    fun reconnect(): List<StoreEffect> {
        broken.clear()
        failedReads = 0
        connection = "reconnecting"
        return listOf(StoreEffect.Refresh("reconnect"))
    }

    private fun offline(submissionId: String) = brokenCount(submissionId) >= 5
    private fun subscriptions(): List<StoreEffect> =
        active.filter { it !in streams && !offline(it) }.sorted().map { StoreEffect.Subscribe(it) }
    private fun endRead(read: String) = reads.remove(read) ?: Read()
    private fun touch(messageId: String, submissionId: String) = reads.values.forEach { it.messages += messageId; it.submissions += submissionId }
    private fun nextSequence() = (messages.maxOfOrNull { it.sequence } ?: 0) + 1
    /** A read replaces a message unless a stream owns it or something changed it after the read started. */
    private fun merge(incoming: List<ConversationMessage>, changed: Read) {
        val owned = streams.values.filterNotNull().toSet()
        val byId = messages.associateByTo(linkedMapOf()) { it.id }
        val added = mutableListOf<ConversationMessage>()
        for (message in incoming) {
            val current = byId[message.id]
            if (current == null) { added += message; continue }
            // An unchanged message keeps its instance, so the UI sees only the rows that changed.
            val identity = current.clientMessageId ?: message.clientMessageId
            byId[message.id] = if (message.id in owned || message.id in changed.messages) (if (current.sequence == message.sequence && current.clientMessageId == identity) current else current.copy(sequence = message.sequence, clientMessageId = identity))
                else if (current == message) current else message.copy(clientMessageId = identity)
        }
        messages = messages.map { byId.getValue(it.id) }
        place(added)
    }
    /** A stable sort keeps first-seen order among equal sequences. */
    private fun place(added: List<ConversationMessage>) { messages = (messages + added).sortedBy { it.sequence } }
}

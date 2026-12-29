package ai.impo.client

import kotlinx.serialization.json.JsonArray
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
private val HISTORY_ONLY = setOf(GadgetOrigin.PartType, CallRecord.PartType, TaskResultLink.PartType)
/**
 * contracts/message-store.md, rule 5: a stream writes the text, the parts, the status and the reply error of the
 * message it owns. Everything a stream never sends stays from the shown message: its place and time, and what only
 * a read gives (the Debug trace and usage, the author). A row therefore never loses something it drew when its
 * stream starts.
 */
private fun ConversationMessage.written(text: String, status: String, parts: List<JsonElement>, replyError: String?) =
    copy(role = "assistant", text = text, status = status, parts = parts, replyError = replyError ?: this.replyError)
private fun JsonElement.partType() = ((this as? JsonObject)?.get("type") as? JsonPrimitive)?.contentOrNull
private fun JsonElement?.string(key: String) = ((this as? JsonObject)?.get(key) as? JsonPrimitive)?.takeIf { it.isString }?.content
private const val FILE_PART = "data-instant-file"
private const val PRODUCT_PART = "data-impo-products"
/** The states of a tool call before its result, in order. Every other state is a result. */
private val CALL_STATES = listOf("input-streaming", "input-available")
private fun JsonElement.callRank() = CALL_STATES.indexOf(string("state")).let { if (it < 0) CALL_STATES.size else it }
/**
 * The id of a part that a replayed stream can lack for a time: a tool call by its call id, a delivered file by its
 * file id, a product set by its selection id (by its first product when it has none). Null for every other part.
 */
private fun JsonElement.replayKey(): String? {
    if (partType() in HISTORY_ONLY) return null
    string("toolCallId")?.let { return "call:$it" }
    val data = (this as? JsonObject)?.get("data")
    return when (partType()) {
        FILE_PART -> data.string("fileId")?.let { "file:$it" }
        PRODUCT_PART -> (data.string("selectionId")?.takeIf { it.isNotEmpty() }
            ?: (((data as? JsonObject)?.get("productIds") as? JsonArray)?.firstOrNull() as? JsonPrimitive)?.takeIf { it.isString }?.content)?.let { "products:$it" }
        else -> null
    }
}
/**
 * contracts/message-store.md, rule 5, parts. A stream that attaches to a run already going replays it from its
 * start, so for a time its snapshot has less than a read gave. A call, a file or a product set that the shown
 * message has and the snapshot does not have yet stays, so a card, an action or an image never leaves a reply and
 * comes back. For a part both have the snapshot's is used; a call keeps the later of its two states. The order is
 * the snapshot's parts, then the kept ones, then the parts a stream never sends.
 */
private fun streamedParts(shown: List<JsonElement>, snapshot: List<JsonElement>): List<JsonElement> {
    val held = LinkedHashMap<String, JsonElement>()
    for (part in shown) part.replayKey()?.let { held[it] = part }
    val sent = snapshot.map { part ->
        val prior = part.replayKey()?.let(held::remove)
        if (prior != null && prior.string("toolCallId") != null && prior.callRank() > part.callRank()) prior else part
    }
    return sent + held.values + shown.filter { it.partType() in HISTORY_ONLY }
}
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
    /**
     * Counts every sign of a run: a receipt, a run that is followed, a stream that opens, writes or ends. A history
     * read during which the count changed is older than a sign, so it says nothing about a reply that is not in
     * [active] (contracts/timeline.md, rule 6).
     */
    var runSigns = 0; private set

    private val replyIds = mutableMapOf<String, String>()
    private val repliesMissingFromHistory = mutableSetOf<String>()
    val awaitingReplyHistory get() = repliesMissingFromHistory.isNotEmpty()
    val waitingForReplyContent get() = awaitingReplyHistory || active.any { submission ->
        val id = replyIds[submission]
        id == null || messages.none { it.id == id && !it.isEmptyReply }
    }

    fun stopWaitingForReplyHistory() { repliesMissingFromHistory.clear() }

    private val gone = mutableSetOf<String>()
    fun deleted(ids: Set<String>) {
        if (ids.isEmpty()) return
        gone += ids
        withdrawn(ids)
    }
    /**
     * This device's record of the sync feed no longer has these messages (contracts/message-sync.md): they leave the
     * list and a stream that writes one of them ends, but unlike [deleted] a later read can show them again.
     */
    fun withdrawn(ids: Set<String>) {
        if (ids.isEmpty()) return
        val ended = streams.filterValues { it != null && it in ids }.keys.toList()
        ended.forEach { streams.remove(it); replyIds.remove(it) }
        active = active - ended.toSet()
        messages = messages.filter { it.id !in ids }
        ids.forEach { writers.remove(it) }
        unplaced -= ids
        repliesMissingFromHistory -= ids
    }

    /** The run that writes each reply, as a read or a stream named it. */
    private val writers = mutableMapOf<String, String>()
    /** Messages whose sequence this store made up, until a read gives the server's. */
    private val unplaced = mutableSetOf<String>()
    /** The run that writes this reply, when the client knows it (contracts/timeline.md, `rows`). */
    fun submissionOf(messageId: String): String? = writers[messageId]
    /** False while the message's sequence is not the server's: a receipt or a stream named it and no read has shown it. */
    fun isPlaced(messageId: String) = messageId !in unplaced

    fun correlateOutgoing(outgoing: List<OutgoingMessage>) {
        if (outgoing.isEmpty()) return
        val candidates = outgoing.associateBy { it.delivery.serverMessageId }
        messages = messages.map { message ->
            val row = candidates[message.id]
            if (message.clientMessageId == null && row != null && message.represents(row))
                message.copy(clientMessageId = row.delivery.clientId)
            else message
        }
    }

    private fun retainReplyWait(id: String) {
        if (messages.none { it.id == id && !it.isEmptyReply }) repliesMissingFromHistory.add(id)
        else repliesMissingFromHistory.remove(id)
    }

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
        place(cached.filter { it.id !in shown && it.id !in gone })
    }
    fun readStarted(read: String) { reads[read] = Read() }
    fun pageRead(read: String, page: List<ConversationMessage>, activeSubmissions: List<ActiveSubmission>): List<StoreEffect> {
        val changed = endRead(read)
        merge(page, changed)
        val next = activeSubmissions.filter { it.status !in TERMINAL_MESSAGE_STATUSES }.mapTo(linkedSetOf()) { it.submissionId }
        changed.submissions.filter { it in active }.forEach { next += it }
        next -= changed.finished
        for (submission in active) {
            if (submission !in next) replyIds.remove(submission)?.let(::retainReplyWait)
        }
        for (submission in activeSubmissions) {
            writers[submission.messageId] = submission.submissionId
            if (submission.submissionId in next) replyIds[submission.submissionId] = submission.messageId
        }
        repliesMissingFromHistory.removeAll { id -> messages.any { it.id == id && !it.isEmptyReply } }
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
    /**
     * A page from this device's record of the sync feed (contracts/message-sync.md). The record can be older than
     * what the streams said, so it never takes back a stream's message or run. With [confirmsActive] the page also
     * says which runs are going.
     */
    fun localRead(page: List<ConversationMessage>, activeSubmissions: List<ActiveSubmission>, confirmsActive: Boolean): List<StoreEffect> {
        if (!confirmsActive) {
            for (submission in activeSubmissions) writers[submission.messageId] = submission.submissionId
            merge(page, Read())
            return emptyList()
        }
        val read = "local-${java.util.UUID.randomUUID()}"
        reads[read] = Read().apply { submissions += streams.keys }
        return pageRead(read, page, activeSubmissions)
    }
    fun accepted(submissionId: String, messageId: String, text: String, createdAt: String?): List<StoreEffect> {
        runSigns++
        if (messages.none { it.id == messageId }) {
            place(listOf(ConversationMessage(messageId, "user", nextSequence(), text, "completed", createdAt)))
            unplaced += messageId
        }
        touch(messageId, submissionId)
        if (submissionId !in active) active = active + submissionId
        return listOf(StoreEffect.Subscribe(submissionId), StoreEffect.Refresh("accepted"))
    }
    /** A run this client did not send, such as a device-recovery continuation. */
    fun followed(submissionId: String): List<StoreEffect> {
        runSigns++
        reads.values.forEach { it.submissions += submissionId }
        if (submissionId !in active) active = active + submissionId
        return listOf(StoreEffect.Subscribe(submissionId), StoreEffect.Refresh("followed"))
    }
    fun streamOpened(submissionId: String) { runSigns++; streams[submissionId] = null }
    fun streamUpdated(submissionId: String, now: String, snapshot: StreamSnapshot) {
        runSigns++
        val id = snapshot.messageId
        if (id in gone) { streams.remove(submissionId); replyIds.remove(submissionId); active = active - submissionId; return }
        streams[submissionId] = id
        if (submissionId in active) replyIds[submissionId] = id
        val prior = messages.firstOrNull { it.id == id }
        val parts = streamedParts(prior?.parts.orEmpty(), snapshot.parts)
        val status = if (!snapshot.finished) "streaming" else if (snapshot.error != null) "failed" else snapshot.status
        val snapshotText = snapshot.text
        val text = prior?.text?.takeIf { it.isNotBlank() && (snapshotText.isBlank() || it.startsWith(snapshotText)) } ?: snapshotText
        val replyError = snapshot.error?.takeIf { it == "content_policy_violation" || it == "max_steps" }
        val message = if (prior != null && prior.status in TERMINAL_MESSAGE_STATUSES && !prior.isEmptyReply && !snapshot.finished) prior
            else prior?.written(text, status, parts, replyError)
                ?: ConversationMessage(id, "assistant", nextSequence(), text, status, now, parts, replyError = replyError)
        messages = if (prior != null) messages.map { if (it.id == id) message else it } else messages + message
        writers[id] = submissionId
        if (prior == null) unplaced += id
        touch(id, submissionId)
        if (!message.isEmptyReply) repliesMissingFromHistory.remove(id)
        if (snapshot.finished && status in TERMINAL_MESSAGE_STATUSES) {
            active = active - submissionId
            replyIds.remove(submissionId)
            if (status == "completed") retainReplyWait(id)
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
        runSigns++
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
            if (message.id in gone) continue
            val current = byId[message.id]
            if (current == null) { added += message; continue }
            // An unchanged message keeps its instance, so the UI sees only the rows that changed.
            val identity = current.clientMessageId ?: message.clientMessageId
            val addressed = current.addressedTo ?: message.addressedTo
            val mentions = current.mentions.ifEmpty { message.mentions }
            val emptyEcho = message.isEmptyReply && !current.isEmptyReply
            byId[message.id] = if (message.id in owned || message.id in changed.messages || emptyEcho) (if (current.sequence == message.sequence && current.clientMessageId == identity && current.addressedTo == addressed && current.mentions == mentions) current
                    else current.copy(sequence = message.sequence, clientMessageId = identity, addressedTo = addressed, mentions = mentions))
                else if (current == message) current else message.copy(clientMessageId = identity, addressedTo = addressed)
        }
        messages = messages.map { byId.getValue(it.id) }
        for (message in incoming) unplaced -= message.id
        place(added)
    }
    /** A stable sort keeps first-seen order among equal sequences. */
    private fun place(added: List<ConversationMessage>) { messages = (messages + added).sortedBy { it.sequence } }
}

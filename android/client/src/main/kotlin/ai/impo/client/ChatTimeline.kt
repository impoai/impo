package ai.impo.client

import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/** Where a message this client sends is (contracts/timeline.md, Entry). */
enum class TimelinePhase(val value: String) { Sending("sending"), Sent("sent"), Failed("failed") }

/** One change of a message this client sends: the tap, the receipt, a failure or a retry. */
data class TimelineSend<L>(
    val clientId: String,
    val phase: TimelinePhase,
    /**
     * The server accepted the send and its run is going: the reply's place is directly after the message.
     * Only a `sent` send gets that place, so a send that fails never has one to give back.
     */
    val wantsReply: Boolean,
    val local: L,
    val serverMessageId: String? = null,
    val sequence: Int? = null,
    val submissionId: String? = null,
    val replyMessageId: String? = null,
    val shownAt: String? = null,
)

/** A server copy of a message, as a read, the saved page or a stream gave it. */
data class TimelineRow(
    val message: ConversationMessage,
    /** The sequence is the server's. A stream that names a message no read has shown yet has none. */
    val placed: Boolean = true,
    /** The run that writes this reply, when the client knows it. */
    val submissionId: String? = null,
    /** A message whose run may end with nothing to show (contracts/timeline.md, rule 10). It follows from the message, so no caller has to set it. */
    val quiet: Boolean = message.startsQuietRun,
)

enum class TimelineKind { Message, Reply }

/** One row of the message list (contracts/timeline.md, Entry). Only [ChatTimeline] makes and changes one. */
@ConsistentCopyVisibility
data class TimelineEntry<L> internal constructor(
    val key: String,
    val kind: TimelineKind,
    val server: ConversationMessage? = null,
    val sequence: Int? = null,
    val local: L? = null,
    /** A message: its own client id. A reply: the client id of the own message it answers. */
    val clientId: String? = null,
    val phase: TimelinePhase? = null,
    val submissionId: String? = null,
    val open: Boolean = false,
    val shownAt: String? = null,
    internal val asked: Boolean = false,
    internal val quiet: Boolean = false,
) {
    /** The row has something to draw besides the activity line. */
    val shows: Boolean get() = server?.isListed == true || (kind == TimelineKind.Message && local != null)
    internal val unplacedSend: Boolean get() = kind == TimelineKind.Message && clientId != null && sequence == null
    internal val ended: Boolean get() = server?.let { it.isTerminal && it.isListed } == true
}

private val ConversationMessage.isTerminal get() = status in TERMINAL_MESSAGE_STATUSES
/** The message has something a list row draws: content, or a "Reply failed" or "Reply stopped" line. */
private val ConversationMessage.isListed get() = !isEmptyReply
private fun JsonElement.isFile() = ((this as? JsonObject)?.get("type") as? JsonPrimitive)?.contentOrNull == "data-instant-file"

/**
 * contracts/timeline.md: one conversation's rows, their order and how each one changes. No I/O:
 * the client reports what the stores and streams did, and draws [entries] one to one.
 * Not thread-safe: its owner calls it under one lock.
 */
class ChatTimeline<L> {
    private val list = ArrayList<TimelineEntry<L>>()
    private var snapshot: List<TimelineEntry<L>>? = emptyList()
    private var active: Set<String> = emptySet()
    private val gone = HashSet<String>()
    private val positions = HashMap<String, Int>()
    private var stale = false
    /** Server message id to the key of the entry that shows it, also before the copy arrives. */
    private val servers = HashMap<String, String>()
    /** Client id to key, for a send whose server copy came first under its own id. */
    private val aliases = HashMap<String, String>()
    /** Reply entries without a server copy. */
    private val waiting = LinkedHashSet<String>()

    /** The rows, top to bottom. The same list instance until an event changes a row. */
    val entries: List<TimelineEntry<L>> get() = snapshot ?: list.toList().also { snapshot = it }

    fun send(send: TimelineSend<L>) {
        var found = own(send.clientId)
        if (found == null) {
            val index = send.serverMessageId?.let { servers[it] }?.let(::index)
            if (index != null && list[index].kind == TimelineKind.Message && list[index].clientId == null) {
                aliases[send.clientId] = list[index].key
                found = index
            }
        }
        if (found != null && send.phase == TimelinePhase.Sending && list[found].let { it.phase == TimelinePhase.Failed && it.server == null && it.sequence == null }) {
            found = toEnd(found)
        }
        if (found == null) {
            if (send.serverMessageId?.let { it in gone } == true) return
            if (index(send.clientId) != null) return
            val position = if (send.sequence == null) list.size else place(send.sequence)
            insert(TimelineEntry(send.clientId, TimelineKind.Message, sequence = send.sequence, shownAt = send.shownAt), position)
            found = position
        }
        val old = list[found]
        val entry = old.copy(
            clientId = send.clientId, local = send.local,
            phase = if (old.server != null) TimelinePhase.Sent else if (old.phase != TimelinePhase.Sent) send.phase else old.phase,
            shownAt = old.shownAt ?: send.shownAt, submissionId = send.submissionId ?: old.submissionId, sequence = old.sequence ?: send.sequence,
        )
        set(found, entry)
        val id = send.serverMessageId
        if (id != null && entry.server == null && servers[id] == null && id !in gone) servers[id] = entry.key
        slot(found, send)
    }

    /**
     * The copies that have an entry are applied before the new ones, so an entry that was not placed
     * gets its sequence before a new row is placed around it (contracts/timeline.md, rule 3).
     */
    fun rows(rows: List<TimelineRow>) {
        val fresh = ArrayList<TimelineRow>()
        for (row in rows.sortedBy { it.message.sequence }) {
            if (row.message.id in gone) continue
            val index = find(row)
            if (index != null) update(index, row) else fresh += row
        }
        for (row in fresh) {
            val index = find(row)
            if (index != null) update(index, row) else add(row)
        }
    }

    fun runs(active: Collection<String>) {
        val next = active.toSet()
        if (next == this.active) return
        this.active = next
        for (index in list.indices) if (list[index].kind == TimelineKind.Reply && !list[index].open) refresh(index)
    }

    fun settle() {
        val removed = HashSet<String>()
        for (index in list.indices) {
            val entry = list[index]
            if (entry.kind != TimelineKind.Reply || !entry.open) continue
            if (entry.submissionId?.let { it in active } == true) continue
            if (entry.shows) set(index, entry.copy(open = false)) else removed += entry.key
        }
        drop(removed)
    }

    fun delivered(clientId: String) {
        val index = own(clientId) ?: return
        if (list[index].server == null) return
        set(index, list[index].copy(local = null, phase = TimelinePhase.Sent))
    }

    fun discard(clientId: String) {
        val index = own(clientId) ?: return
        if (list[index].server != null) return
        val removed = hashSetOf(list[index].key)
        unusedSlot(index, clientId)?.let { removed += list[it].key }
        drop(removed)
    }

    fun remove(ids: Collection<String>) {
        gone += ids
        val removed = HashSet<String>()
        for (id in ids) {
            val index = servers[id]?.let(::index) ?: continue
            val entry = list[index]
            removed += entry.key
            val client = entry.clientId
            if (client != null && entry.kind == TimelineKind.Message) unusedSlot(index, client)?.let { removed += list[it].key }
        }
        drop(removed)
    }

    fun reset() {
        list.clear(); snapshot = emptyList(); active = emptySet(); gone.clear(); positions.clear(); stale = false
        servers.clear(); aliases.clear(); waiting.clear()
    }

    /** contracts/timeline.md, rule 2: the reply slot comes with the receipt and no send takes it back. */
    private fun slot(index: Int, send: TimelineSend<L>) {
        if (!send.wantsReply || send.phase != TimelinePhase.Sent) return
        val next = index + 1
        if (!list[index].asked) {
            set(index, list[index].copy(asked = true))
            val after = list.getOrNull(next)
            if (after != null && after.kind == TimelineKind.Reply && after.clientId == null && answers(after, list[index], send.submissionId)) {
                set(next, after.copy(clientId = send.clientId))
            } else {
                val key = replyKey(send.clientId)
                if (index(key) != null) return
                insert(TimelineEntry(key, TimelineKind.Reply, clientId = send.clientId, open = true, shownAt = send.shownAt), next)
                waiting += key
            }
        }
        val reply = list.getOrNull(next) ?: return
        if (reply.kind != TimelineKind.Reply || reply.clientId != send.clientId) return
        if (reply.submissionId == null) set(next, reply.copy(submissionId = send.submissionId))
        val id = send.replyMessageId
        if (id != null && reply.server == null && servers[id] == null && id !in gone) servers[id] = reply.key
        refresh(next)
    }

    private fun answers(reply: TimelineEntry<L>, question: TimelineEntry<L>, run: String?): Boolean {
        if (reply.server?.taskResult != null) return false
        if (run != null && reply.submissionId == run) return true
        val asked = question.sequence ?: return false
        return reply.sequence == asked + 1
    }

    private fun unusedSlot(index: Int, clientId: String): Int? {
        val next = list.getOrNull(index + 1) ?: return null
        return (index + 1).takeIf { next.kind == TimelineKind.Reply && next.clientId == clientId && next.server == null && next.submissionId == null }
    }

    private fun find(row: TimelineRow): Int? {
        val message = row.message
        servers[message.id]?.let(::index)?.let { return it }
        if (message.taskResult != null) return null
        if (message.role != "assistant") {
            val index = message.clientMessageId?.let(::own) ?: return null
            return index.takeIf { list[it].server == null }
        }
        for (key in waiting) {
            val index = index(key) ?: continue
            val entry = list[index]
            if (entry.server != null) continue
            if (row.submissionId != null && entry.submissionId == row.submissionId) return index
            if (!row.placed || index == 0) continue
            val question = list[index - 1]
            if (question.kind == TimelineKind.Message && question.clientId == entry.clientId && question.sequence?.let { it + 1 == message.sequence } == true) return index
        }
        return null
    }

    private fun update(index: Int, row: TimelineRow) {
        val old = list[index]
        if (old.server == row.message && (!row.placed || old.sequence != null) && (row.submissionId == null || row.submissionId == old.submissionId) &&
            (old.quiet || old.kind != TimelineKind.Message || !row.quiet)) return
        set(index, old.copy(
            server = old.server?.let { forward(it, row.message) } ?: row.message,
            sequence = if (row.placed && old.sequence == null) row.message.sequence else old.sequence,
            submissionId = if (old.kind == TimelineKind.Reply && row.submissionId != null) row.submissionId else old.submissionId,
            phase = if (old.kind == TimelineKind.Message && old.clientId != null) TimelinePhase.Sent else old.phase,
            quiet = old.quiet || (old.kind == TimelineKind.Message && row.quiet),
        ))
        servers[row.message.id] = old.key
        waiting -= old.key
        refresh(index)
    }

    private fun add(row: TimelineRow) {
        val message = row.message
        val reply = message.role == "assistant"
        val running = reply && !message.isTerminal && row.submissionId?.let { it in active } == true
        if (!message.isListed && (!running || answersQuiet(row))) return
        val question = if (reply) asker(row.submissionId) else null
        val asking = question?.let { list[it].clientId }
        val client = message.clientMessageId
        val key = if (asking != null) replyKey(asking) else if (!reply && client != null && index(client) == null) client else message.id
        if (index(key) != null) return
        val sequence = message.sequence.takeIf { row.placed }
        val entry = TimelineEntry<L>(key, if (reply) TimelineKind.Reply else TimelineKind.Message, server = message, sequence = sequence,
            submissionId = row.submissionId.takeIf { reply }, open = running, shownAt = message.createdAt, quiet = !reply && row.quiet)
        if (question != null && asking != null) {
            set(question, list[question].copy(asked = true))
            insert(entry.copy(clientId = asking), question + 1)
        } else insert(entry, place(sequence))
        servers[message.id] = key
    }

    /**
     * contracts/timeline.md, rule 3: the reader's own message that started this run and has no reply entry yet.
     * A reply that names the run goes directly under it as its reply slot, also when the receipt was reported
     * before the run was followed and so made no slot.
     */
    private fun asker(run: String?): Int? {
        run ?: return null
        return list.indexOfFirst { it.kind == TimelineKind.Message && it.clientId != null && it.submissionId == run && !it.asked }.takeIf { it >= 0 }
    }

    /**
     * contracts/timeline.md, rule 10: the reply to a message that may get no answer has no row before
     * its first content, so a run that stays quiet draws nothing and has nothing to take back.
     */
    private fun answersQuiet(row: TimelineRow): Boolean = row.placed &&
        list.any { it.kind == TimelineKind.Message && it.quiet && it.sequence == row.message.sequence - 1 }

    /**
     * After the last entry the server placed at or before [sequence], and after the reply slot that
     * belongs to it; always above the reader's own sends that the server has not placed. A placed
     * row also goes above a reply that only a stream has named: a read that had that reply's place
     * would carry the reply too.
     */
    private fun place(sequence: Int?): Int {
        var position = list.size
        while (position > 0) {
            val known = list[position - 1].sequence
            if (known != null && (sequence == null || known <= sequence)) break
            position--
        }
        while (position < list.size && list[position].sequence == null && !list[position].unplacedSend &&
            (sequence == null || list[position].clientId != null)) position++
        return position
    }

    private fun refresh(index: Int) {
        val entry = list[index]
        if (entry.kind != TimelineKind.Reply) return
        if (entry.ended) set(index, entry.copy(open = false))
        else if (entry.submissionId?.let { it in active } == true) set(index, entry.copy(open = true))
    }

    private fun own(clientId: String): Int? = index(aliases[clientId] ?: clientId)?.takeIf { list[it].kind == TimelineKind.Message }

    private fun index(key: String): Int? {
        if (stale) {
            positions.clear()
            list.forEachIndexed { index, entry -> positions.putIfAbsent(entry.key, index) }
            assert(positions.size == list.size) { "two Timeline entries have one key" }
            stale = false
        }
        return positions[key]
    }

    private fun set(index: Int, entry: TimelineEntry<L>) {
        if (list[index] == entry) return
        list[index] = entry
        snapshot = null
    }

    private fun insert(entry: TimelineEntry<L>, position: Int) {
        if (position == list.size && !stale) positions[entry.key] = position else stale = true
        list.add(position, entry)
        snapshot = null
    }

    /** contracts/timeline.md, invariant 3: Retry is the one event that moves an entry. */
    private fun toEnd(index: Int): Int {
        if (index == list.lastIndex) return index
        list.add(list.removeAt(index))
        stale = true
        snapshot = null
        return list.lastIndex
    }

    private fun drop(keys: Set<String>) {
        if (keys.isEmpty()) return
        list.removeAll { it.key in keys }
        servers.values.removeAll(keys)
        aliases.values.removeAll(keys)
        waiting.removeAll(keys)
        stale = true
        snapshot = null
    }

    companion object {
        fun replyKey(clientId: String) = "reply:$clientId"

        /** contracts/timeline.md, rule 4: a copy with less than the row shows does not replace it. */
        internal fun forward(old: ConversationMessage, new: ConversationMessage): ConversationMessage {
            if (new.role != "assistant") {
                var next = if (new.clientMessageId == null) new.copy(clientMessageId = old.clientMessageId) else new
                if (next.text.isEmpty()) next = next.copy(text = old.text)
                if (next.files.isEmpty() && old.files.isNotEmpty()) next = next.copy(parts = next.parts + old.parts.filter { it.isFile() })
                if (next.voiceNote == null && old.voiceNote != null) next = next.copy(parts = next.parts + old.parts.filter(VoiceNote::isPart))
                if (next.sticker == null) next = next.copy(sticker = old.sticker)
                return next
            }
            if (new.isTerminal) return if (new.status != "completed" || new.isListed || !old.isListed) new else old
            if (old.isTerminal) return old
            return if (new.text.length >= old.text.length) new else old
        }
    }
}

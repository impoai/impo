package ai.impo.client

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable

/**
 * One session the person follows that is unread (contracts/read-state.md, `SessionRead`): Main Chat, a Group's Main
 * Chat, a Conversation or a gadget's conversation. [sessionId] is the conversation's id, [ownerId] the space that lists
 * it, [taskId] its Conversation (null for a Main Chat), [lastReadSeq] the person's cursor and [unreadCount] how many
 * unread items it holds, whoever they are addressed to (1…100). [place] names the entry that leads to its row
 * ([resolvedPlace]). A session the answer does not list has nothing unread.
 */
@Serializable data class SessionUnread(val sessionId: String, val ownerId: String? = null, val taskId: String? = null,
    val lastReadSeq: Int = 0, val unread: Boolean = true, val unreadCount: Int = 0, val place: String? = null) {
    /** What it adds to every mark and the badge (contracts/read-state.md, Marks): its unread count within 0…100. */
    val count: Int get() = if (unread) unreadCount.coerceIn(0, UNREAD_COUNT_CAP) else 0
    /** What its row shows: the count, never a dot (a dot is Today's); nothing at 0. */
    val mark: UnreadMark get() = chatMark(count)
}

/** A session counts at most this many unread items (contracts/read-state.md, Unread count). */
const val UNREAD_COUNT_CAP = 100

/** `GET /read-state` lists at most this many sessions, the most recently changed first. */
const val READ_STATE_SESSIONS = 200

/** Session ids are UUIDs; the server and the app may differ in case. */
fun sessionKey(sessionId: String): String = sessionId.lowercase()

/**
 * What this device knows of the person's cursors (contracts/read-state.md, Session cursors). [unread] holds the
 * sessions with something unread, [server] the furthest cursor a server answer has shown and [sent] the furthest this
 * device wrote and has no answer for yet; all by [sessionKey]. A cursor only moves forward. [read] is true once a
 * server answer gave the sessions: from then on every mark and the badge come from them ([marks]).
 */
data class SessionReads(val unread: Map<String, SessionUnread> = emptyMap(), val server: Map<String, Int> = emptyMap(),
    val sent: Map<String, Int> = emptyMap(), val read: Boolean = false) {
    /** The cursor this device knows for [sessionId]; null when no answer has shown one and nothing was sent. */
    fun cursor(sessionId: String): Int? = sessionKey(sessionId).let { key -> listOfNotNull(server[key], sent[key]).maxOrNull() }
    fun entry(sessionId: String?): SessionUnread? = sessionId?.let { unread[sessionKey(it)] }
    /**
     * The dot or count of a session's row (contracts/read-state.md, Session list); nothing for a session without an id
     * yet, and nothing while that session is the one on screen ([viewing]).
     */
    fun mark(sessionId: String?, viewing: String? = null): UnreadMark = rowMark(entry(sessionId), viewing)
    /** The dot or count of a Conversation's row, a gadget's conversation included, found by its task. */
    fun taskMark(taskId: String?, viewing: String? = null): UnreadMark =
        rowMark(taskId?.let { id -> unread.values.firstOrNull { it.taskId == id } }, viewing)
    private fun rowMark(entry: SessionUnread?, viewing: String?): UnreadMark =
        entry?.takeUnless { viewing != null && sessionKey(viewing) == sessionKey(it.sessionId) }?.mark ?: UnreadMark.None
    /**
     * Every count the app shows, the badge too, from the sessions this device holds (contracts/read-state.md, Marks).
     * [spaces] is the answer's list, Personal first; [openOwnerId] the open space, null in Personal.
     */
    fun marks(spaces: List<SpaceUnread>, openOwnerId: String?): Marks = sessionMarks(unread.values, spaces.map { it.ownerId }, openOwnerId)
}

/**
 * A `GET /read-state` answer: its sessions replace the known ones, and the open space's Main Chat gives that
 * session's cursor also while nothing is unread there. Where this device wrote a cursor the answer does not show yet
 * (it was read before the write landed), the session keeps what this device shows. [openOwnerId] is the space the
 * answer's `mainChat` belongs to.
 */
fun SessionReads.merged(read: ReadState, openOwnerId: String? = null): SessionReads {
    val chat = read.mainChat.conversationId?.let { id ->
        SessionUnread(id, openOwnerId, null, read.mainChat.lastReadSequence, read.mainChat.hasUnread, if (read.mainChat.hasUnread) 1 else 0, "mainChat")
    }
    val listed = if (chat == null || read.sessions.any { sessionKey(it.sessionId) == sessionKey(chat.sessionId) }) read.sessions else read.sessions + chat
    val rows = mutableMapOf<String, SessionUnread>()
    val positions = server.toMutableMap()
    val waiting = sent.toMutableMap()
    for (row in listed) {
        val key = sessionKey(row.sessionId)
        positions[key] = maxOf(positions[key] ?: 0, row.lastReadSeq)
        val wrote = waiting[key]
        if (wrote != null && wrote > row.lastReadSeq) { unread[key]?.let { rows[key] = it }; continue }
        if (wrote != null) waiting -= key
        if (row.unread) rows[key] = row.copy(lastReadSeq = positions.getValue(key))
    }
    return SessionReads(rows, positions, waiting, read = true)
}

/**
 * This device read [sessionId] up to [seq]. A position at or before the known cursor changes nothing; a session with
 * no known cursor takes any position once, 0 too, which is what makes the person follow a session they opened. When the
 * messages this device holds have nothing unread after [seq] ([remaining] 0) the session's mark goes at once; else it
 * shows the [remaining] count this device holds until the next server read.
 */
fun SessionReads.reading(sessionId: String, seq: Int, remaining: Int): SessionReads {
    if (seq <= (cursor(sessionId) ?: -1)) return this
    val key = sessionKey(sessionId)
    val entry = unread[key]
    val rows = when {
        entry == null -> unread
        remaining > 0 -> unread + (key to entry.copy(lastReadSeq = seq, unreadCount = minOf(maxOf(1, entry.unreadCount), remaining)))
        else -> unread - key
    }
    return copy(unread = rows, sent = sent + (key to seq))
}

/**
 * A finished item this device holds past the cursor it knows makes the session unread at once, with the count this
 * device holds; the server read confirms it later. Nothing changes for a session already marked or without a known cursor.
 */
fun SessionReads.noticing(sessionId: String, ownerId: String?, taskId: String?, messages: List<ConversationMessage>): SessionReads {
    val key = sessionKey(sessionId)
    if (key in unread) return this
    val known = cursor(sessionId) ?: return this
    val count = sessionUnreadCount(messages, known)
    return if (count > 0) copy(unread = unread + (key to SessionUnread(sessionId, ownerId, taskId, known, unreadCount = count))) else this
}

/**
 * The server's position after a cursor write, from the write's answer or from a `readState` event: never behind one
 * already shown. A session still marked keeps its mark, from the new position, until the next server read recounts it.
 */
fun SessionReads.answered(sessionId: String, lastReadSeq: Int): SessionReads {
    val key = sessionKey(sessionId)
    val position = maxOf(server[key] ?: 0, lastReadSeq)
    val entry = unread[key]?.takeIf { it.lastReadSeq < position }
    return copy(unread = if (entry == null) unread else unread + (key to entry.copy(lastReadSeq = position)), server = server + (key to position),
        sent = if ((sent[key] ?: -1) <= position) sent - key else sent)
}

/**
 * A write up to [seq] failed: the position goes back, so the next read on screen sends it again, and the session shows
 * the mark it had [before] the write. Nothing changes when a later write moved on; a position a server answer already
 * shows was committed, and only its answer was lost.
 */
fun SessionReads.afterFailedWrite(sessionId: String, seq: Int, before: SessionUnread?): SessionReads {
    val key = sessionKey(sessionId)
    if (sent[key] != seq) return this
    if ((server[key] ?: -1) >= seq) return copy(sent = sent - key)
    val restored = before?.let { it.copy(lastReadSeq = maxOf(it.lastReadSeq, server[key] ?: 0)) }
    return copy(unread = if (restored == null) unread else unread + (key to restored), sent = sent - key)
}

/**
 * A finished item the reader did not write (contracts/read-state.md, Rules): the agent's message once completed or
 * failed, or a saved message of another person or a gadget. The reader's own messages and a reply still streaming
 * never count.
 */
private fun ConversationMessage.unreadAfter(sequence: Int) = this.sequence > sequence && when (role) {
    "assistant" -> status == "completed" || status == "failed"
    "user" -> status == "completed" && author?.self == false
    else -> false
}

fun sessionHasUnread(messages: List<ConversationMessage>, lastReadSeq: Int) = messages.any { it.unreadAfter(lastReadSeq) }

/** How many unread items after the cursor this device holds. */
fun sessionUnreadCount(messages: List<ConversationMessage>, lastReadSeq: Int) = messages.count { it.unreadAfter(lastReadSeq) }

/** The first unread item after the cursor, where the "New messages" separator goes. */
fun firstUnreadMessage(messages: List<ConversationMessage>, lastReadSeq: Int): ConversationMessage? =
    messages.filter { it.unreadAfter(lastReadSeq) }.minByOrNull { it.sequence }

/**
 * The message the "New messages" separator stands above, for a visit that began with the cursor at [lastReadSeq]: the
 * first unread item this device holds. It follows the messages, so a page that was kept while it was off screen shows
 * the separator as soon as that item is loaded. Null while the first unread item may be on an older page ([hasOlder]
 * true); a reply with nothing to show ([ConversationMessage.isEmptyReply]) takes no separator.
 */
fun unreadSeparator(messages: List<ConversationMessage>, lastReadSeq: Int, hasOlder: Boolean): String? =
    if (hasOlder && firstUnreadMayBeOlder(messages, lastReadSeq)) null
    else firstUnreadMessage(messages.filterNot { it.isEmptyReply }, lastReadSeq)?.id

/** How many older pages a session loads to reach its first unread item (contracts/read-state.md, Opening a session). */
const val UNREAD_OLDER_PAGES = 3

/** How a newly created page of a session opens when the session has something unread. */
sealed interface UnreadOpening {
    /** The server's history is not read yet: ask again when it is. */
    data object Wait : UnreadOpening
    /** The first unread item may be on an older page: load one more, then ask again. */
    data object LoadOlder : UnreadOpening
    /** Open at the "New messages" separator, above this message. */
    data class Separator(val messageId: String) : UnreadOpening
    /** Open at the bottom, without a separator. */
    data object Bottom : UnreadOpening
}

/**
 * Where a newly created page opens for the cursor its visit began with ([lastReadSeq]): it moves once to
 * [unreadSeparator]. A page that was kept while it was off screen keeps its viewport and only shows that separator, so
 * it never asks. [olderLoads] counts the older pages this visit already loaded; [canLoadOlder] is false for a page that
 * cannot page; [historyChecked] is [ConversationState.historyChecked]. With the start of history on this device
 * ([hasOlder] false) nothing is older.
 */
fun unreadOpening(messages: List<ConversationMessage>, lastReadSeq: Int, hasOlder: Boolean, olderLoads: Int,
    canLoadOlder: Boolean = true, historyChecked: Boolean = true): UnreadOpening {
    if (!historyChecked) return UnreadOpening.Wait
    if (canLoadOlder && olderLoads < UNREAD_OLDER_PAGES && hasOlder && firstUnreadMayBeOlder(messages, lastReadSeq)) return UnreadOpening.LoadOlder
    return unreadSeparator(messages, lastReadSeq, hasOlder)?.let { UnreadOpening.Separator(it) } ?: UnreadOpening.Bottom
}

/**
 * What a session keeps for one visit: the cursor it had when it came on screen, when something was unread then
 * ([unreadFrom], null for nothing unread), and the [round] of the read state that cursor is from. A round is one return
 * of the app to the foreground that a server read has answered.
 */
data class SessionVisit(val unreadFrom: Int?, val round: Int = 0)
fun sessionVisit(reads: SessionReads, sessionId: String, round: Int = 0): SessionVisit =
    SessionVisit(reads.entry(sessionId)?.takeIf { it.unread }?.lastReadSeq, round)

/**
 * The visit of a session on screen, as this device's read state changes. A visit begins when the session comes on
 * screen (the receiver is null) and keeps its cursor while the session stays there, whatever is read meanwhile. One
 * thing gives it a new cursor: the app came back to the foreground, and the first server read after that ([round] moved
 * on) shows the session unread. What arrived while the app was away then stands under the separator. A session with
 * nothing unread on that read keeps the separator it had.
 */
fun SessionVisit?.following(reads: SessionReads, sessionId: String, round: Int): SessionVisit {
    val now = sessionVisit(reads, sessionId, round)
    return when {
        this == null -> now
        round == this.round -> this
        now.unreadFrom != null -> now
        else -> copy(round = round)
    }
}

/**
 * Sends a session's cursor about a second after the last higher position was seen (contracts/read-state.md, Reading a
 * session). [known] is the cursor this device knows for a session, null when it knows none; a position at or before
 * it is never written, so nothing goes backward. The highest position stays held while the session is on screen:
 * [write] gets it once per quiet second, and a write that failed is sent again without a new row on screen, once after
 * the same delay ([failed]) and then when the sync stream opens ([streamOpened]). Not thread-safe: use it from the one
 * thread [scope] dispatches on.
 */
class ReadCursorDebounce(private val scope: CoroutineScope, private val delayMillis: Long = 1_000,
    private val known: (String) -> Int?, private val write: (sessionId: String, seq: Int) -> Unit) {
    private class Shown(val sessionId: String, val seq: Int, var repeated: Boolean = false)
    private val shown = mutableMapOf<String, Shown>()
    private val timers = mutableMapOf<String, Job>()
    /** [seq] is the highest finished item of [sessionId] that has been on screen while the app is active; 0 for none. */
    fun seen(sessionId: String, seq: Int) {
        val key = sessionKey(sessionId)
        val higher = seq > (shown[key]?.seq ?: -1)
        if (higher) shown[key] = Shown(sessionId, seq)
        wait(key, restart = higher)
    }
    /**
     * A write for [sessionId] failed and its position went back ([afterFailedWrite]). While the session is still on
     * screen the position is sent once more after the delay; a second failure waits for [streamOpened] or [seen].
     */
    fun failed(sessionId: String) {
        val key = sessionKey(sessionId)
        val held = shown[key] ?: return
        if (held.repeated || key in timers || !held.due) return
        held.repeated = true
        wait(key, restart = false)
    }
    /** The sync stream opened: every position on screen that the server does not have yet is sent after the delay. */
    fun streamOpened() {
        for ((key, held) in shown) { held.repeated = false; wait(key, restart = false) }
    }
    /** The session left the screen or the app is no longer active: its position is no longer held or sent. */
    fun stop(sessionId: String) { sessionKey(sessionId).let { key -> timers.remove(key)?.cancel(); shown -= key } }
    fun stopAll() { timers.values.forEach { it.cancel() }; timers.clear(); shown.clear() }
    private val Shown.due get() = seq > (known(sessionId) ?: -1)
    private fun wait(key: String, restart: Boolean) {
        if (shown[key]?.due != true || (!restart && key in timers)) return
        timers.remove(key)?.cancel()
        timers[key] = scope.launch {
            delay(delayMillis)
            timers -= key
            val held = shown[key] ?: return@launch
            if (held.due) write(held.sessionId, held.seq)
        }
    }
}

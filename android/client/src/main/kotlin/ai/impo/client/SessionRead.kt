package ai.impo.client

import kotlinx.serialization.Serializable

/**
 * One session the person follows that is unread (contracts/read-state.md, `SessionRead`): Main Chat, a Group's Main
 * Chat, a Conversation or a gadget's conversation. [sessionId] is the conversation's id, [ownerId] the space that lists
 * it, [taskId] its Conversation (null for a Main Chat), [lastReadSeq] the person's cursor and [unreadCount] how many
 * unread items it holds, whoever they are addressed to (1…100). [place] names the entry that leads to its row
 * ([resolvedPlace]). A session the answer does not list has nothing unread.
 */
@Serializable data class SessionUnread(val sessionId: String, val ownerId: String? = null, val taskId: String? = null,
    val lastReadSeq: Int = 0, val unread: Boolean = true, val unreadCount: Int = 0, val place: String? = null, val newestUnreadSeq: Int? = null) {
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
    val sent: Map<String, Int> = emptyMap(), val read: Boolean = false, val mainChats: List<SyncSpace>? = null) {
    val hasCounts: Boolean get() = read || mainChats != null
    private val projected by lazy(LazyThreadSafetyMode.PUBLICATION) { projectMainChats() }

    fun mainChat(ownerId: String?): SyncSpace? =
        mainChats?.firstOrNull { if (ownerId == null) it.personal else it.ownerId.equals(ownerId, ignoreCase = true) }

    fun taskSession(taskId: String, ownerId: String?): String? {
        val owner = ownerId ?: mainChat(null)?.ownerId
        return unread.values.firstOrNull { it.taskId.equals(taskId, ignoreCase = true) && it.ownerId.equals(owner, ignoreCase = true) }?.sessionId
    }

    internal fun visibleSpaces(spaces: List<SpaceUnread>): List<SpaceUnread> {
        val inventory = mainChats ?: return spaces
        val listed = spaces.associateBy { it.ownerId.lowercase() }
        return inventory.map { listed[it.ownerId.lowercase()] ?: SpaceUnread(it.ownerId) }
    }

    private fun projectMainChats(): Map<String, SessionUnread> {
        val inventory = mainChats ?: return unread
        val rows = unread.filterValues { it.resolvedPlace != SessionPlace.MainChat }.toMutableMap()
        for (space in inventory) {
            val id = space.conversationId ?: continue
            val key = sessionKey(id)
            val listed = unread[key]?.takeIf { it.ownerId == null || it.ownerId.equals(space.ownerId, ignoreCase = true) }
            val position = maxOf(space.lastReadSequence, cursor(id) ?: 0)
            val newest = space.newestUnreadSequence
            val source = if (listed != null && (newest == null || (listed.newestUnreadSeq ?: 0) > newest)) listed
                else SessionUnread(id, space.ownerId, lastReadSeq = space.lastReadSequence, unreadCount = space.unreadCount,
                    place = "mainChat", newestUnreadSeq = newest)
            if (source.count == 0 || (source.newestUnreadSeq == null && position > source.lastReadSeq)) continue
            source.afterRead(position)?.let { rows[key] = it.copy(ownerId = space.ownerId) }
        }
        return rows
    }

    fun withMainChats(spaces: List<SyncSpace>?): SessionReads {
        if (spaces == mainChats) return this
        if (spaces == null) return copy(mainChats = null)
        val byOwner = spaces.associateBy { it.ownerId.lowercase() }
        val retired = mainChats.orEmpty().mapNotNull { previous ->
            val current = byOwner[previous.ownerId.lowercase()]
            previous.conversationId?.takeUnless {
                current != null && current.membershipId == previous.membershipId && current.conversationId.equals(it, ignoreCase = true)
            }?.let(::sessionKey)
        }.toSet()
        val positions = (server - retired).toMutableMap()
        val waiting = (sent - retired).toMutableMap()
        for (space in spaces) {
            val key = space.conversationId?.let(::sessionKey) ?: continue
            positions[key] = maxOf(positions[key] ?: 0, space.lastReadSequence)
            val pending = waiting[key]
            if (pending != null && space.lastReadSequence > 0 && pending <= space.lastReadSequence) waiting.remove(key)
        }
        return copy(unread = unread - retired, server = positions, sent = waiting, mainChats = spaces)
    }
    /** The cursor this device knows for [sessionId]; null when no answer has shown one and nothing was sent. */
    fun cursor(sessionId: String): Int? = sessionKey(sessionId).let { key -> listOfNotNull(server[key], sent[key]).maxOrNull() }
    fun entry(sessionId: String?): SessionUnread? = sessionId?.let { projected[sessionKey(it)] }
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
    fun marks(spaces: List<SpaceUnread>, openOwnerId: String?): Marks {
        val visible = visibleSpaces(spaces)
        return sessionMarks(projected.values.filter { it.resolvedPlace == SessionPlace.MainChat }, visible.map { it.ownerId }, openOwnerId, emptyList(),
            visible.filter { it.muted }.map { it.ownerId })
    }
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
        if (wrote != null && wrote > row.lastReadSeq && row.newestUnreadSeq == null) {
            unread[key]?.let { rows[key] = it }
            continue
        }
        if (wrote != null && wrote <= row.lastReadSeq) waiting -= key
        row.afterRead(maxOf(positions.getValue(key), wrote ?: 0))?.let { rows[key] = it }
    }
    return copy(unread = rows, server = positions, sent = waiting, read = true)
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
    if (count == 0) return this
    val newest = if (mainChats == null) null else messages.filter { it.unreadAfter(known) }.maxOfOrNull { it.sequence }
    return copy(unread = unread + (key to SessionUnread(sessionId, ownerId, taskId, known, unreadCount = count, newestUnreadSeq = newest)))
}

/**
 * The server's position after a cursor write, from the write's answer or from a `readState` event: never behind one
 * already shown. A session still marked keeps its mark, from the new position, until the next server read recounts it.
 */
fun SessionReads.answered(sessionId: String, lastReadSeq: Int): SessionReads {
    val key = sessionKey(sessionId)
    val position = maxOf(server[key] ?: 0, lastReadSeq)
    val entry = unread[key]
    val rows = if (entry != null && entry.lastReadSeq < position) entry.afterRead(position)?.let { unread + (key to it) } ?: (unread - key) else unread
    return copy(unread = rows, server = server + (key to position),
        sent = if ((sent[key] ?: -1) <= position) sent - key else sent)
}

private fun SessionUnread.afterRead(position: Int): SessionUnread? {
    if (!unread || (newestUnreadSeq != null && newestUnreadSeq <= position)) return null
    return copy(lastReadSeq = position, unreadCount = pendingCount(lastReadSeq, unreadCount, newestUnreadSeq, position))
}

fun SessionReads.settled(sessionId: String, seq: Int, lastReadSeq: Int): SessionReads {
    val next = answered(sessionId, lastReadSeq)
    val key = sessionKey(sessionId)
    return if (next.sent[key] == seq) next.copy(sent = next.sent - key) else next
}

fun pendingCount(lastRead: Int, unreadCount: Int, newestUnread: Int?, pending: Int?): Int {
    if (pending == null || pending <= lastRead || newestUnread == null) return unreadCount
    return if (newestUnread <= pending) 0 else minOf(unreadCount, newestUnread - pending)
}

fun openReadTarget(messages: List<ConversationMessage>, newestUnread: Int?, known: Int?, loaded: Boolean): Int? {
    val newest = maxOf(messages.filter { it.status == "completed" || it.status == "failed" || it.status == "cancelled" }.maxOfOrNull { it.sequence } ?: 0,
        newestUnread ?: 0)
    if (newest == 0 && !loaded) return null
    return if (known == null || newest > known) newest else null
}

/**
 * A finished item the reader did not write (contracts/read-state.md, Rules): the agent's message once completed or
 * failed, or a saved message of another person or a gadget. The reader's own messages and a reply still streaming
 * never count.
 */
private fun ConversationMessage.unreadAfter(sequence: Int) = this.sequence > sequence && when (role) {
    "assistant" -> taskResult?.countsAsUnread != false && (status == "completed" || status == "failed")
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
    data class Seek(val after: Int, val gap: SyncGap?) : UnreadOpening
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
    canLoadOlder: Boolean = true, historyChecked: Boolean = true, gaps: List<SyncGap>? = null, checkedAfter: Int? = null): UnreadOpening {
    if (!historyChecked) return UnreadOpening.Wait
    if (gaps != null) {
        val first = firstUnreadMessage(messages.filterNot { it.isEmptyReply }, lastReadSeq)
        val until = first?.sequence ?: Int.MAX_VALUE
        val gap = gaps.firstOrNull { it.beforeSequence - 1 > lastReadSeq && it.afterSequence < until - 1 }
        if (checkedAfter != lastReadSeq && hasOlder && firstUnreadMayBeOlder(messages, lastReadSeq) &&
            (gap == null || gap.afterSequence > lastReadSeq)) return UnreadOpening.Seek(lastReadSeq, null)
        if (gap != null) return UnreadOpening.Seek(maxOf(lastReadSeq, gap.afterSequence), gap)
        return first?.let { UnreadOpening.Separator(it.id) } ?: UnreadOpening.Bottom
    }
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

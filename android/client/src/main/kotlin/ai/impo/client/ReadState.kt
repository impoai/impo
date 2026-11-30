package ai.impo.client

import kotlinx.serialization.Serializable
import java.time.Instant

/**
 * How far the person has read (contracts/read-state.md). [mainChat] and [today] are the open space's; [spaces] is every
 * space the person can open, [sessions] every session they follow that is unread, in every space, and [appBadge] the
 * app icon badge: the unread chat items of every session they follow (App badge). Today never counts in it.
 */
@Serializable data class ReadState(val mainChat: MainChatReadState = MainChatReadState(), val today: TodayReadState = TodayReadState(),
    val spaces: List<SpaceUnread> = emptyList(), val appBadge: Int? = null, val sessions: List<SessionUnread> = emptyList())
/** The open space's Main Chat session: its id, the reader's cursor in it and whether it is unread. */
@Serializable data class MainChatReadState(val conversationId: String? = null, val lastReadSequence: Int = 0, val hasUnread: Boolean = false)
/** The open space's Today position and whether a post after it is new (contracts/read-state.md, Today: never a count). */
@Serializable data class TodayReadState(val lastReadAt: String? = null, val lastReadBriefId: String? = null, val hasUnread: Boolean = false)
/**
 * One space the person can open, from their own positions there: Personal first, then each Family (contracts/read-state.md,
 * Spaces). [chatUnread] is the unread chat items of the sessions listed under it; [todayNew] whether its Today has a new post.
 */
@Serializable data class SpaceUnread(val ownerId: String, val chatUnread: Int = 0, val todayNew: Boolean = false) {
    /** What its row in the switch's menu ends with: the chat count, else a dot for new Today posts. */
    val mark: UnreadMark get() = spaceMark(chatUnread, todayNew)
}
/** A Today write's answer: the position after it, and the app badge (which a Today read never changes). */
@Serializable data class TodayReadAnswer(val today: TodayReadState, val appBadge: Int? = null)
/** A cursor write's answer: the stored cursor after it, and the app badge counted after the write. */
@Serializable data class SessionReadAnswer(val sessionId: String, val lastReadSeq: Int, val appBadge: Int? = null)

private val finished = setOf("completed", "failed", "cancelled")

/** Whether older pages may still hold the first unread message: nothing between the position and the oldest shown is known. */
fun firstUnreadMayBeOlder(messages: List<ConversationMessage>, lastReadSequence: Int): Boolean {
    val oldest = messages.minOfOrNull { it.sequence } ?: return false
    return oldest > lastReadSequence + 1
}

/** The highest finished sequence among the messages that have been on screen. */
fun highestReadSequence(messages: List<ConversationMessage>, seenIds: Set<String>): Int? =
    messages.filter { it.id in seenIds && it.status in finished }.maxOfOrNull { it.sequence }

/** Feed order: `scheduledAt`, then `id`. */
private fun after(at: String, id: String, positionAt: String?, positionId: String?): Boolean {
    if (positionAt == null || positionId == null) return true
    val left = runCatching { Instant.parse(at) }.getOrNull() ?: return false
    val right = runCatching { Instant.parse(positionAt) }.getOrNull() ?: return true
    return left > right || (left == right && id.lowercase() > positionId.lowercase())
}

/** Without a stored position, only posts of these last days count. */
private const val UNPOSITIONED_DAYS = 7L

/** A completed post with cards after the read position, on any day: it shows the "New" mark for this visit. */
fun briefIsNew(brief: Brief, position: TodayReadState, now: Instant = Instant.now()): Boolean {
    if (brief.status != "completed" || brief.content?.cards.isNullOrEmpty()) return false
    if (position.lastReadAt == null || position.lastReadBriefId == null) {
        val at = runCatching { Instant.parse(brief.scheduledAt) }.getOrNull() ?: return false
        return at > now.minus(java.time.Duration.ofDays(UNPOSITIONED_DAYS))
    }
    return after(brief.scheduledAt, brief.id, position.lastReadAt, position.lastReadBriefId)
}

/** The post Today marks read: the first completed one of the list, which is the newest. */
fun newestReadableBrief(briefs: List<Brief>): Brief? = briefs.firstOrNull { it.status == "completed" }

/**
 * Today read up to [brief]; [briefs] is the whole list on screen. A read that does not move the
 * position changes nothing: the list may hold only part of the posts the server checks.
 */
fun TodayReadState.reading(brief: Brief, briefs: List<Brief>): TodayReadState {
    if (!after(brief.scheduledAt, brief.id, lastReadAt, lastReadBriefId)) return this
    val next = TodayReadState(brief.scheduledAt, brief.id)
    return next.copy(hasUnread = briefs.any { briefIsNew(it, next) })
}

/** Whether this position is at or after [brief]. */
fun TodayReadState.reaches(brief: Brief): Boolean =
    lastReadAt != null && lastReadBriefId != null && !after(brief.scheduledAt, brief.id, lastReadAt, lastReadBriefId)

/**
 * A Today write for [brief] failed: give back the position it had [before], so the next visit sends
 * it again. Nothing changes when a later read moved on, or when a server read ([server]) already
 * shows the position: the write committed and only its answer was lost.
 */
fun TodayReadState.afterFailedWrite(brief: Brief, before: TodayReadState, server: TodayReadState?): TodayReadState =
    if (lastReadBriefId != brief.id || server?.reaches(brief) == true) this else before

/**
 * Today positions only move forward on this device: a read whose position is before the one this
 * device already knows (it was answered before this device's own write landed) keeps the known
 * state; otherwise the read replaces it (contracts/read-state.md, Refresh).
 */
fun TodayReadState.forward(read: TodayReadState): TodayReadState {
    val knownAt = lastReadAt; val knownId = lastReadBriefId
    val readIsBehind = knownAt != null && knownId != null && after(knownAt, knownId, read.lastReadAt, read.lastReadBriefId)
    return if (readIsBehind) this else read
}

/**
 * Applies a server read without moving the Today position back: a mark-read this device sent may still be in flight.
 * The answer's [ReadState.spaces], sessions and badge replace the known ones; session cursors keep their own forward
 * rule ([SessionReads.merged]). [openOwnerId] is the open space, null in Personal.
 */
fun ReadState.merged(server: ReadState, openOwnerId: String?): ReadState = server.withOpen(openOwnerId, server.mainChat, today.forward(server.today))

/** The open space's entry in a space list: the open Family's ([openOwnerId]), or in Personal (null) the first, which is Personal. */
fun List<SpaceUnread>.openIndex(openOwnerId: String?): Int =
    if (openOwnerId == null) (if (isEmpty()) -1 else 0) else indexOfFirst { it.ownerId.equals(openOwnerId, ignoreCase = true) }

/**
 * The open space ([openOwnerId], null in Personal) is now at [mainChat] and [today]. Its entry's [SpaceUnread.todayNew]
 * follows Today, and the app badge is [badge] when an answer gave it, else the known one: Today never moves the badge
 * (contracts/read-state.md, App badge).
 */
fun ReadState.withOpen(openOwnerId: String?, mainChat: MainChatReadState = this.mainChat, today: TodayReadState = this.today, badge: Int? = null): ReadState {
    val index = spaces.openIndex(openOwnerId)
    val nextSpaces = if (index < 0 || today == this.today) spaces else spaces.toMutableList().apply { this[index] = this[index].copy(todayNew = today.hasUnread) }
    return ReadState(mainChat, today, nextSpaces, badge ?: appBadge, sessions)
}

/**
 * The open space's Main Chat as this device knows its session ([reads]): the cursor and whether it is unread, which
 * may be ahead of the last server read. The counts are not stored here: they follow from the sessions ([SessionReads.marks]).
 */
fun ReadState.withSessions(reads: SessionReads): ReadState {
    val id = mainChat.conversationId ?: return this
    val known = mainChat.copy(lastReadSequence = reads.cursor(id) ?: mainChat.lastReadSequence, hasUnread = reads.entry(id) != null)
    return if (known == mainChat) this else copy(mainChat = known)
}

/**
 * The spaces of the switch's menu, each with its count from [reads] once this device holds sessions from a read
 * ([SessionReads.read]); until then the answer's `chatUnread`. Their `todayNew` is always the server's
 * (contracts/read-state.md, Marks and Spaces).
 */
fun ReadState.menuSpaces(reads: SessionReads, openOwnerId: String?): List<SpaceUnread> {
    if (!reads.read) return spaces
    val marks = reads.marks(spaces, openOwnerId)
    return spaces.map { space -> marks.space(space.ownerId).let { if (it == space.chatUnread) space else space.copy(chatUnread = it) } }
}

/**
 * The app icon badge (contracts/read-state.md, App badge): Marks `total` once this device holds sessions from a read,
 * so it always equals the marks on screen; before that the last `appBadge` a server answer gave, null until one did.
 */
fun ReadState.badge(reads: SessionReads, openOwnerId: String?): Int? = if (reads.read) reads.marks(spaces, openOwnerId).total else appBadge

/**
 * What a switch to another space of the same account keeps: the spaces, the sessions and the badge, which are the
 * person's in every space, until the new space's read answers and replaces them (contracts/read-state.md, Spaces).
 * The Main Chat and Today positions are the old space's, so they go.
 */
fun ReadState.acrossSwitch(): ReadState = ReadState(spaces = spaces, sessions = sessions, appBadge = appBadge)

/**
 * A Today write's answer, in the open space ([openOwnerId]): the position only moves forward, and the badge is the
 * answer's.
 */
fun ReadState.answering(answer: TodayReadAnswer, openOwnerId: String?): ReadState =
    withOpen(openOwnerId, today = today.forward(answer.today), badge = answer.appBadge)

/**
 * What an entry shows (contracts/read-state.md, Unread marks): nothing, a [Count] of unread chat items (`99+` above 99),
 * or a [Dot] for new Today posts. A count is always chat and a dot always Today.
 */
sealed interface UnreadMark {
    data object None : UnreadMark
    data object Dot : UnreadMark
    data class Count(val count: Int) : UnreadMark { val text get() = if (count > 99) "99+" else count.toString() }
}

/** A chat entry's count: [count] unread items, nothing at 0. */
fun chatMark(count: Int): UnreadMark = if (count > 0) UnreadMark.Count(count) else UnreadMark.None
/** The Today entry's dot while a post is new; never a number. */
fun todayMark(hasNew: Boolean): UnreadMark = if (hasNew) UnreadMark.Dot else UnreadMark.None
/** A space row of the switch's menu: its chat count, else a dot for new Today posts (contracts/read-state.md, Spaces). */
fun spaceMark(chatUnread: Int, todayNew: Boolean): UnreadMark = if (chatUnread > 0) UnreadMark.Count(chatUnread) else todayMark(todayNew)

/**
 * The open space's own entry in [ReadState.spaces]: until its read answers ([loaded] false) after a switch, the marks
 * come from the last answer's spaces and sessions, never blank (contracts/read-state.md, Spaces, Switching).
 */
private fun ReadState.openSpace(openOwnerId: String?): SpaceUnread? = spaces.getOrNull(spaces.openIndex(openOwnerId))

/**
 * The Main Chat entry's count: Marks `mainChat`, the open space's Main Chat session. After a switch, until the new
 * space's read answers, that is the Main Chat session the last answer listed under the new space
 * (contracts/read-state.md, Switching). [reads] holds the sessions; [openOwnerId] is the open space, null in Personal.
 */
fun ReadState.mainChatMark(reads: SessionReads, openOwnerId: String?): UnreadMark = chatMark(reads.marks(spaces, openOwnerId).mainChat)

/** The Today entry's dot: the open Today's, or before its read answers after a switch, the new space's `todayNew`. */
fun ReadState.todayEntryMark(loaded: Boolean, openOwnerId: String?): UnreadMark =
    todayMark(if (loaded) today.hasUnread else openSpace(openOwnerId)?.todayNew == true)

/** The entry's spoken name: "Main Chat, 3 unread messages", "Moments, new posts" or the title alone. */
fun unreadDescription(title: String, mark: UnreadMark): String = when (mark) {
    is UnreadMark.Count -> "$title, ${countLabel(mark.count)}"
    UnreadMark.Dot -> "$title, new posts"
    UnreadMark.None -> title
}

private fun countLabel(count: Int) = if (count == 1) "1 unread message" else "$count unread messages"

/** What a session's row adds to its spoken name (contracts/read-state.md, Session list): "{n} unread messages", or nothing. */
fun sessionUnreadLabel(mark: UnreadMark): String? = (mark as? UnreadMark.Count)?.let { countLabel(it.count) }

/** The last `appBadge` a server answer gave; null until one did. The app shows [badge], which follows the sessions. */
val ReadState.badgeCount: Int? get() = appBadge

/** What a space row of the switch's menu adds to its spoken name: "{n} unread messages", "New posts in Moments", or nothing. */
fun spaceUnreadLabel(mark: UnreadMark): String? = when (mark) {
    is UnreadMark.Count -> countLabel(mark.count)
    UnreadMark.Dot -> "New posts in ${FeatureNames.moments}"
    UnreadMark.None -> null
}

/**
 * One `GET /read-state` at a time (contracts/read-state.md, Refresh): a refresh while one is in flight joins it and
 * runs once more after its answer, however many asked meanwhile. Each account or space takes a new instance.
 */
class OneReadAtATime {
    private var running: Long? = null
    private var again = false
    private var next = 0L
    /** A read starts now under the returned ticket; null when one is in flight, which then runs once more. */
    @Synchronized fun start(): Long? {
        if (running != null) { again = true; return null }
        return (++next).also { running = it }
    }
    /** The read under [ticket] ended: true when the caller should start one more now. */
    @Synchronized fun end(ticket: Long): Boolean {
        if (running != ticket) return false
        running = null
        return again.also { again = false }
    }
}

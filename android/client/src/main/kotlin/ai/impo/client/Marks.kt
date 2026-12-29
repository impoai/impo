package ai.impo.client

/** Which entry leads to a session's row (contracts/read-state.md, `SessionRead.place`). */
enum class SessionPlace { MainChat, Gadget, Conversation }

/**
 * Where the session's row is: its [SessionUnread.place], or without one (a server before the field, or a value this
 * app does not know) the Main Chat when it has no task, else a Conversation.
 */
val SessionUnread.resolvedPlace: SessionPlace get() = when (place) {
    "mainChat" -> SessionPlace.MainChat
    "gadget" -> SessionPlace.Gadget
    "conversation" -> SessionPlace.Conversation
    else -> if (taskId == null) SessionPlace.MainChat else SessionPlace.Conversation
}

/**
 * Every unread count the app shows (contracts/read-state.md, Marks). Each session counts in exactly one of [mainChat],
 * [gadgets], [conversations] and [otherSpaces]; [spaces] holds each space's menu count by its owner id, [sessions] each
 * row's count by [sessionKey]. The marks on the first screen, the Main Chat entry and the sidebar button, add up to
 * [total], which is the app badge. [otherSpacesNew] is true while a space other than the open one has new Today posts:
 * a dot, never part of a count.
 */
data class Marks(val mainChat: Int = 0, val gadgets: Int = 0, val conversations: Int = 0, val otherSpaces: Int = 0,
    val spaces: Map<String, Int> = emptyMap(), val sessions: Map<String, Int> = emptyMap(), val otherSpacesNew: Boolean = false,
    val mutedOpen: Int = 0) {
    /** The sidebar button's count: everything the sidebar leads to besides Main Chat. */
    val sidebar: Int get() = gadgets + conversations + otherSpaces
    /** The app badge. */
    val total: Int get() = mainChat + sidebar - mutedOpen
    /** A space's menu count; owner ids compare without case. */
    fun space(ownerId: String?): Int = ownerId?.let { id -> spaces.entries.firstOrNull { it.key.equals(id, ignoreCase = true) }?.value } ?: 0
    /** A row's count. */
    fun session(sessionId: String?): Int = sessionId?.let { sessions[sessionKey(it)] } ?: 0
}

/**
 * The one function behind every count (contracts/read-state.md, Marks): [sessions] as this device holds them, [spaces]
 * the owner ids of the spaces the person can open (Personal first), [openOwnerId] the open space, null for Personal,
 * [todayNew] the owner ids of the spaces whose Today has a new post. Owner ids compare without case. A session without
 * an owner id is one this device noticed in the open space. A session of a space that is not in [spaces] counts
 * nowhere, not in the badge either.
 */
fun sessionMarks(sessions: Collection<SessionUnread>, spaces: List<String>, openOwnerId: String?, todayNew: Collection<String> = emptyList(),
    muted: Collection<String> = emptyList()): Marks {
    fun inSpaces(id: String?) = id?.let { owner -> spaces.firstOrNull { it.equals(owner, ignoreCase = true) } }
    val open = if (openOwnerId == null) spaces.firstOrNull() else inSpaces(openOwnerId)
    val silent = muted.mapNotNullTo(mutableSetOf()) { inSpaces(it) }
    val bySpace = LinkedHashMap<String, Int>().apply { spaces.forEach { put(it, 0) } }
    val rows = LinkedHashMap<String, Int>()
    var mainChat = 0; var gadgets = 0; var conversations = 0; var other = 0; var mutedOpen = 0
    for (session in sessions) {
        val count = session.count
        if (count == 0) continue
        val owner = inSpaces(session.ownerId ?: open) ?: continue
        bySpace[owner] = bySpace.getValue(owner) + count
        rows[sessionKey(session.sessionId)] = (rows[sessionKey(session.sessionId)] ?: 0) + count
        if (owner != open) { if (owner !in silent) other += count; continue }
        if (owner in silent) mutedOpen += count
        when (session.resolvedPlace) {
            SessionPlace.MainChat -> mainChat += count
            SessionPlace.Gadget -> gadgets += count
            SessionPlace.Conversation -> conversations += count
        }
    }
    val otherNew = todayNew.any { id -> inSpaces(id)?.let { it != open && it !in silent } == true }
    return Marks(mainChat, gadgets, conversations, other, bySpace, rows, otherNew, mutedOpen)
}

/**
 * The sidebar button's mark (contracts/read-state.md, Paths): its count [Marks.sidebar] when above 0, else a dot while
 * another space has new posts or [more] shows a dot.
 */
fun sidebarButtonMark(marks: Marks, more: UnreadMark): UnreadMark = when {
    marks.sidebar > 0 -> UnreadMark.Count(marks.sidebar)
    marks.otherSpacesNew || more != UnreadMark.None -> UnreadMark.Dot
    else -> UnreadMark.None
}

/** "Other spaces" beside the switch: the [Marks.otherSpaces] count when above 0, else a dot while another space has new posts. */
fun otherSpacesMark(marks: Marks): UnreadMark = if (marks.otherSpaces > 0) UnreadMark.Count(marks.otherSpaces) else todayMark(marks.otherSpacesNew)

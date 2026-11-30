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
 * [total], which is the app badge.
 */
data class Marks(val mainChat: Int = 0, val gadgets: Int = 0, val conversations: Int = 0, val otherSpaces: Int = 0,
    val spaces: Map<String, Int> = emptyMap(), val sessions: Map<String, Int> = emptyMap()) {
    /** The sidebar button's count: everything the sidebar leads to besides Main Chat. */
    val sidebar: Int get() = gadgets + conversations + otherSpaces
    /** The app badge. */
    val total: Int get() = mainChat + sidebar
    /** A space's menu count; owner ids compare without case. */
    fun space(ownerId: String?): Int = ownerId?.let { id -> spaces.entries.firstOrNull { it.key.equals(id, ignoreCase = true) }?.value } ?: 0
    /** A row's count. */
    fun session(sessionId: String?): Int = sessionId?.let { sessions[sessionKey(it)] } ?: 0
}

/**
 * The one function behind every count (contracts/read-state.md, Marks): [sessions] as this device holds them, [spaces]
 * the owner ids of the spaces the person can open (Personal first), [openOwnerId] the open space, null for Personal.
 * Owner ids compare without case. A session without an owner id is one this device noticed in the open space. A
 * session of a space that is not in [spaces] counts nowhere, not in the badge either.
 */
fun sessionMarks(sessions: Collection<SessionUnread>, spaces: List<String>, openOwnerId: String?): Marks {
    fun inSpaces(id: String?) = id?.let { owner -> spaces.firstOrNull { it.equals(owner, ignoreCase = true) } }
    val open = if (openOwnerId == null) spaces.firstOrNull() else inSpaces(openOwnerId)
    val bySpace = LinkedHashMap<String, Int>().apply { spaces.forEach { put(it, 0) } }
    val rows = LinkedHashMap<String, Int>()
    var mainChat = 0; var gadgets = 0; var conversations = 0; var other = 0
    for (session in sessions) {
        val count = session.count
        if (count == 0) continue
        val owner = inSpaces(session.ownerId ?: open) ?: continue
        bySpace[owner] = bySpace.getValue(owner) + count
        rows[sessionKey(session.sessionId)] = (rows[sessionKey(session.sessionId)] ?: 0) + count
        if (owner != open) { other += count; continue }
        when (session.resolvedPlace) {
            SessionPlace.MainChat -> mainChat += count
            SessionPlace.Gadget -> gadgets += count
            SessionPlace.Conversation -> conversations += count
        }
    }
    return Marks(mainChat, gadgets, conversations, other, bySpace, rows)
}

/** The sidebar button's spoken name: "Open sidebar, 3 unread messages", or the label alone. */
fun sidebarButtonDescription(label: String, marks: Marks): String = unreadDescription(label, chatMark(marks.sidebar))

/** What "Other spaces" in the sidebar's header says to TalkBack: "{n} unread messages in other spaces". */
fun otherSpacesDescription(count: Int): String = if (count == 1) "1 unread message in other spaces" else "$count unread messages in other spaces"

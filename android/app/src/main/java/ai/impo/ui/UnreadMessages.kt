package ai.impo.ui

/** Counts appended messages while reading earlier content; older pages and streaming updates do not add messages. */
internal class UnreadMessages {
    private var initialized = false
    private var newestSequence = 0
    private var known = emptySet<String>()
    private val unseen = mutableSetOf<String>()
    fun update(messages: List<Pair<String, Int>>, following: Boolean, visible: Set<String>,
               agentReplies: Set<String> = messages.map { it.first }.toSet()): Int {
        val ids = messages.map { it.first }.toSet()
        if (initialized && !following) {
            messages.filter { it.first in agentReplies && it.first !in known && it.second > newestSequence }.forEach { unseen += it.first }
        }
        if (following) unseen.clear() else unseen.removeAll(visible)
        unseen.retainAll(ids)
        unseen.retainAll(agentReplies)
        newestSequence = maxOf(newestSequence, messages.maxOfOrNull { it.second } ?: 0)
        known = ids
        initialized = true
        return unseen.size
    }
}

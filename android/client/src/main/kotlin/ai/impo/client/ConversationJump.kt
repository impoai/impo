package ai.impo.client

/**
 * A change of a conversation list that a reader sees as a jump. It names rows, distances and
 * the update that drew them; it never holds a row's content.
 */
data class ConversationJump(
    val kind: Kind,
    /** The row that moved most, or the first row that came back. */
    val row: String,
    /** How many rows moved or came back in the same pass. */
    val rows: Int,
    /** [Kind.MovedDown]: dp. [Kind.Returned]: the seconds the row was away. */
    val amount: Double,
    /** The Timeline event that drew this pass, or the list's own reason. */
    val cause: String,
) {
    enum class Kind(val value: String) {
        /** A visible row moved down on screen while the list followed the latest row. */
        MovedDown("movedDown"),
        /** A row left the list and came back within two seconds. */
        Returned("returned"),
    }
}

/** Compares what a list drew in one pass with the pass before it. */
class ConversationJumpDetector {
    private var ids: Set<String> = emptySet()
    /**
     * Each visible row's bottom edge, measured up from the bottom of the viewport. While the list
     * follows, the bottom of the viewport is the edge that stays: a keyboard or a taller composer
     * moves it and every row together, and a row that only changes its own height keeps its edge.
     */
    private var edges: Map<String, Double> = emptyMap()
    private val left = HashMap<String, Double>()
    private var following = false

    /** [visible] pairs a row's key with its bottom edge above the viewport's bottom; [now] is in seconds. */
    fun pass(ids: List<String>, visible: List<Pair<String, Double>>, following: Boolean, now: Double, cause: String): List<ConversationJump> {
        val jumps = ArrayList<ConversationJump>()
        val present = ids.toSet()
        left.values.removeAll { now - it > WINDOW }
        val back = ids.filter { it in left }
        back.firstOrNull()?.let { first -> jumps += ConversationJump(ConversationJump.Kind.Returned, first, back.size, now - left.getValue(first), cause) }
        for (id in back) left.remove(id)
        for (id in this.ids) if (id !in present) left[id] = now
        this.ids = present
        if (following && this.following) {
            var most: Pair<String, Double>? = null
            var count = 0
            for ((id, aboveBottom) in visible) {
                val distance = (edges[id] ?: continue) - aboveBottom
                if (distance <= TOLERANCE) continue
                count++
                if (most == null || distance > most.second) most = id to distance
            }
            most?.let { jumps += ConversationJump(ConversationJump.Kind.MovedDown, it.first, count, it.second, cause) }
        }
        this.following = following
        val next = HashMap<String, Double>()
        for ((id, aboveBottom) in visible) next.putIfAbsent(id, aboveBottom)
        edges = next
        return jumps
    }

    companion object {
        /** A row that comes back later than this is a new event, not the same jump. */
        const val WINDOW = 2.0
        /** Less than this is rounding. */
        const val TOLERANCE = 1.0
    }
}

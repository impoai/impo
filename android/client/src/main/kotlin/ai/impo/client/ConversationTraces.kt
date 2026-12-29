package ai.impo.client

/** One Debug-mode trace line (contracts/internal/debug.md): the id it shows and copies, and how it reads. */
data class TraceLine(val id: String, val kind: Kind) {
    enum class Kind {
        /** The Rebyte Turn id. */
        Turn,
        /** The submission id of a run that has not reached Rebyte yet. */
        Awaiting,
        /** `Not sent to Rebyte · {submissionId}`: the run ended and Rebyte never accepted it. */
        NotSent,
        /** `Message ID · {clientId}`: an own send that has no run yet. */
        MessageId,
    }
}

/**
 * Debug mode's trace lines, placed as iOS places them: an own message that started a run shows that run's line
 * under the message, and the reply the run wrote then shows none. A reply whose run no listed message started
 * keeps its own line.
 */
class ConversationTraces(rows: List<ConversationRow>) {
    private val started = HashSet<String>()

    /** The line under each own message, by row key. */
    val own: Map<String, TraceLine>

    init {
        val replies = HashMap<String, MessageTrace>()
        val finished = HashSet<String>()
        for (row in rows) {
            val trace = row.message.trace?.takeIf { row.message.role == "assistant" } ?: continue
            if (replies[trace.submissionId] == null || !trace.turnId.isNullOrBlank()) replies[trace.submissionId] = trace
            if (row.message.status in setOf("completed", "failed", "cancelled")) finished += trace.submissionId
        }
        own = buildMap {
            for (row in rows) {
                val message = row.message
                if (message.role != "user" || message.author?.self == false) continue
                val trace = message.trace ?: row.submissionId?.let { MessageTrace(submissionId = it) }
                if (trace == null) {
                    row.outgoing?.takeIf { it.startsReply }?.let { put(row.key, TraceLine(it.delivery.clientId, TraceLine.Kind.MessageId)) }
                    continue
                }
                started += trace.submissionId
                val turn = replies[trace.submissionId]?.turnId?.takeIf { it.isNotBlank() } ?: trace.turnId?.takeIf { it.isNotBlank() }
                put(row.key, when {
                    turn != null -> TraceLine(turn, TraceLine.Kind.Turn)
                    trace.submissionId in finished -> TraceLine(trace.submissionId, TraceLine.Kind.NotSent)
                    else -> TraceLine(trace.submissionId, TraceLine.Kind.Awaiting)
                })
            }
        }
    }

    /** A reply's own line: none when the own message that started its run carries it. */
    fun reply(message: ConversationMessage): TraceLine? = message.trace?.takeIf { it.submissionId !in started }?.let { trace ->
        trace.turnId?.takeIf { it.isNotBlank() }?.let { TraceLine(it, TraceLine.Kind.Turn) } ?: TraceLine(trace.submissionId, TraceLine.Kind.NotSent)
    }
}

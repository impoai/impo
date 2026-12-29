package ai.impo.client

/** One row the list draws: a Timeline entry with the message it shows (contracts/timeline.md, Entry). */
data class ConversationRow(
    /** The entry's key. It is the list's item key from the tap to the end, so the row is never made again. */
    val key: String,
    val message: ConversationMessage,
    /** The saved input of an own send, until the server copy has everything it has. */
    val outgoing: OutgoingMessage? = null,
    /** A reply that is still being written: its footer draws the activity line. Only the newest open reply has it. */
    val open: Boolean = false,
    /** A reply with nothing to show yet: the row is the activity line alone. */
    val placeholder: Boolean = false,
    val shownAt: String? = null,
    /** The server's sequence, once a read has given it. */
    val sequence: Int? = null,
    val submissionId: String? = null,
)

fun ConversationMessage.represents(row: OutgoingMessage) = author?.self != false &&
    row.delivery.matches(OutgoingDelivery.Message(row.delivery.scope, id, role, clientMessageId))

fun localConversationMessage(row: OutgoingMessage) = ConversationMessage(row.delivery.clientId, "user", 0, row.delivery.text, "completed",
    row.createdAt, parts = row.files.map { it.part() } + listOfNotNull(row.driveFile?.part()),
    clientMessageId = row.delivery.clientId, sticker = row.sticker, addressedTo = row.addressedTo)

/** contracts/timeline.md, `send`: an outgoing row as the Timeline takes it. [copy] is the server message that shows it, when the store has one. */
fun OutgoingMessage.timelineSend(active: Collection<String>, copy: ConversationMessage? = null, placed: Boolean = false): TimelineSend<OutgoingMessage> {
    val phase = when (delivery.phase) { "accepted" -> TimelinePhase.Sent; "failed" -> TimelinePhase.Failed; else -> TimelinePhase.Sending }
    val run = delivery.receiptKey.takeIf { startsReply && phase == TimelinePhase.Sent }
    return TimelineSend(delivery.clientId, phase, wantsReply = run != null && run in active, local = this,
        serverMessageId = delivery.serverMessageId ?: copy?.id, sequence = copy?.sequence.takeIf { placed }, submissionId = run, shownAt = createdAt)
}

/**
 * The rows of the list, top to bottom: one per Timeline entry that has something to draw. [extra] is a send that
 * another model owns (the Photo Recap question): it takes the row of its message, or the last place.
 */
fun conversationRows(entries: List<TimelineEntry<OutgoingMessage>>, extra: OutgoingMessage? = null): List<ConversationRow> {
    val newest = entries.lastOrNull { it.kind == TimelineKind.Reply && it.open }?.key
    val rows = entries.mapNotNullTo(ArrayList(entries.size + 1)) { entry ->
        val server = entry.server
        val local = entry.local
        when {
            entry.kind == TimelineKind.Message -> {
                val message = server?.let { if (it.clientMessageId == null && local != null) it.copy(clientMessageId = local.delivery.clientId) else it }
                    ?: local?.let(::localConversationMessage) ?: return@mapNotNullTo null
                ConversationRow(entry.key, message, local, shownAt = entry.shownAt, sequence = entry.sequence, submissionId = entry.submissionId)
            }
            server != null && entry.shows -> ConversationRow(entry.key, server, open = entry.key == newest, shownAt = entry.shownAt, sequence = entry.sequence, submissionId = entry.submissionId)
            entry.open -> ConversationRow(entry.key, server ?: ConversationMessage(entry.key, "assistant", 0, "", "streaming", entry.shownAt),
                open = true, placeholder = true, shownAt = entry.shownAt, sequence = entry.sequence, submissionId = entry.submissionId)
            else -> null
        }
    }
    if (extra == null) return rows
    val index = rows.indexOfFirst { it.key == extra.delivery.clientId }.takeIf { it >= 0 } ?: rows.indexOfFirst { it.message.represents(extra) }
    if (index >= 0) rows[index] = rows[index].copy(outgoing = extra)
    else rows += ConversationRow(extra.delivery.clientId, localConversationMessage(extra), extra, shownAt = extra.createdAt)
    return rows
}

fun conversationFiles(message: ConversationMessage, outgoing: OutgoingMessage?): List<DeliveredFile> =
    if (outgoing == null || outgoing.files.isEmpty()) message.files
    else (outgoing.files + message.files).distinctBy { it.fileId }

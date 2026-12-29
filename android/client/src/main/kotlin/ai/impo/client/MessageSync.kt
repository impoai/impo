package ai.impo.client

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/** Sent on `GET /sync` and on the reads that take part in message sync (contracts/message-sync.md). */
const val MESSAGE_SYNC_HEADER = "Impo-Message-Sync"

/** One page of `GET /api/v1/sync` (contracts/message-sync.md, Endpoint). */
@Serializable data class MessageSyncPage(
    val version: Long,
    val nextCursor: String? = null,
    val spaces: List<SyncSpace> = emptyList(),
    val changes: List<SpaceChanges> = emptyList(),
)

/**
 * One space of the account's complete inventory: Personal (`kind` "personal", [membershipId] null) or a Group with an
 * active membership. [lastReadSequence] and [unreadCount] are the Main Chat read state, zero before a conversation.
 */
@Serializable data class SyncSpace(
    val ownerId: String,
    val kind: String,
    val name: String? = null,
    val role: String? = null,
    val membershipId: String? = null,
    val conversationId: String? = null,
    val lastReadSequence: Int = 0,
    val unreadCount: Int = 0,
    val newestUnreadSequence: Int? = null,
) {
    val personal: Boolean get() = kind == "personal"
    /** The owner sent as `Impo-Owner` for this space's reads: null for Personal. */
    val requestOwner: String? get() = if (personal) null else ownerId
}

/** Rows between [afterSequence] and [beforeSequence] (both exclusive) that this device may not have yet. */
@Serializable data class SyncGap(val afterSequence: Int, val beforeSequence: Int)

/** A message removed from PostgreSQL: the row and anything kept for it leave this device. */
@Serializable data class SyncTombstone(val id: String, val sequence: Int)

/** What changed in one space's Main Chat. [messages] are the server JSON, newest first, kept whole by the store. */
@Serializable data class SpaceChanges(
    val ownerId: String,
    val conversationId: String,
    val messages: List<JsonObject> = emptyList(),
    val activeSubmissions: List<ActiveSubmission> = emptyList(),
    val deleted: List<SyncTombstone> = emptyList(),
    val gap: SyncGap? = null,
)

/** A history page read with `Impo-Message-Sync: 1`: the same page as [ConversationPage], with each message's JSON kept whole. */
@Serializable data class SyncedHistoryPage(
    val conversationId: String,
    val messages: List<JsonObject> = emptyList(),
    val activeSubmissions: List<ActiveSubmission> = emptyList(),
    val hasMore: Boolean = false,
    val nextAfterSequence: Long = 0,
    val nextBeforeSequence: Long = 0,
)

/** The answer of `GET /conversation?authorSequences=`: each member message's current author. */
@Serializable data class MainChatAuthorsPage(val conversationId: String? = null, val messages: List<MainChatAuthor> = emptyList())
@Serializable data class MainChatAuthor(val id: String, val sequence: Int, val author: MessageAuthor)

/** The body could not be read from its provider (contracts/message-sync.md, Unavailable bodies). */
val ConversationMessage.bodyUnavailable: Boolean get() = body == "unavailable"
/** A later read may still find the body. */
val ConversationMessage.bodyRetryable: Boolean get() = bodyUnavailable && retryable == true
/** Any part other than an empty text part, including parts this client does not show (contracts/message-store.md). */
val ConversationMessage.hasPartContent: Boolean get() = parts.any { part ->
    val value = part as? JsonObject ?: return@any true
    val type = (value["type"] as? JsonPrimitive)?.contentOrNull
    type != "text" || !(value["text"] as? JsonPrimitive)?.contentOrNull.isNullOrBlank()
}

/** The message a stored or synced JSON object holds, or null when it is not a usable message. */
fun syncedMessage(raw: JsonObject): ConversationMessage? = runCatching { ProtocolJson.decodeFromJsonElement(ConversationMessage.serializer(), raw) }.getOrNull()
    ?.takeIf { it.id.isNotBlank() && it.sequence > 0 }

/**
 * The body of [saved] kept under the metadata of [incoming] (contracts/message-sync.md, Unavailable bodies): its text
 * when not empty, its sticker and spoken marker, and its parts after the incoming ones.
 */
fun mergedBody(saved: JsonObject, incoming: JsonObject): JsonObject {
    val fields = incoming.toMutableMap()
    (saved["text"] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotEmpty() }?.let { fields["text"] = JsonPrimitive(it) }
    saved["sticker"]?.let { fields["sticker"] = it }
    saved["spoken"]?.let { fields["spoken"] = it }
    val oldParts = saved["parts"] as? JsonArray
    if (oldParts != null) {
        val recent = (incoming["parts"] as? JsonArray).orEmpty()
        fields["parts"] = JsonArray(recent + oldParts.filter { it !in recent })
    }
    return JsonObject(fields)
}

/** The file ids a message refers to: each file and its preview, and its voice recording. */
fun ConversationMessage.referencedFiles(): Set<String> = (files.flatMap { listOfNotNull(it.fileId, it.preview?.fileId) } + listOfNotNull(voiceNote?.fileId)).filter { it.isNotEmpty() }.toSet()

/**
 * A space's newest message as the store holds it, in the shape of the server's `lastMessage` (contracts/message-sync.md,
 * Local store and screen reads; iOS `GroupPreview.local`). Null for a row the preview passes over: one still running,
 * without a time, or with nothing to show. [viewerId] is the reader's Personal owner id; [agent], [person] and
 * [system] name the agent, the reader and a message from no one.
 */
fun localLastMessage(message: ConversationMessage, ownerId: String, viewerId: String?, agent: String, person: String, system: String): SpaceLastMessage? {
    val date = message.createdAt ?: return null
    if (message.role == "system" || message.status !in TERMINAL_MESSAGE_STATUSES) return null
    val (kind, text) = lastMessageContent(message) ?: return null
    val author = message.author
    val sender = when {
        message.role == "assistant" -> LastMessageSender("agent", null, agent)
        author != null -> LastMessageSender("person", author.userId ?: viewerId.takeIf { author.self }, author.name)
        message.role == "user" && viewerId != null && viewerId.equals(ownerId, ignoreCase = true) -> LastMessageSender("person", viewerId, person)
        else -> LastMessageSender("system", null, system)
    }
    return SpaceLastMessage(message.id, message.sequence, sender, kind, text, message.addressedTo, date)
}

fun lastMessageContent(message: ConversationMessage): Pair<String, String>? {
    val text = lastMessageText(message.text, person = message.role == "user")
    val files = message.files
    val kind = when {
        message.call != null -> "call"
        message.shownSticker != null -> "sticker"
        (message.spoken == true || message.voiceNote != null) && (message.text.isNotEmpty() || files.isNotEmpty()) -> "voice"
        text.isNotEmpty() -> "text"
        files.isNotEmpty() -> if (files.any { VideoSendRules.isVideo(it.mediaType) }) "video" else if (files.any { it.mediaType.startsWith("image/") }) "image" else "file"
        message.hasPartContent || message.text.isNotBlank() -> "other"
        message.role == "assistant" && message.status == "failed" -> "failed"
        message.role == "assistant" && message.status == "cancelled" -> "stopped"
        else -> return null
    }
    return kind to when (kind) {
        "text", "voice" -> text
        "file" -> fileNamesText(files.map { it.name })
        else -> ""
    }
}

/**
 * Where each gap's "Load earlier messages" row goes (iOS `MainChatGapPlacement`): before the first row, in ascending
 * order, whose sequence reaches the gap's upper end. A key equal to the row count places the row after the last row.
 * A row with no sequence counts as 0.
 */
fun gapRows(gaps: List<SyncGap>, sequences: List<Int?>): Map<Int, List<SyncGap>> =
    gaps.groupBy { gap -> sequences.indexOfFirst { (it ?: 0) >= gap.beforeSequence }.takeIf { it >= 0 } ?: sequences.size }

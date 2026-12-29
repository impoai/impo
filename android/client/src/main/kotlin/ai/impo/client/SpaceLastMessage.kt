package ai.impo.client

import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.JsonTransformingSerializer
import java.time.Instant

/** Who wrote a space's newest message: "person", "agent" (named as the chat shows the agent) or "system". */
@Serializable data class LastMessageSender(val kind: String = "person", val id: String? = null, val name: String = "")

/**
 * A space's newest message. [kind] is "text", "image", "video", "voice", "sticker", "file", "call" or "other"; [text] is plain
 * (no Markdown, whitespace collapsed, at most 160 characters) and empty for any kind but "text". [seq] is its Main Chat
 * sequence, 0 while this device's own message has none yet. [createdAt] (ISO-8601) is the row's time.
 */
@Serializable data class SpaceLastMessage(
    val id: String = "",
    val seq: Int = 0,
    val sender: LastMessageSender = LastMessageSender(),
    val kind: String = "other",
    val text: String = "",
    val addressedTo: String? = null,
    val createdAt: String? = null,
)

internal const val LAST_MESSAGE_LISTED = "lastMessageListed"

/**
 * Decodes a list of contexts or spaces and sets [LAST_MESSAGE_LISTED] on each one whose answer carried `lastMessage`,
 * null included, so an answer from a server before the field stays apart from a space with no message.
 */
internal open class LastMessageListing<T>(item: KSerializer<T>) : JsonTransformingSerializer<List<T>>(ListSerializer(item)) {
    override fun transformDeserialize(element: JsonElement): JsonElement {
        if (element !is JsonArray) return element
        return JsonArray(element.map { item ->
            if (item is JsonObject && "lastMessage" in item) JsonObject(item + (LAST_MESSAGE_LISTED to JsonPrimitive(true))) else item
        })
    }
}
internal object ListedContexts : LastMessageListing<OwnerContext>(OwnerContext.serializer())
internal object ListedSpaces : LastMessageListing<SpaceUnread>(SpaceUnread.serializer())

private fun SpaceLastMessage?.listedValue(): Result<SpaceLastMessage?> =
    if (this != null && id.isEmpty()) Result.failure(IllegalArgumentException("lastMessage without id")) else Result.success(this)

/**
 * Each space's `lastMessage` as the server listed it, by [ShareSpaces.key]: the read state's ([spaces], Personal first),
 * else the context list's ([contexts], Personal by kind). A space no answer listed it for (a server before the field), or
 * whose value has no id, is absent.
 */
fun serverLastMessages(contexts: List<OwnerContext>, spaces: List<SpaceUnread>): Map<String, SpaceLastMessage?> {
    val messages = mutableMapOf<String, SpaceLastMessage?>()
    for (context in contexts) {
        if (!context.lastMessageListed) continue
        context.lastMessage.listedValue().onSuccess { messages[ShareSpaces.key(context.ownerId.takeIf { context.isFamily })] = it }
    }
    spaces.forEachIndexed { index, space ->
        if (space.lastMessageListed) space.lastMessage.listedValue().onSuccess { messages[ShareSpaces.key(space.ownerId.takeIf { index > 0 })] = it }
    }
    return messages
}

private fun instant(value: String?): Instant? = value?.let { runCatching { Instant.parse(it) }.getOrNull() }

/**
 * Whether [candidate] is newer than [previous]: never the same message (by id); by Main Chat sequence when both have
 * one, else by time. A message without a known time counts as newer.
 */
fun newerMessage(candidate: SpaceLastMessage, previous: SpaceLastMessage?): Boolean {
    previous ?: return true
    if (candidate.id == previous.id) return false
    if (candidate.seq > 0 && previous.seq > 0) return candidate.seq > previous.seq
    val at = instant(candidate.createdAt) ?: return true
    val before = instant(previous.createdAt) ?: return true
    return at > before
}

/** This device's own newest Main Chat message in a space: the newest still on its way, and the newest accepted. */
data class OwnSpaceMessages(val pending: SpaceLastMessage? = null, val accepted: SpaceLastMessage? = null)

/**
 * What this device knows of one space's newest message, kept with the spaces so a cold start shows it at once: the
 * server's [server] once an answer [listed] it, and this device's own newest message there, still on its way
 * ([pending]) or accepted and not yet reached by [server] ([accepted]).
 */
@Serializable data class SpaceMessageLook(
    val listed: Boolean = false,
    val server: SpaceLastMessage? = null,
    val pending: SpaceLastMessage? = null,
    val accepted: SpaceLastMessage? = null,
) {
    /** The server's newest answer; this device's accepted message stays only while it is newer. */
    fun withServer(message: SpaceLastMessage?): SpaceMessageLook =
        copy(listed = true, server = message, accepted = accepted?.takeIf { newerMessage(it, message) })

    /** The open space's own messages now; an accepted one is kept until a newer one or the server's replaces it. */
    fun withOwn(own: OwnSpaceMessages): SpaceMessageLook {
        val kept = accepted
        val next = own.accepted?.takeIf { kept == null || it.id == kept.id || newerMessage(it, kept) } ?: kept
        return copy(pending = own.pending, accepted = next?.takeIf { newerMessage(it, server) })
    }
}

private val quoteMarks = Regex("^[ \\t]*(?:>[ \\t]?)+", RegexOption.MULTILINE)
private val link = Regex("!?\\[([^\\]\\n]*)\\]\\([^\\n)]*\\)")
private val lineMarks = Regex("^[ \\t]*(?:#{1,6}|[-+*]|\\d+[.)])\\s+", RegexOption.MULTILINE)
private val pairedMarks = Regex("(\\*\\*|__|~~|`+)([^\\n]*?)\\1")
private val singleMarks = Regex("([*_])([^\\n]+?)\\1")
private val blank = Regex("\\s+")

/** As the server writes [SpaceLastMessage.text]: the words after a reply quote, without Markdown, collapsed, at most 160 characters. */
fun lastMessageText(text: String, person: Boolean = true): String {
    val words = if (person) replyBody(text).ifBlank { text } else text
    val plain = words.replace(quoteMarks, "").replace(link, "$1").replace(lineMarks, "").replace(pairedMarks, "$2").replace(singleMarks, "$2")
        .trim().replace(blank, " ")
    return if (plain.codePointCount(0, plain.length) <= 160) plain else plain.substring(0, plain.offsetByCodePoints(0, 160))
}

fun lastMessageLine(kind: String, text: String, kindWord: (String) -> String): String {
    val words = if (kind == "voice") VoiceNote.words(text) else text.trim()
    return when {
        kind == "text" && words.isNotEmpty() -> words
        (kind == "voice" || kind == "file") && words.isNotEmpty() -> "${kindWord(kind)} $words"
        else -> kindWord(kind)
    }
}

fun fileNamesText(names: List<String>): String {
    val joined = names.filter { it.isNotBlank() }.joinToString(", ").trim().replace(blank, " ")
    return if (joined.codePointCount(0, joined.length) <= 160) joined else joined.substring(0, joined.offsetByCodePoints(0, 160))
}

private fun ownMessage(row: OutgoingMessage, matched: ConversationMessage?): SpaceLastMessage {
    val delivery = row.delivery
    val text = lastMessageText(matched?.text?.takeIf { it.isNotBlank() } ?: delivery.text)
    val files = matched?.files?.takeIf { it.isNotEmpty() } ?: row.files
    val kind = when {
        row.sticker != null || matched?.shownSticker != null -> "sticker"
        matched?.spoken ?: row.spoken -> "voice"
        text.isNotEmpty() -> "text"
        files.any { VideoSendRules.isVideo(it.mediaType) } -> "video"
        files.any { it.mediaType.startsWith("image/") } -> "image"
        files.isNotEmpty() -> "file"
        else -> "other"
    }
    return SpaceLastMessage(
        id = matched?.id ?: delivery.serverMessageId ?: delivery.clientId,
        seq = matched?.sequence?.takeIf { it > 0 } ?: 0,
        kind = kind,
        text = when (kind) {
            "text", "voice" -> text
            "file" -> fileNamesText(files.map { it.name })
            else -> ""
        },
        addressedTo = row.addressedTo ?: matched?.addressedTo,
        createdAt = matched?.createdAt ?: row.createdAt,
    )
}

/**
 * The open space's own messages in its Main Chat [state]: each row this device sent, matched to its server message when
 * one arrived. A matched or accepted row is accepted; any other (preparing, sending, failed) is still on its way.
 */
fun ownSpaceMessages(state: ConversationState): OwnSpaceMessages {
    if (state.outgoing.isEmpty()) return OwnSpaceMessages()
    var pending: SpaceLastMessage? = null
    var accepted: SpaceLastMessage? = null
    for (row in state.outgoing) {
        val delivery = row.delivery
        val matched = state.messages.lastOrNull { message ->
            message.author?.self != false && delivery.matches(OutgoingDelivery.Message(delivery.scope, message.id, message.role, message.clientMessageId))
        }
        val candidate = ownMessage(row, matched)
        if (matched != null || delivery.phase == "accepted") {
            if (accepted == null || newerMessage(candidate, accepted)) accepted = candidate
        } else if (newerMessage(candidate, pending)) pending = candidate
    }
    return OwnSpaceMessages(pending, accepted)
}

/** What a space's row shows as its newest message. */
sealed interface SpaceRowMessage {
    /** No answer listed `lastMessage` for the space (a server before the field): the row reads this device's cache, as before. */
    data object Cached : SpaceRowMessage
    /** The space has no message the reader can see. */
    data object Empty : SpaceRowMessage
    /** [own]: this device's own message, newer than the server's; it shows until the server's reaches it. */
    data class Shown(val message: SpaceLastMessage, val own: Boolean) : SpaceRowMessage {
        val at: Instant? get() = instant(message.createdAt)

        /**
         * The row's line: in a Group "Sender: words" ([senderLine]), the reader's own as [you]; in Personal the words
         * alone. Words are the text, else [kindWord] of the kind. [readerId] is the reader's user id, their Personal
         * owner id.
         */
        fun line(group: Boolean, readerId: String?, you: String, kindWord: (String) -> String, senderLine: (String, String) -> String): String {
            val words = lastMessageLine(message.kind, message.text, kindWord)
            if (!group) return words
            val sender = message.sender
            val self = own || (sender.kind == "person" && readerId != null && sender.id.equals(readerId, ignoreCase = true))
            val name = if (self) you else sender.name.trim()
            return if (name.isEmpty()) words else senderLine(name, words)
        }
    }
}

/**
 * The one choice for a space's row ([look], null when nothing is kept): the cache while no answer listed `lastMessage`;
 * else this device's own newest message when it is newer than the server's, else the server's, else nothing.
 */
fun spaceRowMessage(look: SpaceMessageLook?): SpaceRowMessage {
    if (look == null || !look.listed) return SpaceRowMessage.Cached
    val local = look.pending?.takeIf { newerMessage(it, look.accepted) } ?: look.accepted
    val own = local?.takeIf { newerMessage(it, look.server) }
    return when {
        own != null -> SpaceRowMessage.Shown(own, own = true)
        look.server != null -> SpaceRowMessage.Shown(look.server, own = false)
        else -> SpaceRowMessage.Empty
    }
}

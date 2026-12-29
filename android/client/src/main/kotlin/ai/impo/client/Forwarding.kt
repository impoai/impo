package ai.impo.client

import kotlinx.serialization.Serializable

/** One copy `POST /attachments/copies` made: the source upload's id and the new upload of the destination. */
@Serializable data class CopiedAttachment(val sourceId: String, val attachment: UploadedAttachment)
@Serializable internal data class CopiedAttachmentsResponse(val copies: List<CopiedAttachment> = emptyList())

/**
 * The words of a message to a Circle's members (contracts/family-main-chat.md, Message length). The chat store counts bytes, so text
 * that needs three bytes a character reaches this limit before the 32,768 characters of every other message.
 */
object GroupMessageText {
    const val BYTE_LIMIT = 60_000

    /** How many of [text]'s characters one message holds; [ForwardRules.TEXT_LIMIT] when all of it fits. */
    fun limit(text: String): Int {
        if (text.length <= BYTE_LIMIT / 3) return ForwardRules.TEXT_LIMIT
        var bytes = 0
        var at = 0
        while (at < text.length) {
            val point = text.codePointAt(at)
            bytes += when { point < 0x80 -> 1; point < 0x800 -> 2; point < 0x10000 -> 3; else -> 4 }
            if (bytes > BYTE_LIMIT) return at.coerceAtMost(ForwardRules.TEXT_LIMIT)
            at += Character.charCount(point)
        }
        return ForwardRules.TEXT_LIMIT
    }

    fun clipped(text: String): String = ForwardRules.clipped(text, limit(text))
}

/** Forward and Select in Main Chat (contracts/message-actions.md, Forward and Select); the same rules as iOS ForwardRules. */
object ForwardRules {
    const val MAX_MESSAGES = 30
    const val MAX_COMPOSER_FILES = 8
    const val QUOTE_LIMIT = 1500
    const val TEXT_LIMIT = 32_768

    sealed interface Kind {
        /** A person's message or an agent reply: its words and its uploads. */
        data object Message : Kind
        data object GameResult : Kind
        data class Sticker(val id: String) : Kind
        /** A system line, a Call or Live record, a Files change card or a gadget event. */
        data object Record : Kind
    }

    /**
     * One Main Chat message as Forward sees it. [text] is what the destination receives as words: a person's words
     * without a reply quote, a reply's readable text, a voice message's transcript, a sticker's emoji. [attachmentIds]
     * are its uploads (`upload_` file ids without the prefix). [placed]: accepted by the server and finished, so not
     * sending, failed, streaming or waiting for its transcript.
     */
    data class Item(val id: String, val kind: Kind, val text: String, val author: String, val attachmentIds: List<String> = emptyList(),
        val fileNames: List<String> = emptyList(), val placed: Boolean) {
        val isSelectable: Boolean get() = placed && when (kind) {
            Kind.Record -> false
            Kind.GameResult -> uuid.matches(id)
            is Kind.Sticker -> true
            Kind.Message -> text.isNotBlank() || attachmentIds.isNotEmpty()
        }
    }

    private val uuid = Regex("[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}")

    /** The upload behind a file part; null for a file an agent delivered, which stays where it is. */
    fun attachmentId(fileId: String): String? =
        fileId.takeIf { it.startsWith("upload_") }?.removePrefix("upload_")?.takeIf(uuid::matches)?.lowercase()

    enum class Change { Added, Removed, Full, Refused }

    /** Selection mode: the chosen messages in the order they were chosen; Forward sends them in the conversation's order ([ordered]). */
    data class Selection(val isActive: Boolean = false, val ids: List<String> = emptyList()) {
        fun start(item: Item): Selection = Selection(true, if (item.isSelectable) listOf(item.id) else emptyList())
        fun toggle(item: Item): Pair<Selection, Change> = when {
            !isActive || !item.isSelectable -> this to Change.Refused
            item.id in ids -> copy(ids = ids - item.id) to Change.Removed
            ids.size >= MAX_MESSAGES -> this to Change.Full
            else -> copy(ids = ids + item.id) to Change.Added
        }
        fun keep(visible: Set<String>): Selection = if (ids.all { it in visible }) this else copy(ids = ids.filter { it in visible })
        fun end(): Selection = Selection()
        operator fun contains(id: String): Boolean = id in ids
    }

    /** The chosen messages that can still go, in the conversation's order. */
    fun ordered(ids: List<String>, items: List<Item>): List<Item> {
        val chosen = ids.toSet()
        return items.filter { it.id in chosen && it.isSelectable }
    }

    /** Delete in the selection bar: every chosen message is one this person may delete. */
    fun canDelete(ids: List<String>, deletable: (String) -> Boolean): Boolean = ids.isNotEmpty() && ids.all(deletable)

    /** One new message in the destination; [attachmentIds] are the source's uploads, copied into the destination before it is sent. */
    data class Outgoing(val clientMessageId: String, val text: String, val sticker: String?, val attachmentIds: List<String>, val gameMessageId: String? = null)

    /** The same forward always has the same ids, so a retry repeats it without sending anything twice. */
    fun clientMessageId(batch: String, index: Int): String = "forward-${batch.lowercase()}-$index"

    fun outgoing(items: List<Item>, batch: String): List<Outgoing> = items.mapIndexedNotNull { index, item ->
        val id = clientMessageId(batch, index)
        when (val kind = item.kind) {
            Kind.Record -> null
            Kind.GameResult -> Outgoing(id, "", null, emptyList(), gameMessageId = item.id)
            is Kind.Sticker -> Outgoing(id, item.text.trim(), kind.id, emptyList())
            Kind.Message -> {
                val text = GroupMessageText.clipped(item.text.trim())
                if (text.isEmpty() && item.attachmentIds.isEmpty()) null else Outgoing(id, text, null, item.attachmentIds.take(MAX_COMPOSER_FILES))
            }
        }
    }

    /** The quote Forward to my Impo puts in the composer: one message's words, or one [line] per message for several, at most [limit] characters. */
    fun quote(items: List<Item>, limit: Int = QUOTE_LIMIT, line: (author: String, text: String) -> String): String {
        val quoted = if (items.size == 1) items.first().text.trim() else items.mapNotNull { item ->
            val words = oneLine(item.text)
            val shown = words.ifEmpty { item.fileNames.joinToString(", ") }
            shown.takeIf { it.isNotEmpty() }?.let { line(item.author, it) }
        }.joinToString("\n")
        if (quoted.codePointCount(0, quoted.length) <= limit) return quoted
        val end = quoted.offsetByCodePoints(0, (limit - 1).coerceAtLeast(0))
        return quoted.substring(0, end) + "…"
    }

    data class ComposerFiles(val ids: List<String>, val dropped: Int)

    /** The uploads Forward to my Impo adds to the composer, after the [existing] ones, and how many did not fit. */
    fun composerFiles(items: List<Item>, existing: Int = 0): ComposerFiles {
        val all = items.flatMap { it.attachmentIds }.distinct()
        val room = (MAX_COMPOSER_FILES - existing).coerceAtLeast(0)
        return ComposerFiles(all.take(room), (all.size - room).coerceAtLeast(0))
    }

    private val whitespace = Regex("\\p{javaWhitespace}+")

    fun oneLine(text: String): String = text.split(whitespace).filter { it.isNotEmpty() }.joinToString(" ")

    internal fun clipped(text: String, limit: Int): String {
        if (text.length <= limit) return text
        val end = if (limit > 0 && Character.isHighSurrogate(text[limit - 1])) limit - 1 else limit
        return text.substring(0, end)
    }
}

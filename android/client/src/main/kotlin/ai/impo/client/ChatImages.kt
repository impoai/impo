package ai.impo.client

sealed interface ChatImageSender {
    data object Me : ChatImageSender
    data object Agent : ChatImageSender
    data class Member(val author: MessageAuthor) : ChatImageSender
}

fun chatImageId(messageId: String, fileId: String) = "$messageId/$fileId"

sealed interface ChatImageItem {
    val id: String
    data class Image(val messageId: String, val sequence: Int, val file: DeliveredFile, val sender: ChatImageSender, val createdAt: String?) : ChatImageItem {
        override val id: String get() = chatImageId(messageId, file.fileId)
    }
    data object Earlier : ChatImageItem { override val id: String = "chat.images.earlier" }
    /** Missing history after the image [after]; opening it loads the messages before [before]. */
    data class Gap(val before: Int, val after: String) : ChatImageItem { override val id: String get() = "chat.images.gap.$after" }
}

val ChatImageItem.image: ChatImageItem.Image? get() = this as? ChatImageItem.Image

object ChatImageList {
    fun items(messages: List<Pair<ConversationMessage, List<DeliveredFile>>>, hasOlder: Boolean, isImage: (DeliveredFile) -> Boolean,
        hidden: Set<String> = emptySet(), gaps: List<SyncGap> = emptyList()): List<ChatImageItem> {
        val seen = HashSet<String>()
        val images = messages.filter { (message, _) -> message.id !in hidden }.sortedBy { it.first.sequence }.flatMap { (message, files) ->
            files.filter(isImage).map { file -> ChatImageItem.Image(message.id, message.sequence, file, sender(message), message.createdAt) }
        }.filter { seen.add(it.id) }
        if (images.isEmpty()) return emptyList()
        val gapAfter = HashMap<Int, Int>()
        var startsEarlier = hasOlder
        for (gap in gaps) {
            val older = images.indexOfLast { it.sequence < gap.beforeSequence }
            if (older >= 0) gapAfter[older] = maxOf(gapAfter[older] ?: Int.MIN_VALUE, gap.beforeSequence) else startsEarlier = true
        }
        return buildList {
            if (startsEarlier) add(ChatImageItem.Earlier)
            images.forEachIndexed { index, image ->
                add(image)
                gapAfter[index]?.let { before -> add(ChatImageItem.Gap(before, image.id)) }
            }
        }
    }

    fun sender(message: ConversationMessage): ChatImageSender {
        if (message.role == "assistant") return ChatImageSender.Agent
        val author = message.author ?: return ChatImageSender.Me
        return if (author.isGadget || author.isFamily && !author.self) ChatImageSender.Member(author) else ChatImageSender.Me
    }

    fun nearest(id: String, previous: List<ChatImageItem>, next: List<ChatImageItem>): String? {
        val listed = next.mapNotNullTo(HashSet()) { it.image?.id }
        val index = previous.indexOfFirst { it.id == id }
        if (index >= 0) {
            previous.drop(index + 1).firstOrNull { it.image?.id in listed }?.let { return it.id }
            previous.take(index).asReversed().firstOrNull { it.image?.id in listed }?.let { return it.id }
        }
        return next.firstOrNull { it.image != null }?.id
    }

    fun continuation(page: String, origin: String, previous: List<ChatImageItem>, next: List<ChatImageItem>): String? {
        val loading = previous.indexOfFirst { it.id == page }
        val before = previous.indexOfFirst { it.id == origin }
        val after = next.indexOfFirst { it.id == origin }
        if (loading < 0 || previous[loading].image != null || before < 0 || after < 0) return null
        val neighbour = after + if (loading < before) -1 else 1
        return next.getOrNull(neighbour)?.id ?: origin
    }
}

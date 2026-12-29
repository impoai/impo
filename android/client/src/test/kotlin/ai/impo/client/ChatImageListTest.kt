package ai.impo.client

import org.junit.Assert.*
import org.junit.Test

class ChatImageListTest {
    private fun file(id: String, type: String = "image/jpeg") = DeliveredFile(id, "$id.jpg", type, 10)
    private fun message(id: String, sequence: Int, role: String = "user", author: MessageAuthor? = null) =
        ConversationMessage(id, role, sequence, "", "completed", "2026-12-08T09:00:00Z", author = author)
    private val isImage: (DeliveredFile) -> Boolean = { it.mediaType.startsWith("image/") }

    @Test fun everyImageInSequenceOrderWithTheSenderAndNoRepeats() {
        val bob = MessageAuthor("Bob", self = false, kind = "member", userId = "bob")
        val rows = listOf(
            message("m3", 3, "assistant") to listOf(file("c")),
            message("m1", 1) to listOf(file("a"), file("doc", "application/pdf")),
            message("m2", 2, author = bob) to listOf(file("b"), file("b")),
        )
        val items = ChatImageList.items(rows, hasOlder = false, isImage = isImage)
        assertEquals(listOf("m1/a", "m2/b", "m3/c"), items.map { it.id })
        assertEquals(listOf(ChatImageSender.Me, ChatImageSender.Member(bob), ChatImageSender.Agent), items.map { it.image?.sender })
    }

    @Test fun olderHistoryAddsALoaderFirstAndHiddenMessagesLeave() {
        val rows = listOf(message("m1", 1) to listOf(file("a")), message("m2", 2) to listOf(file("b")))
        assertEquals(listOf(ChatImageItem.Earlier.id, "m2/b"), ChatImageList.items(rows, hasOlder = true, isImage = isImage, hidden = setOf("m1")).map { it.id })
        assertEquals(emptyList<ChatImageItem>(), ChatImageList.items(rows, hasOlder = true, isImage = isImage, hidden = setOf("m1", "m2")))
    }

    @Test fun aRemovedImageMovesToTheNextNewerThenTheNextOlder() {
        val all = ChatImageList.items(listOf(message("m1", 1) to listOf(file("a")), message("m2", 2) to listOf(file("b")), message("m3", 3) to listOf(file("c"))),
            hasOlder = false, isImage = isImage)
        assertEquals("m3/c", ChatImageList.nearest("m2/b", all, all.filter { it.id != "m2/b" }))
        assertEquals("m2/b", ChatImageList.nearest("m3/c", all, all.filter { it.id != "m3/c" }))
    }

    @Test fun loadingEarlierImagesKeepsTheViewNextToWhereItWas() {
        val before = listOf(ChatImageItem.Earlier) + ChatImageList.items(listOf(message("m5", 5) to listOf(file("e"))), hasOlder = false, isImage = isImage)
        val after = listOf(ChatImageItem.Earlier) + ChatImageList.items(
            listOf(message("m2", 2) to listOf(file("b")), message("m5", 5) to listOf(file("e"))), hasOlder = false, isImage = isImage)
        assertEquals("m2/b", ChatImageList.continuation(ChatImageItem.Earlier.id, "m5/e", before, after))
        assertNull(ChatImageList.continuation("m5/e", "m5/e", before, after))
    }

    @Test fun aHistoryGapGetsItsOwnPageAfterTheImageBeforeIt() {
        val rows = listOf(message("m1", 1) to listOf(file("a")), message("m9", 9) to listOf(file("b")))
        val items = ChatImageList.items(rows, hasOlder = false, isImage = isImage, gaps = listOf(SyncGap(afterSequence = 2, beforeSequence = 8)))
        assertEquals(listOf("m1/a", "chat.images.gap.m1/a", "m9/b"), items.map { it.id })
        assertEquals(8, (items[1] as ChatImageItem.Gap).before)
        val first = ChatImageList.items(rows, hasOlder = false, isImage = isImage, gaps = listOf(SyncGap(afterSequence = 0, beforeSequence = 1)))
        assertEquals("a gap before every image starts with Earlier", listOf(ChatImageItem.Earlier.id, "m1/a", "m9/b"), first.map { it.id })
    }
}

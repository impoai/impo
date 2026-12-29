package ai.impo.client

import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.*
import org.junit.Test

class GroupEventTest {
    private val id = "0e7a1f44-0000-4000-8000-0000000000a1"
    private fun part(vararg fields: Pair<String, String>): JsonElement = buildJsonObject {
        put("type", GroupEvent.PART_TYPE)
        put("data", buildJsonObject { fields.forEach { (key, value) -> put(key, value) } })
    }
    private fun system(vararg parts: JsonElement, author: MessageAuthor? = MessageAuthor("Bea", self = false, kind = "member", userId = "u-bea")) =
        ConversationMessage(id, "system", 7, "", "completed", "2026-12-12T10:00:00Z", parts.toList(), author = author)

    @Test fun eachKnownKindReadsFromItsPart() {
        assertEquals(GroupEvent(GroupEvent.Kind.Joined, "u-bea"), system(part("kind" to "joined", "userId" to "u-bea")).groupEvent)
        assertEquals(GroupEvent(GroupEvent.Kind.OwnerChanged, "u-bea"), system(part("kind" to "ownerChanged", "userId" to "u-bea")).groupEvent)
        assertEquals(GroupEvent(GroupEvent.Kind.Boosted, "u-bea"), system(part("kind" to "boosted", "userId" to "u-bea")).groupEvent)
        assertEquals(GroupEvent(GroupEvent.Kind.Renamed, "u-bea", "Cedar"), system(part("kind" to "renamed", "userId" to "u-bea", "name" to "Cedar")).groupEvent)
        assertEquals("Impo renamed it", GroupEvent(GroupEvent.Kind.Renamed, null, "Cedar"), system(part("kind" to "renamed", "name" to "Cedar"), author = null).groupEvent)
    }

    @Test fun anIncompleteOrUnknownEventIsNoLine() {
        assertNull("joined without a person", system(part("kind" to "joined")).groupEvent)
        assertNull("renamed without a name", system(part("kind" to "renamed", "userId" to "u-bea")).groupEvent)
        assertNull("an empty name", system(part("kind" to "renamed", "name" to "")).groupEvent)
        assertNull("an unknown kind", system(part("kind" to "left", "userId" to "u-bea")).groupEvent)
        assertNull("no part", system().groupEvent)
        assertTrue(system(part("kind" to "left", "userId" to "u-bea")).unknownSystemRow)
        assertFalse(system(part("kind" to "joined", "userId" to "u-bea")).unknownSystemRow)
    }

    @Test fun onlySystemRowsCarryEvents() {
        val user = ConversationMessage(id, "user", 7, "hi", "completed", parts = listOf(part("kind" to "joined", "userId" to "u-bea")))
        assertNull(user.groupEvent)
        assertFalse(user.unknownSystemRow)
    }

    @Test fun aSystemLineIsNeverTheLastMessageOrUnreadOrReportable() {
        val line = system(part("kind" to "joined", "userId" to "u-bea"))
        assertNull(localLastMessage(line, GROUP_OWNER, "u-ada", "Impo", "Bea", "System"))
        assertFalse(sessionHasUnread(listOf(line), 0))
        assertFalse(reportableMessage(line))
    }

    @Test fun reportIsForOthersAndFinishedRepliesOnTheServer() {
        val other = MessageAuthor("Bea", self = false, kind = "member", userId = "u-bea")
        val mine = MessageAuthor("Ada", self = true, kind = "member", userId = "u-ada")
        assertTrue(reportableMessage(ConversationMessage(id, "user", 3, "hi", "completed", author = other)))
        assertFalse("own message", reportableMessage(ConversationMessage(id, "user", 3, "hi", "completed", author = mine)))
        assertFalse("Personal message", reportableMessage(ConversationMessage(id, "user", 3, "hi", "completed")))
        assertTrue(reportableMessage(ConversationMessage(id, "assistant", 4, "Sure", "completed")))
        assertTrue(reportableMessage(ConversationMessage(id, "assistant", 4, "", "failed")))
        assertFalse("still running", reportableMessage(ConversationMessage(id, "assistant", 4, "Sur", "streaming")))
        assertFalse("not on the server", reportableMessage(ConversationMessage(id, "assistant", 0, "Sure", "completed")))
        assertFalse("a local id", reportableMessage(ConversationMessage("reply:local", "assistant", 4, "Sure", "completed")))
    }

    @Test fun theReportBodyTrimsTheNoteAndNamesOnlyAMessage() {
        assertEquals(buildJsonObject { put("reason", "spam") }, contentReportBody(ContentReportReason.Spam, "  \n ", null))
        assertEquals(buildJsonObject { put("reason", "other"); put("note", "Rude"); put("messageId", id) }, contentReportBody(ContentReportReason.Other, " Rude ", id))
        assertEquals(REPORT_NOTE_LIMIT, (contentReportBody(ContentReportReason.Harassment, "x".repeat(1200), null)["note"] as kotlinx.serialization.json.JsonPrimitive).content.length)
        assertEquals(listOf("harassment", "illegal", "spam", "other"), ContentReportReason.entries.map { it.value })
    }
}

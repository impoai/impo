package ai.impo.client

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.*
import org.junit.Test
import java.nio.file.Files

class DriveWritingTest {
    private val itemId = "4a72ac6f-b080-4d70-9a9c-212c83b3fda7"
    private val base = DriveTextBase("v1", DriveWriting.hash("Opening"))

    @Test fun aQueuedSittingKeepsItsBaseAndTheHashOfTheTextItFollowed() {
        val initial = DriveWriting(itemId, "Story.md", "folder", base = base)
        val first = initial.keep("First", base, base.sha256).finish("First", id = "first")
        val second = first.keep("Second", base, DriveWriting.hash("First")).finish("Second", id = "second")
        val restored = ProtocolJson.decodeFromString<DriveWriting>(ProtocolJson.encodeToString(second))
        assertEquals(first.sending, restored.sending)
        assertEquals(base, restored.base)
        val combined = version("v3", 3, "Their part\nFirst").copy(merged = DriveMerge("v1", 1))
        val answered = restored.accepted(combined, "Their part\nFirst", id = "next")
        assertEquals("Their part\nFirst", answered.saved?.text)
        assertEquals(DriveTextBase("v3", DriveWriting.hash("First")), answered.base)
        assertEquals(DriveTextSave("next", "Second"), answered.sending)
        val refused = answered.refused(DriveTextRefusal(conflict = version("v4", 4, "Another edit")))
        assertFalse(refused.canSend)
        assertEquals("v4", refused.replace(id = "replacement").sending?.replacementBase)
        val recovered = answered.gone("new-item", "new-save")
        assertEquals(itemId, recovered.key)
        assertEquals("new-item", recovered.itemId)
        assertEquals("Second", recovered.sending?.text)
        assertNull(recovered.gone().parentId)
        assertEquals(first.sending, second.discard().sending)
        assertTrue(DriveWriting(itemId, "Empty.md", null).finish(" ").empty)
    }

    @Test fun fileReferencesUseOnlyIdsOnTheWireAndARefusalSurvivesRestoration() = runBlocking {
        val file = DriveFileReference(itemId, "v1", "Story.md")
        val bare = MessageCommand.create("My comment")
        val command = bare.copy(clientContext = bare.clientContext!!.copy(file = file))
        MockWebServer().use { server ->
            val client = ImpoClient(server.url("/").toString(), StaticTokenProvider("token", "alice"), true)
            server.enqueue(MockResponse().setResponseCode(201).setBody("""{"messageId":"m","sequence":1,"text":"My comment"}"""))
            client.sendGroupMessage(command)
            val member = ProtocolJson.parseToJsonElement(server.takeRequest().body.readUtf8()).jsonObject
            assertEquals(setOf("itemId", "versionId"), member.getValue("driveFile").jsonObject.keys)
            assertFalse("clientContext" in member)
            server.enqueue(MockResponse().setResponseCode(202).setBody("""{"messageId":"m","submissionId":"s"}"""))
            client.sendMessage(command, route = MainChatRoute.GroupAskAgent)
            val agent = ProtocolJson.parseToJsonElement(server.takeRequest().body.readUtf8()).jsonObject
            assertEquals(member["driveFile"], agent["clientContext"]?.jsonObject?.get("file"))
            assertEquals("agent", agent["addressedTo"]?.jsonPrimitive?.content)
        }
        val directory = Files.createTempDirectory("drive-refusal").toFile()
        try {
            val failure = OutgoingDelivery("alice/main", command.clientMessageId, command.text,
                phase = "failed", failureCode = DRIVE_FILE_UNAVAILABLE)
            val refused = OutboxEntry(pending = PendingMessage("alice", command, null), route = MainChatRoute.Members, delivery = failure)
            FileConversationOutboxStore(directory).saveDeliveries("alice", null, listOf(refused))
            val restored = FileConversationOutboxStore(directory).loadDeliveries("alice", null).single()
            assertTrue(restored.fileRefused)
            assertFalse(restored.unconfirmed)
            assertFalse(restored.outgoing("alice/main").delivery.canRetry)
            assertEquals(file, localConversationMessage(restored.outgoing("alice/main")).driveFile)
        } finally {
            directory.deleteRecursively()
        }
    }

    private fun version(id: String, number: Int, text: String) = DriveVersion(id, number,
        baseVersionId = "v${number - 1}", fileId = "upload_$id", name = "Story.md", mediaType = "text/markdown",
        sizeBytes = text.toByteArray().size.toLong(), sha256 = DriveWriting.hash(text), createdAt = "2026-12-09T08:00:00Z")
}

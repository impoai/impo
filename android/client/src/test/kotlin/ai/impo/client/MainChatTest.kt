package ai.impo.client

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.jsonObject
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.Assert.*
import org.junit.Test
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

class MainChatTest {
    @Test fun explicitAgentMentionsAndGadgetsChooseTheAgent() {
        assertEquals(MainChatRoute.Members, MainChatMentions.route(true, "> @impo\nmy answer", null))
        assertEquals(MainChatRoute.Members, MainChatMentions.route(true, "a@impo, @impossibility and @ENO-1", null))
        assertEquals(MainChatRoute.GroupAgent, MainChatMentions.route(true, "你好@ENO帮我看看", null))
        assertEquals(MainChatRoute.GroupAgent, MainChatMentions.route(true, "Hi @Impo!", null))
        val gadget = GadgetMentionTarget("desk", GadgetMentionScope.Personal)
        assertEquals(MainChatRoute.GroupAgent, MainChatMentions.route(true, "Please show this", gadget))
        assertEquals(MainChatRoute.Agent, MainChatMentions.route(false, "Please show this", gadget))
        assertEquals("a draft @impo ", MainChatMentions.appendAgent("a draft", "impo"))
        assertEquals("a draft @impo ", MainChatMentions.appendAgent("a draft @impo ", "impo"))
        assertEquals("Look at @Desk Lamp ", MainChatMentions.complete("Look at @De", "Desk Lamp"))
        assertEquals("impo", MainChatMentions.name)
    }

    @Test fun groupOutboxRetriesTheSameMemberMessageWithoutASubmission() = runBlocking {
        val posts = LinkedBlockingQueue<RecordedRequest>()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        MockWebServer().use { server ->
            server.dispatcher = object : Dispatcher() {
                var received = 0
                override fun dispatch(request: RecordedRequest): MockResponse {
                    if (request.method == "POST") {
                        posts.add(request)
                        return if (++received == 1) MockResponse().setResponseCode(503).setBody("""{"error":{"code":"family_chat_unavailable","message":"Try again.","retryable":true}}""")
                        else MockResponse().setResponseCode(201).setBody("""{"messageId":"saved","sequence":5,"text":"Hello"}""")
                    }
                    return MockResponse().setBody("""{"conversationId":"main","messages":[],"activeSubmissions":[],"hasMore":false,"nextAfterSequence":0,"nextBeforeSequence":0}""")
                }
            }
            val store = MemoryConversationOutboxStore()
            val client = ImpoClient(server.url("/").toString(), StaticTokenProvider("token", "alice"), true, owner = "group")
            val first = ConversationSession(client, "alice", store = store, scope = scope)
            first.send("Hello", route = MainChatRoute.Members)
            assertTrue(first.state.value.hasPendingMessage)
            assertEquals(MainChatRoute.Members, store.load("alice", null)?.route)
            first.close()
            val restored = ConversationSession(client, "alice", store = store, scope = scope)
            try {
                restored.retryPending()
                assertNull(store.load("alice", null))
                assertEquals("saved", restored.state.value.messages.single().id)
                assertEquals(5, restored.state.value.messages.single().sequence)
                assertTrue(restored.state.value.activeSubmissionIds.isEmpty())
                val one = requireNotNull(posts.poll(1, TimeUnit.SECONDS))
                val two = requireNotNull(posts.poll(1, TimeUnit.SECONDS))
                assertEquals(one.path, two.path)
                assertEquals("/api/v1/family/main-chat/messages", two.path)
                assertEquals("group", two.getHeader("Impo-Owner"))
                val original = one.body.readUtf8()
                assertEquals(original, two.body.readUtf8())
                assertFalse(ProtocolJson.parseToJsonElement(original).jsonObject.containsKey("steer"))
            } finally {
                restored.close()
                scope.cancel()
            }
        }
    }

    @Test fun agentButtonMakesTheDraftReadyForMoreText() {
        for ((draft, expected) in listOf(
            "" to "@impo ",
            "Dinner? @" to "Dinner? @impo ",
            "Dinner? @@" to "Dinner? @@ @impo ",
            "@ENO" to "@ENO ",
            "Dinner? @impo\n" to "Dinner? @impo\n",
            "> @impo said this" to "> @impo said this\n@impo ",
        )) {
            val inserted = MainChatMentions.appendAgent(draft, "impo")
            assertEquals(expected, inserted)
            assertEquals(MainChatRoute.GroupAgent, MainChatMentions.route(true, inserted + "Check this", null))
            assertEquals(inserted, MainChatMentions.appendAgent(inserted, "impo"))
        }
    }

    @Test fun otherMembersCountAsUnreadInTheGroup() {
        val own = ConversationMessage("mine", "user", 1, "Hi", "completed", author = MessageAuthor(self = true, kind = "member"))
        val other = own.copy(id = "theirs", sequence = 2, author = MessageAuthor("Bob", self = false, kind = "member"))
        assertEquals("theirs", firstUnreadMessage(listOf(own, other), 0)?.id)
        assertFalse(sessionHasUnread(listOf(own, other), 2))
        assertFalse("the person's own message is read", sessionHasUnread(listOf(own), 0))
    }

    @Test fun aSavedClipUsesTheSelectedGroupRecipientAndCarriesAttachedFiles() = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setResponseCode(201).setBody("""{"messageId":"m","sequence":3,"text":"Hi everyone"}"""))
            server.enqueue(MockResponse().setResponseCode(202).setBody("""{"messageId":"m2","submissionId":"run","text":"@impo Hello"}"""))
            val client = ImpoClient(server.url("/").toString(), StaticTokenProvider("token", "alice"), true, owner = "group")
            val command = savedVoiceCommand(audio = byteArrayOf(42), attachmentIds = listOf("photo"), steer = true)
            assertEquals(3, client.sendGroupVoiceMessage(command).sequence)
            assertEquals("run", client.sendVoiceMessage(command, route = MainChatRoute.GroupAgent).submissionId)
            val members = requireNotNull(server.takeRequest(1, TimeUnit.SECONDS))
            val agent = requireNotNull(server.takeRequest(1, TimeUnit.SECONDS))
            assertEquals("/api/v1/family/main-chat/voice-messages", members.path)
            assertEquals("/api/v1/family/main-chat/agent/voice-messages", agent.path)
            val body = ProtocolJson.parseToJsonElement(members.body.readUtf8()).jsonObject
            assertEquals(setOf("audio", "mimeType", "clientMessageId", "attachmentIds"), body.keys)
            assertTrue(ProtocolJson.parseToJsonElement(agent.body.readUtf8()).jsonObject.containsKey("steer"))
        }
    }
}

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
        assertEquals(MainChatRoute.Members, MainChatMentions.route(true, false, "> @impo\nmy answer", null))
        assertEquals(MainChatRoute.Members, MainChatMentions.route(true, false, "a@impo, @impossibility and @ENO-1", null))
        assertEquals(MainChatRoute.GroupAgent, MainChatMentions.route(true, false, "你好@ENO帮我看看", null))
        assertEquals(MainChatRoute.GroupAgent, MainChatMentions.route(true, false, "Hi @Impo!", null))
        val gadget = GadgetMentionTarget("desk", GadgetMentionScope.Personal)
        assertEquals(MainChatRoute.GroupAgent, MainChatMentions.route(true, false, "Please show this", gadget))
        assertEquals(MainChatRoute.Agent, MainChatMentions.route(false, false, "Please show this", gadget))
        assertEquals("a draft @impo ", MainChatMentions.appendAgent("a draft", "impo"))
        assertEquals("a draft @impo ", MainChatMentions.appendAgent("a draft @impo ", "impo"))
        assertEquals("Look at @Desk Lamp ", MainChatMentions.complete("Look at @De", "Desk Lamp"))
        assertEquals("impo", MainChatMentions.name)
    }

    @Test fun mentionCompletionPreservesTextAfterTheCaret() {
        val beforeCaret = "Please ask @de"
        val draft = beforeCaret + "\nKeep the rest of this draft."
        val replacement = "Please ask @Desk Lamp "
        assertEquals("de", MainChatMentions.queryAt(draft, beforeCaret.length))
        assertEquals((replacement + "\nKeep the rest of this draft.") to replacement.length,
            MainChatMentions.completeAt(draft, beforeCaret.length, "Desk Lamp"))
        assertNull(MainChatMentions.completeAt(draft, draft.length, "Desk Lamp"))
    }

    @Test fun choosingTheAgentConsumesOnlyTheQueryAndKeepsTheCaret() {
        fun pick(before: String, after: String = "") = MainChatMentions.completeAt(before + after, before.length, "impo", isAgent = true)
        assertEquals("" to 0, pick("@"))
        assertEquals("tomorrow" to 0, pick("@im", " tomorrow"))
        assertEquals("📎 @Kim tomorrow" to "📎 @Kim ".length, pick("📎 @Kim @im", "po tomorrow"))
        assertEquals(", @Lamp" to 0, pick("@en", "o, @Lamp"))
        assertEquals("@impo said\nkeep this" to "@impo said\n".length, pick("@impo said\n@", "keep this"))
        assertEquals("@impo " to 6, MainChatMentions.completeAt("@", 1, "impo"))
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
            val id = first.state.value.outgoing.single().delivery.clientId
            assertEquals("a member's message is one row and starts no reply", listOf(id), first.state.value.entries.map { it.key })
            assertEquals(TimelinePhase.Failed, first.state.value.entries.single().phase)
            first.close()
            val restored = ConversationSession(client, "alice", store = store, scope = scope)
            try {
                restored.retryPending()
                assertNull(store.load("alice", null))
                assertEquals("saved", restored.state.value.messages.single().id)
                assertEquals(5, restored.state.value.messages.single().sequence)
                assertTrue(restored.state.value.activeSubmissionIds.isEmpty())
                val saved = restored.state.value.entries.single()
                assertEquals("the receipt's message fills the row of the same send", id, saved.key)
                assertEquals("saved", saved.server?.id)
                assertEquals(5, saved.sequence)
                assertEquals(TimelinePhase.Sent, saved.phase)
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

    @Test fun aQuestionToTheGroupsAgentCarriesWhatItsReceiptSaidAboutTheWeek() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        MockWebServer().use { server ->
            server.dispatcher = object : Dispatcher() {
                var asked = 0
                override fun dispatch(request: RecordedRequest): MockResponse {
                    if (request.method != "POST") return MockResponse().setBody("""{"conversationId":"main","messages":[],"activeSubmissions":[],"hasMore":false,"nextAfterSequence":0,"nextBeforeSequence":0}""")
                    if (request.path.orEmpty().endsWith("/messages")) return MockResponse().setResponseCode(201).setBody("""{"messageId":"member","sequence":1,"text":"Hello"}""")
                    asked++
                    val spent = if (asked == 1) ""","spentUsage":{"lighterModel":true,"resetsAt":"2026-12-21T08:00:00.000Z"}""" else ""
                    return MockResponse().setResponseCode(202).setBody("""{"messageId":"user-$asked","submissionId":"run-$asked"$spent}""")
                }
            }
            val session = ConversationSession(ImpoClient(server.url("/").toString(), StaticTokenProvider("token", "alice"), true, owner = "group"), "alice",
                store = MemoryConversationOutboxStore(), scope = scope)
            try {
                session.send("Hello", route = MainChatRoute.Members)
                assertNull("a message to the members is no question", session.state.value.question)
                session.send("Hi", route = MainChatRoute.GroupAgent)
                assertEquals(AcceptedQuestion("run-1", SpentUsage(true, "2026-12-21T08:00:00.000Z")), session.state.value.question)
                session.send("Again", route = MainChatRoute.GroupAgent)
                assertEquals(AcceptedQuestion("run-2"), session.state.value.question)
            } finally {
                session.close()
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
            assertEquals(MainChatRoute.GroupAgent, MainChatMentions.route(true, false, inserted + "Check this", null))
            assertEquals(inserted, MainChatMentions.appendAgent(inserted, "impo"))
        }
    }

    @Test fun aReplyToTheAgentKeepsThePlainDraftAndTheSwitchChoosesTheRoute() {
        val quote = "Dinner?\nAsk @ENO for ideas."
        val draft = messageReplyDraft(quote, "Find a restaurant.")
        assertEquals("the text box never gets @impo", "> Dinner?\n> Ask @ENO for ideas.\n\nFind a restaurant.", draft)
        assertEquals("> Dinner?\n\n", messageReplyDraft("Dinner?", ""))
        assertEquals(MainChatRoute.GroupAskAgent, MainChatMentions.route(true, true, draft, null))
        assertEquals("a quoted mention alone goes to the members", MainChatRoute.Members, MainChatMentions.route(true, false, draft, null))
    }

    @Test fun theAskSwitchSendsToTheGroupAgentWithAddressedTo() {
        val gadget = GadgetMentionTarget("desk", GadgetMentionScope.Group)
        assertEquals(MainChatRoute.GroupAskAgent, MainChatMentions.route(true, true, "What should we bring?", null))
        assertEquals(MainChatRoute.GroupAskAgent, MainChatMentions.route(true, true, "@impo what should we bring?", null))
        assertEquals("the switch wins over a gadget target", MainChatRoute.GroupAskAgent, MainChatMentions.route(true, true, "Show this", gadget))
        assertEquals("Personal has no switch", MainChatRoute.Agent, MainChatMentions.route(false, true, "Hello", null))
        assertEquals("agent", MainChatRoute.GroupAskAgent.addressedTo)
        assertNull("a typed @impo sends no addressedTo", MainChatRoute.GroupAgent.addressedTo)
        assertNull(MainChatRoute.Members.addressedTo)
        assertNull(MainChatRoute.Agent.addressedTo)
        assertTrue(MainChatRoute.GroupAskAgent.isGroupAgent)
        assertTrue(MainChatRoute.GroupAgent.isGroupAgent)
        assertFalse(MainChatRoute.Agent.isGroupAgent)
    }

    @Test fun anOrdinaryReplyDraftPreservesTheDraftAndTheQuoteLimit() {
        val line = "a".repeat(1500)
        assertEquals("> $line\n> …\n\nMy draft @ENO", messageReplyDraft(line + "b", "My draft @ENO"))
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

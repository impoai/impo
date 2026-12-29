package ai.impo.client

import java.nio.file.Files
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.*
import org.junit.Test

/** iOS 378 Ask Impo (contracts/family-main-chat.md): the switch, its route and the "Summoned Impo" tag. */
class GroupAskTest {
    private val minute = 60_000L

    @Test fun theSwitchStartsOffAndASendKeepsItOn() {
        val off = GroupAskAgent("smiths")
        assertFalse("off on entering a Group", off.isOn)
        assertFalse(off.addressesAgent(once = false, now = 0))
        assertTrue("ask once goes to Impo", off.addressesAgent(once = true, now = 0))
        assertFalse("ask once leaves the switch off", off.isOn)
        val on = off.set(true, now = 0)
        assertTrue(on.isOn)
        assertEquals(10 * minute, on.deadline)
        assertSame("turning it on again keeps its time", on, on.set(true, now = 5 * minute))
        assertTrue(on.addressesAgent(once = false, now = 9 * minute))
        val kept = on.sent(now = 9 * minute)
        assertTrue("stays on after sending", kept.isOn)
        assertEquals("a send starts the idle time again", 19 * minute, kept.deadline)
        assertFalse("tap again: off", kept.set(false, now = 10 * minute).isOn)
    }

    @Test fun tenMinutesWithoutASendTurnItOff() {
        val on = GroupAskAgent("smiths").set(true, now = 0)
        assertTrue(on.expire(now = 10 * minute - 1).isOn)
        assertFalse(on.expire(now = 10 * minute).isOn)
        assertFalse("an expired switch does not address the agent", on.addressesAgent(once = false, now = 10 * minute))
        assertFalse("a send after the idle time keeps it off", on.sent(now = 11 * minute).isOn)
        val short = GroupAskAgent("smiths", GroupAskAgent.SHORT_IDLE_MILLIS).set(true, now = 0)
        assertTrue(short.expire(now = 9_999).isOn)
        assertFalse("Debug short idle: 10 s", short.expire(now = 10_000).isOn)
    }

    @Test fun anotherGroupOrLeavingStartsOff() {
        val on = GroupAskAgent("smiths").set(true, now = 0)
        assertSame("the same Group keeps it", on, on.inGroup("smiths"))
        assertFalse(on.inGroup("cedars").isOn)
        assertEquals("cedars", on.inGroup("cedars").group)
        assertFalse("Personal (no Group) is off", on.inGroup(null).isOn)
        val opened = GroupAskAgent("smiths#1").set(true, now = 0)
        assertFalse("opening the same Group again from the group list starts off", opened.inGroup("smiths#2").isOn)
        assertEquals("a new Group takes the current idle time", GroupAskAgent.SHORT_IDLE_MILLIS,
            on.inGroup("cedars", GroupAskAgent.SHORT_IDLE_MILLIS).idleMillis)
    }

    @Test fun onlyALeadingMentionCountsAsTheOlderWayToAsk() {
        assertTrue(MainChatMentions.startsWithAgentMention("@impo what should we bring?"))
        assertTrue(MainChatMentions.startsWithAgentMention("  @ENO 帮我看看"))
        assertFalse(MainChatMentions.startsWithAgentMention("Hi @impo"))
        assertFalse(MainChatMentions.startsWithAgentMention("@bob ask @impo"))
        assertFalse(MainChatMentions.startsWithAgentMention("@impossible"))
        assertFalse(MainChatMentions.startsWithAgentMention("> @impo\n\nmy answer"))
    }

    @Test fun theSummonedImpoTagShowsForAddressedAndLeadingMentionMessages() {
        val asked = ConversationMessage("q", "user", 1, "What should we bring?", "completed", addressedTo = "agent")
        assertTrue(asked.isAgentQuestion())
        assertTrue("a reply's words after the quote", asked.copy(text = "> Dinner?\n\n@impo what should we bring?", addressedTo = null).isAgentQuestion())
        assertFalse("a person's message", asked.copy(addressedTo = null).isAgentQuestion())
        assertFalse("a mention inside the words", asked.copy(text = "Ask @impo later", addressedTo = null).isAgentQuestion())
        assertTrue("the outgoing row's addressedTo before the server row has it", asked.copy(addressedTo = null).isAgentQuestion("agent"))
        assertFalse("never a sticker", asked.copy(sticker = "wave").isAgentQuestion())
        assertFalse("never an assistant message", asked.copy(role = "assistant").isAgentQuestion())
    }

    @Test fun anAgentReplyQuotesAKnownQuestionOnlyWhenAnotherRowSeparatesThem() {
        val question = ConversationMessage("q", "user", 4, "> Dinner?\n\nWhat should we bring?", "completed", addressedTo = "agent")
        val reply = ConversationMessage("a", "assistant", 5, "Bring salad.", "completed")
        val local = OutgoingMessage(OutgoingDelivery("group/main", "local", "See you there", phase = "sending", attempt = 1), null)
        fun row(message: ConversationMessage) = ConversationRow(message.id, message, sequence = message.sequence)
        val between = ConversationRow("local", localConversationMessage(local), local)
        assertTrue(replyQuestions(listOf(row(question), row(reply))).isEmpty())
        assertTrue(replyQuestions(listOf(between, row(reply))).isEmpty())
        assertEquals(mapOf("a" to "What should we bring?"), replyQuestions(listOf(row(question), between, row(reply))))
        val result = reply.copy(parts = listOf(ProtocolJson.parseToJsonElement(
            """{"type":"data-impo-task-result","data":{"taskId":"${java.util.UUID.randomUUID()}","title":"Evening"}}""")))
        assertTrue(replyQuestions(listOf(row(question), between, row(result))).isEmpty())
        assertTrue(replyQuestions(listOf(row(question), between, row(reply.copy(sequence = 6)))).isEmpty())
        val member = question.copy(addressedTo = null, text = "Dinner is at seven.")
        assertTrue(replyQuestions(listOf(row(member), between, row(reply))).isEmpty())
        val typed = member.copy(text = "Hi @Impo, what should we bring?")
        assertEquals(mapOf("a" to typed.text), replyQuestions(listOf(row(typed), between, row(reply))))
    }

    @Test fun anotherMembersAskIsAnsweredDirectlyUnderItAboveTheReadersUnconfirmedSend() {
        val question = ConversationMessage("q", "user", 4, "What should we bring?", "completed", addressedTo = "agent")
        val local = OutgoingMessage(OutgoingDelivery("group/main", "local", "See you there", phase = "sending", attempt = 1), null, startsReply = false)
        val timeline = ChatTimeline<OutgoingMessage>()
        timeline.runs(listOf("run"))
        timeline.rows(listOf(TimelineRow(question)))
        timeline.send(local.timelineSend(listOf("run")))
        timeline.rows(listOf(TimelineRow(ConversationMessage("a", "assistant", 0, "Bring", "streaming"), placed = false, submissionId = "run")))
        assertEquals("a streamed reply goes above the reader's unconfirmed send", listOf("q", "a", "local"), timeline.entries.map { it.key })
        assertTrue(conversationRows(timeline.entries)[1].open)
        timeline.rows(listOf(TimelineRow(ConversationMessage("a", "assistant", 5, "Bring salad.", "completed"), submissionId = "run")))
        val rows = conversationRows(timeline.entries)
        assertEquals("the read gives the place and moves no row", listOf("q", "a", "local"), rows.map { it.key })
        assertEquals(5, rows[1].sequence)
        assertFalse(rows[1].open)
        assertTrue("a reply directly under its question needs no quote", replyQuestions(rows).isEmpty())
    }

    @Test fun conversationRowsDecodeAddressedTo() {
        val row = ProtocolJson.decodeFromString<ConversationMessage>(
            """{"id":"q","role":"user","sequence":3,"text":"What should we bring?","status":"completed","addressedTo":"agent"}""")
        assertEquals("agent", row.addressedTo)
        assertEquals("the words stay as written", "What should we bring?", row.text)
        assertNull(ProtocolJson.decodeFromString<ConversationMessage>("""{"id":"m","role":"user","sequence":4,"text":"Hi","status":"completed"}""").addressedTo)
    }

    @Test fun theStoreAndTheCacheKeepAddressedToOnAnAlreadyStoredRow() = runBlocking {
        val plain = ConversationMessage("q", "user", 3, "What should we bring?", "completed")
        val asked = plain.copy(addressedTo = "agent")
        val store = MessageStore()
        store.readStarted("r1")
        store.accepted("run", "q", "What should we bring?", null)
        store.pageRead("r1", listOf(asked.copy(sequence = 1)), emptyList())
        assertEquals("a row this send owns takes the read's addressedTo", "agent", store.messages.single().addressedTo)
        store.readStarted("r2")
        store.pageRead("r2", listOf(plain.copy(sequence = 1)), emptyList())
        assertEquals("a later read without it does not drop it", "agent", store.messages.single().addressedTo)

        val memory = MemoryConversationCache()
        memory.store(listOf(plain))
        memory.store(listOf(asked.copy(text = "rewritten")))
        assertEquals("agent", memory.latest(10).single().addressedTo)
        assertEquals("the stored text is never rewritten", "What should we bring?", memory.latest(10).single().text)
        val directory = Files.createTempDirectory("impo-ask-cache").toFile()
        try {
            val disk = FileConversationCacheStore(directory).open("alice", null)
            disk.store(listOf(plain))
            disk.store(listOf(asked))
            assertEquals("agent", disk.latest(10).single().addressedTo)
            disk.store(listOf(plain))
            assertEquals("kept when a later read has none", "agent", disk.latest(10).single().addressedTo)
        } finally { directory.deleteRecursively() }
    }

    @Test fun anAskGoesToTheGroupAgentRouteWithAddressedToAndThePlainWords() = runBlocking {
        MockWebServer().use { server ->
            repeat(3) { server.enqueue(MockResponse().setResponseCode(202).setBody("""{"messageId":"m$it","submissionId":"run$it","text":"What should we bring?"}""")) }
            val client = ImpoClient(server.url("/").toString(), StaticTokenProvider("token", "alice"), true, owner = "smiths")
            client.sendMessage(MessageCommand.create("What should we bring?"), route = MainChatRoute.GroupAskAgent)
            client.sendMessage(MessageCommand.create("@impo What should we bring?"), route = MainChatRoute.GroupAgent)
            client.sendVoiceMessage(savedVoiceCommand(audio = byteArrayOf(42)), route = MainChatRoute.GroupAskAgent)
            val ask = requireNotNull(server.takeRequest(1, TimeUnit.SECONDS))
            assertEquals("/api/v1/family/main-chat/agent", ask.path)
            val body = ProtocolJson.parseToJsonElement(ask.body.readUtf8()).jsonObject
            assertEquals("agent", body["addressedTo"]?.jsonPrimitive?.content)
            assertEquals("no @impo is added", "What should we bring?", body["text"]?.jsonPrimitive?.content)
            val typed = requireNotNull(server.takeRequest(1, TimeUnit.SECONDS))
            assertEquals("/api/v1/family/main-chat/agent", typed.path)
            assertFalse("a typed mention sends no addressedTo", ProtocolJson.parseToJsonElement(typed.body.readUtf8()).jsonObject.containsKey("addressedTo"))
            val voice = requireNotNull(server.takeRequest(1, TimeUnit.SECONDS))
            assertEquals("/api/v1/family/main-chat/agent/voice-messages", voice.path)
            assertEquals("agent", ProtocolJson.parseToJsonElement(voice.body.readUtf8()).jsonObject["addressedTo"]?.jsonPrimitive?.content)
        }
    }

    @Test fun theSummonMarkMapsEachStateAndItsAccessibilityValue() {
        val group = MainChatComposerMode.of(inGroup = true)
        val personal = MainChatComposerMode.of(inGroup = false)
        assertEquals(MainChatComposerMode.Group, group)
        assertEquals(MainChatComposerMode.Personal, personal)
        assertEquals(SummonMark.Off, group.summonMark(summoned = false))
        assertEquals(SummonMark.On, group.summonMark(summoned = true))
        assertEquals(SummonMark.Personal, personal.summonMark(summoned = false))
        assertEquals(false, SummonMark.Off.accessibilityOn)
        assertEquals(true, SummonMark.On.accessibilityOn)
        assertNull("Personal is an image without a value", SummonMark.Personal.accessibilityOn)
        assertEquals(listOf(false, true, true), SummonMark.entries.map { it.isOn })
    }

    @Test fun personalUsesTheAgentLookAndAGroupFollowsItsSwitch() {
        val personal = MainChatComposerMode.Personal
        assertTrue(personal.usesAgentStyle(summoned = false))
        assertFalse("Personal sends to its agent without the Summon state", personal.summoning(summoned = false))
        val group = MainChatComposerMode.Group
        assertFalse("an unsummoned Group stays plain", group.usesAgentStyle(summoned = false))
        assertTrue(group.usesAgentStyle(summoned = true))
        assertTrue(group.summoning(summoned = true))
        assertFalse(group.summoning(summoned = false))
    }
}

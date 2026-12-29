package ai.impo.client

import org.junit.Assert.*
import org.junit.Test

/** The group list's newest message per space (contracts/family.md GET /contexts, contracts/read-state.md Space). */
class SpaceLastMessageTest {
    private fun server(id: String, seq: Int, at: String, text: String = "Hi", sender: LastMessageSender = LastMessageSender("person", "bob", "Bob")) =
        SpaceLastMessage(id, seq, sender, "text", text, createdAt = at)

    @Test fun theContextListAndTheReadStateTellAMissingFieldFromNull() {
        val contexts = ProtocolJson.decodeFromString<ContextsResponse>("""{"contexts":[
            {"ownerId":"me","kind":"personal","name":"Personal","role":null,"lastMessage":null},
            {"ownerId":"SMITHS","kind":"family","name":"Smiths","role":"member","lastMessage":{"id":"m9","seq":9,
              "sender":{"kind":"person","id":"bob","name":"Bob"},"kind":"text","text":"Dinner at 7","addressedTo":"agent","createdAt":"2026-12-05T08:00:00Z"}},
            {"ownerId":"cedars","kind":"family","name":"Cedars","role":"member"}]}""").contexts
        assertTrue("null is listed: no message", contexts[0].lastMessageListed)
        assertNull(contexts[0].lastMessage)
        assertTrue(contexts[1].lastMessageListed)
        assertEquals("Dinner at 7", contexts[1].lastMessage?.text)
        assertEquals("agent", contexts[1].lastMessage?.addressedTo)
        assertFalse("a server before the field", contexts[2].lastMessageListed)
        val read = ProtocolJson.decodeFromString<ReadState>("""{"spaces":[{"ownerId":"me","lastMessage":null},
            {"ownerId":"smiths","chatUnread":1,"lastMessage":{"id":"m10","seq":10,"sender":{"kind":"agent","name":"Impo"},"kind":"image","text":"","createdAt":"2026-12-05T09:00:00Z"}},
            {"ownerId":"cedars"}]}""")
        assertEquals(listOf(true, true, false), read.spaces.map { it.lastMessageListed })
        assertEquals("image", read.spaces[1].lastMessage?.kind)
        assertEquals(1, read.spaces[1].chatUnread)
    }

    @Test fun theReadStateWinsOverTheContextListAndOnlyListedSpacesCount() {
        val contexts = listOf(OwnerContext("me", "personal", "Personal", lastMessage = null, lastMessageListed = true),
            OwnerContext("Smiths", "family", "Smiths", lastMessage = server("m9", 9, "2026-12-05T08:00:00Z"), lastMessageListed = true),
            OwnerContext("cedars", "family", "Cedars"),
            OwnerContext("oaks", "family", "Oaks", lastMessage = SpaceLastMessage(), lastMessageListed = true))
        val newer = server("m10", 10, "2026-12-05T09:00:00Z")
        val spaces = listOf(SpaceUnread("me"), SpaceUnread("smiths", lastMessage = newer, lastMessageListed = true))
        val listed = serverLastMessages(contexts, spaces)
        assertEquals(setOf(ShareSpaces.PERSONAL, "smiths"), listed.keys)
        assertNull("Personal has no message", listed[ShareSpaces.PERSONAL])
        assertEquals("the read state's", newer, listed["smiths"])
        assertTrue("a read state from an older server leaves the context list's",
            serverLastMessages(contexts, listOf(SpaceUnread("me"), SpaceUnread("smiths")))["smiths"]?.id == "m9")
    }

    @Test fun aSpaceWithoutTheFieldKeepsTheCacheAndNullShowsNothing() {
        assertEquals(SpaceRowMessage.Cached, spaceRowMessage(null))
        assertEquals("own messages alone never replace the cache rule", SpaceRowMessage.Cached,
            spaceRowMessage(SpaceMessageLook(pending = server("c1", 0, "2026-12-05T10:00:00Z"))))
        assertEquals(SpaceRowMessage.Empty, spaceRowMessage(SpaceMessageLook().withServer(null)))
        val shown = spaceRowMessage(SpaceMessageLook().withServer(server("m9", 9, "2026-12-05T08:00:00Z")))
        assertEquals(SpaceRowMessage.Shown(server("m9", 9, "2026-12-05T08:00:00Z"), own = false), shown)
    }

    @Test fun theOwnNewerMessageWinsUntilTheServerReachesIt() {
        val base = SpaceMessageLook().withServer(server("m9", 9, "2026-12-05T08:00:00Z"))
        val sending = server("client-1", 0, "2026-12-05T08:01:00Z", "On my way")
        val look = base.withOwn(OwnSpaceMessages(pending = sending))
        assertEquals(SpaceRowMessage.Shown(sending, own = true), spaceRowMessage(look))
        val laterMember = base.withServer(server("m10", 10, "2026-12-05T08:05:00Z", "Later")).withOwn(OwnSpaceMessages(pending = sending))
        assertFalse("someone's later message wins over an older unsent one", (spaceRowMessage(laterMember) as SpaceRowMessage.Shown).own)

        val accepted = server("m10", 10, "2026-12-05T08:01:00Z", "On my way")
        val justSent = look.withOwn(OwnSpaceMessages(accepted = accepted))
        assertEquals("just sent, the server's is still m9", SpaceRowMessage.Shown(accepted, own = true), spaceRowMessage(justSent))
        val rowGone = justSent.withOwn(OwnSpaceMessages())
        assertEquals("the accepted message stays after its row goes", accepted, rowGone.accepted)
        val reached = rowGone.withServer(server("m10", 10, "2026-12-05T08:01:02Z", "On my way"))
        assertNull("the server reached it", reached.accepted)
        assertFalse((spaceRowMessage(reached) as SpaceRowMessage.Shown).own)
        val passed = rowGone.withServer(server("m11", 11, "2026-12-05T08:02:00Z", "Reply"))
        assertEquals("m11", (spaceRowMessage(passed) as SpaceRowMessage.Shown).message.id)
        assertNull(passed.accepted)
    }

    @Test fun newerComparesSequencesThenTimesAndNeverTheSameMessage() {
        val a = server("a", 5, "2026-12-05T08:00:00Z")
        assertFalse(newerMessage(a, a.copy(seq = 1)))
        assertTrue(newerMessage(a, a.copy(id = "b", seq = 4, createdAt = "2026-12-05T09:00:00Z")))
        assertTrue("without a sequence, by time", newerMessage(a.copy(seq = 0), a.copy(id = "b", createdAt = "2026-12-05T07:59:00Z")))
        assertFalse(newerMessage(a.copy(seq = 0), a.copy(id = "b", createdAt = "2026-12-05T08:00:01Z")))
        assertTrue("an unknown time counts as newer", newerMessage(a.copy(seq = 0, createdAt = null), a.copy(id = "b")))
        assertTrue(newerMessage(a, null))
    }

    @Test fun theOpenChatGivesItsOwnPendingAndAcceptedMessages() {
        val me = MessageAuthor("Alice", self = true, kind = "member", userId = "alice")
        val sending = OutgoingMessage(OutgoingDelivery("alice/smiths", "c2", "**Bring** salad", phase = "sending", attempt = 1), "2026-12-05T08:03:00Z")
        val sent = OutgoingMessage(OutgoingDelivery("alice/smiths", "c1", "Hi all", phase = "accepted", serverMessageId = "m10"), "2026-12-05T08:01:00Z")
        val sticker = OutgoingMessage(OutgoingDelivery("alice/smiths", "c3", "👍", phase = "failed"), "2026-12-05T08:02:00Z", sticker = "thumbs")
        val photo = OutgoingMessage(OutgoingDelivery("alice/smiths", "c4", "", phase = "preparing"), "2026-12-05T08:00:00Z",
            files = listOf(DeliveredFile("f1", "a.jpg", "image/jpeg", 10)))
        val server = ConversationMessage("m10", "user", 10, "Hi all", "completed", "2026-12-05T08:01:01Z", author = me, clientMessageId = "c1")
        val own = ownSpaceMessages(ConversationState(messages = listOf(server), outgoing = listOf(photo, sent, sticker, sending)))
        assertEquals(SpaceLastMessage("m10", 10, kind = "text", text = "Hi all", createdAt = "2026-12-05T08:01:01Z"), own.accepted)
        assertEquals("the newest on its way, plain text", "Bring salad", own.pending?.text)
        assertEquals("c2", own.pending?.id)
        assertEquals("sticker", ownSpaceMessages(ConversationState(outgoing = listOf(sticker))).pending?.kind)
        assertEquals("image", ownSpaceMessages(ConversationState(outgoing = listOf(photo))).pending?.kind)
        assertEquals(OwnSpaceMessages(), ownSpaceMessages(ConversationState(messages = listOf(server))))
    }

    @Test fun aSavedVoiceMessageKeepsItsLabelBeforeHistoryArrives() {
        val scope = "alice/smiths"
        val entry = OutboxEntry(voice = savedVoice(), route = MainChatRoute.Members)
        fun preview(saved: OutboxEntry): OwnSpaceMessages {
            val restored = ProtocolJson.decodeFromString(OutboxEntry.serializer(), ProtocolJson.encodeToString(OutboxEntry.serializer(), saved))
            return ownSpaceMessages(ConversationState(outgoing = listOf(restored.outgoing(scope))))
        }
        val pending = requireNotNull(preview(entry).pending)
        assertEquals("voice", pending.kind)
        assertEquals("", pending.text)
        val posted = entry.copy(groupReceipt = GroupMessageReceipt("m1", 1, "Dinner at 7"))
        val accepted = requireNotNull(preview(posted).accepted)
        assertEquals("voice", accepted.kind)
        assertEquals("Dinner at 7", accepted.text)
        val asked = entry.copy(route = MainChatRoute.GroupAskAgent, receipt = MessageReceipt("m2", "run"), acceptedVoiceText = "Find **milk**")
        val question = requireNotNull(preview(asked).accepted)
        assertEquals("voice", question.kind)
        assertEquals("Find milk", question.text)
        assertEquals(ADDRESSED_TO_AGENT, question.addressedTo)
    }

    @Test fun theRowLineNamesTheSenderInAGroupOnly() {
        val words = { kind: String -> mapOf("image" to "Image", "call" to "Call")[kind] ?: "Message" }
        val line = { name: String, text: String -> "$name: $text" }
        val bob = SpaceRowMessage.Shown(server("m9", 9, "2026-12-05T08:00:00Z", "Dinner at 7"), own = false)
        assertEquals("Bob: Dinner at 7", bob.line(true, "alice", "You", words, line))
        assertEquals("Personal shows the words alone", "Dinner at 7", bob.line(false, "alice", "You", words, line))
        val mine = SpaceRowMessage.Shown(server("m9", 9, "2026-12-05T08:00:00Z", "Hi", LastMessageSender("person", "ALICE", "Alice")), own = false)
        assertEquals("You: Hi", mine.line(true, "alice", "You", words, line))
        val sending = SpaceRowMessage.Shown(SpaceLastMessage("c1", kind = "text", text = "On my way"), own = true)
        assertEquals("You: On my way", sending.line(true, null, "You", words, line))
        val agent = SpaceRowMessage.Shown(SpaceLastMessage("m11", 11, LastMessageSender("agent", null, "Impo"), "image"), own = false)
        assertEquals("a kind without text shows its word", "Impo: Image", agent.line(true, "alice", "You", words, line))
        assertEquals("Message", SpaceRowMessage.Shown(SpaceLastMessage("m", 1, LastMessageSender("person", "x", " "), "other"), false).line(true, "alice", "You", words, line))
    }

    @Test fun everyKindIsOneBracketedLineLikeWeChat() {
        val words = { kind: String -> mapOf("image" to "[Photo]", "voice" to "[Voice]", "file" to "[File]", "sticker" to "[Sticker]", "failed" to "[Reply failed]")[kind] ?: "[Message]" }
        assertEquals("[Voice] Dinner at 7", lastMessageLine("voice", "Dinner at 7", words))
        assertEquals("[Voice]", lastMessageLine("voice", "", words))
        assertEquals("[File] Quote.pdf, Notes.txt", lastMessageLine("file", "Quote.pdf, Notes.txt", words))
        assertEquals("the emoji stays out of the line", "[Sticker]", lastMessageLine("sticker", "🐱", words))
        assertEquals("[Reply failed]", lastMessageLine("failed", "", words))
        assertEquals("[Message]", lastMessageLine("text", " ", words))
        assertEquals("[Message]", lastMessageLine("a later kind", "", words))
        val file = DeliveredFile("f1", "Quote.pdf", "application/pdf", 3)
        val notes = DeliveredFile("f2", "Notes.txt", "text/plain", 3)
        assertEquals("file" to "Quote.pdf, Notes.txt", lastMessageContent(ConversationMessage("m1", "user", 1, "", "completed", "2026-12-18T10:00:00Z", parts = listOf(file.part(), notes.part()))))
        assertEquals("voice" to "Dinner at 7", lastMessageContent(ConversationMessage("m2", "user", 2, "Dinner at 7", "completed", "2026-12-18T10:00:00Z", spoken = true)))
        assertEquals("failed" to "", lastMessageContent(ConversationMessage("m3", "assistant", 3, "", "failed", "2026-12-18T10:00:00Z")))
        assertEquals("stopped" to "", lastMessageContent(ConversationMessage("m4", "assistant", 4, "", "cancelled", "2026-12-18T10:00:00Z")))
    }

    @Test fun ownTextIsPlainLikeTheServers() {
        assertEquals("Plan Buy milk and eggs bread", lastMessageText("## Plan\n**Buy** milk and [eggs](https://example.com)\n\n- `bread`"))
        assertEquals("the words after a reply quote", "Sounds good", lastMessageText("> Dinner at 7?\n\nSounds good"))
        assertEquals("a quote alone shows the quote", "Dinner at 7?", lastMessageText("> Dinner at **7**?\n\n"))
        assertEquals("Impo's own quote stays", "Dinner at 7? Sounds good", lastMessageText("> Dinner at 7?\n\nSounds good", person = false))
        assertEquals(160, lastMessageText("a".repeat(400)).length)
        assertEquals(160, lastMessageText("😀".repeat(200)).codePointCount(0, lastMessageText("😀".repeat(200)).length))
    }

    @Test fun theKeptSpacesKeepTheLookThroughAColdStartAndDropALeftGroup() {
        val kept = KeptSpaces(contexts = listOf(OwnerContext("Alice-Id", "personal", "Personal"), OwnerContext("smiths", "family", "Smiths")))
            .withServerMessages(mapOf(ShareSpaces.PERSONAL to null, "smiths" to server("m9", 9, "2026-12-05T08:00:00Z")))
            .withOwnMessages("smiths", OwnSpaceMessages(pending = server("c1", 0, "2026-12-05T08:01:00Z")))
        val restored = ProtocolJson.decodeFromString<KeptSpaces>(ProtocolJson.encodeToString(KeptSpaces.serializer(), kept))
        assertEquals(kept, restored)
        assertEquals("a listed null survives the device copy", SpaceRowMessage.Empty, spaceRowMessage(restored.messages[ShareSpaces.PERSONAL]))
        assertEquals("Alice-Id", restored.readerId)
        val left = restored.withContexts(listOf(OwnerContext("Alice-Id", "personal", "Personal")))
        assertEquals(setOf(ShareSpaces.PERSONAL), left.messages.keys)
        assertSame("nothing new changes nothing", kept, kept.withServerMessages(emptyMap()))
        assertSame(kept, kept.withOwnMessages("cedars", OwnSpaceMessages()))
    }
}

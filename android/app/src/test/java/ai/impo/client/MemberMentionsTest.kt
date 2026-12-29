package ai.impo.client

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class MemberMentionsTest {
    private val fixture = "contracts/fixtures/main-chat-mentions.json"

    private fun root(): JsonObject {
        val dir = generateSequence(File(checkNotNull(System.getProperty("user.dir")))) { it.parentFile }.first { File(it, fixture).isFile }
        return Json.parseToJsonElement(File(dir, fixture).readText()).jsonObject
    }

    private fun JsonObject.strings(key: String) = getValue(key).jsonArray.map { it.jsonPrimitive.content }

    @Test fun everyFixtureCase() {
        val root = root()
        val members = root.strings("members")
        val choices = root.getValue("choices").jsonArray.map { it.jsonObject }
        val ranges = root.getValue("ranges").jsonArray.map { it.jsonObject }
        val sent = root.getValue("sent").jsonArray.map { it.jsonObject }
        assertFalse(choices.isEmpty() || ranges.isEmpty() || sent.isEmpty())
        for (item in choices) {
            val query = item.getValue("query").jsonPrimitive.content
            assertEquals("choices for \"$query\"", item.strings("expect"), MainChatMentions.memberChoices(members, query) { it })
        }
        for (item in ranges) {
            val text = item.getValue("text").jsonPrimitive.content
            val expect = item.getValue("expect").jsonArray.map { pair -> pair.jsonArray.map { it.jsonPrimitive.int } }
            val found = MainChatMentions.mentionRanges(text, item.strings("names")).map { listOf(it.start, it.end) }
            assertEquals("ranges in \"$text\"", expect, found)
        }
        for (item in sent) {
            val text = item.getValue("text").jsonPrimitive.content
            val picked = item.getValue("picked").jsonArray.map { it.jsonObject }.map {
                MemberMention(it.getValue("userId").jsonPrimitive.content, it.getValue("name").jsonPrimitive.content)
            }
            assertEquals("sent from \"$text\"", item.strings("expect"), MainChatMentions.sentMentions(text, picked))
        }
    }

    @Test fun aNameSplitsIntoWordsAtEveryUnicodeSpace() {
        val members = listOf("Kalee", "Ana\u1680Lee", "Bo\u3000Lee", "Cy\u00A0Lee", "Di\u2028Lee", "Ed\uFEFFLee", "Fy\tLee")
        assertEquals(members.drop(1) + "Kalee", MainChatMentions.memberChoices(members, "lee") { it })
    }

    @Test fun aRangeIsAStringRangeOfTheText() {
        val text = "😀@Bob!"
        val range = MainChatMentions.mentionRanges(text, listOf("Bob")).single()
        assertEquals("@Bob", text.substring(range.start, range.end))
    }

    @Test fun aMessageDecodesItsMentionsAndOlderOnesHaveNone() {
        val message = ProtocolJson.decodeFromString<ConversationMessage>("""{"id":"m1","role":"user","sequence":3,"text":"@Ana @Lee hi","status":"completed",
            "author":{"name":"Ana","self":false,"kind":"member","userId":"a"},
            "mentions":[{"userId":"a","name":"Ana","self":false},{"userId":"l","name":"Lee","self":true}]}""")
        assertEquals(listOf(MessageMention("a", "Ana", false), MessageMention("l", "Lee", true)), message.mentions)
        assertTrue("someone else's message that names the reader", message.mentionsReader)
        assertFalse("the reader's own message never marks", message.copy(author = message.author?.copy(self = true)).mentionsReader)
        val older = ProtocolJson.decodeFromString<ConversationMessage>("""{"id":"m2","role":"user","sequence":4,"text":"@Ana hi","status":"completed"}""")
        assertEquals("a message from before mentions shows its text as written", emptyList<MessageMention>(), older.mentions)
        assertFalse(older.mentionsReader)
    }

    @Test fun aSendCarriesMentionsOnlyWhenThereAreSome() {
        val plain = ProtocolJson.encodeToJsonElement(MessageCommand.serializer(), MessageCommand("c1", "@Ana hi")).jsonObject
        assertFalse("released clients and older servers see no new field", "mentions" in plain)
        val named = ProtocolJson.encodeToJsonElement(MessageCommand.serializer(), MessageCommand("c2", "@Ana hi", mentions = listOf("a"))).jsonObject
        assertEquals(listOf("a"), named.getValue("mentions").jsonArray.map { it.jsonPrimitive.contentOrNull })
        assertEquals("the words stay plain text", "@Ana hi", named.getValue("text").jsonPrimitive.content)
        assertThrows(IllegalArgumentException::class.java) { MessageCommand("c3", "😀", sticker = "impo/wave", mentions = listOf("a")) }
    }

    @Test fun longPressingAPictureAddsTheName() {
        assertEquals("@Ana ", MainChatMentions.inserting("", "Ana"))
        assertEquals("hi @Ana ", MainChatMentions.inserting("hi", "Ana"))
        assertEquals("hi @Ana ", MainChatMentions.inserting("hi ", "Ana"))
        assertEquals("a lone @ becomes the mention", "hi @Ana ", MainChatMentions.inserting("hi @", "Ana"))
        assertEquals("a finished name stays", "@Lee @Ana ", MainChatMentions.inserting("@Lee", "Ana"))
    }

    @Test fun theMentionedButtonLeadsToTheOldestUnseenMention() {
        data class Row(val id: String, val sequence: Int?, val me: Boolean)
        val rows = listOf(Row("a", 4, true), Row("b", 6, false), Row("c", 7, true), Row("d", 9, true), Row("e", null, true))
        fun target(lastRead: Int?, seen: Set<String> = emptySet()) =
            MainChatMentions.unreadMention(rows, lastRead, seen, { it.id }, { it.sequence }, { it.me })?.id
        assertEquals("read messages and messages that do not mention the reader are skipped", "c", target(5))
        assertEquals("a mention once on screen is done", "d", target(5, setOf("c")))
        assertNull(target(5, setOf("c", "d")))
        assertNull("nothing was unread when the chat opened", target(Int.MAX_VALUE))
        assertNull("the read position is not known yet", target(null))
    }

    @Test fun aRowShowsAMentionFirstThenItsDraft() {
        assertEquals(GroupRowPreview.Mentioned, GroupRowPreview.of(mentioned = true, draft = "see you"))
        assertEquals(GroupRowPreview.Draft("see you"), GroupRowPreview.of(mentioned = false, draft = "\n  see you\nlater"))
        assertEquals("a quoted line is not the draft", GroupRowPreview.Draft("ok"), GroupRowPreview.of(mentioned = false, draft = "> Bob said\n\nok"))
        assertEquals("an empty draft is no draft", GroupRowPreview.Message, GroupRowPreview.of(mentioned = false, draft = " \n "))
        assertEquals(GroupRowPreview.Message, GroupRowPreview.of(mentioned = false, draft = null))
    }

    @Test fun aMuteShowsAtOnceAndGoesWhenTheServerAgrees() {
        val read = ReadState(spaces = listOf(SpaceUnread("personal", 1), SpaceUnread("Family-A", 3)))
        val shown = read.muting(mapOf("family-a" to true))
        assertEquals(listOf(false, true), shown.spaces.map { it.muted })
        assertTrue(groupMuted("FAMILY-A", emptyMap(), shown.spaces, null))
        assertTrue("an override wins over a server answer from before it", groupMuted("family-a", mapOf("family-a" to true), read.spaces, null))
        assertEquals("the server has not said it yet", mapOf("family-a" to true), mapOf("family-a" to true).unconfirmedBy(read))
        assertEquals("the server agrees", emptyMap<String, Boolean>(), mapOf("family-a" to true).unconfirmedBy(shown))
        val decoded = ProtocolJson.decodeFromString<ReadState>("""{"spaces":[{"ownerId":"g","chatUnread":2,"muted":true,"mentioned":true}]}""")
        assertTrue(decoded.spaces.single().muted && decoded.spaces.single().mentioned)
        assertFalse("a server from before mute", ProtocolJson.decodeFromString<ReadState>("""{"spaces":[{"ownerId":"g"}]}""").spaces.single().muted)
    }
}

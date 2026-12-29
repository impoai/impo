package ai.impo.client

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.*
import org.junit.Test

class ForwardRulesTest {
    private fun text(id: String, words: String, by: String = "Li", files: List<String> = emptyList(), placed: Boolean = true) =
        ForwardRules.Item(id, ForwardRules.Kind.Message, words, by, files, files.map { "$it.jpg" }, placed)
    private fun record(id: String, words: String = "Call") = ForwardRules.Item(id, ForwardRules.Kind.Record, words, "", placed = true)
    private fun sticker(id: String, sticker: String, emoji: String, by: String = "Li") = ForwardRules.Item(id, ForwardRules.Kind.Sticker(sticker), emoji, by, placed = true)
    private val line: (String, String) -> String = { author, words -> "$author: $words" }

    @Test fun onlyPlacedMessagesAndStickersCanBeSelected() {
        assertTrue(text("a", "Hello").isSelectable)
        assertTrue(sticker("s", "impo-wave", "👋").isSelectable)
        assertTrue("a photo without words", text("p", "", files = listOf("photo")).isSelectable)
        assertFalse("nothing to send", text("e", "  \n").isSelectable)
        assertFalse(text("q", "Still sending", placed = false).isSelectable)
        assertFalse(record("r", "Li joined").isSelectable)
    }

    @Test fun selectionStartsWithThePressedMessageAndStopsAtThirty() {
        var selection = ForwardRules.Selection()
        assertEquals("nothing is chosen outside selection mode", ForwardRules.Change.Refused, selection.toggle(text("a", "A")).second)
        selection = selection.start(text("a", "A"))
        assertTrue(selection.isActive)
        assertEquals(listOf("a"), selection.ids)
        fun toggle(item: ForwardRules.Item): ForwardRules.Change = selection.toggle(item).let { (next, change) -> selection = next; change }
        assertEquals(ForwardRules.Change.Removed, toggle(text("a", "A")))
        assertEquals(ForwardRules.Change.Refused, toggle(record("r")))
        repeat(ForwardRules.MAX_MESSAGES) { assertEquals(ForwardRules.Change.Added, toggle(text("m$it", "$it"))) }
        assertEquals(ForwardRules.Change.Full, toggle(text("over", "31st")))
        assertEquals(30, selection.ids.size)
        assertEquals(ForwardRules.Change.Removed, toggle(text("m3", "3")))
        assertEquals(ForwardRules.Change.Added, toggle(text("over", "31st")))
        selection = selection.keep(setOf("m0", "over"))
        assertEquals("a deleted or hidden message leaves the selection", listOf("m0", "over"), selection.ids)
        assertTrue("m0" in selection)
        selection = selection.end()
        assertFalse(selection.isActive)
        assertTrue(selection.ids.isEmpty())

        val unplaced = ForwardRules.Selection().start(text("x", "sending", placed = false))
        assertTrue(unplaced.isActive)
        assertTrue(unplaced.ids.isEmpty())
    }

    @Test fun deleteNeedsEverySelectedMessageToBeDeletable() {
        val mine = setOf("a", "b")
        assertTrue(ForwardRules.canDelete(listOf("a", "b"), mine::contains))
        assertFalse(ForwardRules.canDelete(listOf("a", "c"), mine::contains))
        assertFalse(ForwardRules.canDelete(emptyList(), mine::contains))
    }

    @Test fun forwardKeepsTheConversationOrderNotTheTapOrder() {
        val conversation = listOf(text("1", "first"), record("2"), text("3", "third"), text("4", "fourth", placed = false), text("5", "fifth"))
        assertEquals(listOf("1", "3", "5"), ForwardRules.ordered(listOf("5", "1", "2", "4", "3", "gone"), conversation).map { it.id })
    }

    @Test fun outgoingMessagesCarryWordsStickersAndUploadsWithStableIds() {
        val items = listOf(text("1", "  Dinner at 7  ", files = listOf("a1")), sticker("2", "impo-heart", "❤️"), text("3", "", files = (1..9).map { "f$it" }),
            record("4"))
        val batch = "4F6C0B4E-0000-4000-8000-000000000001"
        val outgoing = ForwardRules.outgoing(items, batch)
        assertEquals((0..2).map { "forward-4f6c0b4e-0000-4000-8000-000000000001-$it" }, outgoing.map { it.clientMessageId })
        assertEquals("a retry repeats the same ids", outgoing, ForwardRules.outgoing(items, batch))
        assertEquals("Dinner at 7", outgoing[0].text)
        assertEquals(listOf("a1"), outgoing[0].attachmentIds)
        assertNull(outgoing[0].sticker)
        assertEquals("impo-heart", outgoing[1].sticker)
        assertEquals("a sticker keeps its emoji for this device", "❤️", outgoing[1].text)
        assertTrue(outgoing[1].attachmentIds.isEmpty())
        assertEquals("", outgoing[2].text)
        assertEquals(ForwardRules.MAX_COMPOSER_FILES, outgoing[2].attachmentIds.size)
        val long = "字".repeat(ForwardRules.TEXT_LIMIT + 5)
        assertEquals(ForwardRules.TEXT_LIMIT, ForwardRules.outgoing(listOf(text("l", long)), batch)[0].text.length)
        val emoji = "😀".repeat(ForwardRules.TEXT_LIMIT)
        assertFalse("a clipped text never ends in half a character",
            Character.isHighSurrogate(ForwardRules.outgoing(listOf(text("e", "a$emoji")), batch)[0].text.last()))
    }

    @Test fun uploadIdsComeOnlyFromUploads() {
        assertEquals("4f6c0b4e-0000-4000-8000-000000000001", ForwardRules.attachmentId("upload_4F6C0B4E-0000-4000-8000-000000000001"))
        assertNull(ForwardRules.attachmentId("bind_artifact_abc"))
        assertNull(ForwardRules.attachmentId("upload_not-a-uuid"))
        assertNull(ForwardRules.attachmentId("upload_1-1-1-1-1"))
    }

    @Test fun oneMessageQuotesItsWordsAndSeveralQuoteNamedLines() {
        assertEquals("Dinner at 7\nat the usual place", ForwardRules.quote(listOf(text("1", "  Dinner at 7\nat the usual place ")), line = line))
        val several = listOf(text("1", "Dinner at 7\n\nat the usual  place", by = "Li"), text("2", "", by = "Wen", files = listOf("menu")),
            sticker("3", "impo-ok", "👌", by = "Impo"))
        assertEquals("Li: Dinner at 7 at the usual place\nWen: menu.jpg\nImpo: 👌", ForwardRules.quote(several, line = line))
    }

    @Test fun theQuoteIsTrimmedToTheLimit() {
        val one = ForwardRules.quote(listOf(text("1", "a".repeat(2000))), line = line)
        assertEquals(ForwardRules.QUOTE_LIMIT, one.length)
        assertTrue(one.endsWith("…"))
        val many = ForwardRules.quote((0 until 30).map { text("$it", "b".repeat(80)) }, line = line)
        assertEquals(ForwardRules.QUOTE_LIMIT, many.length)
        assertEquals("sh…", ForwardRules.quote(listOf(text("1", "short")), limit = 3, line = line))
    }

    @Test fun composerTakesAtMostEightFilesAndCountsTheRest() {
        val items = listOf(text("1", "", files = listOf("a", "b", "c")), text("2", "", files = listOf("d", "e", "f", "g", "h", "i")), text("3", "", files = listOf("a")))
        val all = ForwardRules.composerFiles(items)
        assertEquals(listOf("a", "b", "c", "d", "e", "f", "g", "h"), all.ids)
        assertEquals("the same upload counts once", 1, all.dropped)
        val after = ForwardRules.composerFiles(items, existing = 6)
        assertEquals(listOf("a", "b"), after.ids)
        assertEquals(7, after.dropped)
        assertEquals(ForwardRules.ComposerFiles(emptyList(), 0), ForwardRules.composerFiles(listOf(text("1", "words"))))
    }

    @Test fun copyAttachmentsNamesTheSourceSpaceAndReadsTheCopiesInOrder(): Unit = runBlocking {
        MockWebServer().use { server ->
            val client = ImpoClient(server.url("/").toString(), StaticTokenProvider("token", "alice"), true)
            server.enqueue(MockResponse().setBody("""{"copies":[
                {"sourceId":"a1","attachment":{"id":"c1","userId":"group-2","name":"IMG_0.jpg","mediaType":"image/jpeg","sizeBytes":2048,"sha256":"${"a".repeat(64)}","status":"ready","createdAt":"2026-12-12T08:00:00.000Z","preview":{"fileId":"upload_p1","width":640,"height":480}}},
                {"sourceId":"a2","attachment":{"id":"c2","userId":"group-2","name":"IMG_1.jpg","mediaType":"image/jpeg","sizeBytes":2048,"sha256":"${"a".repeat(64)}","status":"ready","createdAt":"2026-12-12T08:00:00.000Z"}}]}"""))
            val copies = client.forOwner("group-2").copyAttachments(listOf("a1", "a2"), from = "group-1")
            val request = server.takeRequest()
            assertEquals("POST", request.method)
            assertEquals("/api/v1/attachments/copies", request.path)
            assertEquals("group-2", request.getHeader(OWNER_HEADER))
            val body = ProtocolJson.parseToJsonElement(request.body.readUtf8()).jsonObject
            assertEquals(JsonPrimitive("group-1"), body["from"])
            assertEquals(JsonArray(listOf(JsonPrimitive("a1"), JsonPrimitive("a2"))), body["attachmentIds"])
            assertEquals(listOf("a1", "a2"), copies.map { it.sourceId })
            assertEquals(listOf("c1", "c2"), copies.map { it.attachment.id })
            assertEquals("upload_p1", copies[0].attachment.preview?.fileId)
            assertNull(copies[1].attachment.preview)
            assertEquals("upload_c1", copies[0].attachment.deliveredFile.fileId)

            server.enqueue(MockResponse().setBody("""{"copies":[{"sourceId":"a1","attachment":{"id":"c3","name":"a.pdf","mediaType":"application/pdf","sizeBytes":9,"status":"ready"}}]}"""))
            client.copyAttachments(listOf("a1"), from = null)
            val personal = server.takeRequest()
            assertNull(personal.getHeader(OWNER_HEADER))
            assertEquals(setOf("attachmentIds"), ProtocolJson.parseToJsonElement(personal.body.readUtf8()).jsonObject.keys)

            server.enqueue(MockResponse().setBody("""{"copies":[]}"""))
            assertThrows(ProtocolException::class.java) { runBlocking { client.copyAttachments(listOf("a1"), from = null) } }
            server.takeRequest()
        }
    }

    @Test fun groupPictureTravelsAsStickerAndBackgroundAndNullClearsIt(): Unit = runBlocking {
        MockWebServer().use { server ->
            val client = ImpoClient(server.url("/").toString(), StaticTokenProvider("token", "alice"), true).forOwner("group-1")
            val family = """{"id":"group-1","name":"Cedar","role":"member","owner":{"userId":"u1","name":"Ann"}"""
            server.enqueue(MockResponse().setBody("""{"family":$family,"picture":{"sticker":"impo/hello","background":"teal"}}}"""))
            assertEquals(GroupPicture("impo/hello", "teal"), client.setGroupPicture(GroupPicture("impo/hello", "teal")).picture)
            val set = server.takeRequest()
            assertEquals("PATCH", set.method)
            assertEquals("/api/v1/family", set.path)
            assertEquals("group-1", set.getHeader(OWNER_HEADER))
            assertEquals("""{"picture":{"sticker":"impo/hello","background":"teal"}}""", set.body.readUtf8())
            server.enqueue(MockResponse().setBody("""{"family":$family,"picture":null}}"""))
            assertNull(client.setGroupPicture(null).picture)
            assertEquals(JsonNull, ProtocolJson.parseToJsonElement(server.takeRequest().body.readUtf8()).jsonObject["picture"])
        }
    }

    @Test fun aMalformedPictureNeverFailsTheGroupOrTheContextList() {
        val listed = ProtocolJson.decodeFromString(ContextsResponse.serializer(), """{"contexts":[
            {"ownerId":"u1","kind":"personal","name":"Me"},
            {"ownerId":"G1","kind":"family","name":"Cedar","picture":{"sticker":"impo/hello","background":"pink"}},
            {"ownerId":"g2","kind":"family","name":"Pine","picture":"oops"},
            {"ownerId":"g3","kind":"family","name":"Oak","picture":{"sticker":7}},
            {"ownerId":"g4","kind":"family","name":"Elm","picture":null}]}""").contexts
        assertEquals(listOf(null, GroupPicture("impo/hello", "pink"), null, null, null), listed.map { it.picture })
        val kept = KeptSpaces().withContexts(listed)
        assertEquals(GroupPicture("impo/hello", "pink"), kept.family("g1")?.picture)
        assertEquals(SwitchPicture.Sticker(GroupPicture("impo/hello", "pink")), switchLabel("g1", null, kept.withFamily("g1", "Cedar", listOf(LookPerson("Ann")))).picture)
        assertEquals("a rename keeps the picture", GroupPicture("impo/hello", "pink"), kept.withFamily("g1", "Cedar & co").family("g1")?.picture)
        val cleared = kept.withContexts(listed.map { if (it.ownerId == "G1") it.copy(picture = null) else it })
        assertNull(cleared.family("g1")?.picture)
        assertEquals(SwitchPicture.Faces(listOf(LookPerson("Ann"))), switchLabel("g1", null, cleared.withFamily("g1", "Cedar", listOf(LookPerson("Ann")))).picture)
        val stored = ProtocolJson.decodeFromString(KeptSpaces.serializer(), ProtocolJson.encodeToString(KeptSpaces.serializer(), kept))
        assertEquals("a cold start draws the kept picture", GroupPicture("impo/hello", "pink"), stored.family("g1")?.picture)
    }
}

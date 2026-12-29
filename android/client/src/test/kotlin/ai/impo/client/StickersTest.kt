package ai.impo.client

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.jsonObject
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okio.Buffer
import org.junit.Assert.*
import org.junit.Test
import java.util.Base64
import java.util.concurrent.TimeUnit

class StickersTest {
    private val payload = """{"v":"5.7.4","fr":60,"w":512,"h":512,"layers":[]}""".toByteArray()
    private val plain = Base64.getDecoder().decode("H4sIAAAAAAAC/6tWKlOyUjLVM9czUdJRSitSsjIz0FEqV7IyNTTSUcqA0jmJlalFxUpW0bG1AP+IRlYxAAAA")
    private val named = Base64.getDecoder().decode("H4sICAAAAAAC/3guanNvbgCrVipTslIy1TPXM1HSUUorUrIyM9BRKleyMjU00lHKgNI5iZWpRcVKVtGxtQD/iEZWMQAAAA==")
    private val made = "made/0123456789abcdef01234567"

    private fun sticker(id: String, emoji: String = "x") = StickerCatalog.Sticker(id, emoji, id, "tgs", "$id.tgs", "", 0)

    @Test fun tgsFilesUnzipToTheirLottieJson() {
        assertArrayEquals(payload, StickerRules.lottieJson(plain))
        assertArrayEquals(payload, StickerRules.lottieJson(named))
        assertThrows(StickerRules.FileException::class.java) { StickerRules.lottieJson(payload) }
        assertThrows(StickerRules.FileException::class.java) { StickerRules.lottieJson(plain.copyOf(plain.size - 12)) }
        val wrongSize = plain.copyOf().also { it[it.size - 4] = (it[it.size - 4].toInt() xor 1).toByte() }
        assertThrows(StickerRules.FileException::class.java) { StickerRules.lottieJson(wrongSize) }
    }

    @Test fun aKeptFileMustMatchItsCatalogHash() {
        val smile = StickerCatalog.Sticker("noto/1f600", "😀", "smile", "tgs", "noto/1f600.tgs",
            "583D22106EB12F66592DF12756EC261C09FE24169E02D6267114A57BF04E9B37", plain.size)
        assertTrue(StickerRules.matches(plain, smile))
        assertFalse(StickerRules.matches(named, smile))
    }

    @Test fun catalogParsesIndexesAndPointsAtHttpsFiles() {
        val catalog = StickerCatalog.parse("""{"version":1,"base":"https://impo.ai/stickers/v1/","credit":"Animated emoji: Noto","source":"https://x","extra":1,"packs":[{"id":"noto-smileys","title":"Smileys","stickers":[{"id":"noto/1f600","emoji":"😀","name":"smile","format":"tgs","file":"noto/1f600.tgs","sha256":"aa","bytes":3},{"id":"noto/1f601","emoji":"😁","name":"grin","format":"tgs","file":"http://evil.test/x.tgs","sha256":"bb","bytes":4}]}]}""")
        val index = catalog.index()
        assertEquals("😀", index["noto/1f600"]?.emoji)
        assertEquals("https://impo.ai/stickers/v1/noto/1f600.tgs", catalog.url(index.getValue("noto/1f600")))
        assertNull(catalog.url(index.getValue("noto/1f601")))
        assertEquals("Animated emoji: Noto", catalog.credit)
    }

    @Test fun recentKeepsTheNewestFirstOnceAndAtMostTwenty() {
        var recent = emptyList<String>()
        for (number in 1..25) recent = StickerRules.recent(recent, "s$number")
        assertEquals(StickerRules.RECENT_LIMIT, recent.size)
        assertEquals("s25", recent.first())
        recent = StickerRules.recent(recent, "s10")
        assertEquals(listOf("s10", "s25"), recent.take(2))
        assertEquals(1, recent.count { it == "s10" })
        assertEquals(listOf("s10"), StickerRules.shownRecent(recent, mapOf("s10" to sticker("s10"))).map { it.id })
    }

    @Test fun tabsTargetTheirShelfTitleAndTheFirstVisibleItemPicksTheTab() {
        val catalog = StickerCatalog(1, "https://impo.ai/stickers/v1/", "credit", null, listOf(
            StickerCatalog.Pack("impo", "Impo", listOf(sticker("impo/a"), sticker("impo/b"))),
            StickerCatalog.Pack("noto-food", "Food", listOf(sticker("noto/1"), sticker("noto/2"), sticker("noto/3"))),
        ))
        val empty = StickerShelves.of(catalog, recent = listOf("gone"), saved = emptyList())
        assertEquals("Recent is left out without a sticker it can show; Made is always there",
            listOf("made", "impo", "noto-food"), empty.shelves.map { it.id })
        val shelves = StickerShelves.of(catalog, recent = listOf("noto/2", made, "gone"), saved = listOf(sticker(made)))
        assertEquals(listOf("recent", "made", "impo", "noto-food"), shelves.shelves.map { it.id })
        assertEquals(listOf("noto/2", made), shelves.shelves[0].stickers.map { it.id })
        assertEquals(0, shelves.titleIndex("recent"))
        assertEquals(3, shelves.titleIndex("made"))
        assertEquals(5, shelves.titleIndex("impo"))
        assertEquals(8, shelves.titleIndex("noto-food"))
        assertNull(shelves.titleIndex("noto-travel"))
        assertEquals(12, shelves.itemCount)
        assertEquals("recent", shelves.shelfAt(2))
        assertEquals("made", shelves.shelfAt(4))
        assertEquals("impo", shelves.shelfAt(7))
        assertEquals("noto-food", shelves.shelfAt(8))
        assertEquals("the credit after the grid belongs to the last shelf", "noto-food", shelves.shelfAt(12))
        for (shelf in shelves.shelves) assertEquals(shelf.id, shelves.shelfAt(shelves.titleIndex(shelf.id)!!))
    }

    @Test fun theGroupPicturePickerShowsMyStickersBeforeThePacksAndNoRecent() {
        val catalog = StickerCatalog(1, "https://impo.ai/stickers/v1/", "credit", null, listOf(
            StickerCatalog.Pack("impo", "Impo", listOf(sticker("impo/a"))),
        ))
        assertEquals(listOf("impo"), StickerShelves.choosing(catalog, saved = emptyList()).shelves.map { it.id })
        val shelves = StickerShelves.choosing(catalog, saved = listOf(sticker(made), sticker("impo/a")))
        assertEquals(listOf("made", "impo"), shelves.shelves.map { it.id })
        assertEquals(listOf(made, "impo/a"), shelves.shelves[0].stickers.map { it.id })
        assertEquals(3, shelves.titleIndex("impo"))
    }

    @Test fun onlyMadeStickerLinksAreRead() {
        assertEquals(made, StickerRules.linkedSticker("ai.impo://sticker/$made"))
        assertNull(StickerRules.linkedSticker("ai.impo://sticker/impo/hello"))
        assertNull(StickerRules.linkedSticker("ai.impo://sticker/made/0123456789ABCDEF01234567"))
        assertNull(StickerRules.linkedSticker("https://impo.ai/sticker/$made"))
        assertTrue(StickerRules.isMade(made))
        assertFalse(StickerRules.isMade("$made/x"))
    }

    @Test fun madeStickerLinksPlayWhereverTheModelPutsThem() {
        val link = "[Boba cat](ai.impo://sticker/$made)"
        val sticker = FamilyReplyPiece.Sticker("Boba cat", made)
        assertEquals(listOf(FamilyReplyPiece.Text("Here it is."), sticker), familyReplyPieces("Here it is.\n$link"))
        assertEquals("a link in a sentence keeps its label and plays after the line",
            listOf(FamilyReplyPiece.Text("做好了：Boba cat，喜欢吗？"), sticker), familyReplyPieces("做好了：$link，喜欢吗？"))
        assertEquals("image syntax, a bullet and emphasis are only the link; the same sticker plays once",
            listOf(sticker), familyReplyPieces("!$link\n\n- **$link** 🎉"))
        assertEquals("a code block stays text", 1, familyReplyPieces("```\n$link\n```").size)
        assertEquals(listOf(FamilyReplyPiece.Text("[Not made](ai.impo://sticker/impo/cat)")), familyReplyPieces("[Not made](ai.impo://sticker/impo/cat)"))
    }

    @Test fun historyCarriesAMembersStickerOnlyOnUserMessages() {
        val member = ProtocolJson.decodeFromString(ConversationMessage.serializer(),
            """{"id":"m1","role":"user","sequence":3,"text":"😀","status":"completed","parts":[{"type":"text","text":"😀"}],"sticker":"noto/1f600"}""")
        assertEquals("noto/1f600", member.shownSticker)
        val reply = ProtocolJson.decodeFromString(ConversationMessage.serializer(),
            """{"id":"m2","role":"assistant","sequence":4,"text":"hi","status":"completed","sticker":"noto/1f600"}""")
        assertNull(reply.shownSticker)
    }

    @Test fun aStickerGoesAloneToTheGroupAndShowsBeforeItIsConfirmed() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setResponseCode(201).setBody("""{"messageId":"saved","sequence":5,"text":"😀"}"""))
            server.enqueue(MockResponse().setBody("""{"conversationId":"main","messages":[],"activeSubmissions":[],"hasMore":false,"nextAfterSequence":0,"nextBeforeSequence":0}"""))
            val client = ImpoClient(server.url("/").toString(), StaticTokenProvider("token", "alice"), true, owner = "group")
            val session = ConversationSession(client, "alice", store = MemoryConversationOutboxStore(), scope = scope)
            try {
                session.send("😀", route = MainChatRoute.Members, sticker = "noto/1f600")
                val post = requireNotNull(server.takeRequest(1, TimeUnit.SECONDS))
                assertEquals("/api/v1/family/main-chat/messages", post.path)
                val body = ProtocolJson.parseToJsonElement(post.body.readUtf8()).jsonObject
                assertEquals(setOf("clientMessageId", "sticker"), body.keys)
                assertEquals("noto/1f600", session.state.value.messages.single().shownSticker)
                assertEquals("noto/1f600", session.state.value.outgoing.single().sticker)
            } finally {
                session.close()
                scope.cancel()
            }
        }
    }

    @Test fun madeStickerFilesMustMatchTheirTag() = runBlocking {
        MockWebServer().use { server ->
            val tag = StickerRules.sha256(plain)
            server.enqueue(MockResponse().setHeader("ETag", "\"$tag\"").setBody(Buffer().write(plain)))
            server.enqueue(MockResponse().setHeader("ETag", "\"$tag\"").setBody(Buffer().write(named)))
            server.enqueue(MockResponse().setBody("""{"stickers":[{"id":"$made","emoji":"🐱","title":"Boba cat","sha256":"$tag","bytes":${plain.size},"addedAt":"2026-12-03T00:00:00Z"},{"id":"noto/1f600","emoji":"😀","title":"Grinning","addedAt":"2026-12-02T00:00:00Z"}],"limit":300}"""))
            server.enqueue(MockResponse().setBody("""{"status":"saved"}"""))
            server.enqueue(MockResponse().setResponseCode(409).setBody("""{"error":{"code":"sticker_list_full","message":"full","retryable":false}}"""))
            server.enqueue(MockResponse().setBody("""{"status":"removed"}"""))
            val client = ImpoClient(server.url("/").toString(), StaticTokenProvider("token", "alice"), true, owner = "group")
            assertArrayEquals(plain, client.madeStickerFile(made))
            assertEquals("/api/v1/stickers/made/0123456789abcdef01234567/file", server.takeRequest().path)
            assertThrows(ProtocolException::class.java) { runBlocking { client.madeStickerFile(made) } }
            server.takeRequest()
            val list = client.savedStickers()
            assertEquals(listOf("Boba cat", "Grinning"), list.stickers.map { it.title })
            assertEquals(300, list.limit)
            assertNull(list.stickers[1].sha256)
            assertEquals("/api/v1/stickers/saved", server.takeRequest().path)
            client.saveSticker("noto/1f600")
            val put = server.takeRequest()
            assertEquals("PUT", put.method)
            assertEquals("/api/v1/stickers/saved/noto/1f600", put.path)
            val full = assertThrows(ApiException::class.java) { runBlocking { client.saveSticker(made) } }
            assertEquals("sticker_list_full", full.code)
            assertEquals("/api/v1/stickers/saved/made/0123456789abcdef01234567", server.takeRequest().path)
            client.removeSavedSticker(made)
            val delete = server.takeRequest()
            assertEquals("DELETE", delete.method)
            assertEquals("/api/v1/stickers/saved/made/0123456789abcdef01234567", delete.path)
        }
    }
}

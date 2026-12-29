package ai.impo.client

import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okio.Buffer
import org.junit.Assert.*
import org.junit.Test
import java.nio.file.Files

/** Pictures on Moments cards (contracts/moments.md, The post, Card version 5 and The image file). */
class CardMediaTest {
    private val fileId = "3f1c2b7a-4d5e-4f60-8a9b-0c1d2e3f4a5b_med_0123456789abcdef0123456789abcdef"

    private fun card(media: String?) = ProtocolJson.decodeFromString(BriefCard.serializer(),
        """{"kind":"update","type":"recap","style":"reflection","eyebrow":"Ukiyo-e woodblock","title":"Rain on the river","body":"How it was made.","bullets":[],"links":[],"sourceIds":[]""" +
            (media?.let { ""","media":$it""" } ?: "") + "}")

    @Test fun aCardWithoutMediaHasNone() {
        assertEquals(emptyList<CardMedia>(), card(null).media)
        assertEquals(emptyList<CardMedia>(), card("null").media)
        assertEquals(emptyList<CardMedia>(), card("{}").media)
        assertEquals(emptyList<CardMedia>(), card("\"picture.png\"").media)
        assertEquals(emptyList<CardMedia>(), card("[]").media)
    }

    @Test fun mediaDecodesImagesAndDropsWhatCannotBeShown() {
        val media = card("""[
            {"fileId":"$fileId","mediaType":"image/png","alt":"A woodblock river at dusk","width":1024,"height":1280,"future":true},
            {"fileId":"$fileId","mediaType":"image/png","alt":"The same file again"},
            {"fileId":"second_med_1","mediaType":"IMAGE/JPEG; charset=binary"},
            {"fileId":"third_med_2","mediaType":"image/webp","alt":7,"width":"1024","height":-5},
            {"fileId":"video_med_3","mediaType":"video/mp4","alt":"A video"},
            {"fileId":"../escape","mediaType":"image/png"},
            {"mediaType":"image/png","alt":"No file"},
            {"fileId":"no-type_med_4"},
            "not an object",
            {"fileId":"fourth_med_5","mediaType":"image/gif"},
            {"fileId":"fifth_med_6","mediaType":"image/png"}
        ]""").media
        assertEquals(listOf(
            CardMedia(fileId, "image/png", "A woodblock river at dusk", 1024, 1280),
            CardMedia("second_med_1", "IMAGE/JPEG; charset=binary"),
            CardMedia("third_med_2", "image/webp"),
            CardMedia("fourth_med_5", "image/gif"),
            CardMedia("fifth_med_6", "image/png"),
        ), media)
        val pictures = (0..9).joinToString(",", "[", "]") { """{"fileId":"photo$it","mediaType":"image/png","alt":""}""" }
        assertEquals((0..8).map { "photo$it" }, card(pictures).media.map { it.fileId })
    }

    @Test fun aPictureIsADeliveredImageOfUnknownSize() {
        val picture = CardMedia(fileId, "image/png", "A woodblock river at dusk", 1024, 1280)
        assertEquals(DeliveredFile(fileId, "image-89abcdef.png", "image/png", DeliveredFile.UNKNOWN_SIZE), picture.file)
        assertEquals("image-89abcdef.png", picture.file.localName)
        assertEquals(0.8f, picture.aspectRatio!!, 0.0001f)
        assertNull(CardMedia(fileId, "image/png").aspectRatio)
        assertNull(CardMedia(fileId, "image/png", width = 1024).aspectRatio)
        assertEquals("image-89abcdef.jpg", CardMedia(fileId, "image/jpeg").file.name)
        assertEquals("image-89abcdef.svg", CardMedia(fileId, "image/svg+xml").file.name)
        assertEquals("image-89abcdef.img", CardMedia(fileId, "image/").file.name)
    }

    @Test fun aCardKeepsItsMediaThroughEncoding() {
        val original = card("""[{"fileId":"$fileId","mediaType":"image/png","alt":"A river"}]""")
        val encoded = ProtocolJson.encodeToString(BriefCard.serializer(), original)
        assertEquals(original, ProtocolJson.decodeFromString(BriefCard.serializer(), encoded))
    }

    @Test fun feedReadsAskForCardVersionFiveAndDecodeThePicture() = runBlocking {
        val server = MockWebServer(); server.start()
        try {
            val client = ImpoClient(server.url("/").toString(), StaticTokenProvider("token", "alice"), true)
            val post = """{"id":"run","localDate":"2026-11-28","timeZone":"UTC","kind":"moments-2026-11-28","label":"Moments","scheduledAt":"2026-11-28T21:12:00Z",
                "createdAt":"2026-11-28T21:12:00Z","completedAt":"2026-11-28T21:14:00Z","status":"completed","content":{"schemaVersion":4,"cards":[
                {"id":"card","kind":"update","type":"recap","style":"reflection","eyebrow":"Ukiyo-e woodblock","title":"Rain on the river","body":"How it was made.",
                 "bullets":[],"links":[],"sourceIds":[],"media":[{"fileId":"$fileId","mediaType":"image/png","alt":"A woodblock river at dusk"}]}]}}"""
            server.enqueue(MockResponse().setBody("""{"briefs":[$post],"nextCursor":null}"""))
            server.enqueue(MockResponse().setBody(post))
            val listed = client.briefs(10).briefs.single().visibleContent!!.cards.single()
            assertEquals(listOf(CardMedia(fileId, "image/png", "A woodblock river at dusk")), listed.media)
            assertEquals(listed, client.brief("run").visibleContent!!.cards.single())
            val list = server.takeRequest().requestUrl!!
            assertEquals("/api/v1/today/briefs", list.encodedPath)
            assertEquals("6", list.queryParameter("cardVersion"))
            val detail = server.takeRequest().requestUrl!!
            assertEquals("/api/v1/today/briefs/run", detail.encodedPath)
            assertEquals("6", detail.queryParameter("cardVersion"))
        } finally { server.shutdown() }
    }

    @Test fun aPictureLoadsThroughTheDeliveredFileRouteOnceAndRefusesAnEmptyBody() = runBlocking {
        val server = MockWebServer(); server.start()
        val directory = Files.createTempDirectory("delivered").toFile()
        try {
            val client = ImpoClient(server.url("/").toString(), StaticTokenProvider("token", "alice"), true)
            server.enqueue(MockResponse().setHeader("Content-Type", "image/png").setBody(Buffer().writeUtf8("PNG bytes")))
            val picture = CardMedia(fileId, "image/png", "A woodblock river at dusk").file
            val stored = client.downloadFile(picture, directory)
            assertEquals("PNG bytes", stored.readText())
            assertEquals(java.io.File(java.io.File(directory, fileId), "image-89abcdef.png"), stored)
            val request = server.takeRequest()
            assertEquals("/api/v1/files/$fileId", request.path)
            assertEquals("Bearer token", request.getHeader("Authorization"))
            assertEquals(stored, client.downloadFile(picture, directory))
            assertEquals("a second open reuses the stored copy", 1, server.requestCount)

            server.enqueue(MockResponse().setHeader("Content-Type", "image/png").setBody(""))
            val empty = CardMedia("empty_med_1", "image/png").file
            assertTrue(runCatching { client.downloadFile(empty, directory) }.exceptionOrNull() is ProtocolException)
            assertTrue(java.io.File(directory, empty.fileId).listFiles().orEmpty().isEmpty())

            server.enqueue(MockResponse().setResponseCode(404).setBody("""{"error":{"code":"not_found","message":"File not found","retryable":false}}"""))
            val deleted = CardMedia("deleted_med_2", "image/png").file
            assertEquals(404, (runCatching { client.downloadFile(deleted, directory) }.exceptionOrNull() as ApiException).statusCode)
        } finally { server.shutdown(); directory.deleteRecursively() }
    }
}

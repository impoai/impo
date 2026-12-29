package ai.impo.client

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.nio.file.Files

class VideoRulesTest {
    @Test fun theSendCopyKeepsItsShapeNeverEnlargesAndHasEvenSides() {
        assertEquals(1280 to 720, VideoSendRules.target(1920, 1080))
        assertEquals(720 to 1280, VideoSendRules.target(1080, 1920))
        assertEquals(1280 to 720, VideoSendRules.target(3840, 2160))
        assertEquals(640 to 480, VideoSendRules.target(640, 480))
        assertEquals(638 to 478, VideoSendRules.target(639, 479))
        assertEquals(1280 to 2, VideoSendRules.target(4000, 1))
        assertEquals(1080 to 1920, VideoSendRules.upright(1920, 1080, 90))
        assertEquals(1920 to 1080, VideoSendRules.upright(1920, 1080, 180))
        assertEquals(1080 to 1920, VideoSendRules.upright(1920, 1080, -90))
    }

    @Test fun bitrateAndFrameRateFollowTheSourceOnlyDownward() {
        assertEquals(2_000_000, VideoSendRules.videoBitrate(null))
        assertEquals(2_000_000, VideoSendRules.videoBitrate(16_000_000))
        assertEquals(1_200_000, VideoSendRules.videoBitrate(1_200_000))
        assertEquals(250_000, VideoSendRules.videoBitrate(40_000))
        assertEquals(30, VideoSendRules.frameRate(null))
        assertEquals(30, VideoSendRules.frameRate(59.94f))
        assertEquals(24, VideoSendRules.frameRate(23.976f))
        assertEquals(30, VideoSendRules.frameRate(Float.NaN))
    }

    @Test fun onlyTheSizeOfAVideoLimitsItAndOnlyVideosGetTwoHundredMebibytes() {
        assertEquals(200.0, VideoSendRules.megabytes(209_715_200), 0.0)
        assertEquals(200.1, VideoSendRules.megabytes(209_715_201), 0.0)
        assertEquals(420_000_000L, VideoSendRules.expectedBytes(210_000_000, .5f))
        assertEquals(210_000_000L, VideoSendRules.expectedBytes(210_000_000, 0f))
        assertEquals(209_715_200L, VideoSendRules.maxUploadBytes("Video/MP4; codecs=avc1"))
        assertEquals(10_485_760L, VideoSendRules.maxUploadBytes("image/jpeg"))
        assertTrue(runCatching { OutgoingAttachment("a", "Video-1.mp4", "video/mp4", 50 * 1024 * 1024) }.isSuccess)
        assertTrue(runCatching { OutgoingAttachment("a", "big.zip", "application/zip", 50 * 1024 * 1024) }.isFailure)
    }

    @Test fun durationLabelsAndNames() {
        assertEquals("0:00", VideoSendRules.durationLabel(0))
        assertEquals("0:01", VideoSendRules.durationLabel(200))
        assertEquals("0:20", VideoSendRules.durationLabel(20_400))
        assertEquals("5:00", VideoSendRules.durationLabel(300_000))
        assertEquals("1:01:05", VideoSendRules.durationLabel(3_665_000))
        assertEquals("Video-6f9619ff.mp4", VideoSendRules.fileName("6f9619ff-8b86-4011-a03b-c2bd2d3d4c5e"))
    }

    @Test fun everyVideoFileIsAVideoWithOrWithoutItsDescription() {
        fun part(video: String, type: String = "video/mp4") = DeliveredFile.from(Json.parseToJsonElement(
            """{"schemaVersion":1,"fileId":"upload_a","name":"Video-1.mp4","mediaType":"$type","sizeBytes":5,$video"preview":{"fileId":"upload_b","width":640,"height":360}}"""))
        val video = part(""""video":{"durationMs":20000,"width":1280,"height":720},""")!!
        assertEquals(AttachmentVideo(20_000, 1280, 720), video.video)
        assertTrue(video.isVideo)
        assertTrue(part("")!!.isVideo)
        for ((name, type, expected) in listOf(
            Triple("clip.mp4", "application/octet-stream", true), Triple("clip.M4V", "", true), Triple("clip.webm", "application/octet-stream", true),
            Triple("clip", "video/mp4", true), Triple("clip.avi", "video/x-msvideo", true), Triple("clip.mp4", "application/pdf", false),
            Triple("clip", "application/octet-stream", false), Triple("index.ts", "video/mp2t", false), Triple("notes.txt", "text/plain", false),
        )) assertEquals("$name $type", expected, DeliveredFile("f", name, type, 1).isVideo)
        for (bad in listOf("""{"durationMs":"20000","width":1280,"height":720}""", """{"durationMs":0,"width":1280,"height":720}""",
            """{"durationMs":20000,"width":20000,"height":720}""", """{"durationMs":20.5,"width":1280,"height":720}""", "[]")) {
            val file = part(""""video":$bad,""")!!
            assertNull(bad, file.video)
            assertEquals("upload_b", file.preview?.fileId)
        }
        val again = DeliveredFile.from(video.part()["data"])
        assertEquals(video, again)
    }

    @Test fun aStreamLinkIsFreshUntilAMinuteBeforeItExpires() {
        val now = java.time.Instant.parse("2026-12-12T10:00:00Z").toEpochMilli()
        assertTrue(VideoStreamLink("https://r2.example/v", "2026-12-12T10:05:00Z").isFresh(now))
        assertFalse(VideoStreamLink("https://r2.example/v", "2026-12-12T10:00:30Z").isFresh(now))
        assertFalse(VideoStreamLink("http://r2.example/v", "2026-12-12T11:00:00Z").isFresh(now))
        assertFalse(VideoStreamLink("https://r2.example/v", "soon").isFresh(now))
    }

    @Test fun anUploadedVideoIsKeptWhereADownloadLooksWithoutMovingTheSource() {
        val root = Files.createTempDirectory("delivered").toFile()
        try {
            val source = File(root, "send.mp4").apply { writeBytes(ByteArray(64) { 5 }) }
            val file = DeliveredFile("upload_a", "Video-1.mp4", "video/mp4", 64, video = AttachmentVideo(1000, 2, 2))
            val kept = storeDeliveredCopy(File(root, "cache"), file, source)
            assertEquals(deliveredCacheFile(File(root, "cache"), file), kept)
            assertArrayEquals(source.readBytes(), kept.readBytes())
            assertTrue(source.delete())
            assertEquals(64L, kept.length())
            assertTrue(runCatching { storeDeliveredCopy(File(root, "cache"), file.copy(sizeBytes = 63), kept) }.isFailure)
        } finally { root.deleteRecursively() }
    }

    @Test fun anOutgoingVideoShowsAsAVideoFromTheOutbox() {
        val outgoing = OutgoingAttachment("a", "Video-1.mp4", "video/mp4", 2048, AttachmentVideo(20_000, 1280, 720))
        assertTrue(outgoing.file.isVideo)
        assertEquals(outgoing, ProtocolJson.decodeFromString(OutgoingAttachment.serializer(), ProtocolJson.encodeToString(OutgoingAttachment.serializer(), outgoing)))
        assertNull(ProtocolJson.decodeFromString(OutgoingAttachment.serializer(), """{"id":"a","name":"x.jpg","mediaType":"image/jpeg","sizeBytes":3}""").video)
        assertTrue(runCatching { OutgoingAttachment("a", "x.jpg", "image/jpeg", 3, AttachmentVideo(1, 1, 1)) }.isFailure)
    }

    @Test fun aVideoMessageIsAVideoInTheListPreviewLikeOnTheServer() {
        val video = DeliveredFile("upload_a", "Video-1.mp4", "video/mp4", 5, video = AttachmentVideo(1000, 2, 2))
        val photo = DeliveredFile("upload_b", "Photo.jpg", "image/jpeg", 5)
        fun kind(vararg files: DeliveredFile) = localLastMessage(ConversationMessage("m1", "user", 1, "", "completed", "2026-12-12T10:00:00Z",
            parts = files.map { it.part() }), "smiths", "me", "Impo", "Ada", "System")?.kind
        assertEquals("video", kind(video))
        assertEquals("video", kind(photo, video))
        assertEquals("video", kind(video.copy(video = null)))
        assertEquals("image", kind(photo))
    }

    private class VideoServer(val answerVideo: Boolean = true) : Dispatcher() {
        val sizes = mutableMapOf<String, Long>()
        val bodies = mutableListOf<Pair<String, JsonObject>>()
        override fun dispatch(request: RecordedRequest): MockResponse {
            val path = request.path.orEmpty().removePrefix("/api/v1/attachments/")
            val body = Json.parseToJsonElement(request.body.readUtf8().ifEmpty { "{}" }).jsonObject
            bodies += path to body
            if (path == "prepare") {
                sizes[body.getValue("id").jsonPrimitive.content] = body.getValue("sizeBytes").jsonPrimitive.long
                return MockResponse().setBody("""{"status":"uploaded"}""")
            }
            val id = path.removeSuffix("/complete")
            val preview = body["preview"]?.jsonObject?.let {
                ""","preview":{"fileId":"upload_${it.getValue("id").jsonPrimitive.content}","width":${it.getValue("width")},"height":${it.getValue("height")}}"""
            }.orEmpty()
            val video = body["video"]?.takeIf { answerVideo }?.let { ""","video":$it""" }.orEmpty()
            return MockResponse().setBody("""{"id":"$id","name":"x","mediaType":"video/mp4","sizeBytes":${sizes.getValue(id)},"status":"ready"$preview$video}""")
        }
    }

    @Test fun aVideoUploadsItsPosterFirstAndCompletesWithItsDescription() = runBlocking {
        val server = MockWebServer(); val attachments = VideoServer(); server.dispatcher = attachments; server.start()
        val source = Files.createTempFile("video", ".mp4").toFile().apply { writeBytes(ByteArray(4096) { 3 }) }
        try {
            val client = ImpoClient(server.url("/").toString(), StaticTokenProvider("token", "alice"), true)
            val id = "6f9619ff-8b86-4011-a03b-c2bd2d3d4c5e"
            val description = AttachmentVideo(20_000, 1280, 720)
            val file = client.uploadVideoAttachment(id, "Video-6f9619ff.mp4", source, description, EncodedImage(ByteArray(7) { 2 }, 640, 360))
            val (posterPrepare, _, videoPrepare, videoComplete) = attachments.bodies
            val posterId = posterPrepare.second.getValue("id").jsonPrimitive.content
            assertEquals("preview", posterPrepare.second.getValue("purpose").jsonPrimitive.content)
            assertEquals("video/mp4", videoPrepare.second.getValue("mediaType").jsonPrimitive.content)
            assertEquals(4096L, videoPrepare.second.getValue("sizeBytes").jsonPrimitive.long)
            assertEquals(fileSha256(source), videoPrepare.second.getValue("sha256").jsonPrimitive.content)
            assertEquals(Json.parseToJsonElement("""{"preview":{"id":"$posterId","width":640,"height":360},"video":{"durationMs":20000,"width":1280,"height":720}}"""),
                videoComplete.second)
            assertEquals(description, file.deliveredFile.video)
            assertTrue(file.deliveredFile.isVideo)
        } finally { server.shutdown(); source.delete() }
    }

    @Test fun anAcknowledgmentWithoutTheDescriptionFailsTheUpload() = runBlocking {
        val server = MockWebServer(); server.dispatcher = VideoServer(answerVideo = false); server.start()
        val source = Files.createTempFile("video", ".mp4").toFile().apply { writeBytes(ByteArray(16) { 3 }) }
        try {
            val client = ImpoClient(server.url("/").toString(), StaticTokenProvider("token", "alice"), true)
            val result = runCatching { client.uploadVideoAttachment("6f9619ff-8b86-4011-a03b-c2bd2d3d4c5e", "Video-1.mp4", source, AttachmentVideo(1000, 2, 2), null) }
            assertTrue(result.exceptionOrNull() is ProtocolException)
        } finally { server.shutdown(); source.delete() }
    }
}

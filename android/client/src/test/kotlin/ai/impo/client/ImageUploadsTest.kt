package ai.impo.client

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.int
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.nio.file.Files

class ImageUploadsTest {
    @Test fun sendCopyAndPreviewKeepTheirBoundsAndNeverEnlarge() {
        assertEquals(2048 to 1536, ImageUploadRules.fitted(8064, 6048, ImageUploadRules.SEND_PIXELS))
        assertEquals(1536 to 2048, ImageUploadRules.fitted(4284, 5712, ImageUploadRules.SEND_PIXELS))
        assertEquals(1000 to 800, ImageUploadRules.fitted(1000, 800, ImageUploadRules.SEND_PIXELS))
        assertEquals(640 to 480, ImageUploadRules.fitted(4032, 3024, ImageUploadRules.PREVIEW_PIXELS))
        assertEquals(1 to 640, ImageUploadRules.fitted(1, 5000, ImageUploadRules.PREVIEW_PIXELS))
        assertEquals(2, ImageUploadRules.sampleSize(8064, 6048, ImageUploadRules.SEND_PIXELS))
        assertEquals(8, ImageUploadRules.sampleSize(8064, 6048, ImageUploadRules.PREVIEW_PIXELS))
        assertEquals(1, ImageUploadRules.sampleSize(1000, 800, ImageUploadRules.SEND_PIXELS))
        assertEquals(80, ImageUploadRules.SEND_QUALITY)
        assertEquals(1_048_576, ImageUploadRules.PREVIEW_BYTES)
        assertEquals(listOf(80, 65, 50, 35), ImageUploadRules.PREVIEW_QUALITIES)
        assertEquals("the Family thumbnail is the same preview", ImageUploadRules.PREVIEW_PIXELS, FamilyLibraryRules.PIXELS)
    }

    @Test fun aPreviewStepsItsQualityDownUntilItFitsOneMebibyte() {
        val sizes = mapOf(80 to 2_000_000, 65 to 1_048_577, 50 to 1_048_576, 35 to 10)
        val tried = mutableListOf<Int>()
        val fitting = ImageUploadRules.firstFitting(ImageUploadRules.PREVIEW_QUALITIES, ImageUploadRules.PREVIEW_BYTES) { quality ->
            tried += quality; ByteArray(sizes.getValue(quality))
        }
        assertEquals(1_048_576, fitting?.size)
        assertEquals(listOf(80, 65, 50), tried)
        assertNull("none fits", ImageUploadRules.firstFitting(listOf(80, 65), 10) { ByteArray(11) })
        assertNull("a failed encoding stops", ImageUploadRules.firstFitting(listOf(80, 65), 10) { null })
    }

    @Test fun aSendCopyIsNamedAsAJpeg() {
        assertEquals("IMG_1234.jpg", ImageUploadRules.jpegName("IMG_1234.HEIC"))
        assertEquals("Photo 2026-11-29.jpg", ImageUploadRules.jpegName("Photo 2026-11-29.jpg"))
        assertEquals("noext.jpg", ImageUploadRules.jpegName("noext"))
        assertEquals("Photo.jpg", ImageUploadRules.jpegName(".heic"))
        assertEquals("Photo.jpg", ImageUploadRules.jpegName("  "))
    }

    private fun bytes(vararg values: Int) = ByteArray(values.size) { values[it].toByte() }
    private fun ascii(text: String) = text.toByteArray(Charsets.ISO_8859_1)
    private fun gif(frames: Int, globalTable: Boolean = true): ByteArray {
        val header = ascii("GIF89a") + bytes(1, 0, 1, 0, if (globalTable) 0x80 else 0, 0, 0) + (if (globalTable) ByteArray(6) else ByteArray(0))
        val control = bytes(0x21, 0xF9, 4, 0, 10, 0, 0, 0)
        val frame = bytes(0x2C, 0, 0, 0, 0, 1, 0, 1, 0, 0x80) + ByteArray(6) + bytes(2, 2, 0x4C, 0x01, 0)
        return header + bytes(0x21, 0xFF, 3, 1, 2, 3, 0) + (1..frames).fold(ByteArray(0)) { all, _ -> all + control + frame } + bytes(0x3B)
    }
    private fun webp(flags: Int?) = ascii("RIFF") + bytes(30, 0, 0, 0) + ascii("WEBP") +
        (if (flags == null) ascii("VP8 ") + bytes(10, 0, 0, 0) + ByteArray(10) else ascii("VP8X") + bytes(10, 0, 0, 0, flags) + ByteArray(9))
    private fun chunk(type: String, length: Int) = bytes(0, 0, 0, length) + ascii(type) + ByteArray(length) + ByteArray(4)
    private fun png(vararg chunks: ByteArray) = bytes(0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A) + chunks.fold(ByteArray(0)) { all, next -> all + next }

    @Test fun animationsAreToldApartFromStillsSoOnlyStillsBecomeASendCopy() {
        assertTrue(ImageUploadRules.isAnimated(gif(2)))
        assertTrue("no global colour table", ImageUploadRules.isAnimated(gif(3, globalTable = false)))
        assertFalse("one frame is a still", ImageUploadRules.isAnimated(gif(1)))
        assertTrue(ImageUploadRules.isAnimated(webp(0x02)))
        assertTrue(ImageUploadRules.isAnimated(webp(0x12)))
        assertFalse("VP8X without the animation flag", ImageUploadRules.isAnimated(webp(0x10)))
        assertFalse("simple lossy WebP", ImageUploadRules.isAnimated(webp(null)))
        assertTrue("APNG", ImageUploadRules.isAnimated(png(chunk("IHDR", 13), chunk("acTL", 8), chunk("IDAT", 4), chunk("IEND", 0))))
        assertFalse("acTL after the image data is not APNG", ImageUploadRules.isAnimated(png(chunk("IHDR", 13), chunk("IDAT", 4), chunk("acTL", 8))))
        assertFalse(ImageUploadRules.isAnimated(png(chunk("IHDR", 13), chunk("IDAT", 4), chunk("IEND", 0))))
        assertTrue("a large GIF is never flattened", ImageUploadRules.mayBeAnimatedWhenLarge(gif(1)))
        assertTrue(ImageUploadRules.mayBeAnimatedWhenLarge(webp(0x02)))
        assertFalse(ImageUploadRules.mayBeAnimatedWhenLarge(png(chunk("IHDR", 13), chunk("IDAT", 4))))
        assertFalse("JPEG", ImageUploadRules.isAnimated(bytes(0xFF, 0xD8, 0xFF, 0xE0) + ByteArray(40)))
        listOf(gif(2).copyOf(20), webp(0x02).copyOf(18), png(chunk("IHDR", 13), chunk("acTL", 8)).copyOf(30), ByteArray(0)).forEach {
            assertFalse("truncated data is not an animation", ImageUploadRules.isAnimated(it))
        }
        assertTrue(ImageUploadRules.mayBeAnimated(gif(1).copyOf(ImageUploadRules.HEAD_BYTES)))
        assertTrue(ImageUploadRules.mayBeAnimated(webp(null).copyOf(ImageUploadRules.HEAD_BYTES)))
        assertTrue(ImageUploadRules.mayBeAnimated(png(chunk("IHDR", 13)).copyOf(ImageUploadRules.HEAD_BYTES)))
        assertFalse("a JPEG or HEIC photo goes straight to the send copy", ImageUploadRules.mayBeAnimated(bytes(0xFF, 0xD8, 0xFF, 0xE1) + ByteArray(12)))
        assertFalse(ImageUploadRules.mayBeAnimated(ascii("....ftypheic").copyOf(ImageUploadRules.HEAD_BYTES)))
    }

    @Test fun previewIsReadOnlyWhenWellFormedAndNeverDropsTheFile() {
        fun file(preview: String) = DeliveredFile.from(Json.parseToJsonElement(
            """{"schemaVersion":1,"fileId":"upload_a","name":"Photo.jpg","mediaType":"image/jpeg","sizeBytes":12$preview}"""))
        assertEquals(ImagePreview("upload_p", 640, 480), file(""","preview":{"fileId":"upload_p","width":640,"height":480}""")?.preview)
        listOf("", ""","preview":null""", ""","preview":"upload_p"""", ""","preview":{"fileId":"upload_p","width":0,"height":480}""",
            ""","preview":{"fileId":"upload_p","width":641,"height":480}""", ""","preview":{"fileId":"upload_p","width":"640","height":480}""",
            ""","preview":{"fileId":"../p","width":640,"height":480}""", ""","preview":{"fileId":"","width":640,"height":480}""",
            ""","preview":{"fileId":"upload_p","width":640}""").forEach { preview ->
            val parsed = file(preview)
            assertEquals(preview, "upload_a", parsed?.fileId)
            assertNull(preview, parsed?.preview)
        }
    }

    @Test fun thePartCarriesThePreviewAndThePreviewIsItsOwnFile() {
        val image = DeliveredFile("upload_a", "Photo.jpg", "image/jpeg", 12, ImagePreview("upload_p", 480, 640))
        assertEquals(image, ConversationMessage("u", "user", 1, "", "completed", "now", listOf(image.part())).files.single())
        assertEquals(DeliveredFile("upload_p", DeliveredFile.PREVIEW_NAME, "image/jpeg", DeliveredFile.UNKNOWN_SIZE), image.previewFile)
        assertNull(DeliveredFile("upload_b", "Photo.jpg", "image/jpeg", 12).previewFile)
        assertEquals(image, UploadedAttachment("a", "Photo.jpg", "image/jpeg", 12, "ready", ImagePreview("upload_p", 480, 640)).deliveredFile)
        val stored = ProtocolJson.decodeFromString<DeliveredFile>(ProtocolJson.encodeToString(DeliveredFile.serializer(), image))
        assertEquals("a saved local row keeps its preview", image, stored)
    }

    @Test fun storedUploadsAreWhereADownloadLooksSoNoRequestFollows() = runBlocking {
        val server = MockWebServer(); server.start()
        val directory = Files.createTempDirectory("delivered").toFile()
        try {
            val client = ImpoClient(server.url("/").toString(), StaticTokenProvider("token", "alice"), true)
            val image = DeliveredFile("upload_a", "Photo.jpg", "image/jpeg", 4, ImagePreview("upload_p", 2, 1))
            val original = storeDeliveredFile(directory, image, byteArrayOf(1, 2, 3, 4))
            val preview = storeDeliveredFile(directory, image.previewFile!!, byteArrayOf(9))
            assertEquals(File(File(directory, "upload_a"), "Photo.jpg"), original)
            assertEquals(File(File(directory, "upload_p"), DeliveredFile.PREVIEW_NAME), preview)
            assertEquals(original, client.downloadFile(image, directory))
            assertEquals(preview, client.downloadFile(image.previewFile!!, directory))
            assertEquals(0, server.requestCount)
            assertEquals("storing again keeps the copy", original, storeDeliveredFile(directory, image, byteArrayOf(1, 2, 3, 4)))
            assertThrows(IllegalArgumentException::class.java) { storeDeliveredFile(directory, image, byteArrayOf(1, 2)) }
            assertThrows(IllegalArgumentException::class.java) { storeDeliveredFile(directory, DeliveredFile("../x", "a.jpg", "image/jpeg", 1), byteArrayOf(1)) }
            assertTrue(File(directory, "upload_a").listFiles().orEmpty().none { it.name.endsWith(".part") })
        } finally { server.shutdown(); directory.deleteRecursively() }
    }

    private class AttachmentServer(val omitPreview: Boolean = false) : Dispatcher() {
        val sizes = mutableMapOf<String, Int>()
        val bodies = mutableListOf<Pair<String, JsonObject>>()
        override fun dispatch(request: RecordedRequest): MockResponse {
            val path = request.path.orEmpty().removePrefix("/api/v1/attachments/")
            val body = Json.parseToJsonElement(request.body.readUtf8().ifEmpty { "{}" }).jsonObject
            bodies += path to body
            if (path == "prepare") {
                sizes[body.getValue("id").jsonPrimitive.content] = body.getValue("sizeBytes").jsonPrimitive.int
                return MockResponse().setBody("""{"status":"uploaded"}""")
            }
            val id = path.removeSuffix("/complete")
            val preview = body["preview"]?.jsonObject?.takeUnless { omitPreview }?.let {
                ""","preview":{"fileId":"upload_${it.getValue("id").jsonPrimitive.content}","width":${it.getValue("width")},"height":${it.getValue("height")}}"""
            }.orEmpty()
            return MockResponse().setBody("""{"id":"$id","name":"x","mediaType":"image/jpeg","sizeBytes":${sizes.getValue(id)},"status":"ready"$preview}""")
        }
    }

    @Test fun anImageUploadsItsPreviewFirstAndCompletesNamingIt() = runBlocking {
        val server = MockWebServer(); val attachments = AttachmentServer(); server.dispatcher = attachments; server.start()
        try {
            val client = ImpoClient(server.url("/").toString(), StaticTokenProvider("token", "alice"), true)
            val id = "6f9619ff-8b86-4011-a03b-c2bd2d3d4c5e"
            val file = client.uploadImageAttachment(id, "Photo.jpg", "image/jpeg", ByteArray(40) { 1 }, EncodedImage(ByteArray(7) { 2 }, 640, 480))
            val (prepare, previewComplete, imagePrepare, imageComplete) = attachments.bodies
            val previewId = prepare.second.getValue("id").jsonPrimitive.content
            assertEquals("prepare", prepare.first)
            assertEquals("preview", prepare.second.getValue("purpose").jsonPrimitive.content)
            assertEquals(DeliveredFile.PREVIEW_NAME, prepare.second.getValue("name").jsonPrimitive.content)
            assertEquals(7, prepare.second.getValue("sizeBytes").jsonPrimitive.int)
            assertEquals("$previewId/complete" to JsonObject(emptyMap()), previewComplete)
            assertEquals("prepare", imagePrepare.first)
            assertNull("the image itself has no purpose", imagePrepare.second["purpose"])
            assertEquals("$id/complete", imageComplete.first)
            assertEquals(Json.parseToJsonElement("""{"preview":{"id":"$previewId","width":640,"height":480}}"""), imageComplete.second)
            assertEquals(ImagePreview("upload_$previewId", 640, 480), file.preview)
            assertEquals(file.preview, file.deliveredFile.preview)
            assertEquals(4, server.requestCount)
        } finally { server.shutdown() }
    }

    @Test fun anAcknowledgmentWithoutThePreviewFailsTheUpload() = runBlocking {
        val server = MockWebServer(); server.dispatcher = AttachmentServer(omitPreview = true); server.start()
        try {
            val client = ImpoClient(server.url("/").toString(), StaticTokenProvider("token", "alice"), true)
            val result = runCatching { client.uploadImageAttachment("6f9619ff-8b86-4011-a03b-c2bd2d3d4c5e", "Photo.jpg", "image/jpeg", ByteArray(4), EncodedImage(ByteArray(2), 2, 1)) }
            assertTrue(result.exceptionOrNull() is ProtocolException)
        } finally { server.shutdown() }
    }
}

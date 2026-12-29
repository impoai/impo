package ai.impo.ui

import ai.impo.client.ImageCodeAction
import ai.impo.client.ImageCodeRules
import java.io.File
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.*
import org.junit.Test

class ImageCodeReaderTest {
    private val fixtures = generateSequence(File("").absoluteFile) { it.parentFile }
        .map { File(it, "contracts/fixtures") }.first { File(it, "qr-codes.json").isFile }

    private fun read(name: String): List<String> {
        val image = File(fixtures, name).readTestImage()
        return ImageCodeRules.inReadingOrder(readImageCodes(image.argb, image.width, image.height))
    }

    @Test fun theFixtureImagesReadAsTheirCodes() {
        val cases = Json.parseToJsonElement(File(fixtures, "qr-codes.json").readText()).jsonObject.getValue("cases").jsonArray
            .map { it.jsonObject }.filter { it["image"] != null }
        assertEquals(6, cases.size)
        for (case in cases) {
            val name = case.getValue("name").jsonPrimitive.content
            val codes = read(case.getValue("image").jsonPrimitive.content)
            assertEquals(name, case.getValue("codes").jsonArray.map { it.jsonPrimitive.content }, codes)
            val expected = case["expected"]?.takeUnless { it is JsonNull } as JsonObject?
            val action = ImageCodeRules.action(codes)
            if (expected == null) assertNull(name, action)
            else assertEquals(name, expected.getValue("value").jsonPrimitive.content, when (action) {
                is ImageCodeAction.Invite -> action.code
                is ImageCodeAction.Link -> action.url
                is ImageCodeAction.Text -> action.text
                null -> null
            })
        }
    }

    @Test fun aTransparentBackgroundReadsAsWhite() {
        val image = File(fixtures, "qr-url.png").readTestImage()
        val pixels = image.argb.map { pixel -> if (pixel and 0xFFFFFF == 0xFFFFFF) 0x00000000 else pixel }.toIntArray()
        assertEquals(listOf("https://example.com/menu?table=4"), readImageCodes(pixels, image.width, image.height).map { it.payload })
    }

    @Test fun nothingToReadIsEmpty() {
        assertTrue(readImageCodes(IntArray(16) { -1 }, 4, 4).isEmpty())
        assertTrue(readImageCodes(IntArray(0), 0, 0).isEmpty())
    }
}

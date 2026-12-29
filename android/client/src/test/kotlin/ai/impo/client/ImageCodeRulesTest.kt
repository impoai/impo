package ai.impo.client

import java.io.File
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.*
import org.junit.Test

class ImageCodeRulesTest {
    private fun cases() = generateSequence(File("").absoluteFile) { it.parentFile }
        .first { File(it, "contracts/fixtures/qr-codes.json").isFile }
        .let { Json.parseToJsonElement(File(it, "contracts/fixtures/qr-codes.json").readText()).jsonObject.getValue("cases").jsonArray }

    @Test fun everySharedCaseChoosesTheSameAction() {
        val cases = cases()
        assertTrue(cases.size >= 17)
        for (case in cases) {
            val value = case.jsonObject
            val name = value.getValue("name").jsonPrimitive.content
            val codes = value.getValue("codes").jsonArray.map { it.jsonPrimitive.content }
            val expected = value["expected"]?.takeUnless { it is JsonNull } as JsonObject?
            val action = ImageCodeRules.action(codes)
            if (expected == null) { assertNull(name, action); continue }
            val text = expected.getValue("value").jsonPrimitive.content
            when (expected.getValue("action").jsonPrimitive.content) {
                "invite" -> assertEquals(name, ImageCodeAction.Invite(text), action)
                "link" -> assertEquals(name, ImageCodeAction.Link(text), action)
                "text" -> assertEquals(name, ImageCodeAction.Text(text), action)
                else -> fail("$name: unknown action")
            }
        }
    }

    @Test fun codesReadTopToBottomThenLeftToRight() {
        val codes = listOf(FoundImageCode("lower", 0.6, 0.1), FoundImageCode("right", 0.1, 0.7), FoundImageCode("left", 0.11, 0.2))
        assertEquals(listOf("left", "right", "lower"), ImageCodeRules.inReadingOrder(codes))
    }

    @Test fun theAddressSplitsAroundItsDomain() {
        assertEquals(AddressParts("https://", "Example.com", "/menu?table=4"), ImageCodeRules.addressParts("https://Example.com/menu?table=4"))
        assertEquals(AddressParts("http://", "example.com", ""), ImageCodeRules.addressParts("http://example.com"))
        assertEquals(AddressParts("not a link", "", ""), ImageCodeRules.addressParts("not a link"))
    }

    @Test fun onlyWebAddressesWithAHostAreLinks() {
        assertEquals("https://example.com/x", ImageCodeRules.webLink("https://example.com/x"))
        assertNull(ImageCodeRules.webLink("https://"))
        assertNull(ImageCodeRules.webLink("ftp://example.com"))
        assertNull(ImageCodeRules.webLink("javascript:alert(1)"))
    }
}

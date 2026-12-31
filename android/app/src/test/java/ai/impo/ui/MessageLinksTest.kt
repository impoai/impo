package ai.impo.ui

import java.io.File
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.contentOrNull
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MessageLinksTest {
    @Test fun toymixPreservesCaptionsAndDoesNotHideOtherLinksOrQuotes() {
        val url = "https://games.toymix.app/orbit?ref=chat"
        assertEquals("", toymixCaption(url, "orbit"))
        assertEquals("Orbit\nKeep flying!", toymixCaption("Orbit\r\nKeep flying!\r\n" + url, "orbit"))
        listOf("Play " + url, "> quote\n" + url, url + "\nhttps://example.com", url + "\n" + url)
            .forEach { assertNull(toymixCaption(it, "orbit")) }
    }

    private val fixture by lazy {
        val root = generateSequence(File(checkNotNull(System.getProperty("user.dir")))) { it.parentFile }
            .first { File(it, "contracts/fixtures/message-text.json").isFile }
        Json.parseToJsonElement(File(root, "contracts/fixtures/message-text.json").readText()).jsonObject
    }

    @Test fun everySharedLinkCase() {
        val cases = fixture.getValue("links").jsonArray
        assertTrue(cases.isNotEmpty())
        for (value in cases) {
            val item = value.jsonObject
            val text = item.getValue("text").jsonPrimitive.content
            val expected = item.getValue("links").jsonArray.map { link ->
                listOf("text", "kind", "href").map { link.jsonObject.getValue(it).jsonPrimitive.content }
            }
            val found = messageLinks(text)
            assertEquals(item.getValue("name").jsonPrimitive.content, expected, found.map { listOf(it.text, it.kind.name.lowercase(), it.href) })
            found.forEach { assertEquals(it.text, text.substring(it.start, it.end)) }
        }
    }

    @Test fun everySharedReplyAddressCase() {
        val cases = fixture.getValue("replyAddresses").jsonArray
        assertTrue(cases.isNotEmpty())
        for (value in cases) {
            val item = value.jsonObject
            val expected = item.getValue("links").jsonArray.map { it.jsonPrimitive.content }
            assertEquals(item.getValue("name").jsonPrimitive.content, expected, replyAddresses(item.getValue("text").jsonPrimitive.content).map { it.text })
        }
        assertTrue(replyAddresses("https://example.com/", joined = true).isEmpty())
        assertEquals(1, replyAddresses("https://example.com/a", joined = true).size)
    }

    @Test fun everySharedQuoteCase() {
        for (value in fixture.getValue("quotes").jsonArray) {
            val item = value.jsonObject
            val split = QuotedDraft(item.getValue("text").jsonPrimitive.content)
            assertEquals(item.getValue("quote").jsonPrimitive.contentOrNull, split.quote)
            assertEquals(item.getValue("body").jsonPrimitive.content, split.body)
        }
    }

    @Test fun aQuoteAloneStaysTheWords() {
        assertNull(messageQuote("> only\n\n").first)
        assertEquals("a" to "b", messageQuote("> a\n\nb"))
    }

    @Test fun longTextStaysFast() {
        val started = System.nanoTime()
        messageLinks("a.".repeat(20000) + "1-".repeat(20000))
        assertTrue(System.nanoTime() - started < 2_000_000_000L)
    }

    @Test fun everySharedLongMessageCase() {
        val root = generateSequence(File(checkNotNull(System.getProperty("user.dir")))) { it.parentFile }
            .first { File(it, "contracts/fixtures/message-fold.json").isFile }
        for (value in Json.parseToJsonElement(File(root, "contracts/fixtures/message-fold.json").readText()).jsonObject.getValue("cases").jsonArray) {
            val item = value.jsonObject
            assertEquals(item.getValue("name").jsonPrimitive.content, item.getValue("preview").jsonPrimitive.contentOrNull, messageFold(item.getValue("text").jsonPrimitive.content))
        }
    }
}

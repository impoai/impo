package ai.impo.client

import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

class GeneratedUITest {
    @Test fun absoluteDimensionsMatchSharedCases() {
        val root = generateSequence(java.io.File(checkNotNull(System.getProperty("user.dir")))) { it.parentFile }
            .first { java.io.File(it, "contracts/fixtures/generated-ui-dimensions.json").isFile }
        val file = java.io.File(root, "contracts/fixtures/generated-ui-dimensions.json")
        val cases = Json.parseToJsonElement(file.readText()).jsonArray
        for (item in cases) {
            val value = item.jsonObject
            assertEquals(value["name"]!!.jsonPrimitive.content, value["expected"]!!.jsonObject, GeneratedUIAppearance.resolvedDimensions(value["input"]!!.jsonObject))
        }
    }
    @Test fun chartDataPreservesNumbersAndRejectsMisleadingSeries() {
        val valid = """{"xAxis":["A","B"],"series":[{"name":"Actual","data":[{"value":-3},{"value":1e12}]}]}"""
        val chart = GeneratedChart.parse("bar", valid)!!
        assertEquals(-3.0, chart.series[0].data[0].value, 0.0)
        assertEquals("B", chart.label(1))
        assertNull(GeneratedChart.parse("pie", valid))
        for (invalid in listOf(valid.replace("[\"A\",\"B\"]", "[\"A\"]"), valid.replace("1e12", "1e13"))) {
            assertNull(GeneratedChart.parse("line", invalid))
        }
        assertNotNull(GeneratedChart.parse("line", """{"series":[]}"""))
        assertNotNull(GeneratedChart.parse("donut", """{"series":[{"data":[{"value":0}]}]}"""))
        assertTrue(GeneratedUI(4, "impo.native.v4", "chart", "Data", "{}").isSupported)
    }
    @Test fun hostAppearancePreservesDataAndLocalActionsWhileReplacingLegacyPaint() {
        val model = """{"updateDataModel":{"value":{"expression":"2+2","color":"red"}}}"""
        val update = """{"updateComponents":{"components":[{"id":"root","component":"Column","styles":{"background-color":"#FFFFFF","padding":"16px"}},{"id":"key","component":"Button","child":"labelRow","action":{"functionCall":{"call":"setValue","args":{"targetPath":"/expression","value":"4"}}}},{"id":"labelRow","component":"Row","children":["label"]},{"id":"label","component":"Text","text":"=","styles":{"color":"#000000"}},{"id":"rich","component":"RichText","text":{"path":"/expression"}}]}}"""
        val lines = GeneratedUIAppearance.document(model + "\n" + update).lines()
        assertEquals(model, lines[0])
        val components = Json.parseToJsonElement(lines[1]).jsonObject["updateComponents"]!!.jsonObject["components"]!!.jsonArray
        val original = Json.parseToJsonElement(update).jsonObject["updateComponents"]!!.jsonObject["components"]!!.jsonArray
        assertNull(components[0].jsonObject["styles"]!!.jsonObject["background-color"])
        assertEquals("16px", components[0].jsonObject["styles"]!!.jsonObject["padding"]!!.jsonPrimitive.content)
        assertEquals(original[1].jsonObject["action"], components[1].jsonObject["action"])
        assertEquals("Impo_onPrimary", components[3].jsonObject["styles"]!!.jsonObject["color"]!!.jsonObject["args"]!!.jsonObject["name"]!!.jsonPrimitive.content)
        assertEquals("/expression", components[4].jsonObject["text"]!!.jsonObject["args"]!!.jsonObject["text"]!!.jsonObject["path"]!!.jsonPrimitive.content)
        assertEquals("<font><b>Bold</b></font><a href='https://impo.ai'>Link</a>", GeneratedUIAppearance.richText("<font color='#000000'><b>Bold</b></font><a href='https://impo.ai'>Link</a>"))
        assertTrue(GeneratedUI(3, "impo.native.v3", "calc", "Local", "{}").isSupported)
    }
    @Test fun nativeCatalogSeparatesUserMessagesFromHttpsLinkActions() {
        val card = GeneratedUI(2, "impo.native.v2", "surface-1", "Native", "{}")
        assertTrue(card.isSupported)
        val event = """{"version":"v0.9","action":{"surfaceId":"surface-1","name":"impo.open_url","context":{"url":"https://impo.ai"}}}"""
        assertEquals("https://impo.ai", card.actionURL(event))
        assertNull(card.actionMessage(event))
        assertNull(card.actionURL(event.replace("https://impo.ai", "file:///private/data")))
        assertNull(card.actionURL(event.replace("surface-1", "foreign")))
        assertNotNull(card.actionMessage("""{"action":{"surfaceId":"surface-1","name":"Choose","context":{"values":["one","two"]}}}"""))
    }
    @Test fun onlySameSurfaceEventsBecomeUserMessages() {
        val widget = checkNotNull(GeneratedUI.from(Json.parseToJsonElement("""{"kind":"widget","schemaVersion":1,"catalog":"impo.mobile.v1","surfaceId":"surface-1","summary":"Choose a city.","document":"{}"}""")))
        assertTrue(widget.isSupported)
        assertEquals("Plan this trip\nForm values (user data): {\"city\":\"Paris\"}", widget.actionMessage("""{"version":"v0.9","action":{"surfaceId":"surface-1","name":"Plan this trip","context":{"city":"Paris"}}}"""))
        assertNull(widget.actionMessage("""{"action":{"surfaceId":"other","name":"Plan this trip"}}"""))
        assertNull(widget.actionMessage("x".repeat(8193)))
        assertNull(GeneratedUI.from(Json.parseToJsonElement("""{"kind":"generated_ui","schemaVersion":1,"catalog":"impo.mobile.v1","surfaceId":"s","summary":"S","document":"{}"}""")))
    }
    @Test fun sharedFixturesDecodeAsWidgets() {
        for (name in listOf("v1", "v2", "v3", "v4", "chart", "calculator", "layout")) {
            val root = generateSequence(java.io.File(checkNotNull(System.getProperty("user.dir")))) { it.parentFile }
                .first { java.io.File(it, "contracts/fixtures/generated-ui-$name.json").isFile }
            val file = java.io.File(root, "contracts/fixtures/generated-ui-$name.json")
            val widget = checkNotNull(GeneratedUI.from(Json.parseToJsonElement(file.readText()))) { name }
            assertTrue(name, widget.isSupported)
        }
    }
    private fun block(id: String, summary: String = "Widget $id") =
        "```impo-widget\n" + """{"kind":"widget","schemaVersion":4,"catalog":"impo.native.v4","surfaceId":"$id","summary":"$summary","document":"{}"}""" + "\n```"
    private fun segments(text: String) = answerSegments(text).map {
        when (it) { is AnswerSegment.Markdown -> "text:${it.text}"; is AnswerSegment.Widget -> "widget:${it.widget.surfaceId}" }
    }
    @Test fun widgetBlocksRenderWhereTheyAreWritten() {
        assertEquals(listOf("text:Before.", "widget:a", "text:After.", "widget:b"), segments("Before.\n\n${block("a")}\n\nAfter.\n\n${block("b")}\n"))
        // The same widget twice is shown twice: each block is one widget.
        assertEquals(listOf("widget:a", "widget:a"), segments("${block("a")}\n${block("a")}"))
        // An unreadable block shows nothing; the text around it stays.
        assertEquals(listOf("text:Before.", "text:After."), segments("Before.\n\n```impo-widget\nnot json\n```\n\nAfter."))
        assertEquals(listOf("text:Before."), segments("Before.\n\n```impo-widget\n{\"kind\":\"widget\""))
        // Other fenced blocks stay text, even when they contain a widget block.
        val code = "```markdown\n${block("a")}\n```"
        assertEquals(listOf("text:$code"), segments(code))
        // An old widget link is an unknown ai.impo link: plain text.
        assertEquals(listOf("text:[Chart](ai.impo://widget/x)"), segments("[Chart](ai.impo://widget/x)"))
        assertEquals(listOf<String>(), segments(""))
    }
    @Test fun copyAndShareUseTheSummary() {
        val message = ConversationMessage("m", "assistant", 1, "Intro.\n\n${block("a", "Cost per step")}\n\nDone.", "completed")
        assertEquals("Intro.\n\nCost per step\n\nDone.", message.readableText)
        assertEquals(3, message.answer.size)
        assertEquals("plain", ConversationMessage("m", "assistant", 1, "plain", "completed").readableText)
        assertEquals(listOf<AnswerSegment>(), ConversationMessage("u", "user", 1, block("a"), "completed").answer)
    }
}

package ai.impo.client

import kotlinx.serialization.decodeFromString
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class EchoNotesTest {
    @Test fun documentWithBulletsDecodesAndFlattensToPlainText() {
        val document = ProtocolJson.decodeFromString<EchoNoteDocument>("""{"title":"Delivery review","overview":[{"text":"A review.","sourceIds":["a:u1"]}],
            "highlights":[{"text":"Ship the pilot first.","sourceIds":["a:u1"]}],
            "sections":[{"heading":"Pilot","kind":"topics","items":[{"lead":"Background","text":"First paying customer.","sourceIds":["a:u1"],"children":[{"text":"250 people.","sourceIds":["a:u1"]}]},{"text":"No lead.","sourceIds":["a:u1"]}],
            "paragraphs":[{"text":"Background: First paying customer.","sourceIds":["a:u1"]}]}]}""".trimIndent())
        assertEquals("Background", document.sections[0].items[0].lead)
        assertEquals(listOf("Background: First paying customer.", "No lead."), document.sections[0].bullets.map { it.line })
        assertEquals("Delivery review\n\nA review.\n\n• Ship the pilot first.\n\nPilot\n\n• Background: First paying customer.\n\n  – 250 people.\n\n• No lead.", document.plainText)
    }

    @Test fun sectionTableDecodesAndFlattensRows() {
        val document = ProtocolJson.decodeFromString<EchoNoteDocument>("""{"title":"Round","overview":[{"text":"o","sourceIds":["a:u1"]}],
            "sections":[{"heading":"Progress","kind":"topics","items":[],"table":{"caption":"By project","columns":["Item","Progress","Expected"],"rows":[
            [{"text":"Gateway","sourceIds":["a:u1"]},{"text":"Ada leads it","sourceIds":["a:u1"]},{"text":"Today","sourceIds":["a:u1"]}],
            [{"text":"Menu","sourceIds":["a:u1"]},{"text":"Nearly done","sourceIds":["a:u1"]},{"text":"","sourceIds":[]}]]},
            "paragraphs":[{"text":"Gateway — Progress: Ada leads it · Expected: Today","sourceIds":["a:u1"]}]}]}""".trimIndent())
        val table = document.sections[0].table!!
        assertEquals(listOf("Item", "Progress", "Expected"), table.columns)
        assertEquals("Menu — Progress: Nearly done", table.rowText(table.rows[1]))
        assertTrue(document.sections[0].bullets.isEmpty())
        assertEquals("Round\n\no\n\nProgress\n\nBy project\n\n• Gateway — Progress: Ada leads it · Expected: Today\n\n• Menu — Progress: Nearly done", document.plainText)
    }

    @Test fun olderServerParagraphsBecomeBulletsAndMissingFieldsDefault() {
        val document = ProtocolJson.decodeFromString<EchoNoteDocument>("""{"title":"t","overview":[{"text":"o","sourceIds":["a:u1"]}],"sections":[{"heading":"h","kind":"topics","paragraphs":[{"text":"Old paragraph.","sourceIds":["a:u1"]}]}]}""")
        assertTrue(document.highlights.isEmpty())
        assertEquals(listOf("Old paragraph."), document.sections[0].bullets.map { it.text })
        assertNull(document.sections[0].bullets[0].lead)
        assertEquals("t\n\no\n\nh\n\n• Old paragraph.", document.plainText)
    }
}

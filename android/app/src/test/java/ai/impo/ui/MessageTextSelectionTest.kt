package ai.impo.ui

import org.junit.Assert.*
import org.junit.Test

class MessageTextSelectionTest {
    @Test fun thePressedLineIsTheParagraph() {
        val text = "First line.\nSecond line here.\n\nThird."
        assertEquals("Second line here.", text.substring(paragraphRange(text, 15)!!))
        assertEquals("First line.", text.substring(paragraphRange(text, 0)!!))
        assertEquals("Third.", text.substring(paragraphRange(text, text.length)!!))
    }

    @Test fun aBlankLineSelectsTheWholeMessage() {
        val text = "First.\n\n\nLast.\n"
        assertEquals("First.\n\n\nLast.", text.substring(paragraphRange(text, 7)!!))
    }

    @Test fun surroundingSpaceIsLeftOutAndOffsetsAreClamped() {
        assertEquals("Hello", "  Hello  ".substring(paragraphRange("  Hello  ", 0)!!))
        assertEquals("Hello", "Hello".substring(paragraphRange("Hello", 99)!!))
        assertEquals("Hello", "Hello".substring(paragraphRange("Hello", -3)!!))
    }

    @Test fun nothingToSelectIsNull() {
        assertNull(paragraphRange("", 0))
        assertNull(trimmedRange(" \n ", 0, 3))
    }
}

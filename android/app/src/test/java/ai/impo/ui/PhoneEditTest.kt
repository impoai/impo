package ai.impo.ui

import androidx.compose.ui.text.AnnotatedString
import org.junit.Assert.assertEquals
import org.junit.Test

class PhoneEditTest {
    @Test fun groupsDigitsAndMapsTheCursor() {
        val shown = PhoneGrouping("US").filter(AnnotatedString("4155550100"))
        assertEquals("(415) 555-0100", shown.text.text)
        assertEquals(0, shown.offsetMapping.originalToTransformed(0))
        assertEquals(4, shown.offsetMapping.originalToTransformed(3))
        assertEquals(14, shown.offsetMapping.originalToTransformed(10))
        assertEquals(3, shown.offsetMapping.transformedToOriginal(6))
        assertEquals(10, shown.offsetMapping.transformedToOriginal(14))
    }

    @Test fun partialNumbersStayInBounds() {
        val shown = PhoneGrouping("US").filter(AnnotatedString("4155"))
        assertEquals(4, shown.text.text.count { it.isDigit() })
        for (offset in 0..4) assertEquals(true, shown.offsetMapping.originalToTransformed(offset) in 0..shown.text.length)
    }
}

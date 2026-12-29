package ai.impo.data

import org.junit.Assert.assertEquals
import org.junit.Test

class TextSizeTest {
    private val systems = listOf(0.9f, 1.0f, 1.3f, 2.0f)

    @Test fun standardFollowsTheSystemOnlyUpToTheLimit() {
        assertEquals(listOf(0.9f, 1.0f, 1.15f, 1.15f), systems.map { TextSize.Standard.applied(it) })
    }

    @Test fun largeAndLargerAreFixedScales() {
        assertEquals(listOf(1.3f, 1.3f, 1.3f, 1.3f), systems.map { TextSize.Large.applied(it) })
        assertEquals(listOf(1.5f, 1.5f, 1.5f, 1.5f), systems.map { TextSize.Larger.applied(it) })
    }

    @Test fun followSystemPassesTheSystemScaleThrough() {
        assertEquals(systems, systems.map { TextSize.System.applied(it) })
    }

    @Test fun storedValuesReadBackAndAnythingElseIsStandard() {
        assertEquals(listOf("standard", "large", "larger", "system"), TextSize.entries.map { it.value })
        for (size in TextSize.entries) assertEquals(size, TextSize.from(size.value))
        assertEquals(TextSize.Standard, TextSize.from(null))
        assertEquals(TextSize.Standard, TextSize.from("huge"))
    }
}

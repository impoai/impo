package ai.impo.ui

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class InAppLinksTest {
    @Test fun onlyUnknownImpoRoutesNeedAnUpdate() {
        for (address in listOf("ai.impo://arcade/new", "AI.IMPO://family/books/1", "ai.impo://reply/v2")) {
            assertTrue(address, linkNeedsUpdate(address))
            assertFalse(isSafeResponseLink(address))
        }
        for (address in listOf("ai.impo://reply", "ai.impo://photos/other/id", "ai.impo://family/trail/person",
            "ai.impo://family/photos/1", "ai.impo://files/id?v=2", "ai.impo://user@new", "javascript:alert(1)",
            "https://example.org/ai.impo://arcade", "ai.impo://join?code=example", "ai.impo://game/u-000000000000000000a1/2", "ai.impo://game/orbit")) {
            assertFalse(address, linkNeedsUpdate(address))
        }
    }
}

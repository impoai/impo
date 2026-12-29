package ai.impo.client

import org.junit.Assert.*
import org.junit.Test

class ConversationJumpTest {
    @Test fun aRowThatMovesDownWhileTheListFollowsIsAJump() {
        val detector = ConversationJumpDetector()
        val rows = listOf("a", "b", "c")
        assertTrue(detector.pass(listOf("a", "b"), listOf("a" to 60.0, "b" to 0.0), true, 0.0, "open").isEmpty())
        assertTrue("a new row under them moves rows up, which is not a jump",
            detector.pass(rows, listOf("a" to 110.0, "b" to 50.0, "c" to 0.0), true, 0.1, "send").isEmpty())
        assertEquals(listOf(ConversationJump(ConversationJump.Kind.MovedDown, "a", 2, 32.0, "receipt")),
            detector.pass(rows, listOf("a" to 78.0, "b" to 18.0, "c" to 0.0), true, 0.2, "receipt"))
        assertTrue("less than the tolerance is rounding",
            detector.pass(rows, listOf("a" to 77.5, "b" to 17.5, "c" to 0.0), true, 0.3, "stream").isEmpty())
        assertTrue("a pass while the reader scrolls is not measured", detector.pass(rows, listOf("a" to 10.0), false, 0.4, "scroll").isEmpty())
        assertTrue("nor is the first pass after it", detector.pass(rows, listOf("a" to 0.0), true, 0.5, "scroll").isEmpty())
    }

    @Test fun aRowThatLeavesAndComesBackWithinTwoSecondsIsAJump() {
        val detector = ConversationJumpDetector()
        detector.pass(listOf("a", "b"), emptyList(), true, 0.0, "open")
        assertTrue(detector.pass(listOf("a"), emptyList(), true, 1.0, "page").isEmpty())
        assertEquals(listOf(ConversationJump(ConversationJump.Kind.Returned, "b", 1, 0.5, "page")),
            detector.pass(listOf("a", "b"), emptyList(), true, 1.5, "page"))
        detector.pass(listOf("a"), emptyList(), true, 2.0, "page")
        assertTrue("later than the window it is a new row", detector.pass(listOf("a", "b"), emptyList(), true, 4.5, "page").isEmpty())
    }
}

package ai.impo.client

import org.junit.Assert.assertEquals
import org.junit.Test

class GapRowsTest {
    @Test fun eachGapSitsAboveTheFirstRowItReaches() {
        val rows = listOf(10, 11, 30, 31, null, 60)
        val placed = gapRows(listOf(SyncGap(0, 10), SyncGap(11, 30), SyncGap(31, 50), SyncGap(60, 90)), rows)
        assertEquals("the oldest gap is above the first row", listOf(SyncGap(0, 10)), placed[0])
        assertEquals(listOf(SyncGap(11, 30)), placed[2])
        assertEquals("a local row without a sequence does not take a gap", listOf(SyncGap(31, 50)), placed[5])
        assertEquals("a gap above every row goes after the last one", listOf(SyncGap(60, 90)), placed[rows.size])
        assertEquals(emptyMap<Int, List<SyncGap>>(), gapRows(emptyList(), rows))
    }
}

package ai.impo.ui

import org.junit.Assert.*
import org.junit.Test

/** contracts/family-everyday.md, Locations: the Home tab sheet's three heights and the chip that shows open (dp, density 1). */
class FamilySheetLayoutTest {
    @Test fun thePeekShowsTheHeaderAndTheTopOfTheFirstCard() {
        // A 700 dp page with a 150 dp header: 150 + 112 = 262 at the peek, 58% of the page at half, 8 dp short of full.
        val layout = FamilySheetLayout(700f, 150f)
        assertEquals(262f, layout.peek, .01f)
        assertEquals(406f, layout.half, .01f)
        assertEquals(692f, layout.full, .01f)
        // A short header still peeks 230; a tall one (the access notice above the title) stops at half the page.
        assertEquals(230f, FamilySheetLayout(700f, 60f).peek, .01f)
        assertEquals(350f, FamilySheetLayout(700f, 300f).peek, .01f)
        // Half stays 80 above the peek on a short page, and full never goes below half.
        val short = FamilySheetLayout(400f, 150f)
        assertEquals(200f, short.peek, .01f)
        assertEquals(280f, short.half, .01f)
        assertEquals(392f, short.full, .01f)
        // Pixels: every dp length scales with the density.
        val dense = FamilySheetLayout(1400f, 300f, unit = 2f)
        assertEquals(524f, dense.peek, .01f)
        assertEquals(1384f, dense.full, .01f)
    }

    @Test fun aReleasedSheetRestsWhereItWouldCoast() {
        val layout = FamilySheetLayout(700f, 150f)
        // Let go at rest: the nearest height.
        assertEquals(FamilySheetDetent.Peek, layout.settle(300f, 0f))
        assertEquals(FamilySheetDetent.Half, layout.settle(400f, 0f))
        assertEquals(FamilySheetDetent.Full, layout.settle(600f, 0f))
        // A flick up from the peek coasts past half (0.2 s at 1,500 dp/s is 300 dp); a flick down from full lowers it.
        assertEquals(FamilySheetDetent.Full, layout.settle(262f, -1500f))
        assertEquals(FamilySheetDetent.Half, layout.settle(692f, 1500f))
        assertEquals(FamilySheetDetent.Peek, layout.settle(692f, 3000f))
    }

    @Test fun aFingerTakesItFromBelowThePeekToFull() {
        val layout = FamilySheetLayout(700f, 150f)
        assertEquals(183.4f, layout.clamp(0f), .01f)
        assertEquals(692f, layout.clamp(900f), .01f)
        assertEquals(500f, layout.clamp(500f), .01f)
    }

    @Test fun theControlsGoOnceTheSheetIsWellAboveHalf() {
        val layout = FamilySheetLayout(700f, 150f)
        assertTrue(layout.controlsShown(layout.peek))
        assertTrue(layout.controlsShown(layout.half + 40f))
        assertFalse(layout.controlsShown(layout.half + 41f))
        assertFalse(layout.controlsShown(layout.full))
    }

    @Test fun theOpenChipIsTheFirstSectionAFifthOnScreen() {
        // Four sections 300 tall each, one after another; the list shows 400.
        val tops = listOf(0f, 300f, 600f, 900f); val heights = listOf(300f, 300f, 300f, 300f)
        assertEquals(0, familyOpenSection(tops, heights, scroll = 0f, viewport = 400f))
        // 60 of People still on screen is a fifth: People stays open; 59 is not.
        assertEquals(0, familyOpenSection(tops, heights, scroll = 240f, viewport = 400f))
        assertEquals(1, familyOpenSection(tops, heights, scroll = 241f, viewport = 400f))
        assertEquals(3, familyOpenSection(tops, heights, scroll = 900f, viewport = 400f))
        // Sections not measured yet do not count.
        assertNull(familyOpenSection(listOf(0f, 0f), listOf(0f, 0f), scroll = 0f, viewport = 400f))
    }
}

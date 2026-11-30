package ai.impo.ui

import org.junit.Assert.assertEquals
import org.junit.Test

class GadgetNavigationTest {
    @Test fun homeSelectsTheTappedPairingAndReturnsToHome() {
        val first = GadgetNavigation.fromFamilyHome("first")
        val second = GadgetNavigation.fromFamilyHome("second-offline")
        assertEquals("family-gadget/first", first.route)
        assertEquals("second-offline", second.pairingId)
        assertEquals("family-gadget/second-offline", second.route)
        assertEquals("location", second.returnRoute)
    }

    @Test fun pairingStaysOneRouteSegment() {
        assertEquals("family-gadget/a%2Fb%20c", GadgetNavigation.fromFamilyHome("a/b c").route)
    }

    @Test fun listSelectionReturnsToGadgets() {
        assertEquals("gadgets", GadgetNavigation("second").returnRoute)
    }
}

package ai.impo.client

import org.junit.Assert.*
import org.junit.Test

class LiveChoiceTest {
    private fun gadget(id: String, online: Boolean) = Gadget(pairingId = id, nodeId = id, name = id, online = online)

    @Test fun noGadgetsAsksToPairOne() {
        assertEquals(LiveChoice.NonePaired, liveChoice(emptyList()))
        assertEquals("Pair a gadget to go Live with it.", liveChoice(emptyList()).notice)
    }

    @Test fun offlineGadgetsOpenNothing() {
        val choice = liveChoice(listOf(gadget("lamp", false), gadget("desk", false)))
        assertEquals(LiveChoice.NoneOnline, choice)
        assertEquals("None of your gadgets is online.", choice.notice)
    }

    @Test fun theOnlyOnlineGadgetStartsAtOnce() {
        val desk = gadget("desk", true)
        val choice = liveChoice(listOf(gadget("lamp", false), desk))
        assertEquals(LiveChoice.Start(desk), choice)
        assertNull(choice.notice)
    }

    @Test fun severalOnlineGadgetsArePickedFromOnlineOnes() {
        val desk = gadget("desk", true); val cam = gadget("cam", true)
        assertEquals(LiveChoice.Pick(listOf(desk, cam)), liveChoice(listOf(desk, gadget("lamp", false), cam)))
    }
}

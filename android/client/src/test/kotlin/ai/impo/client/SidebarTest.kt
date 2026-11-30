package ai.impo.client

import org.junit.Assert.*
import org.junit.Test

class SidebarTest {
    private fun gadget(id: String, online: Boolean) = Gadget(pairingId = id, nodeId = "node-$id", name = "Gadget $id", online = online)

    @Test fun theGadgetsHintCountsWhatIsOnlineElseWhatThereIs() {
        assertNull("nothing until the list has loaded", SidebarHints.gadgets(emptyList(), loaded = false))
        assertEquals("Set up a gadget", SidebarHints.gadgets(emptyList(), loaded = true))
        assertEquals("1 gadget", SidebarHints.gadgets(listOf(gadget("a", false)), loaded = true))
        assertEquals("3 gadgets", SidebarHints.gadgets(listOf(gadget("a", false), gadget("b", false), gadget("c", false)), loaded = true))
        assertEquals("1 online", SidebarHints.gadgets(listOf(gadget("a", false), gadget("b", true)), loaded = true))
        assertEquals("2 online", SidebarHints.gadgets(listOf(gadget("a", true), gadget("b", true), gadget("c", false)), loaded = true))
    }

    @Test fun theRewindHintSaysWhatRunsThenWhatWaits() {
        assertEquals("Recording", SidebarHints.rewind(recording = true, paused = false, waiting = 2))
        assertEquals("Paused", SidebarHints.rewind(recording = false, paused = true, waiting = 2))
        assertEquals("1 waiting to upload", SidebarHints.rewind(recording = false, paused = false, waiting = 1))
        assertEquals("3 waiting to upload", SidebarHints.rewind(recording = false, paused = false, waiting = 3))
        assertEquals("Record a conversation", SidebarHints.rewind(recording = false, paused = false, waiting = 0))
        assertEquals(2, SidebarHints.waitingRewinds(localRecordings = 2, pendingBatches = 9))
        assertEquals("audio batches of a listed recording count as one", 1, SidebarHints.waitingRewinds(localRecordings = 0, pendingBatches = 9))
        assertEquals(0, SidebarHints.waitingRewinds(localRecordings = 0, pendingBatches = 0))
    }

    @Test fun theDockNoteShowsInPersonalUntilClosedOrUsed() {
        assertTrue(DockMoveNote.shown(family = false, closed = false))
        assertFalse("closed on this device", DockMoveNote.shown(family = false, closed = true))
        assertFalse("a Family's dock never had Gadgets", DockMoveNote.shown(family = true, closed = false))
        assertTrue(DockMoveNote.closedBy("gadgets"))
        assertTrue(DockMoveNote.closedBy("memories"))
        for (route in listOf("chat", "brief", "browser", "location", "settings", "scheduled-tasks")) assertFalse(route, DockMoveNote.closedBy(route))
        assertEquals("Gadgets and Rewind moved here from the dock.", DockMoveNote.text)
        assertEquals("Dismiss", DockMoveNote.dismiss)
    }
}

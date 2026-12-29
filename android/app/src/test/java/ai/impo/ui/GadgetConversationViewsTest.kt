package ai.impo.ui

import ai.impo.client.GadgetOrigin
import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.Instant
import java.time.ZoneId

class GadgetConversationViewsTest {
    @get:org.junit.Rule val translations: org.junit.rules.TestRule = ai.impo.TestAppCatalog()
    private val live = GadgetOrigin.LiveSession(Instant.parse("2026-10-24T10:00:00Z"), Instant.parse("2026-10-24T10:06:10Z"), emptyList())

    @Test fun copyNamesTheGadgetOrFallsBack() {
        assertEquals("Said to Desk companion", saidToCaption("Desk companion"))
        assertEquals("Spoken aloud", SpokenCaption)
        assertEquals("Desk companion", gadgetReplyLabel("Desk companion"))
        assertEquals("Your gadget", gadgetReplyLabel(null))
        assertEquals("Live with Desk companion", liveSheetTitle("Desk companion"))
        assertEquals("Said to your gadget", saidToCaption(null))
        assertEquals("Your gadget", gadgetReplyLabel(" "))
        assertEquals("Live with your gadget", liveSheetTitle(null))
        assertEquals("Live · 6 min", liveRowLabel(live))
    }

    @Test fun liveLinesNameTheSpeaker() {
        assertEquals("You: How long?", liveLineText(GadgetOrigin.LiveLine(true, "How long?"), "Desk companion"))
        assertEquals("Desk companion: Nine minutes.", liveLineText(GadgetOrigin.LiveLine(false, "Nine minutes."), "Desk companion"))
        assertEquals("Your gadget: Nine minutes.", liveLineText(GadgetOrigin.LiveLine(false, "Nine minutes."), null))
    }

    @Test fun eventRowShowsLocalTimeAndLabel() {
        val time = gadgetEventTime("2026-10-24T09:05:00Z", hour24 = true, ZoneId.of("Asia/Shanghai"))
        assertEquals("17:05", time)
        assertEquals("5:05 PM", gadgetEventTime("2026-10-24T09:05:00Z", hour24 = false, ZoneId.of("Asia/Shanghai")))
        assertEquals("17:05 · Lifted from the desk.", eventRowLabel(time, "Lifted from the desk."))
        assertEquals("Desk companion: Lifted from the desk., 17:05", eventContentDescription("Desk companion", "Lifted from the desk.", time))
        assertEquals("Your gadget: Shaken", eventContentDescription(null, "Shaken", gadgetEventTime(null, hour24 = true)))
        assertEquals("Shaken", eventRowLabel(gadgetEventTime("not a time", hour24 = false), "Shaken"))
    }
}

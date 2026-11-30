package ai.impo.ui

import ai.impo.client.Connector
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** contracts/main-chat-opening.md: which set-up rows lead the Main Chat opening. */
class OpeningSetupTest {
    private fun connector(toolkit: String, status: String) = Connector(toolkit, toolkit, status)

    @Test fun connectAndRewindLeadWhileMissing() {
        assertEquals(listOf(OpeningSetup.Connect, OpeningSetup.Rewind), openingSetup(listOf(connector("gmail", "disconnected")), false, 0, false))
        assertEquals("Connect Gmail and Calendar", connectCopy(gmail = false, calendar = false)?.first)
        assertEquals("Connect your calendar", connectCopy(gmail = true, calendar = false)?.first)
        assertEquals("Connect Gmail", connectCopy(gmail = false, calendar = true)?.first)
    }

    @Test fun connectedOrExpiredAppsAndThePhoneCalendarCount() {
        val linked = listOf(connector("gmail", "expired"), connector("googlecalendar", "disconnected"))
        assertEquals(emptyList<OpeningSetup>(), openingSetup(linked, calendarShared = true, rewinds = 2, recording = false))
        assertEquals(listOf(OpeningSetup.Connect), openingSetup(linked, calendarShared = false, rewinds = 1, recording = false))
        assertNull(connectCopy(gmail = true, calendar = true))
    }

    @Test fun healthShowsOnlyWhereHealthConnectIsAvailableAndUnshared() {
        val linked = listOf(connector("gmail", "connected"), connector("googlecalendar", "connected"))
        assertEquals(listOf(OpeningSetup.Connect, OpeningSetup.Health, OpeningSetup.Rewind),
            openingSetup(listOf(connector("gmail", "disconnected")), false, 0, false, healthAvailable = true, healthShared = false))
        assertEquals(listOf(OpeningSetup.Health), openingSetup(linked, false, 1, false, healthAvailable = true, healthShared = false))
        assertEquals(emptyList<OpeningSetup>(), openingSetup(linked, false, 1, false, healthAvailable = true, healthShared = true))
        assertEquals(emptyList<OpeningSetup>(), openingSetup(linked, false, 1, false, healthAvailable = false, healthShared = false))
    }

    @Test fun unknownFactsAndARunningRewindLeaveRowsOut() {
        assertEquals(emptyList<OpeningSetup>(), openingSetup(null, false, null, false))
        assertEquals(listOf(OpeningSetup.Connect), openingSetup(listOf(connector("gmail", "pending")), false, 0, recording = true))
    }
}

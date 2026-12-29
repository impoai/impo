package ai.impo.ui

import ai.impo.TestAppCatalog
import ai.impo.client.Connector
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestRule

class OpeningSetupTest {
    @get:Rule val translations: TestRule = TestAppCatalog()

    private fun connector(toolkit: String, status: String) = Connector(toolkit, toolkit, status)

    @Test fun connectionCopyNamesOnlyMissingServices() {
        assertNull(openingConnection(null, calendarShared = false))
        assertEquals("Connect Gmail or Calendar", openingConnection(emptyList(), calendarShared = false)?.title)
        assertEquals("Connect your calendar", openingConnection(listOf(connector("gmail", "connected")), calendarShared = false)?.title)
        assertEquals("Connect Gmail", openingConnection(listOf(connector("googlecalendar", "expired")), calendarShared = false)?.title)
    }

    @Test fun openingCardsCarryTheMissingConnectorsAndTheirLogoUrls() {
        val gmail = connector("gmail", "disconnected").copy(logoURL = "https://example.com/gmail.svg")
        val calendar = connector("googlecalendar", "connected")
        assertEquals(listOf(gmail), openingConnection(listOf(gmail, calendar), calendarShared = false)?.connectors)
    }

    @Test fun theConnectorFallbackUsesAllEightColorsAndStableToolkitKeys() {
        assertEquals((0..7).toSet(), (0..7).map { connectorColorIndex("toolkit_$it") }.toSet())
        assertEquals("iOS paletteIndex for github", 2, connectorColorIndex("github"))
        assertEquals(5, connectorColorIndex("gmail"))
        assertEquals("case does not change the colour", connectorColorIndex("github"), connectorColorIndex("GitHub"))
    }

    @Test fun thePhoneCalendarAndExpiredConnectionsCount() {
        val gmail = listOf(connector("gmail", "expired"))
        assertNull(openingConnection(gmail, calendarShared = true))
        assertNull(openingConnection(gmail + connector("googlecalendar", "connected"), calendarShared = false))
    }
}

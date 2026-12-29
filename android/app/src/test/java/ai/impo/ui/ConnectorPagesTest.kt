package ai.impo.ui

import ai.impo.client.Connector
import org.junit.Assert.assertEquals
import org.junit.Test
import java.util.Locale

class ConnectorPagesTest {
    private val apps = listOf(
        Connector("mail", "Mail", "expired", featured = true),
        Connector("drive", "Drive", "connected"),
        Connector("notes", "Notes", "pending", featured = true),
        Connector("team_tools", "Team tools", "disconnected", kind = "custom_mcp"),
        Connector("calendar", "Calendar", "disconnected", featured = true, description = "Schedule events"),
        Connector("archive_box", "Archive", "disconnected", description = "Keep files"),
    )

    @Test fun shelfKeepsServerOrderAndFeaturesOnlyDisconnectedCatalogApps() {
        assertEquals(apps.take(4), ConnectorPages.active(apps))
        assertEquals(listOf(apps[4]), ConnectorPages.suggested(apps))
    }

    @Test fun catalogIncludesEveryStatusAndMatchesNameToolkitAndDescription() {
        assertEquals(listOf("archive_box", "calendar", "drive", "mail", "notes", "team_tools"),
            ConnectorPages.catalog(apps, " ", Locale.US).map { it.toolkit })
        for ((query, expected) in listOf(" calendar " to apps[4], "_BOX" to apps[5], "EVENTS" to apps[4])) {
            assertEquals(listOf(expected), ConnectorPages.catalog(apps, query, Locale.US))
        }
    }
}

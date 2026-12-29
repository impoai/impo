package ai.impo.client

import ai.impo.*
import ai.impo.ui.AgentSettingsRow
import ai.impo.ui.agentRowTitle

import kotlinx.serialization.json.Json
import org.junit.Assert.*
import org.junit.Test

class ConnectorAttentionTest {
    @get:org.junit.Rule val translations: org.junit.rules.TestRule = ai.impo.TestAppCatalog()
    @Test fun theServerCountIsTheBadgeAndItsOrderIsKept() {
        val shelf = Json { ignoreUnknownKeys = true }.decodeFromString<ConnectorShelf>(
            """{"connectors":[{"toolkit":"gmail","name":"Gmail","status":"expired"},{"toolkit":"googlecalendar","name":"Google Calendar","status":"expired"},{"toolkit":"notion","name":"Notion","status":"connected"}],"expired":2}""")
        assertEquals(2, shelf.expired)
        assertEquals(listOf("gmail", "googlecalendar", "notion"), shelf.connectors.map { it.toolkit })
        assertTrue(shelf.connectors.first().needsReconnect)
    }

    @Test fun labelsCountInTheUsersWords() {
        assertEquals("Agent settings, 2 need reconnecting", connectionsAttentionLabel("Agent settings", 2))
        assertEquals("Apps, 1 needs reconnecting", connectionsAttentionLabel(agentRowTitle(AgentSettingsRow.ExternalServices), 1))
        assertEquals("2 connections need reconnecting", reconnectNotice(2))
        assertEquals("1 connection needs reconnecting", reconnectNotice(1))
    }
}

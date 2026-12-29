package ai.impo.data

import ai.impo.client.*
import org.junit.Assert.*
import org.junit.Test
import java.io.IOException

class KeptAgentToolsTest {
    private val personal = Account("alice", "Alice", null, "https://api.impo.ai", false, "s1")
    private val smiths = personal.copy(context = ActiveContext("f1", "The Smiths"))
    private val gmail = ConnectorShelf(listOf(Connector("gmail", "Gmail", "expired")), expired = 1, customAvailable = true)

    @Test fun eachSpaceKeepsItsOwnBrowserAndServices() {
        val kept = KeptAccountTools().withBrowser(smiths.dataKey, true).withConnectors(smiths.dataKey, gmail).withBrowser(personal.dataKey, false)
        val group = KeptToolRules.state(AppState(account = smiths), kept.space(smiths.dataKey))
        assertTrue(group.browserEnabled)
        assertEquals(listOf("gmail"), group.connectors.map { it.toolkit })
        assertEquals("the red count shows before the first read", 1, group.connectorsExpired)
        assertTrue(group.customConnectorsAvailable)
        val own = KeptToolRules.state(AppState(account = personal), kept.space(personal.dataKey))
        assertFalse(own.browserEnabled)
        assertTrue("Personal never shows the Group's services", own.connectors.isEmpty())
        assertEquals(0, own.connectorsExpired)
        assertEquals(kept, ProtocolJson.decodeFromString(KeptAccountTools.serializer(), ProtocolJson.encodeToString(KeptAccountTools.serializer(), kept)))
    }

    @Test fun nothingKeptChangesNothing() {
        val state = AppState(account = smiths)
        assertEquals(state, KeptToolRules.state(state, KeptAccountTools().space(smiths.dataKey)))
    }

    @Test fun onlyARefusalRemovesBrowser() {
        assertEquals(false, KeptToolRules.browserAfter(ApiException(403, "forbidden", "No")))
        assertEquals(false, KeptToolRules.browserAfter(ApiException(401, "unauthorized", "No")))
        assertNull("a server error keeps what was known", KeptToolRules.browserAfter(ApiException(503, "unavailable", "Later")))
        assertNull("no network keeps what was known", KeptToolRules.browserAfter(IOException("offline")))
    }

    @Test fun thePlanComesFromTheKeptAnswerElseFromAnAnsweredPersonalProfile() {
        val kept = AccountPlan("pro", store = "google")
        val answered = ProfileCache(UserSettings(planPro = true, planStore = "apple", planWillRenew = false), nameRequired = false)
        assertEquals(kept, KeptToolRules.seedPlan(kept, answered))
        assertEquals(AccountPlan("pro", null, null, false, "apple", null), KeptToolRules.seedPlan(null, answered))
        val twice = AccountPlan("pro", null, null, false, "apple", null, true, listOf("google"))
        assertEquals(twice, KeptToolRules.seedPlan(null, answered.copy(settings = answered.settings.copy(planOtherStores = listOf("google")))))
        assertEquals(listOf("google"), twice.otherStores)
        assertEquals("a second subscription in an unnamed store stays known", emptyList<String>(),
            KeptToolRules.seedPlan(null, answered.copy(settings = answered.settings.copy(planOtherStores = emptyList())))?.otherStores)
        assertNull("defaults the server never answered are not a plan", KeptToolRules.seedPlan(null, ProfileCache()))
        assertNull(KeptToolRules.seedPlan(null, null))
        assertEquals(kept, KeptAccountTools().withPlan(AccountPlan("free")).withPlan(kept).plan)
    }
    @Test fun aRefusedShelfReadForgetsTheKeptApps() {
        val kept = KeptAccountTools().withConnectors(smiths.dataKey, gmail).withConnectors(personal.dataKey, gmail)
        val refused = kept.withConnectors(smiths.dataKey, null)
        val group = KeptToolRules.state(AppState(account = smiths), refused.space(smiths.dataKey))
        assertTrue("a 401 or 403 leaves no old apps on the shelf", group.connectors.isEmpty())
        assertEquals(0, group.connectorsExpired)
        assertEquals("Personal keeps its own shelf", listOf("gmail"), KeptToolRules.state(AppState(account = personal), refused.space(personal.dataKey)).connectors.map { it.toolkit })
        val shown = KeptToolRules.state(AppState(account = smiths), kept.space(smiths.dataKey)).withoutConnectorShelf()
        assertTrue(shown.connectors.isEmpty())
        assertFalse(shown.customConnectorsAvailable)
        assertEquals(0, shown.connectorsExpired)
    }
}

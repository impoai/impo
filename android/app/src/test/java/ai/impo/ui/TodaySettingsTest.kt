package ai.impo.ui

import ai.impo.TestAppCatalog
import ai.impo.client.BriefSettings
import ai.impo.client.Family
import ai.impo.client.FamilyPerson
import ai.impo.client.ProtocolJson
import ai.impo.data.Account
import ai.impo.data.ActiveContext
import ai.impo.data.AppState
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestRule

class TodaySettingsTest {
    @get:Rule val translations: TestRule = TestAppCatalog()

    @Test fun sharedSettingsRequireTheOriginalLoginSpaceAndCurrentManagerRole() {
        val personal = Account("a", "Alice", null, "https://api.example.invalid", false, "login")
        val group = personal.copy(context = ActiveContext("group", "Friends", "admin"))
        val family = Family("group", "Friends", "admin", FamilyPerson("owner", "Owner"))
        val state = AppState(account = group, family = family)
        assertTrue(state.mayEditAgent(group.contextScope))
        assertTrue(state.copy(family = family.copy(role = "owner")).mayEditAgent(group.contextScope))
        assertFalse(state.copy(family = family.copy(role = "member")).mayEditAgent(group.contextScope))
        assertFalse(state.copy(family = null).mayEditAgent(group.contextScope))
        assertFalse(state.mayEditAgent(personal.contextScope))
        assertFalse(state.mayEditAgent(group.copy(sessionId = "new").contextScope))
        assertFalse(state.mayEditAgent(group.copy(baseUrl = "https://other.example.invalid").contextScope))
        assertTrue(AppState(account = personal).mayEditAgent(personal.contextScope))
        assertFalse(AppState().mayEditAgent(null))
    }

    @Test fun missingSettingsMeanSuggestionsAreOn() {
        assertTrue(BriefSettings().enabled)
        assertTrue(ProtocolJson.decodeFromString<BriefSettings>("""{"userId":"alice","topics":[],"updatedAt":"2026-10-26T00:00:00Z"}""").enabled)
        assertFalse(ProtocolJson.decodeFromString<BriefSettings>("""{"enabled":false}""").enabled)
    }
    @Test fun helpTextNamesTheFourHourCheckAndQuietHours() {
        assertTrue("about every four hours" in TODAY_SUGGESTIONS_HELP)
        assertTrue("between 23:00 and 07:00" in TODAY_SUGGESTIONS_HELP)
    }
}

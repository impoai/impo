package ai.impo.ui

import ai.impo.client.BriefSettings
import ai.impo.client.ProtocolJson
import org.junit.Assert.*
import org.junit.Test

class TodaySettingsTest {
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

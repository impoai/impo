package ai.impo.client

import kotlinx.serialization.json.Json
import org.junit.Assert.*
import org.junit.Test

class GeneratedUITest {
    @Test fun historyParsesCardsAndOnlySameSurfaceEventsBecomeUserMessages() {
        val part = Json.parseToJsonElement("""{"type":"dynamic-tool","toolName":"impo_publish_ui","state":"output-available","output":{"kind":"generated_ui","schemaVersion":1,"catalog":"impo.mobile.v1","surfaceId":"surface-1","title":"Trip planner","summary":"Choose a city.","height":240,"document":"{}"}}""")
        val card = checkNotNull(GeneratedUI.fromPart(part))
        assertTrue(card.isSupported)
        assertEquals("Trip planner: Plan this trip\nForm values (user data): {\"city\":\"Paris\"}", card.actionMessage("""{"version":"v0.9","action":{"surfaceId":"surface-1","name":"Plan this trip","context":{"city":"Paris"}}}"""))
        assertNull(card.actionMessage("""{"action":{"surfaceId":"other","name":"Plan this trip"}}"""))
        assertNull(card.actionMessage("x".repeat(8193)))
        assertNull(GeneratedUI.fromPart(Json.parseToJsonElement("""{"type":"text","text":"not a card"}""")))
    }
}

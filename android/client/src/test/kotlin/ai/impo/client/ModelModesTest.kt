package ai.impo.client

import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.*
import org.junit.Test

class ModelModesTest {
    private val models = ModelCatalog(listOf(AgentModelChoice("default", "Default model", "anthropic"), AgentModelChoice("second", "Second model", "openai")),
        listOf(AgentModelChoice("debug", "Debug model", "future-maker")))
    @Test fun serverOrderDefinesDefaultAndSavedDebugChoiceStaysVisible() {
        assertEquals("default", models.selectedModel(null))
        assertNull(models.powerChoice("default"))
        assertEquals("second", models.powerChoice("second"))
        assertEquals("Balanced", modelSummary("Balanced", "second", models))
        assertEquals("Power · Default model", modelSummary("Power", null, models))
        assertEquals("Power · Debug model", modelSummary("Power", "debug", models))
        assertEquals("Other", modelMakerName("future-maker"))
        assertEquals("OpenAI", modelMakerName("openai"))
    }
    @Test fun absentClearAndChoiceRemainDistinctAcrossPersistenceAndMergedEdits() {
        assertFalse(ProtocolJson.parseToJsonElement(ProtocolJson.encodeToString(ProfileUpdate())).jsonObject.containsKey("model"))
        val clear = powerModelUpdate(null)
        val restored = ProtocolJson.decodeFromString<ProfileUpdate>(ProtocolJson.encodeToString(clear))
        assertNotNull(restored.model)
        assertNull(restored.model!!.id)
        assertEquals(clear, powerModelUpdate("second") + clear)
        assertEquals("second", (clear + powerModelUpdate("second")).model?.id)
        assertEquals("Power", powerModelUpdate("debug", true).mode)
        assertNull(powerModelUpdate("second").mode)
        assertEquals("New name", (clear + ProfileUpdate(assistantName = "New name")).assistantName)
        assertNotNull((clear + ProfileUpdate(assistantName = "New name")).model)
    }
}

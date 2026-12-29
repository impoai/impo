package ai.impo.client

import ai.impo.*

import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.*
import org.junit.Test

class ModelModesTest {
    @get:org.junit.Rule val translations: org.junit.rules.TestRule = ai.impo.TestAppCatalog()
    private val models = ModelCatalog(listOf(AgentModelChoice("default", "Default model", "anthropic"), AgentModelChoice("second", "Second model", "openai")),
        listOf(AgentModelChoice("debug", "Debug model", "future-maker")))
    @Test fun serverOrderDefinesDefaultAndSavedDebugChoiceStaysVisible() {
        assertEquals("default", models.selectedModel(null))
        assertNull(models.powerChoice("default"))
        assertEquals("second", models.powerChoice("second"))
        assertEquals("Balanced", modelSummary("Balanced", "second", models))
        assertEquals("Power · Default model", modelSummary("Power", null, models))
        assertEquals("Power", modelSummary("Power", "debug", models))
        assertEquals("Power · Debug model", modelSummary("Power", "debug", models.copy(admin = true)))
        assertEquals("Other", modelMakerName("future-maker"))
        assertEquals("OpenAI", modelMakerName("openai"))
    }
    @Test fun chineseSummaryIgnoresSavedModelsAndCachedAdminChoices() {
        for (tag in listOf("zh-CN", "zh-TW")) {
            AppLocale.catalog = TestAppCatalog(java.util.Locale.forLanguageTag(tag))
            assertEquals("Pro", modelSummary("Power", null, null))
            for (id in listOf(null, "kimi-k3.1-pro", "second", "debug")) {
                assertEquals("Pro", modelSummary("Power", id, models.copy(admin = true)))
            }
            assertEquals("均衡", modelSummary("Balanced", "second", models))
        }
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
        assertEquals("New name", (clear + ProfileUpdate(displayName = "New name")).displayName)
        assertNotNull((clear + ProfileUpdate(displayName = "New name")).model)
    }
}

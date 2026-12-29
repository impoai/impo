package ai.impo.ui

import ai.impo.AppLocale
import ai.impo.TestAppCatalog
import ai.impo.client.AgentModelChoice
import ai.impo.client.ModelCatalog
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestRule
import java.util.Locale

class ModelMakersTest {
    @get:Rule val translations: TestRule = TestAppCatalog()
    private val saved = AgentModelChoice("kimi-k3.1-pro", "Kimi", "moonshot")
    private val catalog = ModelCatalog(listOf(saved), listOf(saved), admin = true)

    @Test fun otherInterfacesKeepTheFullResponse() {
        assertSame(catalog, visibleModelCatalog(catalog))
    }

    @Test fun chineseInterfacesHideEvenACachedAdministratorCatalog() {
        for (tag in listOf("zh-CN", "zh-TW")) {
            AppLocale.catalog = TestAppCatalog(Locale.forLanguageTag(tag))
            assertNull(visibleModelCatalog(catalog))
        }
    }
}

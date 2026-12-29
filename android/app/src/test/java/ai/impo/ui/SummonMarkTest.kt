package ai.impo.ui

import ai.impo.AppLocale
import ai.impo.FamilyText
import ai.impo.R
import ai.impo.TestAppCatalog
import ai.impo.appString
import ai.impo.client.MainChatComposerMode
import ai.impo.client.SummonMark
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestRule

class SummonMarkTest {
    @get:Rule val translations: TestRule = TestAppCatalog()

    private fun value(mark: SummonMark) = mark.accessibilityValue?.let { appString(it) }

    @Test fun eachStateHasItsLookAndAccessibilityValue() {
        val off = ComposerAsk(on = false, set = {})
        val on = ComposerAsk(on = true, set = {})
        val personal = ComposerAsk(on = false, set = {}, mode = MainChatComposerMode.Personal)
        assertEquals(listOf(SummonMark.Off, SummonMark.On, SummonMark.Personal), listOf(off, on, personal).map { it.mark })
        assertEquals("Off", value(off.mark))
        assertEquals("On", value(on.mark))
        assertNull("Personal is an image", value(personal.mark))
        assertEquals("the label never changes with the state", "Summon Impo", appString(R.string.chat_ask_impo))
        assertEquals("Impo", appString(R.string.summon_impo_mark))
        AppLocale.catalog = TestAppCatalog(Locale.forLanguageTag("zh-CN"))
        assertEquals(listOf("已关闭", "已开启"), listOf(off, on).map { value(it.mark) })
        assertEquals("召唤应诺", appString(R.string.chat_ask_impo))
        AppLocale.catalog = TestAppCatalog(Locale.forLanguageTag("zh-TW"))
        assertEquals(listOf("已關閉", "已開啟"), listOf(off, on).map { value(it.mark) })
    }

    @Test fun personalUsesTheAgentComposerWithItsOwnPlaceholder() {
        val personal = ComposerAsk(on = false, set = {}, mode = MainChatComposerMode.Personal)
        assertTrue(personal.agentStyle)
        assertFalse(personal.summoning)
        assertFalse("no Ask once in Personal", personal.asksOnce)
        assertEquals("Say something to Impo…", appString(personal.placeholder))
        assertEquals("Message the group…", appString(ComposerAsk(on = false, set = {}).placeholder))
        assertEquals("Impo is summoned. Say something…", appString(ComposerAsk(on = true, set = {}).placeholder))
        assertTrue(ComposerAsk(on = false, set = {}).asksOnce)
        AppLocale.catalog = TestAppCatalog(Locale.forLanguageTag("zh-CN"))
        assertEquals("跟应诺说点什么…", appString(personal.placeholder))
        assertEquals("发消息到群里…", appString(ComposerAsk(on = false, set = {}).placeholder))
        AppLocale.catalog = TestAppCatalog(Locale.forLanguageTag("zh-TW"))
        assertEquals("跟應諾說點什麼…", appString(personal.placeholder))
    }

    @Test fun theIntroNamesTheLogo() {
        assertEquals("Summon this group's Impo", appString(R.string.group_agent_intro_title))
        assertEquals("Tap the Impo logo to ask Impo", FamilyText.askRules.first())
        AppLocale.catalog = TestAppCatalog(Locale.forLanguageTag("zh-CN"))
        assertEquals("点应诺标志，就能问应诺", FamilyText.askRules.first())
        AppLocale.catalog = TestAppCatalog(Locale.forLanguageTag("zh-TW"))
        assertEquals("點應諾標誌，就能問應諾", FamilyText.askRules.first())
    }
}

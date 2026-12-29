package ai.impo.ui

import ai.impo.AppLocale
import ai.impo.TestAppCatalog
import ai.impo.data.TextSize
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestRule

class ComposerFitTest {
    @get:Rule val translations: TestRule = TestAppCatalog()

    private fun row(screenDp: Float) = screenDp - 52f
    private fun em(scale: Float) = ChatTextSp * scale
    private fun group(screenDp: Float, scale: Float) = ComposerFit.of(row(screenDp), em(scale), leading = false, afterField = true, agent = true, trailing = true)
    private fun personal(screenDp: Float, scale: Float) = ComposerFit.of(row(screenDp), em(scale), leading = true, afterField = false, agent = false, trailing = true)

    @Test fun aStandardPhoneKeepsEveryControl() {
        assertEquals(ComposerFit(leading = false, afterField = true, agent = true), group(412f, 1.0f))
        assertEquals(ComposerFit(leading = false, afterField = true, agent = true), group(360f, 1.0f))
        assertEquals(ComposerFit(leading = true, afterField = false, agent = false), personal(412f, 1.0f))
        assertTrue(ComposerFit.fieldDp(row(360f), group(360f, 1.0f)) >= ComposerFit.FIELD_EMS * em(1.0f))
    }

    @Test fun aNarrowOrLargeFontPhoneFoldsStickersBeforeAgentInAGroup() {
        assertEquals(ComposerFit(leading = false, afterField = false, agent = true), group(320f, 1.0f))
        assertEquals(ComposerFit(leading = false, afterField = false, agent = true), group(360f, 1.3f))
        assertEquals(ComposerFit(leading = false, afterField = false, agent = false), group(360f, 2.0f))
        assertEquals(ComposerFit(leading = true, afterField = false, agent = false), personal(360f, 1.3f))
        assertEquals(ComposerFit(leading = false, afterField = false, agent = false), personal(320f, 1.5f))
    }

    @Test fun theFieldStaysTheWidestItemOnceFolded() {
        for (scale in listOf(1.0f, 1.15f, 1.3f, 1.5f)) for (screen in listOf(320f, 360f, 392f, 412f)) {
            val fit = group(screen, scale)
            if (!fit.afterField || !fit.agent) assertTrue("$screen dp at $scale", ComposerFit.fieldDp(row(screen), fit) > 44f)
        }
    }

    @Test fun theFoldUsesTheAppliedScaleNotTheSystemOne() {
        val groupControls = ComposerFit(leading = false, afterField = true, agent = true)
        assertEquals(groupControls, group(392f, TextSize.Standard.applied(1.3f)))
        assertEquals(groupControls, group(392f, TextSize.Standard.applied(2.0f)))
        assertEquals(ComposerFit(leading = false, afterField = false, agent = false), group(392f, TextSize.System.applied(2.0f)))
    }

    @Test fun withoutThePlusButtonNothingFolds() {
        assertEquals(ComposerFit(leading = false, afterField = false, agent = true),
            ComposerFit.of(row(320f), em(2.0f), leading = false, afterField = false, agent = true, trailing = false))
    }

    @Test fun replyCancelStaysOutsideTheFoldAtThreeSixty() {
        assertTrue(showsReplyCancel(busy = true, value = "", hasAttachments = false))
        assertFalse(showsReplyCancel(busy = true, value = "draft", hasAttachments = false))
        assertFalse(showsReplyCancel(busy = true, value = "", hasAttachments = true))
        assertFalse(showsReplyCancel(busy = false, value = "", hasAttachments = false))
        val fit = group(360f, 1.3f)
        assertTrue(ComposerFit.fieldDp(row(360f), fit) - ComposerFit.CONTROL_DP > 44f)
    }

    @Test fun textSizeNamesAndTheDisplayLine() {
        assertEquals(listOf("Standard", "Large", "Larger", "Follow system"), TextSize.entries.map(::textSizeName))
        assertEquals("Display: 393×873 dp · 440 dpi · font 1.30 → 1.15 · Xiaomi 2304FPN6DC",
            displayDiagnostics(393, 873, 440, 1.3f, 1.15f, "Xiaomi 2304FPN6DC"))
        AppLocale.catalog = TestAppCatalog(Locale.forLanguageTag("zh-CN"))
        assertEquals(listOf("标准", "大", "更大", "跟随系统"), TextSize.entries.map(::textSizeName))
        assertEquals("显示：412×915 dp · 420 dpi · 字体 1.00 → 1.00 · Google Pixel 9",
            displayDiagnostics(412, 915, 420, 1.0f, 1.0f, "Google Pixel 9"))
        AppLocale.catalog = TestAppCatalog(Locale.forLanguageTag("zh-TW"))
        assertEquals(listOf("標準", "大", "更大", "跟隨系統"), TextSize.entries.map(::textSizeName))
        assertEquals("文字大小", ai.impo.appString(ai.impo.R.string.text_size_title))
    }
}

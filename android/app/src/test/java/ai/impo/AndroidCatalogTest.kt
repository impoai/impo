package ai.impo

import ai.impo.client.SpokenLanguages
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Locale

class AndroidCatalogTest {
    @Test fun catalogsLoadTheLocalizedNameAndLanguageDetail() {
        val english = TestAppCatalog(Locale.US)
        val simplified = TestAppCatalog(Locale.forLanguageTag("zh-CN"))
        val traditional = TestAppCatalog(Locale.forLanguageTag("zh-TW"))
        assertEquals("Impo", english.text(R.string.app_name, emptyArray()))
        assertEquals("应诺", simplified.text(R.string.app_name, emptyArray()))
        assertEquals("應諾", traditional.text(R.string.app_name, emptyArray()))
        assertEquals("The language the agent replies in.", english.text(R.string.nav_shell_reply_language_detail, emptyArray()))
        assertEquals("智能体回复时使用的语言。", simplified.text(R.string.nav_shell_reply_language_detail, emptyArray()))
        assertEquals("智慧體回覆時使用的語言。", traditional.text(R.string.nav_shell_reply_language_detail, emptyArray()))
    }

    @Test fun chineseScriptAndRegionChooseTheSameTraditionalCatalog() {
        for (tag in listOf("zh-Hant", "zh-TW", "zh-HK", "zh-MO")) {
            val language = SpokenLanguages.match(Locale.forLanguageTag(tag))
            assertEquals("zh-TW", language)
            assertEquals("應諾", TestAppCatalog(Locale.forLanguageTag(language)).text(R.string.app_name, emptyArray()))
        }
        assertEquals("zh-CN", SpokenLanguages.match(Locale.forLanguageTag("zh-Hans-HK")))
        assertEquals("pt-BR", SpokenLanguages.match(Locale.forLanguageTag("pt-PT")))
        assertEquals("en-US", SpokenLanguages.match(Locale.forLanguageTag("ru-RU")))
    }

    @Test fun quantitySelectionAndFormattingUseTheCatalog() {
        val english = TestAppCatalog(Locale.US)
        val traditional = TestAppCatalog(Locale.forLanguageTag("zh-TW"))
        assertEquals("1 unread message", english.quantity(R.plurals.chat_unread_count, 1, arrayOf(1)))
        assertEquals("2 unread messages", english.quantity(R.plurals.chat_unread_count, 2, arrayOf(2)))
        assertEquals("有 2 則新訊息。捲動到底部", traditional.quantity(R.plurals.chat_scroll_to_unread, 2, arrayOf(2)))
    }

    @Test fun theInviteCarriesTheLinkGroupAndStandaloneCodeInEachCatalog() {
        for (tag in listOf("en-US", "zh-CN", "zh-TW", "ja-JP", "ko-KR", "es-ES")) {
            val catalog = TestAppCatalog(Locale.forLanguageTag(tag))
            val link = "https://impo.ai/join/ABCD-EF23"
            val invite = catalog.text(R.string.invite_short_text, arrayOf(link, "The Lins", "ABCD-EF23"))
            assertEquals(link, invite.lines()[1])
            assertTrue(invite.contains("The Lins"))
            assertTrue(invite.endsWith("ABCD-EF23"))
        }
    }

    @Test fun reminderAndTriggerSentencesAreWholeInEachCatalog() {
        val sentences = listOf(
            R.string.scheduled_task_new_reminder, R.string.scheduled_task_new_trigger, R.string.scheduled_task_edit_reminder, R.string.scheduled_task_edit_trigger,
            R.string.scheduled_task_delete_this_reminder, R.string.scheduled_task_delete_this_trigger, R.string.trigger_delete_reminder, R.string.trigger_delete_task,
            R.string.scheduled_task_reload_reminder, R.string.scheduled_task_reload_trigger,
        )
        val english = TestAppCatalog(Locale.US)
        assertEquals("Delete this reminder?", english.text(R.string.scheduled_task_delete_this_reminder, emptyArray()))
        assertEquals("Reload trigger", english.text(R.string.scheduled_task_reload_trigger, emptyArray()))
        val simplified = TestAppCatalog(Locale.forLanguageTag("zh-CN"))
        assertEquals("删除这条提醒？", simplified.text(R.string.scheduled_task_delete_this_reminder, emptyArray()))
        assertEquals("重新加载提醒", simplified.text(R.string.scheduled_task_reload_reminder, emptyArray()))
        for (tag in listOf("zh-CN", "zh-TW")) {
            val catalog = TestAppCatalog(Locale.forLanguageTag(tag))
            for (id in sentences) {
                val text = catalog.text(id, emptyArray())
                assertFalse("$tag: $text", text.any { it in 'a'..'z' || it in 'A'..'Z' } || '%' in text)
            }
        }
    }
}

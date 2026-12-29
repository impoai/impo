package ai.impo.ui

import ai.impo.AppLocale
import ai.impo.TestAppCatalog
import ai.impo.appString
import ai.impo.chineseInterface
import ai.impo.client.SpokenLanguages
import java.io.File
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestRule

class AiDisclosureTest {
    @get:Rule val translations: TestRule = TestAppCatalog()

    private val english = listOf(AiRecipient.Rebyte, AiRecipient.DeepSeek, AiRecipient.Muse, AiRecipient.ClaudePower, AiRecipient.GeminiOther,
        AiRecipient.Seedream, AiRecipient.Doubao, AiRecipient.OpenAIJobs, AiRecipient.OtherModels)
    private val chinese = listOf(AiRecipient.Rebyte, AiRecipient.DeepSeek, AiRecipient.Muse, AiRecipient.GeminiJobs,
        AiRecipient.Seedream, AiRecipient.DoubaoJobs, AiRecipient.OpenAIPro, AiRecipient.ClaudeCalls)
    private val joinLines = mapOf(
        "en-US" to "Rebyte runs the group's agent with DeepSeek in Balanced mode and Anthropic (Claude) by default in Power mode. The full disclosure lists the other models and services.",
        "zh-CN" to "Rebyte 运行群里的智能体。均衡模式使用 DeepSeek，Pro 模式由应诺自动选择模型。完整说明列出了接收数据的服务商。",
        "zh-TW" to "Rebyte 執行群裡的智慧體。均衡模式使用 DeepSeek，Pro 模式由應諾自動選擇模型。完整說明列出了接收資料的服務商。",
    )

    private fun device(tag: String) {
        AppLocale.catalog = TestAppCatalog(Locale.forLanguageTag(SpokenLanguages.match(Locale.forLanguageTag(tag))))
    }

    private fun shownIn(tag: String): List<Pair<String, String>> {
        device(tag)
        return AiDisclosure.recipients
    }

    @Test fun disclosureMatchesTheContract() {
        val contract = generateSequence(File("").absoluteFile) { it.parentFile }.map { File(it, "contracts/client-protocol.md") }.first { it.exists() }
            .readText().replace(Regex("""\s*\n>\s*-?\s*"""), " ").replace("**", "").replace(Regex("""\s+"""), " ")
        val rows = (english + chinese).distinct().map { "${appString(it.provider)} ${appString(it.role)}" }
        val lines = listOf(AiDisclosure.TITLE, AiDisclosure.INTRO, AiDisclosure.CLOSING) + AiDisclosure.sent + rows
        for (line in lines) assertTrue("Not in the contract: $line", line in contract)
    }

    @Test fun disclosureNamesMomentsAndKeepsItsImageLines() {
        val lines = listOf(AiDisclosure.TITLE, AiDisclosure.INTRO, AiDisclosure.CLOSING) + AiDisclosure.sent + AiDisclosure.recipients.map { "${it.first} ${it.second}" }
        assertTrue(lines.none { "Today" in it })
        assertTrue("to write your Moments posts, Rewind notes and memories" in AiDisclosure.INTRO)
        assertTrue(AiDisclosure.sent.any { it.startsWith("For Moments, about every four hours during the day") })
        assertEquals("answers your messages and writes your Moments posts and memories in Balanced mode. It also creates animated stickers in all modes.", AiDisclosure.recipients.toMap()["DeepSeek"])
        assertEquals("makes images on the Free plan, through Rebyte.", AiDisclosure.recipients.toMap()["ByteDance (Seedream)"])
        assertTrue("makes images on Impo Pro" in AiDisclosure.recipients.toMap().getValue("Google (Gemini)"))
    }

    @Test fun aChineseInterfaceShowsTheChineseRowsAndEveryOtherInterfaceTheOthers() {
        for (tag in listOf("zh-CN", "zh-TW", "zh-Hant-HK", "zh-Hans-SG", "zh")) {
            device(tag)
            assertTrue(tag, chineseInterface())
            assertEquals(tag, chinese, AiRecipient.shown())
            assertEquals(tag, joinLines.getValue(SpokenLanguages.match(Locale.forLanguageTag(tag))), FamilyConsentText.recipients)
        }
        for (tag in listOf("en-US", "en-GB", "ja-JP", "es-ES", "fr-FR", "de-DE", "ko-KR", "pt-BR")) {
            device(tag)
            assertFalse(tag, chineseInterface())
            assertEquals(tag, english, AiRecipient.shown())
            assertEquals(tag, joinLines.getValue("en-US"), FamilyConsentText.recipients)
        }
    }

    @Test fun theChineseDecisionFollowsTheCatalogTheTextComesFrom() {
        for ((tag, marker) in listOf("en-US" to "en-US", "zh-CN" to "zh-CN", "zh-TW" to "zh-TW")) {
            AppLocale.catalog = TestAppCatalog(Locale.forLanguageTag(tag))
            assertEquals(marker, appString(ai.impo.R.string.interface_language))
            assertEquals(tag, tag != "en-US", chineseInterface())
        }
    }

    @Test fun theEnglishScreenNamesClaudeForPowerAndOnlyGptGeminiAndGrokAsOtherModels() {
        val rows = shownIn("en-US")
        assertEquals(listOf("Rebyte", "DeepSeek", "Meta (Muse Video)", "Anthropic (Claude)", "Google (Gemini)", "ByteDance (Seedream)", "ByteDance (Doubao)", "OpenAI", "Other models"),
            rows.map { it.first })
        assertEquals("answers your messages and writes your Moments posts and memories by default in Power mode.", rows.toMap()["Anthropic (Claude)"])
        assertFalse("Google writes no Rewind notes", "Rewind notes" in rows.toMap().getValue("Google (Gemini)"))
        for (role in listOf("writes Rewind notes", "researches your profile", "writes and organizes memories", "Photo Recap"))
            assertTrue(role, role in rows.toMap().getValue("OpenAI"))
        val others = rows.toMap().getValue("Other models")
        for (name in listOf("OpenAI (GPT)", "Google (Gemini)", "xAI (Grok)")) assertTrue(name in others)
        for (name in listOf("Moonshot", "Kimi", "Zhipu", "GLM", "Alibaba", "Qwen")) assertFalse(name, rows.any { name in it.first || name in it.second })
        assertTrue("Anthropic (Claude)" in FamilyConsentText.recipients)
        assertFalse("Moonshot" in FamilyConsentText.recipients)
    }

    @Test fun chineseDisclosureNamesTheProServiceAndOmitsTheModel() {
        val names = mapOf(
            "zh-CN" to listOf("Rebyte", "DeepSeek", "Meta (Muse Video)", "Google（Gemini）", "字节跳动（即梦）", "字节跳动（豆包）", "OpenAI", "Anthropic（Claude）"),
            "zh-TW" to listOf("Rebyte", "DeepSeek", "Meta (Muse Video)", "Google（Gemini）", "位元組跳動（即夢）", "位元組跳動（豆包）", "OpenAI", "Anthropic（Claude）"),
        )
        for ((tag, expected) in names) {
            val rows = shownIn(tag)
            assertEquals(tag, expected, rows.map { it.first })
            for (name in listOf("Kimi", "xAI", "Grok", "GPT", "智谱", "智譜", "GLM", "阿里巴巴", "通义", "通義", "Qwen", "其他模型", "非中文"))
                assertFalse("$tag: $name", rows.any { name in it.first || name in it.second })
            assertTrue(tag, "Pro" in rows.toMap().getValue("OpenAI"))
            assertTrue(tag, rows[4].second.startsWith(if (tag == "zh-TW") "在你選擇豆包" else "在你选择豆包"))
            val sticker = if (tag == "zh-TW") "貼圖" else "贴纸"
            assertTrue(tag, sticker in rows.toMap().getValue("DeepSeek"))
            assertFalse(tag, sticker in rows.last().second)
            assertTrue(tag, "Pro" in FamilyConsentText.recipients)
            assertTrue(tag, "DeepSeek" in FamilyConsentText.recipients)
            assertFalse(tag, "Kimi" in FamilyConsentText.recipients)
            assertFalse(tag, "GPT" in FamilyConsentText.recipients)
            assertFalse(tag, "Anthropic" in FamilyConsentText.recipients)
        }
    }
}

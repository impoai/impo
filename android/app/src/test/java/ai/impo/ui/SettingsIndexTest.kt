package ai.impo.ui

import ai.impo.client.AccountPlan
import ai.impo.client.AgentModelChoice
import ai.impo.client.ModelCatalog
import ai.impo.client.NotificationPreferences
import ai.impo.modelSummary
import ai.impo.data.UserSettings
import org.junit.Assert.*
import org.junit.Test

class SettingsIndexTest {
    @get:org.junit.Rule val translations: org.junit.rules.TestRule = ai.impo.TestAppCatalog()
    @Test fun aValueMovesBelowItsLabelOnlyWhenTheLabelsLongestWordWouldBreak() {
        assertTrue("Notifications with All on at standard size", SettingsRowFit.beside(width = 226, labelWord = 94, value = 44, gap = 12))
        assertFalse("Permissions with a two-line list at 1.5", SettingsRowFit.beside(width = 226, labelWord = 131, value = 138, gap = 12))
        assertTrue("just fits", SettingsRowFit.beside(width = 226, labelWord = 76, value = 138, gap = 12))
        assertFalse("one pixel over", SettingsRowFit.beside(width = 226, labelWord = 77, value = 138, gap = 12))
    }

    @Test fun summariesUseServerCountsAndCatalogNames() {
        assertEquals("No memories", settingsMemoryCount(0))
        assertEquals("1 memory", settingsMemoryCount(1))
        assertEquals("42 memories", settingsMemoryCount(42))
        assertEquals("None", settingsItemCount(0))
        assertEquals("12", settingsItemCount(12))
        val choices = listOf(AgentModelChoice("sonnet", "Claude Sonnet", "anthropic"), AgentModelChoice("sol", "GPT Sol", "openai"))
        val models = ModelCatalog(choices, choices)
        assertEquals("Balanced", modelSummary("Balanced", "sol", models))
        assertEquals("Power · Claude Sonnet", modelSummary("Power", null, models))
        assertEquals("Power · GPT Sol", modelSummary("Power", "sol", models))
    }
    @Test fun theFeedIsNamedMomentsInSettingsNotificationsAndShares() {
        assertEquals("Moments", settingsNotificationCategories(false).toMap()["brief"])
        assertEquals(listOf("Main Chat replies", "Task replies", "Moments", "Triggers", "Reminders", "Shared gadgets"),
            settingsNotificationCategories(false).map { it.second })
        assertEquals("Moments", shareKindLabel("post"))
        assertEquals("Rewind", shareKindLabel("rewind"))
    }
    @Test fun notificationSummaryUsesOnlyVisibleCategoriesAndSystemPermission() {
        val all = NotificationPreferences()
        assertEquals("All on", settingsNotifications(all, false, true))
        assertEquals("All on", settingsNotifications(all.copy(family = false), false, true))
        assertEquals("Some off", settingsNotifications(all.copy(family = false), true, true))
        assertEquals("Some off", settingsNotifications(all.copy(chat = false), false, true))
        val off = NotificationPreferences(false, false, false, false, false, false, true)
        assertEquals("All off", settingsNotifications(off, false, true))
        assertEquals("Some off", settingsNotifications(off, true, true))
        assertEquals("Off on this phone", settingsNotifications(all, true, false))
    }
    @Test fun spacePagesIdentifyTheOpenOwnerAndSettingsOnlyThisPhone() {
        assertEquals("Your space", settingsSpaceTitle(null))
        assertEquals("Group space · The Smiths", settingsSpaceTitle("The Smiths"))
        assertEquals("This phone", SETTINGS_DEVICE)
        assertEquals("the person's own settings only; each agent's languages moved to its own settings",
            listOf("Notifications", "Privacy & AI data", "Voice input", "My stickers"), settingsYouRows(voice = true))
        assertEquals(listOf("Notifications", "Privacy & AI data", "My stickers"), settingsYouRows(voice = false))
        assertNull(settingsStickerCount(0, 300))
        assertEquals("19 / 300", settingsStickerCount(19, 300))
        assertEquals("iOS This iPhone order", listOf("Appearance", "Read replies aloud", "Permissions", "Storage"), settingsDeviceRows())
        assertEquals("On", settingsDebugValue(true))
        assertEquals("Off", settingsDebugValue(false))
    }
    @Test fun usageAnalyticsIsAPrivacyChoiceAndDebugSitsAtTheBottomOfAboutImpo() {
        assertFalse("Usage analytics" in settingsDeviceRows())
        assertFalse("Debug" in settingsDeviceRows())
        assertEquals("the person's Rewind audio shows in every space", listOf("Rewind audio", "Usage analytics", "Privacy Policy"), settingsPrivacyRows())
        assertEquals(listOf("Impo on your other devices", "Privacy Policy", "Terms of Service", "Open-source notices", "Debug"), settingsAboutRows())
        assertEquals("Optional. Shares screen visits and basic device information, without chat content, recordings or account details.",
            ai.impo.appString(ai.impo.R.string.settings_usage_analytics_hint))
    }
    @Test fun impoProShowsTheConfirmedPlanAndNothingWhileItLoads() {
        assertNull(settingsPlanTier(null))
        assertEquals("Pro", settingsPlanTier(AccountPlan("pro")))
        assertEquals("Free", settingsPlanTier(AccountPlan("free")))
        assertNull("an unknown tier shows no value", settingsPlanTier(AccountPlan("trial")))
        assertEquals("Managed through Google Play.", planProvider("google"))
        assertEquals("Subscribed on the web. Manage your subscription in Settings at impo.ai.", planProvider("stripe"))
        assertTrue(ai.impo.billing.billedOnWeb("stripe"))
        for (store in listOf("apple", "google", null)) assertFalse(store, ai.impo.billing.billedOnWeb(store))
        assertEquals("Managed through the App Store. Your plan also works on Android.", planProvider("apple"))
        assertNull(planProvider(null))
        val shown = ai.impo.AppLocale.catalog
        try {
            ai.impo.AppLocale.catalog = ai.impo.TestAppCatalog(java.util.Locale.forLanguageTag("zh-CN"))
            assertEquals("Pro", settingsPlanTier(AccountPlan("pro")))
            assertEquals("免费版", settingsPlanTier(AccountPlan("free")))
            assertEquals("应诺 Pro", ai.impo.appString(ai.impo.R.string.settings_impo_pro))
            ai.impo.AppLocale.catalog = ai.impo.TestAppCatalog(java.util.Locale.forLanguageTag("zh-TW"))
            assertEquals("免費版", settingsPlanTier(AccountPlan("free")))
        } finally { ai.impo.AppLocale.catalog = shown }
    }
    @Test fun eachPageReturnsToThePageThatOpenedIt() {
        assertNull(settingsPanelParent(null))
        assertNull("Plan opens from the index", settingsPanelParent("plan"))
        assertEquals("the account's usage opens from Plan", "plan", settingsPanelParent("planUsage"))
        assertEquals("Debug opens from About Impo", "about", settingsPanelParent("debug"))
        assertEquals("about", settingsPanelParent("notices"))
        for (panel in listOf("account", "ai", "device", "appearance", "textSize", "help", "about")) assertNull(panel, settingsPanelParent(panel))
        assertEquals("Plan", settingsPanels["plan"])
        assertEquals("Usage", settingsPanels["planUsage"])
    }
    @Test fun appLanguageNamesTheShownCatalogAndSaysWhichSystemPageChangesIt() {
        val shown = ai.impo.AppLocale.catalog
        try {
            for ((tag, name) in listOf("en-US" to "English", "zh-CN" to "简体中文", "zh-TW" to "繁體中文", "ja-JP" to "English")) {
                ai.impo.AppLocale.catalog = ai.impo.TestAppCatalog(java.util.Locale.forLanguageTag(tag))
                assertEquals("$tag shows the catalog it resolves to", name, AppLanguage.name())
            }
        } finally { ai.impo.AppLocale.catalog = shown }
        assertTrue("Android 13 has a per-app language page", AppLanguage.perApp(33))
        assertFalse("Android 12 has only the phone's language", AppLanguage.perApp(32))
        assertEquals("Changes the language of Impo's screens.", AppLanguage.footer(33))
        assertEquals("Impo's screens use this phone's language. Change it in the phone's Settings.", AppLanguage.footer(32))
    }
    @Test fun accountPlanDoesNotInheritFamilyPowerEntitlement() {
        val family = UserSettings(planPro = true, planStore = "stripe")
        assertFalse(personalPlanProfile(family, true, AccountPlan("free")).planPro)
        assertFalse(personalPlanProfile(family, true, null).planPro)
        assertTrue(personalPlanProfile(family, false, null).planPro)
        assertFalse("Personal profile can be newer than the last billing snapshot", personalPlanProfile(UserSettings(), false, AccountPlan("pro")).planPro)
        assertEquals("google", personalPlanProfile(UserSettings(), true, AccountPlan("pro", store = "google")).planStore)
        assertEquals(listOf("apple"), personalPlanProfile(UserSettings(), true, AccountPlan("pro", store = "google", duplicate = true, duplicateStores = listOf("apple"))).planOtherStores)
        assertNull("the Group owner's second subscription is not the person's", personalPlanProfile(family.copy(planOtherStores = listOf("apple")), true, null).planOtherStores)
        assertNull(personalPlanProfile(family.copy(planOtherStores = listOf("apple")), true, AccountPlan("pro", store = "google")).planOtherStores)
        assertTrue("active owner stays Pro for Model", family.planPro)
    }
}

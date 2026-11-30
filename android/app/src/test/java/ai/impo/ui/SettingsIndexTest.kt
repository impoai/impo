package ai.impo.ui

import ai.impo.client.AccountPlan
import ai.impo.client.AgentModelChoice
import ai.impo.client.ModelCatalog
import ai.impo.client.NotificationPreferences
import ai.impo.client.modelSummary
import ai.impo.data.UserSettings
import org.junit.Assert.*
import org.junit.Test

class SettingsIndexTest {
    @Test fun summariesUseServerCountsAndCatalogNames() {
        assertEquals("No memories", settingsMemoryCount(0))
        assertEquals("1 memories", settingsMemoryCount(1))
        assertEquals("42 memories", settingsMemoryCount(42))
        assertEquals("None", settingsItemCount(0))
        assertEquals("12", settingsItemCount(12))
        val choices = listOf(AgentModelChoice("sonnet", "Claude Sonnet", "anthropic"), AgentModelChoice("sol", "GPT Sol", "openai"))
        val models = ModelCatalog(choices, choices)
        assertEquals("Balanced", modelSummary("Balanced", "sol", models))
        assertEquals("Power · Claude Sonnet", modelSummary("Power", null, models))
        assertEquals("Power · GPT Sol", modelSummary("Power", "sol", models))
        assertEquals("English, 简体中文", settingsLanguages(listOf("en-US", "zh-CN")))
    }
    @Test fun theFeedIsNamedMomentsInSettingsNotificationsAndShares() {
        assertEquals("Moments", settingsNotificationCategories(false).toMap()["brief"])
        assertEquals(listOf("Main Chat replies", "Conversation replies", "Moments", "Triggers", "Reminders", "Shared gadgets"),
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
    @Test fun groupsIdentifyTheOpenOwnerAndOnlyThisPhone() {
        assertEquals("Your space", settingsSpaceTitle(null))
        assertEquals("Group space · The Smiths", settingsSpaceTitle("The Smiths"))
        assertEquals("Only you see and change these. Switch spaces in the sidebar.", settingsSpaceFooter(null, null))
        assertEquals("Everyone in The Smiths sees and changes these.", settingsSpaceFooter("The Smiths", null))
        assertEquals("Everyone in The Smiths (3 people) sees and changes these.", settingsSpaceFooter("The Smiths", 3))
        assertEquals("This phone", SETTINGS_DEVICE)
        assertEquals(listOf("Agent", "Model", "Usage", "Language & region", "Moments", "Memory", "Shared links"), settingsSpaceRows(false))
        assertEquals("Saved logins", settingsSpaceRows(true)[6])
        assertEquals(listOf("Appearance", "Permissions", "Usage analytics"), settingsDeviceRows(false))
        assertEquals("Debug", settingsDeviceRows(true).last())
        assertFalse(settingsSpaceRows(true).contains("Rewind"))
        assertTrue(settingsHasPersonalRows(false))
        assertFalse("Family has no public profile links or Rewind settings", settingsHasPersonalRows(true))
    }
    @Test fun accountPlanDoesNotInheritFamilyPowerEntitlement() {
        val family = UserSettings(planPro = true, planStore = "stripe")
        assertFalse(personalPlanProfile(family, true, AccountPlan("free")).planPro)
        assertFalse(personalPlanProfile(family, true, null).planPro)
        assertTrue(personalPlanProfile(family, false, null).planPro)
        assertFalse("Personal profile can be newer than the last billing snapshot", personalPlanProfile(UserSettings(), false, AccountPlan("pro")).planPro)
        assertEquals("google", personalPlanProfile(UserSettings(), true, AccountPlan("pro", store = "google")).planStore)
        assertTrue("active owner stays Pro for Model", family.planPro)
    }
}

package ai.impo.ui

import ai.impo.client.GadgetLiveTool
import ai.impo.data.UserSettings
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.*
import org.junit.Test

class DebugOnlyLinesTest {
    @get:org.junit.Rule val translations: org.junit.rules.TestRule = ai.impo.TestAppCatalog()

    @Test fun liveActionTimingsShowOnlyInDebugMode() {
        val led = GadgetLiveTool("t1", "gadget", "set_led", buildJsonObject { put("color", "red") }, "done", ms = 120)
        assertEquals("✓ set_led color red", actionLabel(led, debugMode = false))
        assertEquals("✓ set_led color red · 120 ms", actionLabel(led, debugMode = true))

        val agent = GadgetLiveTool("t2", "agent", "agent", null, "running", ms = 3400)
        assertEquals("⏳ Agent", actionLabel(agent, debugMode = false))
        assertTrue(actionLabel(agent, debugMode = true).startsWith("⏳ Agent · 3"))

        val failed = GadgetLiveTool("t3", "gadget", "beep", null, "failed")
        assertEquals("✕ beep", actionLabel(failed, debugMode = true))
    }

    @Test fun sandboxPurchaseNoteShowsOnlyInDebugMode() {
        val sandbox = UserSettings(planPro = true, planStore = "apple", planEnvironment = "Sandbox")
        assertNull(sandboxPurchaseNote(sandbox, debugMode = false))
        assertNull(sandboxPurchaseNote(sandbox.copy(planStore = "google"), debugMode = false))
        assertNull(sandboxPurchaseNote(sandbox.copy(planStore = "stripe"), debugMode = false))

        assertEquals("Sandbox purchase", sandboxPurchaseNote(sandbox, debugMode = true))
        assertEquals("Test purchase (Google Play)", sandboxPurchaseNote(sandbox.copy(planStore = "google"), debugMode = true))
        assertEquals("Test purchase (web)", sandboxPurchaseNote(sandbox.copy(planStore = "stripe"), debugMode = true))
        assertEquals("Sandbox purchase", sandboxPurchaseNote(sandbox.copy(planStore = null), debugMode = true))
        assertNull(sandboxPurchaseNote(sandbox.copy(planEnvironment = "Production"), debugMode = true))
        assertNull(sandboxPurchaseNote(sandbox.copy(planEnvironment = null), debugMode = true))
    }

    @Test fun aPlanThatChargesTwiceSaysWhereTheOtherSubscriptionIsAndWhichStoresToManage() {
        val pro = UserSettings(planPro = true, planStore = "google")
        assertNull(duplicateNotice(pro))
        assertEquals(listOf(PlanStore.GOOGLE), planManageStores(pro))

        val unnamed = pro.copy(planOtherStores = emptyList())
        assertEquals("You are paying for Impo Pro more than once. This account has more than one active subscription. Keep one and cancel the other where you bought it.", duplicateNotice(unnamed))
        assertEquals(listOf(PlanStore.GOOGLE), planManageStores(unnamed))

        val apple = pro.copy(planOtherStores = listOf("apple"))
        assertEquals("You are paying for Impo Pro more than once. Another subscription is active on the App Store. Keep one and cancel the other where you bought it.", duplicateNotice(apple))
        assertEquals(listOf(PlanStore.GOOGLE, PlanStore.APPLE), planManageStores(apple))

        val three = pro.copy(planStore = "apple", planOtherStores = listOf("stripe", "google", "stripe"))
        assertEquals("You are paying for Impo Pro more than once. Another subscription is active on Google Play and impo.ai. Keep one and cancel the other where you bought it.", duplicateNotice(three))
        assertEquals(listOf(PlanStore.APPLE, PlanStore.GOOGLE, PlanStore.WEB), planManageStores(three))

        val sameStore = pro.copy(planOtherStores = listOf("google"))
        assertEquals("You are paying for Impo Pro more than once. Another subscription is active on Google Play. Keep one and cancel the other where you bought it.", duplicateNotice(sameStore))
        assertEquals("one store, one button", listOf(PlanStore.GOOGLE), planManageStores(sameStore))

        assertNull("a Free plan shows no notice", duplicateNotice(UserSettings(planPro = false, planOtherStores = listOf("apple"))))
    }

    @Test fun deletingAnAccountNamesEveryStoreThatCharges() {
        assertEquals(emptyList<PlanStore>(), deletionStores(UserSettings(planPro = false, planStore = "google")))
        assertEquals("an unknown store gets the general sentence", emptyList<PlanStore>(), deletionStores(UserSettings(planPro = true)))
        assertEquals(listOf(PlanStore.APPLE), deletionStores(UserSettings(planPro = true, planStore = "apple")))
        assertEquals(listOf(PlanStore.WEB), deletionStores(UserSettings(planPro = true, planStore = "stripe")))
        assertEquals(listOf(PlanStore.WEB, PlanStore.APPLE),
            deletionStores(UserSettings(planPro = true, planStore = "stripe", planOtherStores = listOf("apple", "stripe"))))
        assertEquals("a manual grant beside a store subscription", listOf(PlanStore.GOOGLE),
            deletionStores(UserSettings(planPro = true, planOtherStores = listOf("google"))))
        assertEquals("Deleting your Impo account also cancels your website subscription. You will not be charged again.",
            ai.impo.appString(ai.impo.R.string.delete_account_subscription_website))
        assertEquals("If you have an active subscription, cancel it with your billing provider before deleting your Impo account.",
            ai.impo.appString(ai.impo.R.string.delete_account_subscription_unknown))
    }

    @Test fun deletingBeforeThePlanLoadsSaysTheGeneralSentence() {
        val unknown = listOf(ai.impo.R.string.delete_account_subscription_unknown)
        assertEquals("not loaded, whatever the profile says", unknown, deletionSubscriptionLines(UserSettings(planPro = false), loaded = false))
        assertEquals(unknown, deletionSubscriptionLines(UserSettings(planPro = true, planStore = "apple"), loaded = false))
        assertEquals("loaded Free: no line", emptyList<Int>(), deletionSubscriptionLines(UserSettings(planPro = false), loaded = true))
        assertEquals("loaded Pro with no store", unknown, deletionSubscriptionLines(UserSettings(planPro = true), loaded = true))
        assertEquals(listOf(ai.impo.R.string.delete_account_subscription_apple),
            deletionSubscriptionLines(UserSettings(planPro = true, planStore = "apple"), loaded = true))
        assertEquals(listOf(ai.impo.R.string.delete_account_subscription_website, ai.impo.R.string.delete_account_subscription_google),
            deletionSubscriptionLines(UserSettings(planPro = true, planStore = "stripe", planOtherStores = listOf("google")), loaded = true))
    }

    @Test fun aGooglePlayErrorHidesOnlyWhileAnotherWayToPayWorksAndNoPlayPurchaseIsOpen() {
        val failed = ai.impo.billing.ProBillingState(error = "Google Play subscriptions are not available yet. Please try again later.")
        val card = ai.impo.billing.WebBillingState(available = true)
        assertEquals(failed.error, storeError(failed, ai.impo.billing.WebBillingState()))
        assertNull(storeError(failed, card))
        assertEquals(failed.error, storeError(failed.copy(pending = true), card))
        assertEquals(failed.error, storeError(failed.copy(manageGoogle = true), card))
        assertNull(storeError(ai.impo.billing.ProBillingState(), ai.impo.billing.WebBillingState()))
    }
}

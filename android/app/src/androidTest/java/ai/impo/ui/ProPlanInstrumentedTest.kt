package ai.impo.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.background
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import ai.impo.billing.ProBillingState
import ai.impo.billing.ProOffer
import ai.impo.data.AppState
import ai.impo.data.Appearance
import ai.impo.data.UserSettings
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class) class ProPlanInstrumentedTest {
    @get:Rule val compose = createComposeRule()
    private fun capture(name: String) {
        compose.waitForIdle()
        androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().waitForIdleSync()
        Thread.sleep(150)
        saveAppearanceScreenshot(name)
    }
    @Test fun freePlanKeepsBenefitsPriceRestoreAndPoliciesInBothAppearances() {
        val appearance = mutableStateOf(Appearance.Light)
        var purchases = 0; var restores = 0; var closed = 0; var opened = ""
        compose.setContent { ImpoTheme(appearance.value) {
            androidx.compose.material3.Surface(Modifier.fillMaxSize().safeDrawingPadding(), color = Paper, contentColor = Ink) { PlanContent(AppState(billing = ProBillingState(offer = ProOffer("€19.99"))), ProReason.PLAN, { closed++ }, { purchases++ }, { restores++ }, {}, { opened = it }) }
        } }
        for (mode in listOf(Appearance.Light, Appearance.Dark)) {
            compose.runOnIdle { appearance.value = mode }
            compose.onNodeWithText("Power model").performScrollTo().assertIsDisplayed()
            compose.onNodeWithText("A gadget when they launch").assertExists()
            capture("subscriptions-${mode.value}-benefits.png")
            compose.onNodeWithTag("plan.subscribe").performScrollTo().assertTextContains("€19.99", substring = true).performClick()
            compose.onNodeWithTag("plan.restore").performScrollTo().performClick()
            compose.onNodeWithText("Privacy Policy").performScrollTo().performClick()
            assertEquals("https://impo.ai/privacy/", opened)
            capture("subscriptions-${mode.value}-purchase.png")
        }
        compose.onNodeWithTag("plan.close").performClick()
        assertEquals(2, purchases); assertEquals(2, restores); assertEquals(1, closed)
    }
    @Test fun existingApplePlanShowsStatusAndOriginalStoreWithoutAnotherPurchase() {
        var opened = ""
        compose.setContent { ImpoTheme(Appearance.Light) {
            androidx.compose.material3.Surface(Modifier.fillMaxSize().safeDrawingPadding(), color = Paper, contentColor = Ink) { PlanContent(AppState(profile = UserSettings(planPro = true, planStore = "apple", planExpiresAt = "2026-11-16T00:00:00Z")), ProReason.PLAN, {}, { fail("No duplicate charge") }, {}, {}, { opened = it }) }
        } }
        compose.onNodeWithTag("plan.subscribe").assertDoesNotExist()
        compose.onNodeWithTag("plan.manage").performScrollTo().performClick()
        assertEquals(APPLE_MANAGE_URL, opened)
        capture("subscriptions-apple-status.png")
    }
    @Test fun pendingAndUnavailablePurchasesCannotCharge() {
        val billing = mutableStateOf(ProBillingState())
        compose.setContent { ImpoTheme(Appearance.Light) {
            androidx.compose.material3.Surface(Modifier.fillMaxSize().safeDrawingPadding(), color = Paper, contentColor = Ink) { PlanContent(AppState(billing = billing.value), ProReason.REWIND, {}, { fail("No charge") }, {}, {}, {}) }
        } }
        compose.onNodeWithTag("plan.subscribe").performScrollTo().assertIsNotEnabled()
        compose.runOnIdle { billing.value = ProBillingState(offer = ProOffer("$19.99"), pending = true, message = "Waiting for approval.") }
        compose.onNodeWithTag("plan.subscribe").assertDoesNotExist()
        compose.onNodeWithTag("plan.manage").performScrollTo().assertIsDisplayed()
    }
    @Test fun gadgetOfferIncludesFreeHardwareAndSubscriberProgress() {
        val profile = mutableStateOf(UserSettings())
        val appearance = mutableStateOf(Appearance.Light)
        var subscribe = false
        compose.setContent { ImpoTheme(appearance.value) {
            androidx.compose.material3.Surface(Modifier.fillMaxSize(), color = Paper, contentColor = Ink) {
                Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).safeDrawingPadding().padding(16.dp)) {
                    GadgetsIntroduction(profile.value, { subscribe = true }, {})
                }
            }
        } }
        for (mode in listOf(Appearance.Light, Appearance.Dark)) {
            compose.runOnIdle { appearance.value = mode }
            compose.onNodeWithText("A proactive agent, always around you.").assertExists()
            capture("subscriptions-gadgets-${mode.value}-hero.png")
        }
        compose.onNodeWithTag("gadgets.offer").performScrollTo().performClick()
        assertTrue(subscribe)
        capture("subscriptions-gadgets-offer.png")
        compose.runOnIdle { profile.value = UserSettings(planPro = true, planSince = "2026-08-01T00:00:00Z") }
        compose.onNodeWithTag("gadgets.offer").assertDoesNotExist()
        compose.onNodeWithTag("gadgets.offer.progress").performScrollTo().assertIsDisplayed()
    }
}

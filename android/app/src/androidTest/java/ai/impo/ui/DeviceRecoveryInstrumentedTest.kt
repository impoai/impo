package ai.impo.ui

import androidx.compose.runtime.mutableStateOf
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import ai.impo.client.ClientNotice
import ai.impo.client.DeviceRecovery
import ai.impo.client.DeviceRecoveryState
import ai.impo.data.Appearance
import org.junit.Assert.assertEquals
import org.junit.ClassRule
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class) class DeviceRecoveryInstrumentedTest {
    @get:Rule val compose = createComposeRule()
    companion object { @JvmField @ClassRule val english = EnglishApp() }
    private val request = DeviceRecovery("request", "main", "reply", "phone", "impo_get_health_summary",
        "Continue reading Health", "Read the Health records you requested.", "pending", "2026-10-16T00:00:00Z", "2026-10-23T00:00:00Z")

    @Test fun renderingNeverContinuesAndWrongDeviceOnlyAllowsCancellation() {
        var continued = 0; var cancelled = 0
        compose.setContent { ImpoTheme {
            DeviceRecoveryLine(request, DeviceRecoveryState(listOf(request), loaded = true), "other-device", true, { continued++ }, { cancelled++ }, {})
        } }
        compose.onNodeWithText("Needs the device that asked").assertIsDisplayed()
        compose.onNodeWithTag("device-recovery.continue.request").assertIsNotEnabled()
        compose.runOnIdle { assertEquals(0, continued) }
        compose.onNodeWithText("Cancel").performClick()
        compose.runOnIdle { assertEquals(1, cancelled); assertEquals(0, continued) }
    }

    @Test fun explicitContinuationShowsPermissionFailureAndEndedRequestLeaves() {
        var continued = 0; var reviewed = 0
        val state = mutableStateOf(DeviceRecoveryState(listOf(request), loaded = true))
        val appearance = mutableStateOf(Appearance.Light)
        val capable = mutableStateOf(true)
        compose.setContent { ImpoTheme(appearance.value) {
            Column(Modifier.fillMaxSize().background(Paper).safeDrawingPadding().padding(vertical = 24.dp)) {
                state.value.recoveries.forEach { DeviceRecoveryLine(it, state.value, "phone", true, { continued++ }, {}, { reviewed++ }, canContinue = capable.value) }
            }
        } }
        for (mode in listOf(Appearance.Light, Appearance.Dark)) {
            compose.runOnIdle { appearance.value = mode }
            compose.onNodeWithTag("device-recovery.continue.request").assertIsEnabled()
            saveAppearanceScreenshot("device-recovery-${mode.value}.png")
        }
        compose.onNodeWithTag("device-recovery.access.request").assertDoesNotExist()
        compose.onNodeWithTag("device-recovery.continue.request").assertIsEnabled().performClick()
        compose.runOnIdle {
            assertEquals(1, continued)
            state.value = state.value.copy(actionErrors = mapOf("request" to ClientNotice.Server("Review this device's Health permissions in Connections.")))
            capable.value = false
        }
        compose.onNodeWithText("Review this device's Health permissions in Connections.").assertIsDisplayed()
        compose.onNodeWithTag("device-recovery.continue.request").assertIsNotEnabled()
        compose.onNodeWithText("Review access").performClick()
        compose.runOnIdle { assertEquals(1, reviewed); state.value = state.value.copy(recoveries = emptyList(), actionErrors = emptyMap()) }
        compose.onNodeWithTag("device-recovery.request").assertDoesNotExist()
        compose.onNodeWithText("Continue").assertDoesNotExist()
    }

    @Test fun runningRequestCanBeCancelledWhileAnotherMessageIsPending() {
        var cancelled = 0
        compose.setContent { ImpoTheme {
            val running = request.copy(status = "running", submissionId = "run")
            DeviceRecoveryLine(running, DeviceRecoveryState(listOf(running), loaded = true), "phone", true, {}, { cancelled++ }, {}, canContinue = false)
        } }
        compose.onNodeWithText("Continuing…").assertIsDisplayed()
        compose.onNodeWithText("Continue").assertDoesNotExist()
        compose.onNodeWithText("Cancel").assertIsEnabled().performClick()
        compose.runOnIdle { assertEquals(1, cancelled) }
    }

    @Test fun onlyAnUnconfirmedRunningCommandOffersExplicitRetryOnTheOriginalDevice() {
        var continued = 0
        val state = mutableStateOf(DeviceRecoveryState(listOf(request.copy(status = "running", submissionId = "run")),
            loaded = true, unconfirmed = setOf(request.id)))
        compose.setContent { ImpoTheme {
            DeviceRecoveryLine(state.value.recoveries.single(), state.value, "phone", true, { continued++ }, {}, {}, canContinue = false)
        } }
        compose.onNodeWithText("Retry Continue").assertIsEnabled()
        compose.runOnIdle { assertEquals(0, continued) }
        compose.onNodeWithText("Retry Continue").performClick()
        compose.runOnIdle { assertEquals(1, continued); state.value = state.value.copy(unconfirmed = emptySet()) }
        compose.onNodeWithText("Retry Continue").assertDoesNotExist()
        compose.onNodeWithText("Continuing…").assertIsDisplayed()
    }
}

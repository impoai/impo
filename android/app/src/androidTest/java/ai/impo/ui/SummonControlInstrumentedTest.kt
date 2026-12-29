package ai.impo.ui

import ai.impo.client.MainChatComposerMode
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertIsToggleable
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onChildren
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertTrue
import org.junit.ClassRule
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class) class SummonControlInstrumentedTest {
    @get:Rule val compose = createComposeRule()
    companion object {
        @JvmField @ClassRule val english = EnglishApp()
        private const val TAG = "summon"
    }

    private fun control() = compose.onNodeWithTag(TAG)
    private fun stateIs(text: String) = SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, text)
    private fun roleIs(role: Role) = SemanticsMatcher.expectValue(SemanticsProperties.Role, role)

    @Test fun theGroupSwitchIsOneNamedSwitchWhoseCheckedStateFollowsSummon() {
        val on = mutableStateOf(false)
        compose.setContent { ImpoTheme { SummonControl(ComposerAsk(on.value, { on.value = it }), enabled = true, modifier = Modifier.testTag(TAG)) } }
        control().assertContentDescriptionEquals("Summon Impo").assertIsToggleable().assertIsOff().assert(roleIs(Role.Switch)).assert(stateIs("Off"))
        control().onChildren().assertCountEquals(0)
        assertTrue(compose.onNodeWithTag(TAG, useUnmergedTree = true).fetchSemanticsNode().config.isClearingSemantics)
        control().performClick()
        compose.runOnIdle { assertTrue(on.value) }
        control().assertContentDescriptionEquals("Summon Impo").assertIsOn().assert(roleIs(Role.Switch)).assert(stateIs("On"))
        control().onChildren().assertCountEquals(0)
        control().performClick()
        control().assertIsOff().assert(stateIs("Off"))
    }

    @Test fun personalIsAnImage() {
        compose.setContent { ImpoTheme {
            SummonControl(ComposerAsk(false, { error("Personal does not toggle") }, mode = MainChatComposerMode.Personal), enabled = true,
                modifier = Modifier.testTag(TAG))
        } }
        control().assertContentDescriptionEquals("Impo").assert(roleIs(Role.Image))
            .assert(SemanticsMatcher.keyNotDefined(SemanticsActions.OnClick)).assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.StateDescription))
    }
}

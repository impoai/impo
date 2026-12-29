package ai.impo.ui

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.background
import ai.impo.data.Appearance
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.unit.sp
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.util.concurrent.CopyOnWriteArrayList
import org.junit.Assert.*
import org.junit.Before
import org.junit.ClassRule
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class VoiceComposerInstrumentedTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    companion object { @JvmField @ClassRule val english = EnglishApp() }
    private val typed = CopyOnWriteArrayList<String>()
    private val text = mutableStateOf("")
    private val owner = mutableStateOf("session-a")
    private val busy = mutableStateOf(false)
    private val appearance = mutableStateOf(Appearance.Light)
    private val showSendControl = mutableStateOf(true)
    private var cancelledReplies = 0
    @Before fun showComposer() {
        compose.setContent {
            val capturedOwner = owner.value
            ImpoTheme(appearance.value) {
                Column(Modifier.fillMaxSize().background(Paper).safeDrawingPadding(), verticalArrangement = Arrangement.Bottom) {
                    VoiceComposer(text.value, { text.value = it }, busy.value, true, typed::add, { cancelledReplies++ }, "voiceTest", capturedOwner,
                        voice = null, isCurrent = { capturedOwner == owner.value }, showSendControl = showSendControl.value)
                }
            }
        }
    }

    @Test fun tapTypesAndNonemptyLongPressKeepsNormalDraft() {
        compose.onNodeWithTag("voiceTest.input").performTouchInput { click() }
        compose.onNodeWithTag("voiceTest.input").performTextInput("Keep this draft")
        compose.onNodeWithTag("voiceTest.input").performTouchInput { longClick() }
        compose.onNodeWithTag("voiceTest.input").assertTextEquals("Keep this draft")
        compose.onNodeWithTag("voiceTest.send").performClick()
        assertEquals(listOf("Keep this draft"), typed.toList())
    }

    @Test fun busyChatReplyCancelButtonRetainsItsOwnTouchAction() {
        compose.runOnIdle { busy.value = true }
        compose.onNodeWithTag("voiceTest.cancel").performTouchInput { click() }
        compose.waitForIdle()
        assertEquals(1, cancelledReplies); assertTrue(typed.isEmpty())
    }

    @Test fun typingDuringAReplyShowsSendAndKeepsTheStopActionForAnEmptyDraft() {
        compose.runOnIdle { busy.value = true }
        compose.onNodeWithTag("voiceTest.cancel").assertIsDisplayed()
        compose.onNodeWithTag("voiceTest.input").performTextInput("Use the updated request")
        compose.onNodeWithTag("voiceTest.send").assertIsEnabled().performClick()
        assertEquals(listOf("Use the updated request"), typed.toList())
        assertEquals(0, cancelledReplies)
        compose.runOnIdle { text.value = "" }
        compose.onNodeWithTag("voiceTest.cancel").assertIsDisplayed().performClick()
        assertEquals(1, cancelledReplies)
    }

    @Test fun taskComposerCanHideTextSendControlWhileKeepingImeSubmission() {
        compose.runOnIdle { showSendControl.value = false }
        compose.onNodeWithTag("voiceTest.send").assertDoesNotExist()
        compose.onNodeWithTag("voiceTest.input").performTextInput("Create this task")
        compose.onNodeWithTag("voiceTest.send").assertDoesNotExist()
        compose.onNodeWithTag("voiceTest.input").performImeAction()
        assertEquals(listOf("Create this task"), typed.toList())
    }

    @Test fun buttonsSitOnTheTextLineAtOneAndSeveralLines() {
        val line = with(compose.density) { ChatLineSp.sp.toDp().value }
        val block = maxOf(44f, line)
        compose.onNodeWithTag("voiceTest.input").performTextInput("One line")
        val field = compose.onNodeWithTag("voiceTest.input").getUnclippedBoundsInRoot()
        val send = compose.onNodeWithTag("voiceTest.send").getUnclippedBoundsInRoot()
        assertEquals(block, (field.bottom - field.top).value, 1f)
        assertEquals((field.top + field.bottom).value / 2, (send.top + send.bottom).value / 2, 1f)
        compose.onNodeWithTag("voiceTest.input").performTextInput("\nTwo\nThree")
        val tall = compose.onNodeWithTag("voiceTest.input").getUnclippedBoundsInRoot()
        val after = compose.onNodeWithTag("voiceTest.send").getUnclippedBoundsInRoot()
        assertEquals(block + 2 * line, (tall.bottom - tall.top).value, 1f)
        assertEquals(tall.bottom.value - block / 2, (after.top + after.bottom).value / 2, 1f)
    }
}

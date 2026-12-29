package ai.impo.ui

import android.content.Intent
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import ai.impo.MainActivity
import org.junit.ClassRule
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Uses the local conversation fixture started by the root Android UI runner. */
@RunWith(AndroidJUnit4::class) class ChatLifecycleInstrumentedTest {
    @get:Rule val compose = createEmptyComposeRule()
    companion object { @JvmField @ClassRule val english = EnglishApp() }

    @Test fun idleChatStaysIdleAcrossLaunchRecreationAndForeground() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val intent = Intent(context, MainActivity::class.java).putExtra("impo.test.api", "http://127.0.0.1:3011")
        repeat(2) {
            ActivityScenario.launch<MainActivity>(intent).use { scenario ->
                compose.enterGroup()
                compose.waitUntil(20_000) { compose.onAllNodesWithTag("chat.input").fetchSemanticsNodes().isNotEmpty() }
                assertIdle()
                compose.waitUntil(20_000) { compose.onAllNodesWithContentDescription("Loading conversation…").fetchSemanticsNodes().isEmpty() }
                compose.onNodeWithTag("conversation.messages").assertIsDisplayed()
                scenario.recreate()
                assertIdle(silent = true)
                scenario.moveToState(Lifecycle.State.CREATED)
                scenario.moveToState(Lifecycle.State.RESUMED)
                repeat(10) {
                    assertIdle(silent = true)
                    Thread.sleep(150)
                }
                saveAppearanceScreenshot("chat-idle-foreground-$it.png")
            }
        }
    }

    private fun assertIdle(silent: Boolean = false) {
        compose.onNodeWithContentDescription("Thinking…").assertDoesNotExist()
        compose.onNodeWithTag("chat.cancel").assertDoesNotExist()
        if (silent) compose.onNodeWithContentDescription("Loading conversation…").assertDoesNotExist()
    }
}

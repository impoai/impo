package ai.impo.ui

import android.content.Intent
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.UiDevice
import ai.impo.MainActivity
import org.junit.ClassRule
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class) class GroupNavigationInstrumentedTest {
    @get:Rule val compose = createEmptyComposeRule()
    companion object { @JvmField @ClassRule val english = EnglishApp() }
    private val device get() = UiDevice.getInstance(InstrumentationRegistry.getInstrumentation())
    private val tabs = listOf("chat", "tasks", "memories", "brief", "more")
    private fun waitTag(tag: String) { compose.waitUntil(20_000) { compose.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty() } }
    private fun assertOnList() {
        compose.onNodeWithTag("groups.list").assertIsDisplayed()
        compose.onNodeWithTag("groups.me").assertIsDisplayed()
        compose.onAllNodesWithTag("group.tabs").assertCountEquals(0)
    }
    private fun assertTab(route: String) {
        compose.onNodeWithTag("nav.$route").assertIsSelected()
        for (other in tabs - route) compose.onNodeWithTag("nav.$other").assertIsNotSelected()
        if (route == "chat") compose.onNodeWithTag("chat.input").assertIsDisplayed() else compose.onNodeWithTag("chat.input").assertIsNotDisplayed()
    }

    @Test fun coldStartOpensTheListAndBackWalksOnePageAtATime() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        ActivityScenario.launch<MainActivity>(Intent(context, MainActivity::class.java).putExtra("impo.test.api", "http://127.0.0.1:3011")).use {
            waitTag("groups.list")
            assertOnList()
            compose.onNodeWithTag("groups.dock.impo").assertIsDisplayed().assertHasClickAction()
            compose.onNodeWithTag("groups.search").assertIsDisplayed()
            compose.onNodeWithTag("groups.add").assertIsDisplayed()
            saveAppearanceScreenshot("group-list.png")
            compose.onAllNodesWithTag("groups.scan").assertCountEquals(0)
            compose.onNodeWithTag("groups.add").performClick()
            waitTag("groups.add.join")
            compose.onAllNodesWithTag("groups.add.scan").assertCountEquals(0)
            device.pressBack()
            compose.waitUntil(5_000) { compose.onAllNodesWithTag("groups.add.join").fetchSemanticsNodes().isEmpty() }

            compose.onNodeWithTag("groups.dock.impo").performClick()
            waitTag("group.tabs")
            compose.onNodeWithTag("group.header").assertIsDisplayed()
            compose.onNodeWithTag("group.back").assertIsDisplayed()
            for (tab in tabs) compose.onNodeWithTag("nav.$tab").assertIsDisplayed().assertHasClickAction()
            compose.onNodeWithTag("nav.location").assertDoesNotExist()
            assertTab("chat")
            for (tab in listOf("tasks", "memories", "brief", "more", "chat")) {
                compose.onNodeWithTag("nav.$tab").performClick()
                assertTab(tab)
            }

            compose.onNodeWithTag("nav.more").performClick()
            waitTag("group.more.memory")
            saveAppearanceScreenshot("group-more.png")
            compose.onNodeWithTag("group.more.memory").performClick()
            waitTag("aboutYou.tabs")
            compose.assertPageOverGroup()

            device.pressBack()
            waitTag("group.tabs")
            compose.onNodeWithTag("group.more").assertIsDisplayed()
            assertTab("more")

            compose.onNodeWithTag("group.more.agent").performClick()
            waitTag("agent.languageRegion")
            compose.onNodeWithTag("agent.languageRegion").performClick()
            waitTag("languageRegion.list")
            compose.assertPageOverGroup()
            compose.onNodeWithTag("languageRegion.language").assertExists()
            compose.onNodeWithTag("languageRegion.zone.auto").assertExists()
            device.pressBack()
            waitTag("assistant.page")
            device.pressBack()
            waitTag("group.tabs")
            assertTab("more")

            device.pressBack()
            waitTag("groups.list")
            assertOnList()

            compose.onNodeWithTag("groups.dock.impo").performClick()
            waitTag("group.tabs")
            assertTab("chat")
            compose.onNodeWithTag("group.back").performClick()
            waitTag("groups.list")
            assertOnList()
        }
    }
}

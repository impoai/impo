package ai.impo.ui

import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.isSelected
import androidx.compose.ui.test.junit4.ComposeTestRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.UiDevice

private fun ComposeTestRule.has(tag: String) = onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty()

internal fun ComposeTestRule.showGroups() {
    repeat(6) {
        waitUntil(20_000) { has("groups.list") || has("group.header") || has("group.tabs") || onAllNodesWithContentDescription("Back").fetchSemanticsNodes().isNotEmpty() }
        if (has("groups.list") || has("group.header") || has("group.tabs")) return
        UiDevice.getInstance(InstrumentationRegistry.getInstrumentation()).pressBack()
        waitForIdle()
    }
    throw AssertionError("Neither the group list nor a group is showing")
}

internal fun ComposeTestRule.enterGroup(row: String = "groups.dock.impo") {
    showGroups()
    if (has("group.tabs") || has("group.header")) return
    waitUntil(10_000) { has(row) }
    onNodeWithTag(row).performClick()
    waitUntil(10_000) { has("group.header") }
}

internal fun ComposeTestRule.openTab(route: String) {
    enterGroup()
    if (route == "chat") {
        if (has("group.tabs")) onNodeWithTag("group.details.close").performClick()
        return
    }
    if (!has("group.tabs")) onNodeWithTag("group.header.details").performClick()
    waitUntil(5_000) { has("nav.$route") }
    onNodeWithTag("nav.$route").performClick()
    waitUntil(5_000) { onAllNodes(hasTestTag("nav.$route") and isSelected()).fetchSemanticsNodes().isNotEmpty() }
}

internal fun ComposeTestRule.openGroupPage(route: String) {
    val tab = GroupTab.entries.firstOrNull { it.route == route }
    if (tab != null) { openTab(route); return }
    val row = AgentSettingsRow.entries.first { AgentSettingsRows.route(it) == route }
    openTab(GroupTab.Agent.route)
    waitUntil(10_000) { has(row.tag) }
    onNodeWithTag(row.tag).performScrollTo().performClick()
}

internal fun ComposeTestRule.openMomentsPreferences() {
    openTab("brief")
    val menu = SemanticsMatcher("the Moments page menu") { node ->
        node.config.getOrNull(SemanticsProperties.TestTag).let { it == "today.menu" || it?.startsWith("brief.menu.") == true }
    }
    waitUntil(20_000) { onAllNodes(menu).fetchSemanticsNodes().isNotEmpty() }
    onNodeWithTag("brief.list").performScrollToIndex(0)
    onAllNodes(menu).onFirst().performClick()
    waitUntil(5_000) { has("brief.settings") }
    onNodeWithTag("brief.settings").performClick()
    waitUntil(10_000) { has("briefSettings.form") }
}

internal fun ComposeTestRule.backToGroups() {
    showGroups()
    if (has("group.tabs")) openTab("chat")
    if (has("group.header")) onNodeWithTag("group.back").performClick()
    waitUntil(10_000) { has("groups.list") }
}

internal fun ComposeTestRule.openSettings() {
    backToGroups()
    waitUntil(10_000) { has("groups.me") }
    onNodeWithTag("groups.me").performClick()
    waitUntil(10_000) { has("settings.list") }
}

internal fun ComposeTestRule.openDevicePermissions(tag: String) {
    openSettings()
    onNodeWithTag("settings.list").performScrollToNode(hasTestTag("settings.device"))
    onNodeWithTag("settings.device").performClick()
    waitUntil(10_000) { has("phone.microphone") }
    onNodeWithTag("settings.list").performScrollToNode(hasTestTag(tag))
}

internal fun ComposeTestRule.assertPageOverGroup() {
    onAllNodesWithTag("group.tabs").assertCountEquals(0)
    onAllNodesWithTag("groups.list").assertCountEquals(0)
}

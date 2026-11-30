package ai.impo.ui

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.junit4.ComposeTestRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipe

internal fun ComposeTestRule.openSidebarPage(route: String) {
    val row = "sidebar.$route"
    waitUntil(20_000) { onAllNodesWithTag("sidebar.edge").fetchSemanticsNodes().isNotEmpty() }
    onNodeWithTag("sidebar.edge").performTouchInput { swipe(Offset(8f, height * .4f), Offset(900f, height * .4f), 500) }
    waitUntil(10_000) { onAllNodesWithTag(row).fetchSemanticsNodes().isNotEmpty() }
    onNodeWithTag(row).performClick()
    waitUntil(10_000) { onAllNodesWithTag("sidebar.panel").fetchSemanticsNodes().isEmpty() }
}

internal fun ComposeTestRule.assertNoDockTabSelected() {
    for (tab in listOf("chat", "brief")) onNodeWithTag("nav.$tab").assertIsNotSelected()
}

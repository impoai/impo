package ai.impo.ui

import ai.impo.client.UserModelCommitment
import ai.impo.client.UserModelThread
import ai.impo.data.UserSettings
import org.junit.Assert.*
import org.junit.Test
import java.time.Instant
import java.time.ZoneOffset

class AboutYouTextTest {
    @get:org.junit.Rule val translations: org.junit.rules.TestRule = ai.impo.TestAppCatalog()
    private val utc = ZoneOffset.UTC
    private val now = Instant.parse("2026-10-25T12:00:00Z")

    @Test fun commitmentDatesReadAsOnTheWeb() {
        val open = UserModelCommitment("c1", "mine", "Jerry", "Send the deck", dueAt = "2026-10-30T00:00:00.000Z")
        assertEquals("Due Oct 30", commitmentDue(open, now, utc))
        assertEquals("Overdue since Oct 20", commitmentDue(open.copy(dueAt = "2026-10-20T00:00:00.000Z"), now, utc))
        assertEquals("No due date", commitmentDue(open.copy(dueAt = null), now, utc))
        assertEquals(" · Done Oct 23", commitmentClosedLine(open.copy(status = "done", closedAt = "2026-10-23T10:00:00.000Z"), utc))
        assertEquals(" · Won't happen", commitmentClosedLine(open.copy(status = "dropped"), utc))
        assertEquals("Paused · Last mentioned Oct 24", threadActivity(UserModelThread("t1", "Partnership", status = "paused", lastActivityAt = "2026-10-24T09:00:00.000Z"), utc))
        assertEquals("Last mentioned Oct 24", threadActivity(UserModelThread("t1", "Partnership", lastActivityAt = "2026-10-24T09:00:00.000Z"), utc))
    }

    @Test fun agentIsNamedOrImpo() {
        assertEquals("Impo", agentReference(UserSettings()))
        assertEquals("Your agent", capitalized("your agent"))
    }

    @Test fun memoryKeepsTheTwoExistingReadingTabs() {
        assertEquals(listOf("Overview", "Memories"), aboutYouTabs().map { it.second })
    }

    @Test fun settingsPanelsAndPlanCopyFollowTheWeb() {
        assertEquals(listOf("Account", "Plan", "Usage", "Appearance", "Text size", "Privacy & AI data", "Permissions", "Storage", "Help & support", "About Impo", "Debug", "Open-source notices"), settingsPanels.values.toList())
        assertEquals("Free · Pro adds Power mode, better images and Rewinds up to 8 hours. Your account's plan applies on every device.", planDescription(UserSettings()))
        assertEquals("You're on Impo Pro. Your plan applies on every device.", planDescription(UserSettings(planPro = true)))
    }

    @Test fun everySpaceShowsTheImpoMarkInBothThemes() {
        assertEquals(ai.impo.R.drawable.avatar_impo, avatarResource(dark = false))
        assertEquals(ai.impo.R.drawable.avatar_impo_dark, avatarResource(dark = true))
    }
    @Test fun agentLooksUseTheSameTwentyEightPercentRoundedSquare() {
        for (size in listOf(20f, 42f, 84f, 108f)) {
            val outline = AgentLookShape.createOutline(androidx.compose.ui.geometry.Size(size, size),
                androidx.compose.ui.unit.LayoutDirection.Ltr, androidx.compose.ui.unit.Density(1f)) as androidx.compose.ui.graphics.Outline.Rounded
            val expected = size * .28f
            assertEquals(expected, outline.roundRect.topLeftCornerRadius.x, .001f)
            assertEquals(expected, outline.roundRect.bottomRightCornerRadius.y, .001f)
        }
    }

}

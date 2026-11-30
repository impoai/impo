package ai.impo.ui

import ai.impo.client.UserModelCommitment
import ai.impo.client.UserModelThread
import ai.impo.data.UserSettings
import org.junit.Assert.*
import org.junit.Test
import java.time.Instant
import java.time.ZoneOffset

class AboutYouTextTest {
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
        assertEquals("impo", agentReference(UserSettings()))
        assertEquals("Your agent", capitalized("your agent"))
    }

    @Test fun memoryKeepsTheTwoExistingReadingTabs() {
        assertEquals(listOf("Overview", "Memories"), aboutYouTabs().map { it.second })
    }

    @Test fun settingsPanelsAndPlanCopyFollowTheWeb() {
        assertEquals(listOf("Account", "Appearance", "Privacy & AI data", "Permissions", "Debug", "Help & support", "About Impo", "Open-source notices"), settingsPanels.values.toList())
        assertEquals("Free · Pro adds Power mode, better images and Rewinds up to 8 hours. Your account's plan applies on every device.", planDescription(UserSettings()))
        assertEquals("You're on Impo Pro. Your plan applies on every device.", planDescription(UserSettings(planPro = true)))
    }

    @Test fun impoLookLeadsTheAvatarsWithoutChangingStoredIndexes() {
        assertEquals(listOf(3, 0, 1, 2, 4, 5), avatarChoices)
        assertEquals(ai.impo.R.drawable.avatar_impo, avatarResources[3])
        assertEquals(ai.impo.R.drawable.avatar_impo, avatarResource(3))
        assertEquals(ai.impo.R.drawable.avatar_moss, avatarResource(0))
        assertEquals(ai.impo.R.drawable.avatar_impo, avatarResource(-1))
        assertEquals(ai.impo.R.drawable.avatar_impo, avatarResource(6))
        // The Impo look is named like the app: Impo, or 应诺 on a Chinese device.
        assertNull(avatarLookNames[avatarChoices.first()])
        assertEquals(listOf("Moss", "Mist", "Tide", "Stone", "Dusk"), avatarChoices.drop(1).map { avatarLookNames[it] })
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

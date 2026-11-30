package ai.impo.ui

import ai.impo.client.LookPerson
import ai.impo.client.SwitchLabel
import ai.impo.client.SwitchPicture
import androidx.compose.ui.unit.dp
import org.junit.Assert.*
import org.junit.Test

/** contracts/family-everyday.md, The switch's layout: where the row goes and what never gives way (in dp, density 1). */
class SwitchLayoutTest {
    @Test fun aRowThatFitsStaysOnTheCentre() {
        // A wide bar with one button on each side: the whole row fits on the centre.
        assertEquals(CentreSlot(536, true), centreSlot(width = 624, leading = 44, trailing = 44, natural = 160, fixed = 88, minName = 64))
        // A short row stays on the centre even where a cut name would get under 64.
        assertEquals(CentreSlot(36, true), centreSlot(width = 324, leading = 44, trailing = 144, natural = 36, fixed = 30, minName = 64))
    }

    @Test fun thePhoneBarWithOneButtonOnEachSideKeepsTheRowOnTheCentre() {
        // 360 dp (324 inside the bar's sides), the sidebar and Auto read only: 2 × (162 − 44) = 236 on the centre.
        assertEquals(CentreSlot(236, true), centreSlot(width = 324, leading = 44, trailing = 44, natural = 500, fixed = 88, minName = 64))
    }

    @Test fun aLongNameIsCutOnTheCentreWhileItKeeps64() {
        // Leading 94, trailing 144 in a 624 bar: 2 × min(218, 168) = 336 on the centre; the name keeps 336 − 88 = 248.
        assertEquals(CentreSlot(336, true), centreSlot(width = 624, leading = 94, trailing = 144, natural = 500, fixed = 88, minName = 64))
        // Exactly 64 left for the name still stays on the centre.
        assertEquals(CentreSlot(152, true), centreSlot(width = 400, leading = 44, trailing = 124, natural = 300, fixed = 88, minName = 64))
    }

    @Test fun underThatTheRowGoesBetweenTheButtons() {
        // A 324 dp bar with three buttons on the right (Android's header before 98a8b68b).
        assertEquals(CentreSlot(136, false), centreSlot(width = 324, leading = 44, trailing = 144, natural = 200, fixed = 88, minName = 64))
        // Two buttons on the left as well: 86 between them.
        assertEquals(CentreSlot(86, false), centreSlot(width = 324, leading = 94, trailing = 144, natural = 120, fixed = 68, minName = 64))
        // One dp short of 64 for the name.
        assertFalse(centreSlot(width = 400, leading = 44, trailing = 125, natural = 300, fixed = 88, minName = 64).onCentre)
        // Buttons wider than the bar leave no room, never a negative one.
        assertEquals(CentreSlot(0, false), centreSlot(width = 100, leading = 60, trailing = 60, natural = 80, fixed = 60, minName = 64))
    }

    @Test fun thePictureTheGapsAndTheChevronNeverGiveWay() {
        val agent = SwitchLabel(SwitchPicture.Agent(1), "Momo")
        // 8 sides ×2, 28 agent, 8, name, 4, 12 chevron.
        assertEquals(68.dp, switchFixedWidth(agent, chevron = true))
        assertEquals("the agent button has no chevron", 52.dp, switchFixedWidth(agent, chevron = false))
        val faces = { n: Int -> SwitchLabel(SwitchPicture.Faces((1..n).map { LookPerson("P$it") }), "The Smiths") }
        assertEquals("one face", 64.dp, switchFixedWidth(faces(1), chevron = true))
        assertEquals("three faces of 24 overlapping by half", 88.dp, switchFixedWidth(faces(3), chevron = true))
        assertEquals("the bar draws three of four", 88.dp, switchFixedWidth(faces(4), chevron = true))
        assertEquals("no name: picture, 8, chevron", 64.dp, switchFixedWidth(SwitchLabel(SwitchPicture.Empty, " "), chevron = true))
    }

    @Test fun theGroupSettingsButtonIsPartOfTheCentredRow() {
        val smiths = SwitchLabel(SwitchPicture.Faces((1..3).map { LookPerson("P$it") }), "The Smiths")
        assertEquals("the switch, 8, the 44 dp button", 140.dp, switchFixedWidth(smiths, chevron = true, settings = true))
        assertEquals("no name: the button still keeps its size", 116.dp, switchFixedWidth(SwitchLabel(SwitchPicture.Empty, null), chevron = true, settings = true))
        assertEquals("a 360 dp phone, the row 8 off each button: 2 × (162 − 44 − 8) on the centre, 80 for the name", CentreSlot(220, true),
            centreSlot(width = 324, leading = 44 + 8, trailing = 44 + 8, natural = 500, fixed = 140, minName = 64))
        assertEquals("a 320 dp phone leaves the name 40: between the buttons, here the same place", CentreSlot(180, false),
            centreSlot(width = 284, leading = 44 + 8, trailing = 44 + 8, natural = 500, fixed = 140, minName = 64))
    }
}

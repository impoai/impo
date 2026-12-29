package ai.impo.ui

import ai.impo.client.BoostEffect
import ai.impo.client.BoostRules
import ai.impo.client.FirstBoost
import ai.impo.client.SpentUsage
import ai.impo.client.Usage
import ai.impo.client.UsageWhy
import org.junit.Assert.*
import org.junit.Test
import java.time.ZoneId
import java.util.Locale

class UsageTextTest {
    @get:org.junit.Rule val translations: org.junit.rules.TestRule = ai.impo.TestAppCatalog()
    @Test fun rowShowsThePercentOrWhyItCannot() {
        assertEquals("37% used", usageRowValue(Usage(37, "2026-11-30T00:00:00.000Z"), false))
        assertEquals("100% used", usageRowValue(Usage(140, "2026-11-30T00:00:00.000Z"), false))
        assertEquals("…", usageRowValue(null, false))
        assertEquals("Unavailable", usageRowValue(null, true))
        assertEquals("0% used", usagePercentText(-3))
    }
    @Test fun resetIsTheWeekdayAndTimeOnThisDevice() {
        val utc = usageResetText("2026-11-30T00:00:00.000Z", ZoneId.of("UTC"), Locale.US)
        assertTrue(utc, utc.startsWith("Resets Monday 12:00"))
        val shanghai = usageResetText("2026-11-29T16:00:00.000Z", ZoneId.of("Asia/Shanghai"), Locale.US)
        assertTrue(shanghai, shanghai.startsWith("Resets Monday 12:00"))
        val newYork = usageResetText("2026-11-30T00:00:00.000Z", ZoneId.of("America/New_York"), Locale.US)
        assertTrue(newYork, newYork.startsWith("Resets Sunday 7:00"))
        assertEquals("", usageResetText("not a time"))
    }
    @Test fun eachSpaceSaysWhoseUsageItIs() {
        assertEquals("Only your own chats count here. Each group has its own usage.", usageFooter(false))
        assertEquals("Everyone in this group shares this usage. Boosts add more.", usageFooter(true))
        assertTrue(usageUsedUpNotice(true).endsWith("A Boost adds more."))
        assertFalse(usageUsedUpNotice(false).contains("Boost"))
    }
    @Test fun theLookLineCarriesTheZapAndAPictureSaysBoosted() {
        assertEquals("Look for Boost on a group's picture. Tap it to see who boosted.", boostLookText("Boost").text)
        assertEquals("The Smiths, Boosted", boostedLabel("The Smiths", true))
        assertEquals("The Smiths", boostedLabel("The Smiths", false))
        assertEquals("The Smiths", boostedLabel("The Smiths", null))
    }
    @Test fun theBoostEffectSaysWhatTheServerCounted() {
        val (title, details) = boostEffectText(BoostEffect.First(FirstBoost(4.0, powerChosen = false)))
        assertEquals("The first Boost gives this group 4× its weekly allowance", title)
        assertEquals(listOf("Your personal allowance stays the same.", "The owner or an admin can then choose Power."), details)
        assertTrue(boostEffectText(BoostEffect.First(FirstBoost(2.5, powerChosen = true))).first.contains("2.5×"))
        assertEquals("One more Boost should restore Power and images" to listOf("About 43% of this week's allowance would be left."),
            boostEffectText(BoostEffect.One(BoostEffect.Regained.Both, 43)))
        assertEquals("It takes about 2 more Boosts to restore images" to listOf("One is not enough."),
            boostEffectText(BoostEffect.More(BoostEffect.Regained.Images, 2, powerOnly = false)))
        assertEquals("Resets in about 40 min" to listOf("You can keep chatting until then."), boostEffectText(BoostEffect.Soon(40)))
    }
    @Test fun theConfirmationSaysWhatIsLeftBeforeItAsks() {
        val lines = boostConfirmText(BoostEffect.Available(BoostEffect.Regained.Both, 77), BoostRules.Offer.Boost(2, 2))
        assertEquals("Power and images are available", lines.first())
        assertEquals("After this, 1 of 2 Boosts are available.", lines[2])
        assertEquals(2, boostConfirmText(null, BoostRules.Offer.Boost(1, 2)).size)
    }
    @Test fun theNoteSaysWhatPausedAndWhenItResets() {
        val lighter = usageNoteText(SpentUsage(true, "2026-12-21T08:00:00.000Z"))
        assertTrue(lighter, lighter.startsWith("This group reached its weekly limit, so a lighter model replied. The limit resets "))
        assertTrue(usageNoteText(SpentUsage(false, "2026-12-21T08:00:00.000Z")).contains("so images are paused"))
        assertEquals("There isn't enough of this week's allowance left for an image.", usageWhyText(UsageWhy.NoRoom))
        assertEquals(usageUsedUpNotice(true), usageWhyText(UsageWhy.Lighter))
    }
    @Test fun boostWordsFollowTheCount() {
        assertEquals("Boosted · 2", boostStateText(2))
        assertEquals("Not boosted", boostStateText(0))
        assertEquals("1 Boost", boostCount(1))
        assertEquals("2 Boosts", boostCount(2))
        assertEquals("Boosted", boostWord(true))
    }
}

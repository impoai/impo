package ai.impo.client

import org.junit.Test
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue

class FeatureNamesTest {
    @Test fun photoRecapHasOneNameAcrossPersonalAndFamilySurfaces() {
        assertEquals("Photo Recap", FeatureNames.photoRecap)
    }
    @Test fun theBackgroundFeedIsNamedMoments() {
        assertEquals("Moments", FeatureNames.moments)
        assertTrue("Moments" in FamilyText.about && "Today" !in FamilyText.about)
        assertTrue("Moments" in FamilyText.createIntro && "Today" !in FamilyText.createIntro)
        val invite = FamilyText.inviteMessage("Ana", "The Smiths", "ABCD-EF23", null)
        assertTrue("a shared chat, Moments and an agent" in invite && "Today" !in invite)
    }
}

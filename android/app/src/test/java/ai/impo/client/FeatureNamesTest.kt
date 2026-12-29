package ai.impo.client

import ai.impo.*

import org.junit.Test
import org.junit.Assert.assertEquals

class FeatureNamesTest {
    @get:org.junit.Rule val translations: org.junit.rules.TestRule = ai.impo.TestAppCatalog()
    @Test fun photoRecapHasOneNameAcrossPersonalAndFamilySurfaces() {
        assertEquals("Photo Recap", FeatureNames.photoRecap)
    }
    @Test fun theBackgroundFeedIsNamedMoments() {
        assertEquals("Moments", FeatureNames.moments)
    }

    @Test fun groupRuleListsNameWhatIsPrivateAndWhoPays() {
        assertEquals(4, FamilyText.joinRules.size)
        assertEquals("Your location is off until you share it", FamilyText.joinRules[2])
        assertEquals("Impo here uses the owner's allowance", FamilyText.joinRules.last())
        assertEquals(3, FamilyText.moveRules.size)
        assertEquals("You can't move it back", FamilyText.moveRules.last())
    }
}

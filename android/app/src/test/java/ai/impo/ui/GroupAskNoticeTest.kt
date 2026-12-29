package ai.impo.ui

import org.junit.Assert.*
import org.junit.Test

class GroupAskNoticeTest {
    @Test fun theIntroAppearsOnlyInAnUnlockedGroupChatWhileTheFlagIsUnset() {
        val visit = GroupAgentIntroVisit(seen = false)
        assertTrue(visit.shouldShow(inGroupChat = true, allowsWork = true))
        assertFalse("flag set", GroupAgentIntroVisit(seen = true).shouldShow(inGroupChat = true, allowsWork = true))
        assertFalse("Personal has no Group chat", visit.shouldShow(inGroupChat = false, allowsWork = true))
        assertFalse("the owner-only Group stays locked", visit.shouldShow(inGroupChat = true, allowsWork = false))
    }

    @Test fun gotItSetsTheFlagAndTheSwitchHintWaitsForTheNextVisit() {
        val acknowledged = GroupAgentIntroVisit(seen = false).acknowledge()
        assertTrue(acknowledged.seen)
        assertFalse(acknowledged.shouldShow(inGroupChat = true, allowsWork = true))
        val (sameVisit, hintNow) = acknowledged.afterTurningOn()
        assertTrue(sameVisit.seen)
        assertFalse("not together with the switch hint in one visit", hintNow)
        val nextVisit = GroupAgentIntroVisit(seen = true)
        assertFalse(nextVisit.shouldShow(inGroupChat = true, allowsWork = true))
        assertTrue("a later visit's first switch-on shows the hint", nextVisit.afterTurningOn().second)
    }

    @Test fun turningAskImpoOnCompletesAnUnseenIntroAndSkipsTheHint() {
        val (afterOn, hint) = GroupAgentIntroVisit(seen = false).afterTurningOn()
        assertTrue("the first switch-on sets the flag", afterOn.seen)
        assertFalse(hint)
        assertFalse(afterOn.shouldShow(inGroupChat = true, allowsWork = true))
        assertFalse("still the same visit", afterOn.afterTurningOn().second)
    }
}

package ai.impo.client

import org.junit.Assert.*
import org.junit.Test

class GroupWaitingTest {
    private val owner = FamilyMember("m-owner", "active", "owner", FamilyPerson("alice", "Alice", self = true))
    private val ben = FamilyMember("m-ben", "active", person = FamilyPerson("ben", "Ben"))
    private val invite = FamilyMember("m-invite", "pending", contact = "••••1234", expiresAt = "2026-12-18T09:00:00.000Z")

    @Test fun anOwnerAloneWaitsAndAJoinedMemberEndsIt() {
        assertTrue("owner alone", groupWaitsForMembers(owner = true, members = listOf(owner), count = 1))
        assertTrue("a pending invite does not count", groupWaitsForMembers(owner = true, members = listOf(owner, invite), count = 1))
        assertFalse("owner and one active member", groupWaitsForMembers(owner = true, members = listOf(owner, ben), count = 2))
    }

    @Test fun aMemberNeverSeesItAndAnUnknownSizeNeverLocks() {
        assertFalse("member view", groupWaitsForMembers(owner = false, members = listOf(owner), count = 1))
        assertFalse("member view before the list is read", groupWaitsForMembers(owner = false, members = null, count = null))
        assertFalse("size not known yet", groupWaitsForMembers(owner = true, members = null, count = null))
    }

    @Test fun theCountStandsInUntilTheListIsReadAndTheListWins() {
        assertTrue(groupWaitsForMembers(owner = true, members = null, count = 1))
        assertFalse(groupWaitsForMembers(owner = true, members = null, count = 3))
        assertFalse("a member joined since GET /family", groupWaitsForMembers(owner = true, members = listOf(owner, ben), count = 1))
        assertTrue("the last member was removed since GET /family", groupWaitsForMembers(owner = true, members = listOf(owner, invite), count = 2))
    }

    @Test fun aSoloOwnerSummonsImpoOnlyByTheSwitch() {
        assertTrue(groupWaitsForMembers(owner = true, members = listOf(owner, invite), count = 1))
        val ask = GroupAskAgent("smiths")
        assertEquals(SummonMark.Off, MainChatComposerMode.Group.summonMark(ask.isOn))
        assertEquals(MainChatRoute.Members, MainChatMentions.route(true, ask.addressesAgent(once = false, now = 0), "Hello", null))
        val on = ask.set(true, now = 0)
        assertEquals(SummonMark.On, MainChatComposerMode.Group.summonMark(on.isOn))
        val route = MainChatMentions.route(true, on.addressesAgent(once = false, now = 0), "Hello", null)
        assertEquals(MainChatRoute.GroupAskAgent, route)
        assertEquals("agent", route.addressedTo)
    }
}

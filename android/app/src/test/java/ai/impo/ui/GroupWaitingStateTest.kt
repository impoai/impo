package ai.impo.ui

import ai.impo.client.Family
import ai.impo.client.FamilyMember
import ai.impo.client.FamilyPerson
import ai.impo.client.KeptSpaces
import ai.impo.client.OwnerContext
import ai.impo.data.Account
import ai.impo.data.ActiveContext
import ai.impo.data.AppState
import org.junit.Assert.*
import org.junit.Test

class GroupWaitingStateTest {
    private val smiths = "7b0f4d36-5b8a-4f53-9d1e-0c4c2b8b9a11"
    private val lins = "0c4c2b8b-9a11-4f53-9d1e-7b0f4d365b8a"
    private val account = Account("user_1", "Alice", "a@example.com", "https://api.impo.ai", false, "sess_1")
    private val alice = FamilyPerson("user_1", "Alice", self = true)
    private val ownerRow = FamilyMember("m-owner", "active", "owner", alice)
    private val ben = FamilyMember("m-ben", "active", person = FamilyPerson("user_2", "Ben"))
    private val invite = FamilyMember("m-invite", "pending", contact = "••••1234")
    private val contexts = listOf(OwnerContext(smiths, "family", "The Smiths", "owner"), OwnerContext(lins, "family", "The Lins", "member"))

    private fun open(role: String, members: List<FamilyMember>?, count: Int = 1) = AppState(
        account = account.copy(context = ActiveContext(smiths, "The Smiths", role)), contexts = contexts,
        family = Family(smiths, "The Smiths", role, alice, members = count), familyLoaded = true,
        familyMembers = members.orEmpty().filter { !it.isPending }, familyMembersLoaded = members != null)

    @Test fun personalIsNeverLocked() {
        val personal = AppState(account = account, contexts = contexts, kept = KeptSpaces().withFamily(smiths, "The Smiths", count = 1))
        assertFalse(personal.groupWaiting)
        assertFalse(personal.groupWaits(null))
    }

    @Test fun theOpenGroupLocksForItsOwnerAloneOnly() {
        assertTrue("owner alone", open("owner", listOf(ownerRow)).groupWaiting)
        assertTrue("owner and a pending invite", open("owner", listOf(ownerRow, invite)).groupWaiting)
        assertFalse("owner and one active member", open("owner", listOf(ownerRow, ben), count = 2).groupWaiting)
        assertFalse("member view", open("member", listOf(ownerRow, ben), count = 2).groupWaiting)
        assertTrue("GET /family alone, before the member list", open("owner", null).groupWaiting)
    }

    @Test fun aRefreshUnlocksWhenSomeoneJoinsAndLocksWhenTheLastOneLeaves() {
        val alone = open("owner", listOf(ownerRow, invite))
        assertTrue(alone.groupWaiting)
        val joined = alone.copy(family = alone.family!!.copy(members = 2), familyMembers = listOf(ownerRow, ben))
        assertFalse("the family sync notice reads the new member", joined.groupWaiting)
        val removed = joined.copy(familyMembers = listOf(ownerRow))
        assertTrue("the member list after a remove, before GET /family again", removed.groupWaiting)
        assertTrue(removed.copy(family = removed.family!!.copy(members = 1)).groupWaiting)
    }

    @Test fun taskRepliesAndRetriesWaitForAnActiveMemberWhileMainChatStaysOpen() {
        val alone = open("owner", listOf(ownerRow, invite))
        assertFalse(alone.groupAllowsSend(task = true))
        assertTrue(alone.groupAllowsSend(task = false))
        val joined = alone.copy(familyMembers = listOf(ownerRow, ben))
        assertTrue(joined.groupAllowsSend(task = true))
        assertTrue(joined.groupAllowsSend(task = false))
        assertFalse(joined.copy(familyMembers = listOf(ownerRow)).groupAllowsSend(task = true))
        assertTrue(AppState(account = account).groupAllowsSend(task = true))
    }

    @Test fun momentsKeepReadingAndSettingsAvailableButNeverStartGroupWorkForASoloOwner() {
        val waiting = open("owner", listOf(ownerRow, invite)).groupWorkAccess
        assertFalse(waiting.allowsWork)
        assertFalse(waiting.allowsMoment("task_draft"))
        assertFalse(waiting.allowsMoment("chat_draft"))
        assertTrue(waiting.allowsMoment("open_resource"))
        assertTrue(waiting.allowsMoment("open_feature"))
        assertTrue(waiting.allowsMoment("connect"))
        assertFalse(waiting.allowsMoment("open_game"))
        assertFalse(waiting.allowsFileDraft(toAgent = false))
        assertTrue(waiting.allowsFileDraft(toAgent = true))
        val group = open("member", listOf(ownerRow, ben), count = 2).groupWorkAccess
        assertTrue(group.allowsWork)
        assertTrue(group.allowsMoment("chat_draft"))
        assertTrue(group.allowsMoment("task_draft"))
        assertFalse(group.allowsMoment("open_game"))
        assertTrue(group.allowsFileDraft(toAgent = false))
        val personal = AppState(account = account).groupWorkAccess
        assertTrue(personal.allowsWork)
        assertTrue(personal.allowsMoment("open_game"))
    }

    @Test fun anOwnerAloneMayStopSharingAndPauseAnExistingScheduleOnly() {
        val waiting = open("owner", listOf(ownerRow, invite)).groupWorkAccess
        assertFalse(waiting.allowsSchedule(existing = false, enabled = false))
        assertFalse(waiting.allowsSchedule(existing = false, enabled = true))
        assertFalse(waiting.allowsSchedule(existing = true, enabled = true))
        assertTrue(waiting.allowsSchedule(existing = true, enabled = false))
        assertFalse(waiting.allowsSharing(enabled = true))
        assertTrue(waiting.allowsSharing(enabled = false))

        val joined = open("owner", listOf(ownerRow, ben)).groupWorkAccess
        assertTrue(joined.allowsSchedule(existing = false, enabled = true))
        assertTrue(joined.allowsSchedule(existing = true, enabled = true))
        assertTrue(joined.allowsSharing(enabled = true))
    }

    @Test fun aSharingControlUsesItsOwnGroupEvenWhenPersonalIsActive() {
        val personal = open("owner", listOf(ownerRow, invite)).copy(account = account)
        assertTrue(personal.groupWorkAccess.personal)
        assertTrue(personal.groupWorkAccess.allowsWork)
        assertFalse(personal.groupWorkAccess(smiths.uppercase()).allowsSharing(true))
        assertTrue(personal.groupWorkAccess(smiths).allowsSharing(false))
        assertTrue(personal.groupWorkAccess(lins).allowsSharing(true))
        assertFalse(personal.groupAllowsSend(task = true, ownerId = smiths))
        assertTrue(personal.groupAllowsSend(task = false, ownerId = smiths))
        assertTrue(personal.groupAllowsSend(task = true, ownerId = lins))
        val joined = personal.copy(familyMembers = listOf(ownerRow, ben))
        assertTrue(joined.groupWorkAccess(smiths).allowsSharing(true))
        assertTrue(joined.groupAllowsSend(task = true, ownerId = smiths))
    }

    @Test fun aForwardConfirmationStillNeedsAnAvailableDestination() {
        val joined = open("owner", listOf(ownerRow, ben), count = 2)
        assertTrue(joined.mayForwardTo(smiths.uppercase()))
        assertTrue(joined.mayForwardTo(null))
        assertFalse(joined.copy(busy = setOf("familyDissolve")).mayForwardTo(smiths))
        assertTrue(joined.copy(busy = setOf("familyDissolve")).mayForwardTo(lins))
        assertFalse(joined.copy(familyMembers = listOf(ownerRow)).mayForwardTo(smiths))
        assertFalse(joined.copy(contexts = contexts.filterNot { it.ownerId == lins }).mayForwardTo(lins))
        assertFalse(joined.copy(profileLocalLoaded = true, profile = joined.profile.copy(onboarded = false, family = true)).mayForwardTo(null))
        assertFalse(joined.copy(account = null).mayForwardTo(smiths))
    }

    @Test fun aGroupNotYetReadIsNotLocked() {
        val loading = AppState(account = account.copy(context = ActiveContext(smiths, "The Smiths", "owner")), contexts = contexts)
        assertFalse(loading.groupWaiting)
        assertTrue("its kept look says the owner is alone", loading.copy(kept = KeptSpaces().withFamily(smiths, "The Smiths", count = 1)).groupWaiting)
    }

    @Test fun listedGroupsUseTheirRoleAndKeptCount() {
        val kept = KeptSpaces().withFamily(smiths, "The Smiths", count = 1).withFamily(lins, "The Lins", count = 1)
        val personal = AppState(account = account, contexts = contexts, kept = kept)
        assertTrue("an owned group with one person", personal.groupWaits(smiths.uppercase()))
        assertFalse("a group the reader is a member of", personal.groupWaits(lins))
        assertFalse("an owned group with two people", personal.copy(kept = kept.withFamily(smiths, "The Smiths", count = 2)).groupWaits(smiths))
        assertFalse("never counted", AppState(account = account, contexts = contexts).groupWaits(smiths))
    }

    @Test fun aRedeemedGroupOpensFromItsAnswerBeforeAnyRead() {
        val answer = Family(smiths, "The Smiths", "member", FamilyPerson("user_9", "Sam"), members = 3)
        val kept = KeptSpaces().withFamily(answer.id, answer.name, count = answer.members)
        val opened = AppState(account = account.copy(context = ActiveContext(answer.id, answer.name, answer.role)), kept = kept)
        assertFalse("before the profile, the context list or GET /family answer", opened.profileRead || opened.contextsRead || opened.familyLoaded)
        assertFalse("the chat is usable at once", opened.groupWaiting)
        assertEquals("the people count comes from the redeem answer", 3, groupInfoRoster(smiths, null, emptyList(), false, kept).count)
        assertEquals("The Smiths", groupInfoName(smiths, null, null, kept))
        assertEquals(3, ai.impo.client.switchMenu(false, smiths, answer.name, emptyList(), null, emptyList(), emptyList(), kept = kept).families.single().people)
    }

    @Test fun anUnknownRoleOrCountNeverLocks() {
        val unknownRole = AppState(account = account.copy(context = ActiveContext(smiths, "The Smiths")), kept = KeptSpaces().withFamily(smiths, "The Smiths", count = 1))
        assertFalse("role not known yet", unknownRole.groupWaiting)
        assertFalse("role and count not known yet", unknownRole.copy(kept = KeptSpaces()).groupWaiting)
        assertFalse("the share picker uses the same decision", unknownRole.groupWaits(smiths))
    }
}

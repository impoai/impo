package ai.impo.ui

import ai.impo.client.Family
import ai.impo.client.FamilyMember
import ai.impo.client.FamilyPerson
import ai.impo.client.KeptSpaces
import ai.impo.client.LookPerson
import ai.impo.client.MessageAuthor
import ai.impo.client.OwnerContext
import ai.impo.client.ProtocolJson
import ai.impo.data.Account
import ai.impo.data.ActiveContext
import ai.impo.data.AppState
import ai.impo.data.inviteGroup
import ai.impo.data.mayInvite
import org.junit.Assert.*
import org.junit.Test

class GroupInfoInviteTest {
    private val cedar = "3a1c9e20-5b8a-4f53-9d1e-0c4c2b8b9a11"
    private val smiths = "7b0f4d36-5b8a-4f53-9d1e-0c4c2b8b9a11"
    private val account = Account("user_1", "Alice", "a@example.com", "https://api.impo.ai", false, "sess_1")
    private val alice = FamilyPerson("user_1", "Alice", self = true)
    private val ownerRow = FamilyMember("m-owner", "active", "owner", alice)
    private val ben = FamilyMember("m-ben", "active", person = FamilyPerson("user_2", "Ben"))
    private val invite = FamilyMember("m-invite", "pending", contact = "••••1234")
    private val kept = KeptSpaces().withFamily(cedar, "Cedar QA", listOf(LookPerson("Alice", self = true), LookPerson("Ben")), 2)
    private val read = Family(cedar, "Cedar QA", "owner", alice, members = 2)

    private fun inCedar(role: String = "owner", family: Family? = null, loaded: Boolean = false, members: List<FamilyMember>? = null,
        spaces: KeptSpaces = kept, contexts: List<OwnerContext> = emptyList(), contextsRead: Boolean = false) = AppState(
        account = account.copy(context = ActiveContext(cedar, "Cedar QA", role)), kept = spaces, contexts = contexts, contextsRead = contextsRead,
        family = family, familyLoaded = loaded, familyMembers = members.orEmpty().filter { !it.isPending },
        familyPendingInvites = members.orEmpty().filter { it.isPending }, familyMembersLoaded = members != null)

    @Test fun groupInfoDrawsTheKeptRosterBeforeTheReadAnswers() {
        val roster = groupInfoRoster(cedar, null, emptyList(), membersLoaded = false, kept = kept)
        assertEquals(listOf(GroupInfoPerson("Alice", null, true), GroupInfoPerson("Ben", null, false)), roster.people)
        assertEquals(2, roster.count)
        assertTrue("removing a member waits for the read roster", roster.removable.isEmpty())
        assertEquals("the read Group's count before its members answer", 3,
            groupInfoRoster(cedar, read.copy(members = 3), emptyList(), membersLoaded = false, kept = kept).count)
    }

    @Test fun theReadRosterReplacesTheKeptOne() {
        val roster = groupInfoRoster(cedar, read, listOf(ownerRow, ben, invite).filter { !it.isPending }, membersLoaded = true, kept = kept)
        assertEquals(listOf("Alice", "Ben"), roster.people.map { it.name })
        assertEquals(2, roster.count)
        assertEquals("only another active member can be removed", listOf(ben), roster.removable)
        val asMember = groupInfoRoster(cedar, read.copy(role = "member"), listOf(ownerRow, ben), membersLoaded = true, kept = kept)
        assertTrue("members cannot remove", asMember.removable.isEmpty())
    }

    @Test fun managersGetTheAdminMenuAndOnlyTheOwnerMakesOwners() {
        val cy = FamilyMember("m-cy", "active", "admin", FamilyPerson("user_3", "Cy"))
        val rows = listOf(ownerRow, cy, ben)
        val asOwner = groupInfoRoster(cedar, read, rows, membersLoaded = true, kept = kept).people.associateBy { it.name }
        assertNull("the owner's own cell has no menu", asOwner["Alice"]?.member)
        assertEquals(AdminChange.Remove, asOwner["Cy"]?.admin)
        assertEquals(AdminChange.Make, asOwner["Ben"]?.admin)
        assertTrue(asOwner["Ben"]?.transferable == true)
        assertTrue("an admin can be made the owner", asOwner["Cy"]?.transferable == true)
        assertEquals("admin", asOwner["Cy"]?.role)

        val bob = FamilyPerson("user_4", "Bob", self = true)
        val owner = FamilyMember("m-alice", "active", "owner", alice.copy(self = false))
        val me = FamilyMember("m-bob", "active", "admin", bob)
        val asAdmin = groupInfoRoster(cedar, read.copy(role = "admin"), listOf(owner, me, cy, ben), membersLoaded = true, kept = kept)
        val people = asAdmin.people.associateBy { it.name }
        assertEquals("an admin can start a group with the owner", owner, people["Alice"]?.member)
        assertNull("an admin cannot change the owner's role", people["Alice"]?.admin)
        assertNull("never yourself", people["Bob"]?.member)
        assertEquals(AdminChange.Remove, people["Cy"]?.admin)
        assertEquals(AdminChange.Make, people["Ben"]?.admin)
        assertFalse("an admin never transfers", people["Ben"]?.transferable == true)
        assertEquals("an admin removes others but not the owner", listOf(cy, ben), asAdmin.removable)

        val asMember = groupInfoRoster(cedar, read.copy(role = "member"), rows, membersLoaded = true, kept = kept)
        assertEquals(listOf(cy, ben), asMember.people.mapNotNull { it.member })
        assertTrue("a member cannot manage anyone", asMember.people.all { it.admin == null && !it.transferable })
    }

    @Test fun onlyAnotherIdentifiedMemberCanOpenAPersonCard() {
        val author = MessageAuthor("Ben", false, "member", "u2", "face", pro = true)
        assertEquals(FamilyPerson("u2", "Ben", "face", pro = true), author.personCardTarget())
        assertNull(author.copy(kind = "gadget").personCardTarget())
        assertNull(author.copy(kind = null).personCardTarget())
        assertNull(author.copy(self = true).personCardTarget())
        assertNull(author.copy(userId = null).personCardTarget())
        assertNull(author.copy(userId = " ").personCardTarget())
    }

    @Test fun theMemberMarkComesFromAnActivePersonsPlanOnly() {
        val paid = ProtocolJson.decodeFromString<FamilyMember>(
            """{"id":"m","status":"active","person":{"userId":"u","name":"Ben","pro":true}}""")
        assertTrue(paid.isPro)
        assertFalse(paid.copy(status = "pending").isPro)
        assertFalse(ownerRow.copy(boosts = 2).isPro)
        assertFalse(ben.copy(role = "admin").isPro)
        val mine = ownerRow.copy(person = alice.copy(pro = true))
        val roster = groupInfoRoster(cedar, read, listOf(mine, paid, ben), membersLoaded = true, kept = kept)
        assertEquals(listOf(true, true, false), roster.people.map { it.pro })
        assertNull(roster.people.first().member)
        assertTrue(groupInfoRoster(cedar, read, emptyList(), false, kept).people.none { it.pro || it.member != null })
    }

    @Test fun pendingInvitesJoinTheGridOnlyForManagers() {
        val active = listOf(ownerRow, ben)
        assertEquals(listOf(invite), groupInfoRoster(cedar, read, active, membersLoaded = true, kept = kept, pending = listOf(invite)).pending)
        assertEquals(listOf(invite), groupInfoRoster(cedar, read.copy(role = "admin"), active, membersLoaded = true, kept = kept, pending = listOf(invite)).pending)
        assertTrue(groupInfoRoster(cedar, read.copy(role = "member"), active, membersLoaded = true, kept = kept, pending = listOf(invite)).pending.isEmpty())
        assertTrue("before the roster is read", groupInfoRoster(cedar, read, emptyList(), membersLoaded = false, kept = kept, pending = listOf(invite)).pending.isEmpty())
        assertEquals("the people count leaves invites out", 2, groupInfoRoster(cedar, read, active, membersLoaded = true, kept = kept, pending = listOf(invite)).count)
    }

    @Test fun anotherGroupsLookNeverDrawsHere() {
        val roster = groupInfoRoster(smiths, null, emptyList(), membersLoaded = false, kept = kept)
        assertTrue(roster.people.isEmpty())
        assertNull(roster.count)
        assertEquals("Cedar QA", groupInfoName(cedar, null, null, kept))
        assertEquals("the read name wins", "Cedar", groupInfoName(cedar, "Cedar QA", read.copy(name = "Cedar"), kept))
        assertEquals("then the open space's name", "Cedar QA 2", groupInfoName(cedar, "Cedar QA 2", null, kept))
    }

    @Test fun theOwnerInvitesFromKeptStateAndMembersNever() {
        val before = inCedar()
        assertEquals(Family(cedar, "Cedar QA", "owner", alice.copy(name = ""), 2), before.inviteGroup?.copy(owner = alice.copy(name = "")))
        assertTrue(before.mayInvite(cedar))
        assertNull("a member", inCedar(role = "member").inviteGroup)
        assertFalse(inCedar(role = "member").mayInvite(cedar))
        assertNull("the read Group says member", inCedar(family = read.copy(role = "member"), loaded = true).inviteGroup)
        assertNull("answered without the Group", inCedar(loaded = true).inviteGroup)
        assertNull("no longer listed", inCedar(contexts = listOf(OwnerContext(smiths, "family", "The Smiths", "owner")), contextsRead = true).inviteGroup)
        assertEquals("an admin invites too", cedar, inCedar(role = "admin").inviteGroup?.id)
        assertTrue(inCedar(family = read.copy(role = "admin"), loaded = true).mayInvite(cedar))
    }

    @Test fun theInviteAfterCreateOpensOnceAndTheDelayedRosterKeepsTheSameScreen() {
        val created = KeptSpaces().withFamily(cedar, "Cedar QA", listOf(LookPerson("Alice", self = true)), 1)
        val atCreate = inCedar(spaces = created).inviteGroup
        assertNotNull("before GET /family answers", atCreate)
        val answered = inCedar(family = read.copy(members = 1), loaded = true, members = listOf(ownerRow), spaces = created).inviteGroup
        assertEquals("same Group id: the open Invite screen stays and is not opened again", atCreate?.id, answered?.id)
        assertEquals("same name: the screen keeps its state", atCreate?.name, answered?.name)
    }

    @Test fun thePersonalPagesReadGroupStillInvites() {
        val personal = AppState(account = account, family = read, familyLoaded = true)
        assertNull(personal.inviteGroup)
        assertTrue(personal.mayInvite(cedar))
        assertFalse(personal.mayInvite(smiths))
    }
}

package ai.impo.data

import ai.impo.R
import ai.impo.client.Family
import ai.impo.client.FamilyMember
import ai.impo.client.FamilyPerson
import ai.impo.client.FamilyStatus
import ai.impo.client.GroupPermissions
import ai.impo.client.KeptSpaces
import ai.impo.client.MessageAuthor
import ai.impo.client.OwnerContext
import ai.impo.client.restoredContext
import ai.impo.ui.ModelControls
import ai.impo.ui.groupInfoRoster
import ai.impo.ui.modelControls
import org.junit.Assert.*
import org.junit.Test

class GroupSnapshotTest {
    private val login = Account("alice", "Alice", null, "https://example.invalid", false, "login")
    private val account = login.copy(context = ActiveContext("cedar", "Cedar", "admin"))
    private val personal = OwnerContext("alice", "personal", "Personal")
    private val cedar = OwnerContext("cedar", "family", "Cedar", "admin")
    private val other = OwnerContext("oak", "family", "Oak", "owner")
    private val group = Family("cedar", "Cedar", "admin", FamilyPerson("bob", "Bob"), members = 3, muted = true)
    private val self = FamilyMember("me", "active", "admin", FamilyPerson("alice", "Alice", self = true))
    private val teammate = FamilyMember("them", "active", "member", FamilyPerson("cy", "Cy"))
    private val invite = FamilyMember("pending", "pending")
    private val initial = AppState(account = account, contexts = listOf(personal, cedar, other), contextsRead = true,
        kept = KeptSpaces(contexts = listOf(personal, cedar, other)).withFamily("cedar", "Cedar", count = 3),
        family = group, familyLoaded = true, familyMembers = listOf(self, teammate), familyMembersLoaded = true,
        familyPendingInvites = listOf(invite))

    private fun read(order: Long) = GroupSnapshot(account.contextScope, order)
    private fun detail(role: String) = FamilyStatus(group.copy(role = role), canCreate = false)

    private fun assertRole(state: AppState, role: String) {
        assertEquals(account.contextScope, state.account?.contextScope)
        assertEquals(role, state.activeFamily?.role)
        assertEquals(role, state.family?.role)
        assertEquals(role, restoredContext("cedar", state.contexts)?.role)
        assertEquals(role, state.groupPermissions.role)
        if (state.familyMembersLoaded) assertEquals(role, state.familyMembers.single { it.person?.self == true }.role)
    }

    @Test fun aNewListMakesAnOpenModelPageReadOnlyAndUpdatesGroupInfoInTheSameState() {
        assertEquals(ModelControls(false, R.string.model_only_for_group), initial.modelControls())
        assertNotNull(initial.inviteGroup)
        val listed = cedar.copy(ownerId = "CEDAR", role = "member", name = "New Cedar", boosted = true)
        val next = read(1).contexts(initial, listOf(other, personal, listed))
        assertRole(next, "member")
        assertEquals(ModelControls(true, R.string.group_rules_managers_only), next.modelControls())
        assertEquals(initial.profile, next.profile)
        assertFalse(next.mayEditAgent(account.contextScope))
        assertFalse(next.groupPermissions.managesItem(MessageAuthor("Cy", self = false)))
        assertTrue(next.groupPermissions.managesItem(MessageAuthor("Alice", self = true)))
        assertEquals(listOf(other, personal, listed), next.contexts)
        assertEquals(group.copy(role = "member"), next.family)
        assertEquals(teammate, next.familyMembers.last())
        assertTrue(next.familyPendingInvites.isEmpty())
        assertNull(next.inviteGroup)
        assertFalse(next.mayInvite("cedar"))
        val info = groupInfoRoster("cedar", next.family, next.familyMembers, next.familyMembersLoaded, next.kept, next.familyPendingInvites)
        assertTrue(info.removable.isEmpty())
        assertTrue(info.people.none { it.admin != null || it.transferable })
        assertEquals("member", info.people.single { it.self }.role)
    }

    @Test fun aLateDetailAndRosterCannotBringBackThePreviousManagerControls() {
        val older = read(1)
        val next = read(2).contexts(initial, listOf(cedar.copy(role = "member", boosted = true)))
        val loaded = older.family(next, detail("admin"))
        val roster = older.roster(loaded, "CEDAR", listOf(teammate, self, invite))
        assertRole(roster, "member")
        assertTrue(roster.modelControls().locked)
        assertTrue(roster.familyPendingInvites.isEmpty())
        assertEquals(true, roster.contexts.single().boosted)
        assertEquals(listOf(teammate, self.copy(role = "member")), roster.familyMembers)
        assertSame(roster, older.family(roster, FamilyStatus(null, false)))
    }

    @Test fun anOlderFirstDetailStillSuppliesTheGroupWithoutOverwritingTheNewListRole() {
        val empty = initial.copy(family = null, familyLoaded = false, familyMembers = emptyList(),
            familyMembersLoaded = false, familyPendingInvites = emptyList())
        val listed = read(2).contexts(empty, listOf(cedar.copy(role = "member")))
        assertTrue(listed.modelControls().locked)
        val loaded = read(1).family(listed, detail("admin"))
        assertRole(loaded, "member")
        assertTrue(loaded.familyLoaded)
        assertEquals(group.copy(role = "member"), loaded.family)
        assertNull(loaded.inviteGroup)
    }

    @Test fun aLateListKeepsANewerDetailRoleWithoutDroppingOtherSpacesOrMetadata() {
        val changed = read(2).family(initial, detail("member"))
        val renamed = cedar.copy(name = "Renamed", lastActivityAt = "2026-12-18T13:00:00Z")
        val listed = read(1).contexts(changed, listOf(other, renamed, personal))
        assertRole(listed, "member")
        assertEquals(listOf(other, renamed.copy(role = "member"), personal), listed.contexts)
        assertTrue(listed.modelControls().locked)
        val promoted = read(3).contexts(listed, listOf(personal, cedar, other))
        assertRole(promoted, "admin")
        assertFalse(promoted.modelControls().locked)
        assertTrue(promoted.mayInvite("cedar"))
        assertTrue(promoted.familyPendingInvites.isEmpty())
    }

    @Test fun anUnchangedNewerRoleAlsoSupersedesInFlightAnswers() {
        val newest = read(3).contexts(initial, initial.contexts)
        assertRole(read(2).family(newest, detail("member")), "admin")
        val owner = read(5).family(newest, detail("owner"))
        assertRole(read(4).contexts(owner, listOf(cedar.copy(role = "member"))), "owner")
        assertRole(read(6).family(owner, detail("member")), "member")
    }

    @Test fun aTransferSupersedesEarlierReadsAndAppearanceChangesDoNotSetRoles() {
        val owner = read(1).family(initial, detail("owner"))
        val transferred = read(4).transferred(owner, group.copy(role = "member"))
        assertRole(transferred, "member")
        val listed = read(2).contexts(transferred, listOf(cedar.copy(role = "owner"), personal))
        val refreshed = read(3).family(listed, detail("owner"))
        val renamed = refreshed.withGroupAppearance(group.copy(name = "New name", role = "owner"))
        assertRole(renamed, "member")
        assertEquals("New name", renamed.family?.name)
        assertEquals("New name", restoredContext("cedar", renamed.contexts)?.name)
        assertTrue(renamed.familyPendingInvites.isEmpty())
        assertTrue(renamed.modelControls().locked)
    }

    @Test fun anUnspecifiedRoleDoesNotOverrideDetailsAndSavingHasItsOwnLock() {
        val saving = initial.copy(busy = setOf("profile"), profile = initial.profile.copy(mode = "Power"))
        assertEquals(ModelControls(true, R.string.model_only_for_group), saving.modelControls())
        val member = read(1).family(saving, detail("member"))
        val listed = read(2).contexts(member, listOf(cedar.copy(role = null), other))
        assertEquals("member", listed.groupPermissions.role)
        assertEquals(ModelControls(true, R.string.group_rules_managers_only), listed.copy(busy = emptySet()).modelControls())
        val admin = read(3).family(listed, detail("admin"))
        assertEquals(ModelControls(true, R.string.model_only_for_group), admin.modelControls())
        assertFalse(admin.copy(busy = emptySet()).modelControls().locked)
        assertEquals("Power", admin.profile.mode)
    }

    @Test fun anAnswerIsBoundToItsOriginalLoginHostAndSpace() {
        val old = read(5)
        for (different in listOf(account.copy(id = "someone"), account.copy(sessionId = "next"),
            account.copy(baseUrl = "https://other.invalid"), account.copy(context = ActiveContext("oak", "Oak", "owner")), login, null)) {
            val changed = initial.copy(account = different)
            assertSame(changed, old.contexts(changed, listOf(cedar.copy(role = "member"))))
            assertSame(changed, old.family(changed, detail("member")))
            assertSame(changed, old.roster(changed, "cedar", emptyList()))
            assertSame(changed, old.transferred(changed, group.copy(role = "member")))
        }
        assertSame(initial, old.family(initial, FamilyStatus(group.copy(id = "oak", role = "member"), false)))
        assertSame(initial, old.roster(initial, "oak", emptyList()))
        val elsewhere = initial.copy(family = group.copy(id = "oak", role = "owner"))
        val next = old.contexts(elsewhere, listOf(other, cedar.copy(role = "member")))
        assertSame(elsewhere.family, next.family)
        assertSame(elsewhere.familyMembers, next.familyMembers)
        assertTrue(next.modelControls().locked)
    }

    @Test fun personalAndMissingGroupsStillUseTheExistingSwitchRules() {
        val personalState = initial.copy(account = login)
        val next = GroupSnapshot(login.contextScope, 1).contexts(personalState, listOf(personal, cedar.copy(role = "member")))
        assertEquals(GroupPermissions.Personal, next.groupPermissions)
        assertSame(group, next.family)
        assertEquals(ModelControls(false, R.string.model_only_for_personal), next.modelControls())
        val missing = read(1).contexts(initial, listOf(personal, other))
        assertTrue(missing.contextsRead)
        assertNull(restoredContext(missing.activeFamily?.ownerId, missing.contexts))
        assertNull(missing.inviteGroup)
        assertSame(group, missing.family)
        val unavailable = read(2).family(missing, FamilyStatus(null, false))
        assertNull(unavailable.family)
        assertFalse(unavailable.familyMembersLoaded)
        assertTrue(unavailable.familyMembers.isEmpty())
        assertTrue(unavailable.familyPendingInvites.isEmpty())
    }
}

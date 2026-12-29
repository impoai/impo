package ai.impo.data

import ai.impo.client.Gadget
import ai.impo.client.GadgetMember
import ai.impo.client.GadgetShare
import ai.impo.client.GadgetShareOwner
import org.junit.Assert.assertEquals
import org.junit.Test

/** Shared gadgets (contracts/gadget-sharing.md) in the app's state. */
class GadgetSharingTest {
    @get:org.junit.Rule val translations: org.junit.rules.TestRule = ai.impo.TestAppCatalog()
    @Test fun hiddenRetainedSharingListsFollowGadgetInvalidationWithoutEagerReads() {
        val leases = mapOf(GADGET_INVITES_RESOURCE to 0, "gadgetMembers:p1" to 0, "gadgetMembers:active" to 1, "today" to 0)
        assertEquals(setOf(GADGET_INVITES_RESOURCE, "gadgetMembers:p1"), staleGadgetSharingResources(setOf("gadgets"), leases))
        assertEquals(emptySet<String>(), staleGadgetSharingResources(emptySet(), leases))
        assertEquals(emptySet<String>(), staleGadgetSharingResources(setOf("today"), leases))
        assertEquals(emptySet<String>(), staleGadgetSharingResources(setOf("gadgets"), emptyMap()))
    }
    @Test fun aGadgetsNoticeRereadsOnlyTheInvitesAndMembersOnScreen() {
        val leases = mapOf("gadgets" to 2, GADGET_INVITES_RESOURCE to 1, gadgetMembersResource("p1") to 1, gadgetMembersResource("p2") to 0, "tasks" to 1)
        assertEquals(listOf(GADGET_INVITES_RESOURCE, "gadgetMembers:p1"), gadgetSharingResources(leases))
        assertEquals(emptyList<String>(), gadgetSharingResources(mapOf(GADGET_INVITES_RESOURCE to 0)))
    }

    @Test fun aRenameKeepsTheShareTheListGave() {
        val share = GadgetShare("owner", members = 2)
        val shown = Gadget("p", "desk", "Desk", share = share)
        val renamed = Gadget("p", "desk", "Study desk")
        assertEquals(shown.copy(name = "Study desk"), renamedGadget(shown, renamed))
        val member = GadgetShare("member", owner = GadgetShareOwner("Ana"), membershipId = "m")
        assertEquals(member, renamedGadget(shown, renamed.copy(share = member)).share)
    }

    @Test fun aNewMemberJoinsTheListInServerOrder() {
        val active = GadgetMember("a", "active", "Ana", "a•••@x.com")
        val pending = GadgetMember("p", "pending", null, "b•••@x.com")
        val invite = GadgetMember("n", "pending", null, "c•••@x.com")
        assertEquals(listOf("a", "n", "p"), withMember(listOf(active, pending), invite).map { it.id })
        assertEquals(listOf("n"), withMember(emptyList(), invite).map { it.id })
        // An answer for a row already shown replaces it.
        assertEquals(listOf("a", "p"), withMember(listOf(active, pending), pending.copy(contact = "b2")).map { it.id })
        assertEquals(listOf("p", "a"), withMember(listOf(active, pending), pending.copy(status = "active")).map { it.id })
    }
}

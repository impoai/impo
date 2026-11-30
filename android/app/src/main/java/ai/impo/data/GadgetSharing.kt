package ai.impo.data

import ai.impo.client.Gadget
import ai.impo.client.GadgetMember

// Shared gadgets (contracts/gadget-sharing.md). The server announces invites, accepts, declines, removals
// and leaves as `gadgets` notices, so the screens that show invites or members hold these leases and a
// `gadgets` notice reads them again with the list.

internal const val GADGET_INVITES_RESOURCE = "gadgetInvites"
internal const val GADGET_MEMBERS_RESOURCE = "gadgetMembers:"
internal fun gadgetMembersResource(pairingId: String) = GADGET_MEMBERS_RESOURCE + pairingId

/** The invite and member lists on screen, which a `gadgets` notice reads again. */
internal fun gadgetSharingResources(leases: Map<String, Int>): List<String> =
    leases.filter { (resource, count) -> count > 0 && (resource == GADGET_INVITES_RESOURCE || resource.startsWith(GADGET_MEMBERS_RESOURCE)) }.keys.sorted()

/** A retained but hidden Gadgets page must refresh these related lists once on return. */
internal fun staleGadgetSharingResources(stale: Set<String>, leases: Map<String, Int>): Set<String> =
    if ("gadgets" !in stale) emptySet() else leases.filter { (resource, count) ->
        count == 0 && (resource == GADGET_INVITES_RESOURCE || resource.startsWith(GADGET_MEMBERS_RESOURCE))
    }.keys

/** A rename answers with the gateway's gadget, which has no `share`: it keeps the one the list gave it. */
internal fun renamedGadget(shown: Gadget, updated: Gadget): Gadget = if (updated.share == null) updated.copy(share = shown.share) else updated

/** The owner's list with [member] added or replaced: active first, then pending, newest first within each, as the server orders it. */
internal fun withMember(members: List<GadgetMember>, member: GadgetMember): List<GadgetMember> {
    val others = members.filterNot { it.id == member.id }
    return if (member.isPending) others.filterNot { it.isPending } + member + others.filter { it.isPending }
    else listOf(member) + others
}

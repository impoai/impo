package ai.impo.client

/**
 * The Group the reader may invite people to from its one Invite screen (contracts/family-everyday.md, The Invite and
 * Join screens), as iOS `groupForInvite` and `canInvite`. Once `GET /family` answered for the open Group, the read Group
 * decides. Before that the open space decides from what this device kept: its role, its name and its kept people
 * count, so the form and the kept code work while the roster refreshes. Only a Group manager (the owner or an admin)
 * invites. A member role, a Group that `GET /contexts` no longer lists, an answer without the Group, a closed Family
 * gate or an unknown name or count gives null.
 *
 * [activeOwnerId], [activeName] and [activeRole] are the open space (null in Personal); [family] and [familyLoaded] the
 * last `GET /family` answer; [kept] this account's kept spaces; [self] the reader, who stands in for the Group's owner
 * until the Group is read.
 */
fun inviteGroup(
    activeOwnerId: String?, activeName: String?, activeRole: String?,
    family: Family?, familyLoaded: Boolean,
    kept: KeptSpaces, contexts: List<OwnerContext>, contextsRead: Boolean,
    visible: Boolean, self: FamilyPerson,
): Family? {
    val owner = activeOwnerId ?: return null
    if (!visible) return null
    val context = contexts.firstOrNull { it.ownerId.equals(owner, ignoreCase = true) }
    if (contextsRead && context == null) return null
    val listedRole = context?.role
    if (listedRole != null && !isManagerRole(listedRole)) return null
    val read = family?.takeIf { it.id.equals(owner, ignoreCase = true) }
    if (read != null) return read.takeIf { it.isManager }
    if (familyLoaded) return null
    val role = activeRole ?: listedRole
    if (!isManagerRole(role)) return null
    val look = kept.family(owner)
    val name = activeName?.trim()?.takeIf { it.isNotEmpty() } ?: look?.name?.trim()?.takeIf { it.isNotEmpty() } ?: return null
    val count = look?.count ?: look?.takeIf { it.peopleKnown && it.people.isNotEmpty() }?.people?.size ?: return null
    return Family(owner, name, role.orEmpty(), self, count)
}

/**
 * Whether the Invite screen of the Group [groupId] may stay open and act: the Personal page's read Group the reader
 * manages, or the open Group as [inviteGroup] gives it. [family] is the last read Group; [open] is [inviteGroup]'s answer.
 */
fun mayInvite(groupId: String, family: Family?, open: Family?): Boolean {
    val read = family?.takeIf { it.id.equals(groupId, ignoreCase = true) }
    if (read != null) return read.isManager
    return open?.id.equals(groupId, ignoreCase = true)
}

fun admittedContexts(contexts: List<OwnerContext>, group: Family): List<OwnerContext> {
    if (contexts.isEmpty()) return contexts
    val index = contexts.indexOfFirst { it.ownerId.equals(group.id, ignoreCase = true) }
    if (index < 0) return contexts + OwnerContext(group.id, "family", group.name, group.role, boosted = group.boosted)
    val known = contexts[index].copy(kind = "family", name = group.name, role = group.role, boosted = group.boosted)
    return if (known == contexts[index]) contexts else contexts.toMutableList().also { it[index] = known }
}

fun KeptSpaces.withAdmitted(group: Family): KeptSpaces = if (contexts.isEmpty()) this else withContexts(admittedContexts(contexts, group))

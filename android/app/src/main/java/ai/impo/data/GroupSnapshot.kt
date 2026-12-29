package ai.impo.data

import ai.impo.client.Family
import ai.impo.client.FamilyMember
import ai.impo.client.FamilyStatus
import ai.impo.client.OwnerContext
import ai.impo.client.contextsWithRole
import ai.impo.client.isManagerRole
import ai.impo.client.restoredContext

internal class GroupSnapshot(private val scope: String, private val order: Long) {
    fun contexts(shown: AppState, listed: List<OwnerContext>): AppState {
        if (shown.account?.contextScope != scope) return shown
        val next = shown.copy(contexts = listed, contextsRead = true)
        val owner = shown.activeFamily?.ownerId ?: return next
        val context = restoredContext(owner, listed) ?: return next
        val role = context.role?.takeIf { it.isNotBlank() } ?: return next
        return next.withRole(shown, role)
    }

    fun family(shown: AppState, status: FamilyStatus): AppState {
        if (shown.account?.contextScope != scope) return shown
        val group = status.family
        val active = shown.activeFamily
        if (active != null && group != null && !group.id.equals(active.ownerId, ignoreCase = true)) return shown
        val stale = active != null && order < shown.groupRoleRead
        if (stale && group == null) return shown
        val same = group != null && group.id.equals(shown.family?.id, ignoreCase = true)
        val next = shown.copy(family = group, familyLoaded = true, canCreateFamily = status.canCreate,
            familyMembers = if (same) shown.familyMembers else emptyList(),
            familyPendingInvites = if (same) shown.familyPendingInvites else emptyList(),
            familyMembersLoaded = same && shown.familyMembersLoaded,
            contexts = if (group == null || stale) shown.contexts else contextsWithRole(shown.contexts, group))
        return if (active == null || group == null) next else next.withRole(shown, group.role)
    }

    fun roster(shown: AppState, owner: String, roster: List<FamilyMember>): AppState {
        if (shown.account?.contextScope != scope) return shown
        val group = shown.family?.takeIf { it.id.equals(owner, ignoreCase = true) } ?: return shown
        val active = shown.activeFamily
        if (active != null && !active.ownerId.equals(owner, ignoreCase = true)) return shown
        val (pending, members) = roster.partition { it.isPending }
        return shown.copy(familyMembers = if (active == null) members else members.withSelfRole(group.role),
            familyMembersLoaded = true, familyPendingInvites = if (group.isManager) pending else emptyList())
    }

    fun transferred(shown: AppState, group: Family): AppState {
        if (shown.account?.contextScope != scope) return shown
        val active = shown.activeFamily
        if (active != null && !active.ownerId.equals(group.id, ignoreCase = true)) return shown
        val current = shown.family?.id.equals(group.id, ignoreCase = true)
        val next = shown.copy(family = if (current) group else shown.family,
            familyPendingInvites = if (current) emptyList() else shown.familyPendingInvites,
            contexts = contextsWithRole(shown.contexts, group))
        return if (active == null) next else next.withRole(shown, group.role)
    }

    private fun AppState.withRole(previous: AppState, received: String): AppState {
        val login = account ?: return this
        val active = login.context ?: return this
        val role = (if (order < previous.groupRoleRead) previous.groupPermissions.role else received) ?: return previous
        val matches = family?.id.equals(active.ownerId, ignoreCase = true)
        return copy(groupRoleRead = maxOf(previous.groupRoleRead, order),
            account = login.copy(context = active.copy(role = role)),
            contexts = contexts.withGroupRole(active.ownerId, role),
            family = if (matches) family?.copy(role = role) else family,
            familyMembers = if (matches) familyMembers.withSelfRole(role) else familyMembers,
            familyPendingInvites = if (matches && !isManagerRole(role)) emptyList() else familyPendingInvites)
    }
}

internal fun AppState.withGroupAppearance(changed: Family): AppState {
    val current = family?.takeIf { it.id.equals(changed.id, ignoreCase = true) }
    val group = when {
        current == null -> family
        activeFamily?.ownerId.equals(changed.id, ignoreCase = true) -> changed.copy(role = current.role)
        else -> changed
    }
    return copy(family = group, contexts = contexts.map {
        if (it.isFamily && it.ownerId.equals(changed.id, ignoreCase = true)) it.copy(name = changed.name, picture = changed.picture) else it
    })
}

internal fun List<OwnerContext>.withGroupRole(owner: String, role: String): List<OwnerContext> {
    val index = indexOfFirst { it.isFamily && it.ownerId.equals(owner, ignoreCase = true) }
    if (index < 0 || get(index).role == role) return this
    return toMutableList().also { it[index] = it[index].copy(role = role) }
}

private fun List<FamilyMember>.withSelfRole(role: String): List<FamilyMember> {
    val index = indexOfFirst { !it.isPending && it.person?.self == true }
    if (index < 0 || get(index).role == role) return this
    return toMutableList().also { it[index] = it[index].copy(role = role) }
}

package ai.impo.data

import ai.impo.client.Family
import ai.impo.client.FamilyPerson
import ai.impo.client.inviteGroup
import ai.impo.client.mayInvite

internal val AppState.inviteGroup: Family? get() = inviteGroup(activeFamily?.ownerId, activeFamily?.name, activeFamily?.role, family, familyLoaded,
    kept, contexts.ifEmpty { kept.contexts }, contextsRead, familyVisible, FamilyPerson(account?.id.orEmpty(), profile.displayName, self = true))

internal fun AppState.mayInvite(groupId: String): Boolean = mayInvite(groupId, family, inviteGroup)

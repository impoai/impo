package ai.impo.ui

import ai.impo.R
import ai.impo.appString
import ai.impo.client.groupWaitsForMembers
import ai.impo.data.AppState
import ai.impo.data.AppViewModel
import ai.impo.data.inviteGroup
import androidx.compose.material3.TextButton
import androidx.compose.foundation.layout.*
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp

internal fun AppState.groupWaits(ownerId: String?): Boolean {
    ownerId ?: return false
    val count = kept.family(ownerId)?.count
    val group = family?.takeIf { it.id.equals(ownerId, ignoreCase = true) }
    if (group != null || ownerId.equals(activeFamily?.ownerId, ignoreCase = true)) {
        val members = familyMembers.takeIf { group != null && familyMembersLoaded }
        return groupWaitsForMembers(group?.isFamilyOwner ?: (activeFamily?.isFamilyOwner == true), members, group?.members ?: count)
    }
    val context = contexts.ifEmpty { kept.contexts }.firstOrNull { it.ownerId.equals(ownerId, ignoreCase = true) }
    return groupWaitsForMembers(context?.isFamilyOwner == true, null, count)
}

internal val AppState.groupWaiting: Boolean get() = groupWaits(activeFamily?.ownerId)

internal fun AppState.groupAllowsSend(task: Boolean, ownerId: String? = activeFamily?.ownerId): Boolean =
    !task || groupWorkAccess(ownerId).allowsWork

internal data class GroupWorkAccess(val personal: Boolean, val allowsWork: Boolean) {
    fun allowsMoment(kind: String?): Boolean = when (kind) {
        "chat_draft", "task_draft" -> allowsWork
        "open_game" -> personal
        else -> true
    }

    fun allowsSchedule(existing: Boolean, enabled: Boolean): Boolean = allowsWork || (existing && !enabled)
    fun allowsSharing(enabled: Boolean): Boolean = allowsWork || !enabled
    fun allowsFileDraft(toAgent: Boolean): Boolean = toAgent || allowsWork
}

internal fun AppState.groupWorkAccess(ownerId: String?): GroupWorkAccess = GroupWorkAccess(ownerId == null, !groupWaits(ownerId))
internal val AppState.groupWorkAccess: GroupWorkAccess get() = groupWorkAccess(activeFamily?.ownerId)

@Composable internal fun GroupWorkNotice(modifier: Modifier = Modifier) {
    Text(GroupWaitingText.reason, modifier.testTag("group.workNotice"), color = Muted, style = MaterialTheme.typography.bodyMedium)
}

internal object GroupWaitingText {
    val reason: String get() = appString(R.string.nav_shell_invite_to_start_chatting)
}

@Composable internal fun GroupWaitingPanel(vm: AppViewModel, state: AppState, tag: String) {
    var inviting by remember(state.account?.contextScope) { mutableStateOf(false) }
    val group = state.inviteGroup
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp).testTag(tag), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(stringResource(R.string.nav_shell_invite_to_start_chatting), style = MaterialTheme.typography.bodyMedium, color = Muted,
            modifier = Modifier.testTag("$tag.reason"))
        SoloGroupInviteAction(vm, state, tag) { inviting = true }
    }
    if (inviting && LocalTabVisible.current) group?.let { FamilyInviteSheet(vm, state, it) { inviting = false } }
}

@Composable internal fun SoloGroupInviteAction(vm: AppViewModel, state: AppState, tag: String, invite: () -> Unit) {
    if (state.inviteGroup != null) SecondaryCapsule(stringResource(R.string.group_location_invite_people), invite, Modifier.testTag("$tag.share"))
    else state.errors["family"]?.let { TextButton(vm::refreshFamily, Modifier.testTag("$tag.retry")) { Text(stringResource(R.string.common_try_again), color = Forest) } }
}

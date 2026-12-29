package ai.impo.ui

import ai.impo.title
import ai.impo.detail
import ai.impo.text
import ai.impo.label
import androidx.compose.ui.res.stringResource
import ai.impo.appString
import ai.impo.R
import ai.impo.FamilyText
import ai.impo.client.ConversationAccess
import ai.impo.client.Gadget
import ai.impo.client.GadgetMember
import ai.impo.client.OwnerContext
import ai.impo.InviteContactPlaceholder
import ai.impo.removeMemberConfirmation
import ai.impo.shareGadgetHelp
import ai.impo.shareGadgetTitle
import ai.impo.data.AppState
import ai.impo.data.AppViewModel
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

// Shared gadgets (contracts/gadget-sharing.md). The copy is the same on iOS, Android and Web.

/** A member's composer has no attachments in the shared conversation: the server refuses a member's files. */
internal fun composerAllowsAttachments(access: ConversationAccess?, gadget: Gadget?): Boolean =
    access?.isMember != true && gadget?.isMember != true
/** The row action for a member or a pending invite in the owner's Sharing section. */
internal fun memberRemoveAction(member: GadgetMember) = if (member.isPending) appString(R.string.gadget_sharing_cancel_invite) else appString(R.string.common_remove)

/** Invites at the top of Gadgets: "Ana shared Desk with you", then Accept and Decline. */
@Composable internal fun GadgetInvitesSection(vm: AppViewModel, state: AppState) {
    val answering = "gadgetInvite" in state.busy
    Column(Modifier.fillMaxWidth().testTag("gadgets.invites"), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Eyebrow(stringResource(R.string.gadget_sharing_invites))
        ErrorNotice(state.errors["gadgetInvite"])
        state.gadgetInvites.forEach { invite ->
            PaperCard(Modifier.testTag("gadgets.invite.${invite.id}")) {
                Text(invite.text, style = MaterialTheme.typography.bodyLarge, color = Ink)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    PrimaryCapsule(stringResource(R.string.common_accept), { vm.answerGadgetInvite(invite, accept = true) }, Modifier.weight(1f).testTag("gadgets.invite.accept.${invite.id}"), enabled = !answering)
                    SecondaryCapsule(stringResource(R.string.common_decline), { vm.answerGadgetInvite(invite, accept = false) }, Modifier.weight(1f).testTag("gadgets.invite.decline.${invite.id}"), enabled = !answering)
                }
            }
        }
    }
}

/** The owner's Sharing section on a gadget's Device page: who uses it, pending invites, and Share…. */
@Composable internal fun GadgetSharingSection(vm: AppViewModel, state: AppState, gadget: Gadget, share: () -> Unit) {
    val members = state.gadgetMembers[gadget.pairingId].orEmpty()
    val removingBusy = "gadgetMemberRemove" in state.busy
    var removing by remember(gadget.pairingId) { mutableStateOf<GadgetMember?>(null) }
    Column(Modifier.fillMaxWidth().testTag("gadget.sharing"), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Eyebrow(stringResource(R.string.gadget_sharing_sharing))
        state.errors["gadgetMembers"]?.let { ErrorNotice(it) { vm.refreshGadgetMembers(gadget.pairingId) } }
        ErrorNotice(state.errors["gadgetMemberRemove"])
        if (members.isNotEmpty()) Column {
            members.forEach { member ->
                Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("gadget.member.${member.id}"),
                    horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(member.label, style = MaterialTheme.typography.bodyLarge, color = if (member.isPending) Muted else Ink,
                        maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                    TextButton(onClick = { vm.dismissError("gadgetMemberRemove"); removing = member }, enabled = !removingBusy,
                        modifier = Modifier.heightIn(min = 44.dp).testTag("gadget.member.remove.${member.id}")) {
                        Text(memberRemoveAction(member), color = LocalImpoColors.current.destructive, style = MaterialTheme.typography.labelLarge)
                    }
                }
                HorizontalDivider(color = Border)
            }
        }
        SecondaryCapsule(stringResource(R.string.gadget_sharing_share), share, Modifier.testTag("gadget.share"), icon = ImpoIcons.Users)
    }
    removing?.takeIf { LocalTabVisible.current }?.let { member ->
        val (title, detail) = removeMemberConfirmation(member, gadget.name)
        AlertDialog(onDismissRequest = { removing = null }, title = { Text(title) }, text = { Text(detail) },
            confirmButton = { TextButton(onClick = { removing = null; vm.removeGadgetMember(gadget, member) }, modifier = Modifier.testTag("gadget.member.remove.confirm")) {
                Text(memberRemoveAction(member), color = LocalImpoColors.current.destructive)
            } },
            dismissButton = { TextButton(onClick = { removing = null }) { Text(stringResource(R.string.common_cancel), color = Ink) } })
    }
}

/** Share {gadget}: one field for an email or a phone number with its country code. */
@Composable internal fun ShareGadgetDialog(vm: AppViewModel, state: AppState, gadget: Gadget, close: () -> Unit, sent: () -> Unit) {
    var contact by rememberSaveable(gadget.pairingId) { mutableStateOf("") }
    val busy = "gadgetShare" in state.busy
    val error = state.errors["gadgetShare"]
    val owner = state.account?.contextScope
    fun send() {
        if (contact.isBlank() || busy) return
        vm.inviteGadgetMember(gadget, contact) { if (vm.state.value.account?.contextScope == owner) { contact = ""; sent() } }
    }
    if (!LocalTabVisible.current) return
    AlertDialog(onDismissRequest = { if (!busy) close() }, title = { Text(shareGadgetTitle(gadget.name)) }, containerColor = LocalImpoColors.current.card,
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                OutlinedTextField(contact, { contact = it; vm.dismissError("gadgetShare") }, Modifier.fillMaxWidth().testTag("gadget.share.contact"),
                    enabled = !busy, singleLine = true, isError = error != null, placeholder = { Text(InviteContactPlaceholder, color = Muted) },
                    keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.None, autoCorrectEnabled = false, keyboardType = KeyboardType.Email, imeAction = ImeAction.Send),
                    keyboardActions = KeyboardActions(onSend = { send() }))
                Text(shareGadgetHelp(gadget.name), style = MaterialTheme.typography.bodyMedium, color = Muted)
                if (error != null) Text(error, style = MaterialTheme.typography.bodyMedium, color = LocalImpoColors.current.destructive,
                    modifier = Modifier.testTag("gadget.share.error"))
            }
        },
        confirmButton = { TextButton(onClick = ::send, enabled = contact.isNotBlank() && !busy, modifier = Modifier.testTag("gadget.share.send")) { Text(stringResource(R.string.gadget_sharing_send_invite)) } },
        dismissButton = { TextButton(onClick = close, enabled = !busy) { Text(stringResource(R.string.common_cancel), color = Ink) } })
}

@Composable internal fun MoveGadgetConfirmation(gadgetName: String, groups: List<OwnerContext>, close: () -> Unit, confirm: (OwnerContext) -> Unit) {
    AlertDialog(onDismissRequest = close,
        title = { Text(stringResource(R.string.parity_move_gadget_title, gadgetName)) },
        text = {
            Column(Modifier.heightIn(max = 360.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                GroupRulesList(FamilyText.moveRules)
                groups.forEach { group ->
                    FormButton(group.title, { confirm(group) }, Modifier.testTag("gadget.moveToFamily.${group.ownerId}"))
                }
            }
        },
        confirmButton = { TextButton(close) { Text(stringResource(R.string.common_cancel)) } })
}

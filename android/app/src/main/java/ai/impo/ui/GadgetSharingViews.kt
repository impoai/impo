package ai.impo.ui

import ai.impo.client.ConversationAccess
import ai.impo.client.Gadget
import ai.impo.client.GadgetMember
import ai.impo.client.InviteContactPlaceholder
import ai.impo.client.InviteSentNotice
import ai.impo.client.removeMemberConfirmation
import ai.impo.client.shareGadgetHelp
import ai.impo.client.shareGadgetTitle
import ai.impo.data.AppState
import ai.impo.data.AppViewModel
import androidx.compose.foundation.layout.*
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
internal fun memberRemoveAction(member: GadgetMember) = if (member.isPending) "Cancel invite" else "Remove"

/** Invites at the top of Gadgets: "Ana shared Desk with you", then Accept and Decline. */
@Composable internal fun GadgetInvitesSection(vm: AppViewModel, state: AppState) {
    val answering = "gadgetInvite" in state.busy
    Column(Modifier.fillMaxWidth().testTag("gadgets.invites"), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Eyebrow("Invites")
        ErrorNotice(state.errors["gadgetInvite"])
        state.gadgetInvites.forEach { invite ->
            PaperCard(Modifier.testTag("gadgets.invite.${invite.id}")) {
                Text(invite.text, style = MaterialTheme.typography.bodyLarge, color = Ink)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    PrimaryCapsule("Accept", { vm.answerGadgetInvite(invite, accept = true) }, Modifier.weight(1f).testTag("gadgets.invite.accept.${invite.id}"), enabled = !answering)
                    SecondaryCapsule("Decline", { vm.answerGadgetInvite(invite, accept = false) }, Modifier.weight(1f).testTag("gadgets.invite.decline.${invite.id}"), enabled = !answering)
                }
            }
        }
    }
}

/** The owner's Sharing section on a gadget's Device page: who uses it, pending invites, and Share…. */
@Composable internal fun GadgetSharingSection(vm: AppViewModel, state: AppState, gadget: Gadget) {
    val members = state.gadgetMembers[gadget.pairingId].orEmpty()
    val removingBusy = "gadgetMemberRemove" in state.busy
    var sharing by rememberSaveable(gadget.pairingId) { mutableStateOf(false) }
    var sent by rememberSaveable(gadget.pairingId) { mutableStateOf(false) }
    var removing by remember(gadget.pairingId) { mutableStateOf<GadgetMember?>(null) }
    Column(Modifier.fillMaxWidth().testTag("gadget.sharing"), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Eyebrow("Sharing")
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
        SecondaryCapsule("Share…", { vm.dismissError("gadgetShare"); sent = false; sharing = true }, Modifier.testTag("gadget.share"))
        if (sent) Text(InviteSentNotice, style = MaterialTheme.typography.bodyMedium, color = Muted, modifier = Modifier.testTag("gadget.share.sent"))
    }
    if (sharing) ShareGadgetDialog(vm, state, gadget, close = { sharing = false }, sent = { sharing = false; sent = true })
    removing?.takeIf { LocalTabVisible.current }?.let { member ->
        val (title, detail) = removeMemberConfirmation(member, gadget.name)
        AlertDialog(onDismissRequest = { removing = null }, title = { Text(title) }, text = { Text(detail) },
            confirmButton = { TextButton(onClick = { removing = null; vm.removeGadgetMember(gadget, member) }, modifier = Modifier.testTag("gadget.member.remove.confirm")) {
                Text(memberRemoveAction(member), color = LocalImpoColors.current.destructive)
            } },
            dismissButton = { TextButton(onClick = { removing = null }) { Text("Cancel", color = Ink) } })
    }
}

/** Share {gadget}: one field for an email or a phone number with its country code. */
@Composable private fun ShareGadgetDialog(vm: AppViewModel, state: AppState, gadget: Gadget, close: () -> Unit, sent: () -> Unit) {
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
        confirmButton = { TextButton(onClick = ::send, enabled = contact.isNotBlank() && !busy, modifier = Modifier.testTag("gadget.share.send")) { Text("Send invite") } },
        dismissButton = { TextButton(onClick = close, enabled = !busy) { Text("Cancel", color = Ink) } })
}

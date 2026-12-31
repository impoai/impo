package ai.impo.ui

import ai.impo.interfaceLocale
import ai.impo.FamilyText
import ai.impo.displayName
import ai.impo.title
import ai.impo.detail
import ai.impo.text
import ai.impo.summary
import androidx.compose.ui.res.stringResource
import ai.impo.R
import ai.impo.appString
import ai.impo.client.*
import ai.impo.data.AppState
import ai.impo.data.AppViewModel
import ai.impo.data.FAMILY_ROLE_AREA
import ai.impo.data.StrandedFamily
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.CollectionInfo
import androidx.compose.ui.semantics.CollectionItemInfo
import androidx.compose.ui.semantics.collectionInfo
import androidx.compose.ui.semantics.collectionItemInfo
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import java.time.ZoneId
import java.time.format.DateTimeFormatter

// Family (contracts/family.md, family-everyday.md): the Family page, the code card and the notes on pages whose
// content follows the open space. The page has no switch of its own; the switch is in Main Chat's top bar.
// Nothing here shows unless the server allows Family for the account (AppState.familyVisible).

/** The Family mark next to the Family's name: the people icon. */
@Composable internal fun FamilyMark(size: Dp = 16.dp) {
    Icon(ImpoIcons.Users, null, Modifier.size(size).clearAndSetSemantics { }, tint = LocalImpoColors.current.icon)
}

/** A page whose content follows the open space says, in a Family, who shares it. It shows nothing in Personal. */
@Composable internal fun OwnerSettingsNote(state: AppState, modifier: Modifier = Modifier) {
    if (state.groupPermissions.editsAgent) return
    FamilySpaceNote(state, modifier) { _ ->
        state.groupOwnerName?.let { appString(R.string.group_set_by_owner_named, it) } ?: appString(R.string.group_set_by_owner)
    }
}

@Composable internal fun FamilySpaceNote(state: AppState, modifier: Modifier = Modifier, text: (String) -> String) {
    val name = state.spaceName ?: return
    val colors = LocalImpoColors.current
    Row(modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(colors.sage).semantics(mergeDescendants = true) { }
        .testTag("family.space-note").padding(12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Box(Modifier.padding(top = 2.dp)) { FamilyMark(16.dp) }
        Text(text(name), style = MaterialTheme.typography.bodyMedium, color = colors.ink)
    }
}

internal fun familyDate(value: String?): String? = familyInstant(value)?.atZone(ZoneId.systemDefault())?.format(DateTimeFormatter.ofLocalizedDate(java.time.format.FormatStyle.MEDIUM).withLocale(interfaceLocale()))

@Composable fun FamilyScreen(vm: AppViewModel, state: AppState, back: () -> Unit, create: Boolean = false, invitesOnly: Boolean = false,
    highlightedInvite: String? = null, startWith: FamilyPerson? = null) {
    val requestScope = state.account?.contextScope
    LaunchedEffect(requestScope) { vm.refreshFamily(); vm.refreshFamilyInvites() }
    var draft by rememberSaveable(requestScope, stateSaver = GroupCreateSaver) {
        val me = state.profile.displayName.trim().ifEmpty { state.account?.name.orEmpty().trim() }
        val person = startWith?.takeIf { create && state.activeFamily != null }
        mutableStateOf(if (person == null) GroupCreateDraft() else GroupCreateDraft.withPerson(person,
            if (me.isEmpty()) person.displayName else appString(R.string.group_pair_name, me, person.displayName)))
    }
    val family = state.family
    val keptGroup = state.kept.contexts.firstOrNull { it.isFamily }
    val creation by vm.circleCreation.collectAsStateWithLifecycle()
    val made = creation?.takeIf { it.requestId == draft.requestId }
    val showsCreate = !invitesOnly && (create || made != null || draft.created != null || (state.familyVisible && state.familyLoaded && family == null))
    val busy = state.busy.any { it in GroupCreateBusy }
    LaunchedEffect(made) {
        made ?: return@LaunchedEffect
        draft = draft.copy(created = made.group, invited = made.invited.firstOrNull())
        if (made.ready) {
            GroupCreateBusy.forEach(vm::dismissError)
            vm.openNewCircle(made)
        }
    }
    fun previous() {
        if (showsCreate && busy) return
        if (showsCreate) GroupCreateBusy.forEach(vm::dismissError)
        back()
    }
    BackHandler(showsCreate && busy) { }
    val title = when {
        invitesOnly -> R.string.parity_invitations
        !showsCreate -> R.string.common_group
        else -> R.string.circle_create
    }
    Column(Modifier.fillMaxSize()) {
        PageHeader(stringResource(title), back = ::previous)
        if (showsCreate) CircleCreatePage(vm, state, draft, busy, Modifier.weight(1f)) { change -> draft = change(draft) }
        else Column(Modifier.weight(1f).imePadding().verticalScroll(rememberScrollState()).testTag("family.list")
            .padding(start = 22.dp, end = 22.dp, top = 4.dp, bottom = 28.dp), verticalArrangement = Arrangement.spacedBy(18.dp)) {
            when {
                // Leaving or a removal can take the gate away (contracts/family.md, Feature gate).
                !state.familyVisible -> {
                    Text(FamilyText.unavailablePage, style = MaterialTheme.typography.bodyLarge, color = Muted, modifier = Modifier.testTag("family.unavailable"))
                    StrandedFamilies(vm, state)
                }
                invitesOnly -> {
                    state.familyOffer?.let { offer -> SwitchOffer(vm, offer) }
                    if (state.familyInvites.isNotEmpty()) InvitesSection(vm, state, highlightedInvite, showsHeading = false)
                    else if ("familyInvites" in state.busy && state.errors["familyInvites"] == null) Text(stringResource(R.string.family_loading_invitations),
                        style = MaterialTheme.typography.bodyLarge, color = Muted, modifier = Modifier.testTag("family.invites.loading"))
                    else if (state.familyOffer == null && state.errors["familyInvites"] == null) Text(stringResource(R.string.nav_shell_no_invites),
                        style = MaterialTheme.typography.bodyLarge, color = Muted, modifier = Modifier.testTag("family.invites.none"))
                    state.errors["familyInvites"]?.let { ErrorNotice(it, vm::refreshFamilyInvites) }
                }
                !state.familyLoaded && keptGroup != null -> {
                    StrandedFamilies(vm, state)
                    KeptGroupSection(vm, state, keptGroup)
                    state.errors["family"]?.let { ErrorNotice(it, vm::refreshFamily) }
                    if (state.familyInvites.isNotEmpty()) InvitesSection(vm, state)
                }
                !state.familyLoaded && state.errors["family"] == null -> Column(Modifier.fillMaxWidth().padding(top = 40.dp).testTag("family.loading"),
                    horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    ImpoLoadingIndicator(Modifier.size(32.dp), stringResource(R.string.group_settings_loading_your_group))
                    Text(stringResource(R.string.group_settings_loading_your_group), style = MaterialTheme.typography.bodyMedium, color = Muted)
                }
                !state.familyLoaded -> ErrorNotice(state.errors["family"], vm::refreshFamily)
                else -> {
                    StrandedFamilies(vm, state)
                    state.familyOffer?.let { offer -> SwitchOffer(vm, offer) }
                    if (family != null) FamilySection(vm, state, family, back)
                    if (state.familyInvites.isNotEmpty()) InvitesSection(vm, state)
                }
            }
        }
    }
}

@Composable internal fun ActionError(state: AppState, vararg areas: String) {
    areas.firstNotNullOfOrNull { state.errors[it] }?.let {
        Text(it, style = MaterialTheme.typography.labelMedium, color = Apricot, modifier = Modifier.testTag("family.action.error"))
    }
}

/** "Open {Family}", once, right after creating or joining. */
@Composable private fun SwitchOffer(vm: AppViewModel, offer: Family) {
    PaperCard(Modifier.testTag("family.offer")) {
        Text(FamilyText.joinedOffer(offer.name), style = MaterialTheme.typography.bodyLarge, color = Ink)
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            SecondaryCapsule(stringResource(R.string.common_not_now), vm::dismissFamilyOffer, Modifier.weight(1f))
            PrimaryCapsule(FamilyText.open(offer.name), vm::openFamilyOffer, Modifier.weight(1f).testTag("family.offer.switch"))
        }
    }
}

@Composable private fun MembersSection(vm: AppViewModel, state: AppState, family: Family) {
    var inviting by remember(family.id, family.role) { mutableStateOf(false) }
    if (FamilyRules.canInvite(family)) {
        PrimaryCapsule(stringResource(R.string.group_location_invite_people), { inviting = true }, Modifier.testTag("family.invite.send"), icon = ImpoIcons.UserPlus)
        if (inviting) FamilyInviteSheet(vm, state, family) { inviting = false }
    }

    val members = state.familyMembers
    val reading = !state.familyMembersLoaded && state.errors["familyMembers"] == null
    Column {
        SettingsEyebrow(FamilyText.people(if (reading) family.members else members.size))
        if (reading) Row(Modifier.fillMaxWidth().padding(vertical = 8.dp), horizontalArrangement = Arrangement.Center) {
            ImpoLoadingIndicator(Modifier.size(20.dp), stringResource(R.string.group_settings_loading_members))
        }
        state.errors["familyMembers"]?.let { ErrorNotice(it, vm::refreshFamilyMembers) }
        Column(Modifier.testTag("family.members")) {
            members.forEachIndexed { index, member ->
                MemberRow(vm, state, family, member)
                if (index < members.lastIndex) HorizontalDivider(color = LocalImpoColors.current.border, thickness = 0.5.dp)
            }
        }
    }
    if (FamilyRules.canInvite(family) && state.familyPendingInvites.isNotEmpty()) PendingInvites(vm, state)
}

@Composable internal fun PendingInvites(vm: AppViewModel, state: AppState) {
    val invites = state.familyPendingInvites
    var withdrawing by remember(state.account?.contextScope) { mutableStateOf<FamilyMember?>(null) }
    Column(Modifier.testTag("family.pendingInvites")) {
        SettingsEyebrow(stringResource(R.string.group_settings_pending_invites))
        invites.forEachIndexed { index, member ->
            val area = "familyMembers.${member.id}"
            val group = state.family
            val note = group?.let { pendingInviteNote(vm, state, it, member) }
            val title = pendingInviteTitle(member, note)
            Row(Modifier.fillMaxWidth().heightIn(min = 60.dp).padding(vertical = 8.dp).testTag("family.pendingInvite.${member.id}"),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                PersonAvatar(title, null, 36.dp, pending = true)
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Column(Modifier.semantics(mergeDescendants = true) { }) {
                        Text(title, style = MaterialTheme.typography.titleMedium, color = Ink, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        if (member.awaitsText) Text(InviteText.pendingLine(member, note),
                            style = MaterialTheme.typography.labelMedium, color = Muted)
                        else member.invitedAt?.let { Text(shortDate(it), style = MaterialTheme.typography.labelMedium, color = Muted) }
                    }
                    if (group != null) TextInviteButton(vm, state, group, note?.phone)
                }
                TextButton({ withdrawing = member }, Modifier.heightIn(min = 44.dp).testTag("family.pendingInvite.cancel.${member.id}")
                    .semantics { contentDescription = appString(R.string.group_settings_cancel_invite_to_1_s, title) }, enabled = area !in state.busy) {
                    Text(stringResource(R.string.common_cancel), color = LocalImpoColors.current.destructive)
                }
            }
            state.errors[area]?.let { Text(it, color = Apricot, style = MaterialTheme.typography.labelMedium) }
            if (index < invites.lastIndex) HorizontalDivider(color = LocalImpoColors.current.border, thickness = 0.5.dp)
        }
    }
    withdrawing?.let { member -> WithdrawInviteDialog(vm, state, member) { withdrawing = null } }
}

@Composable internal fun WithdrawInviteDialog(vm: AppViewModel, state: AppState, member: FamilyMember, close: () -> Unit) {
    val area = "familyMembers.${member.id}"
    val busy = area in state.busy
    val title = member.contact?.takeIf { it.isNotBlank() } ?: member.displayName
    val cancel = { vm.dismissError(area); close() }
    AlertDialog(onDismissRequest = { if (!busy) cancel() },
        title = { Text(stringResource(R.string.group_settings_withdraw_this_invite)) },
        text = { Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(title)
            state.errors[area]?.let { Text(it, color = LocalImpoColors.current.destructive) }
        } },
        confirmButton = {
            TextButton({ vm.removeFamilyMember(member, close) },
                Modifier.testTag("family.pendingInvite.confirm"), enabled = !busy) {
                Text(stringResource(R.string.parity_withdraw_invite), color = LocalImpoColors.current.destructive)
            }
        },
        dismissButton = { TextButton(cancel, enabled = !busy) { Text(stringResource(R.string.common_keep)) } })
}

@Composable private fun KeptGroupSection(vm: AppViewModel, state: AppState, group: OwnerContext) {
    val roster = groupInfoRoster(group.ownerId, null, emptyList(), false, state.kept)
    GroupNameBlock(vm, state, group.ownerId, groupInfoName(group.ownerId, group.name, null, state.kept))
    Column(Modifier.testTag("family.kept"), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        group.role?.let { Text(FamilyText.roleLabel(it), style = MaterialTheme.typography.labelMedium, color = Muted) }
        roster.count?.let { SettingsEyebrow(FamilyText.people(it)) }
        roster.people.forEach { person ->
            Row(Modifier.fillMaxWidth().testTag("family.member"), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                PersonAvatar(person.name, personImageUrl(state, person.imageUrl, person.self), 36.dp)
                Text(person.name + if (person.self) appString(R.string.group_settings_you) else "", style = MaterialTheme.typography.bodyLarge, color = Ink,
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

@Composable private fun FamilySection(vm: AppViewModel, state: AppState, family: Family, back: () -> Unit) {
    GroupNameBlock(vm, state, family.id, family.name)
    MembersSection(vm, state, family)
    YouInThisGroup(vm, state, family)
    MembershipActions(vm, state, family, back)
}

@Composable internal fun GroupNameBlock(vm: AppViewModel, state: AppState, groupId: String, title: String, boostShown: Boolean = true) {
    var renaming by rememberSaveable(groupId) { mutableStateOf(false) }
    var name by rememberSaveable(groupId) { mutableStateOf(title) }
    var choosingPicture by remember(groupId) { mutableStateOf(false) }
    if (choosingPicture) GroupPicturePicker(vm, state, groupId) { choosingPicture = false }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (renaming) {
            OutlinedTextField(name, { name = it.take(FAMILY_NAME_LIMIT + 10) }, Modifier.fillMaxWidth().testTag("family.name.field"), singleLine = true,
                placeholder = { Text(stringResource(R.string.group_settings_group_name)) }, shape = RoundedCornerShape(12.dp), keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done))
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                SecondaryCapsule(stringResource(R.string.common_cancel), { renaming = false; vm.dismissError("familyRename") }, Modifier.weight(1f))
                PrimaryCapsule(if ("familyRename" in state.busy) stringResource(R.string.common_saving) else stringResource(R.string.common_save), { vm.renameFamily(groupId, name) { renaming = false } },
                    Modifier.weight(1f).testTag("family.rename.save"), enabled = FamilyRules.validName(name) != null && name.trim() != title && "familyRename" !in state.busy)
            }
        } else {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                val changePicture = stringResource(R.string.group_picture_change)
                val boosted = state.groupBoostedNow(groupId)
                Box(Modifier.size(48.dp).clickable(role = androidx.compose.ui.semantics.Role.Button) { choosingPicture = true }
                    .semantics { contentDescription = changePicture; if (boosted == true) stateDescription = appString(R.string.boost_picture_label, title) }.testTag("family.picture")) {
                    BoostedPicture(boosted == true, 48.dp, RoundedCornerShape(12.dp)) {
                        Box(Modifier.clip(RoundedCornerShape(12.dp))) { GroupListPicture(state, groupId, 48.dp) }
                    }
                    PictureEditBadge(24.dp, 4.dp, top = boosted == true)
                }
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(title, style = MaterialTheme.typography.headlineMedium, color = Ink, maxLines = 2, overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.testTag("family.name"))
                    if (boostShown) boosted?.let { BoostStatePill(it, state.family?.takeIf { family -> family.id.equals(groupId, ignoreCase = true) }?.boosts) }
                }
                IconButton({ name = title; renaming = true }, Modifier.size(44.dp).testTag("family.rename")) {
                    Icon(ImpoIcons.Pencil, stringResource(R.string.group_settings_rename_group), Modifier.size(18.dp), tint = LocalImpoColors.current.icon)
                }
            }
            Text(FamilyText.sharedChat, style = MaterialTheme.typography.bodyMedium, color = Muted, modifier = Modifier.testTag("family.about"))
        }
        ActionError(state, "familyRename", "familyLeave", "familyDissolve", "familyTransfer", FAMILY_ROLE_AREA, "familyPicture")
    }
}

@Composable internal fun YouInThisGroup(vm: AppViewModel, state: AppState, family: Family) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        SettingsEyebrow(stringResource(R.string.group_settings_you_in_this_group))
        GroupMuteSwitch(vm, state, family.id)
        val location = rememberFamilyLocationSharing(vm, state, family)
        FamilyShareLocationSwitch(family.sharesLocation, location.saving, location.change)
        FamilyLocationSharingNotice(location)
    }
}

@Composable internal fun MembershipActions(vm: AppViewModel, state: AppState, family: Family, back: () -> Unit) {
    var confirmLeave by remember(family.id, family.role) { mutableStateOf(false) }
    var confirmDissolve by remember(family.id, family.role) { mutableStateOf(false) }
    var choosingSuccessor by remember(family.id, family.role) { mutableStateOf(false) }
    var transfer by remember(family.id, family.role) { mutableStateOf<GroupTransfer?>(null) }
    val busy = state.busy.any { it.startsWith("family") }
    val destructive = LocalImpoColors.current.destructive
    val successors = state.familyMembers.filter { FamilyRules.canTransfer(it, family) }
    Column(Modifier.padding(top = 18.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
        if (FamilyRules.canLeave(family)) TextButton({ confirmLeave = true }, Modifier.heightIn(min = 44.dp).testTag("family.leave"), enabled = !busy) {
            Text(if ("familyLeave" in state.busy) stringResource(R.string.group_settings_leaving) else stringResource(R.string.group_settings_leave_group), color = destructive)
        }
        if (FamilyRules.canDissolve(family)) {
            if (successors.isNotEmpty()) TextButton({ choosingSuccessor = true }, Modifier.heightIn(min = 44.dp).testTag("family.leave"), enabled = !busy) {
                Text(if ("familyTransfer" in state.busy) stringResource(R.string.group_settings_leaving) else stringResource(R.string.group_settings_leave_group), color = destructive)
            }
            TextButton({ confirmDissolve = true }, Modifier.heightIn(min = 44.dp).testTag("family.dissolve"), enabled = !busy) {
                Text(if ("familyDissolve" in state.busy) stringResource(R.string.common_deleting) else stringResource(R.string.group_settings_delete_group), color = destructive)
            }
        }
    }
    val boosting = state.selfBoosting(family.id)
    if (confirmLeave) AlertDialog(onDismissRequest = { confirmLeave = false }, title = { Text(FamilyText.leaveTitle(family.name)) },
        text = { Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(FamilyText.leaveWarning)
            if (boosting) Text(stringResource(R.string.boost_leave_note))
        } },
        confirmButton = { TextButton({ confirmLeave = false; vm.leaveFamily(back) }, Modifier.testTag("family.leave.confirm")) { Text(stringResource(R.string.group_settings_leave_group), color = destructive) } },
        dismissButton = { TextButton({ confirmLeave = false }) { Text(stringResource(R.string.common_cancel)) } })
    if (confirmDissolve) AlertDialog(onDismissRequest = { confirmDissolve = false }, title = { Text(FamilyText.dissolveTitle) }, text = { Text(FamilyText.dissolveWarning) },
        confirmButton = { TextButton({ confirmDissolve = false; vm.dissolveFamily(back) }, Modifier.testTag("family.dissolve.confirm")) { Text(stringResource(R.string.group_settings_delete_group), color = destructive) } },
        dismissButton = { TextButton({ confirmDissolve = false }) { Text(stringResource(R.string.common_cancel)) } })
    if (choosingSuccessor) AlertDialog(onDismissRequest = { choosingSuccessor = false }, title = { Text(stringResource(R.string.group_transfer_choose_owner)) },
        text = { Column(Modifier.testTag("family.successors")) {
            successors.forEach { member ->
                TextButton({ choosingSuccessor = false; transfer = GroupTransfer(member, leaving = true) }, Modifier.fillMaxWidth().heightIn(min = 48.dp)
                    .testTag("family.successor.${member.id}")) { Text(member.displayName, color = Ink, modifier = Modifier.fillMaxWidth()) }
            }
        } },
        confirmButton = {}, dismissButton = { TextButton({ choosingSuccessor = false }) { Text(stringResource(R.string.common_cancel)) } })
    transfer?.let { choice -> TransferDialog(vm, choice, done = back) { transfer = null } }
}

internal fun AppState.selfBoosting(groupId: String): Boolean =
    family?.id.equals(groupId, ignoreCase = true) && familyMembers.any { it.person?.self == true && it.isBooster }

internal data class GroupTransfer(val member: FamilyMember, val leaving: Boolean)

@Composable internal fun TransferDialog(vm: AppViewModel, choice: GroupTransfer, done: () -> Unit = {}, close: () -> Unit) {
    val state by vm.state.collectAsStateWithLifecycle()
    val busy = "familyTransfer" in state.busy
    val cancel = { vm.dismissError("familyTransfer"); close() }
    AlertDialog(onDismissRequest = { if (!busy) cancel() }, title = { Text(stringResource(R.string.group_transfer_confirm_title, choice.member.displayName)) },
        text = { Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(stringResource(if (choice.leaving) R.string.boost_transfer_leave else R.string.boost_transfer_note, choice.member.displayName))
            if (choice.leaving && state.family?.let { state.selfBoosting(it.id) } == true) Text(stringResource(R.string.boost_leave_note))
            ErrorNotice(state.errors["familyTransfer"])
        } },
        confirmButton = { TextButton({ vm.transferFamily(choice.member, choice.leaving) { close(); if (choice.leaving) done() } },
            Modifier.testTag("family.transfer.confirm"), enabled = !busy) {
            Text(stringResource(if (choice.leaving) R.string.group_transfer_and_leave else R.string.group_transfer_make_owner))
        } },
        dismissButton = { TextButton(cancel, enabled = !busy) { Text(stringResource(R.string.common_cancel)) } })
}

@Composable internal fun MakeAdminDialog(vm: AppViewModel, member: FamilyMember, close: () -> Unit) {
    val state by vm.state.collectAsStateWithLifecycle()
    val busy = FAMILY_ROLE_AREA in state.busy
    val cancel = { vm.dismissError(FAMILY_ROLE_AREA); close() }
    AlertDialog(onDismissRequest = { if (!busy) cancel() }, title = { Text(stringResource(R.string.group_admin_confirm_title, member.displayName)) },
        text = { Column {
            Text(stringResource(R.string.group_admin_confirm_body))
            ErrorNotice(state.errors[FAMILY_ROLE_AREA])
        } },
        confirmButton = { TextButton({ vm.setFamilyMemberRole(member, FAMILY_ADMIN_ROLE, close) }, Modifier.testTag("family.admin.confirm"), enabled = !busy) {
            Text(stringResource(R.string.group_admin_make))
        } },
        dismissButton = { TextButton(cancel, enabled = !busy) { Text(stringResource(R.string.common_cancel)) } })
}

@Composable internal fun RemoveMemberDialog(vm: AppViewModel, member: FamilyMember, close: () -> Unit) {
    val state by vm.state.collectAsStateWithLifecycle()
    val area = "familyMembers.${member.id}"
    val busy = area in state.busy
    val cancel = { vm.dismissError(area); close() }
    AlertDialog(onDismissRequest = { if (!busy) cancel() }, title = { Text(FamilyText.removeTitle(member)) },
        text = { Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(FamilyText.removeWarning)
            if (member.isBooster) Text(stringResource(R.string.boost_remove_note))
            ErrorNotice(state.errors[area])
        } },
        confirmButton = { TextButton({ vm.removeFamilyMember(member, close) }, Modifier.testTag("family.member.remove.confirm"), enabled = !busy) {
            Text(stringResource(R.string.group_settings_remove_from_group), color = LocalImpoColors.current.destructive)
        } },
        dismissButton = { TextButton(cancel, enabled = !busy) { Text(stringResource(R.string.common_keep)) } })
}

@Composable private fun MemberRow(vm: AppViewModel, state: AppState, family: Family, member: FamilyMember) {
    var confirm by remember(member.id, family.role) { mutableStateOf(false) }
    var transferring by remember(member.id, family.role) { mutableStateOf(false) }
    var promoting by remember(member.id, family.role) { mutableStateOf(false) }
    val area = "familyMembers.${member.id}"
    val busy = area in state.busy
    Row(Modifier.fillMaxWidth().heightIn(min = 60.dp).padding(vertical = 8.dp).testTag("family.member.${member.id}"),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        PersonAvatar(member.displayName, personImageUrl(state, member.person?.imageUrl, member.person?.self == true), 36.dp)
        Column(Modifier.weight(1f).semantics(mergeDescendants = true) { }) {
            GroupPersonName(member.displayName + if (member.person?.self == true) stringResource(R.string.group_settings_you) else "",
                member.isPro, MaterialTheme.typography.titleMedium)
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                if (member.isBooster) BoosterMark()
                Text(member.detail, style = MaterialTheme.typography.labelMedium, color = Muted)
            }
        }
        if (FamilyRules.canSetAdmin(member, family)) TextButton({ if (member.isAdmin) vm.setFamilyMemberRole(member, FAMILY_MEMBER_ROLE) else promoting = true },
            Modifier.heightIn(min = 44.dp).testTag("family.member.admin.${member.id}"), enabled = state.busy.none { it.startsWith("family") }) {
            Text(stringResource(if (member.isAdmin) R.string.group_admin_remove else R.string.group_admin_make), color = Forest)
        }
        if (FamilyRules.canTransfer(member, family)) TextButton({ transferring = true }, Modifier.heightIn(min = 44.dp).testTag("family.member.transfer.${member.id}"),
            enabled = state.busy.none { it.startsWith("family") }) { Text(stringResource(R.string.group_transfer_make_owner), color = Forest) }
        if (FamilyRules.canRemove(member, family)) TextButton({ confirm = true }, Modifier.heightIn(min = 44.dp).testTag("family.member.remove.${member.id}")
            .semantics { contentDescription = appString(R.string.group_settings_remove_1_s, member.displayName) }, enabled = !busy) {
            Text(stringResource(R.string.common_remove), color = Muted)
        }
    }
    state.errors[area]?.let { Text(it, color = Apricot, style = MaterialTheme.typography.labelMedium) }
    if (confirm) RemoveMemberDialog(vm, member) { confirm = false }
    if (transferring) TransferDialog(vm, GroupTransfer(member, leaving = false)) { transferring = false }
    if (promoting) MakeAdminDialog(vm, member) { promoting = false }
}

@Composable internal fun GroupRecoveryScreen(vm: AppViewModel, state: AppState, back: () -> Unit) {
    val empty = state.strandedFamilies.none { !it.ownerId.equals(state.activeFamily?.ownerId, ignoreCase = true) }
    val leave by rememberUpdatedState(back)
    LaunchedEffect(empty) { if (empty) leave() }
    Column(Modifier.fillMaxSize()) {
        PageHeader(appString(R.string.parity_unsynced_group_work), back = back)
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(22.dp)) {
            StrandedFamilies(vm, state)
        }
    }
}

@Composable private fun InvitesSection(vm: AppViewModel, state: AppState, highlightedInvite: String? = null, showsHeading: Boolean = true) {
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        if (showsHeading) SettingsEyebrow(stringResource(R.string.parity_invitations))
        state.familyInvites.sortedBy { !it.id.equals(highlightedInvite, ignoreCase = true) }.forEach { invite -> GroupInvitationCard(vm, state, invite) }
    }
}

/** One quiet line about the active context, such as after a switch or when a Family ended; it can be dismissed. */
@Composable internal fun ContextNotice(vm: AppViewModel) {
    val notice by vm.contextNotice.collectAsStateWithLifecycle()
    val text = notice ?: return
    LaunchedEffect(text) { kotlinx.coroutines.delay(6_000); if (vm.contextNotice.value == text) vm.dismissContextNotice() }
    Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp).clip(RoundedCornerShape(12.dp)).background(LocalImpoColors.current.card)
        .semantics(mergeDescendants = true) { liveRegion = androidx.compose.ui.semantics.LiveRegionMode.Polite }
        .testTag("context.notice").padding(start = 12.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(text, style = MaterialTheme.typography.bodySmall, color = Ink, modifier = Modifier.weight(1f).padding(vertical = 10.dp))
        IconButton(onClick = vm::dismissContextNotice, modifier = Modifier.size(44.dp)) { Icon(ImpoIcons.X, stringResource(R.string.common_dismiss), Modifier.size(16.dp), tint = QuietIcon) }
    }
}

/**
 * Unsynced items of a Family the person lost: kept on this phone, not uploaded automatically. Retry tries the same
 * Family again; Delete removes them after a confirmation. Nothing is ever sent to Personal.
 */
@Composable internal fun StrandedFamilies(vm: AppViewModel, state: AppState) {
    state.strandedFamilies.filter { !it.ownerId.equals(state.activeFamily?.ownerId, ignoreCase = true) }.forEach { stranded -> StrandedFamilyRow(vm, state, stranded) }
}
@Composable private fun StrandedFamilyRow(vm: AppViewModel, state: AppState, stranded: StrandedFamily) {
    var confirm by remember(stranded.ownerId) { mutableStateOf(false) }
    val area = "stranded.${stranded.ownerId}"
    val colors = LocalImpoColors.current
    PaperCard(Modifier.testTag("family.stranded").semantics { liveRegion = androidx.compose.ui.semantics.LiveRegionMode.Polite }) {
        Text(stringResource(R.string.group_settings_waiting_from_1_s, stranded.name.trim().ifEmpty { appString(R.string.group_settings_your_group) }), style = MaterialTheme.typography.titleMedium, color = Ink)
        Text(stranded.summary + " " + stranded.keptNote, style = MaterialTheme.typography.labelMedium, color = Muted)
        state.errors[area]?.let { Text(it, color = Apricot, style = MaterialTheme.typography.labelMedium) }
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            SecondaryCapsule(stringResource(R.string.common_delete), { confirm = true }, Modifier.weight(1f).testTag("family.stranded.delete"), enabled = area !in state.busy)
            PrimaryCapsule(if (area in state.busy) stringResource(R.string.common_retrying) else stringResource(R.string.common_retry), { vm.retryStrandedFamily(stranded) }, Modifier.weight(1f).testTag("family.stranded.retry"), enabled = area !in state.busy)
        }
    }
    if (confirm) AlertDialog(onDismissRequest = { confirm = false }, title = { Text(stringResource(R.string.group_settings_delete_waiting_items_from_1, stranded.name.trim().ifEmpty { appString(R.string.group_settings_your_group) })) },
        text = { Text(stranded.deleteDetail) },
        confirmButton = { TextButton(onClick = { confirm = false; vm.deleteStrandedFamily(stranded) }, modifier = Modifier.testTag("stranded.delete.confirm")) {
            Text(stringResource(R.string.common_delete), color = colors.destructive) } },
        dismissButton = { TextButton(onClick = { confirm = false }) { Text(stringResource(R.string.common_cancel)) } })
}

@Composable internal fun GroupRulesList(lines: List<String>, modifier: Modifier = Modifier) {
    Column(modifier.semantics { collectionInfo = CollectionInfo(lines.size, 1) }, verticalArrangement = Arrangement.spacedBy(4.dp)) {
        lines.forEachIndexed { index, line ->
            Row(Modifier.semantics(mergeDescendants = true) {
                collectionItemInfo = CollectionItemInfo(index, 1, 0, 1)
            }, horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.Top) {
                Text("•", Modifier.alignByBaseline().clearAndSetSemantics {}, style = MaterialTheme.typography.bodyMedium, color = Muted)
                Text(line, Modifier.weight(1f).alignByBaseline(), style = MaterialTheme.typography.bodyMedium, color = Muted)
            }
        }
    }
}

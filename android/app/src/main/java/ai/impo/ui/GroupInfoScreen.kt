package ai.impo.ui

import ai.impo.FamilyText
import ai.impo.R
import ai.impo.appString
import ai.impo.displayName
import ai.impo.client.FAMILY_MEMBER_ROLE
import ai.impo.client.Family
import ai.impo.client.FamilyMember
import ai.impo.client.FamilyRules
import ai.impo.client.KeptSpaces
import ai.impo.data.AppState
import ai.impo.data.AppViewModel
import ai.impo.data.inviteGroup
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp

internal enum class AdminChange { Make, Remove }

internal data class GroupInfoPerson(val name: String, val imageUrl: String?, val self: Boolean, val member: FamilyMember? = null, val role: String? = null,
    val transferable: Boolean = false, val admin: AdminChange? = null, val booster: Boolean = false, val pro: Boolean = false)

internal data class GroupInfoRoster(val people: List<GroupInfoPerson>, val count: Int?, val removable: List<FamilyMember>, val pending: List<FamilyMember> = emptyList())

internal fun groupInfoRoster(ownerId: String, family: Family?, members: List<FamilyMember>, membersLoaded: Boolean, kept: KeptSpaces,
    pending: List<FamilyMember> = emptyList()): GroupInfoRoster {
    val read = family?.takeIf { it.id.equals(ownerId, ignoreCase = true) }
    if (read != null && membersLoaded) {
        val active = members.filter { !it.isPending }
        val people = active.map { member ->
            val transferable = FamilyRules.canTransfer(member, read)
            val admin = when {
                !FamilyRules.canSetAdmin(member, read) -> null
                member.isAdmin -> AdminChange.Remove
                else -> AdminChange.Make
            }
            val other = member.person?.let { !it.self && it.userId.isNotBlank() } == true
            GroupInfoPerson(member.displayName, member.person?.imageUrl, member.person?.self == true,
                member.takeIf { other || transferable || admin != null }, member.role, transferable, admin, member.isBooster, member.isPro)
        }
        return GroupInfoRoster(people, active.size, active.filter { FamilyRules.canRemove(it, read) },
            pending.filter { it.isPending }.takeIf { FamilyRules.canInvite(read) }.orEmpty())
    }
    val look = kept.family(ownerId)
    val people = look?.takeIf { it.peopleKnown }?.people.orEmpty().map { GroupInfoPerson(it.name, it.imageUrl, it.self) }
    return GroupInfoRoster(people, read?.members ?: look?.count ?: people.size.takeIf { it > 0 }, emptyList())
}

internal fun groupInfoName(ownerId: String, activeName: String?, family: Family?, kept: KeptSpaces): String =
    family?.takeIf { it.id.equals(ownerId, ignoreCase = true) }?.name?.trim()?.takeIf { it.isNotEmpty() }
        ?: activeName?.trim()?.takeIf { it.isNotEmpty() }
        ?: kept.family(ownerId)?.name?.trim()?.takeIf { it.isNotEmpty() }
        ?: FamilyText.family

@OptIn(ExperimentalMaterial3Api::class)
@Composable internal fun GroupInfoScreen(vm: AppViewModel, state: AppState, back: () -> Unit, go: (String) -> Unit, embedded: Boolean = false) {
    val active = state.activeFamily ?: return FamilyScreen(vm, state, back)
    val owner = active.ownerId
    LaunchedEffect(state.account?.contextScope) { vm.refreshFamily() }
    val current = state.family?.takeIf { it.id.equals(owner, ignoreCase = true) }
    val inviteGroup = state.inviteGroup
    val known = current != null || state.kept.family(owner) != null || active.name.isNotBlank()
    val role = state.groupPermissions.role
    var inviting by remember(state.account?.contextScope, role) { mutableStateOf(false) }
    var removing by remember(state.account?.contextScope, role) { mutableStateOf<FamilyMember?>(null) }
    var transfer by remember(state.account?.contextScope, role) { mutableStateOf<GroupTransfer?>(null) }
    var makingAdmin by remember(state.account?.contextScope, role) { mutableStateOf<FamilyMember?>(null) }
    var withdrawing by remember(state.account?.contextScope, role) { mutableStateOf<FamilyMember?>(null) }
    Column(Modifier.fillMaxSize()) {
        if (!embedded) PageHeader(appString(R.string.group_info_title), back = back)
        val pull = rememberPullRefresh("family" in state.busy || "familyMembers" in state.busy) { vm.refreshFamily(); vm.refreshFamilyMembers() }
        PullToRefreshBox(isRefreshing = pull.refreshing, onRefresh = pull.onRefresh, modifier = Modifier.weight(1f)) {
        Column(Modifier.fillMaxSize().imePadding().verticalScroll(rememberScrollState()).testTag("family.list")
            .padding(start = 22.dp, end = 22.dp, top = 4.dp, bottom = 28.dp), verticalArrangement = Arrangement.spacedBy(18.dp)) {
            when {
                !state.familyVisible || state.familyLoaded && current == null ->
                    Text(FamilyText.unavailablePage, style = MaterialTheme.typography.bodyLarge, color = Muted, modifier = Modifier.testTag("family.unavailable"))
                !known && !state.familyLoaded && state.errors["family"] == null -> Column(Modifier.fillMaxWidth().padding(top = 40.dp).testTag("family.loading"),
                    horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    ImpoLoadingIndicator(Modifier.size(32.dp), appString(R.string.group_settings_loading_your_group))
                    Text(appString(R.string.group_settings_loading_your_group), style = MaterialTheme.typography.bodyMedium, color = Muted)
                }
                else -> {
                    val roster = groupInfoRoster(owner, current, state.familyMembers, state.familyMembersLoaded, state.kept, state.familyPendingInvites)
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        roster.count?.let { SettingsEyebrow(FamilyText.people(it)) }
                        MemberGrid(vm, state, roster, inviteGroup != null, removeEnabled = state.busy.none { it.startsWith("family") },
                            invite = { inviting = true }, remove = { removing = it }, makeOwner = { transfer = GroupTransfer(it, leaving = false) },
                            makeAdmin = { makingAdmin = it }, removeAdmin = { vm.setFamilyMemberRole(it, FAMILY_MEMBER_ROLE) }, withdraw = { withdrawing = it })
                    }
                    GroupNameBlock(vm, state, owner, groupInfoName(owner, active.name, current, state.kept), boostShown = false)
                    if (current != null) GroupMuteSwitch(vm, state, current.id)
                    state.errors["family"]?.let { ErrorNotice(it, vm::refreshFamily) }
                    state.errors["familyMembers"]?.let { ErrorNotice(it, vm::refreshFamilyMembers) }
                    if (current != null) MembershipActions(vm, state, current, back)
                    LocalContentActions.current?.let { host ->
                        TextButton({ host.reportGroup(owner) }, Modifier.heightIn(min = 44.dp).testTag("family.report")) { Text(appString(R.string.report_this_group)) }
                    }
                }
            }
        }
        }
    }
    if (inviting) inviteGroup?.let { group -> FamilyInviteSheet(vm, state, group) { inviting = false } }
    removing?.let { member -> RemoveMemberDialog(vm, member) { removing = null } }
    transfer?.let { choice -> TransferDialog(vm, choice) { transfer = null } }
    makingAdmin?.let { member -> MakeAdminDialog(vm, member) { makingAdmin = null } }
    withdrawing?.let { member -> WithdrawInviteDialog(vm, state, member) { withdrawing = null } }
}

private sealed interface GridCell {
    data class Person(val person: GroupInfoPerson) : GridCell
    data class Pending(val member: FamilyMember) : GridCell
    data object Invite : GridCell
    data object Remove : GridCell
}

@Composable private fun MemberGrid(vm: AppViewModel, state: AppState, roster: GroupInfoRoster, manager: Boolean, removeEnabled: Boolean, invite: () -> Unit,
    remove: (FamilyMember) -> Unit, makeOwner: (FamilyMember) -> Unit, makeAdmin: (FamilyMember) -> Unit, removeAdmin: (FamilyMember) -> Unit,
    withdraw: (FamilyMember) -> Unit) {
    var menu by remember { mutableStateOf(false) }
    val startGroup = LocalStartGroup.current
    val cells = roster.people.map { GridCell.Person(it) } + roster.pending.map { GridCell.Pending(it) } +
        if (manager) listOf(GridCell.Invite, GridCell.Remove) else emptyList()
    BoxWithConstraints(Modifier.fillMaxWidth().testTag("family.members")) {
        val columns = maxOf(1, ((maxWidth + 8.dp) / 72.dp).toInt())
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            cells.chunked(columns).forEach { row ->
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    row.forEach { cell ->
                        val modifier = Modifier.weight(1f)
                        when (cell) {
                            is GridCell.Person -> {
                                val person = cell.person
                                val member = person.member
                                val role = person.role?.let { FamilyText.roleLabel(it) }
                                val target = member?.person?.takeIf { startGroup != null && !it.self && it.userId.isNotBlank() }
                                if (member == null || (target == null && person.admin == null && !person.transferable)) MemberCell(
                                    person.name + if (person.self) appString(R.string.group_settings_you) else "", modifier.testTag("family.member"), detail = role,
                                    booster = person.booster, pro = person.pro) {
                                    PersonAvatar(person.name, personImageUrl(state, person.imageUrl, person.self), 46.dp)
                                } else Box(modifier) {
                                    var open by remember(member.id) { mutableStateOf(false) }
                                    MemberCell(person.name, Modifier.fillMaxWidth().clickable(enabled = removeEnabled, role = Role.Button) { open = true }
                                        .testTag("family.member.menu.${member.id}"), detail = role, booster = person.booster, pro = person.pro) {
                                        PersonAvatar(person.name, personImageUrl(state, person.imageUrl, false), 46.dp)
                                    }
                                    DropdownMenu(open, { open = false }) {
                                        if (target != null && startGroup != null) DropdownMenuItem({ Text(appString(R.string.group_start_with, person.name)) },
                                            { open = false; startGroup(target) }, Modifier.testTag("family.member.startGroup.${member.id}"))
                                        when (person.admin) {
                                            AdminChange.Make -> DropdownMenuItem({ Text(appString(R.string.group_admin_make)) }, { open = false; makeAdmin(member) },
                                                Modifier.testTag("family.member.makeAdmin.${member.id}"))
                                            AdminChange.Remove -> DropdownMenuItem({ Text(appString(R.string.group_admin_remove)) }, { open = false; removeAdmin(member) },
                                                Modifier.testTag("family.member.removeAdmin.${member.id}"))
                                            null -> Unit
                                        }
                                        if (person.transferable) DropdownMenuItem({ Text(appString(R.string.group_transfer_make_owner)) }, { open = false; makeOwner(member) },
                                            Modifier.testTag("family.member.makeOwner.${member.id}"))
                                    }
                                }
                            }
                            is GridCell.Pending -> PendingCell(vm, state, cell.member, modifier, removeEnabled, withdraw)
                            GridCell.Invite -> MemberCell(appString(R.string.group_location_invite_people),
                                modifier.clickable(role = Role.Button, onClick = invite).testTag("family.invite.send"), lines = 2) { MemberControl(ImpoIcons.Plus) }
                            GridCell.Remove -> Box(modifier) {
                                val enabled = roster.removable.isNotEmpty() && removeEnabled
                                MemberCell(appString(R.string.common_remove), Modifier.fillMaxWidth().alpha(if (roster.removable.isEmpty()) .5f else 1f)
                                    .clickable(enabled = enabled, role = Role.Button) { menu = true }.testTag("family.members.remove")
                                    .clearAndSetSemantics { contentDescription = appString(R.string.group_info_remove_members); role = Role.Button }) {
                                    MemberControl(ImpoIcons.UserRoundMinus)
                                }
                                DropdownMenu(menu, { menu = false }) {
                                    roster.removable.forEach { member ->
                                        DropdownMenuItem({ Text(member.displayName, color = LocalImpoColors.current.destructive) },
                                            { menu = false; remove(member) }, Modifier.testTag("family.members.remove.${member.id}"))
                                    }
                                }
                            }
                        }
                    }
                    repeat(columns - row.size) { Spacer(Modifier.weight(1f)) }
                }
            }
        }
    }
}

@Composable private fun PendingCell(vm: AppViewModel, state: AppState, member: FamilyMember, modifier: Modifier, enabled: Boolean, withdraw: (FamilyMember) -> Unit) {
    val group = state.family
    val note = group?.let { pendingInviteNote(vm, state, it, member) }
    val title = pendingInviteTitle(member, note)
    val textInvite = group?.let { rememberTextInvite(vm, state, it) }
    var open by remember(member.id) { mutableStateOf(false) }
    Box(modifier) {
        MemberCell(title, Modifier.fillMaxWidth().clickable(enabled = enabled, role = Role.Button) { open = true }.testTag("family.pendingInvite.${member.id}"),
            detail = appString(R.string.family_text_invited)) {
            PersonAvatar(title, member.person?.imageUrl, 46.dp, Modifier.alpha(.55f))
        }
        DropdownMenu(open, { open = false }) {
            val header = if (member.awaitsText) InviteText.pendingLine(member, note)
                else listOfNotNull(member.contact?.takeIf { it.isNotBlank() }, member.invitedAt?.let { shortDate(it) }).joinToString(" · ").ifEmpty { null }
            header?.let { Text(it, Modifier.padding(horizontal = 16.dp, vertical = 8.dp).widthIn(max = 280.dp), style = MaterialTheme.typography.labelMedium, color = Muted) }
            if (textInvite?.allowed == true) DropdownMenuItem({ Text(textInvite.label) }, { open = false; textInvite.send(note?.phone) },
                Modifier.testTag("family.pendingInvite.text.${member.id}"), enabled = !textInvite.working)
            DropdownMenuItem({ Text(appString(R.string.parity_withdraw_invite), color = LocalImpoColors.current.destructive) }, { open = false; withdraw(member) },
                Modifier.testTag("family.pendingInvite.cancel.${member.id}"))
        }
    }
}

@Composable private fun MemberCell(title: String, modifier: Modifier, lines: Int = 1, detail: String? = null, booster: Boolean = false,
    pro: Boolean = false, picture: @Composable () -> Unit) {
    Column(modifier, horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Box(Modifier.clearAndSetSemantics { }) { picture() }
        GroupPersonName(title, pro, MaterialTheme.typography.labelMedium, lines = lines, centered = true)
        if (detail != null || booster) Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(3.dp)) {
            if (booster) BoosterMark()
            if (detail != null) Text(detail, style = MaterialTheme.typography.labelSmall, color = Muted, textAlign = TextAlign.Center)
        }
    }
}

@Composable private fun MemberControl(icon: ImageVector) {
    Box(Modifier.size(46.dp).background(LocalImpoColors.current.sage, CircleShape), contentAlignment = Alignment.Center) {
        Icon(icon, null, Modifier.size(20.dp), tint = LocalImpoColors.current.iconStrong)
    }
}

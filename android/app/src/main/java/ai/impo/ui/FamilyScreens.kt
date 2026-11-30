package ai.impo.ui

import ai.impo.client.*
import ai.impo.data.AppState
import ai.impo.data.AppViewModel
import ai.impo.data.StrandedFamily
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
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
@Composable internal fun FamilySpaceNote(state: AppState, modifier: Modifier = Modifier, text: (String) -> String) {
    val name = state.spaceName ?: return
    val colors = LocalImpoColors.current
    Row(modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(colors.sage).semantics(mergeDescendants = true) { }
        .testTag("family.space-note").padding(12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Box(Modifier.padding(top = 2.dp)) { FamilyMark(16.dp) }
        Text(text(name), style = MaterialTheme.typography.bodyMedium, color = colors.ink)
    }
}

internal fun familyDate(value: String?): String? = familyInstant(value)?.atZone(ZoneId.systemDefault())?.format(DateTimeFormatter.ofPattern("MMM d, yyyy"))

/** A code shown once, with the invite it belongs to: cancelling that invite takes the card away (iOS ShownCode). */
internal data class ShownCode(val memberId: String, val code: InviteCode)

@Composable fun FamilyScreen(vm: AppViewModel, state: AppState, back: () -> Unit, plan: () -> Unit, create: Boolean = false) {
    val requestScope = state.account?.contextScope
    LaunchedEffect(requestScope) { vm.refreshFamily(); vm.refreshFamilyInvites() }
    var creating by rememberSaveable(requestScope) { mutableStateOf(create) }
    var shownCode by remember(requestScope, state.family?.id) { mutableStateOf<ShownCode?>(null) }
    val family = state.family
    Column(Modifier.fillMaxSize()) {
        PageHeader("Group", back = back)
        Column(Modifier.weight(1f).imePadding().verticalScroll(rememberScrollState()).testTag("family.list")
            .padding(start = 22.dp, end = 22.dp, top = 4.dp, bottom = 28.dp), verticalArrangement = Arrangement.spacedBy(18.dp)) {
            when {
                // Leaving or a removal can take the gate away (contracts/family.md, Feature gate).
                !state.familyVisible -> {
                    Text(FamilyText.unavailablePage, style = MaterialTheme.typography.bodyLarge, color = Muted, modifier = Modifier.testTag("family.unavailable"))
                    StrandedFamilies(vm, state)
                    CodeEntry(vm)
                }
                !state.familyLoaded && state.errors["family"] == null -> Column(Modifier.fillMaxWidth().padding(top = 40.dp).testTag("family.loading"),
                    horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    ImpoLoadingIndicator(Modifier.size(32.dp), "Loading your group…")
                    Text("Loading your group…", style = MaterialTheme.typography.bodyMedium, color = Muted)
                }
                !state.familyLoaded -> ErrorNotice(state.errors["family"], vm::refreshFamily)
                else -> {
                    StrandedFamilies(vm, state)
                    state.familyOffer?.let { offer -> SwitchOffer(vm, offer) }
                    if (family != null && creating && state.familyCanCreate) CreateSection(vm, state, plan, cancellable = true) { creating = false }
                    when {
                        family != null -> FamilySection(vm, state, family, shownCode, { shownCode = it }, back)
                        state.familyCanCreate -> CreateSection(vm, state, plan, cancellable = false) { creating = false }
                        state.familyInvites.isEmpty() -> Text(FamilyText.none, style = MaterialTheme.typography.bodyLarge, color = Muted, modifier = Modifier.testTag("family.none"))
                    }
                    if (state.familyInvites.isNotEmpty()) InvitesSection(vm, state)
                    if (FamilyRules.mayJoin(family != null, state.familyCanCreate)) CodeEntry(vm)
                }
            }
        }
    }
}

@Composable private fun ActionError(state: AppState, vararg areas: String) {
    areas.firstNotNullOfOrNull { state.errors[it] }?.let {
        Text(it, style = MaterialTheme.typography.labelMedium, color = Apricot, modifier = Modifier.testTag("family.action.error"))
    }
}

/** "Open {Family}", once, right after creating or joining. */
@Composable private fun SwitchOffer(vm: AppViewModel, offer: Family) {
    PaperCard(Modifier.testTag("family.offer")) {
        Text(FamilyText.joinedOffer(offer.name), style = MaterialTheme.typography.bodyLarge, color = Ink)
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            SecondaryCapsule("Not now", vm::dismissFamilyOffer, Modifier.weight(1f))
            PrimaryCapsule(FamilyText.open(offer.name), vm::openFamilyOffer, Modifier.weight(1f).testTag("family.offer.switch"))
        }
    }
}

@Composable private fun CreateSection(vm: AppViewModel, state: AppState, plan: () -> Unit, cancellable: Boolean, close: () -> Unit) {
    var name by rememberSaveable { mutableStateOf("") }
    if (state.familyCreationRequiresPro) {
        Column(Modifier.testTag("family.create"), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            SettingsEyebrow("Create a group")
            Text("Creating a group requires Impo Pro. ${FamilyText.sharedBilling}", color = Muted)
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                if (cancellable) SecondaryCapsule("Cancel", close, Modifier.weight(1f))
                PrimaryCapsule("See Impo Pro", plan, Modifier.weight(1f).testTag("family.create.pro"))
            }
        }
        return
    }
    Column(Modifier.testTag("family.create"), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text(FamilyText.createIntro, style = MaterialTheme.typography.bodyLarge.copy(lineHeight = 24.sp), color = Muted)
        Text(FamilyText.sharedBilling, style = MaterialTheme.typography.bodyMedium, color = Muted)
        // Creating a Family turns location sharing on, as joining does.
        Row(Modifier.semantics(mergeDescendants = true) { }.testTag("family.create.location"), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.Top) {
            Icon(ImpoIcons.MapPin, null, Modifier.padding(top = 2.dp).size(16.dp), tint = LocalImpoColors.current.iconStrong)
            Text(buildAnnotatedString { withStyle(SpanStyle(fontWeight = FontWeight.SemiBold)) { append(FamilyText.locationTitle) }; append(" " + FamilyText.locationDetail("the group")) },
                style = MaterialTheme.typography.bodyMedium, color = Ink, modifier = Modifier.weight(1f))
        }
        SettingsEyebrow("Create a group")
        OutlinedTextField(name, { name = it.take(FAMILY_NAME_LIMIT + 10) }, Modifier.fillMaxWidth().testTag("family.name.field"), singleLine = true,
            placeholder = { Text("Group name, for example The Smiths") }, shape = RoundedCornerShape(12.dp),
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done))
        ActionError(state, "familyCreate")
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            if (cancellable) SecondaryCapsule("Cancel", { vm.dismissError("familyCreate"); name = ""; close() }, Modifier.weight(1f).testTag("family.create.cancel"))
            PrimaryCapsule(if ("familyCreate" in state.busy) "Creating…" else "Create group", { vm.createFamily(name) { name = ""; close() } },
                Modifier.weight(1f).testTag("family.create.submit"), enabled = FamilyRules.validName(name) != null && "familyCreate" !in state.busy)
        }
    }
}

@Composable private fun FamilySection(vm: AppViewModel, state: AppState, family: Family, shownCode: ShownCode?, setCode: (ShownCode?) -> Unit, back: () -> Unit) {
    var renaming by rememberSaveable(family.id) { mutableStateOf(false) }
    var name by rememberSaveable(family.id) { mutableStateOf(family.name) }
    var confirmLeave by remember { mutableStateOf(false) }
    var confirmDissolve by remember { mutableStateOf(false) }
    val busy = state.busy.any { it.startsWith("family") }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (renaming) {
            OutlinedTextField(name, { name = it.take(FAMILY_NAME_LIMIT + 10) }, Modifier.fillMaxWidth().testTag("family.name.field"), singleLine = true,
                placeholder = { Text("Group name") }, shape = RoundedCornerShape(12.dp), keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done))
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                SecondaryCapsule("Cancel", { renaming = false; vm.dismissError("familyRename") }, Modifier.weight(1f))
                PrimaryCapsule(if ("familyRename" in state.busy) "Saving…" else "Save", { vm.renameFamily(name) { renaming = false } },
                    Modifier.weight(1f).testTag("family.rename.save"), enabled = FamilyRules.validName(name) != null && "familyRename" !in state.busy)
            }
        } else {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FamilyMark(18.dp)
                Text(family.name, style = MaterialTheme.typography.headlineMedium, color = Ink, maxLines = 2, overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f).testTag("family.name"))
                IconButton({ name = family.name; renaming = true }, Modifier.size(44.dp).testTag("family.rename")) {
                    Icon(ImpoIcons.Pencil, "Rename group", Modifier.size(18.dp), tint = LocalImpoColors.current.icon)
                }
            }
            // What a Family is, for the person who was invited into one and never saw the create form.
            Text(FamilyText.about, style = MaterialTheme.typography.bodyMedium, color = Muted, modifier = Modifier.testTag("family.about"))
            if (family.isFamilyOwner) Text(FamilyText.sharedBilling, style = MaterialTheme.typography.bodyMedium, color = Muted)
        }
        ActionError(state, "familyRename", "familyLeave", "familyDissolve", "familyLocationSharing")
    }
    if (FamilyRules.canInvite(family)) InviteSection(vm, state, family, shownCode, setCode)

    val members = state.familyMembers
    Column {
        SettingsEyebrow(FamilyText.people(members.count { !it.isPending }))
        if (!state.familyMembersLoaded && state.errors["familyMembers"] == null) Row(Modifier.fillMaxWidth().padding(vertical = 8.dp), horizontalArrangement = Arrangement.Center) {
            ImpoLoadingIndicator(Modifier.size(20.dp), "Loading members…")
        }
        state.errors["familyMembers"]?.let { ErrorNotice(it, vm::refreshFamilyMembers) }
        Column(Modifier.testTag("family.members")) {
            members.forEachIndexed { index, member ->
                MemberRow(vm, state, family, member, shownCode, setCode)
                if (index < members.lastIndex) HorizontalDivider(color = LocalImpoColors.current.border, thickness = 0.5.dp)
            }
        }
    }

    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        SettingsEyebrow("You in this group")
        SettingsToggle("Share my location", null, family.sharesLocation, "family.shareLocation", enabled = "familyLocationSharing" !in state.busy) { vm.setFamilyLocationSharing(it) }
        Text(if (family.sharesLocation) "Your group sees where you are when you open the group on this phone, and where you went while its Home is open."
            else "Your group can't see where you are. What you shared before stays hidden until you turn this on again.",
            style = MaterialTheme.typography.labelMedium, color = Muted)
    }

    // Leaving and deleting are rare and final: quiet text at the end of the page, never its main button.
    Column(Modifier.padding(top = 18.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
        val destructive = LocalImpoColors.current.destructive
        if (FamilyRules.canLeave(family)) TextButton({ confirmLeave = true }, Modifier.heightIn(min = 44.dp).testTag("family.leave"), enabled = !busy) {
            Text(if ("familyLeave" in state.busy) "Leaving…" else "Leave group", color = destructive)
        }
        if (FamilyRules.canDissolve(family)) {
            TextButton({ confirmDissolve = true }, Modifier.heightIn(min = 44.dp).testTag("family.dissolve"), enabled = !busy) {
                Text(if ("familyDissolve" in state.busy) "Deleting…" else "Delete group", color = destructive)
            }
            Text(FamilyText.deleteHint, style = MaterialTheme.typography.labelMedium, color = Muted, modifier = Modifier.padding(horizontal = 12.dp))
        }
    }
    val destructive = LocalImpoColors.current.destructive
    if (confirmLeave) AlertDialog(onDismissRequest = { confirmLeave = false }, title = { Text(FamilyText.leaveTitle(family.name)) }, text = { Text(FamilyText.leaveWarning) },
        confirmButton = { TextButton({ confirmLeave = false; vm.leaveFamily(back) }, Modifier.testTag("family.leave.confirm")) { Text("Leave group", color = destructive) } },
        dismissButton = { TextButton({ confirmLeave = false }) { Text("Cancel") } })
    if (confirmDissolve) AlertDialog(onDismissRequest = { confirmDissolve = false }, title = { Text(FamilyText.dissolveTitle) }, text = { Text(FamilyText.dissolveWarning) },
        confirmButton = { TextButton({ confirmDissolve = false; vm.dissolveFamily(back) }, Modifier.testTag("family.dissolve.confirm")) { Text("Delete group", color = destructive) } },
        dismissButton = { TextButton({ confirmDissolve = false }) { Text("Cancel") } })
}

/** Inviting, the first thing on the page for the Family owner: one button, then the one-time code to pass on. */
@Composable private fun InviteSection(vm: AppViewModel, state: AppState, family: Family, shownCode: ShownCode?, setCode: (ShownCode?) -> Unit) {
    val seats = FamilyRules.seatsLeft(state.familyMembers)
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        shownCode?.let { InviteCodeCard(it.code, state.profile.displayName, family.name) }
        PrimaryCapsule(when {
            "familyInvite" in state.busy -> "Making a code…"
            shownCode == null -> "Invite someone"
            else -> "Invite another person"
        }, { vm.createFamilyInvite { made -> setCode(made.code?.let { ShownCode(made.member.id, it) }) } }, Modifier.testTag("family.invite.send"),
            enabled = "familyInvite" !in state.busy && (seats > 0 || !state.familyMembersLoaded), icon = ImpoIcons.Plus)
        ActionError(state, "familyInvite")
        Text(if (state.familyMembersLoaded && seats == 0) "A group can have up to 10 members and invites." else FamilyText.inviteHint,
            style = MaterialTheme.typography.labelMedium, color = Muted)
    }
}

/** The code of a new invite, with Share (any app) and Copy. It is shown once. */
@Composable internal fun InviteCodeCard(code: InviteCode, from: String, family: String) {
    val context = LocalContext.current
    var copied by remember(code) { mutableStateOf(false) }
    val expires = familyDate(code.expiresAt)
    PaperCard(Modifier.testTag("family.invite.codeCard")) {
        Text("Send this code to the person you invite", style = MaterialTheme.typography.bodyMedium, color = Muted)
        SelectionContainer {
            Text(code.value, style = MaterialTheme.typography.headlineLarge.copy(fontFamily = FontFamily.Monospace, fontWeight = FontWeight.SemiBold),
                color = Ink, modifier = Modifier.testTag("family.invite.code").semantics { contentDescription = code.value.toList().joinToString(" ") })
        }
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            PrimaryCapsule("Share invite", {
                val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, FamilyText.inviteMessage(from, family, code.value, expires))
                context.startActivity(Intent.createChooser(send, "Share invite"))
            }, Modifier.weight(1f).testTag("family.invite.share"), icon = ImpoIcons.Share)
            SecondaryCapsule(if (copied) "Copied" else "Copy code", {
                (context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText("Invite code", code.value))
                copied = true
            }, Modifier.weight(1f).testTag("family.invite.copy"))
        }
        Text(listOfNotNull(expires?.let { "Works once, until $it." }, FamilyText.codeShownOnce).joinToString(" "),
            style = MaterialTheme.typography.labelMedium, color = Muted)
    }
}

@Composable private fun MemberRow(vm: AppViewModel, state: AppState, family: Family, member: FamilyMember, shownCode: ShownCode?, setCode: (ShownCode?) -> Unit) {
    var confirm by remember { mutableStateOf(false) }
    var options by remember { mutableStateOf(false) }
    val area = "familyMembers.${member.id}"
    val busy = area in state.busy
    Row(Modifier.fillMaxWidth().heightIn(min = 60.dp).padding(vertical = 8.dp).testTag("family.member.${member.id}"),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        PersonAvatar(member.displayName, member.person?.imageUrl, 36.dp, pending = member.isPending)
        Column(Modifier.weight(1f).semantics(mergeDescendants = true) { }) {
            Text(member.displayName + if (member.person?.self == true) " (you)" else "", style = MaterialTheme.typography.titleMedium, color = Ink, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(if (member.isPending) familyDate(member.expiresAt)?.let(FamilyText::expires) ?: member.detail else member.detail,
                style = MaterialTheme.typography.labelMedium, color = Muted, maxLines = 1)
        }
        if (member.isPending && FamilyRules.canInvite(family)) Box {
            TextButton({ options = true }, Modifier.heightIn(min = 44.dp).testTag("family.member.options").semantics { contentDescription = "Options for this invite" }, enabled = !busy) {
                Text("Options", color = Muted)
            }
            DropdownMenu(options, { options = false }) {
                DropdownMenuItem({ Text("New code") }, { options = false; vm.newInviteCode(member) { setCode(ShownCode(member.id, it)) } })
                DropdownMenuItem({ Text("Cancel invite", color = LocalImpoColors.current.destructive) }, { options = false; confirm = true })
            }
        } else if (FamilyRules.canRemove(member, family)) TextButton({ confirm = true }, Modifier.heightIn(min = 44.dp).testTag("family.member.remove.${member.id}")
            .semantics { contentDescription = if (member.isPending) "Cancel invite to ${member.displayName}" else "Remove ${member.displayName}" }, enabled = !busy) {
            // A word, not ✕: beside a person ✕ reads as "close".
            Text(if (member.isPending) "Cancel invite" else "Remove", color = Muted)
        }
    }
    state.errors[area]?.let { Text(it, color = Apricot, style = MaterialTheme.typography.labelMedium) }
    if (confirm) AlertDialog(onDismissRequest = { confirm = false }, title = { Text(FamilyText.removeTitle(member)) },
        text = if (member.isPending) null else ({ Text(FamilyText.removeWarning) }),
        confirmButton = { TextButton({ confirm = false; vm.removeFamilyMember(member) { if (shownCode?.memberId == member.id) setCode(null) } }) {
            Text(if (member.isPending) "Cancel invite" else "Remove from group", color = LocalImpoColors.current.destructive) } },
        dismissButton = { TextButton({ confirm = false }) { Text("Keep") } })
}

@Composable private fun InvitesSection(vm: AppViewModel, state: AppState) {
    val mayJoin = FamilyRules.mayJoin(state.family != null, state.familyCanCreate)
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        SettingsEyebrow("Invites")
        state.familyInvites.forEach { invite ->
            val area = "familyInvites.${invite.id}"
            PaperCard(Modifier.testTag("family.invite.${invite.id}")) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    PersonAvatar(invite.from.displayName, invite.from.imageUrl, 36.dp)
                    Text(FamilyText.invitedBy(invite), style = MaterialTheme.typography.bodyLarge, color = Ink, modifier = Modifier.weight(1f))
                }
                if (!mayJoin) Text("Leave your current group before you join another.", style = MaterialTheme.typography.labelMedium, color = Muted)
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    SecondaryCapsule("Decline", { vm.declineFamilyInvite(invite) }, Modifier.weight(1f).testTag("family.invite.decline"), enabled = area !in state.busy)
                    PrimaryCapsule(if (area in state.busy) "Joining…" else "Accept", { vm.acceptFamilyInvite(invite) { } }, Modifier.weight(1f).testTag("family.invite.accept"),
                        enabled = mayJoin && area !in state.busy)
                }
                state.errors[area]?.let { Text(it, color = Apricot, style = MaterialTheme.typography.labelMedium) }
            }
        }
    }
}

/** Someone who got a code (in a message, from the person who invited them) enters it here. */
@Composable private fun CodeEntry(vm: AppViewModel) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        SettingsEyebrow("Have an invite code?")
        SecondaryCapsule("Enter an invite code", { vm.startFamilyJoin() }, Modifier.testTag("family.join.code"))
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
        IconButton(onClick = vm::dismissContextNotice, modifier = Modifier.size(44.dp)) { Icon(ImpoIcons.X, "Dismiss", Modifier.size(16.dp), tint = QuietIcon) }
    }
}

/** "Move to Family" on a Personal gadget the person owns: it stays paired and becomes the Family's. */
@Composable internal fun MoveGadgetToFamily(vm: AppViewModel, state: AppState, gadget: Gadget, moved: () -> Unit) {
    val family = state.contexts.firstOrNull { it.isFamily } ?: return
    if (!state.familyVisible || state.activeFamily != null || gadget.isMember) return
    var confirm by remember { mutableStateOf(false) }
    val area = "gadgetMove.${gadget.pairingId}"
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        SecondaryCapsule(if (area in state.busy) "Moving…" else "Move to ${family.title}", { confirm = true }, Modifier.testTag("gadget.moveToFamily"),
            enabled = area !in state.busy, icon = ImpoIcons.Users)
        state.errors[area]?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
    }
    if (confirm) AlertDialog(onDismissRequest = { confirm = false }, title = { Text(FamilyText.moveGadgetTitle(gadget.name, family.title)) },
        text = { Text(FamilyText.moveGadgetWarning) },
        confirmButton = { TextButton(onClick = { confirm = false; vm.moveGadgetToFamily(gadget, moved) }, modifier = Modifier.testTag("gadget.moveToFamily.confirm")) { Text("Move") } },
        dismissButton = { TextButton(onClick = { confirm = false }) { Text("Cancel") } })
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
        Text("Waiting from ${stranded.name.trim().ifEmpty { "your group" }}", style = MaterialTheme.typography.titleMedium, color = Ink)
        Text(stranded.summary + " " + stranded.keptNote, style = MaterialTheme.typography.labelMedium, color = Muted)
        state.errors[area]?.let { Text(it, color = Apricot, style = MaterialTheme.typography.labelMedium) }
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            SecondaryCapsule("Delete", { confirm = true }, Modifier.weight(1f).testTag("family.stranded.delete"), enabled = area !in state.busy)
            PrimaryCapsule(if (area in state.busy) "Retrying…" else "Retry", { vm.retryStrandedFamily(stranded) }, Modifier.weight(1f).testTag("family.stranded.retry"), enabled = area !in state.busy)
        }
    }
    if (confirm) AlertDialog(onDismissRequest = { confirm = false }, title = { Text("Delete waiting items from ${stranded.name.trim().ifEmpty { "your group" }}?") },
        text = { Text(stranded.deleteDetail) },
        confirmButton = { TextButton(onClick = { confirm = false; vm.deleteStrandedFamily(stranded) }, modifier = Modifier.testTag("stranded.delete.confirm")) {
            Text("Delete", color = colors.destructive) } },
        dismissButton = { TextButton(onClick = { confirm = false }) { Text("Cancel") } })
}

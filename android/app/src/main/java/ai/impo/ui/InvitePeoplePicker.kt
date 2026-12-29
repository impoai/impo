package ai.impo.ui

import ai.impo.R
import ai.impo.appQuantity
import ai.impo.appString
import ai.impo.client.AccountChangedException
import ai.impo.client.Family
import ai.impo.client.ProtocolJson
import ai.impo.data.AppState
import ai.impo.data.AppViewModel
import ai.impo.data.PhoneNumbers
import ai.impo.data.mayInvite
import ai.impo.familyError
import ai.impo.interfaceLocale
import ai.impo.nativebridge.InviteContacts
import android.Manifest
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString

internal val InviteSelectionSaver = Saver<List<InviteCandidate>, String>(
    save = { ProtocolJson.encodeToString(it) },
    restore = { runCatching { ProtocolJson.decodeFromString<List<InviteCandidate>>(it) }.getOrNull() },
)

private enum class InviteRowState { Invited, Unusable }

@Composable internal fun InvitePeoplePicker(vm: AppViewModel, state: AppState, group: Family, working: Boolean, onWorking: (Boolean) -> Unit,
    modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val deviceRegion = LocalConfiguration.current.locales[0]?.country
    val contactsRegion = remember(deviceRegion) { PersonInviteInput.region(deviceRegion, interfaceLocale()) }
    var selection by rememberSaveable(stateSaver = InviteSelectionSaver) { mutableStateOf(emptyList<InviteCandidate>()) }
    var query by rememberSaveable { mutableStateOf("") }
    var region by rememberSaveable { mutableStateOf(contactsRegion) }
    var showsAllKnown by rememberSaveable { mutableStateOf(false) }
    var showsAllContacts by rememberSaveable { mutableStateOf(false) }
    var choosingCountry by remember { mutableStateOf(false) }
    var explaining by remember { mutableStateOf(false) }
    var choosingMethod by remember { mutableStateOf<DeviceContact?>(null) }
    var outcomes by remember { mutableStateOf<List<InviteOutcome>?>(null) }
    var notice by remember { mutableStateOf<String?>(null) }
    var access by remember { mutableStateOf(InviteContacts.access(context)) }
    var contacts by remember { mutableStateOf<List<DeviceContact>>(emptyList()) }
    var contactsLoaded by remember { mutableStateOf(false) }
    val knownShown by vm.knownPeople.collectAsStateWithLifecycle()
    val knownPeople = knownShown?.takeIf { it.account == state.account?.id }?.people.orEmpty()

    val places = InvitePicking.places(group, state)
    val activeMembers = InvitePicking.activeMembers(group, state)
    val pendingPeople = InvitePicking.pendingPeople(group, state)
    val typed = InvitePicking.typed(query, region)
    val known = InvitePicking.known(knownPeople, activeMembers, query)
    val matching = contacts.filter { it.matches(query) }
    val searching = query.isNotBlank()

    fun refreshContacts() {
        access = InviteContacts.access(context)
        if (access != InviteContacts.Access.Full) { contacts = emptyList(); contactsLoaded = true; return }
        scope.launch {
            val read = withContext(Dispatchers.IO) { InviteContacts.read(context, contactsRegion) }
            contacts = read
            contactsLoaded = true
        }
    }

    fun add(candidate: InviteCandidate) {
        val next = InvitePicking.add(selection, candidate, places, activeMembers)
        selection = next.selection
        next.notice?.let { notice = it }
    }

    fun toggle(candidate: InviteCandidate) {
        val next = InvitePicking.toggle(selection, candidate, places, activeMembers)
        selection = next.selection
        next.notice?.let { notice = it }
    }

    fun tapContact(contact: DeviceContact) {
        if (InvitePicking.selectedContact(selection, contact)) { selection = InvitePicking.withoutContact(selection, contact); return }
        if (contact.needsChoice) choosingMethod = contact
        else contact.preferred?.method?.let { add(contact.candidate(it)) }
    }

    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        InviteContacts.markAsked(context)
        refreshContacts()
    }
    val pickPhone = rememberLauncherForActivityResult(InviteContacts.PickPhone) { uri ->
        uri ?: return@rememberLauncherForActivityResult
        scope.launch {
            val picked = withContext(Dispatchers.IO) { InviteContacts.picked(context, uri, contactsRegion) } ?: return@launch
            val next = InvitePicking.pickedOnce(selection, listOf(picked), places, activeMembers)
            selection = next.selection
            next.notice?.let { notice = it }
        }
    }

    fun requestAccess() = permission.launch(Manifest.permission.READ_CONTACTS)
    fun pickOnce() { try { pickPhone.launch(Unit) } catch (_: ActivityNotFoundException) { } }
    fun startContacts() { if (InviteContacts.explained(context)) requestAccess() else explaining = true }

    fun submit() {
        if (selection.isEmpty() || working) return
        onWorking(true)
        notice = null
        val chosen = selection
        scope.launch {
            val results = try { sendPickedInvites(vm, group, chosen) } finally { onWorking(false) }
            if (results.isEmpty()) notice = appString(R.string.invite_couldnt_send) else outcomes = results
        }
    }

    LaunchedEffect(state.account?.requestScope) { vm.loadKnownPeople() }
    OnResume { refreshContacts() }

    val textInvite = rememberTextInvite(vm, state, group)
    val shown = outcomes
    if (shown != null) {
        InviteOutcomesPage(vm, state, group, shown, modifier) { outcomes = null; selection = emptyList() }
    } else Column(modifier) {
        LazyColumn(Modifier.weight(1f).fillMaxWidth().testTag("invite.picker"), contentPadding = PaddingValues(start = 20.dp, end = 20.dp, top = 8.dp, bottom = 16.dp)) {
            item(key = "places") {
                Text(if (places == 0) appString(R.string.invite_group_full) else appQuantity(R.plurals.invite_places_left, places, places),
                    style = MaterialTheme.typography.labelMedium, color = if (places == 0) LocalImpoColors.current.destructive else Muted,
                    modifier = Modifier.padding(bottom = 12.dp).testTag("invite.picker.places"))
            }
            item(key = "search") {
                InviteSearchField(query, region, onQuery = { query = it.take(254); notice = null }, chooseCountry = { choosingCountry = true },
                    submit = { typed?.let { add(it); query = "" } })
            }
            notice?.let { text -> item(key = "notice") { Box(Modifier.padding(top = 12.dp).testTag("invite.picker.notice")) { StatusLine(text, attention = true) } } }
            typed?.let { candidate ->
                item(key = "typed") {
                    InviteEntryRow(ImpoIcons.Plus, appString(R.string.invite_typed, candidate.name), appString(R.string.invite_typed_detail),
                        Modifier.padding(top = 12.dp).testTag("invite.picker.typed"), chevron = false) { add(candidate); query = "" }
                }
            }
            item(key = "message") {
                val phone = InviteText.recipient(typed, query, selection)
                val detail = when {
                    !textInvite.canText -> appString(R.string.group_invite_share_detail)
                    phone != null -> PhoneNumbers.display(phone)
                    else -> appString(R.string.group_invite_choose_recipient)
                }
                InviteEntryRow(if (textInvite.canText) ImpoIcons.MessageCircle else ImpoIcons.Share, textInvite.label, detail,
                    Modifier.padding(top = 12.dp).testTag("invite.picker.text"), enabled = !working && !textInvite.working && textInvite.allowed) {
                    textInvite.send(phone)
                }
            }
            if (known.isNotEmpty()) {
                val knownRows = InvitePicking.shown(known, showsAllKnown || searching, InvitePicking.KNOWN_SHOWN)
                item(key = "known") { SettingsEyebrow(appString(R.string.invite_people_you_know)) }
                groupedRows(knownRows, { "known:" + it.id }, more = known.size.takeIf { knownRows.size < it }, moreTag = "invite.picker.known.all",
                    showAll = { showsAllKnown = true }) { person ->
                    val candidate = InviteCandidate.Known(person)
                    val selected = selection.any { it.id == candidate.id }
                    InviteCandidateRow(candidate.name, candidate.detail, person.person.imageUrl, null, selected, !selected && selection.size >= places,
                        if (person.id in pendingPeople) InviteRowState.Invited else null, "invite.picker.person.${person.id}") { toggle(candidate) }
                }
            }
            if (!InvitePicking.hidesContacts(query, access == InviteContacts.Access.Full, matching.size)) {
                item(key = "contacts") { SettingsEyebrow(appString(R.string.common_contacts)) }
                when (access) {
                    InviteContacts.Access.NotAsked -> item(key = "contacts.start") {
                        InviteEntryRow(ImpoIcons.Users, appString(R.string.invite_choose_from_contacts), appString(R.string.invite_contacts_stay),
                            Modifier.testTag("invite.picker.contacts.start"), onClick = ::startContacts)
                    }
                    InviteContacts.Access.Denied -> item(key = "contacts.denied") {
                        Column(Modifier.fillMaxWidth().invitePaper().padding(16.dp).testTag("invite.picker.contacts.denied"), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                            Text(appString(R.string.invite_contacts_denied), style = MaterialTheme.typography.bodyMedium, color = Muted)
                            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                                SecondaryCapsule(appString(R.string.invite_choose_once), ::pickOnce, Modifier.testTag("invite.picker.contacts.once"), fill = false)
                                SecondaryCapsule(appString(R.string.group_location_open_settings), { openInviteSettings(context) },
                                    Modifier.testTag("invite.picker.contacts.settings"), fill = false)
                            }
                        }
                    }
                    InviteContacts.Access.Full -> {
                        val contactRows = InvitePicking.shown(matching, showsAllContacts, InvitePicking.CONTACTS_SHOWN)
                        if (contactsLoaded && contacts.isEmpty()) item(key = "contacts.none") {
                            Text(appString(R.string.invite_no_contacts), style = MaterialTheme.typography.bodyMedium, color = Muted,
                                modifier = Modifier.fillMaxWidth().invitePaper().padding(16.dp).testTag("invite.picker.contacts.none"))
                        }
                        groupedRows(contactRows, { "contact:" + it.id }, more = matching.size.takeIf { contactRows.size < it }, moreTag = "invite.picker.contacts.all",
                            showAll = { showsAllContacts = true }) { contact ->
                            val method = contact.preferred?.method
                            val selected = InvitePicking.selectedContact(selection, contact)
                            InviteCandidateRow(contact.name, contact.preferred?.raw, null, contact.thumbnail, selected, !selected && selection.size >= places,
                                if (method == null) InviteRowState.Unusable else null, "invite.picker.contact") { tapContact(contact) }
                        }
                    }
                }
            }
            if (InvitePicking.noOneFound(query, typed, known.size, matching.size)) item(key = "none") {
                Text(appString(R.string.invite_no_one_found), style = MaterialTheme.typography.bodyMedium, color = Muted,
                    modifier = Modifier.padding(top = 12.dp).testTag("invite.picker.none"))
            }
        }
        InviteBottomBar(selection.size, when {
            working -> appString(R.string.invite_inviting)
            selection.isEmpty() -> appString(R.string.invite_send)
            else -> appString(R.string.invite_send_count, selection.size)
        }, enabled = !working && selection.isNotEmpty() && state.mayInvite(group.id), submit = ::submit)
    }

    if (explaining) ContactsExplainSheet(
        onContinue = { explaining = false; InviteContacts.markExplained(context); requestAccess() },
        onOnce = { explaining = false; InviteContacts.markExplained(context); pickOnce() },
        onLater = { explaining = false })
    if (choosingCountry) CountryPicker(region, { region = it; choosingCountry = false; notice = null }) { choosingCountry = false }
    choosingMethod?.let { contact ->
        AlertDialog(onDismissRequest = { choosingMethod = null }, title = { Text(appString(R.string.invite_which_number)) },
            text = {
                Column {
                    contact.phones.forEach { phone ->
                        TextButton({ choosingMethod = null; phone.method?.let { add(contact.candidate(it)) } },
                            Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("invite.picker.method")) {
                            Text(listOfNotNull(phone.label, phone.raw).joinToString(" · "), color = Forest, modifier = Modifier.fillMaxWidth())
                        }
                    }
                }
            },
            confirmButton = {},
            dismissButton = { TextButton({ choosingMethod = null }) { Text(appString(R.string.common_cancel)) } })
    }
}

private fun <T> LazyListScope.groupedRows(rows: List<T>, key: (T) -> String, more: Int?, moreTag: String, showAll: () -> Unit, row: @Composable (T) -> Unit) {
    val count = rows.size + if (more != null) 1 else 0
    itemsIndexed(rows, key = { _, item -> key(item) }) { index, item ->
        Column(Modifier.fillMaxWidth().clip(groupShape(index, count)).background(RaisedPaper)) {
            row(item)
            if (index < count - 1) HorizontalDivider(Modifier.padding(start = if (index < rows.size - 1) 84.dp else 0.dp), color = Border, thickness = .5.dp)
        }
    }
    if (more != null) item(key = moreTag) {
        TextButton(showAll, Modifier.fillMaxWidth().clip(groupShape(count - 1, count)).background(RaisedPaper).heightIn(min = 44.dp).testTag(moreTag)) {
            Text(appString(R.string.invite_show_all, more), style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold), color = Forest)
        }
    }
}

private fun groupShape(index: Int, count: Int): Shape {
    val top = if (index == 0) 16.dp else 0.dp
    val bottom = if (index == count - 1) 16.dp else 0.dp
    return RoundedCornerShape(topStart = top, topEnd = top, bottomStart = bottom, bottomEnd = bottom)
}

@Composable internal fun Modifier.invitePaper(): Modifier {
    val shape = RoundedCornerShape(16.dp)
    return clip(shape).background(RaisedPaper, shape)
}

@Composable private fun InviteSearchField(query: String, region: String, onQuery: (String) -> Unit, chooseCountry: () -> Unit, submit: () -> Unit) {
    val colors = LocalImpoColors.current
    val country = remember(region) { PhoneNumbers.country(region, interfaceLocale()) }
    val interaction = remember { MutableInteractionSource() }
    val focused by interaction.collectIsFocusedAsState()
    val placeholder = appString(R.string.invite_search)
    Surface(shape = RoundedCornerShape(12.dp), color = colors.raisedPaper,
        border = BorderStroke(1.dp, if (focused) colors.forest.copy(alpha = .6f) else colors.borderStrong)) {
        Row(Modifier.fillMaxWidth().heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
            if (PersonInviteInput.showsCountry(query) && query.isNotEmpty()) {
                Row(Modifier.clickable(onClick = chooseCountry).heightIn(min = 48.dp).padding(start = 12.dp, end = 12.dp).testTag("invite.picker.country"),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(country.flag, fontSize = 20.sp)
                    Text("+${country.dialCode}", style = MaterialTheme.typography.bodyLarge.copy(fontFeatureSettings = "tnum"), color = Ink)
                    Icon(ImpoIcons.ChevronDown, appString(R.string.phone_sign_in_section_choose_country_1_s, country.name), Modifier.size(14.dp), tint = QuietIcon)
                }
                VerticalDivider(Modifier.height(24.dp), color = colors.borderStrong)
            } else Icon(ImpoIcons.Search, null, Modifier.padding(start = 12.dp).size(18.dp), tint = colors.icon)
            Box(Modifier.weight(1f).padding(horizontal = 12.dp), contentAlignment = Alignment.CenterStart) {
                if (query.isEmpty()) Text(placeholder, style = MaterialTheme.typography.bodyLarge, color = Muted.copy(alpha = .7f), maxLines = 1)
                BasicTextField(query, onQuery, Modifier.fillMaxWidth().semantics { contentDescription = placeholder }.testTag("invite.picker.search"),
                    singleLine = true, interactionSource = interaction, textStyle = MaterialTheme.typography.bodyLarge.copy(color = Ink),
                    cursorBrush = SolidColor(colors.forest),
                    keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.None, autoCorrectEnabled = false,
                        keyboardType = KeyboardType.Text, imeAction = ImeAction.Done),
                    keyboardActions = KeyboardActions(onDone = { submit() }))
            }
        }
    }
}

@Composable internal fun InviteEntryRow(icon: androidx.compose.ui.graphics.vector.ImageVector, title: String, detail: String, modifier: Modifier = Modifier,
    chevron: Boolean = true, enabled: Boolean = true, onClick: () -> Unit) {
    Row(modifier.fillMaxWidth().invitePaper().clickable(enabled = enabled, role = Role.Button, onClick = onClick).padding(horizontal = 16.dp, vertical = 8.dp).heightIn(min = 48.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Box(Modifier.size(36.dp).clip(CircleShape).background(Sage), contentAlignment = Alignment.Center) {
            Icon(icon, null, Modifier.size(18.dp), tint = Forest)
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium, color = Ink)
            Text(detail, style = MaterialTheme.typography.labelMedium, color = Muted)
        }
        if (chevron) Icon(ImpoIcons.ChevronRight, null, Modifier.size(16.dp), tint = QuietIcon)
    }
}

@Composable private fun InviteCandidateRow(name: String, detail: String?, imageUrl: String?, thumbnail: String?, selected: Boolean, full: Boolean,
    rowState: InviteRowState?, tag: String, onClick: () -> Unit) {
    val colors = LocalImpoColors.current
    Row(Modifier.fillMaxWidth().toggleable(selected, enabled = rowState == null && !full, role = Role.Checkbox) { onClick() }
        .heightIn(min = 56.dp).padding(horizontal = 16.dp, vertical = 8.dp).testTag(tag),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        if (rowState == null) Icon(if (selected) ImpoIcons.SquareCheck else ImpoIcons.Square, null, Modifier.size(20.dp),
            tint = if (selected) colors.forest else if (full) colors.icon.copy(alpha = .4f) else colors.icon)
        else Spacer(Modifier.size(20.dp))
        InviteAvatar(name, imageUrl, thumbnail, 36.dp)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(name, style = MaterialTheme.typography.titleMedium, color = Ink, maxLines = 1, overflow = TextOverflow.Ellipsis)
            (if (rowState == InviteRowState.Unusable) appString(R.string.invite_unusable_number) else detail)?.let {
                Text(it, style = MaterialTheme.typography.labelMedium, color = Muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
        if (rowState == InviteRowState.Invited) Row(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(ImpoIcons.Check, null, Modifier.size(14.dp), tint = Muted)
            Text(appString(R.string.invite_people_invited), style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold), color = Muted)
        }
    }
}

@Composable internal fun InviteAvatar(name: String, imageUrl: String?, thumbnail: String?, size: Dp) {
    val context = LocalContext.current
    val picture by produceState<Bitmap?>(null, thumbnail) {
        value = thumbnail?.let { withContext(Dispatchers.IO) { InviteContacts.thumbnail(context, it) } }
    }
    val drawn = picture
    if (drawn != null) Image(remember(drawn) { drawn.asImageBitmap() }, null, Modifier.size(size).clip(CircleShape).clearAndSetSemantics { },
        contentScale = ContentScale.Crop)
    else PersonAvatar(name, imageUrl, size)
}

@Composable private fun InviteBottomBar(chosen: Int, primary: String, enabled: Boolean, submit: () -> Unit) {
    Column(Modifier.fillMaxWidth().background(Paper.copy(alpha = .96f))) {
        HorizontalDivider(color = Border, thickness = .5.dp)
        Row(Modifier.fillMaxWidth().padding(start = 20.dp, end = 20.dp, top = 8.dp, bottom = 12.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(if (chosen == 0) appString(R.string.invite_none_chosen) else appString(R.string.invite_chosen, chosen),
                    style = MaterialTheme.typography.titleMedium, color = Ink, modifier = Modifier.testTag("invite.picker.chosen"))
                Text(appString(R.string.invite_join_after_accept), style = MaterialTheme.typography.labelMedium, color = Muted)
            }
            PrimaryCapsule(primary, submit, Modifier.widthIn(max = 180.dp).testTag("invite.picker.submit"), enabled = enabled)
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable internal fun ContactsExplainSheet(onContinue: () -> Unit, onOnce: () -> Unit, onLater: () -> Unit) {
    ModalBottomSheet(onDismissRequest = onLater, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = Paper, contentColor = Ink, modifier = Modifier.testTag("invite.contacts.explain")) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(start = 20.dp, end = 20.dp, top = 12.dp, bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)) {
            Text(appString(R.string.invite_choose_from_contacts), style = MaterialTheme.typography.titleLarge, color = Ink, modifier = Modifier.semantics { heading() })
            Text(appString(R.string.invite_contacts_explain), style = MaterialTheme.typography.bodyLarge, color = Ink)
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                ExplainLine(1, appString(R.string.invite_contacts_stay))
                ExplainLine(2, appString(R.string.invite_contacts_sent_only))
                ExplainLine(3, appString(R.string.invite_contacts_never))
            }
            Spacer(Modifier.height(8.dp))
            PrimaryCapsule(appString(R.string.common_continue), onContinue, Modifier.testTag("invite.contacts.continue"))
            SecondaryCapsule(appString(R.string.invite_choose_once), onOnce, Modifier.testTag("invite.contacts.once"))
            QuietCapsule(appString(R.string.common_not_now), onLater, Modifier.testTag("invite.contacts.later"))
        }
    }
}

@Composable private fun ExplainLine(number: Int, text: String) {
    Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.Top) {
        Box(Modifier.size(24.dp).clip(CircleShape).background(Sage).clearAndSetSemantics { }, contentAlignment = Alignment.Center) {
            Text(ai.impo.interfaceInteger(number), style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold), color = Forest)
        }
        Text(text, style = MaterialTheme.typography.bodyMedium, color = Muted, modifier = Modifier.weight(1f))
    }
}

@Composable internal fun InviteOutcomesPage(vm: AppViewModel, state: AppState, group: Family, outcomes: List<InviteOutcome>, modifier: Modifier = Modifier,
    done: () -> Unit) {
    Column(modifier.verticalScroll(rememberScrollState()).padding(start = 20.dp, end = 20.dp, top = 8.dp, bottom = 28.dp).testTag("invite.results"),
        verticalArrangement = Arrangement.spacedBy(16.dp)) {
        Text(appString(R.string.invite_results_title), style = MaterialTheme.typography.titleLarge, color = Ink, modifier = Modifier.semantics { heading() })
        InviteOutcomeList(vm, state, group, outcomes)
        PrimaryCapsule(appString(R.string.common_done), done, Modifier.testTag("invite.results.done"))
    }
}

@Composable internal fun InviteOutcomeList(vm: AppViewModel, state: AppState, group: Family, initial: List<InviteOutcome>, modifier: Modifier = Modifier) {
    val scope = rememberCoroutineScope()
    var outcomes by remember(initial) { mutableStateOf(initial) }
    var busy by remember { mutableStateOf<String?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    val textInvite = rememberTextInvite(vm, state, group)

    fun update(outcome: InviteOutcome, result: InviteOutcome.Result) {
        outcomes = outcomes.map { if (it.id == outcome.id) it.copy(result = result) else it }
    }

    fun withdraw(outcome: InviteOutcome, memberId: String) {
        busy = outcome.id
        error = null
        scope.launch {
            try { vm.withdrawFamilyInvite(group.id, memberId); update(outcome, InviteOutcome.Result.Withdrawn) }
            catch (_: AccountChangedException) { }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (failure: Exception) { error = familyError(failure, state.personalSetUp) }
            finally { busy = null }
        }
    }

    fun retry(outcome: InviteOutcome) {
        busy = outcome.id
        error = null
        scope.launch {
            val fresh = try { sendPickedInvites(vm, group, listOf(outcome.candidate)) } finally { busy = null }
            fresh.firstOrNull()?.let { first -> outcomes = outcomes.map { if (it.id == outcome.id) first else it } }
        }
    }

    val invited = outcomes.filter { it.section == InviteOutcomeSection.Invited }
    val needsText = outcomes.filter { it.section == InviteOutcomeSection.NeedsText }
    val failed = outcomes.filter { it.section == InviteOutcomeSection.NotSent }

    @Composable fun section(title: String, rows: List<InviteOutcome>, tag: String) {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Eyebrow(title)
            Column(Modifier.fillMaxWidth().invitePaper().testTag(tag)) {
                rows.forEachIndexed { index, outcome ->
                    OutcomeRow(outcome, busy, textInvite, undo = { id -> withdraw(outcome, id) }, retry = { retry(outcome) })
                    if (index < rows.lastIndex) HorizontalDivider(Modifier.padding(start = 60.dp), color = Border, thickness = .5.dp)
                }
            }
        }
    }

    Column(modifier, verticalArrangement = Arrangement.spacedBy(16.dp)) {
        if (invited.isNotEmpty()) section(appString(R.string.invite_people_invited), invited, "invite.results.invited")
        if (needsText.isNotEmpty()) {
            section(appString(R.string.invite_not_on_impo_yet), needsText, "invite.results.text")
            if (needsText.size > 1) Text(appString(R.string.invite_results_next, needsText.first().candidate.name),
                style = MaterialTheme.typography.labelMedium, color = Muted)
        }
        if (failed.isNotEmpty()) section(appString(R.string.invite_results_not_sent), failed, "invite.results.failed")
        error?.let { StatusLine(it, attention = true) }
    }
}

@Composable private fun OutcomeRow(outcome: InviteOutcome, busy: String?, invite: TextInviteAction, undo: (String) -> Unit, retry: () -> Unit) {
    Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp).testTag("invite.result"),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        PersonAvatar(outcome.candidate.name, outcome.candidate.imageUrl, 32.dp)
        Column(Modifier.weight(1f).semantics(mergeDescendants = true) { }, verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(outcome.candidate.name, style = MaterialTheme.typography.titleMedium, color = Ink, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(outcome.detail, style = MaterialTheme.typography.labelMedium, color = if (outcome.isProblem) LocalImpoColors.current.destructive else Muted)
        }
        if (busy == outcome.id) ImpoLoadingIndicator(Modifier.size(20.dp))
        else when (outcome.result) {
            InviteOutcome.Result.Invited, is InviteOutcome.Result.EmailSent, InviteOutcome.Result.TextSent, is InviteOutcome.Result.NeedsText ->
                Column(horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    if (invite.allowed) SmallCapsule(invite.label, filled = true, enabled = busy == null && !invite.working,
                        tag = "invite.result.text") { invite.send(outcome.phone) }
                    outcome.memberId?.let { id -> SmallCapsule(appString(R.string.invite_undo), filled = false, enabled = busy == null && !invite.working,
                        tag = "invite.result.undo") { undo(id) } }
                }
            is InviteOutcome.Result.Failed -> SmallCapsule(appString(R.string.common_retry), filled = false, enabled = busy == null, tag = "invite.result.retry") { retry() }
            is InviteOutcome.Result.Already, InviteOutcome.Result.Withdrawn -> Unit
        }
    }
}

@Composable internal fun SmallCapsule(label: String, filled: Boolean, enabled: Boolean = true, tag: String? = null, onClick: () -> Unit) {
    val colors = LocalImpoColors.current
    Box(Modifier.heightIn(min = 32.dp).clip(CircleShape).background(if (filled) colors.forest else colors.sage)
        .clickable(enabled = enabled, role = Role.Button, onClick = onClick).padding(horizontal = 12.dp, vertical = 6.dp)
        .then(if (tag != null) Modifier.testTag(tag) else Modifier), contentAlignment = Alignment.Center) {
        Text(label, style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold), color = if (filled) colors.onForest else colors.forest, maxLines = 1)
    }
}

internal class TextInviteAction(val label: String, val canText: Boolean, val allowed: Boolean, val working: Boolean, val send: (String?) -> Unit)

@Composable internal fun rememberTextInvite(vm: AppViewModel, state: AppState, group: Family): TextInviteAction {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val canText = remember(context) { PersonInviteInput.canSendText(context) }
    var working by remember(state.account?.requestScope, group.id) { mutableStateOf(false) }
    val label = when {
        working -> appString(R.string.forward_opening)
        canText -> appString(R.string.group_invite_person_send_a_text)
        else -> appString(R.string.group_invite_share_invite)
    }
    val current = state.family?.takeIf { it.id == group.id } ?: group
    val allowed = state.mayInvite(group.id) && current.members <= current.memberLimit
    return TextInviteAction(label, canText, allowed, working) { phone ->
        if (allowed && !working) {
            working = true
            scope.launch {
                try {
                    val code = reusableInviteCode(vm, state, group.id)
                    if (!openInviteText(context, phone, InviteText.short(group.name, code))) {
                        android.widget.Toast.makeText(context, appString(R.string.group_invite_couldnt_share_the_invite_please), android.widget.Toast.LENGTH_LONG).show()
                    }
                } catch (_: AccountChangedException) { }
                catch (cancelled: CancellationException) { throw cancelled }
                catch (failure: Exception) {
                    android.widget.Toast.makeText(context, familyError(failure, state.personalSetUp), android.widget.Toast.LENGTH_LONG).show()
                } finally { working = false }
            }
        }
    }
}

@Composable internal fun TextInviteButton(vm: AppViewModel, state: AppState, group: Family, phone: String?) {
    val invite = rememberTextInvite(vm, state, group)
    if (invite.allowed) SmallCapsule(invite.label, filled = true, enabled = !invite.working, tag = "family.pendingInvite.text") { invite.send(phone) }
}

private fun openInviteSettings(context: Context) {
    runCatching { context.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null))) }
}

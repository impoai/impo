package ai.impo.ui

import ai.impo.appQuantity
import ai.impo.appString
import ai.impo.userText
import ai.impo.displayName
import ai.impo.title
import ai.impo.detail
import ai.impo.text
import ai.impo.summary
import androidx.compose.ui.res.stringResource
import ai.impo.R
import android.Manifest
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import ai.impo.client.BriefLocation
import ai.impo.client.CommitmentClosing
import ai.impo.client.ProfileLinks
import ai.impo.client.ProfileResearch
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import ai.impo.client.UserModelEntity
import ai.impo.client.wireTimestamp
import ai.impo.data.AppState
import ai.impo.data.AppViewModel
import ai.impo.nativebridge.BriefCityReader
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import java.time.Instant

/** Settings → Memory: the existing overview and memory list. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable fun AboutYouScreen(vm: AppViewModel, state: AppState, go: (String) -> Unit, back: () -> Unit) {
    val agent = agentReference(state.profile)
    ShowsResource(vm, state.account?.contextScope, "userModel")
    // The overview starts from all memories; notices then keep them current.
    ShowsResource(vm, state.account?.contextScope, "memories", load = false)
    LaunchedEffect(state.account?.contextScope) { vm.refreshMemories(null) }
    val tabs = aboutYouTabs()
    var tab by rememberSaveable { mutableStateOf("overview") }
    val index = tabs.indexOfFirst { it.first == tab }.takeIf { it >= 0 } ?: 0
    Column(Modifier.fillMaxSize()) {
        PageHeader(stringResource(R.string.common_memory), back = back, space = settingsSpaceTitle(state.spaceName))
        // iOS AboutYouView: the muted line, then a segmented picker.
        Column(Modifier.padding(horizontal = 22.dp).padding(top = 4.dp, bottom = 12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(if (state.spaceName != null) stringResource(R.string.group_rules_knowledge) else stringResource(R.string.about_you_what_1_s_understands_about_you, agent), color = Muted, style = MaterialTheme.typography.bodyMedium)
            SegmentedControl(tabs, tabs[index].first, Modifier.testTag("aboutYou.tabs"), tag = { "aboutYou.tab.$it" }) { tab = it }
        }
        Box(Modifier.weight(1f).clipToBounds()) {
            when (tabs[index].first) {
                "overview" -> OverviewTab(vm, state, agent, go)
                "memories" -> MemoriesTab(vm, state, go)
            }
        }
    }
}

/** The user model: what the user is working on, what is still open between them and others, and who matters. */
@Composable private fun OverviewTab(vm: AppViewModel, state: AppState, agent: String, go: (String) -> Unit) {
    val model = state.userModel
    val busy = "userModel" in state.busy
    var confirm by remember { mutableStateOf<Triple<String, String, () -> Unit>?>(null) }
    LazyColumn(Modifier.frostedScrollEdges().fillMaxSize().testTag("aboutYou.overview"), contentPadding = PaddingValues(start = 22.dp, end = 22.dp, top = 8.dp, bottom = 28.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)) {
        // iOS: a field-like row, icon and text leading, rather than a centred capsule.
        item { TellMoreRow(agent, ImpoIcons.Brain, Modifier.testTag("aboutYou.tellMore")) { go("chat") } }
        if (model == null) {
            item { state.errors["userModel"]?.let { LoadFailureCard(it, vm::refreshUserModel) } ?: BusyLine(true) }
            return@LazyColumn
        }
        if (model.isEmpty) {
            item {
                Column(Modifier.padding(top = 14.dp).testTag("about.empty"), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(stringResource(R.string.about_you_nothing_here_yet), style = MaterialTheme.typography.titleLarge)
                    Text(stringResource(R.string.about_you_as_you_talk_with_1, agent), color = Muted, style = MaterialTheme.typography.bodyLarge)
                }
            }
            return@LazyColumn
        }
        item { ErrorNotice(state.errors["userModel"]) }
        item { SettingsEyebrow(stringResource(R.string.about_you_open_commitments)) }
        if (model.open.isEmpty()) item { Text(stringResource(R.string.about_you_nothing_open_1_s_reminds, capitalized(agent)), color = Muted, style = MaterialTheme.typography.bodyMedium) }
        items(model.open, key = { "open.${it.id}" }) { c ->
            Column(Modifier.fillMaxWidth().testTag("commitment.${c.id}"), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(c.heading, style = MaterialTheme.typography.titleMedium, color = Ink)
                Text(c.what, style = MaterialTheme.typography.bodyLarge, color = Ink)
                Text(commitmentDue(c), style = MaterialTheme.typography.labelMedium, color = Muted)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Button(onClick = { vm.closeCommitment(c.id, CommitmentClosing.DONE) }, enabled = !busy, shape = CircleShape,
                        colors = ButtonDefaults.buttonColors(containerColor = Sage, contentColor = Ink), modifier = Modifier.heightIn(min = 48.dp).testTag("commitment.${c.id}.done")) {
                        Icon(ImpoIcons.Check, null, Modifier.size(18.dp)); Spacer(Modifier.width(6.dp)); Text(stringResource(R.string.common_done), style = MaterialTheme.typography.labelLarge)
                    }
                    TextButton(onClick = { vm.closeCommitment(c.id, CommitmentClosing.DROPPED) }, enabled = !busy, modifier = Modifier.heightIn(min = 48.dp).testTag("commitment.${c.id}.dropped"),
                        colors = ButtonDefaults.textButtonColors(contentColor = Ink)) { Text(stringResource(R.string.about_you_wont_happen), style = MaterialTheme.typography.labelLarge) }
                }
                HorizontalDivider(color = Border, modifier = Modifier.padding(top = 4.dp))
            }
        }
        items(model.closed, key = { "closed.${it.id}" }) { c ->
            Row(Modifier.fillMaxWidth().alpha(0.7f).testTag("commitment.${c.id}"), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(androidx.compose.ui.text.buildAnnotatedString {
                    pushStyle(androidx.compose.ui.text.SpanStyle(textDecoration = TextDecoration.LineThrough)); append(c.what); pop()
                    append(commitmentClosedLine(c))
                }, color = Muted, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
                RemoveButton(busy) { confirm = Triple(appString(R.string.about_you_remove_this_commitment_question), appString(R.string.about_you_1_s_will_no_longer, capitalized(agent))) { vm.forgetUserModel(UserModelEntity.COMMITMENT, c.id) } }
            }
        }
        item { SettingsEyebrow(stringResource(R.string.about_you_working_on)) }
        if (model.threads.isEmpty()) item { Text(stringResource(R.string.about_you_nothing_yet), color = Muted, style = MaterialTheme.typography.bodyMedium) }
        items(model.threads, key = { "thread.${it.id}" }) { t ->
            Column(Modifier.fillMaxWidth().testTag("thread.${t.id}"), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(t.title, style = MaterialTheme.typography.titleMedium, color = Ink)
                t.summary?.takeIf { it.isNotBlank() }?.let { Text(it, style = MaterialTheme.typography.bodyLarge, color = Ink) }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(threadActivity(t), style = MaterialTheme.typography.labelMedium, color = Muted, modifier = Modifier.weight(1f))
                    RemoveButton(busy) { confirm = Triple(appString(R.string.about_you_remove_this_question), appString(R.string.about_you_1_s_will_stop_treating, capitalized(agent), t.title)) { vm.forgetUserModel(UserModelEntity.THREAD, t.id) } }
                }
                HorizontalDivider(color = Border)
            }
        }
        item { SettingsEyebrow(stringResource(R.string.about_you_people)) }
        if (model.people.isEmpty()) item { Text(stringResource(R.string.about_you_nobody_yet), color = Muted, style = MaterialTheme.typography.bodyMedium) }
        items(model.people, key = { "person.${it.id}" }) { p ->
            Row(Modifier.fillMaxWidth().testTag("person.${p.id}"), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(p.name, style = MaterialTheme.typography.titleMedium, color = Ink)
                    p.relation?.takeIf { it.isNotBlank() }?.let { Text(it, style = MaterialTheme.typography.labelMedium, color = Muted) }
                }
                RemoveButton(busy) { confirm = Triple(appString(R.string.about_you_remove_1_s_question, p.name), appString(R.string.about_you_1_s_will_forget_who, capitalized(agent), p.name)) { vm.forgetUserModel(UserModelEntity.PERSON, p.id) } }
            }
        }
    }
    confirm?.let { (title, detail, action) -> ConfirmRemoval(title, detail, { confirm = null }, confirmLabel = stringResource(R.string.common_remove)) { action(); confirm = null } }
}

/** "Tell {agent} more about you…" as iOS draws it: a field-like row, icon and text leading. */
@Composable private fun TellMoreRow(agent: String, icon: androidx.compose.ui.graphics.vector.ImageVector, modifier: Modifier = Modifier, onClick: () -> Unit) {
    val colors = LocalImpoColors.current
    Row(modifier.fillMaxWidth().heightIn(min = 48.dp).clip(RoundedCornerShape(16.dp)).background(colors.raisedPaper)
        .border(1.dp, colors.borderStrong, RoundedCornerShape(16.dp)).clickable(onClick = onClick).padding(horizontal = 16.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Icon(icon, null, Modifier.size(18.dp), tint = Ink)
        Text(stringResource(R.string.about_you_tell_1_s_more_about, agent), style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Normal), color = Ink)
    }
}

@Composable private fun RemoveButton(busy: Boolean, onClick: () -> Unit) {
    TextButton(onClick = onClick, enabled = !busy, modifier = Modifier.heightIn(min = 48.dp), colors = ButtonDefaults.textButtonColors(contentColor = Ink)) {
        Icon(ImpoIcons.Trash2, null, Modifier.size(16.dp)); Spacer(Modifier.width(6.dp)); Text(stringResource(R.string.common_remove), style = MaterialTheme.typography.labelMedium.copy(fontSize = 13.sp))
    }
}

/** The memory folders; a folder opens its memories. */
@Composable private fun MemoriesTab(vm: AppViewModel, state: AppState, go: (String) -> Unit) {
    LaunchedEffect(state.account?.contextScope) { vm.refreshMemoryPreviews() }
    val highlights = (state.memoryPages["personal_details"]?.memories.orEmpty().take(2) +
        state.memoryPages["user_preferences"]?.memories.orEmpty().take(2)).distinctBy { it.id }
    val health = state.memoryPages["health"]?.memories.orEmpty().take(3)
    val folders = memoryFolders + state.memorySummary.categories.keys.filter { it != "health" && memoryFolders.none { folder -> folder.first == it } }.map { Triple(it, humanStatus(it), ImpoIcons.Folder) }
    fun items(count: Int) = appQuantity(R.plurals.memory_items, count, count)
    LazyColumn(Modifier.frostedScrollEdges().fillMaxSize().testTag("aboutYou.memories"), contentPadding = PaddingValues(start = 22.dp, end = 22.dp, top = 16.dp, bottom = 28.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
        // iOS AboutYouMemories: the profile card (crown, large title, "View more"), an "All Memories" title, the Health card, then the folders.
        item { PaperCard(Modifier.fillMaxWidth().clip(RoundedCornerShape(22.dp)).clickable { vm.refreshMemories(null); go("memory-category") }) {
            Icon(ImpoIcons.Crown, null, Modifier.size(20.dp), tint = LocalImpoColors.current.forest)
            Text(stringResource(R.string.about_you_what_i_know_about_1, state.profile.displayName.ifBlank { appString(R.string.common_you_in_sentence) }), style = MaterialTheme.typography.headlineMedium)
            if (highlights.isEmpty()) {
                if (state.profile.displayName.isNotBlank()) Text(stringResource(R.string.about_you_name_1_s, state.profile.displayName), color = Muted, style = MaterialTheme.typography.bodyMedium)
                Text(stringResource(R.string.about_you_nothing_yet_chat_with_1, state.profile.agentName), color = Muted, style = MaterialTheme.typography.bodyMedium)
            } else highlights.forEach { MemoryPreview(it.content) }
            Text(stringResource(R.string.about_you_view_more), color = Forest, style = MaterialTheme.typography.bodyLarge)
        } }
        item {
            Text(stringResource(R.string.about_you_all_memories), style = MaterialTheme.typography.headlineMedium,
                modifier = Modifier.padding(horizontal = 8.dp, vertical = 8.dp).semantics { heading() })
        }
        item { PaperCard(Modifier.fillMaxWidth().clip(RoundedCornerShape(22.dp)).clickable { vm.refreshMemories("health"); go("memory-category") }) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(30.dp).clip(RoundedCornerShape(9.dp)).background(Sage), contentAlignment = Alignment.Center) {
                    Icon(ImpoIcons.Heart, null, Modifier.size(14.dp), tint = LocalImpoColors.current.forest)
                }
                Spacer(Modifier.weight(1f))
                Text(items(state.memorySummary.categories["health"] ?: 0), color = Muted, style = MaterialTheme.typography.labelMedium)
            }
            Text(stringResource(R.string.common_health), style = MaterialTheme.typography.headlineMedium)
            if (health.isEmpty()) Text(stringResource(R.string.about_you_allergies_diet_exercise_and_sleep), color = Muted, style = MaterialTheme.typography.bodyMedium)
            else health.forEach { MemoryPreview(it.content) }
        } }
        items(folders.chunked(2)) { row ->
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.height(IntrinsicSize.Min)) {
                row.forEach { (category, title, icon) ->
                    val count = state.memorySummary.categories[category] ?: 0
                    Surface(onClick = { vm.refreshMemories(category); go("memory-category") }, modifier = Modifier.weight(1f).fillMaxHeight().alpha(if (count == 0) 0.6f else 1f),
                        shape = RoundedCornerShape(18.dp), color = LocalImpoColors.current.card, border = androidx.compose.foundation.BorderStroke(1.dp, Border)) {
                        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            Icon(icon, null, Modifier.size(22.dp), tint = QuietIcon)
                            Text(if (category == "personal_details") stringResource(R.string.about_you_about_1_s, state.profile.displayName.ifBlank { appString(R.string.common_you_in_sentence) }) else title, Modifier.heightIn(min = 44.dp), style = MaterialTheme.typography.bodyLarge)
                            Text(items(count), color = Muted, style = MaterialTheme.typography.labelMedium)
                        }
                    }
                }
                if (row.size == 1) Spacer(Modifier.weight(1f))
            }
        }
        item {
            BusyLine("memories" in state.busy || "memoryPreviews" in state.busy)
            ErrorNotice(state.errors["memories"], { vm.refreshMemories(null) })
            ErrorNotice(state.errors["memoryPreviews"], vm::refreshMemoryPreviews)
        }
        item { TellMoreRow(agentReference(state.profile), ImpoIcons.Plus, Modifier.testTag("memories.compose")) { go("chat") } }
        item { Text(stringResource(R.string.about_you_1_s_updates_these_each, state.profile.agentName), color = Muted, style = MaterialTheme.typography.labelMedium, modifier = Modifier.fillMaxWidth(), textAlign = TextAlign.Center) }
    }
}

@Composable private fun MemoryPreview(content: String) {
    Text("•  $content", color = Muted, style = MaterialTheme.typography.bodyMedium, maxLines = 2,
        overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
}

/** The person's name is read and written through the profile API in either space. */
@Composable internal fun AccountNameForm(vm: AppViewModel, state: AppState) {
    var name by rememberSaveable(state.account?.contextScope, state.profile.displayName) { mutableStateOf(state.profile.displayName) }
    var saved by remember(state.account?.contextScope) { mutableStateOf(false) }
    var tried by remember(state.account?.contextScope) { mutableStateOf(false) }
    val busy = "profile" in state.busy
    Column(Modifier.fillMaxWidth()) {
        AccountPhotoSection(vm, state)
        FormSection(stringResource(R.string.common_your_name), stringResource(R.string.about_you_yours_in_every_space_and)) {
            FormField(name, { value ->
                if (value.take(100) != name) { name = value.take(100); saved = false; if (tried) vm.dismissError("profile"); tried = false }
            }, stringResource(R.string.common_your_name), Modifier.testTag("profile.name"), enabled = !busy,
                keyboard = KeyboardOptions(capitalization = KeyboardCapitalization.Words))
            FormDivider()
            FormButton(if (busy) stringResource(R.string.common_saving) else stringResource(R.string.common_save), {
                saved = false; tried = true; vm.dismissError("profile")
                vm.saveProfile(state.profile.copy(displayName = name)) { saved = true }
            }, Modifier.testTag("profile.name.save"), enabled = !busy && name.trim() != state.profile.displayName)
            SavedCheck(saved, { saved = false }, Modifier.padding(bottom = 12.dp), tag = "profile.name.saved")
            ErrorNotice(state.errors["profile"]?.takeIf { tried })
        }
    }
}

/** Personal-only public links keep their existing Save and research status. */
@Composable internal fun NameAndLinks(vm: AppViewModel, state: AppState, agent: String) {
    val scope = state.account?.contextScope
    val group = state.activeFamily != null
    val coroutines = rememberCoroutineScope()
    var personal by remember(scope) { mutableStateOf<ProfileLinks?>(null) }
    var groupError by remember(scope) { mutableStateOf<String?>(null) }
    var reload by remember(scope) { mutableIntStateOf(0) }
    if (group) LaunchedEffect(scope, reload) {
        groupError = null
        try {
            val loaded = vm.personalLinks()
            personal = loaded
            if (!loaded.isEmpty) vm.refreshProfileResearch()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            groupError = failure.userText(appString(R.string.common_unavailable))
        }
    }
    val current = if (group) personal else state.profile.links
    if (current == null) { ErrorNotice(groupError) { reload++ }; return }
    var links by rememberSaveable(scope, stateSaver = profileLinksSaver) { mutableStateOf(current) }
    var saving by remember { mutableStateOf(false) }
    var saved by remember { mutableStateOf(false) }
    val busy = saving || (!group && "profile" in state.busy)
    val research = state.profileResearch
    LaunchedEffect(state.errors["profile"]) { if (!group && state.errors["profile"] != null) saving = false }
    FormSection(stringResource(R.string.about_you_public_profile_links)) {
        FormNote(stringResource(R.string.about_you_public_profiles_1_s_can, agent))
        ProfileLinks.Kind.entries.forEach { kind ->
            FormDivider()
            FormField(links[kind] ?: "", { links = links.with(kind, it.take(300)); saved = false }, kind.placeholder, Modifier.testTag("profile.links.${kind.key}"),
                linkIcon(kind), kind.title, enabled = !busy, keyboard = KeyboardOptions(autoCorrectEnabled = false,
                    keyboardType = when (kind) { ProfileLinks.Kind.PHONE -> KeyboardType.Phone; ProfileLinks.Kind.WEBSITE, ProfileLinks.Kind.LINKEDIN -> KeyboardType.Uri; else -> KeyboardType.Ascii }))
        }
        FormDivider()
        FormButton(if (saving) stringResource(R.string.common_saving) else stringResource(R.string.common_save), { saving = true; saved = false
            if (group) coroutines.launch {
                groupError = null
                try {
                    personal = vm.savePersonalLinks(links)
                    saved = true
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (failure: Exception) {
                    groupError = failure.userText(appString(R.string.about_you_links_not_saved))
                } finally {
                    saving = false
                }
            } else vm.saveLinks(links) { saving = false; saved = true } },
            Modifier.testTag("profile.links.save"), enabled = !busy)
        if (saved) { FormDivider(); FormNote(stringResource(R.string.about_you_saved), Modifier.testTag("profile.links.saved")) }
        ErrorNotice(if (group) groupError else state.errors["profile"])
        state.errors["profileResearch"]?.let { FormDivider(); Text(it, color = Apricot, style = MaterialTheme.typography.labelMedium, modifier = Modifier.padding(vertical = 12.dp)) }
        // Android also shows how the last lookup went and can look again, as iOS does.
        if (research != null && !current.isEmpty && research.kind != ProfileResearch.Status.NONE) {
            FormDivider()
            Row(Modifier.padding(vertical = 12.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (research.inProgress) CircularProgressIndicator(Modifier.size(14.dp), strokeWidth = 2.dp, color = Forest)
                Text(researchStatusText(state.profile.agentName, research), style = MaterialTheme.typography.labelMedium, color = Muted,
                    modifier = Modifier.weight(1f).testTag("profile.research.status"))
            }
            if (!research.inProgress && state.account?.development != true) {
                FormDivider()
                FormButton(if ("profileResearch" in state.busy) stringResource(R.string.about_you_looking) else stringResource(R.string.about_you_look_again), vm::requestProfileResearch, Modifier.testTag("profile.links.research"),
                    enabled = "profileResearch" !in state.busy)
            }
        }
    }
}

/** The city the agent uses for local context, on the account (`PATCH /profile {location}`). */
@Composable internal fun CityForm(vm: AppViewModel, state: AppState, agent: String) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val location = state.profile.location
    var city by rememberSaveable { mutableStateOf(location?.city.orEmpty()) }
    var country by rememberSaveable { mutableStateOf(location?.country.orEmpty()) }
    var locating by remember { mutableStateOf(false) }
    var saved by remember { mutableStateOf(false) }
    var tried by remember { mutableStateOf(false) }
    var problem by remember { mutableStateOf<String?>(null) }
    val busy = locating || "profile" in state.busy
    val owner = state.groupPermissions.editsAgent
    LaunchedEffect(location) { city = location?.city.orEmpty(); country = location?.country.orEmpty() }
    fun save(value: BriefLocation?) { saved = false; problem = null; tried = true; vm.dismissError("profile"); vm.saveLocation(value) { saved = true } }
    fun edited() { saved = false; problem = null; if (tried) vm.dismissError("profile"); tried = false }
    // Android can also fill in the city from this phone's location; it is saved as a device city.
    fun findCity() {
        locating = true; problem = null
        scope.launch {
            runCatching { BriefCityReader.read(context) }
                .onSuccess { value -> city = value.city; country = value.country; save(value.copy(source = "device")) }
                .onFailure { problem = appString(R.string.about_you_your_city_couldnt_be_found) }
            locating = false
        }
    }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { grants ->
        if (grants.isNotEmpty()) context.noteDevicePermission(Manifest.permission.ACCESS_COARSE_LOCATION)
        if (grants[Manifest.permission.ACCESS_COARSE_LOCATION] == true || grants[Manifest.permission.ACCESS_FINE_LOCATION] == true) findCity()
        else problem = appString(R.string.about_you_location_wasnt_allowed_you_can)
    }
    // A Family's city is set by hand; no member's phone reads it in (contracts/family.md, Profile: a device city is a 400).
    val family = state.activeFamily != null
    FormSection(if (family) stringResource(R.string.about_you_the_groups_city) else stringResource(R.string.about_you_your_city)) {
        FormNote(stringResource(R.string.about_you_1_s_uses_it_for, capitalized(agent)))
        FormDivider()
        FormField(city, { if (it.take(100) != city) { city = it.take(100); edited() } }, stringResource(R.string.about_you_city), Modifier.testTag("profile.city"), enabled = owner && !busy)
        FormDivider()
        FormField(country, { if (it.take(100) != country) { country = it.take(100); edited() } }, stringResource(R.string.about_you_country), Modifier.testTag("profile.country"), enabled = owner && !busy)
        if (owner) FormDivider()
        if (owner) FormButton(stringResource(R.string.common_save), { save(BriefLocation(city.trim(), country.trim(), wireTimestamp(Instant.now()), source = "manual")) }, Modifier.testTag("profile.city.save"),
            enabled = !busy && city.isNotBlank())
        if (owner && location != null) { FormDivider(); FormButton(stringResource(R.string.about_you_remove_city), { save(null) }, Modifier.testTag("profile.city.remove"), enabled = !busy, color = LocalImpoColors.current.destructive) }
        SavedCheck(saved, { saved = false }, Modifier.padding(vertical = 12.dp), tag = "profile.city.saved")
        ErrorNotice(state.errors["profile"]?.takeIf { tried })
        problem?.let { FormDivider(); Text(it, color = Apricot, style = MaterialTheme.typography.labelMedium, modifier = Modifier.padding(vertical = 12.dp)) }
        if (!family) {
            if (location?.source == "device") { FormDivider(); FormNote(stringResource(R.string.about_you_from_this_phones_location)) }
            FormDivider()
            FormButton(if (locating) stringResource(R.string.about_you_updating_your_city) else if (location?.source == "device") stringResource(R.string.about_you_refresh_current_city) else stringResource(R.string.about_you_use_current_city),
                { permission.launch(arrayOf(Manifest.permission.ACCESS_COARSE_LOCATION, Manifest.permission.ACCESS_FINE_LOCATION)) }, Modifier.testTag("profile.city.refresh"), enabled = !busy)
        }
    }
}

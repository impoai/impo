package ai.impo.ui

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
        PageHeader("Memory", back = back, space = settingsSpaceTitle(state.spaceName))
        // iOS AboutYouView: the muted line, then a segmented picker.
        Column(Modifier.padding(horizontal = 22.dp).padding(top = 4.dp, bottom = 12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(state.spaceName?.let { "What $agent understands about $it. Everyone in the group can correct it." } ?: "What $agent understands about you. Correct anything that is wrong.", color = Muted, style = MaterialTheme.typography.bodyMedium)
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
                    Text("Nothing here yet.", style = MaterialTheme.typography.titleLarge)
                    Text("As you talk with $agent and record Rewinds, what you are working on, what you promised people and who they are appear here.", color = Muted, style = MaterialTheme.typography.bodyLarge)
                }
            }
            return@LazyColumn
        }
        item { ErrorNotice(state.errors["userModel"]) }
        item { SettingsEyebrow("Open commitments") }
        if (model.open.isEmpty()) item { Text("Nothing open. ${capitalized(agent)} reminds you when something is due.", color = Muted, style = MaterialTheme.typography.bodyMedium) }
        items(model.open, key = { "open.${it.id}" }) { c ->
            Column(Modifier.fillMaxWidth().testTag("commitment.${c.id}"), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(c.heading, style = MaterialTheme.typography.titleMedium, color = Ink)
                Text(c.what, style = MaterialTheme.typography.bodyLarge, color = Ink)
                Text(commitmentDue(c), style = MaterialTheme.typography.labelMedium, color = Muted)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Button(onClick = { vm.closeCommitment(c.id, CommitmentClosing.DONE) }, enabled = !busy, shape = CircleShape,
                        colors = ButtonDefaults.buttonColors(containerColor = Sage, contentColor = Ink), modifier = Modifier.heightIn(min = 48.dp).testTag("commitment.${c.id}.done")) {
                        Icon(ImpoIcons.Check, null, Modifier.size(18.dp)); Spacer(Modifier.width(6.dp)); Text("Done", style = MaterialTheme.typography.labelLarge)
                    }
                    TextButton(onClick = { vm.closeCommitment(c.id, CommitmentClosing.DROPPED) }, enabled = !busy, modifier = Modifier.heightIn(min = 48.dp).testTag("commitment.${c.id}.dropped"),
                        colors = ButtonDefaults.textButtonColors(contentColor = Ink)) { Text("Won't happen", style = MaterialTheme.typography.labelLarge) }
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
                RemoveButton(busy) { confirm = Triple("Remove this commitment?", "${capitalized(agent)} will no longer see it.") { vm.forgetUserModel(UserModelEntity.COMMITMENT, c.id) } }
            }
        }
        item { SettingsEyebrow("Working on") }
        if (model.threads.isEmpty()) item { Text("Nothing yet.", color = Muted, style = MaterialTheme.typography.bodyMedium) }
        items(model.threads, key = { "thread.${it.id}" }) { t ->
            Column(Modifier.fillMaxWidth().testTag("thread.${t.id}"), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(t.title, style = MaterialTheme.typography.titleMedium, color = Ink)
                t.summary?.takeIf { it.isNotBlank() }?.let { Text(it, style = MaterialTheme.typography.bodyLarge, color = Ink) }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(threadActivity(t), style = MaterialTheme.typography.labelMedium, color = Muted, modifier = Modifier.weight(1f))
                    RemoveButton(busy) { confirm = Triple("Remove this?", "${capitalized(agent)} will stop treating “${t.title}” as something you are working on.") { vm.forgetUserModel(UserModelEntity.THREAD, t.id) } }
                }
                HorizontalDivider(color = Border)
            }
        }
        item { SettingsEyebrow("People") }
        if (model.people.isEmpty()) item { Text("Nobody yet.", color = Muted, style = MaterialTheme.typography.bodyMedium) }
        items(model.people, key = { "person.${it.id}" }) { p ->
            Row(Modifier.fillMaxWidth().testTag("person.${p.id}"), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(p.name, style = MaterialTheme.typography.titleMedium, color = Ink)
                    p.relation?.takeIf { it.isNotBlank() }?.let { Text(it, style = MaterialTheme.typography.labelMedium, color = Muted) }
                }
                RemoveButton(busy) { confirm = Triple("Remove ${p.name}?", "${capitalized(agent)} will forget who ${p.name} is to you.") { vm.forgetUserModel(UserModelEntity.PERSON, p.id) } }
            }
        }
    }
    confirm?.let { (title, detail, action) -> ConfirmRemoval(title, detail, { confirm = null }, confirmLabel = "Remove") { action(); confirm = null } }
}

/** "Tell {agent} more about you…" as iOS draws it: a field-like row, icon and text leading. */
@Composable private fun TellMoreRow(agent: String, icon: androidx.compose.ui.graphics.vector.ImageVector, modifier: Modifier = Modifier, onClick: () -> Unit) {
    val colors = LocalImpoColors.current
    Row(modifier.fillMaxWidth().heightIn(min = 48.dp).clip(RoundedCornerShape(16.dp)).background(colors.raisedPaper)
        .border(1.dp, colors.borderStrong, RoundedCornerShape(16.dp)).clickable(onClick = onClick).padding(horizontal = 16.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Icon(icon, null, Modifier.size(18.dp), tint = Ink)
        Text("Tell $agent more about you…", style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Normal), color = Ink, maxLines = 1)
    }
}

@Composable private fun RemoveButton(busy: Boolean, onClick: () -> Unit) {
    TextButton(onClick = onClick, enabled = !busy, modifier = Modifier.heightIn(min = 48.dp), colors = ButtonDefaults.textButtonColors(contentColor = Ink)) {
        Icon(ImpoIcons.Trash2, null, Modifier.size(16.dp)); Spacer(Modifier.width(6.dp)); Text("Remove", style = MaterialTheme.typography.labelMedium.copy(fontSize = 13.sp))
    }
}

/** The memory folders; a folder opens its memories. */
@Composable private fun MemoriesTab(vm: AppViewModel, state: AppState, go: (String) -> Unit) {
    val folders = memoryFolders + state.memorySummary.categories.keys.filter { it != "health" && memoryFolders.none { folder -> folder.first == it } }.map { Triple(it, humanStatus(it), ImpoIcons.Folder) }
    fun items(count: Int) = "$count ${if (count == 1) "Item" else "Items"}"
    LazyColumn(Modifier.frostedScrollEdges().fillMaxSize().testTag("aboutYou.memories"), contentPadding = PaddingValues(start = 22.dp, end = 22.dp, top = 16.dp, bottom = 28.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
        // iOS AboutYouMemories: the profile card (crown, large title, "View more"), an "All Memories" title, the Health card, then the folders.
        item { PaperCard(Modifier.fillMaxWidth().clip(RoundedCornerShape(22.dp)).clickable { vm.refreshMemories(null); go("memory-category") }) {
            Icon(ImpoIcons.Crown, null, Modifier.size(20.dp), tint = LocalImpoColors.current.forest)
            Text("What I know about ${state.profile.displayName.ifBlank { "you" }}", style = MaterialTheme.typography.headlineMedium)
            if (state.profile.displayName.isNotBlank()) Text("•  Name: ${state.profile.displayName}", color = Muted, style = MaterialTheme.typography.bodyMedium)
            if (state.memorySummary.total == 0) Text("•  Nothing yet. Chat with ${state.profile.assistantName} and it will start to learn.", color = Muted, style = MaterialTheme.typography.bodyMedium)
            else Text("The details that help your agent understand you, gathered from your conversations and the Rewinds you choose to share.", color = Muted, style = MaterialTheme.typography.bodyMedium)
            Text("View more", color = Forest, style = MaterialTheme.typography.bodyLarge)
        } }
        item {
            Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).clickable { vm.refreshMemories(null); go("memory-category") }.padding(horizontal = 8.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically) {
                Text("All Memories", style = MaterialTheme.typography.headlineMedium, modifier = Modifier.weight(1f))
                Text(items(state.memorySummary.total), color = Muted, style = MaterialTheme.typography.labelMedium)
            }
        }
        item { PaperCard(Modifier.fillMaxWidth().clip(RoundedCornerShape(22.dp)).clickable { vm.refreshMemories("health"); go("memory-category") }) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(30.dp).clip(RoundedCornerShape(9.dp)).background(Sage), contentAlignment = Alignment.Center) {
                    Icon(ImpoIcons.Heart, null, Modifier.size(14.dp), tint = LocalImpoColors.current.forest)
                }
                Spacer(Modifier.weight(1f))
                Text(items(state.memorySummary.categories["health"] ?: 0), color = Muted, style = MaterialTheme.typography.labelMedium)
            }
            Text("Health", style = MaterialTheme.typography.headlineMedium)
            if ((state.memorySummary.categories["health"] ?: 0) == 0) Text("Allergies, diet, exercise and sleep you mention will be kept here.", color = Muted, style = MaterialTheme.typography.bodyMedium)
        } }
        items(folders.chunked(2)) { row ->
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.height(IntrinsicSize.Min)) {
                row.forEach { (category, title, icon) ->
                    val count = state.memorySummary.categories[category] ?: 0
                    Surface(onClick = { vm.refreshMemories(category); go("memory-category") }, modifier = Modifier.weight(1f).fillMaxHeight().alpha(if (count == 0) 0.6f else 1f),
                        shape = RoundedCornerShape(18.dp), color = LocalImpoColors.current.card, border = androidx.compose.foundation.BorderStroke(1.dp, Border)) {
                        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            Icon(icon, null, Modifier.size(22.dp), tint = QuietIcon)
                            Text(if (category == "personal_details") "About ${state.profile.displayName.ifBlank { "you" }}" else title, Modifier.heightIn(min = 44.dp), style = MaterialTheme.typography.bodyLarge)
                            Text(items(count), color = Muted, style = MaterialTheme.typography.labelMedium)
                        }
                    }
                }
                if (row.size == 1) Spacer(Modifier.weight(1f))
            }
        }
        item { BusyLine("memories" in state.busy); ErrorNotice(state.errors["memories"], { vm.refreshMemories(null) }) }
        item { TellMoreRow(agentReference(state.profile), ImpoIcons.Plus, Modifier.testTag("memories.compose")) { go("chat") } }
        item { Text("${state.profile.assistantName} updates these each night from your conversations and Rewind.", color = Muted, style = MaterialTheme.typography.labelMedium, modifier = Modifier.fillMaxWidth(), textAlign = TextAlign.Center) }
    }
}

/** The person's name is read and written through the profile API in either space. */
@Composable internal fun AccountNameForm(vm: AppViewModel, state: AppState) {
    var name by rememberSaveable(state.account?.contextScope, state.profile.displayName) { mutableStateOf(state.profile.displayName) }
    var saved by remember { mutableStateOf(false) }
    val busy = "profile" in state.busy
    FormSection("Your name", "Yours in every space and on all your devices.") {
        FormField(name, { name = it.take(100); saved = false }, "Your name", Modifier.testTag("profile.name"), enabled = !busy,
            keyboard = KeyboardOptions(capitalization = KeyboardCapitalization.Words))
        FormDivider()
        FormButton(if (busy) "Saving…" else "Save", { vm.saveProfile(state.profile.copy(displayName = name)) { saved = true } },
            Modifier.testTag("profile.name.save"), enabled = !busy && name.trim() != state.profile.displayName)
        if (saved) FormNote("Saved")
        ErrorNotice(state.errors["profile"])
    }
}

/** Personal-only public links keep their existing Save and research status. */
@Composable internal fun NameAndLinks(vm: AppViewModel, state: AppState, agent: String) {
    val scope = state.account?.contextScope
    var links by rememberSaveable(scope, stateSaver = profileLinksSaver) { mutableStateOf(state.profile.links) }
    var saving by remember { mutableStateOf(false) }
    var saved by remember { mutableStateOf(false) }
    val busy = saving || "profile" in state.busy
    val research = state.profileResearch
    LaunchedEffect(state.errors["profile"]) { if (state.errors["profile"] != null) saving = false }
    FormSection("Public profile links") {
        FormNote("Public profiles $agent can look up to get to know you. Saving changed links looks you up again.")
        ProfileLinks.Kind.entries.forEach { kind ->
            FormDivider()
            FormField(links[kind] ?: "", { links = links.with(kind, it.take(300)); saved = false }, kind.placeholder, Modifier.testTag("profile.links.${kind.key}"),
                linkIcon(kind), kind.title, enabled = !busy, keyboard = KeyboardOptions(autoCorrectEnabled = false,
                    keyboardType = when (kind) { ProfileLinks.Kind.PHONE -> KeyboardType.Phone; ProfileLinks.Kind.WEBSITE, ProfileLinks.Kind.LINKEDIN -> KeyboardType.Uri; else -> KeyboardType.Ascii }))
        }
        FormDivider()
        FormButton(if (saving) "Saving…" else "Save", { saving = true; saved = false
            vm.saveLinks(links) { saving = false; saved = true } },
            Modifier.testTag("profile.links.save"), enabled = !busy)
        if (saved) { FormDivider(); FormNote("Saved", Modifier.testTag("profile.links.saved")) }
        ErrorNotice(state.errors["profile"])
        state.errors["profileResearch"]?.let { FormDivider(); Text(it, color = Apricot, style = MaterialTheme.typography.labelMedium, modifier = Modifier.padding(vertical = 12.dp)) }
        // Android also shows how the last lookup went and can look again, as iOS does.
        if (research != null && !state.profile.links.isEmpty && research.kind != ProfileResearch.Status.NONE) {
            FormDivider()
            Row(Modifier.padding(vertical = 12.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (research.inProgress) CircularProgressIndicator(Modifier.size(14.dp), strokeWidth = 2.dp, color = Forest)
                Text(researchStatusText(state.profile.assistantName, research), style = MaterialTheme.typography.labelMedium, color = Muted,
                    modifier = Modifier.weight(1f).testTag("profile.research.status"))
            }
            if (!research.inProgress && state.account?.development != true) {
                FormDivider()
                FormButton(if ("profileResearch" in state.busy) "Looking…" else "Look again", vm::requestProfileResearch, Modifier.testTag("profile.links.research"),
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
    var problem by remember { mutableStateOf<String?>(null) }
    val busy = locating || "profile" in state.busy
    LaunchedEffect(location) { city = location?.city.orEmpty(); country = location?.country.orEmpty() }
    fun save(value: BriefLocation?) { saved = false; problem = null; vm.saveLocation(value) { saved = true } }
    // Android can also fill in the city from this phone's location; it is saved as a device city.
    fun findCity() {
        locating = true; problem = null
        scope.launch {
            runCatching { BriefCityReader.read(context) }
                .onSuccess { value -> city = value.city; country = value.country; save(value.copy(source = "device")) }
                .onFailure { problem = "Your city couldn't be found. Check location access or enter it manually." }
            locating = false
        }
    }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { grants ->
        if (grants[Manifest.permission.ACCESS_COARSE_LOCATION] == true || grants[Manifest.permission.ACCESS_FINE_LOCATION] == true) findCity()
        else problem = "Location wasn't allowed. You can still enter a city manually."
    }
    // A Family's city is set by hand; no member's phone reads it in (contracts/family.md, Profile: a device city is a 400).
    val family = state.activeFamily != null
    FormSection(if (family) "The group's city" else "Your city") {
        FormNote("${capitalized(agent)} uses it for local context, such as weather and time. Kept until you change it.")
        FormDivider()
        FormField(city, { city = it.take(100); saved = false }, "City", Modifier.testTag("profile.city"), enabled = !busy)
        FormDivider()
        FormField(country, { country = it.take(100); saved = false }, "Country", Modifier.testTag("profile.country"), enabled = !busy)
        FormDivider()
        FormButton("Save", { save(BriefLocation(city.trim(), country.trim(), wireTimestamp(Instant.now()), "manual")) }, Modifier.testTag("profile.city.save"),
            enabled = !busy && city.isNotBlank())
        if (location != null) { FormDivider(); FormButton("Remove city", { save(null) }, Modifier.testTag("profile.city.remove"), enabled = !busy, color = LocalImpoColors.current.destructive) }
        if (saved) { FormDivider(); FormNote("Saved", Modifier.testTag("profile.city.saved")) }
        problem?.let { FormDivider(); Text(it, color = Apricot, style = MaterialTheme.typography.labelMedium, modifier = Modifier.padding(vertical = 12.dp)) }
        if (!family) {
            if (location?.source == "device") { FormDivider(); FormNote("From this phone's location.") }
            FormDivider()
            FormButton(if (locating) "Updating your city…" else if (location?.source == "device") "Refresh current city" else "Use current city",
                { permission.launch(arrayOf(Manifest.permission.ACCESS_COARSE_LOCATION, Manifest.permission.ACCESS_FINE_LOCATION)) }, Modifier.testTag("profile.city.refresh"), enabled = !busy)
        }
    }
}

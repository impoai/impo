package ai.impo.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.withLink
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.unit.dp
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.selected
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import ai.impo.client.Gadget
import ai.impo.client.isValidGadgetName
import ai.impo.data.AppState
import ai.impo.data.AppViewModel
import kotlinx.coroutines.delay

@Composable fun AssistantProfileScreen(vm: AppViewModel, state: AppState, go: (String) -> Unit, back: () -> Unit) {
    var editing by remember { mutableStateOf(false) }
    var name by rememberSaveable { mutableStateOf(state.profile.assistantName) }
    Column(Modifier.fillMaxSize()) {
        PageHeader(state.profile.assistantName, back = back)
        Column(Modifier.verticalScroll(rememberScrollState()).padding(20.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(24.dp)) {
            Surface(color = Sage, shape = MaterialTheme.shapes.small) { Row(Modifier.fillMaxWidth().clickable { go("about-you") }.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                Icon(ImpoIcons.User, null); Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
                    Text("About you"); Text("What your agent remembers about you", color = Muted, style = MaterialTheme.typography.labelMedium)
                }; Icon(ImpoIcons.ChevronRight, null, Modifier.size(16.dp))
            } }
            AssistantAvatar(state.profile.avatar, 158)
            Text("Your everyday companion.", style = MaterialTheme.typography.headlineMedium)
            Text("A familiar face. A little more you.", color = Muted)
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) { avatarChoices.forEach { avatar ->
                Surface(onClick = { vm.saveProfile(state.profile.copy(avatar = avatar)) }, color = if (state.profile.avatar == avatar) Sage else Paper, shape = MaterialTheme.shapes.medium, modifier = Modifier.testTag("assistant.avatar.$avatar").semantics { selected = state.profile.avatar == avatar }) { AssistantAvatar(avatar, 44) }
            } }
            PaperCard {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) { SectionLabel("Name"); Text(state.profile.assistantName, style = MaterialTheme.typography.titleLarge) }
                    TextButton(onClick = { name = state.profile.assistantName; editing = true }, modifier = Modifier.testTag("assistant.edit-name")) { Text("Edit") }
                }
                HorizontalDivider(color = Border)
                Text("Thoughtful, curious, and here to help.", style = MaterialTheme.typography.titleLarge)
                Text("This is a place for your agent’s character to take shape. Your name and appearance choices are saved to your account.", color = Muted)
            }
            ErrorNotice(state.errors["profile"])
        }
    }
    if (editing) AlertDialog(onDismissRequest = { editing = false }, title = { Text("What should I call your agent?") }, text = {
        OutlinedTextField(name, { name = it.take(30) }, singleLine = true, label = { Text("Name") }, modifier = Modifier.testTag("assistant.name"))
    }, confirmButton = { TextButton(onClick = { vm.saveProfile(state.profile.copy(assistantName = name.trim())) { editing = false } }, enabled = name.isNotBlank() && "profile" !in state.busy) { Text("Save") } }, dismissButton = { TextButton(onClick = { editing = false }) { Text("Cancel") } })
}

@Composable fun YourProfileScreen(vm: AppViewModel, state: AppState, back: () -> Unit) {
    var name by rememberSaveable { mutableStateOf(state.profile.displayName) }
    Column(Modifier.fillMaxSize()) {
        PageHeader("Your profile", back = back)
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(20.dp)) {
            OutlinedTextField(name, { name = it.take(100) }, label = { Text("Your name") }, singleLine = true, modifier = Modifier.fillMaxWidth().testTag("profile.name"))
            Text(state.account?.email.orEmpty(), color = Muted)
            ErrorNotice(state.errors["profile"])
            Button(onClick = { vm.saveProfile(state.profile.copy(displayName = name.trim()), onSaved = back) }, enabled = "profile" !in state.busy, modifier = Modifier.fillMaxWidth()) { Text("Save changes") }
        }
    }
}

@Composable internal fun GadgetConnectionStatus(gadget: Gadget, modifier: Modifier = Modifier, stale: Boolean = false) {
    val connected = !stale && gadget.nodeId.isNotEmpty() && gadget.online
    Text(if (gadget.nodeId.isEmpty()) "Setup incomplete" else if (stale) "Connection unknown" else if (connected) "Connected" else "Offline",
        color = if (connected) LocalImpoColors.current.success else Muted,
        style = MaterialTheme.typography.bodySmall, modifier = modifier)
}

@Composable fun GadgetsScreen(vm: AppViewModel, state: AppState, go: (String) -> Unit) {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val context = LocalContext.current
    var setup by remember { mutableStateOf(false) }
    var selected by remember(state.account?.requestScope) { mutableStateOf<String?>(null) }
    var management by remember(state.account?.requestScope) { mutableStateOf("details") }
    var name by rememberSaveable(state.account?.requestScope) { mutableStateOf("") }
    val managing = "gadgetManagement" in state.busy
    LaunchedEffect(state.account?.requestScope, lifecycle) { lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) { while (true) { vm.refreshGadgets(); delay(10_000) } } }
    Column(Modifier.fillMaxSize()) {
        PageHeader("Gadgets", actions = { IconButton(onClick = { setup = true }) { Icon(ImpoIcons.Plus, "Set up a gadget") } })
        ErrorNotice(state.errors["gadgets"], vm::refreshGadgets)
        ErrorNotice(state.errors["gadgetConversation"])
        BusyLine(!state.gadgetsLoaded && "gadgets" in state.busy)
        LazyColumn(Modifier.fillMaxSize().testTag("gadgets.list"), contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(20.dp)) {
            item { Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("A space for each gadget.", style = MaterialTheme.typography.titleLarge)
                Text("Keep its conversation, connection and capabilities together.", color = Muted)
            } }
            if (state.gadgetsLoaded && state.gadgets.isEmpty()) item {
                GadgetsIntroduction(state.profile, subscribe = { go("plan/gadget") }, setup = { setup = true })
            }
            items(state.gadgets, key = { it.pairingId }) { gadget ->
                Row(Modifier.fillMaxWidth().testTag("gadget.${gadget.pairingId}").clickable {
                    vm.dismissError("gadgetManagement"); vm.dismissError("gadgetConversation")
                    management = "details"; selected = gadget.pairingId
                }.padding(vertical = 16.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                    Icon(ImpoIcons.Waypoints, null, Modifier.size(32.dp))
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                        Text(gadget.name, style = MaterialTheme.typography.titleMedium)
                        GadgetConnectionStatus(gadget, Modifier.testTag("gadget.status.list.${gadget.pairingId}"), stale = state.errors["gadgets"] != null)
                        Text(gadget.originLabel, color = Muted, style = MaterialTheme.typography.labelMedium, modifier = Modifier.testTag("gadget.origin.list.${gadget.pairingId}"))
                        Text("Conversation & device", color = Muted, style = MaterialTheme.typography.labelMedium)
                    }
                    Icon(ImpoIcons.ChevronRight, null, Modifier.size(18.dp))
                }
                HorizontalDivider(color = Border)
            }
        }
    }
    if (setup) AlertDialog(onDismissRequest = { setup = false }, title = { Text("Set up a gadget") }, text = {
        Text("Pair your gadget in the Impo app for iPhone. It will then appear here, with its conversation and connection status. Bluetooth setup on Android is not available yet.")
    }, confirmButton = { TextButton(onClick = { setup = false; openWeb(context, "https://impo.ai") }) { Text("Explore gadgets") } }, dismissButton = { TextButton(onClick = { setup = false }) { Text("Done") } })
    state.gadgets.firstOrNull { it.pairingId == selected }?.let { gadget ->
        if (management == "rename") AlertDialog(onDismissRequest = { if (!managing) management = "details" }, title = { Text("Rename gadget") }, text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                OutlinedTextField(name, { name = it }, label = { Text("Name") }, singleLine = true, enabled = !managing,
                    supportingText = { Text("Use up to 80 characters.") }, isError = name.isNotEmpty() && !isValidGadgetName(name),
                    modifier = Modifier.fillMaxWidth().testTag("gadget.name"))
                ErrorNotice(state.errors["gadgetManagement"])
            }
        }, confirmButton = { TextButton(onClick = { vm.renameGadget(gadget, name) { management = "details" } }, enabled = !managing && isValidGadgetName(name), modifier = Modifier.testTag("gadget.rename.save")) { Text(if (managing) "Saving…" else "Save") } },
            dismissButton = { TextButton(onClick = { management = "details" }, enabled = !managing) { Text("Cancel") } })
        else if (management == "remove") AlertDialog(onDismissRequest = { if (!managing) management = "details" }, title = { Text("Remove gadget?") }, text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("Remove ${gadget.name} from your account? You'll need to set it up again to reconnect. Its conversation history will remain.")
                ErrorNotice(state.errors["gadgetManagement"])
            }
        }, confirmButton = { TextButton(onClick = { vm.removeGadget(gadget) { selected = null; management = "details" } }, enabled = !managing, colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error), modifier = Modifier.testTag("gadget.remove.confirm")) { Text(if (managing) "Removing…" else "Remove") } },
            dismissButton = { TextButton(onClick = { management = "details" }, enabled = !managing) { Text("Cancel") } })
        else GadgetDetailsDialog(gadget, "gadgetConversation" in state.busy, state.errors["gadgetConversation"],
            dismiss = { selected = null },
            rename = { vm.dismissError("gadgetManagement"); name = gadget.name; management = "rename" },
            remove = { vm.dismissError("gadgetManagement"); management = "remove" },
            open = { vm.openGadget(gadget) { selected = null; go("task/$it") } }, stale = state.errors["gadgets"] != null)
    }
}

/** Full-width controls remain reachable at large text sizes and on short screens. */
@Composable internal fun GadgetDetailsDialog(gadget: Gadget, busy: Boolean, error: String?, dismiss: () -> Unit,
    rename: () -> Unit, remove: () -> Unit, open: () -> Unit, stale: Boolean = false) {
    val configuration = LocalConfiguration.current
    val maxHeight = (configuration.screenHeightDp * .85f).dp
    val maxWidth = minOf(560.dp, (configuration.screenWidthDp - 32).coerceAtLeast(240).dp)
    Dialog(onDismissRequest = dismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.padding(16.dp).widthIn(max = maxWidth).fillMaxWidth().heightIn(max = maxHeight),
            shape = MaterialTheme.shapes.extraLarge, color = RaisedPaper, contentColor = Ink) {
            Column(Modifier.verticalScroll(rememberScrollState()).padding(24.dp).testTag("gadget.details"), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(gadget.name, style = MaterialTheme.typography.titleLarge)
                GadgetConnectionStatus(gadget, Modifier.testTag("gadget.status.details"), stale = stale)
                Text(gadget.originLabel, color = Muted, style = MaterialTheme.typography.bodySmall, modifier = Modifier.testTag("gadget.origin.details"))
                if (!gadget.isSetUp) Text(buildAnnotatedString {
                    append("Describe this gadget on the ")
                    withLink(LinkAnnotation.Url("https://impo.ai/developers/", TextLinkStyles(SpanStyle(textDecoration = TextDecoration.Underline)))) { append("Impo developer platform") }
                    append(" to give the agent its instructions.")
                }, color = Muted, style = MaterialTheme.typography.bodySmall, modifier = Modifier.testTag("gadget.setup.hint"))
                gadget.platform?.let { Text(it, color = Muted) }
                Button(onClick = open, enabled = gadget.nodeId.isNotEmpty() && !busy,
                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("gadget.open")) { Text(if (busy) "Opening conversation…" else "Open conversation") }
                OutlinedButton(onClick = rename, enabled = !busy, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("gadget.rename")) { Text("Rename") }
                OutlinedButton(onClick = remove, enabled = !busy, colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.error),
                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("gadget.remove")) { Text("Remove") }
                ErrorNotice(error)
                gadget.instructions?.takeIf { it.isNotBlank() }?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = Muted) }
                TextButton(onClick = dismiss, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) { Text("Done") }
            }
        }
    }
}

private val memoryFolders = listOf(
    Triple("personal_details", "About you", ImpoIcons.User), Triple("user_preferences", "Preferences", ImpoIcons.Star),
    Triple("family", "Family", ImpoIcons.Users), Triple("professional_details", "Work", ImpoIcons.Briefcase),
    Triple("hobbies", "Hobbies", ImpoIcons.Palette), Triple("travel", "Travel", ImpoIcons.Plane),
    Triple("food", "Food", ImpoIcons.Utensils), Triple("sports", "Sports", ImpoIcons.Heart),
    Triple("music", "Music", ImpoIcons.Music), Triple("entertainment", "Entertainment", ImpoIcons.Folder),
    Triple("technology", "Technology", ImpoIcons.Monitor), Triple("fashion", "Fashion", ImpoIcons.Shirt),
    Triple("milestones", "Milestones", ImpoIcons.Flag), Triple("misc", "Other", ImpoIcons.Folder),
)
internal fun memoryCategoryTitle(id: String) = memoryFolders.firstOrNull { it.first == id }?.second ?: humanStatus(id)

@Composable fun AboutYouOverview(vm: AppViewModel, state: AppState, go: (String) -> Unit, back: () -> Unit) {
    LaunchedEffect(state.account?.requestScope) { vm.refreshMemories(null) }
    val folders = memoryFolders + state.memorySummary.categories.keys.filter { it != "health" && memoryFolders.none { folder -> folder.first == it } }.map { Triple(it, humanStatus(it), ImpoIcons.Folder) }
    Column(Modifier.fillMaxSize()) {
        PageHeader("About you", back = back)
        LazyColumn(contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
            item { PaperCard(Modifier.fillMaxWidth()) {
                Text("What I know about ${state.profile.displayName.ifBlank { "you" }}", style = MaterialTheme.typography.titleLarge)
                if (state.profile.displayName.isNotBlank()) Text("•  Name: ${state.profile.displayName}", color = Muted, style = MaterialTheme.typography.bodyMedium)
                if (state.memorySummary.total == 0) Text("•  Nothing yet. Chat with ${state.profile.assistantName} and it will start to learn.", color = Muted, style = MaterialTheme.typography.bodyMedium)
                else Text("The details that help your agent understand you, gathered from your conversations and the Rewinds you choose to share.", color = Muted, style = MaterialTheme.typography.bodyMedium)
            } }
            item { Surface(color = Sage, shape = MaterialTheme.shapes.medium) {
                Row(Modifier.fillMaxWidth().clickable { vm.refreshMemories(null); go("memory-category") }.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(ImpoIcons.Brain, null); Text("All Memories", Modifier.weight(1f).padding(horizontal = 12.dp)); Text("${state.memorySummary.total}", color = Muted); Icon(ImpoIcons.ChevronRight, null, Modifier.size(16.dp))
                }
            } }
            item { PaperCard(Modifier.fillMaxWidth().clickable { vm.refreshMemories("health"); go("memory-category") }) {
                Icon(ImpoIcons.Heart, null, Modifier.size(28.dp))
                Text("Health", style = MaterialTheme.typography.titleLarge)
                val healthCount = state.memorySummary.categories["health"] ?: 0
                if (healthCount == 0) Text("Allergies, diet, exercise and sleep you mention will be kept here.", color = Muted, style = MaterialTheme.typography.bodySmall)
                Text("$healthCount ${if (healthCount == 1) "Item" else "Items"}", color = Muted, style = MaterialTheme.typography.bodySmall)
            } }
            items(folders.chunked(2)) { row ->
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    row.forEach { (category, title, icon) -> PaperCard(Modifier.weight(1f).clickable { vm.refreshMemories(category); go("memory-category") }) {
                        val count = state.memorySummary.categories[category] ?: 0
                        Icon(icon, null, Modifier.size(26.dp))
                        Text(if (category == "personal_details") "About ${state.profile.displayName.ifBlank { "you" }}" else title, Modifier.heightIn(min = 44.dp), style = MaterialTheme.typography.bodyLarge)
                        Text("$count ${if (count == 1) "Item" else "Items"}", color = Muted, style = MaterialTheme.typography.bodySmall)
                    } }
                    if (row.size == 1) Spacer(Modifier.weight(1f))
                }
            }
            item { BusyLine("memories" in state.busy); ErrorNotice(state.errors["memories"], { vm.refreshMemories(null) }) }
            item { OutlinedButton(onClick = { go("chat") }, modifier = Modifier.fillMaxWidth()) { Text("Tell ${state.profile.assistantName} more about you…") } }
            item { Text("${state.profile.assistantName} updates these every hour from your conversations and Rewind.", color = Muted, style = MaterialTheme.typography.bodySmall, modifier = Modifier.fillMaxWidth(), textAlign = androidx.compose.ui.text.style.TextAlign.Center) }
        }
    }
}

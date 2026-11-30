package ai.impo.ui

import androidx.compose.foundation.clickable
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.sp
import ai.impo.R
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.SaveableStateHolder
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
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
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import ai.impo.client.Gadget
import ai.impo.client.isValidGadgetName
import ai.impo.client.leaveGadgetConfirmation
import ai.impo.data.AppState
import ai.impo.data.AppViewModel
import ai.impo.data.GADGET_INVITES_RESOURCE
import ai.impo.data.gadgetMembersResource
import kotlinx.coroutines.delay

@Composable fun AssistantProfileScreen(vm: AppViewModel, state: AppState, go: (String) -> Unit, back: () -> Unit) {
    val colors = LocalImpoColors.current
    Column(Modifier.fillMaxSize()) {
        PageHeader("Agent", back = back, space = settingsSpaceTitle(state.spaceName))
        Column(Modifier.frostedScrollEdges().verticalScroll(rememberScrollState()).imePadding().testTag("assistant.page").padding(horizontal = 22.dp).padding(top = 8.dp, bottom = 32.dp), verticalArrangement = Arrangement.spacedBy(24.dp)) {
            Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
                Box(Modifier.shadow(6.dp, AgentLookShape, clip = false)) { AssistantAvatar(state.profile.avatar, 84) }
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) { avatarChoices.forEach { avatar ->
                    val chosen = state.profile.avatar == avatar
                    val look = avatarName(avatar)
                    Surface(onClick = { vm.saveProfile(state.profile.copy(avatar = avatar)) }, enabled = "profile" !in state.busy, color = if (chosen) colors.accentMuted else Color.Transparent, shape = AgentLookShape,
                        border = if (chosen) androidx.compose.foundation.BorderStroke(1.3.dp, colors.forest) else null,
                        modifier = Modifier.testTag("assistant.avatar.$avatar").semantics { selected = chosen; contentDescription = "$look avatar" }) {
                        Box(Modifier.padding(4.dp)) { AssistantAvatar(avatar, 42) }
                    }
                } }
                Text(state.spaceName?.let { "Choose an avatar for impo in $it." } ?: "Choose an avatar for impo.",
                    color = Muted, style = MaterialTheme.typography.bodyMedium)
            }
            BusyLine("profile" in state.busy)
            ErrorNotice(state.errors["profile"])
            CustomInstructionsForm(vm, state)

        }
    }
}

/** Connection in words beside a status dot: success green when connected, muted otherwise (iOS GadgetConnectionStatus). */
@Composable internal fun GadgetConnectionStatus(gadget: Gadget, modifier: Modifier = Modifier, stale: Boolean = false) {
    val connected = !stale && gadget.nodeId.isNotEmpty() && gadget.online
    val color = if (connected) LocalImpoColors.current.success else Muted
    Row(modifier.semantics(mergeDescendants = true) {}, horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(6.dp).clip(CircleShape).background(color))
        Text(if (gadget.nodeId.isEmpty()) "Setup incomplete" else if (stale) "Connection unknown" else if (connected) "Connected" else "Offline",
            color = color, fontSize = 12.sp, fontWeight = FontWeight.Medium)
    }
}

/** The gadget's tile: the API has no product imagery, so a neutral glyph stands in. */
@Composable internal fun GadgetTile(size: Int) {
    Box(Modifier.size(size.dp).clip(RoundedCornerShape((size / 14).dp)).background(LocalImpoColors.current.card)
        .border(1.dp, Border, RoundedCornerShape((size / 14).dp)), contentAlignment = Alignment.Center) {
        Icon(ImpoIcons.Waypoints, null, Modifier.size((size * .42f).dp), tint = QuietIcon)
    }
}

@Composable internal fun GadgetsScreen(vm: AppViewModel, state: AppState, go: (String) -> Unit,
    page: GadgetNavigation? = null, onBack: (() -> Unit)? = null) {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val context = LocalContext.current
    var setup by rememberSaveable { mutableStateOf(false) }
    var selected by rememberSaveable(state.account?.contextScope, page?.pairingId) { mutableStateOf(page?.pairingId) }
    var management by rememberSaveable(state.account?.contextScope) { mutableStateOf("details") }
    var name by rememberSaveable(state.account?.contextScope) { mutableStateOf("") }
    val managing = "gadgetManagement" in state.busy
    val stale = state.errors["gadgets"] != null
    // Pairing, names and online state arrive as `gadgets` notices (contracts/sync.md).
    ShowsResource(vm, state.account?.contextScope, "gadgets")
    // Invites use the same cached/invalidation-aware lease; reselecting a fresh tab adds no read.
    ShowsResource(vm, state.account?.contextScope, GADGET_INVITES_RESOURCE)
    val gadget = state.gadgets.firstOrNull { it.pairingId == selected }
    val keptConversations = rememberKeptGadgetConversation(gadget?.pairingId, gadget?.conversation?.taskId) { rememberTaskComposerAttachments(vm, state.account?.contextScope, it) }
    val requested by vm.openGadget.collectAsStateWithLifecycle()
    VisibleLaunchedEffect(requested, state.gadgets) {
        if (requested != null && requested == vm.openGadget.value && state.gadgets.any { it.pairingId == requested }) { setup = false; management = "details"; selected = requested; vm.openGadget.value = null }
    }
    DisposableEffect(Unit) { onDispose { vm.openGadget.value = null } }
    val closePage: () -> Unit = { if (onBack != null) onBack() else selected = null }
    if (page != null && gadget == null) {
        BackHandler(onBack = closePage)
        Column(Modifier.fillMaxSize()) {
            PageHeader("Gadget", back = closePage)
            Column(Modifier.padding(22.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                if (!state.gadgetsLoaded && !stale) Text("Loading gadget…")
                else if (stale) {
                    ErrorNotice(state.errors["gadgets"], vm::refreshGadgets)
                } else Text("This gadget is no longer in this group.")
            }
        }
        return
    }
    if (setup) {
        BackHandler { setup = false }
        GadgetSetup(back = { setup = false })
        return
    }
    if (gadget != null) {
        val details = { if (!managing) management = "details" }
        if (!gadget.isMember && state.activeFamily == null) {
            // The owner's members and invites; `gadgets` notices read them again.
            ShowsResource(vm, state.account?.contextScope, gadgetMembersResource(gadget.pairingId))
        }
        var leaving by rememberSaveable(gadget.pairingId) { mutableStateOf(false) }
        if (leaving && gadget.isMember && LocalTabVisible.current) {
            val (title, detail) = leaveGadgetConfirmation(gadget.name)
            AlertDialog(onDismissRequest = { leaving = false }, title = { Text(title) }, text = { Text(detail) },
                confirmButton = { TextButton(onClick = { leaving = false; vm.leaveGadget(gadget) { selected = null; management = "details" } },
                    modifier = Modifier.testTag("gadget.leave.confirm")) { Text("Leave", color = LocalImpoColors.current.destructive) } },
                dismissButton = { TextButton(onClick = { leaving = false }) { Text("Cancel", color = Ink) } })
        }
        // A member never renames or removes the gadget (contracts/gadget-sharing.md).
        when (if (gadget.isMember) "details" else management) {
            "rename" -> {
                BackHandler(onBack = details)
                RenameGadget(gadget, name, { name = it }, managing, state.errors["gadgetManagement"], stale, back = details,
                    save = { vm.renameGadget(gadget, name) { management = "details" } },
                    remove = { vm.dismissError("gadgetManagement"); management = "remove" })
            }
            "remove" -> {
                BackHandler(onBack = details)
                Column(Modifier.fillMaxSize()) {
                    PageHeader("Remove gadget", back = details)
                    Column(Modifier.frostedScrollEdges().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 56.dp)) {
                        DestructiveConfirmation(ImpoIcons.Trash2, "Remove ${gadget.name}?",
                            "Remove ${gadget.name} from your account? You'll need to set it up again to reconnect. Its conversation history will remain.",
                            if (managing) "Removing…" else "Remove gadget", managing,
                            onConfirm = { vm.removeGadget(gadget) { selected = null; management = "details" } }, onCancel = details,
                            confirmTag = "gadget.remove.confirm", error = state.errors["gadgetManagement"])
                    }
                }
            }
            else -> {
                BackHandler(onBack = closePage)
                GadgetDetailsDialog(gadget, "gadgetConversation" in state.busy, state.errors["gadgetConversation"],
                    dismiss = closePage,
                    rename = { vm.dismissError("gadgetManagement"); name = gadget.name; management = "rename" },
                    remove = { vm.dismissError("gadgetManagement"); management = "remove" },
                    open = { vm.openGadget(gadget) { vm.refreshGadgets() } }, stale = stale,
                    live = { go("gadget-live/${gadget.pairingId}") },
                    callTarget = ai.impo.client.ConversationCallTarget.page(taskId = gadget.conversation?.taskId, name = gadget.name, family = state.activeFamily != null), callGo = go,
                    conversation = { GadgetConversationTab(vm, state, gadget, stale, back = closePage, openBrowser = { go("browser") }) }, keptConversation = keptConversations,
                    // A Family gadget is not shared person to person (contracts/family.md, Gadgets); a Personal one can move into the Family.
                    sharing = if (gadget.isMember) null else if (state.activeFamily != null) null else ({
                        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                            MoveGadgetToFamily(vm, state, gadget) { selected = null }
                            GadgetSharingSection(vm, state, gadget)
                        }
                    }),
                    leave = if (gadget.isMember && gadget.share?.membershipId != null) ({ vm.dismissError("gadgetManagement"); leaving = true }) else null,
                    leaveError = state.errors["gadgetManagement"].takeIf { gadget.isMember }, leaving = managing)
            }
        }
        return
    }
    fun show(value: Gadget) {
        vm.dismissError("gadgetManagement"); vm.dismissError("gadgetConversation")
        management = "details"; selected = value.pairingId
    }
    Column(Modifier.fillMaxSize()) {
        PageHeader("Gadgets", space = state.spaceName, actions = { GlassCircleButton(ImpoIcons.Plus, "Set up a gadget", { setup = true }) })
        ErrorNotice(state.errors["gadgetConversation"])
        LazyColumn(Modifier.frostedScrollEdges().fillMaxSize().testTag("gadgets.list"), contentPadding = PaddingValues(start = 24.dp, end = 24.dp, top = 8.dp, bottom = 32.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
            item { PageHeading("A space for each gadget.", eyebrow = "Gadgets", subtitle = "Keep its conversation, connection and capabilities together.") }
            if (state.gadgetInvites.isNotEmpty()) item(key = "invites") { GadgetInvitesSection(vm, state) }
            state.errors["gadgets"]?.let { item { LoadFailureCard(it, vm::refreshGadgets) } }
            if (!state.gadgetsLoaded && state.errors["gadgets"] == null) {
                item { Text("Loading gadgets…", color = Muted, style = MaterialTheme.typography.bodyMedium) }
                items(3) { SkeletonCard() }
            }
            if (state.gadgetsLoaded && state.gadgets.isEmpty()) item {
                GadgetsIntroduction(setup = { setup = true })
            }
            // iOS GadgetsView: every gadget is one row — name, connection, then its type and "Conversation & device". Set up lives in the header.
            items(state.gadgets, key = { it.pairingId }) { value ->
                Row(Modifier.fillMaxWidth().impoReadingCard().heightIn(min = 60.dp).clip(RoundedCornerShape(22.dp)).clickable { show(value) }.testTag("gadget.${value.pairingId}").padding(vertical = 10.dp, horizontal = 12.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(ImpoIcons.Waypoints, null, Modifier.size(20.dp), tint = QuietIcon)
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(value.name, style = MaterialTheme.typography.titleMedium.copy(fontSize = 16.sp))
                        value.locationLabel?.let { Text(it, color = Muted, style = MaterialTheme.typography.labelMedium) }
                        GadgetConnectionStatus(value, Modifier.testTag("gadget.status.list.${value.pairingId}"), stale = stale)
                        Text("${value.originLabel} · Conversation & device", color = Muted, style = MaterialTheme.typography.labelMedium,
                            modifier = Modifier.testTag("gadget.origin.list.${value.pairingId}"))
                        // "Shared by Ana" on a member's gadget; "Shared with 2 people" on the owner's.
                        value.shareLabel?.let { Text(it, color = Muted, style = MaterialTheme.typography.labelMedium,
                            modifier = Modifier.testTag("gadget.share.list.${value.pairingId}")) }
                    }
                    SessionUnreadIndicator(state.sessions.taskMark(value.conversation?.taskId, state.viewingSession), Modifier.testTag("gadget.unread.${value.pairingId}"))
                    Icon(ImpoIcons.ChevronRight, null, Modifier.size(16.dp), tint = QuietIcon)
                }
            }
        }
    }
}

/** Android has no Bluetooth setup: it hands off to the iPhone app. */
@Composable private fun GadgetSetup(back: () -> Unit) {
    Column(Modifier.fillMaxSize()) {
        PageHeader("Set up a gadget", back = back)
        Column(Modifier.frostedScrollEdges().verticalScroll(rememberScrollState()).padding(horizontal = 24.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(18.dp)) {
            PageHeading("Start with your iPhone.", eyebrow = "Gadget setup")
            Icon(ImpoIcons.Smartphone, null, Modifier.size(40.dp), tint = Ink)
            Text("Pair your gadget in the Impo app for iPhone. It will then appear here, with its conversation and connection status. Bluetooth setup on Android is not available yet.",
                style = MaterialTheme.typography.bodyMedium.copy(lineHeight = 24.sp))
            PrimaryCapsule("Back to Gadgets", back)
            GadgetDiscoveryLinks()
        }
    }
}

@Composable private fun RenameGadget(gadget: Gadget, name: String, onName: (String) -> Unit, busy: Boolean, error: String?, stale: Boolean,
    back: () -> Unit, save: () -> Unit, remove: () -> Unit) {
    Column(Modifier.fillMaxSize()) {
        PageHeader("Rename gadget", back = back)
        Column(Modifier.frostedScrollEdges().verticalScroll(rememberScrollState()).padding(horizontal = 24.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(18.dp)) {
            PageHeading(gadget.name, eyebrow = "Rename gadget")
            Row(horizontalArrangement = Arrangement.spacedBy(16.dp), verticalAlignment = Alignment.CenterVertically) {
                GadgetTile(88); GadgetConnectionStatus(gadget, stale = stale)
            }
            StudyField("Name", name, onName, Modifier.testTag("gadget.name"), enabled = !busy, supporting = "Use up to 80 characters.",
                isError = name.isNotEmpty() && !isValidGadgetName(name))
            ErrorNotice(error)
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                PrimaryCapsule(if (busy) "Saving…" else "Save name", save, Modifier.testTag("gadget.rename.save"), enabled = !busy && isValidGadgetName(name))
                TextButton(onClick = back, enabled = !busy, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) { Text("Cancel", color = Ink, style = MaterialTheme.typography.labelLarge) }
            }
            HorizontalDivider(color = Border)
            StudyRow("Remove gadget", icon = ImpoIcons.Trash2, onClick = remove)
        }
    }
}

@Composable internal fun rememberKeptGadgetConversation(pairingId: String?, taskId: String?, holdAttachments: @Composable (String) -> Unit): SaveableStateHolder {
    if (pairingId != null && taskId != null) holdAttachments(taskId)
    return key(pairingId) { rememberSaveableStateHolder() }
}

/**
 * One gadget: its conversation, then the device. Every action stays reachable at large text sizes and on short screens.
 * The owner's Device page has [sharing]; a member's has no rename, remove or setup, says who shared it and offers [leave]
 * (contracts/gadget-sharing.md).
 */
@Composable internal fun GadgetDetailsDialog(gadget: Gadget, busy: Boolean, error: String?, dismiss: () -> Unit,
    rename: () -> Unit, remove: () -> Unit, open: () -> Unit, stale: Boolean = false, live: (() -> Unit)? = null,
    conversation: (@Composable ColumnScope.() -> Unit)? = null, sharing: (@Composable ColumnScope.() -> Unit)? = null,
    leave: (() -> Unit)? = null, leaveError: String? = null, leaving: Boolean = false, callTarget: ai.impo.client.ConversationCallTarget? = null, callGo: (String) -> Unit = {},
    keptConversation: SaveableStateHolder = rememberSaveableStateHolder()) {
    val canOpen = gadget.nodeId.isNotEmpty() && !busy
    val commands = gadget.commands.orEmpty()
    // iOS GadgetDetailView's Device tab: status and Go Live, the Conversation/Device picker, Connection details,
    // commands and instructions, with Rename and Remove pinned at the bottom.
    var tab by rememberSaveable(gadget.pairingId) { mutableStateOf(if (conversation != null) "conversation" else "device") }
    Column(Modifier.fillMaxSize()) {
        PageHeader(gadget.name, back = dismiss, actions = { callTarget?.let { ConversationCallButton(it, callGo) } })
        gadget.locationLabel?.let { Text(it, color = Muted, style = MaterialTheme.typography.labelMedium, modifier = Modifier.padding(horizontal = 22.dp)) }
        Column(Modifier.padding(horizontal = 22.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(Modifier.fillMaxWidth().heightIn(min = 48.dp), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                GadgetConnectionStatus(gadget, Modifier.testTag("gadget.status.details"), stale = stale)
                // Live: talk with the gadget in real time (contracts/client-protocol.md, Gadget Live). Only an online gadget can go live.
                if (live != null && gadget.online && !stale) Button(onClick = live, shape = CircleShape, modifier = Modifier.heightIn(min = 44.dp).testTag("gadget.live.open"),
                    colors = ButtonDefaults.buttonColors(containerColor = Forest, contentColor = LocalImpoColors.current.onForest)) {
                    Icon(ImpoIcons.AudioLines, null, Modifier.size(18.dp)); Spacer(Modifier.width(8.dp))
                    Text(if (gadget.live != null) "Join Live" else "Go Live", style = MaterialTheme.typography.labelLarge)
                }
            }
            if (gadget.isMember) gadget.shareLabel?.let {
                Text(it, color = Muted, style = MaterialTheme.typography.labelMedium, modifier = Modifier.testTag("gadget.sharedBy"))
            }
            SegmentedControl(listOf("conversation" to if (busy) "Opening…" else "Conversation", "device" to "Device"), tab, Modifier.testTag("gadget.tabs"),
                tag = { if (it == "conversation") "gadget.open" else "gadget.device" }) {
                if (conversation != null) tab = it else if (it == "conversation" && canOpen) open()
            }
        }
        // As on iOS, the gadget opens on its conversation; Device shows the connection details below.
        if (conversation != null && tab == "conversation") { keptConversation.SaveableStateProvider("${gadget.pairingId}:${gadget.conversation?.taskId}") { conversation() }; return@Column }
        Column(Modifier.weight(1f).frostedScrollEdges().verticalScroll(rememberScrollState()).padding(horizontal = 22.dp, vertical = 16.dp).testTag("gadget.details"), verticalArrangement = Arrangement.spacedBy(24.dp)) {
            ErrorNotice(error)
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Eyebrow("Connection")
                GadgetDetailLine("Status") { GadgetConnectionStatus(gadget, stale = stale) }
                GadgetDetailLine("Type", Modifier.testTag("gadget.origin.details")) { Text(gadget.originLabel, style = MaterialTheme.typography.bodyMedium) }
                gadget.platform?.let { GadgetDetailLine("Platform") { Text(it, style = MaterialTheme.typography.bodyMedium) } }
                gadget.version?.let { GadgetDetailLine("Version") { Text(it, style = MaterialTheme.typography.bodyMedium) } }
                Text("Device actions use this gadget's connection and capabilities.", color = Muted, style = MaterialTheme.typography.bodyMedium)
                // Setting the gadget up is its owner's.
                if (!gadget.isSetUp && !gadget.isMember) Text(buildAnnotatedString {
                    append("Describe this gadget on the ")
                    withLink(LinkAnnotation.Url("https://impo.ai/developers/", TextLinkStyles(SpanStyle(textDecoration = TextDecoration.Underline)))) { append("Impo developer platform") }
                    append(" to give the agent its instructions.")
                }, color = Muted, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.testTag("gadget.setup.hint"))
            }
            sharing?.invoke(this)
            // Every command the gadget accepts: the server's prototype exactly as given, then what it does.
            if (commands.isNotEmpty()) Column(Modifier.testTag("gadget.commands")) {
                Eyebrow("Commands", Modifier.padding(bottom = 4.dp))
                commands.forEach { command ->
                    Column(Modifier.fillMaxWidth().padding(vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        SelectionContainer {
                            Text(command.prototype, fontFamily = FontFamily.Monospace, fontSize = 13.sp, lineHeight = 18.sp,
                                style = MaterialTheme.typography.bodyMedium, softWrap = true, modifier = Modifier.fillMaxWidth())
                        }
                        if (command.description.isNotBlank()) Text(command.description, color = Muted, style = MaterialTheme.typography.labelMedium)
                    }
                    HorizontalDivider(color = Border)
                }
            }
            gadget.instructions?.takeIf { it.isNotBlank() }?.let {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Eyebrow("About this gadget")
                    Text(it, style = MaterialTheme.typography.bodyLarge, color = Muted)
                }
            }
        }
        Column(Modifier.padding(horizontal = 22.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            if (gadget.isMember) {
                ErrorNotice(leaveError)
                if (leave != null) QuietCapsule("Leave", leave, Modifier.testTag("gadget.leave"), enabled = !leaving, color = LocalImpoColors.current.destructive)
            } else {
                SecondaryCapsule("Rename gadget", { if (!busy) rename() }, Modifier.testTag("gadget.rename"), enabled = !busy)
                QuietCapsule("Remove gadget", remove, Modifier.testTag("gadget.remove"), enabled = !busy, color = LocalImpoColors.current.destructive)
            }
        }
    }
}

/** iOS GadgetDetailView's Conversation tab: the gadget's conversation in place, or the step that starts it. */
@Composable private fun ColumnScope.GadgetConversationTab(vm: AppViewModel, state: AppState, gadget: Gadget, stale: Boolean, back: () -> Unit, openBrowser: () -> Unit) {
    if (!gadget.online || stale) Text(if (stale) "Connection status is unavailable. Device actions may fail." else "Offline · You can keep talking here. Device actions need this gadget online.",
        style = MaterialTheme.typography.labelMedium, color = Muted, modifier = Modifier.padding(horizontal = 22.dp).padding(top = 12.dp).testTag("gadget.offline"))
    val taskId = gadget.conversation?.taskId
    if (taskId != null) {
        OpenTaskOnce(taskId, { vm.state.value.account?.contextScope }, { vm.state.value.taskSession?.taskId }) { vm.openTask(taskId) }
        Box(Modifier.weight(1f).fillMaxWidth()) { TaskConversationScreen(vm, state, taskId, back, openBrowser, embedded = true) }
        return
    }
    val opening = "gadgetConversation" in state.busy
    Column(Modifier.weight(1f).fillMaxWidth().padding(22.dp).testTag("gadget.conversation.pending"), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text("A conversation for this gadget", style = MaterialTheme.typography.titleLarge, color = Ink)
        Text(if (gadget.nodeId.isNotEmpty()) "Start here or speak to your gadget. Its messages and events share this conversation." else "Finish connecting this gadget to start its conversation.",
            style = MaterialTheme.typography.bodyLarge, color = Muted)
        if (gadget.nodeId.isNotEmpty()) PrimaryCapsule(if (opening) "Opening…" else "Open conversation", { vm.openGadget(gadget) { vm.refreshGadgets() } },
            Modifier.testTag("gadget.conversation.open"), enabled = !opening)
        state.errors["gadgetConversation"]?.let { Text("Couldn't open this conversation. Try again.", style = MaterialTheme.typography.bodyMedium, color = Muted) }
    }
}

/** iOS LabeledContent in the gadget's Connection section: the label leads, the value trails. */
@Composable private fun GadgetDetailLine(label: String, modifier: Modifier = Modifier, value: @Composable () -> Unit) {
    Row(modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
        Text(label, style = MaterialTheme.typography.bodyMedium, color = Ink)
        value()
    }
}

internal val memoryFolders = listOf(
    Triple("personal_details", "About you", ImpoIcons.User), Triple("user_preferences", "Preferences", ImpoIcons.Star),
    Triple("family", "Family", ImpoIcons.Users), Triple("professional_details", "Work", ImpoIcons.Briefcase),
    Triple("hobbies", "Hobbies", ImpoIcons.Palette), Triple("travel", "Travel", ImpoIcons.Plane),
    Triple("food", "Food", ImpoIcons.Utensils), Triple("sports", "Sports", ImpoIcons.Heart),
    Triple("music", "Music", ImpoIcons.Music), Triple("entertainment", "Entertainment", ImpoIcons.Folder),
    Triple("technology", "Technology", ImpoIcons.Monitor), Triple("fashion", "Fashion", ImpoIcons.Shirt),
    Triple("milestones", "Milestones", ImpoIcons.Flag), Triple("misc", "Other", ImpoIcons.Folder),
)
internal fun memoryCategoryTitle(id: String) = memoryFolders.firstOrNull { it.first == id }?.second ?: humanStatus(id)


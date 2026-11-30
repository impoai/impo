package ai.impo.ui

import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.systemGestureExclusion
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.foundation.border
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import ai.impo.data.AppState
import ai.impo.client.DockMoveNote
import ai.impo.client.FamilyRules
import ai.impo.client.SidebarHints
import ai.impo.client.SpaceNavigation
import ai.impo.client.UnreadMark
import ai.impo.client.chatMark
import ai.impo.client.unreadDescription
import ai.impo.client.connectionsAttentionLabel
import ai.impo.data.AppViewModel
import ai.impo.nativebridge.NativeBridge
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlin.math.roundToInt
import kotlinx.coroutines.launch

/** The conversation stays mounted while the leading panel pushes it aside. */
@Composable internal fun ChatDrawer(open: Boolean, onOpenChange: (Boolean) -> Unit, enabled: Boolean,
    sidebar: @Composable () -> Unit, content: @Composable () -> Unit) {
    val focus = LocalFocusManager.current
    val density = LocalDensity.current
    val scope = rememberCoroutineScope()
    val openNow by rememberUpdatedState(open)
    val change by rememberUpdatedState(onOpenChange)
    val haptics = rememberHaptics()
    var settledOpen by remember { mutableStateOf(open) }
    LaunchedEffect(open) {
        if (open) focus.clearFocus()
        if (open != settledOpen) { settledOpen = open; haptics.tap() }
    }
    LaunchedEffect(enabled) { if (!enabled) onOpenChange(false) }
    BackHandler(open) { onOpenChange(false) }
    BoxWithConstraints(Modifier.fillMaxSize().clip(RoundedCornerShape(0.dp))) {
        val width = minOf(360.dp, maxWidth * .8f)
        val pixels = with(density) { width.toPx() }
        // One position for finger and animation: a released drag settles from where the finger left it.
        val position = remember { Animatable(if (open) pixels else 0f) }
        LaunchedEffect(open, pixels) { position.animateTo(if (open) pixels else 0f, tween(240)) }
        val offset = position.value.coerceIn(0f, pixels)
        fun settle(target: Boolean) { change(target); scope.launch { position.animateTo(if (target) pixels else 0f, tween(240)) } }
        fun gesture(modifier: Modifier) = modifier.pointerInput(enabled, pixels) {
            if (enabled) detectHorizontalDragGestures(
                onHorizontalDrag = { change, amount ->
                    change.consume()
                    scope.launch { position.snapTo((position.value + amount).coerceIn(0f, pixels)) }
                },
                onDragEnd = { settle(position.value > pixels * .5f) },
                onDragCancel = { settle(openNow) })
        }
        if (offset > 0) Box(gesture(Modifier.width(width).fillMaxHeight().background(SidebarFill)
            .semantics { paneTitle = "Sidebar" }.testTag("sidebar.panel"))) { sidebar() }
        Box(Modifier.fillMaxSize().offset { IntOffset(offset.roundToInt(), 0) }
            .clip(RoundedCornerShape(if (offset > 0) 28.dp else 0.dp)).frostedBackground()) {
            Box(if (open) Modifier.clearAndSetSemantics { } else Modifier) { content() }
            // The page darkens with the drawer, following the finger while dragging.
            if (offset > 0) Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = .35f * offset / pixels)))
            if (open) Box(gesture(Modifier.fillMaxSize()
                .clickable(onClickLabel = "Close sidebar") { onOpenChange(false) }
                .semantics { contentDescription = "Close sidebar" }.testTag("sidebar.close")))
        }
        // Edge-only recognition leaves horizontal cards and text selection alone.
        if (enabled && !open) Box(gesture(Modifier.width(24.dp).fillMaxHeight()
            // Android reserves edge swipes for Back. Its 200 dp exclusion budget
            // gives the middle of this edge to the drawer; other edges stay native.
            .systemGestureExclusion { coordinates ->
                val half = with(density) { 100.dp.toPx() }
                val center = coordinates.size.height / 2f
                Rect(0f, (center - half).coerceAtLeast(0f), coordinates.size.width.toFloat(),
                    (center + half).coerceAtMost(coordinates.size.height.toFloat()))
            }.testTag("sidebar.edge")))
    }
}

@Composable internal fun ChatSidebar(vm: AppViewModel, state: AppState, go: (String) -> Unit, onNewTask: () -> Unit,
    onClose: () -> Unit, rewindActive: Boolean, onRewind: () -> Unit, onScreen: String = "chat") {
    // Rewind is Personal only, Location the Family's only (contracts/family-everyday.md, One app).
    val inFamily = state.activeFamily != null
    val preferences = remember { vm.app.getSharedPreferences("impo.sidebar", android.content.Context.MODE_PRIVATE) }
    var expanded by rememberSaveable { mutableStateOf(preferences.getBoolean("conversations.expanded", true)) }
    fun setExpanded(value: Boolean) { expanded = value; preferences.edit().putBoolean("conversations.expanded", value).apply() }
    var noteClosed by remember { mutableStateOf(preferences.getBoolean(DockMoveNote.PREFERENCE, false)) }
    fun closeNote() { if (!noteClosed) { noteClosed = true; preferences.edit().putBoolean(DockMoveNote.PREFERENCE, true).apply() } }
    fun openPage(route: String) { if (DockMoveNote.closedBy(route)) closeNote(); go(route) }
    val recording by NativeBridge.recording.collectAsStateWithLifecycle()
    val waitingRewinds = SidebarHints.waitingRewinds(state.localEchoSessions.count { local -> state.echoSessions.none { it.id == local.id } }, recording.pendingBatches)
    var searchOpen by rememberSaveable { mutableStateOf(false) }
    // While the search field has the keyboard, only Conversations shows: the rows above it and the footer are
    // taller than the space left above a keyboard on a phone, and would push the field under it.
    var searchFocused by remember { mutableStateOf(false) }
    // A removed field reports no focus change.
    LaunchedEffect(expanded, searchOpen) { if (!expanded || !searchOpen) searchFocused = false }
    var search by rememberSaveable { mutableStateOf("") }
    val gadgetConversations = state.gadgets.mapNotNull { it.conversation?.taskId }.toSet()
    val conversations = state.tasks.filter { it.taskId !in gadgetConversations }
    val rows = conversations.filter { search.isBlank() || it.title.contains(search, ignoreCase = true) }
        .sortedByDescending { it.updatedAt ?: it.createdAt }
    // The conversation list is kept current by `tasks` notices (contracts/sync.md).
    LaunchedEffect(state.account?.contextScope) { vm.refreshBrowserStatus(); vm.refreshGadgets() }
    Column(Modifier.fillMaxSize().safeDrawingPadding()) {
        val switch = state.switchVisible
        // The switch's tap target has 8 dp sides of its own, so its picture lines up with the rows' icons below.
        Row(Modifier.fillMaxWidth().heightIn(min = 60.dp).padding(start = if (switch) 8.dp else 16.dp, end = 8.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            // The header is the space switch, the same as Main Chat's (contracts/family-everyday.md, One app, one owner
            // at a time), so every tab that opens the sidebar can switch; choosing a space closes the sidebar, as
            // choosing a conversation does. Without the switch, a Family still says whose it is.
            val space = state.spaceName
            if (switch) {
                OwnerSwitch(vm, state, openFamily = { create -> go(if (create) "family-create" else "family") },
                    modifier = Modifier.weight(1f), onChosen = onClose, otherSpaces = state.marks.otherSpaces)
            } else if (space != null) {
                Box(Modifier.size(30.dp), contentAlignment = Alignment.Center) { FamilyMark(20.dp) }
                Text(space, style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold), color = Ink, maxLines = 1,
                    overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis, modifier = Modifier.weight(1f).testTag("sidebar.space"))
            } else {
                AssistantAvatar(3, 30)
                Text(productName(), style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold), color = Ink, maxLines = 1, modifier = Modifier.weight(1f))
            }
            IconButton(onClick = onClose, modifier = Modifier.size(44.dp).testTag("sidebar.close.button")) {
                Icon(ImpoIcons.ChevronLeft, "Close sidebar", Modifier.size(20.dp), tint = QuietIcon)
            }
        }
        // The navigation and the Conversations header stay put; only the conversation list scrolls.
        Column(Modifier.padding(start = 8.dp, end = 8.dp, top = 8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            if (!searchFocused) {
                SidebarLink("Main Chat", ImpoIcons.MessageCircle, "sidebar.chat", true,
                    unread = if (onScreen != "chat") unreadEntry("chat", state) else UnreadMark.None) { go("chat") }
                SidebarLink("Gadgets", ImpoIcons.Waypoints, "sidebar.gadgets",
                    unread = if (onScreen != "gadgets") unreadEntry("gadgets", state) else UnreadMark.None,
                    hint = SidebarHints.gadgets(state.gadgets, state.gadgetsLoaded)) { openPage("gadgets") }
                if (!inFamily) SidebarLink("Rewind", ImpoIcons.History, "sidebar.memories",
                    hint = SidebarHints.rewind(recording.isRecording, recording.isPaused, waitingRewinds)) { openPage("memories") }
                if (DockMoveNote.shown(inFamily, noteClosed)) DockMoveNoteRow(::closeNote)
                if (inFamily) SidebarLink("Home", ImpoIcons.House, "sidebar.map") { go(SpaceNavigation.LOCATION) }
                SidebarLink(ai.impo.client.FeatureNames.moments, ImpoIcons.Aperture, "sidebar.feed",
                    unread = if (onScreen != "brief") unreadEntry("brief", state) else UnreadMark.None) { go("brief") }
                if (state.browserEnabled) SidebarLink("Browser", ImpoIcons.Globe, "sidebar.browser") { go("browser") }
                Text(if (inFamily) "Group space" else "Your space", style = MaterialTheme.typography.bodySmall, color = Muted,
                    modifier = Modifier.padding(horizontal = 12.dp).padding(top = 16.dp, bottom = 8.dp).semantics { heading() })
                SidebarLink("Triggers", ImpoIcons.Clock, "sidebar.scheduled") { go("scheduled-tasks") }
                SidebarLink("Connections", ImpoIcons.Link, "sidebar.connections", attention = state.connectorsExpired) { go("connections") }
                // The same place in both spaces: the person's own Photo Recap, or in a Family its Photos.
                SidebarLink(ai.impo.client.FeatureNames.photoRecap, ImpoIcons.Image, "sidebar.photos") { go(if (inFamily) "family-photos" else "my-photos") }
                if (FamilyRules.showsJoin(state.familyVisible)) SidebarLink("Join a group", ImpoIcons.Users, "sidebar.joinFamily") { vm.startFamilyJoin() }
            }
            Row(Modifier.fillMaxWidth().padding(start = 12.dp, top = if (searchFocused) 0.dp else 16.dp), verticalAlignment = Alignment.CenterVertically) {
                Row(Modifier.weight(1f).heightIn(min = 44.dp).clip(RoundedCornerShape(8.dp))
                    .clickable(onClickLabel = if (expanded) "Collapse conversations" else "Expand conversations") { setExpanded(!expanded) }
                    .semantics { stateDescription = if (expanded) "Expanded" else "Collapsed" }.testTag("sidebar.conversations.toggle"),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text("Conversations", style = MaterialTheme.typography.bodySmall, color = Muted)
                    Icon(if (expanded) ImpoIcons.ChevronDown else ImpoIcons.ChevronRight, null, Modifier.size(14.dp), tint = QuietIcon)
                    if (!expanded) SessionUnreadIndicator(chatMark(state.marks.conversations), Modifier.testTag("sidebar.conversations.unread"))
                }
                IconButton(onClick = { searchOpen = !searchOpen; search = ""; if (searchOpen) setExpanded(true) }, modifier = Modifier.size(44.dp).testTag("sidebar.search.toggle")) {
                    Icon(ImpoIcons.Search, "Search conversations", Modifier.size(20.dp), tint = QuietIcon)
                }
                IconButton(onClick = onNewTask, modifier = Modifier.size(44.dp).testTag("sidebar.conversations.new")) {
                    Icon(ImpoIcons.Plus, "New conversation", Modifier.size(20.dp), tint = QuietIcon)
                }
            }
            if (expanded && searchOpen) SidebarSearch(search, { search = it }, Modifier.padding(horizontal = 12.dp).padding(bottom = 8.dp)
                .onFocusChanged { searchFocused = it.isFocused })
        }
        LazyColumn(Modifier.weight(1f).testTag("sidebar.list"), contentPadding = PaddingValues(start = 8.dp, end = 8.dp, bottom = 16.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)) {
            if (expanded) {
                if (!state.tasksLoaded && state.errors["tasks"] == null) item {
                    Column(Modifier.fillMaxWidth().padding(12.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        ImpoLoadingIndicator(Modifier.size(32.dp), "Loading conversations…")
                        Text("Loading conversations…", style = MaterialTheme.typography.bodyMedium, color = Muted)
                    }
                }
                if (state.errors["tasks"] != null) item {
                    Column(Modifier.padding(horizontal = 12.dp)) {
                        Text(state.errors["tasks"] ?: "", style = MaterialTheme.typography.bodySmall, color = Muted, modifier = Modifier.testTag("task.error"))
                        TextButton(onClick = vm::refreshTasks, modifier = Modifier.heightIn(min = 44.dp).testTag("task.retry"), colors = ButtonDefaults.textButtonColors(contentColor = Forest)) { Text("Try again") }
                    }
                }
                state.pendingTask?.let { pending -> item {
                    Column(Modifier.padding(12.dp)) {
                        Text("A conversation is waiting to be recovered", style = MaterialTheme.typography.titleSmall)
                        Text(pending, maxLines = 2, color = Muted)
                        TextButton(onClick = { vm.recoverTask { go("task/$it") } }, enabled = "createTask" !in state.busy) { Text("Recover conversation") }
                        ErrorNotice(state.errors["createTask"])
                    }
                } }
                if (state.tasksLoaded && conversations.isEmpty() && state.errors["tasks"] == null) item {
                    Text("No conversations yet", style = MaterialTheme.typography.bodyMedium, color = Muted,
                        modifier = Modifier.padding(12.dp).testTag("sidebar.empty"))
                } else if (rows.isEmpty() && search.isNotBlank()) item { Text("No matching conversations", style = MaterialTheme.typography.bodyMedium, color = Muted, modifier = Modifier.padding(12.dp)) }
                items(rows, key = { it.taskId }) { task ->
                    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).clickable { go("task/${task.taskId}") }
                        .testTag("task.${task.taskId}").heightIn(min = 52.dp).padding(horizontal = 12.dp, vertical = 4.dp),
                        verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Icon(ImpoIcons.MessageCircle, null, Modifier.size(20.dp), tint = QuietIcon)
                            Text(task.title.replace(Regex("\\s+"), " ").trim(), style = MaterialTheme.typography.bodyMedium, color = Ink, maxLines = 1,
                                overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                            if (task.scheduleId != null) Icon(ImpoIcons.Clock, "Trigger", Modifier.size(14.dp), tint = QuietIcon)
                            SessionUnreadIndicator(state.sessions.mark(task.conversationId, state.viewingSession), Modifier.testTag("task.${task.taskId}.unread"))
                        }
                        // In a Family each conversation names who started it.
                        Text(listOfNotNull(sidebarModifiedLabel(task.updatedAt ?: task.createdAt), ai.impo.client.familyItemAuthor(task.author)).joinToString(" · "), style = MaterialTheme.typography.labelMedium, color = Muted,
                            modifier = Modifier.padding(start = 28.dp))
                    }
                }
            }

        }
        if (!searchFocused) Column(Modifier.fillMaxWidth().imePadding().padding(horizontal = 8.dp).padding(top = 8.dp, bottom = 4.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            val colors = LocalImpoColors.current
            if (!inFamily) Row(Modifier.fillMaxWidth().heightIn(min = 44.dp).impoGlass(colors, CircleShape).clip(CircleShape)
                .clickable(onClick = onRewind).testTag("sidebar.rewind").padding(horizontal = 12.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally)) {
                if (rewindActive) Icon(ImpoIcons.Square, null, Modifier.size(20.dp), tint = QuietIcon) else RewindMark(26.dp)
                Text(if (rewindActive) "Stop Rewind" else "Start Rewind", style = MaterialTheme.typography.bodyMedium, color = Ink)
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.weight(1f)) { SidebarLink(state.profile.displayName.trim().let { if (it.isEmpty()) "Settings" else "$it · Settings" },
                    ImpoIcons.SlidersHorizontal, "sidebar.settings") { go("settings") } }
                TextButton(onClick = { go("plan") }, modifier = Modifier.testTag("sidebar.plan")) { PlanBadge(state.profile.planPro) }
            }
        }
    }
}

@Composable private fun SidebarSearch(search: String, onSearch: (String) -> Unit, modifier: Modifier = Modifier) {
    val colors = LocalImpoColors.current
    BasicTextField(search, onSearch, singleLine = true, textStyle = MaterialTheme.typography.bodyMedium.copy(color = Ink),
        cursorBrush = androidx.compose.ui.graphics.SolidColor(colors.forest), modifier = modifier.fillMaxWidth().testTag("sidebar.search"),
        decorationBox = { field ->
            Row(Modifier.fillMaxWidth().heightIn(min = 44.dp).clip(RoundedCornerShape(12.dp)).background(RaisedPaper)
                .border(1.dp, colors.borderStrong, RoundedCornerShape(12.dp)).padding(start = 12.dp, end = if (search.isEmpty()) 12.dp else 0.dp),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Icon(ImpoIcons.Search, null, Modifier.size(18.dp), tint = QuietIcon)
                Box(Modifier.weight(1f)) {
                    if (search.isEmpty()) Text("Search conversations", style = MaterialTheme.typography.bodyMedium, color = ChatTertiary)
                    field()
                }
                if (search.isNotEmpty()) IconButton(onClick = { onSearch("") }, modifier = Modifier.size(44.dp)) {
                    Icon(ImpoIcons.X, "Clear conversation search", Modifier.size(16.dp), tint = QuietIcon)
                }
            }
        })
}

@Composable private fun SidebarLink(title: String, icon: ImageVector, tag: String, active: Boolean = false, unread: UnreadMark = UnreadMark.None, attention: Int = 0,
    hint: String? = null, onClick: () -> Unit) {
    // The Mac navigation order and compact text, with native touch targets.
    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(if (active) AccentMuted else Color.Transparent)
        .clickable(onClick = onClick).semantics(mergeDescendants = true) { selected = active; if (attention > 0) contentDescription = connectionsAttentionLabel(attention) else if (unread != UnreadMark.None) contentDescription = unreadDescription(title, unread) }.testTag(tag)
        .heightIn(min = 44.dp).padding(horizontal = 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Box(Modifier.width(20.dp), contentAlignment = Alignment.Center) { Icon(icon, null, Modifier.size(20.dp), tint = if (active) LocalImpoColors.current.iconStrong else QuietIcon) }
        if (hint == null) Text(title, style = MaterialTheme.typography.bodyMedium, color = Ink, maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
        else Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyMedium, color = Ink, maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
            Text(hint, style = MaterialTheme.typography.labelMedium, color = Muted, maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                modifier = Modifier.testTag("$tag.hint"))
        }
        UnreadIndicator(unread, Modifier.testTag("$tag.unread"))
        if (attention > 0) AttentionCount(attention, Modifier.testTag("$tag.attention"))
    }
}

@Composable private fun DockMoveNoteRow(dismiss: () -> Unit) {
    Row(Modifier.fillMaxWidth().padding(start = 40.dp, end = 4.dp).testTag("sidebar.dockNote"), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(DockMoveNote.text, style = MaterialTheme.typography.labelMedium, color = Muted, modifier = Modifier.weight(1f))
        TextButton(onClick = dismiss, modifier = Modifier.heightIn(min = 44.dp).testTag("sidebar.dockNote.dismiss"),
            colors = ButtonDefaults.textButtonColors(contentColor = Forest)) { Text(DockMoveNote.dismiss, style = MaterialTheme.typography.labelMedium) }
    }
}

/** An urgent count, such as connections to reconnect: a red badge with the number. */
@Composable private fun AttentionCount(count: Int, modifier: Modifier = Modifier) {
    val colors = LocalImpoColors.current
    Box(modifier.heightIn(min = 20.dp).widthIn(min = 20.dp).background(colors.destructive, CircleShape).padding(horizontal = 6.dp),
        contentAlignment = Alignment.Center) {
        Text(if (count > 99) "99+" else "$count", color = colors.onDestructive, style = MaterialTheme.typography.labelSmall)
    }
}

/** iOS sidebar fill: a shade under the paper so the drawer reads as its own layer. */
private val SidebarFill: Color @Composable get() = if (LocalImpoColors.current === DarkImpoColors) Color(0xFF141816) else Color(0xFFEBE9E2)

/** iOS conversation row date: "Just now", "5m ago", "3h ago", "2d ago", then "3w ago", "2mo ago" or "1y ago". */
internal fun sidebarModifiedLabel(value: String?, now: java.time.Instant = java.time.Instant.now()): String {
    val at = runCatching { java.time.Instant.parse(value) }.getOrNull() ?: return shortDate(value ?: "")
    val seconds = maxOf(0L, java.time.Duration.between(at, now).seconds)
    return when {
        seconds < 60 -> "Just now"
        seconds < 3_600 -> "${seconds / 60}m ago"
        seconds < 86_400 -> "${seconds / 3_600}h ago"
        seconds < 604_800 -> "${seconds / 86_400}d ago"
        seconds < 2_592_000 -> "${seconds / 604_800}w ago"
        seconds < 31_536_000 -> "${seconds / 2_592_000}mo ago"
        else -> "${seconds / 31_536_000}y ago"
    }
}

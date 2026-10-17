package ai.impo.ui

import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.animateFloatAsState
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
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import ai.impo.data.AppState
import ai.impo.data.AppViewModel
import kotlin.math.roundToInt

/** The conversation stays mounted while the leading panel pushes it aside. */
@Composable internal fun ChatDrawer(open: Boolean, onOpenChange: (Boolean) -> Unit, enabled: Boolean,
    sidebar: @Composable () -> Unit, content: @Composable () -> Unit) {
    val focus = LocalFocusManager.current
    val density = LocalDensity.current
    var drag by remember { mutableFloatStateOf(0f) }
    val openNow by rememberUpdatedState(open)
    val change by rememberUpdatedState(onOpenChange)
    LaunchedEffect(open) { if (open) focus.clearFocus() }
    LaunchedEffect(enabled) { if (!enabled) { drag = 0f; onOpenChange(false) } }
    BackHandler(open) { onOpenChange(false) }
    BoxWithConstraints(Modifier.fillMaxSize().clip(RoundedCornerShape(0.dp))) {
        val width = minOf(360.dp, maxWidth * .8f)
        val pixels = with(density) { width.toPx() }
        val settled by animateFloatAsState(if (open) pixels else 0f, tween(240), label = "Chat drawer")
        val offset = (settled + drag).coerceIn(0f, pixels)
        fun gesture(modifier: Modifier) = modifier.pointerInput(enabled, pixels) {
            if (enabled) detectHorizontalDragGestures(
                onHorizontalDrag = { change, amount ->
                    change.consume()
                    drag = (drag + amount).coerceIn(if (openNow) -pixels else 0f, if (openNow) 0f else pixels)
                },
                onDragEnd = { change((if (openNow) pixels else 0f) + drag > pixels * .5f); drag = 0f },
                onDragCancel = { drag = 0f })
        }
        if (offset > 0) Box(gesture(Modifier.width(width).fillMaxHeight().background(LocalImpoColors.current.sidebar)
            .semantics { paneTitle = "Sidebar" }.testTag("sidebar.panel"))) { sidebar() }
        Box(Modifier.fillMaxSize().offset { IntOffset(offset.roundToInt(), 0) }
            .clip(RoundedCornerShape(if (offset > 0) 28.dp else 0.dp)).background(Paper)) {
            Box(if (open) Modifier.clearAndSetSemantics { } else Modifier) { content() }
            if (open) Box(gesture(Modifier.fillMaxSize().background(Color.Black.copy(alpha = .12f))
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

@Composable internal fun ChatSidebar(vm: AppViewModel, state: AppState, go: (String) -> Unit, onNewTask: () -> Unit) {
    var search by rememberSaveable { mutableStateOf("") }
    val rows = state.tasks.filter { search.isBlank() || it.title.contains(search, ignoreCase = true) }
        .sortedByDescending { it.updatedAt ?: it.createdAt }
    LaunchedEffect(Unit) { vm.refreshTasks() }
    Column(Modifier.fillMaxSize().safeDrawingPadding()) {
        Row(Modifier.fillMaxWidth().padding(start = 20.dp, end = 12.dp, top = 4.dp, bottom = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            AssistantAvatar(state.profile.avatar, 28)
            Spacer(Modifier.width(10.dp))
            Text(state.profile.assistantName, style = MaterialTheme.typography.titleMedium, maxLines = 1, modifier = Modifier.weight(1f))
            TextButton(onClick = { go("plan") }, modifier = Modifier.testTag("sidebar.plan")) { PlanBadge(state.profile.planPro) }
            IconButton(onClick = { go("settings") }, modifier = Modifier.testTag("sidebar.settings")) { Icon(ImpoIcons.Settings, "Settings") }
        }
        LazyColumn(Modifier.weight(1f).testTag("sidebar.list"), contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp)) {
            item { SidebarLink("Main Chat", ImpoIcons.MessageCircle, "sidebar.chat", true) { go("chat") } }
            item { SidebarLink("Today", ImpoIcons.Newspaper, "sidebar.feed") { go("brief") } }
            item { SidebarLink("Gadgets", ImpoIcons.Waypoints, "sidebar.gadgets") { go("gadgets") } }
            item { SidebarLink("Rewind", ImpoIcons.History, "sidebar.memories") { go("memories") } }
            item { HorizontalDivider(Modifier.padding(horizontal = 12.dp, vertical = 20.dp), color = Border) }
            item { Row(Modifier.fillMaxWidth().padding(start = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("Conversations", style = MaterialTheme.typography.labelMedium, color = Muted, modifier = Modifier.weight(1f))
                IconButton(onClick = vm::refreshTasks, modifier = Modifier.testTag("sidebar.refresh")) { Icon(ImpoIcons.RefreshCw, "Refresh conversations", Modifier.size(18.dp), tint = Muted) }
            } }
            item { SidebarLink("Triggers", ImpoIcons.Clock, "sidebar.scheduled") { go("scheduled-tasks") } }
            if (!state.tasksLoaded && state.errors["tasks"] == null) item { ImpoLoading("Loading conversations…") }
            if (state.errors["tasks"] != null) item { ErrorNotice(state.errors["tasks"], vm::refreshTasks) }
            state.pendingTask?.let { pending -> item {
                Column(Modifier.padding(12.dp)) {
                    Text("A conversation is waiting to be recovered", style = MaterialTheme.typography.titleSmall)
                    Text(pending, maxLines = 2, color = Muted)
                    TextButton(onClick = { vm.recoverTask { go("task/$it") } }, enabled = "createTask" !in state.busy) { Text("Recover conversation") }
                    ErrorNotice(state.errors["createTask"])
                }
            } }
            if (state.tasksLoaded && state.tasks.isEmpty() && state.errors["tasks"] == null) item {
                Text("Start a conversation to explore something new.", color = Muted,
                    modifier = Modifier.padding(12.dp).testTag("sidebar.empty"))
            } else if (rows.isEmpty() && search.isNotBlank()) item { Text("No matching conversations", color = Muted, modifier = Modifier.padding(12.dp)) }
            items(rows, key = { it.taskId }) { task ->
                Row(Modifier.fillMaxWidth().clickable { go("task/${task.taskId}") }
                    .testTag("task.${task.taskId}").padding(horizontal = 12.dp, vertical = 12.dp).heightIn(min = 44.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(task.title, style = MaterialTheme.typography.bodyMedium, maxLines = 2)
                        Text(if (task.status in setOf("queued", "in_progress")) "In progress" else shortDate(task.updatedAt ?: task.createdAt),
                            style = MaterialTheme.typography.bodySmall, color = Muted)
                    }
                    if (task.status in setOf("queued", "in_progress")) Box(Modifier.padding(start = 8.dp).size(6.dp).background(Forest, RoundedCornerShape(3.dp)))
                    if (task.status == "failed") Icon(ImpoIcons.CircleAlert, "Failed", Modifier.padding(start = 8.dp).size(16.dp), tint = Muted)
                }
            }
        }
        Row(Modifier.fillMaxWidth().imePadding().padding(16.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedTextField(search, { search = it }, placeholder = { Text("Search conversations") }, singleLine = true,
                shape = RoundedCornerShape(28.dp), modifier = Modifier.weight(1f).testTag("sidebar.search"),
                colors = OutlinedTextFieldDefaults.colors(unfocusedBorderColor = Color.Transparent, unfocusedContainerColor = RaisedPaper, focusedContainerColor = RaisedPaper))
            FilledTonalIconButton(onClick = onNewTask, modifier = Modifier.size(48.dp).testTag("sidebar.newTask")) { Icon(ImpoIcons.SquarePen, "New conversation") }
        }
    }
}

@Composable private fun SidebarLink(title: String, icon: ImageVector, tag: String, active: Boolean = false, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).background(if (active) MaterialTheme.colorScheme.onSurface.copy(alpha = .06f) else Color.Transparent)
        .clickable(onClick = onClick).semantics { selected = active }.testTag(tag)
        .heightIn(min = 44.dp).padding(horizontal = 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Icon(icon, null, Modifier.size(20.dp))
        Text(title, style = MaterialTheme.typography.bodyMedium)
    }
}

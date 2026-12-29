package ai.impo.ui

import ai.impo.displayName
import ai.impo.R
import ai.impo.appString
import ai.impo.client.GroupTasks
import ai.impo.client.GroupTriggerList
import ai.impo.client.ScheduledTask
import ai.impo.client.TaskActivityTime
import ai.impo.client.TaskSummary
import ai.impo.data.AppState
import ai.impo.data.AppViewModel
import ai.impo.interfaceLocale
import ai.impo.localePattern
import android.content.Context
import android.icu.text.MeasureFormat
import android.icu.util.Measure
import android.icu.util.MeasureUnit
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import java.security.MessageDigest
import java.time.Instant
import java.time.ZoneId

@OptIn(ExperimentalMaterial3Api::class)
@Composable internal fun GroupTasksPage(vm: AppViewModel, state: AppState, go: (String) -> Unit, onNewTask: () -> Unit) {
    val scope = state.account?.contextScope
    val personal = state.activeFamily == null
    ShowsResource(vm, scope, "schedules")
    ShowsResource(vm, scope, "userModel")
    val goals = remember(state.goals, state.leavingGoals) { state.goals.orEmpty().filter { it.id !in state.leavingGoals } }
    var removing by remember(scope) { mutableStateOf<ai.impo.client.UserModelThread?>(null) }
    val focus = LocalFocusManager.current
    var triggersExpanded by rememberFold("triggers", scope)
    var pausedExpanded by rememberFold("paused", scope)
    val triggers = remember(state.schedules) { GroupTriggerList(state.schedules, "") }
    val rows = remember(state.tasks, state.gadgets) { GroupTasks.tasks(state.tasks, state.gadgets, "") }
    val schedulesBusy = "schedules" in state.busy
    val pull = rememberPullRefresh(schedulesBusy || "tasks" in state.busy) { vm.refreshSchedules(); vm.refreshTasks(); vm.refreshUserModel() }
    var now by remember { mutableStateOf(Instant.now()) }
    VisibleLaunchedEffect(Unit) { while (true) { now = Instant.now(); delay(60_000) } }
    val open = remember(go) { { taskId: String -> focus.clearFocus(); go("task/$taskId") } }
    Column(Modifier.fillMaxSize().testTag("group.tasks")) {
        PullToRefreshBox(isRefreshing = pull.refreshing, onRefresh = pull.onRefresh, modifier = Modifier.weight(1f)) {
            LazyColumn(Modifier.fillMaxSize().frostedScrollEdges(top = 8.dp, bottom = 24.dp).testTag("task.list"),
                contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 16.dp)) {
                item(key = "goals.header") { GoalsHeader(goals.size) }
                val goalFailure = state.errors["goals"] ?: state.errors["userModel"].takeIf { state.goals == null }
                if (goalFailure != null) item(key = "goals.error") {
                    Text(goalFailure, style = MaterialTheme.typography.bodySmall, color = Muted, modifier = Modifier.statusRow().testTag("goal.error"))
                } else if (state.goals == null) item(key = "goals.loading") {
                    Row(Modifier.statusRow().testTag("goal.loading")) { ImpoLoadingIndicator(Modifier.size(18.dp)) }
                }
                if (state.goals != null && goals.isEmpty()) item(key = "goals.empty") {
                    Text(stringResource(R.string.goals_empty), style = MaterialTheme.typography.bodySmall, color = Muted, modifier = Modifier.statusRow().testTag("goal.empty"))
                }
                items(goals, key = { "goal:${it.id}" }) { goal -> GoalRow(goal, { vm.finishGoal(goal.id) }) { removing = goal } }
                item(key = "goals.divider") { HorizontalDivider(Modifier.padding(horizontal = 12.dp, vertical = 8.dp), thickness = 0.5.dp, color = Border) }
                item(key = "triggers.header") {
                    TriggersHeader(triggers, triggersExpanded, { triggersExpanded = !triggersExpanded }, canCreate = personal) { focus.clearFocus(); go("schedule/new") }
                }
                val failure = state.errors["schedules"]
                if (failure != null) item(key = "triggers.error") {
                    Text(failure, style = MaterialTheme.typography.bodySmall, color = Muted, modifier = Modifier.statusRow().testTag("schedule.error"))
                } else if (triggers.count == 0) item(key = "triggers.empty") {
                    if (schedulesBusy && !state.schedulesLoaded) Row(Modifier.statusRow().testTag("schedule.loading"), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        ImpoLoadingIndicator(Modifier.size(18.dp)); Text(stringResource(R.string.scheduled_task_loading_triggers), color = Muted, style = MaterialTheme.typography.bodySmall)
                    } else Text(when {
                        triggers.paused.isNotEmpty() || triggers.missed.isNotEmpty() -> stringResource(R.string.group_tasks_no_active_triggers)
                        else -> stringResource(R.string.group_tasks_no_triggers)
                    }, style = MaterialTheme.typography.bodySmall, color = Muted, modifier = Modifier.statusRow().testTag("schedule.empty"))
                }
                items(triggers.rows(triggersExpanded), key = { "trigger:${it.id}" }) { value -> TriggerRow(value) { focus.clearFocus(); go("schedule/${value.id}") } }
                if (triggers.canFold) item(key = "triggers.fold") {
                    Text(foldLabel(triggers, triggersExpanded), color = Forest, style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium),
                        modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).clickable(role = Role.Button) { triggersExpanded = !triggersExpanded }
                            .heightIn(min = 44.dp).wrapContentHeight(Alignment.CenterVertically).padding(horizontal = 12.dp).testTag("schedule.foldRow"))
                }
                items(triggers.missed, key = { "missed:${it.id}" }) { value -> TriggerRow(value) { focus.clearFocus(); go("schedule/${value.id}") } }
                if (triggers.paused.isNotEmpty()) {
                    item(key = "paused.header") { PausedHeader(triggers.paused.size, pausedExpanded) { pausedExpanded = !pausedExpanded } }
                    if (pausedExpanded) items(triggers.paused, key = { "paused:${it.id}" }) { value -> TriggerRow(value) { focus.clearFocus(); go("schedule/${value.id}") } }
                }
                item(key = "divider") { HorizontalDivider(Modifier.padding(horizontal = 12.dp, vertical = 8.dp), thickness = 0.5.dp, color = Border) }
                val tasksFailure = state.errors["tasks"]
                if (!state.tasksLoaded && tasksFailure == null) item(key = "tasks.loading") {
                    Row(Modifier.statusRow().testTag("task.loading"), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        ImpoLoadingIndicator(Modifier.size(18.dp)); Text(stringResource(R.string.group_tasks_loading_tasks), color = Muted, style = MaterialTheme.typography.bodySmall)
                    }
                }
                if (tasksFailure != null) item(key = "tasks.error") {
                    Column(Modifier.padding(horizontal = 12.dp)) {
                        Text(tasksFailure, style = MaterialTheme.typography.bodySmall, color = Muted, modifier = Modifier.testTag("task.error"))
                        TextButton(onClick = vm::refreshTasks, modifier = Modifier.heightIn(min = 44.dp).testTag("task.retry"),
                            colors = ButtonDefaults.textButtonColors(contentColor = Forest)) { Text(stringResource(R.string.common_try_again)) }
                    }
                }
                if (state.tasksLoaded && tasksFailure == null && rows.isEmpty()) item(key = "tasks.empty") {
                    Text(stringResource(R.string.group_tasks_no_tasks), style = MaterialTheme.typography.bodyMedium, color = Muted, modifier = Modifier.statusRow().testTag("task.empty"))
                }
                items(rows, key = { "task:${it.taskId}" }) { task ->
                    GroupTaskRow(task, now, open)
                }
            }
        }
        if (state.groupWaiting) Text(stringResource(R.string.nav_shell_invite_to_start_chatting), style = MaterialTheme.typography.bodyMedium, color = Muted,
            modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp).testTag("task.new.reason"))
        else if (personal) PrimaryCapsule(stringResource(R.string.chat_new_task), { focus.clearFocus(); onNewTask() },
            Modifier.padding(horizontal = 16.dp, vertical = 8.dp).testTag("task.new"), icon = ImpoIcons.SquarePen)
    }
    removing?.let { goal ->
        ConfirmRemoval(stringResource(R.string.goals_remove_question), stringResource(R.string.goals_remove_detail, agentReference(state.profile), goal.title),
            { removing = null }, confirmLabel = stringResource(R.string.goals_remove)) { removing = null; vm.removeGoal(goal.id) }
    }
}

@Composable private fun TriggersHeader(list: GroupTriggerList, expanded: Boolean, toggle: () -> Unit, canCreate: Boolean, create: () -> Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min = 52.dp).padding(start = 12.dp), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(Modifier.semantics(mergeDescendants = true) { heading() }, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(stringResource(R.string.common_triggers).uppercase(interfaceLocale()), style = MaterialTheme.typography.labelSmall, color = Muted)
            Text(ai.impo.interfaceInteger(list.count), style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"), color = Muted)
        }
        Spacer(Modifier.weight(1f))
        if (list.canFold) IconButton(onClick = toggle, modifier = Modifier.size(44.dp).testTag("schedule.fold")) {
            Icon(ImpoIcons.ChevronDown, foldLabel(list, expanded), Modifier.size(17.dp).rotate(if (expanded) 180f else 0f), tint = QuietIcon)
        }
        if (canCreate) GlassCircleButton(ImpoIcons.Plus, stringResource(R.string.scheduled_task_new_trigger), create, Modifier.testTag("schedule.new"))
    }
}

@Composable private fun PausedHeader(count: Int, expanded: Boolean, toggle: () -> Unit) {
    val state = if (expanded) appString(R.string.group_tasks_show_less) else appString(R.string.group_tasks_paused_count, count)
    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).clickable(role = Role.Button, onClick = toggle)
        .semantics(mergeDescendants = true) { stateDescription = state }.heightIn(min = 44.dp).padding(horizontal = 12.dp).testTag("schedule.paused"),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(stringResource(R.string.group_tasks_paused_count, count), style = MaterialTheme.typography.bodyMedium, color = Muted, modifier = Modifier.weight(1f))
        Icon(ImpoIcons.ChevronDown, null, Modifier.size(15.dp).rotate(if (expanded) 180f else 0f), tint = QuietIcon)
    }
}

@Composable internal fun TriggerRow(value: ScheduledTask, open: () -> Unit) {
    val active = GroupTasks.isActive(value)
    val missed = GroupTasks.isMissed(value)
    val status = when {
        missed -> stringResource(R.string.schedule_missed, scheduleDate(value.missedAt, value.schedule.timeZone))
        !value.enabled -> stringResource(R.string.scheduled_task_paused)
        !active -> stringResource(R.string.scheduled_task_completed)
        else -> appString(R.string.scheduled_task_next_1_s, scheduleDate(value.nextRunAt, value.schedule.timeZone))
    }
    val icon = if (missed) ImpoIcons.CircleAlert else if (!value.enabled) ImpoIcons.CirclePause else if (!active) ImpoIcons.CircleCheck else if (value.isReminder) ImpoIcons.Bell else ImpoIcons.Clock3
    Row(Modifier.fillMaxWidth().heightIn(min = 52.dp).clip(RoundedCornerShape(12.dp)).clickable(onClick = open)
        .padding(horizontal = 12.dp, vertical = 6.dp).testTag("schedule.${value.id}"),
        horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.width(24.dp), contentAlignment = Alignment.Center) {
            Icon(icon, if (value.isReminder) stringResource(R.string.scheduled_task_reminder) else stringResource(R.string.scheduled_task_trigger), Modifier.size(19.dp), tint = QuietIcon)
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(value.title, style = MaterialTheme.typography.titleMedium, color = if (active) Ink else Muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(status, style = MaterialTheme.typography.labelMedium, color = Muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
            value.author?.takeIf { it.isFamily }?.let { author ->
                Text(stringResource(R.string.trigger_created_by, author.displayName), style = MaterialTheme.typography.labelMedium, color = Muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
        Icon(ImpoIcons.ChevronRight, null, Modifier.size(14.dp), tint = QuietIcon)
    }
}

@Composable private fun GroupTaskRow(task: TaskSummary, now: Instant, open: (String) -> Unit) {
    val title = remember(task.title) { ai.impo.client.SidebarTasks.title(task) }
    val time = remember(task.updatedAt, task.createdAt, now) {
        GroupTasks.activityAt(task)?.let { taskActivityLabel(TaskActivityTime.of(it, now, ZoneId.systemDefault())) }
    }
    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).clickable { open(task.taskId) }.testTag("task.${task.taskId}")
        .heightIn(min = 48.dp).padding(horizontal = 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(title, style = MaterialTheme.typography.bodyLarge.copy(lineHeight = 22.sp), color = Ink, maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f, fill = false))
        }
        if (task.scheduleId != null) Icon(ImpoIcons.Clock, stringResource(R.string.scheduled_task_trigger), Modifier.size(14.dp), tint = QuietIcon)
        if (time != null) Text(time, style = MaterialTheme.typography.bodyMedium, color = Muted, maxLines = 1, softWrap = false,
            modifier = Modifier.testTag("task.${task.taskId}.time"))
    }
}

internal fun taskActivityLabel(time: TaskActivityTime): String {
    val locale = interfaceLocale()
    val units = MeasureFormat.getInstance(locale, MeasureFormat.FormatWidth.SHORT)
    return when (time) {
        TaskActivityTime.JustNow -> appString(R.string.group_tasks_just_now)
        is TaskActivityTime.Minutes -> units.format(Measure(time.count, MeasureUnit.MINUTE))
        is TaskActivityTime.Hours -> units.format(Measure(time.count, MeasureUnit.HOUR))
        TaskActivityTime.Yesterday -> appString(R.string.common_yesterday)
        is TaskActivityTime.Day -> time.date.format(localePattern(if (time.showsYear) "yMMMd" else "MMMd", locale))
    }
}

private fun foldLabel(list: GroupTriggerList, expanded: Boolean): String =
    if (expanded) appString(R.string.group_tasks_show_less) else appString(R.string.group_tasks_show_all, list.count)

private fun Modifier.statusRow(): Modifier = fillMaxWidth().heightIn(min = 44.dp).wrapContentHeight(Alignment.CenterVertically).padding(horizontal = 12.dp)

@Composable private fun rememberFold(name: String, scope: String?): MutableState<Boolean> {
    val context = LocalContext.current
    val key = remember(name, scope) { "$name.${foldKey(scope ?: "none")}" }
    val preferences = remember(context) { context.applicationContext.getSharedPreferences("impo.group_tasks", Context.MODE_PRIVATE) }
    val value = remember(key) { mutableStateOf(preferences.getBoolean(key, false)) }
    LaunchedEffect(key) { snapshotFlow { value.value }.collect { preferences.edit().putBoolean(key, it).apply() } }
    return value
}

private fun foldKey(scope: String): String =
    MessageDigest.getInstance("SHA-256").digest(scope.toByteArray()).joinToString("") { "%02x".format(it) }.take(32)

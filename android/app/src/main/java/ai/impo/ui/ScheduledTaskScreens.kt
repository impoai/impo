package ai.impo.ui

import android.app.DatePickerDialog
import android.app.TimePickerDialog
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import java.time.format.FormatStyle
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.compose.ui.layout.layout
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.clickable
import ai.impo.client.*
import ai.impo.data.AppState
import ai.impo.data.AppViewModel
import java.time.*
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.UUID

private fun scheduleDate(value: String?, zone: String): String = value?.let {
    runCatching { Instant.parse(it).atZone(ZoneId.of(zone)).format(DateTimeFormatter.ofPattern("MMM d, yyyy · HH:mm", Locale.ENGLISH)) }.getOrDefault("No upcoming run")
} ?: "No upcoming run"

@OptIn(ExperimentalMaterial3Api::class)
@Composable fun ScheduledTasksScreen(vm: AppViewModel, state: AppState, go: (String) -> Unit, back: () -> Unit) {
    ShowsResource(vm, state.account?.contextScope, "schedules")
    val loading = "schedules" in state.busy
    val failure = state.errors["schedules"]
    Column(Modifier.fillMaxSize()) {
        PageHeader("Triggers", back = back, space = state.spaceName, actions = {
            GlassCircleButton(ImpoIcons.Plus, "New trigger", { go("schedule/new") }, Modifier.testTag("schedule.new"))
        })
        PullToRefreshBox(isRefreshing = loading && state.schedules.isNotEmpty(), onRefresh = { vm.refreshSchedules() }, modifier = Modifier.weight(1f)) {
        // iOS Triggers: heading, an inline loading line, the rows (title, next run, repeat · zone) and always a New trigger button.
        LazyColumn(contentPadding = PaddingValues(start = 22.dp, end = 22.dp, top = 16.dp, bottom = 32.dp), verticalArrangement = Arrangement.spacedBy(4.dp), modifier = Modifier.fillMaxSize()) {
            item { PageHeading("Make time for what matters", eyebrow = "Triggers", subtitle = "Choose when a conversation starts, or when Impo reminds you. Triggers run even when the app is closed.", modifier = Modifier.padding(bottom = 16.dp)) }
            if (failure != null) item { LoadFailureCard(failure) { vm.refreshSchedules() } }
            if (state.schedules.isEmpty() && loading) item {
                Row(Modifier.padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    ImpoLoadingIndicator(Modifier.size(18.dp)); Text("Loading triggers…", color = Muted, style = MaterialTheme.typography.bodyMedium)
                }
            }
            items(state.schedules, key = { it.id }) { value ->
                val status = if (!value.enabled) "Paused" else if (value.nextRunAt == null) "Completed" else "Next: ${scheduleDate(value.nextRunAt, value.schedule.timeZone)}"
                val icon = if (value.isReminder) { if (value.enabled) ImpoIcons.Bell else ImpoIcons.BellOff } else if (value.enabled) ImpoIcons.Clock3 else ImpoIcons.CirclePause
                val repeat = value.schedule.frequency.replaceFirstChar { it.uppercase() }
                Row(Modifier.bleed(12.dp).heightIn(min = 56.dp).clip(RoundedCornerShape(12.dp)).clickable { go("schedule/${value.id}") }
                    .padding(12.dp).testTag("schedule.${value.id}"), horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.width(24.dp), contentAlignment = Alignment.Center) { Icon(icon, if (value.isReminder) "Reminder" else "Trigger", Modifier.size(19.dp), tint = QuietIcon) }
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                        Text(value.title, style = MaterialTheme.typography.titleMedium, color = Ink)
                        Text("${if (value.isReminder) "Reminder · " else ""}$status", style = MaterialTheme.typography.labelMedium, color = Muted)
                        Text(listOfNotNull("$repeat · ${value.schedule.timeZone}", ai.impo.client.familyItemAuthor(value.author)?.let { "Created by $it" }).joinToString(" · "), style = MaterialTheme.typography.labelMedium, color = Muted)
                    }
                    Icon(ImpoIcons.ChevronRight, null, Modifier.size(14.dp), tint = QuietIcon)
                }
            }
            item { PrimaryCapsule("New trigger", { go("schedule/new") }, Modifier.padding(top = 16.dp), icon = ImpoIcons.Plus) }
        }
        }
    }
}

@Composable fun ScheduledTaskEditor(vm: AppViewModel, state: AppState, id: String, go: (String) -> Unit, back: () -> Unit) {
    val owner = state.account?.contextScope
    val context = LocalContext.current
    var title by remember(id, owner) { mutableStateOf("") }
    var goal by remember(id, owner) { mutableStateOf("") }
    var action by remember(id, owner) { mutableStateOf(ScheduleAction.RUN) }
    var frequency by remember(id, owner) { mutableStateOf("daily") }
    var zone by remember(id, owner) { mutableStateOf(ZoneId.systemDefault().id) }
    var date by remember(id, owner) { mutableStateOf(LocalDate.now().plusDays(1)) }
    var time by remember(id, owner) { mutableStateOf(LocalTime.of(9, 0)) }
    var days by remember(id, owner) { mutableStateOf(listOf(1, 2, 3, 4, 5)) }
    var enabled by remember(id, owner) { mutableStateOf(true) }
    var ready by remember(id, owner) { mutableStateOf(id == "new") }
    var deleting by remember(id, owner) { mutableStateOf(false) }
    var requestId by remember(id, owner) { mutableStateOf(UUID.randomUUID().toString()) }
    var pending by remember(id, owner) { mutableStateOf<ScheduledTaskInput?>(null) }
    var source by remember(id, owner) { mutableStateOf<ScheduledTask?>(null) }
    val saving = "scheduleSave" in state.busy
    val editable = ready && !saving && pending == null
    val validZone = runCatching { ZoneId.of(zone) }.getOrNull()
    val at = validZone?.let { LocalDateTime.of(date, time).atZone(it).toInstant() }
    val reminder = action == ScheduleAction.NOTIFY
    val noun = if (reminder) "reminder" else "trigger"
    val input = ScheduledTaskInput(title.trim(), goal.trim(), action, TaskSchedule(frequency, zone,
        if (frequency == "once") at?.toString() else null, if (frequency == "once") null else time.format(DateTimeFormatter.ofPattern("HH:mm")),
        if (frequency == "weekly") days.sorted() else emptyList()), enabled)
    val valid = title.isNotBlank() && title.length <= 120 && goal.isNotBlank() && goal.length <= 4000 && validZone != null &&
        (frequency != "weekly" || days.isNotEmpty()) && (!enabled || frequency != "once" || at?.isAfter(Instant.now()) == true || input == source?.input)
    fun load() {
        ready = false; source = null
        vm.openSchedule(id) { value ->
            source = value
            title = value.title; goal = value.goal; action = value.action; frequency = value.schedule.frequency; zone = value.schedule.timeZone; enabled = value.enabled
            days = value.schedule.weekdays.ifEmpty { listOf(1, 2, 3, 4, 5) }
            if (value.schedule.runAt != null) {
                val local = Instant.parse(value.schedule.runAt).atZone(ZoneId.of(zone)); date = local.toLocalDate(); time = local.toLocalTime().withSecond(0).withNano(0)
            } else { time = LocalTime.parse(value.schedule.time ?: "09:00") }
            ready = true
        }
    }
    LaunchedEffect(id, owner) { vm.dismissError("scheduleSave"); if (id != "new") load() }
    BackHandler(enabled = saving) { /* Keep the submitted command attached until the response arrives. */ }
    val saveLabel = if (saving) "Saving…" else if (pending != null) "Retry save" else "Save"
    fun save() {
        val command = pending ?: input; pending = command
        vm.saveSchedule(source, requestId, command, rejected = { pending = null; requestId = UUID.randomUUID().toString() }, saved = back)
    }
    Column(Modifier.fillMaxSize()) {
        PageHeader(if (id == "new") "New $noun" else "Edit $noun", back = { if (deleting) deleting = false else if (!saving) back() })
        if (deleting && source != null) {
            BackHandler { deleting = false }
            Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 56.dp)) {
                DestructiveConfirmation(ImpoIcons.Trash2, "Delete this $noun?", if (reminder) "Future reminders will stop." else "Future runs will stop. Existing results will stay in Conversations.",
                    "Delete $noun", false, onConfirm = { deleting = false; source?.let { vm.deleteSchedule(it, back) } }, onCancel = { deleting = false })
            }
            return@Column
        }
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = 24.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(18.dp)) {
            PageHeading(source?.title ?: if (id == "new") "New $noun" else noun.replaceFirstChar { it.uppercase() }, eyebrow = if (id == "new") null else "Edit $noun")
            ErrorNotice(state.errors["scheduleDetail"], { load() })
            ErrorNotice(state.errors["scheduleSave"])
            if (pending != null && !saving) Text("Couldn't confirm the save. Retry to safely recover the same request.", color = Muted)
            if (source != null && pending == null && state.errors["scheduleSave"] != null) TextButton(onClick = { load() }) { Text("Reload $noun") }
            if (!ready) ImpoLoadingIndicator()
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                FieldCaption("When it's time")
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf(ScheduleAction.RUN to "Start a conversation", ScheduleAction.NOTIFY to "Remind me").forEach { (value, label) ->
                        Pill(label, action == value, editable, Modifier.testTag("schedule.action.$value")) { action = value }
                    }
                }
            }
            StudyField("A short title", title, { title = it }, Modifier.testTag("schedule.title"), enabled = editable, isError = title.length > 120)
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                StudyField(if (reminder) "Reminder" else "What should Impo do?", goal, { goal = it }, Modifier.testTag("schedule.goal"), enabled = editable, singleLine = false, minLines = 3, isError = goal.length > 4000)
                Text(if (reminder) "Impo sends the title and this text as a notification at the time you choose." else "Include the details each run will need. Each result gets its own conversation.",
                    color = Muted, style = MaterialTheme.typography.labelMedium)
            }
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                FieldCaption("Repeat")
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf("once" to "Once", "daily" to "Every day", "weekly" to "Every week").forEach { (value, label) ->
                        Pill(label, frequency == value, editable, Modifier.testTag("schedule.frequency.$value")) { frequency = value }
                    }
                }
            }
            if (frequency == "weekly") Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                FieldCaption("Repeat on")
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf("Monday", "Tuesday", "Wednesday", "Thursday", "Friday", "Saturday", "Sunday").forEachIndexed { index, label ->
                        val day = index + 1
                        Pill(label.take(3), day in days, editable, description = label) { days = if (day in days) days - day else (days + day).distinct() }
                    }
                }
                if (days.isEmpty()) Text("Choose at least one day.", color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.labelMedium)
            }
            if (frequency == "once") PickerField(if (reminder) "Date" else "Run at", date.format(DateTimeFormatter.ofPattern("MMM d, yyyy", Locale.ENGLISH)), editable) {
                DatePickerDialog(context, { _, year, month, day -> date = LocalDate.of(year, month + 1, day) }, date.year, date.monthValue - 1, date.dayOfMonth).show()
            }
            PickerField("Time", time.format(DateTimeFormatter.ofLocalizedTime(FormatStyle.SHORT)), editable) {
                TimePickerDialog(context, { _, hour, minute -> time = LocalTime.of(hour, minute) }, time.hour, time.minute, true).show()
            }
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                StudyField("Time zone", zone, { zone = it }, enabled = editable, isError = validZone == null, placeholder = "For example, Asia/Shanghai")
                TextButton(onClick = { zone = ZoneId.systemDefault().id }, enabled = editable, modifier = Modifier.heightIn(min = 48.dp)) { Text("Use this phone's time zone") }
            }
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(if (reminder) "Reminder enabled" else "Trigger enabled", Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
                Switch(enabled, { enabled = it }, enabled = editable, modifier = Modifier.testTag("schedule.enabled"))
            }
            Text(if (reminder) "The reminder keeps this time zone when you travel. A one-time reminder is removed once it's sent."
                else "The trigger keeps this time zone when you travel. If a run is still working, the next occurrence is skipped.", color = Muted, style = MaterialTheme.typography.labelMedium)
            if (enabled && frequency == "once" && at?.isAfter(Instant.now()) != true && input != source?.input) Text("Choose a future time.", color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.labelMedium)
            PrimaryCapsule(saveLabel, { save() }, Modifier.testTag("schedule.save"), enabled = ready && !saving && (pending != null || valid))
            source?.let { saved ->
                HorizontalDivider(color = Border)
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Eyebrow(if (saved.isReminder) "Next reminder" else "Next run")
                    Text(if (saved.enabled) scheduleDate(saved.nextRunAt, saved.schedule.timeZone) else "Paused", style = MaterialTheme.typography.titleMedium)
                }
                Eyebrow(if (saved.isReminder) "History" else "Run history")
                ErrorNotice(state.errors["scheduleHistory"], { vm.loadScheduleHistory(id) })
                if (state.scheduleRuns.isEmpty() && "scheduleHistory" !in state.busy) Text(if (saved.isReminder) "No reminders sent yet" else "No runs yet", color = Muted)
                Column {
                    state.scheduleRuns.forEach { run -> key(run.id) {
                        StudyRow(scheduleDate(run.scheduledAt, saved.schedule.timeZone),
                            when (run.status) {
                                "skipped_overlap" -> "Skipped — previous run still working"
                                "notified" -> "Reminder sent"
                                else -> run.status.replace('_', ' ').replaceFirstChar { it.uppercase() }
                            },
                            if (run.status == "notified") ImpoIcons.Bell else ImpoIcons.History, onClick = run.taskId?.let { task -> { go("task/$task") } })
                    } }
                }
                if ("scheduleHistory" in state.busy) ImpoLoadingIndicator()
                if (state.scheduleCursor != null) TextButton(onClick = { vm.loadScheduleHistory(id) }, enabled = "scheduleHistory" !in state.busy) { Text("Load earlier runs") }
                TextButton(onClick = { deleting = true }, enabled = !saving, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("schedule.delete")) {
                    Icon(ImpoIcons.Trash2, null, Modifier.size(18.dp), tint = MaterialTheme.colorScheme.error); Spacer(Modifier.width(8.dp))
                    Text("Delete ${if (saved.isReminder) "reminder" else "trigger"}", color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.labelLarge)
                }
                Text(if (saved.isReminder) "Pausing or deleting stops future reminders." else "Pausing or deleting stops future runs. Conversations already started keep their results.", color = Muted, style = MaterialTheme.typography.labelMedium)
            }
            Text(if (reminder) "Control reminder alerts in Settings → Notifications → Reminders." else "Control completion alerts in Settings → Notifications → Triggers.", color = Muted, style = MaterialTheme.typography.labelMedium)
        }
    }
}

@Composable private fun FieldCaption(text: String) { Text(text, style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold), color = Ink) }

/** Study toggle pill: forest when on, sage when off. */
@Composable private fun Pill(label: String, selected: Boolean, enabled: Boolean, modifier: Modifier = Modifier, description: String? = null, onClick: () -> Unit) {
    Surface(onClick = onClick, enabled = enabled, shape = CircleShape, color = if (selected) Forest else Sage,
        contentColor = if (selected) LocalImpoColors.current.onForest else Ink,
        modifier = modifier.heightIn(min = 48.dp).widthIn(min = 48.dp).semantics { this.selected = selected; if (description != null) contentDescription = description }) {
        Box(Modifier.padding(horizontal = 14.dp, vertical = 12.dp), contentAlignment = Alignment.Center) { Text(label, style = MaterialTheme.typography.bodyMedium) }
    }
}

/** A read-only field that opens the system picker. */
@Composable private fun PickerField(label: String, value: String, enabled: Boolean, onClick: () -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(label, style = MaterialTheme.typography.bodyMedium, color = Ink)
        Surface(onClick = onClick, enabled = enabled, shape = RoundedCornerShape(14.dp), color = RaisedPaper, border = BorderStroke(1.dp, Border),
            modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp).semantics { contentDescription = "$label, $value" }) {
            Box(Modifier.padding(horizontal = 16.dp, vertical = 14.dp), contentAlignment = Alignment.CenterStart) { Text(value, style = MaterialTheme.typography.bodyLarge.copy(lineHeight = 22.sp)) }
        }
    }
}

/** iOS `.padding(.horizontal, -n)`: fill the width and reach [n] past both edges, so a row's press surface extends into the page inset. */
internal fun Modifier.bleed(n: androidx.compose.ui.unit.Dp): Modifier = layout { measurable, constraints ->
    val width = constraints.maxWidth + (n * 2).roundToPx()
    val placeable = measurable.measure(constraints.copy(minWidth = width, maxWidth = width))
    layout(constraints.maxWidth, placeable.height) { placeable.place(-n.roundToPx(), 0) }
}

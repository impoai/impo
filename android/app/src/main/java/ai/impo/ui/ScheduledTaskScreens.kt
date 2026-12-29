package ai.impo.ui

import ai.impo.interfaceLocale
import ai.impo.appString
import ai.impo.displayName
import ai.impo.title
import ai.impo.text
import ai.impo.label
import androidx.compose.ui.res.stringResource
import ai.impo.R
import android.app.DatePickerDialog
import android.app.TimePickerDialog
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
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
import ai.impo.client.*
import ai.impo.data.AppState
import ai.impo.data.AppViewModel
import java.time.*
import java.time.format.DateTimeFormatter
import java.util.UUID

internal fun scheduleDate(value: String?, zone: String): String = value?.let {
    runCatching { Instant.parse(it).atZone(ZoneId.of(zone)).format(DateTimeFormatter.ofLocalizedDateTime(java.time.format.FormatStyle.MEDIUM, java.time.format.FormatStyle.SHORT).withLocale(interfaceLocale())) }.getOrDefault(appString(R.string.scheduled_task_no_upcoming_run))
} ?: appString(R.string.scheduled_task_no_upcoming_run)

internal fun scheduledRunStatus(status: String, reminder: Boolean = false): Int = when (status) {
    "queued" -> R.string.parity_run_queued
    "started" -> R.string.parity_run_started
    "running" -> R.string.parity_run_running
    "waiting_device" -> R.string.parity_run_waiting_device
    "completed" -> R.string.scheduled_task_completed
    "failed" -> R.string.parity_run_failed
    "cancelled" -> R.string.parity_run_cancelled
    "notified" -> R.string.scheduled_task_reminder_sent
    "missed" -> if (reminder) R.string.schedule_reminder_missed else R.string.schedule_run_missed
    "skipped_overlap" -> R.string.scheduled_task_skipped_previous_run_still_working
    else -> R.string.parity_run_unavailable
}

@OptIn(ExperimentalLayoutApi::class)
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
    var choosingZone by remember(id, owner) { mutableStateOf(false) }
    var requestId by remember(id, owner) { mutableStateOf(UUID.randomUUID().toString()) }
    var pending by remember(id, owner) { mutableStateOf<ScheduledTaskInput?>(null) }
    var source by remember(id, owner) { mutableStateOf<ScheduledTask?>(null) }
    val saving = "scheduleSave" in state.busy
    val kept = state.schedules.firstOrNull { it.id == id }
    val shown = source ?: kept
    val canEdit = shown?.let { state.groupPermissions.managesItem(it.author) } ?: true
    val editable = ready && !saving && pending == null && canEdit
    val validZone = runCatching { ZoneId.of(zone) }.getOrNull()
    val at = validZone?.let { LocalDateTime.of(date, time).atZone(it).toInstant() }
    val reminder = if (!canEdit) shown.isReminder else action == ScheduleAction.NOTIFY
    val newTitle = stringResource(if (reminder) R.string.scheduled_task_new_reminder else R.string.scheduled_task_new_trigger)
    val editTitle = stringResource(if (reminder) R.string.scheduled_task_edit_reminder else R.string.scheduled_task_edit_trigger)
    val input = ScheduledTaskInput(title.trim(), goal.trim(), action, TaskSchedule(frequency, zone,
        if (frequency == "once") at?.toString() else null, if (frequency == "once") null else time.format(DateTimeFormatter.ofPattern("HH:mm")),
        if (frequency == "weekly") days.sorted() else emptyList()), enabled)
    val valid = title.isNotBlank() && title.length <= 120 && goal.isNotBlank() && goal.length <= 4000 && validZone != null &&
        (frequency != "weekly" || days.isNotEmpty()) && (!enabled || frequency != "once" || at?.isAfter(Instant.now()) == true || input == source?.input)
    val access = state.groupWorkAccess
    val maySave = canEdit && access.allowsSchedule(source != null, (pending ?: input).enabled)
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
    val saveLabel = if (saving) stringResource(R.string.common_saving) else if (pending != null) stringResource(R.string.scheduled_task_retry_save) else stringResource(R.string.common_save)
    fun save() {
        if (!maySave || vm.state.value.account?.contextScope != owner) return
        val command = pending ?: input; pending = command
        vm.saveSchedule(source, requestId, command, rejected = { pending = null; requestId = UUID.randomUUID().toString() }, saved = back)
    }
    if (choosingZone) {
        ScheduleZonePicker(zone, { zone = it; choosingZone = false }, { choosingZone = false })
        return
    }
    Column(Modifier.fillMaxSize()) {
        val pageTitle = if (id == "new") newTitle else if (canEdit) editTitle
            else stringResource(if (reminder) R.string.scheduled_task_reminder else R.string.scheduled_task_trigger)
        PageHeader(pageTitle, back = { if (deleting) deleting = false else if (!saving) back() }, actions = {
            if (canEdit && !deleting) TextButton(onClick = ::save, enabled = maySave && ready && !saving && (pending != null || valid),
                modifier = Modifier.testTag("schedule.save")) { Text(saveLabel) }
        })
        if (deleting && source != null) {
            BackHandler { deleting = false }
            Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 56.dp)) {
                DestructiveConfirmation(ImpoIcons.Trash2, stringResource(if (reminder) R.string.scheduled_task_delete_this_reminder else R.string.scheduled_task_delete_this_trigger), if (reminder) stringResource(R.string.scheduled_task_future_reminders_will_stop) else stringResource(R.string.scheduled_task_future_runs_will_stop_existing),
                    stringResource(if (reminder) R.string.trigger_delete_reminder else R.string.trigger_delete_task), false, onConfirm = { deleting = false; source?.let { vm.deleteSchedule(it, back) } }, onCancel = { deleting = false })
            }
            return@Column
        }
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = 24.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(18.dp)) {
            if (!access.allowsWork) GroupWorkNotice()
            ErrorNotice(state.errors["scheduleDetail"], { load() })
            ErrorNotice(state.errors["scheduleSave"])
            if (pending != null && !saving) Text(stringResource(R.string.scheduled_task_couldnt_confirm_the_save_retry), color = Muted)
            if (source != null && pending == null && state.errors["scheduleSave"] != null) TextButton(onClick = { load() }) { Text(stringResource(if (reminder) R.string.scheduled_task_reload_reminder else R.string.scheduled_task_reload_trigger)) }
            if (!ready && canEdit && state.errors["scheduleDetail"] == null) ImpoLoadingIndicator()
            if (!canEdit && shown != null) FormSection {
                Text(shown.title, style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(top = 12.dp))
                FormNote(shown.goal)
                shown.author?.let { FormNote(stringResource(R.string.parity_schedule_created_by, it.displayName)) }
            }
            if (ready && canEdit) {
                FormSection(footer = stringResource(if (reminder) R.string.parity_reminder_action_help else R.string.parity_trigger_action_help)) {
                    FlowRow(Modifier.padding(vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        listOf(ScheduleAction.RUN to stringResource(R.string.scheduled_task_start_a_task),
                            ScheduleAction.NOTIFY to stringResource(R.string.scheduled_task_remind_me)).forEach { (value, label) ->
                            Pill(label, action == value, editable, Modifier.testTag("schedule.action.$value")) { action = value }
                        }
                    }
                }
                FormSection(stringResource(if (reminder) R.string.scheduled_task_reminder else R.string.parity_schedule_instructions)) {
                    FormField(title, { title = it }, stringResource(if (reminder) R.string.parity_notification_title else R.string.scheduled_task_a_short_title),
                        Modifier.testTag("schedule.title"), enabled = editable)
                    FormDivider()
                    StudyField(stringResource(if (reminder) R.string.parity_reminder_message_label else R.string.scheduled_task_what_should_impo_do_question),
                        goal, { goal = it }, Modifier.padding(vertical = 8.dp).testTag("schedule.goal"),
                        enabled = editable, singleLine = false, minLines = if (reminder) 2 else 4, isError = goal.length > 4000)
                    if (!reminder) FormNote(stringResource(R.string.scheduled_task_include_the_details_each_run))
                }
                val repeatOptions = listOf("once" to stringResource(R.string.scheduled_task_once),
                    "daily" to stringResource(R.string.scheduled_task_every_day),
                    "weekly" to stringResource(R.string.scheduled_task_every_week))
                var pickingRepeat by remember { mutableStateOf(false) }
                val timeZoneFooter = stringResource(if (reminder) R.string.scheduled_task_the_reminder_keeps_this_time
                    else R.string.scheduled_task_the_trigger_keeps_this_time)
                FormSection(stringResource(if (reminder) R.string.parity_schedule_when else R.string.scheduled_task_trigger), timeZoneFooter) {
                    Box {
                        PickerField(stringResource(R.string.scheduled_task_repeat), repeatOptions.firstOrNull { it.first == frequency }?.second.orEmpty(),
                            editable, Modifier.testTag("schedule.frequency")) { pickingRepeat = true }
                        DropdownMenu(pickingRepeat, { pickingRepeat = false }) {
                            repeatOptions.forEach { (value, label) ->
                                DropdownMenuItem(text = { Text(label) }, onClick = { pickingRepeat = false; frequency = value },
                                    trailingIcon = { if (frequency == value) Icon(ImpoIcons.Check, null, tint = Forest) },
                                    modifier = Modifier.testTag("schedule.frequency.$value"))
                            }
                        }
                    }
                    if (frequency == "once") {
                        FormDivider()
                        PickerField(stringResource(if (reminder) R.string.parity_remind_at else R.string.scheduled_task_run_at),
                            date.format(DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM).withLocale(interfaceLocale())), editable) {
                            DatePickerDialog(context, { _, year, month, day -> date = LocalDate.of(year, month + 1, day) },
                                date.year, date.monthValue - 1, date.dayOfMonth).show()
                        }
                    }
                    FormDivider()
                    PickerField(stringResource(R.string.scheduled_task_time), time.format(DateTimeFormatter.ofLocalizedTime(FormatStyle.SHORT).withLocale(interfaceLocale())), editable) {
                        TimePickerDialog(context, { _, hour, minute -> time = LocalTime.of(hour, minute) }, time.hour, time.minute,
                            android.text.format.DateFormat.is24HourFormat(context)).show()
                    }
                    if (frequency == "weekly") {
                        val weekdays = listOf(R.string.scheduled_task_monday, R.string.scheduled_task_tuesday, R.string.scheduled_task_wednesday,
                            R.string.scheduled_task_thursday, R.string.scheduled_task_friday, R.string.scheduled_task_saturday, R.string.scheduled_task_sunday)
                        weekdays.forEachIndexed { index, dayName ->
                            FormDivider()
                            val day = index + 1
                            FormToggle(stringResource(dayName), day in days, "schedule.weekday.$day", enabled = editable) {
                                days = if (it) (days + day).distinct() else days - day
                            }
                        }
                        if (days.isEmpty()) Text(stringResource(R.string.scheduled_task_choose_at_least_one_day),
                            color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.labelMedium)
                    }
                    FormDivider()
                    PickerField(stringResource(R.string.scheduled_task_time_zone), zone.replace('_', ' '), editable,
                        Modifier.testTag("schedule.timeZone")) { choosingZone = true }
                    FormDivider()
                    FormToggle(stringResource(if (reminder) R.string.scheduled_task_reminder_enabled else R.string.scheduled_task_trigger_enabled),
                        enabled, "schedule.enabled", editable && (access.allowsWork || enabled)) { enabled = it }
                    if (enabled && frequency == "once" && at?.isAfter(Instant.now()) != true && input != source?.input) {
                        Text(stringResource(R.string.scheduled_task_choose_a_future_time), color = MaterialTheme.colorScheme.error,
                            style = MaterialTheme.typography.labelMedium, modifier = Modifier.padding(bottom = 12.dp))
                    }
                }
            }
            source?.let { saved ->
                HorizontalDivider(color = Border)
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Eyebrow(if (saved.isReminder) stringResource(R.string.scheduled_task_next_reminder) else stringResource(R.string.scheduled_task_next_run))
                    Text(if (GroupTasks.isMissed(saved)) stringResource(R.string.schedule_missed, scheduleDate(saved.missedAt, saved.schedule.timeZone))
                        else if (saved.enabled) scheduleDate(saved.nextRunAt, saved.schedule.timeZone) else stringResource(R.string.scheduled_task_paused), style = MaterialTheme.typography.titleMedium)
                }
                Eyebrow(if (saved.isReminder) stringResource(R.string.scheduled_task_history) else stringResource(R.string.scheduled_task_run_history))
                if (state.scheduleRuns.isEmpty() && "scheduleHistory" !in state.busy) Text(if (saved.isReminder) stringResource(R.string.scheduled_task_no_reminders_sent_yet) else stringResource(R.string.scheduled_task_no_runs_yet), color = Muted)
                Column {
                    state.scheduleRuns.forEach { run -> key(run.id) {
                        val task = run.taskId
                        Column(Modifier.fillMaxWidth().heightIn(min = 48.dp).clickable(enabled = task != null) { task?.let { go("task/$it") } }
                            .semantics(mergeDescendants = true) {}.padding(vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text(scheduleDate(run.scheduledAt, saved.schedule.timeZone), style = MaterialTheme.typography.bodyLarge, color = Ink)
                            Text(stringResource(scheduledRunStatus(run.status, saved.isReminder)), style = MaterialTheme.typography.labelMedium, color = Muted)
                        }
                    } }
                }
                if ("scheduleHistory" in state.busy) ImpoLoadingIndicator()
                state.errors["scheduleHistory"]?.let { failure ->
                    Text(failure, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium)
                    TextButton(onClick = { vm.loadScheduleHistory(id) }, enabled = "scheduleHistory" !in state.busy, modifier = Modifier.testTag("schedule.history.retry")) {
                        Text(stringResource(R.string.scheduled_task_retry_history))
                    }
                }
                if (state.scheduleCursor != null) TextButton(onClick = { vm.loadScheduleHistory(id) }, enabled = "scheduleHistory" !in state.busy) { Text(stringResource(R.string.scheduled_task_load_earlier_runs)) }
                if (canEdit) TextButton(onClick = { deleting = true }, enabled = !saving, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("schedule.delete")) {
                    Icon(ImpoIcons.Trash2, null, Modifier.size(18.dp), tint = MaterialTheme.colorScheme.error); Spacer(Modifier.width(8.dp))
                    Text(if (saved.isReminder) stringResource(R.string.trigger_delete_reminder) else stringResource(R.string.trigger_delete_task), color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.labelLarge)
                }
                Text(if (saved.isReminder) stringResource(R.string.scheduled_task_pausing_or_deleting_stops_future) else stringResource(R.string.scheduled_task_pausing_or_deleting_stops_future_runs), color = Muted, style = MaterialTheme.typography.labelMedium)
            }
            Text(if (reminder) stringResource(R.string.scheduled_task_control_reminder_alerts_in_settings) else stringResource(R.string.scheduled_task_control_completion_alerts_in_settings), color = Muted, style = MaterialTheme.typography.labelMedium)
        }
    }
}

@Composable private fun ScheduleZonePicker(selected: String, choose: (String) -> Unit, close: () -> Unit) {
    BackHandler(onBack = close)
    var query by remember { mutableStateOf("") }
    val zones = remember { ZoneId.getAvailableZoneIds().sorted() }
    val filtered = remember(query) { zones.filter { it.replace('_', ' ').contains(query.trim(), ignoreCase = true) } }
    Column(Modifier.fillMaxSize()) {
        PageHeader(stringResource(R.string.scheduled_task_time_zone), back = close)
        StudyField(stringResource(R.string.parity_search_zones), query, { query = it },
            Modifier.padding(horizontal = 22.dp).testTag("schedule.timeZone.search"))
        LazyColumn(Modifier.fillMaxWidth().weight(1f).imePadding(), contentPadding = PaddingValues(22.dp)) {
            item { FormButton(stringResource(R.string.scheduled_task_use_this_phones_time_zone), { choose(ZoneId.systemDefault().id) }) }
            items(filtered, key = { it }) { zone ->
                FormDivider()
                Row(Modifier.fillMaxWidth().heightIn(min = 52.dp).clickable { choose(zone) }.padding(vertical = 8.dp)
                    .semantics { this.selected = zone == selected }, verticalAlignment = Alignment.CenterVertically) {
                    Text(zone.replace('_', ' '), modifier = Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
                    if (zone == selected) Icon(ImpoIcons.Check, null, Modifier.size(18.dp), tint = Forest)
                }
            }
        }
    }
}

/** Study toggle pill: forest when on, sage when off. */
@Composable private fun Pill(label: String, selected: Boolean, enabled: Boolean, modifier: Modifier = Modifier, description: String? = null, onClick: () -> Unit) {
    Surface(onClick = onClick, enabled = enabled, shape = CircleShape, color = if (selected) Forest else Sage,
        contentColor = if (selected) LocalImpoColors.current.onForest else Ink,
        modifier = modifier.heightIn(min = 48.dp).widthIn(min = 48.dp).semantics { this.selected = selected; if (description != null) contentDescription = description }) {
        Box(Modifier.padding(horizontal = 14.dp, vertical = 12.dp), contentAlignment = Alignment.Center) { Text(label, style = MaterialTheme.typography.bodyMedium) }
    }
}

@Composable private fun PickerField(label: String, value: String, enabled: Boolean, modifier: Modifier = Modifier, onClick: () -> Unit) {
    Row(modifier.fillMaxWidth().heightIn(min = 52.dp).clickable(enabled = enabled, onClick = onClick)
        .semantics { contentDescription = appString(R.string.scheduled_task_1_s_2_s, label, value) }.padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(label, modifier = Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium, color = Ink)
        Text(value, modifier = Modifier.weight(1f, fill = false), color = Muted, style = MaterialTheme.typography.bodyMedium)
        Icon(ImpoIcons.ChevronRight, null, Modifier.size(14.dp), tint = QuietIcon)
    }
}

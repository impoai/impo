package ai.impo.ui

import android.content.Intent
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import ai.impo.client.*
import ai.impo.data.AppState
import ai.impo.data.AppViewModel
import ai.impo.nativebridge.NativeBridge
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import java.time.LocalDate

@Composable fun BriefScreen(vm: AppViewModel, state: AppState, go: (String) -> Unit) {
    var date by rememberSaveable { mutableStateOf("") }
    var filter by remember { mutableStateOf(false) }
    var deleting by remember { mutableStateOf<Brief?>(null) }
    Column(Modifier.fillMaxSize()) {
        PageHeader("Today", actions = {
            IconButton(onClick = { filter = !filter }) { Icon(ImpoIcons.Calendar, "Filter Today by date") }
            IconButton(onClick = { go("brief-settings") }, modifier = Modifier.testTag("brief.settings")) { Icon(ImpoIcons.SlidersHorizontal, "Today preferences") }
            IconButton(onClick = { vm.refreshBriefs(date = date.ifBlank { null }) }) { Icon(ImpoIcons.RefreshCw, "Refresh Today") }
        })
        if (filter) Row(Modifier.padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
            OutlinedTextField(date, { date = it.take(10) }, label = { Text("Date · YYYY-MM-DD") }, singleLine = true, modifier = Modifier.weight(1f))
            TextButton(onClick = { vm.refreshBriefs(date = date.ifBlank { null }) }, enabled = date.isBlank() || runCatching { LocalDate.parse(date) }.isSuccess) { Text("Apply") }
        }
        BusyLine("briefs" in state.busy)
        ErrorNotice(state.errors["briefs"], { vm.refreshBriefs(date = date.ifBlank { null }) })
        ErrorNotice(state.errors["briefAction"])
        LazyColumn(Modifier.fillMaxSize().testTag("brief.list"), contentPadding = PaddingValues(18.dp), verticalArrangement = Arrangement.spacedBy(22.dp)) {
            if (state.briefs.isEmpty() && "briefs" !in state.busy) item { EmptyState("Start your day with a clear next step.", briefEmptyDetail(state.briefSettings), "Today preferences", { go("brief-settings") }) }
            items(state.briefs, key = { it.id }) { brief -> BriefEdition(brief, go, { deleting = brief }, "briefAction" in state.busy,
                { card -> card.id?.let { vm.briefAction(brief.id, it, go) } },
                { card, action -> card.id?.let { vm.briefFeedback(brief.id, it, action) } },
                { card, completed -> vm.completeBriefItem(brief.id, card, completed) }) }
            if (state.briefCursor != null) item { TextButton(onClick = { vm.refreshBriefs(more = true, date = date.ifBlank { null }) }, enabled = "briefs" !in state.busy) { Text("Earlier briefs") } }
        }
    }
    deleting?.let { brief -> ConfirmRemoval("Delete this brief?", "This removes the brief from your timeline. Your original conversations and transcripts stay saved.", { deleting = null }) { vm.deleteBrief(brief.id); deleting = null } }
}

@Composable private fun BriefEdition(brief: Brief, go: (String) -> Unit, remove: () -> Unit, busy: Boolean,
    act: (BriefCard) -> Unit, feedback: (BriefCard, String) -> Unit, complete: (BriefCard, Boolean) -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var exporting by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var share by remember { mutableStateOf(false) }
    fun export(pdf: Boolean) {
        share = false; exporting = true
        scope.launch {
            try {
                val uri = exportBrief(context, brief, pdf)
                val intent = Intent(Intent.ACTION_SEND).setType(if (pdf) "application/pdf" else "image/png").putExtra(Intent.EXTRA_STREAM, uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                context.startActivity(Intent.createChooser(intent, "Share brief"))
            } catch (e: kotlinx.coroutines.CancellationException) { throw e }
            catch (e: Exception) { error = e.message ?: "Couldn't create the full-page capture. Please try again." }
            finally { exporting = false }
        }
    }
    Column(Modifier.fillMaxWidth().testTag("brief.${brief.id}"), verticalArrangement = Arrangement.spacedBy(14.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) { Text(briefDateLabel(brief), color = Muted, style = MaterialTheme.typography.bodySmall); SectionLabel(brief.label) }
            Box {
                IconButton(onClick = { share = true }, enabled = brief.visibleContent != null && !exporting) { Icon(ImpoIcons.Share, "Share brief") }
                DropdownMenu(share, { share = false }) {
                    DropdownMenuItem(text = { Text("Share as PDF") }, onClick = { export(true) })
                    DropdownMenuItem(text = { Text("Share as image") }, onClick = { export(false) })
                }
            }
            IconButton(onClick = remove) { Icon(ImpoIcons.Trash2, "Delete brief") }
        }
        BusyLine(exporting)
        ErrorNotice(error)
        val content = brief.visibleContent
        if (content == null) PaperCard(Modifier.fillMaxWidth()) {
            Text(when (brief.status) { "failed" -> "This brief couldn't be finished"; "withdrawn" -> "This brief is no longer available"; "pending", "running", "queued", "generating" -> "Your brief is taking shape"; else -> humanStatus(brief.status) }, style = MaterialTheme.typography.titleLarge)
            Text(when (brief.status) { "failed" -> "Your earlier briefs are still here. The next scheduled brief will run as usual."; "withdrawn" -> "A source was removed or changed."; else -> "You can close the app. It will appear here when it's ready." }, color = Muted)
        } else {
            Text(content.title, style = MaterialTheme.typography.headlineLarge)
            RichResponse(content.summary, showActions = false)
            content.cards.forEach { card -> PaperCard(Modifier.fillMaxWidth()) {
                SectionLabel(card.eyebrow)
                Text(card.title, style = MaterialTheme.typography.titleLarge)
                if (card.kind == "action_list") {
                    Text("${card.items.count { it.completed }} of ${card.items.size} completed", color = Muted, style = MaterialTheme.typography.bodySmall)
                    card.items.forEach { item ->
                        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Checkbox(checked = item.completed, onCheckedChange = { complete(item, it) }, enabled = !busy,
                                    modifier = Modifier.testTag("brief.complete.${item.id}").semantics { contentDescription = item.title })
                                Text(item.title, style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                            }
                            RichResponse(item.body, showActions = false)
                            item.action?.let { action -> OutlinedButton(onClick = { act(item) }, enabled = !busy,
                                modifier = Modifier.heightIn(min = 48.dp).testTag("brief.action.${item.id}")) { Text(action.label) } }
                            item.links.filter { it.url.startsWith("https://") }.forEach { link -> TextButton(onClick = { openWeb(context, link.url) }) { Text(link.title) } }
                        }
                    }
                }
                RichResponse(card.body, showActions = false)
                card.bullets.forEach { RichResponse("• $it", showActions = false) }
                if (card.id != null && card.kind != "action_list") {
                    var options by remember(card.id) { mutableStateOf(false) }
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        card.action?.let { action -> Button(onClick = { act(card) }, enabled = !busy, modifier = Modifier.weight(1f).heightIn(min = 48.dp).testTag("brief.action.${card.id}")) { Text(action.label) } }
                        Spacer(Modifier.weight(if (card.action == null) 1f else .05f))
                        if (card.action?.kind != "open_rewind") Box {
                            IconButton(onClick = { options = true }, modifier = Modifier.testTag("brief.options.${card.id}")) { Icon(ImpoIcons.Ellipsis, "Suggestion options") }
                            DropdownMenu(options, { options = false }) {
                                DropdownMenuItem(text = { Text("Hide for a week") }, onClick = { options = false; feedback(card, "snooze") })
                                DropdownMenuItem(text = { Text("Hide this suggestion") }, onClick = { options = false; feedback(card, "dismiss") })
                            }
                        }
                    }
                }
                card.links.forEach { link -> if (link.url.startsWith("https://") || link.url.startsWith("http://")) TextButton(onClick = { openWeb(context, link.url) }) { Text(link.title) } }
                brief.sources.filter { it.id in card.sourceIds }.forEach { source ->
                    TextButton(onClick = { go("source/${brief.id}/${source.recordId}") }, modifier = Modifier.testTag("brief.source.${source.recordId}")) { Icon(ImpoIcons.Quote, null); Spacer(Modifier.width(6.dp)); Text(source.title) }
                }
            } }
            brief.inputCutoff?.let { Text("Based on information available ${briefTimestamp(it, brief.timeZone)} · ${brief.timeZone}", color = Muted, style = MaterialTheme.typography.labelSmall) }
        }
    }
}

/** Matches the iOS Today: "Today" and "Yesterday" in the brief's own time zone, otherwise the local date. */
internal fun briefDateLabel(brief: Brief, now: java.time.Instant = java.time.Instant.now()): String {
    val zone = runCatching { java.time.ZoneId.of(brief.timeZone) }.getOrDefault(java.time.ZoneId.systemDefault())
    val today = now.atZone(zone).toLocalDate()
    return when (brief.localDate) { today.toString() -> "Today"; today.minusDays(1).toString() -> "Yesterday"; else -> brief.localDate }
}
internal fun briefTimestamp(value: String, timeZone: String): String = runCatching {
    val zone = runCatching { java.time.ZoneId.of(timeZone) }.getOrDefault(java.time.ZoneId.systemDefault())
    java.time.Instant.parse(value).atZone(zone).format(java.time.format.DateTimeFormatter.ofLocalizedDateTime(java.time.format.FormatStyle.MEDIUM, java.time.format.FormatStyle.SHORT))
}.getOrDefault(value)
private fun briefEmptyDetail(settings: BriefSettings?): String {
    val base = "Morning action items from your connected mail and calendar, plus updates when your Rewinds are ready."
    val slots = settings?.slots?.filter { it.id == "morning" && it.enabled }?.joinToString("\n") { "${it.label} · ${"%02d".format(it.hour)}:00" }.orEmpty()
    return if (slots.isEmpty()) base else "$base\n\n$slots\nYour local time · Checked once each morning."
}

@Composable internal fun AboutYou(vm: AppViewModel, state: AppState, go: (String) -> Unit) {
    var deleting by remember { mutableStateOf<Memory?>(null) }
    BusyLine("memories" in state.busy)
    ErrorNotice(state.errors["memories"], { vm.refreshMemories() })
    LazyColumn(Modifier.fillMaxSize().testTag("memories.list"), contentPadding = PaddingValues(18.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        if (state.memories.isEmpty() && "memories" !in state.busy) item { EmptyState("Getting to know you", "As you talk and collect Rewinds, useful details will appear here. You can forget a memory at any time.") }
        items(state.memories, key = { it.id }) { memory -> PaperCard(Modifier.fillMaxWidth().testTag("memory.${memory.id}")) {
            SelectionContainer { Text(memory.content, style = MaterialTheme.typography.bodyLarge) }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(memory.categories.joinToString(" · ") { humanStatus(it) }, color = Muted, style = MaterialTheme.typography.labelSmall, modifier = Modifier.weight(1f))
                IconButton(onClick = { deleting = memory }) { Icon(ImpoIcons.Trash2, "Forget memory") }
            }
            memory.sourceIds.filter { it.startsWith("echo:") }.map { it.removePrefix("echo:").substringBefore(":") }.distinct().forEach { id -> TextButton(onClick = { go("echo/$id") }) { Text("View original Rewind") } }
            if (memory.sourceIds.any { it.startsWith("chat:") }) Text("From your conversations", color = Muted, style = MaterialTheme.typography.labelSmall)
        } }
        if (state.memoryCursor != null) item { TextButton(onClick = { vm.refreshMemories(more = true) }, enabled = "memories" !in state.busy) { Text("More memories") } }
    }
    deleting?.let { memory -> ConfirmRemoval("Forget this memory?", "This removes the saved detail. Its original conversation or Rewind stays in your history.", { deleting = null }) { vm.forgetMemory(memory.id); deleting = null } }
}

private data class TimelineRow(val key: String, val date: String? = null, val recordId: String? = null)
@Composable internal fun EchoTimelineScreen(vm: AppViewModel, state: AppState, go: (String) -> Unit, recordEcho: () -> Unit) {
    val recording by NativeBridge.recording.collectAsStateWithLifecycle()
    val list = rememberLazyListState()
    var dates by remember { mutableStateOf(false) }
    var requestedDate by remember { mutableStateOf<String?>(null) }
    val rows = remember(state.timeline) { state.timeline?.days.orEmpty().flatMap { day -> listOf(TimelineRow("day:${day.date}", date = day.date)) + day.ids.map { TimelineRow(it, recordId = it) } } }
    val recordsByKey = remember(rows) { rows.associateBy { it.key } }
    LaunchedEffect(list, rows) {
        snapshotFlow { list.layoutInfo.visibleItemsInfo.mapNotNull { recordsByKey[it.key]?.recordId } }.distinctUntilChanged().collect { visible -> vm.hydrate(visible) }
    }
    LaunchedEffect(state.records.keys, state.recordErrors) {
        vm.hydrate(list.layoutInfo.visibleItemsInfo.mapNotNull { recordsByKey[it.key]?.recordId })
    }
    LaunchedEffect(requestedDate, rows, state.records.keys, state.recordErrors) {
        val date = requestedDate ?: return@LaunchedEffect
        val day = state.timeline?.days?.firstOrNull { it.date == date }
        if (day == null) { requestedDate = null; return@LaunchedEffect }
        // Position against hydrated card heights. Jumping to short placeholders can clamp
        // the list to a different anchor before the destination's real content arrives.
        if (day.ids.take(15).any { it !in state.records && it !in state.recordErrors }) return@LaunchedEffect
        val index = rows.indexOfFirst { it.date == date }
        if (index >= 0) {
            withFrameNanos { }
            list.scrollToItem(index)
        }
        requestedDate = null
    }
    Row(Modifier.fillMaxWidth().padding(horizontal = 20.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.weight(1f)) {
            if (!recording.isRecording && !recording.isPaused) OutlinedButton(onClick = recordEcho, modifier = Modifier.testTag("echo.start")) {
                RewindMark(); Spacer(Modifier.width(6.dp)); Text("Start Rewind")
            }
        }
        Box {
            TextButton(onClick = { dates = true }, enabled = !state.timeline?.days.isNullOrEmpty(), modifier = Modifier.testTag("echo.dates")) { Icon(ImpoIcons.Calendar, null); Text("Browse Rewind by date") }
            DropdownMenu(dates, { dates = false }, modifier = Modifier.heightIn(max = 360.dp)) {
                state.timeline?.days?.forEach { day -> DropdownMenuItem(text = { Text("${day.date} · ${day.ids.size}") }, onClick = {
                    dates = false
                    requestedDate = day.date
                    vm.hydrate(day.ids.take(15), retry = true)
                }) }
            }
        }
    }
    if (recording.isRecording || recording.isPaused) PaperCard(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 6.dp)) {
        Text(if (recording.isPaused) "Rewind paused" else "Rewind", color = Forest)
        recording.stopAt?.let { stop -> Text("Stops ${java.time.format.DateTimeFormatter.ofPattern("EEE, MMM d · HH:mm z").withZone(java.time.ZoneId.systemDefault()).format(stop)}", color = Muted, style = MaterialTheme.typography.bodySmall) }
        LinearProgressIndicator(progress = { recording.level.coerceIn(0f, 1f) }, modifier = Modifier.fillMaxWidth(), color = Forest, trackColor = Sage)
    }
    if (recording.pendingBatches > 0) Row(Modifier.padding(horizontal = 20.dp), verticalAlignment = Alignment.CenterVertically) {
        Text("${recording.pendingBatches} saved on this phone · waiting to sync", color = Muted, modifier = Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
        TextButton(onClick = { NativeBridge.retryUploads(vm.app) }) { Text("Sync now") }
    }
    BusyLine(requestedDate != null)
    ErrorNotice(state.errors["echo"], { vm.refreshEcho() })
    LazyColumn(Modifier.fillMaxSize().testTag("echo.list"), state = list, contentPadding = PaddingValues(18.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        if (rows.isEmpty()) item(key = "echo.placeholder") {
            EchoTimelinePlaceholder(loaded = state.timeline != null, refreshing = "echo" in state.busy)
        }
        items(rows, key = { it.key }, contentType = { if (it.date != null) "date" else "echo" }) { row ->
            if (row.date != null) SectionLabel(row.date) else {
                val record = state.records[row.recordId]
                if (record != null) PaperCard(Modifier.fillMaxWidth().clickable { go("echo/${record.id}") }.testTag("echo.${record.id}")) {
                    Row { Text(shortDate(record.startedAt), color = Muted, style = MaterialTheme.typography.labelMedium, modifier = Modifier.weight(1f)); Text(humanStatus(record.status), color = Muted, style = MaterialTheme.typography.labelSmall) }
                    Text(record.transcript.ifBlank { when (record.status) { "failed" -> "Couldn't transcribe this Rewind"; "transcribed" -> "No speech was detected."; "pending" -> "Queued for transcription…"; else -> "Transcribing…" } }, maxLines = 5, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyLarge)
                    record.location?.let { location -> val place = location.label ?: location.spans.firstOrNull()?.let { listOfNotNull(it.district, it.city).joinToString(", ") }; if (!place.isNullOrBlank()) Text(place, style = MaterialTheme.typography.labelSmall, color = Forest) }
                } else if (row.recordId in state.recordErrors) ErrorNotice("Couldn't open this part of Rewind. Try again.") { vm.hydrate(listOf(row.recordId!!), retry = true) }
                else PaperCard(Modifier.fillMaxWidth()) { Text("Loading Rewind…", color = Muted) }
            }
        }
    }
}

/** A successful empty index stays visible while later refreshes run or fail. */
@Composable internal fun EchoTimelinePlaceholder(loaded: Boolean, refreshing: Boolean) {
    when {
        loaded -> Box(Modifier.fillMaxWidth().testTag("echo.empty")) {
            EmptyState("Your words, kept in order.", "Start Rewind to keep the conversations and little moments you want to return to.")
        }
        refreshing -> Row(Modifier.fillMaxWidth().padding(vertical = 24.dp).testTag("echo.loading"),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            ImpoLoadingIndicator(Modifier.size(22.dp))
            Text("Loading your timeline…", color = Muted)
        }
        // Before the first request, or after its failure, there is no confirmed empty
        // result. The screen's existing error notice supplies the retry action.
    }
}

@Composable fun EchoDetailScreen(vm: AppViewModel, state: AppState, id: String, back: () -> Unit) {
    var deleting by remember { mutableStateOf(false) }
    var editing by remember { mutableStateOf(false) }
    val record = state.selectedRecord?.takeIf { it.id == id }
    var label by rememberSaveable(record?.id, record?.location?.label) { mutableStateOf(record?.location?.label.orEmpty()) }
    Column(Modifier.fillMaxSize()) {
        PageHeader("Rewind", back = back, actions = {
            IconButton(onClick = { vm.openRecord(id) }) { Icon(ImpoIcons.RefreshCw, "Refresh Rewind") }
            IconButton(onClick = { deleting = true }, enabled = record != null) { Icon(ImpoIcons.Trash2, "Delete Rewind") }
        })
        BusyLine("record" in state.busy)
        ErrorNotice(state.errors["record"], { vm.openRecord(id) })
        if (record != null) Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(22.dp), verticalArrangement = Arrangement.spacedBy(18.dp)) {
            SectionLabel(shortDate(record.startedAt))
            Text(humanStatus(record.status), color = Muted)
            EchoSpeakerTranscript(vm, state, record)
            if (record.transcript.isBlank() && record.utterances.isEmpty()) Text(when (record.status) { "transcribed" -> "No speech was detected."; "failed" -> "Couldn't transcribe this Rewind"; "pending" -> "Queued for transcription…"; else -> "Transcribing…" }, color = Muted)
            record.error?.let { ErrorNotice(it.message) }
            if (record.status == "failed") record.batchId?.let { batch -> OutlinedButton(onClick = { vm.retryTranscription(batch) }) { Text("Retry transcription") } }
            HorizontalDivider(color = Border)
            record.location?.label?.let { Text(it, style = MaterialTheme.typography.titleLarge) }
            record.location?.spans?.map { listOfNotNull(it.district, it.city, it.country).distinct().joinToString(", ") }?.distinct()?.forEach { Text(it, color = Muted) }
            TextButton(onClick = { editing = true }, modifier = Modifier.testTag("echo.label")) { Icon(ImpoIcons.MapPinPen, null); Spacer(Modifier.width(6.dp)); Text(if (record.location == null) "Add location" else if (record.location?.label == null) "Add label" else "Edit label") }
        }
    }
    if (editing) AlertDialog(onDismissRequest = { editing = false }, title = { Text("Location label") }, text = { Column {
        OutlinedTextField(label, { label = it.take(80) }, label = { Text("Home, Office, or another place") }, modifier = Modifier.testTag("echo.label.input"))
        Row { TextButton(onClick = { label = "Home" }) { Text("Home") }; TextButton(onClick = { label = "Office" }) { Text("Office") }; TextButton(onClick = { label = "" }) { Text("Clear") } }
        Text("This is your annotation. Device location and transcript text stay unchanged. Leave blank to remove the label.", color = Muted, style = MaterialTheme.typography.bodySmall)
    } }, confirmButton = { TextButton(onClick = { vm.labelRecord(id, label.trim().ifEmpty { null }); editing = false }, modifier = Modifier.testTag("echo.label.save")) { Text("Save") } }, dismissButton = { TextButton(onClick = { editing = false }) { Text("Cancel") } })
    if (deleting) ConfirmRemoval("Delete this Rewind and its transcript?", "This Rewind and its transcript will be removed. Brief editions that rely on it will also be invalidated.", { deleting = false }, confirmLabel = "Delete Rewind") { deleting = false; vm.deleteRecord(id, back) }
}

@Composable fun SourceScreen(vm: AppViewModel, state: AppState, back: () -> Unit) {
    Column(Modifier.fillMaxSize()) {
        PageHeader("Original source", back = back)
        BusyLine("source" in state.busy)
        ErrorNotice(state.errors["source"])
        state.source?.let { source -> Column(Modifier.verticalScroll(rememberScrollState()).padding(22.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
            Text(source.title, style = MaterialTheme.typography.headlineMedium)
            Text(shortDate(source.occurredAt), color = Muted)
            SelectionContainer { Text(source.text ?: "This source is unavailable. It may have been removed.", style = MaterialTheme.typography.bodyLarge) }
            source.location?.label?.let { Text(it, color = Forest) }
        } }
    }
}

@Composable private fun ConfirmRemoval(title: String, detail: String, dismiss: () -> Unit, confirmLabel: String = "Delete", remove: () -> Unit) {
    AlertDialog(onDismissRequest = dismiss, title = { Text(title) }, text = { Text(detail) }, confirmButton = { TextButton(onClick = remove, modifier = Modifier.testTag("confirm.delete")) { Text(confirmLabel) } }, dismissButton = { TextButton(onClick = dismiss) { Text("Keep") } })
}

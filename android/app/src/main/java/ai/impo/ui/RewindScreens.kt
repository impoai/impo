package ai.impo.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.*
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import ai.impo.client.*
import ai.impo.data.*
import ai.impo.nativebridge.NativeBridge
import kotlinx.coroutines.delay
import java.time.Duration
import java.time.Instant

internal fun rewindStatus(session: EchoSession): String = when (session.status) {
    "recording" -> "Rewind is on · notes are written as you go"
    "ended", "summarizing" -> "Preparing the summary…"
    "empty" -> "No speech was detected."
    "failed" -> "Summary couldn't be completed. Open to view the transcription."
    else -> "Summary and transcription ready"
}
internal fun elapsedTime(start: String, value: String): String = runCatching {
    val seconds = Duration.between(Instant.parse(start), Instant.parse(value)).seconds.coerceAtLeast(0)
    "%02d:%02d:%02d".format(seconds / 3600, seconds / 60 % 60, seconds % 60)
}.getOrDefault("00:00:00")

@OptIn(ExperimentalMaterial3Api::class)
@Composable fun RewindScreen(vm: AppViewModel, state: AppState, go: (String) -> Unit, start: () -> Unit) {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val context = LocalContext.current
    val recording by NativeBridge.recording.collectAsStateWithLifecycle()
    val active = recording.isRecording || recording.isPaused
    LaunchedEffect(state.account?.requestScope, lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) { while (true) { vm.refreshEchoSessions(); delay(30_000) } }
    }
    val local = state.localEchoSessions.filter { (!active || it.id != recording.sessionId) && state.echoSessions.none { remote -> remote.id == it.id } }
    val rows = state.echoSessions.filter { it.status != "empty" && (!active || it.id != recording.sessionId) }
    Column(Modifier.fillMaxSize()) {
        PageHeader("Rewind", actions = {
            TextButton(onClick = { if (active) NativeBridge.stopEcho(context) else start() }, modifier = Modifier.testTag("echo.start")) {
                if (active) Icon(ImpoIcons.Square, null, Modifier.size(16.dp)) else RewindMark(16.dp)
                Spacer(Modifier.width(6.dp)); Text(if (active) "Stop Rewind" else "Start Rewind")
            }
        })
        ErrorNotice(state.errors["echoSessions"], { vm.refreshEchoSessions() })
        PullToRefreshBox(isRefreshing = "echoSessions" in state.busy, onRefresh = { vm.refreshEchoSessions() }, modifier = Modifier.weight(1f)) {
            LazyColumn(Modifier.fillMaxSize().testTag("echo.notes"), contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp)) {
                item {
                    Row(Modifier.fillMaxWidth().padding(bottom = 20.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text("Start a Rewind now. Return to the details later.", Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium, color = Muted)
                        IconButton(onClick = { go("rewind-settings") }) { Icon(ImpoIcons.SlidersHorizontal, "Rewind settings") }
                    }
                }
                if (active) item {
                    Column(Modifier.fillMaxWidth().clickable(enabled = recording.sessionId != null) { recording.sessionId?.let { go("echo-note/$it") } }.padding(vertical = 20.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(recording.startedAt?.let { shortDate(it.toString()) } ?: "Now", color = Muted, style = MaterialTheme.typography.labelMedium)
                        Text("Rewind on this phone", style = MaterialTheme.typography.titleMedium)
                        Text("Notes are written while Rewind is on. Open to follow along.", color = Muted, style = MaterialTheme.typography.bodySmall)
                    }
                    HorizontalDivider(color = Border)
                }
                items(local, key = { "local:${it.id}" }) { session ->
                    Column(Modifier.fillMaxWidth().padding(vertical = 20.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(shortDate(session.startedAt), color = Muted, style = MaterialTheme.typography.labelMedium)
                        Text("Rewind from this phone", style = MaterialTheme.typography.titleMedium)
                        Text("Saved locally · waiting to sync", color = Muted, style = MaterialTheme.typography.bodySmall)
                        TextButton(onClick = { NativeBridge.retryUploads(context); NativeBridge.flushSessionEnds(context); vm.refreshEchoSessions() }) { Text("Sync now") }
                    }
                    HorizontalDivider(color = Border)
                }
                if (recording.pendingBatches > 0) item { Text("${recording.pendingBatches} saved on this phone · waiting to sync", color = Muted, modifier = Modifier.padding(vertical = 12.dp), style = MaterialTheme.typography.bodySmall) }
                if (state.echoSessionsLoaded && rows.isEmpty() && local.isEmpty() && !active && state.echoSessionCursor == null) item {
                    Column(Modifier.padding(vertical = 32.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        Text("A place for your conversations.", style = MaterialTheme.typography.titleLarge)
                        Text("Start a Rewind on your phone. When it ends, find the summary, key points and full transcription here.", color = Muted)
                    }
                }
                items(rows, key = { it.id }) { session ->
                    Column(Modifier.fillMaxWidth().clickable { go("echo-note/${session.id}") }.padding(vertical = 20.dp).testTag("echo.note.${session.id}"), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(shortDate(session.startedAt), color = Muted, style = MaterialTheme.typography.labelMedium)
                        Text(session.title ?: "Rewind", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                        Text(session.summary ?: rewindStatus(session), color = Muted, style = MaterialTheme.typography.bodySmall, maxLines = 3, overflow = TextOverflow.Ellipsis)
                    }
                    HorizontalDivider(color = Border)
                }
                if (state.echoSessionCursor != null) item {
                    ErrorNotice(state.errors["echoSessionsMore"], { vm.refreshEchoSessions(true) })
                    TextButton(onClick = { vm.refreshEchoSessions(true) }, enabled = "echoSessionsMore" !in state.busy, modifier = Modifier.fillMaxWidth().testTag("echo.notes-next")) { Text(if ("echoSessionsMore" in state.busy) "Loading Rewinds…" else "Earlier Rewinds") }
                }
            }
        }
    }
}

@Composable fun EchoPeople(vm: AppViewModel, state: AppState, session: EchoSession) {
    var editing by remember(session.id) { mutableStateOf<String?>(null) }
    val labels = session.speakerLabels?.items.orEmpty()
    if (labels.isNotEmpty()) Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("Speakers", color = Muted, style = MaterialTheme.typography.labelMedium)
        labels.chunked(2).forEach { row -> Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            row.forEach { label ->
                Surface(onClick = { vm.dismissError("echoSpeakerSave"); editing = label.speaker }, color = Sage, shape = MaterialTheme.shapes.small, modifier = Modifier.weight(1f).heightIn(min = 48.dp).testTag("echo.speaker.${label.speaker}")) {
                    Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(label.name ?: label.displayName ?: "Speaker ${labels.indexOf(label) + 1}", Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
                        Icon(ImpoIcons.ChevronRight, null, Modifier.size(14.dp))
                    }
                }
            }
            if (row.size == 1) Spacer(Modifier.weight(1f))
        } }
    }
    val person = labels.firstOrNull { it.speaker == editing }
    if (person != null) {
        var name by rememberSaveable(session.id, person.speaker) { mutableStateOf(person.name.orEmpty()) }
        val busy = "echoSpeakerSave" in state.busy
        LaunchedEffect(name) { vm.searchEchoSpeakerNames(name) }
        AlertDialog(onDismissRequest = { if (!busy) editing = null }, title = { Text("Name speaker") }, text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("Who is ${person.displayName ?: "Speaker ${labels.indexOf(person) + 1}"}?")
                if (person.sample.isNotBlank()) Text("“${person.sample}”", color = Muted, maxLines = 4, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodySmall)
                OutlinedTextField(name, { name = it.take(80) }, enabled = !busy, label = { Text("Name") }, singleLine = true, modifier = Modifier.testTag("echo.speaker-name"))
                Text("Updates the note and transcription. Names are saved to your account for next time.", style = MaterialTheme.typography.bodySmall, color = Muted)
                Text("Saved names", color = Muted, style = MaterialTheme.typography.labelMedium)
                if (state.echoSpeakerNames.isEmpty() && "echoSpeakerNames" in state.busy) Text("Loading names…", color = Muted, style = MaterialTheme.typography.bodySmall)
                else if (state.echoSpeakerNames.isEmpty()) Text(if (name.isBlank()) "Names you add will appear here." else "No saved names match.", color = Muted, style = MaterialTheme.typography.bodySmall)
                else state.echoSpeakerNames.take(5).forEach { saved -> TextButton(onClick = { name = saved.name }, enabled = !busy) { Text(saved.name) } }
                ErrorNotice(state.errors["echoSpeakerSave"])
                if (person.name != null) TextButton(onClick = { vm.nameEchoSpeaker(session, person.speaker, null) { editing = null } }, enabled = !busy) { Text("Remove name from this Rewind") }
            }
        }, confirmButton = { TextButton(onClick = { vm.nameEchoSpeaker(session, person.speaker, name) { editing = null } }, enabled = !busy && name.isNotBlank()) { Text(if (busy) "Saving…" else "Save") } }, dismissButton = { TextButton(onClick = { editing = null }, enabled = !busy) { Text("Cancel") } })
    }
}

internal fun speakerName(source: EchoNoteSource, session: EchoSession?): String {
    val labels = session?.speakerLabels?.items.orEmpty()
    val label = labels.firstOrNull { it.speaker == source.speaker }
    return source.speakerName ?: label?.name ?: label?.displayName ?: if (source.isSelf) "You" else if (source.speaker == null) "Unknown speaker" else "Speaker ${(labels.indexOfFirst { it.speaker == source.speaker }.takeIf { it >= 0 } ?: (source.speaker?.removePrefix("S")?.toIntOrNull() ?: 0)) + 1}"
}

@Composable fun EchoTranscriptScreen(vm: AppViewModel, state: AppState, id: String, back: () -> Unit) {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(id, state.account?.requestScope, lifecycle) { lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) { while (true) { vm.openEchoSession(id); delay(30_000) } } }
    DisposableEffect(id) { onDispose { vm.closeEchoSession(id) } }
    val session = state.selectedEchoSession?.takeIf { it.id == id }
    Column(Modifier.fillMaxSize()) {
        PageHeader("Transcript", back = back)
        BusyLine(session == null && "echoNote" in state.busy)
        ErrorNotice(state.errors["echoNote"], { vm.openEchoSession(id) })
        session?.let {
            val lines = session.transcription ?: session.live?.transcription.orEmpty()
            LazyColumn(Modifier.fillMaxSize().testTag("echo.transcript"), contentPadding = PaddingValues(24.dp), verticalArrangement = Arrangement.spacedBy(24.dp)) {
                item { Text(session.title ?: "Rewind", style = MaterialTheme.typography.headlineMedium) }
                item { EchoPeople(vm, state, session) }
                item { EchoTranscriptionStatus(vm, state, session, notices = true) }
                if (lines.isEmpty()) item { Text(when { session.transcription == null && session.live == null -> "The full transcription will appear here when processing finishes."; session.transcription == null -> "Nothing transcribed yet."; session.transcriptionIncomplete -> "No transcription is available yet."; else -> "No speech was detected." }, color = Muted) }
                items(lines, key = { it.id }) { source -> Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        Surface(color = Sage, shape = MaterialTheme.shapes.small) { Text(speakerName(source, session), Modifier.padding(horizontal = 10.dp, vertical = 5.dp), style = MaterialTheme.typography.bodySmall) }
                        Text(elapsedTime(session.startedAt, source.startedAt), color = Muted, style = MaterialTheme.typography.labelMedium)
                    }
                    SelectionContainer { Text(source.text, style = MaterialTheme.typography.bodyLarge) }
                } }
            }
        }
    }
}

@Composable internal fun EchoTranscriptionStatus(vm: AppViewModel, state: AppState, session: EchoSession, notices: Boolean = false) {
    if (notices) {
        if (session.transcription == null && session.live != null) Text(if (session.status == "recording") "Transcription so far. It continues while Rewind is on." else "Transcription so far. The rest is still being processed.", color = Muted)
        if (session.transcriptionIncomplete) Text("Some audio couldn't be transcribed. This transcription is incomplete.", color = Muted)
    }
    if (session.failedBatchIds.isNotEmpty()) {
        TextButton(onClick = { vm.retryEchoSession(session) }, enabled = "echoRetry" !in state.busy) { Text(if ("echoRetry" in state.busy) "Retrying…" else "Retry transcription") }
        ErrorNotice(state.errors["echoRetry"])
    }
}

@Composable internal fun EchoQuestionComposer(vm: AppViewModel, state: AppState, id: String, go: (String) -> Unit) {
    var text by rememberSaveable(id, state.account?.requestScope) { mutableStateOf("") }
    var attachments by remember(id, state.account?.requestScope) { mutableStateOf(emptyList<UploadedAttachment>()) }
    val pending = state.pendingEchoQuestion
    val owner = state.account?.requestScope
    val current = rememberUpdatedState(id to owner)
    val sending = "echoQuestion" in state.busy
    Column(Modifier.imePadding()) {
        ErrorNotice(state.errors["echoQuestion"])
        if (pending != null) {
            Text(pending.text, Modifier.padding(horizontal = 16.dp), color = Muted, maxLines = 3)
            TextButton(onClick = { vm.askEchoQuestion(id, pending.text, pending.attachmentIds) { text = ""; attachments = emptyList(); go("task/$it") } }, enabled = !sending, modifier = Modifier.fillMaxWidth()) { Text("Retry question") }
        } else ServerVoiceComposer(vm, text, { if ("echoQuestion" !in vm.state.value.busy) text = it }, sending, !sending,
            send = { question -> text = question; vm.askEchoQuestion(id, question.trim(), attachments.map { it.id }) { text = ""; attachments = emptyList(); go("task/$it") } },
            cancel = {}, prefix = "echo.question", sessionKey = "$owner:$id", isCurrent = { current.value == (id to owner) }, sendVoiceToChat = false,
            placeholder = "Ask about this note…", maxLength = 4000, clearOnSend = false, attachments = attachments, onAttachmentsChange = { attachments = it })
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable internal fun RewindStartSheet(state: AppState, length: Long, select: (Long) -> Unit, dismiss: () -> Unit, pro: () -> Unit = {}, start: () -> Unit) {
    val context = LocalContext.current
    val preferences = remember { context.getSharedPreferences("rewind_introduction", android.content.Context.MODE_PRIVATE) }
    val key = "consent_${state.account?.id}"
    val firstTime = remember(key) { !preferences.getBoolean(key, false) }
    ModalBottomSheet(onDismissRequest = dismiss) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 24.dp).padding(bottom = 32.dp), verticalArrangement = Arrangement.spacedBy(20.dp)) {
            if (firstTime) {
                RewindMark(52.dp)
                Text("Keep the words that matter.", style = MaterialTheme.typography.headlineMedium)
                Text("Tap Rewind to start, and tap again to stop. Rewind continues when you lock your phone.", style = MaterialTheme.typography.bodyMedium)
                Text("Audio is saved on your phone while Rewind is on and syncs to Impo for transcription, then your agent prepares a summary. Open Rewinds to read the summary and full transcription.", style = MaterialTheme.typography.bodyMedium)
            }
            Text("Rewind for", style = MaterialTheme.typography.titleMedium)
            NativeBridge.sessionLengthSeconds.forEach { seconds ->
                val allowed = state.profile.planPro || seconds <= NativeBridge.freeMaxLengthSeconds
                Row(Modifier.fillMaxWidth().clickable { if (allowed) select(seconds) else pro() }.heightIn(min = 48.dp).testTag("echo.length.${seconds / 3600}h"), verticalAlignment = Alignment.CenterVertically) {
                    RadioButton(selected = length == seconds, onClick = null, enabled = allowed)
                    Text(NativeBridge.lengthLabel(seconds) + if (allowed) "" else " · Pro", Modifier.weight(1f).padding(start = 12.dp), color = if (allowed) Ink else Muted)
                }
            }
            Text(if (state.profile.planPro) "Rewind stops by itself after this long, or earlier when you stop it." else "Rewind stops by itself after an hour, or earlier when you stop it. Impo Pro allows up to 8 hours.", color = Muted, style = MaterialTheme.typography.bodySmall)
            if (firstTime) {
                Text("Before you start a Rewind of a conversation, let everyone know and get their permission.", color = Muted, style = MaterialTheme.typography.bodySmall)
                TextButton(onClick = { openWeb(context, "https://impo.ai/privacy/") }) { Text("Privacy policy") }
            }
            Button(onClick = {
                preferences.edit().putBoolean(key, true).apply()
                start()
            }, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("echo.confirm")) { Text(if (firstTime) "Agree and start Rewind" else "Start Rewind") }
            TextButton(onClick = dismiss, modifier = Modifier.fillMaxWidth()) { Text("Not now") }
        }
    }
}

@Composable internal fun RewindStatusBanner(recording: ai.impo.nativebridge.EchoRecordingState, open: () -> Unit, pause: () -> Unit, stop: () -> Unit) {
    var now by remember { mutableStateOf(Instant.now()) }
    LaunchedEffect(recording.sessionId) { while (true) { now = Instant.now(); delay(1_000) } }
    Surface(onClick = open, color = androidx.compose.ui.graphics.Color(0xFF242424), contentColor = androidx.compose.ui.graphics.Color.White,
        shape = MaterialTheme.shapes.medium, modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp)) {
        Row(Modifier.padding(start = 16.dp, end = 4.dp, top = 4.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            RewindMark(28.dp)
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Text(if (recording.isPaused) "Rewind paused" else "Rewind", style = MaterialTheme.typography.bodyMedium)
                Text(if (recording.isPaused) "Microphone paused" else recording.startedAt?.let { elapsedTime(it.toString(), now.toString()) } ?: "00:00:00", style = MaterialTheme.typography.labelMedium, color = androidx.compose.ui.graphics.Color(0xFFB3B3B3))
            }
            IconButton(onClick = pause) { Icon(if (recording.isPaused) ImpoIcons.Play else ImpoIcons.Pause, if (recording.isPaused) "Resume Rewind" else "Pause Rewind", Modifier.size(20.dp)) }
            IconButton(onClick = stop, modifier = Modifier.testTag("echo.stop")) { Icon(ImpoIcons.Square, "Stop Rewind", Modifier.size(20.dp)) }
        }
    }
}

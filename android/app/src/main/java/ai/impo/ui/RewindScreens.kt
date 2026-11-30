package ai.impo.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.*
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import androidx.core.view.WindowCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import ai.impo.client.*
import ai.impo.data.*
import ai.impo.nativebridge.EchoRecordingState
import ai.impo.nativebridge.NativeBridge
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import kotlin.math.roundToInt

internal fun rewindSourceIncomplete(session: EchoSession) = session.transcriptionIncomplete == true || (session.missingBatchCount ?: 0) > 0
internal fun rewindCompletionMessages(session: EchoSession): List<String> = buildList {
    if ((session.missingBatchCount ?: 0) > 0) add("Some audio hasn't reached Impo. Sync this Rewind from the device that recorded it.")
    else if (rewindSourceIncomplete(session)) add("Some audio couldn't be transcribed. This transcription is incomplete.")
    if (session.chaptersIncomplete == true) add("Some chapters couldn't be completed. The available transcription is still shown.")
    if (session.speakers?.fallbackReason == "empty_second_pass") add("Speaker processing could not preserve all available speech. The original transcription is shown.")
}
internal fun rewindVisible(session: EchoSession) = session.status != "empty" || rewindCompletionMessages(session).isNotEmpty()
internal fun rewindEmptyText(session: EchoSession) = if (rewindSourceIncomplete(session) || session.status == "failed") "No transcription is available yet." else "No speech was detected."
internal fun rewindStatus(session: EchoSession): String = rewindCompletionMessages(session).firstOrNull() ?: when (session.status) {
    "recording" -> "Rewind is on · notes are written as you go"
    "ended", "summarizing" -> "Preparing the summary…"
    "empty" -> "No speech was detected."
    "failed" -> "Summary couldn't be completed. Open to view the transcription."
    else -> "Summary ready"
}
internal fun elapsedTime(start: String, value: String): String = runCatching {
    val seconds = Duration.between(Instant.parse(start), Instant.parse(value)).seconds.coerceAtLeast(0)
    "%02d:%02d:%02d".format(seconds / 3600, seconds / 60 % 60, seconds % 60)
}.getOrDefault("00:00:00")

/** The study's page inset, top and bottom scroll padding and the gap between page blocks. */
internal val RewindInset = 22.dp
internal val RewindGap = 20.dp

/** Today, Yesterday, or the weekday and date: the eyebrow over a day's Rewinds. */
internal fun rewindDayLabel(value: String, today: LocalDate = LocalDate.now()): String = runCatching {
    val date = Instant.parse(value).atZone(ZoneId.systemDefault()).toLocalDate()
    when (date) { today -> "Today"; today.minusDays(1) -> "Yesterday"; else -> date.format(DateTimeFormatter.ofPattern("EEEE, MMMM d")) }
}.getOrDefault("")
internal fun rewindClock(value: String): String = runCatching {
    Instant.parse(value).atZone(ZoneId.systemDefault()).format(DateTimeFormatter.ofLocalizedTime(FormatStyle.SHORT))
}.getOrDefault(value)

/** A Rewind library row's caption: start time, length and, for someone else's Family Rewind, who recorded it. */
internal fun rewindCaption(session: EchoSession): String =
    listOfNotNull(rewindClock(session.startedAt), recordingDuration(session.startedAt, session.endedAt), rewindRecordedBy(session.author)).joinToString(" · ")

/** A detail header's time line with the same recorder label as the list row: "7:35 AM – 7:40 AM · Recorded by Alice". */
internal fun rewindHeaderLine(span: String, author: MessageAuthor?): String = listOfNotNull(span, rewindRecordedBy(author)).joinToString(" · ")

/** Start and end times, with the end's date only when it falls on another day. Null when the start is unreadable. */
internal fun rewindSpan(startedAt: String, endedAt: String?): String? {
    val zone = ZoneId.systemDefault()
    val start = runCatching { Instant.parse(startedAt).atZone(zone) }.getOrNull() ?: return null
    val end = endedAt?.let { runCatching { Instant.parse(it).atZone(zone) }.getOrNull() }
    val time = DateTimeFormatter.ofLocalizedTime(FormatStyle.SHORT)
    return when {
        end == null -> start.format(time)
        start.toLocalDate() == end.toLocalDate() -> "${start.format(time)} – ${end.format(time)}"
        else -> "${start.format(time)} – ${end.format(DateTimeFormatter.ofLocalizedDateTime(FormatStyle.MEDIUM, FormatStyle.SHORT))}"
    }
}

/** A Rewind library row: quiet icon, title, then the time and a muted detail; top-aligned, as on iOS. */
@Composable private fun RewindRow(icon: androidx.compose.ui.graphics.vector.ImageVector, title: String, caption: String, detail: String,
    modifier: Modifier = Modifier, chevron: Boolean = true, onClick: (() -> Unit)? = null, end: @Composable () -> Unit = {}) {
    Row(modifier.fillMaxWidth().impoReadingCard().heightIn(min = 56.dp).clip(RoundedCornerShape(22.dp))
        .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier).padding(horizontal = 16.dp, vertical = 16.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Box(Modifier.size(24.dp, 22.dp), contentAlignment = Alignment.Center) { Icon(icon, null, Modifier.size(19.dp), tint = QuietIcon) }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium, color = Ink)
            Text(caption, style = MaterialTheme.typography.labelMedium, color = Muted)
            Text(detail, style = MaterialTheme.typography.labelMedium, color = Muted, maxLines = 3, overflow = TextOverflow.Ellipsis)
            end()
        }
        if (chevron) Icon(ImpoIcons.ChevronRight, null, Modifier.padding(top = 3.dp).size(14.dp), tint = QuietIcon)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable fun RewindScreen(vm: AppViewModel, state: AppState, go: (String) -> Unit, start: () -> Unit, stop: () -> Unit) {
    val debug by vm.debug.enabled.collectAsStateWithLifecycle()
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val context = LocalContext.current
    val recording by NativeBridge.recording.collectAsStateWithLifecycle()
    val active = recording.isRecording || recording.isPaused
    // New, ending and summarized Rewinds arrive as `rewind` notices (contracts/sync.md).
    ShowsResource(vm, state.account?.contextScope, "rewind")
    val local = state.localEchoSessions.filter { (!active || it.id != recording.sessionId) && state.echoSessions.none { remote -> remote.id == it.id } }
    val rows = state.echoSessions.filter { rewindVisible(it) && (!active || it.id != recording.sessionId) }
    val days = remember(rows) { rows.groupBy { rewindDayLabel(it.startedAt) }.toList() }
    val empty = state.echoSessionsLoaded && rows.isEmpty() && local.isEmpty() && !active && state.echoSessionCursor == null
    Column(Modifier.fillMaxSize()) {
        PageHeader("Rewind", actions = {
            GlassCircleButton(ImpoIcons.SlidersHorizontal, "Rewind settings", { go("rewind-settings") })
        })
        ErrorNotice(state.errors["echoSessions"], { vm.refreshEchoSessions() })
        PullToRefreshBox(isRefreshing = "echoSessions" in state.busy, onRefresh = { vm.refreshEchoSessions() }, modifier = Modifier.weight(1f)) {
            LazyColumn(Modifier.frostedScrollEdges().fillMaxSize().testTag("echo.notes"), contentPadding = PaddingValues(start = RewindInset, end = RewindInset, top = 12.dp, bottom = 24.dp)) {
                item {
                    Column(Modifier.fillMaxWidth().padding(bottom = 20.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                        // The mark and the lede share one row; the page header already names the screen.
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            RewindMark(38.dp)
                            Text("Start a Rewind now. Return to the details later.", style = MaterialTheme.typography.bodyLarge.copy(lineHeight = 24.sp), color = Muted)
                        }
                        Button(onClick = { if (active) stop() else start() }, shape = CircleShape,
                            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("echo.start")) {
                            if (active) Icon(ImpoIcons.Square, null, Modifier.size(17.dp)) else RewindMark(20.dp)
                            Spacer(Modifier.width(8.dp)); Text(if (active) "Stop Rewind" else "Start Rewind", style = MaterialTheme.typography.labelLarge)
                        }
                    }
                }
                if (active || local.isNotEmpty() || recording.pendingBatches > 0) item { Eyebrow("On this device", Modifier.padding(top = 8.dp, bottom = 4.dp)) }
                if (active) item {
                    RewindRow(ImpoIcons.AudioLines, "Rewind in progress", recording.startedAt?.let { shortDate(it.toString()) } ?: "Now",
                        "Notes are written while Rewind is on. Open to follow along.", chevron = recording.sessionId != null,
                        onClick = recording.sessionId?.let { id -> { go("echo-note/$id") } })
                }
                items(local, key = { "local:${it.id}" }) { session ->
                    RewindRow(ImpoIcons.CircleArrowUp, "Saved Rewind", listOfNotNull(shortDate(session.startedAt), recordingDuration(session.startedAt, session.endedAt)).joinToString(" · "), "Saved locally · waiting to sync", chevron = false) {
                        TextButton(onClick = { NativeBridge.retryUploads(context); NativeBridge.flushSessionEnds(context); vm.refreshEchoSessions() },
                            contentPadding = PaddingValues(0.dp)) { Text("Sync now") }
                    }
                }
                if (recording.pendingBatches > 0) item { Text("${recording.pendingBatches} saved on this phone · waiting to sync", color = Muted, modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp), style = MaterialTheme.typography.labelMedium) }
                if (empty) item {
                    // iOS: an h2 line and a muted explanation, no icon.
                    Column(Modifier.fillMaxWidth().padding(vertical = 24.dp).testTag("echo.sessions-empty"), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        Text("A place for your conversations.", style = MaterialTheme.typography.headlineMedium, color = Ink)
                        Text("Start a Rewind. When it ends, find the summary, key points and full transcription here.", style = MaterialTheme.typography.bodyLarge.copy(lineHeight = 24.sp), color = Muted)
                    }
                }
                if (!state.echoSessionsLoaded && rows.isEmpty() && "echoSessions" in state.busy) item {
                    Column(Modifier.fillMaxWidth().padding(vertical = 20.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        ImpoLoadingIndicator(Modifier.size(22.dp)); Text("Loading Rewinds…", color = Muted, style = MaterialTheme.typography.bodyMedium)
                    }
                }
                days.forEach { (label, sessions) ->
                    if (label.isNotEmpty()) item(key = "day:$label") { Eyebrow(label, Modifier.padding(top = 16.dp, bottom = 4.dp)) }
                    items(sessions, key = { it.id }) { session ->
                        RewindRow(ImpoIcons.BookOpen, session.title ?: "Rewind", rewindCaption(session), rewindCompletionMessages(session).firstOrNull() ?: session.summary ?: rewindStatus(session),
                            Modifier.testTag("echo.note.${session.id}"), onClick = { go("echo-note/${session.id}") }) {
                            if (debug) Text(session.transcriptionUsage?.displayText ?: "Transcription audio: unavailable for this Rewind.", color = Muted, style = MaterialTheme.typography.labelMedium)
                        }
                    }
                }
                if (state.echoSessionCursor != null) item {
                    ErrorNotice(state.errors["echoSessionsMore"], { vm.refreshEchoSessions(true) })
                    TextButton(onClick = { vm.refreshEchoSessions(true) }, enabled = "echoSessionsMore" !in state.busy,
                        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).padding(top = 8.dp).testTag("echo.notes-next")) {
                        Text(if ("echoSessionsMore" in state.busy) "Loading Rewinds…" else "Earlier Rewinds", color = Ink, style = MaterialTheme.typography.labelLarge)
                    }
                }
            }
        }
    }
}

/** Speaker badge: muted tint, 6dp corners, the same treatment inline in notes and over transcript passages. */
@Composable internal fun SpeakerBadge(label: String, modifier: Modifier = Modifier) {
    Text(label, modifier.background(Sage, RoundedCornerShape(6.dp)).padding(horizontal = 7.dp, vertical = 3.dp),
        style = MaterialTheme.typography.labelMedium.copy(fontSize = 13.sp), color = Ink)
}

@Composable fun EchoPeople(vm: AppViewModel, state: AppState, session: EchoSession) {
    var editing by remember(session.id) { mutableStateOf<String?>(null) }
    val labels = session.speakerLabels?.items.orEmpty()
    if (labels.isNotEmpty()) Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Eyebrow("Speakers")
        @OptIn(ExperimentalLayoutApi::class)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            labels.forEach { label ->
                // iOS: a compact 6dp-corner chip; the touch target stays 48dp.
                Surface(onClick = { vm.dismissError("echoSpeakerSave"); editing = label.speaker }, color = Sage, shape = RoundedCornerShape(6.dp),
                    modifier = Modifier.testTag("echo.speaker.${label.speaker}")) {
                    Box(Modifier.padding(horizontal = 10.dp, vertical = 8.dp), contentAlignment = Alignment.CenterStart) {
                        // An unconfirmed suggestion reads as a question next to the placeholder, as on iOS.
                        val placeholder = label.displayName ?: "Speaker ${labels.indexOf(label) + 1}"
                        Text(label.name ?: label.suggestion?.let { "$placeholder · ${it.name}?" } ?: placeholder, style = MaterialTheme.typography.labelMedium.copy(fontSize = 13.sp), color = Ink)
                    }
                }
            }
        }
    }
    val person = labels.firstOrNull { it.speaker == editing }
    if (person != null) {
        var name by rememberSaveable(session.id, person.speaker) { mutableStateOf(person.name.orEmpty()) }
        val busy = "echoSpeakerSave" in state.busy
        VisibleLaunchedEffect(name) { vm.searchEchoSpeakerNames(name) }
        RewindPageDialog("Name speaker", dismiss = { editing = null }, dismissEnabled = !busy) {
            Text("Who is ${person.displayName ?: "Speaker ${labels.indexOf(person) + 1}"}?", style = MaterialTheme.typography.headlineLarge, color = Ink)
            if (person.sample.isNotBlank()) PaperCard { Text("“${person.sample}”", color = Ink, maxLines = 4, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyLarge.copy(lineHeight = 26.sp)) }
            val suggestion = person.suggestion.takeIf { person.name == null }
            if (suggestion != null) Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Eyebrow("Suggested", Modifier.padding(bottom = 4.dp))
                Text("“${suggestion.evidence}”", color = Muted, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.testTag("echo.speaker-suggestion-evidence"))
                StudyRow("This is ${suggestion.name}", icon = ImpoIcons.User, modifier = Modifier.testTag("echo.speaker-suggestion"),
                    onClick = { if (!busy) vm.nameEchoSpeaker(session, person.speaker, suggestion.name) { editing = null } })
            }
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                RewindField(name, { name = it.take(80) }, label = "Name", enabled = !busy, modifier = Modifier.testTag("echo.speaker-name"))
                Text("Updates the note and transcription. Names are saved to your account for next time.", style = MaterialTheme.typography.labelMedium, color = Muted)
            }
            ErrorNotice(state.errors["echoSpeakerSave"])
            PrimaryCapsule(if (busy) "Saving…" else "Save", { vm.nameEchoSpeaker(session, person.speaker, name) { editing = null } }, enabled = !busy && name.isNotBlank())
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Eyebrow("Saved names", Modifier.padding(bottom = 4.dp))
                if (state.echoSpeakerNames.isEmpty() && "echoSpeakerNames" in state.busy) Text("Loading names…", color = Muted, style = MaterialTheme.typography.bodySmall)
                else if (state.echoSpeakerNames.isEmpty()) Text(if (name.isBlank()) "Names you add will appear here." else "No saved names match.", color = Muted, style = MaterialTheme.typography.bodySmall)
                else state.echoSpeakerNames.take(5).forEach { saved -> StudyRow(saved.name, icon = ImpoIcons.User, onClick = { if (!busy) name = saved.name }) }
            }
            if (person.name != null) TextButton(onClick = { vm.nameEchoSpeaker(session, person.speaker, null) { editing = null } }, enabled = !busy,
                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) { Text("Remove name from this Rewind", color = Ink, style = MaterialTheme.typography.labelLarge) }
        }
    }
}

/** At most two yes/no checks at the top of the Note: "Yes" names the speaker, "No" and ✕ (not sure) drop the guess (contracts/echo-speaker-names.md, Questions). */
@Composable fun EchoSpeakerQuestions(vm: AppViewModel, state: AppState, session: EchoSession) {
    val questions = session.speakerLabels?.questions.orEmpty()
    if (questions.isEmpty()) return
    val busy = "echoSpeakerSave" in state.busy
    Column(verticalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.testTag("echo.questions")) {
        Eyebrow("Who said this?")
        questions.forEach { question ->
            PaperCard(Modifier.testTag("echo.question.${question.speaker}"), tinted = true) {
                Row(verticalAlignment = Alignment.Top) {
                    Text("“${question.sample}”", Modifier.weight(1f), color = Ink, style = MaterialTheme.typography.bodyLarge.copy(lineHeight = 26.sp))
                    IconButton({ vm.nameEchoSpeaker(session, question.speaker, null, reject = true) {} }, Modifier.size(44.dp).offset(x = 12.dp, y = (-10).dp).testTag("echo.question.skip.${question.speaker}"), enabled = !busy) {
                        Icon(ImpoIcons.X, "Not sure, skip", Modifier.size(18.dp), tint = QuietIcon)
                    }
                }
                Text(if (question.owner) "Did you say this?" else "Did ${question.name} say this?", color = Muted, style = MaterialTheme.typography.bodyMedium)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    SecondaryCapsule("No", { vm.nameEchoSpeaker(session, question.speaker, null, reject = true) {} }, Modifier.weight(1f).testTag("echo.question.no.${question.speaker}"), enabled = !busy)
                    PrimaryCapsule("Yes", { vm.nameEchoSpeaker(session, question.speaker, question.name) {} }, Modifier.weight(1f).testTag("echo.question.yes.${question.speaker}"), enabled = !busy)
                }
            }
        }
        ErrorNotice(state.errors["echoSpeakerSave"])
    }
}

@Composable fun EchoTranscriptScreen(vm: AppViewModel, state: AppState, id: String, back: () -> Unit) {
    val debug by vm.debug.enabled.collectAsStateWithLifecycle()
    val clipboard = LocalClipboardManager.current
    var copied by remember(id) { mutableStateOf(false) }
    // Like the note reader: load once; `rewind` notices read it again while it is processed.
    VisibleLaunchedEffect(id, state.account?.contextScope) { vm.openEchoSession(id) }
    DisposableEffect(id) { vm.retainEchoSession(id); onDispose { vm.closeEchoSession(id) } }
    val session = state.selectedEchoSession?.takeIf { it.id == id }
    Column(Modifier.fillMaxSize()) {
        PageHeader("Transcript", back = back, actions = {
            TextButton(onClick = { session?.let { clipboard.setText(AnnotatedString(transcriptPlainText(it))); copied = true } }, enabled = (session?.transcription ?: session?.live?.transcription).orEmpty().isNotEmpty()) {
                Icon(if (copied) ImpoIcons.Check else ImpoIcons.Copy, null, Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp)); Text(if (copied) "Copied" else "Copy")
            }
        })
        BusyLine(session == null && "echoNote" in state.busy)
        ErrorNotice(state.errors["echoNote"], { vm.openEchoSession(id) })
        session?.let {
            val lines = session.transcription ?: session.live?.transcription.orEmpty()
            val paragraphs = remember(lines, session.speakers?.status) { transcriptParagraphs(session) }
            LazyColumn(Modifier.frostedScrollEdges().fillMaxSize().testTag("echo.transcript"), contentPadding = PaddingValues(start = RewindInset, end = RewindInset, top = 18.dp, bottom = 30.dp), verticalArrangement = Arrangement.spacedBy(RewindGap)) {
                item {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(session.title ?: "Rewind", style = MaterialTheme.typography.headlineLarge, color = Ink, modifier = Modifier.semantics { heading() })
                        rewindSpan(session.startedAt, session.endedAt)?.let { span ->
                            val day = runCatching { Instant.parse(session.startedAt).atZone(ZoneId.systemDefault()).format(DateTimeFormatter.ofPattern("MMMM d")) }.getOrNull()
                            Text(rewindHeaderLine(listOfNotNull(day, span).joinToString(" · "), session.author), style = MaterialTheme.typography.bodyLarge.copy(lineHeight = 24.sp), color = Muted)
                        }
                    }
                }
                item { EchoPeople(vm, state, session) }
                if (debug) item { Text(session.transcriptionUsage?.displayText ?: "Transcription audio: unavailable for this Rewind.", color = Muted, style = MaterialTheme.typography.labelMedium, modifier = Modifier.testTag("echo.transcription-usage")) }
                if ((session.transcription == null && session.live != null) || rewindCompletionMessages(session).isNotEmpty() || session.failedBatchIds.isNotEmpty()) item { EchoTranscriptionStatus(vm, state, session, notices = true) }
                if (lines.isEmpty()) item { Text(when { rewindSourceIncomplete(session) || !session.isProcessing -> rewindEmptyText(session); session.transcription == null && session.live == null -> "The full transcription will appear here when processing finishes."; else -> "Nothing transcribed yet." }, color = Muted) }
                items(paragraphs, key = { it.id }) { paragraph -> Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (paragraph.showSpeaker) SpeakerBadge(speakerName(paragraph.source, session))
                    SelectionContainer { Text(paragraph.text, style = MaterialTheme.typography.bodyLarge.copy(lineHeight = 28.sp), color = Ink) }
                } }
            }
        }
    }
}

@Composable internal fun EchoTranscriptionStatus(vm: AppViewModel, state: AppState, session: EchoSession, notices: Boolean = false) {
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        if (notices) {
            if (session.transcription == null && session.live != null) Text(if (session.status == "recording") "Transcription so far. It continues while Rewind is on." else "Transcription so far. The rest is still being processed.", color = Muted, style = MaterialTheme.typography.labelMedium)
        }
        rewindCompletionMessages(session).forEach { StatusLine(it, attention = true) }
        if (session.failedBatchIds.isNotEmpty()) {
            Button(onClick = { vm.retryEchoSession(session) }, enabled = "echoRetry" !in state.busy, shape = CircleShape,
                colors = ButtonDefaults.buttonColors(containerColor = Sage, contentColor = Ink), modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                Text(if ("echoRetry" in state.busy) "Retrying…" else "Retry transcription", style = MaterialTheme.typography.labelLarge)
            }
            ErrorNotice(state.errors["echoRetry"])
        }
    }
}

@Composable internal fun EchoQuestionComposer(vm: AppViewModel, state: AppState, id: String, go: (String) -> Unit) {
    var text by rememberSaveable(id, state.account?.contextScope) { mutableStateOf("") }
    var editRevision by rememberSaveable(id, state.account?.contextScope) { mutableStateOf(0) }
    val pending = state.pendingEchoQuestion
    val owner = state.account?.contextScope
    val attachments = rememberComposerAttachments(vm, "echo.question", "$owner:$id")
    val current = rememberUpdatedState(id to owner)
    VisibleLaunchedEffect(attachments.consumedDraftRevision) {
        if (current.value == (id to owner) && attachments.consumedDraftRevision == editRevision) { text = ""; editRevision++ }
    }
    val visible by rememberUpdatedState(LocalTabVisible.current)
    val sending = "echoQuestion" in state.busy
    Column(Modifier.frostedBackground(24.dp).imePadding()) {
        state.echoOutgoing?.let { entry ->
            LocalOutgoingRow(entry.outgoing(entry.delivery?.scope ?: "$owner:$id"), vm::downloadFile) {
                val command = entry.pending!!.command
                vm.askEchoQuestion(id, command.text, command.attachmentIds) { if (visible && current.value == (id to owner)) go("task/$it") }
            }
            entry.taskReceipt?.let { receipt -> TextButton(onClick = { if (visible && current.value == (id to owner)) go("task/${receipt.taskId}") }) { Text("Open conversation") } }
        }
        ErrorNotice(state.errors["echoQuestion"])
        if (pending != null && state.echoOutgoing == null) {
            Text(pending.text, Modifier.padding(horizontal = RewindInset), color = Muted, maxLines = 3)
            TextButton(onClick = { vm.askEchoQuestion(id, pending.text, pending.attachmentIds) { if (visible && current.value == (id to owner)) go("task/$it") } }, enabled = !sending, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) { Text("Retry question") }
        } else ServerVoiceComposer(vm, text, { if ("echoQuestion" !in vm.state.value.busy) { text = it; editRevision++ } }, sending, !sending && pending == null,
            send = { question ->
                val revision = editRevision
                val files = attachments.files
                val notice = attachments.notice
                vm.askEchoQuestion(id, question.trim(), files.map { it.id }, files = files.map { it.deliveredFile }, captured = {
                    if (current.value == (id to owner)) {
                        attachments.sent(files, notice, revision)
                        if (editRevision == revision) { text = ""; editRevision++ }
                    }
                }, captureFailed = {
                    if (current.value == (id to owner) && editRevision == revision && text.isEmpty()) { text = question; editRevision++ }
                }) { if (visible && current.value == (id to owner)) go("task/$it") }
            },
            cancel = {}, prefix = "echo.question", sessionKey = "$owner:$id", voiceKey = id, isCurrent = { current.value == (id to owner) },
            placeholder = "Ask about this note…", maxLength = 4000, clearOnSend = false, attachments = attachments)
    }
}

/** Selectable capsule from the study's choice group: forest when selected, muted otherwise. */
@Composable internal fun RewindChoiceChip(label: String, selected: Boolean, onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true) {
    Surface(onClick = onClick, shape = CircleShape, color = if (selected) Forest else Sage,
        contentColor = if (selected) LocalImpoColors.current.onForest else if (enabled) Ink else Muted,
        modifier = modifier.heightIn(min = 48.dp).semantics { this.selected = selected; role = Role.RadioButton }) {
        Box(Modifier.padding(horizontal = 12.dp), contentAlignment = Alignment.Center) { Text(label, style = MaterialTheme.typography.bodyLarge.copy(lineHeight = 22.sp)) }
    }
}

/** Study text field: label above, opaque surface, 12dp corners. */
@Composable internal fun RewindField(value: String, onValueChange: (String) -> Unit, label: String, modifier: Modifier = Modifier, enabled: Boolean = true, placeholder: String? = null) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(label, style = MaterialTheme.typography.bodyLarge, color = Muted)
        OutlinedTextField(value, onValueChange, modifier.fillMaxWidth().semantics { contentDescription = label }, enabled = enabled, singleLine = true,
            placeholder = placeholder?.let { { Text(it, color = Muted) } }, shape = RoundedCornerShape(12.dp),
            colors = OutlinedTextFieldDefaults.colors(focusedContainerColor = RaisedPaper, unfocusedContainerColor = RaisedPaper, disabledContainerColor = RaisedPaper,
                unfocusedBorderColor = LocalImpoColors.current.borderStrong, focusedBorderColor = Forest, focusedTextColor = Ink, unfocusedTextColor = Ink))
    }
}

/** A full-screen page over the current screen: back arrow, centred title, then the page's blocks at the study inset. */
@Composable internal fun RewindPageDialog(title: String, dismiss: () -> Unit, dismissEnabled: Boolean = true, tag: String? = null, content: @Composable ColumnScope.() -> Unit) {
    if (!LocalTabVisible.current) return
    Dialog(onDismissRequest = { if (dismissEnabled) dismiss() }, properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        val view = LocalView.current
        val dark = Paper.luminance() < 0.5f
        SideEffect { (view.parent as? DialogWindowProvider)?.window?.let { window -> WindowCompat.getInsetsController(window, view).apply { isAppearanceLightStatusBars = !dark; isAppearanceLightNavigationBars = !dark } } }
        Surface(Modifier.fillMaxSize().frostedBackground().then(if (tag != null) Modifier.testTag(tag) else Modifier), color = androidx.compose.ui.graphics.Color.Transparent, contentColor = Ink) {
            Column(Modifier.fillMaxSize().systemBarsPadding().imePadding()) {
                PageHeader(title, back = { if (dismissEnabled) dismiss() })
                Column(Modifier.weight(1f).frostedScrollEdges().verticalScroll(rememberScrollState()).padding(start = RewindInset, end = RewindInset, top = 18.dp, bottom = 30.dp),
                    verticalArrangement = Arrangement.spacedBy(RewindGap), content = content)
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable internal fun RewindStartSheet(state: AppState, length: Long, select: (Long) -> Unit, dismiss: () -> Unit, pro: () -> Unit = {}, start: () -> Unit) {
    val context = LocalContext.current
    val preferences = remember { context.getSharedPreferences("rewind_introduction", android.content.Context.MODE_PRIVATE) }
    val key = "consent_${state.account?.id}"
    val firstTime = remember(key) { !preferences.getBoolean(key, false) }
    ModalBottomSheet(onDismissRequest = dismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true), containerColor = Paper, contentColor = Ink) {
        Column(Modifier.fillMaxWidth().frostedScrollEdges().verticalScroll(rememberScrollState()).padding(horizontal = RewindInset).padding(top = 8.dp, bottom = 30.dp), verticalArrangement = Arrangement.spacedBy(RewindGap)) {
            if (firstTime) {
                RewindMark(52.dp)
                Text("Keep the words that matter.", style = MaterialTheme.typography.headlineLarge, color = Ink)
                Text("Tap Rewind to start, and tap again to stop. Rewind continues when you lock your phone.", style = MaterialTheme.typography.bodyLarge.copy(lineHeight = 26.sp))
                PaperCard {
                    Icon(ImpoIcons.ShieldCheck, null, Modifier.size(24.dp), tint = LocalImpoColors.current.iconStrong)
                    Text("Audio is saved on your phone while Rewind is on and syncs to Impo for transcription, then your agent prepares a summary. Open Rewinds to read the summary and full transcription.", style = MaterialTheme.typography.bodyLarge.copy(lineHeight = 26.sp))
                }
            }
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("Rewind for", style = MaterialTheme.typography.labelMedium.copy(fontSize = 13.sp, fontWeight = FontWeight.SemiBold), color = Ink)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    NativeBridge.sessionLengthSeconds.forEach { seconds ->
                        val allowed = state.profile.planPro || seconds <= NativeBridge.freeMaxLengthSeconds
                        RewindChoiceChip(NativeBridge.lengthLabel(seconds) + if (allowed) "" else " · Pro", length == seconds, { if (allowed) select(seconds) else pro() },
                            Modifier.testTag("echo.length.${seconds / 3600}h"), enabled = allowed)
                    }
                }
                Text(if (state.profile.planPro) "Rewind stops by itself after this long, or earlier when you stop it." else "Rewind stops by itself after an hour, or earlier when you stop it. Impo Pro allows up to 8 hours.", color = Muted, style = MaterialTheme.typography.labelMedium)
            }
            if (firstTime) Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text("Before you start a Rewind of a conversation, let everyone know and get their permission.", color = Muted, style = MaterialTheme.typography.labelMedium)
                TextButton(onClick = { openWeb(context, "https://impo.ai/privacy/") }, contentPadding = PaddingValues(0.dp)) { Text("Privacy policy") }
            }
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = {
                    preferences.edit().putBoolean(key, true).apply()
                    start()
                }, shape = CircleShape, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("echo.confirm")) {
                    RewindMark(26.dp); Spacer(Modifier.width(8.dp))
                    Text(if (firstTime) "Agree and start Rewind" else "Start Rewind", style = MaterialTheme.typography.labelLarge)
                }
                TextButton(onClick = dismiss, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) { Text("Not now", color = Ink, style = MaterialTheme.typography.labelLarge) }
            }
        }
    }
}

private val StripSurface = Color(0xFF1A1A1A)
private val StripInk = Color(0xFFF5F5F5)
private val StripPixel = Color(0xFFE6E6E6)
private const val ENERGY_SAMPLES = 32

@Composable internal fun FloatingRewind(recording: EchoRecordingState, open: () -> Unit, pause: () -> Unit, stop: () -> Unit) {
    var now by remember { mutableStateOf(Instant.now()) }
    LaunchedEffect(recording.sessionId) { while (true) { now = Instant.now(); delay(1_000) } }
    val levels = remember(recording.sessionId) { mutableStateListOf<Float>() }
    val latest by rememberUpdatedState(recording)
    LaunchedEffect(recording.sessionId) {
        while (true) {
            levels.add(if (latest.isRecording) NativeBridge.meter.value.level.coerceIn(0f, 1f) else 0f)
            if (levels.size > ENERGY_SAMPLES) levels.removeAt(0)
            delay(200)
        }
    }
    var position by remember { mutableStateOf<Offset?>(null) }
    var windowSize by remember { mutableStateOf(IntSize.Zero) }
    val topInset = with(LocalDensity.current) { 56.dp.toPx() }
    BoxWithConstraints(Modifier.fillMaxSize().safeDrawingPadding().imePadding().padding(8.dp)) {
        val horizontalLimit = (constraints.maxWidth - windowSize.width).coerceAtLeast(0).toFloat()
        val verticalLimit = (constraints.maxHeight - windowSize.height).coerceAtLeast(0).toFloat()
        fun bounded(point: Offset) = Offset(point.x.coerceIn(0f, horizontalLimit), point.y.coerceIn(0f, verticalLimit))
        fun anchor() = bounded(position ?: Offset(horizontalLimit, topInset))

        Row(Modifier.width(minOf(maxWidth, 308.dp))
            .onSizeChanged { windowSize = it }
            .absoluteOffset { anchor().let { IntOffset(it.x.roundToInt(), it.y.roundToInt()) } }
            .background(StripSurface, RoundedCornerShape(16.dp)).padding(end = 6.dp, top = 4.dp, bottom = 4.dp)
            .testTag("echo.floating"),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            Box(Modifier.size(48.dp).pointerInput(horizontalLimit, verticalLimit) {
                detectDragGestures { change, delta ->
                    change.consume()
                    position = bounded(anchor() + delta)
                }
            }, contentAlignment = Alignment.Center) {
                Icon(ImpoIcons.Menu, null, Modifier.size(14.dp), tint = StripInk)
            }
            Row(Modifier.weight(1f).heightIn(min = 48.dp).clip(RoundedCornerShape(8.dp))
                .clickable(onClickLabel = "Open live Rewind notes in Personal", onClick = open),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Box(Modifier.size(28.dp).background(Color(0xFFFAF5E9), CircleShape), contentAlignment = Alignment.Center) { RewindMark(24.dp) }
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(if (recording.isPaused) "Rewind paused" else "Rewind", fontSize = 14.sp, fontWeight = FontWeight.Medium,
                        maxLines = 1, overflow = TextOverflow.Ellipsis, color = StripInk)
                    val status = if (recording.isPaused) recording.message ?: "Microphone paused"
                        else recording.startedAt?.let { elapsedTime(it.toString(), now.toString()) } ?: "00:00:00"
                    Text(status, fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, color = StripInk.copy(alpha = .78f),
                        style = MaterialTheme.typography.labelMedium.copy(fontFeatureSettings = "tnum"))
                }
                if (recording.isRecording) RewindEnergy(levels, true, Modifier.width(40.dp).height(28.dp))
            }
            IconButton(onClick = pause) {
                Icon(if (recording.isPaused) ImpoIcons.Play else ImpoIcons.Pause,
                    if (recording.isPaused) "Resume Rewind" else "Pause Rewind", Modifier.size(18.dp), tint = StripInk)
            }
            StripButton(ImpoIcons.Square, "Stop Rewind", stop, Modifier.testTag("echo.stop"))
        }
    }
}

/** The strip's waveform with the speech flag; only this leaf follows the speech changes. */
@Composable private fun RewindEnergy(levels: List<Float>, isRecording: Boolean, modifier: Modifier) {
    // The first value is read once, outside composition's snapshot tracking; the flow supplies every later one.
    val initial = remember { NativeBridge.meter.value.speech }
    val speech by remember { NativeBridge.meter.map { it.speech }.distinctUntilChanged() }.collectAsStateWithLifecycle(initial)
    EchoWaveform(levels, isRecording, speech, modifier)
}

@Composable private fun StripButton(icon: androidx.compose.ui.graphics.vector.ImageVector, label: String, onClick: () -> Unit, modifier: Modifier = Modifier) {
    Surface(onClick = onClick, shape = CircleShape, color = StripInk, contentColor = Color(0xFF264D3D), modifier = modifier.size(48.dp)) {
        Box(contentAlignment = Alignment.Center) { Icon(icon, label, Modifier.size(18.dp)) }
    }
}

/** The square-pixel energy history from iOS's EchoWaveform: eleven rows, dim idle grid and an age fade toward the newest sample. */
@Composable internal fun EchoWaveform(levels: List<Float>, isRecording: Boolean, isSpeaking: Boolean, modifier: Modifier = Modifier) {
    Canvas(modifier) {
        val rows = 11
        val pitch = size.height / rows
        val columns = maxOf(1, (size.width / pitch).toInt())
        val edge = maxOf(1f, pitch * 0.67f)
        val origin = (size.width - columns * pitch) / 2
        val samples = if (levels.isEmpty()) List(ENERGY_SAMPLES) { 0f } else levels.takeLast(ENERGY_SAMPLES)
        for (column in 0 until columns) {
            val index = minOf(samples.size - 1, column * samples.size / columns)
            val level = if (isRecording) samples[index] else 0f
            val half = level * (rows / 2)
            val age = column.toFloat() / maxOf(1, columns - 1)
            for (row in 0 until rows) {
                val lit = isRecording && level > 0.015f && kotlin.math.abs(row - rows / 2) <= half
                val opacity = if (lit) (0.48f + age * 0.52f) * (if (isSpeaking) 1f else 0.55f) else if (isRecording) 0.10f else 0.055f
                drawRoundRect(StripPixel.copy(alpha = opacity), Offset(origin + column * pitch + (pitch - edge) / 2, row * pitch + (pitch - edge) / 2),
                    Size(edge, edge), CornerRadius(minOf(0.8f, edge * 0.15f)))
            }
        }
    }
}

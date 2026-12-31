package ai.impo.ui

import ai.impo.data.*
import ai.impo.localePattern
import ai.impo.interfaceInteger
import ai.impo.displayName
import ai.impo.title
import ai.impo.detail
import ai.impo.text
import ai.impo.span
import ai.impo.summary
import ai.impo.rewindRecordedBy
import ai.impo.label
import androidx.compose.ui.res.stringResource
import ai.impo.appString
import ai.impo.R
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.interaction.DragInteraction
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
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
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.clearAndSetSemantics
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
import ai.impo.nativebridge.EchoRecordingState
import ai.impo.nativebridge.NativeBridge
import ai.impo.nativebridge.LocalRewind
import ai.impo.nativebridge.RewindCopy
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import kotlin.math.abs
import kotlin.math.roundToInt

internal fun rewindSourceIncomplete(session: EchoSession) = session.transcriptionIncomplete == true || (session.missingBatchCount ?: 0) > 0
internal fun rewindCompletionMessages(session: EchoSession): List<String> = buildList {
    if ((session.missingBatchCount ?: 0) > 0) add(appString(R.string.rewind_some_audio_didnt_reach_impo))
    else if (rewindSourceIncomplete(session)) add(appString(R.string.rewind_some_audio_couldnt_be_transcribed))
    if (session.chaptersIncomplete == true) add(appString(R.string.rewind_some_chapters_couldnt_be_completed))
}
internal fun rewindVisible(session: EchoSession) = session.status != "empty" || rewindCompletionMessages(session).isNotEmpty()
internal fun rewindEmptyText(session: EchoSession) = if (rewindSourceIncomplete(session) || session.status == "failed") appString(R.string.rewind_no_transcription_is_available_yet) else appString(R.string.rewind_no_speech_was_detected)
internal fun rewindStatus(session: EchoSession): String = rewindCompletionMessages(session).firstOrNull() ?: when (session.status) {
    "recording" -> appString(R.string.rewind_rewind_is_on_notes_are)
    "ended", "summarizing" -> appString(R.string.rewind_preparing_the_summary)
    "empty" -> appString(R.string.rewind_no_speech_was_detected)
    "failed" -> appString(R.string.rewind_summary_couldnt_be_completed_open)
    else -> appString(R.string.rewind_summary_ready)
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
    when (date) { today -> appString(R.string.common_today); today.minusDays(1) -> appString(R.string.common_yesterday); else -> date.format(localePattern("EEEEMMMMd")) }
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
@Composable internal fun RewindRow(icon: androidx.compose.ui.graphics.vector.ImageVector, title: String, caption: String, detail: String,
    modifier: Modifier = Modifier, chevron: Boolean = true, onClick: (() -> Unit)? = null,
    recording: EchoRecordingState? = null, end: @Composable () -> Unit = {}) {
    Row(modifier.fillMaxWidth().impoReadingCard().heightIn(min = 56.dp).clip(RoundedCornerShape(22.dp))
        .then(if (onClick != null) Modifier.swipeCancelsClick().clickable(onClick = onClick) else Modifier).padding(horizontal = 16.dp, vertical = 16.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Box(Modifier.size(24.dp, 22.dp), contentAlignment = Alignment.Center) {
            if (recording != null) RewindSignal(recording) else Icon(icon, null, Modifier.size(19.dp), tint = QuietIcon)
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium, color = Ink)
            Text(caption, style = MaterialTheme.typography.labelMedium, color = Muted)
            Text(detail, style = MaterialTheme.typography.labelMedium, color = Muted, maxLines = 3, overflow = TextOverflow.Ellipsis)
            end()
        }
        if (chevron) Icon(ImpoIcons.ChevronRight, null, Modifier.padding(top = 3.dp).size(14.dp), tint = QuietIcon)
    }
}

@Composable internal fun CurrentPhoneRewind(recording: EchoRecordingState) {
    RewindRow(ImpoIcons.AudioLines, stringResource(GroupListRewind.title(recording)),
        recording.startedAt?.let { shortDate(it.toString()) } ?: stringResource(R.string.rewind_now),
        recording.message ?: stringResource(if (recording.isPaused) R.string.rewind_microphone_paused else R.string.phone_recording),
        chevron = false, recording = recording)
}

internal fun deviceRewindCaption(rewind: LocalRewind): String {
    val started = Instant.ofEpochMilli(rewind.startedAt).toString()
    return listOfNotNull(shortDate(started), recordingDuration(started, rewind.endedAt?.let { Instant.ofEpochMilli(it).toString() })).joinToString(" · ")
}

internal fun deviceRewindDetail(rewind: LocalRewind): String = when {
    !rewind.unavailable -> RewindCopy.QUEUED
    !rewind.legacyApproved -> appString(R.string.phone_legacy)
    else -> RewindCopy.UNSYNCED
}

@Composable private fun DeviceRewindRow(rewind: LocalRewind, retry: () -> Unit, delete: () -> Unit) {
    RewindRow(ImpoIcons.AudioLines, if (rewind.stopped) stringResource(R.string.common_rewind) else stringResource(R.string.rewind_rewind_in_progress),
        deviceRewindCaption(rewind), deviceRewindDetail(rewind), Modifier.testTag("echo.local.${rewind.sessionId}"), chevron = false) {
        if (rewind.unavailable) Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            if (rewind.stopped) TextButton(retry, Modifier.heightIn(min = 44.dp).testTag("echo.local.retry.${rewind.sessionId}"), contentPadding = PaddingValues(0.dp)) {
                Text(stringResource(R.string.common_retry), color = Forest, style = MaterialTheme.typography.labelLarge)
            }
            TextButton(delete, Modifier.heightIn(min = 44.dp).testTag("echo.local.delete.${rewind.sessionId}"), contentPadding = PaddingValues(0.dp)) {
                Text(stringResource(R.string.common_delete), color = LocalImpoColors.current.destructive, style = MaterialTheme.typography.labelLarge)
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable fun RewindScreen(vm: AppViewModel, state: AppState, go: (String) -> Unit, start: () -> Unit, stop: () -> Unit, titled: Boolean = true) {
    val debug by vm.debug.enabled.collectAsStateWithLifecycle()
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val recording by NativeBridge.recording.collectAsStateWithLifecycle()
    val active = recording.isRecording || recording.isPaused
    val changing = recording.isStarting || recording.isStopping
    // New, ending and summarized Rewinds arrive as `rewind` notices (contracts/sync.md).
    ShowsResource(vm, state.account?.contextScope, "rewind")
    val context = LocalContext.current
    val device by NativeBridge.deviceRewinds.collectAsStateWithLifecycle()
    LaunchedEffect(state.account?.contextScope) { NativeBridge.refreshDeviceRewinds(context) }
    val held = device.rewinds.takeIf { device.accountId != null && device.accountId == state.account?.id && state.activeFamily == null }.orEmpty()
    val local = rememberPhoneHistory(vm, state)
    val heldRows = held.filter { recording.sessionId == null || it.sessionId != recording.sessionId }
    val heldIds = heldRows.mapTo(mutableSetOf()) { it.sessionId }
    var deleting by remember { mutableStateOf<LocalRewind?>(null) }
    var retrying by remember(state.account?.contextScope) { mutableStateOf<LocalRewind?>(null) }
    val rows = state.echoSessions.filter { rewindVisible(it) && (!active || it.id != recording.sessionId) && it.id !in heldIds }
    var processing by remember(state.account?.contextScope) { mutableStateOf(state.echoSessions.filter { it.isProcessing }.mapTo(mutableSetOf()) { it.id }) }
    var completed by remember(state.account?.contextScope) { mutableStateOf<String?>(null) }
    LaunchedEffect(state.echoSessions) {
        state.echoSessions.firstOrNull { it.id in processing && it.status == "summarized" && it.noteId != null }?.let { completed = it.id }
        processing = state.echoSessions.filter { it.isProcessing }.mapTo(mutableSetOf()) { it.id }
    }
    ReviewAfter(completed, busy = state.errors["echoSessions"] != null || state.errors["echoSessionsMore"] != null)
    val days = remember(rows) { rows.groupBy { rewindDayLabel(it.startedAt) }.toList() }
    val empty = local.items.isEmpty() && state.echoSessionsLoaded && rows.isEmpty() && !active && heldRows.isEmpty() && state.echoSessionCursor == null
    Column(Modifier.fillMaxSize()) {
        if (titled) PageHeader(stringResource(R.string.common_rewind), actions = {
            GlassCircleButton(ImpoIcons.SlidersHorizontal, stringResource(R.string.rewind_rewind_settings), { go("rewind-settings") })
        }) else Row(Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 4.dp), horizontalArrangement = Arrangement.End) {
            GlassCircleButton(ImpoIcons.SlidersHorizontal, stringResource(R.string.rewind_rewind_settings), { go("rewind-settings") }, Modifier.testTag("rewind.settings"))
        }
        ErrorNotice(state.errors["echoSessions"], { vm.refreshEchoSessions() })
        PullToRefreshBox(isRefreshing = "echoSessions" in state.busy, onRefresh = { vm.refreshEchoSessions() }, modifier = Modifier.weight(1f)) {
            LazyColumn(Modifier.frostedScrollEdges().fillMaxSize().testTag("echo.notes"), contentPadding = PaddingValues(start = RewindInset, end = RewindInset, top = 12.dp, bottom = 24.dp)) {
                item {
                    Column(Modifier.fillMaxWidth().padding(bottom = 20.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                        // The mark and the lede share one row; the page header already names the screen.
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            RewindMark(38.dp)
                            Text(stringResource(R.string.rewind_start_a_rewind_now_return), style = MaterialTheme.typography.bodyLarge.copy(lineHeight = 24.sp), color = Muted)
                        }
                        Button(onClick = { if (active) stop() else start() }, enabled = !changing, shape = CircleShape,
                            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("echo.start")) {
                            if (active) Icon(ImpoIcons.Square, null, Modifier.size(17.dp)) else RewindMark(20.dp)
                            Spacer(Modifier.width(8.dp))
                            Text(when { recording.isStarting -> stringResource(R.string.rewind_starting); recording.isStopping -> stringResource(R.string.rewind_saving_your_rewind); active -> stringResource(R.string.navigation_stop_rewind); else -> stringResource(R.string.rewind_start_rewind) }, style = MaterialTheme.typography.labelLarge)
                        }
                    }
                }
                if (active || local.items.isNotEmpty() || heldRows.isNotEmpty()) item { Eyebrow(stringResource(R.string.rewind_on_this_device), Modifier.padding(top = 8.dp, bottom = 4.dp)) }
                if (active) item { CurrentPhoneRewind(recording) }
                phoneRows(local)
                items(heldRows, key = { "device:${it.sessionId}" }) { rewind ->
                    DeviceRewindRow(rewind, retry = { retrying = rewind }) { deleting = rewind }
                }
                if (state.activeFamily == null && !state.familyOnly) item(key = "synced-history") { SyncedAudioEntry(state) }
                if (empty) item {
                    // iOS: an h2 line and a muted explanation, no icon.
                    Column(Modifier.fillMaxWidth().padding(vertical = 24.dp).testTag("echo.sessions-empty"), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        Text(stringResource(R.string.rewind_a_place_for_your_conversations), style = MaterialTheme.typography.headlineMedium, color = Ink)
                        Text(stringResource(R.string.rewind_start_a_rewind_when_it), style = MaterialTheme.typography.bodyLarge.copy(lineHeight = 24.sp), color = Muted)
                    }
                }
                if (!state.echoSessionsLoaded && rows.isEmpty() && "echoSessions" in state.busy) item {
                    Column(Modifier.fillMaxWidth().padding(vertical = 20.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        ImpoLoadingIndicator(Modifier.size(22.dp)); Text(stringResource(R.string.rewind_loading_rewinds), color = Muted, style = MaterialTheme.typography.bodyMedium)
                    }
                }
                days.forEach { (label, sessions) ->
                    if (label.isNotEmpty()) item(key = "day:$label") { Eyebrow(label, Modifier.padding(top = 16.dp, bottom = 4.dp)) }
                    items(sessions, key = { it.id }) { session ->
                        RewindRow(ImpoIcons.BookOpen, session.title ?: stringResource(R.string.common_rewind), rewindCaption(session), rewindCompletionMessages(session).firstOrNull() ?: session.summary ?: rewindStatus(session),
                            Modifier.testTag("echo.note.${session.id}"), onClick = { go("echo-note/${session.id}") }) {
                            if (debug) Text(session.transcriptionUsage?.displayText ?: stringResource(R.string.rewind_transcription_audio_unavailable_for_this), color = Muted, style = MaterialTheme.typography.labelMedium)
                        }
                    }
                }
                if (state.echoSessionCursor != null) item {
                    ErrorNotice(state.errors["echoSessionsMore"], { vm.refreshEchoSessions(true) })
                    TextButton(onClick = { vm.refreshEchoSessions(true) }, enabled = "echoSessionsMore" !in state.busy,
                        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).padding(top = 8.dp).testTag("echo.notes-next")) {
                        Text(if ("echoSessionsMore" in state.busy) stringResource(R.string.rewind_loading_rewinds) else stringResource(R.string.rewind_earlier_rewinds), color = Ink, style = MaterialTheme.typography.labelLarge)
                    }
                }
            }
        }
    }
    retrying?.let { rewind ->
        AlertDialog(onDismissRequest = { retrying = null }, title = { Text(stringResource(R.string.common_retry)) },
            text = { Text(appString(R.string.phone_legacy)) },
            confirmButton = { TextButton({
                retrying = null
                if (state.account?.id == device.accountId && state.activeFamily == null)
                    NativeBridge.retryDeviceRewind(context, rewind.sessionId)
            }) { Text(appString(R.string.common_retry)) } },
            dismissButton = { TextButton({ retrying = null }) { Text(appString(R.string.common_cancel)) } })
    }
    deleting?.let { rewind ->
        AlertDialog(onDismissRequest = { deleting = null }, title = { Text(stringResource(R.string.rewind_session_delete_this_rewind_from_device)) },
            text = { Text(stringResource(R.string.rewind_local_delete_description)) },
            confirmButton = { TextButton({ deleting = null; NativeBridge.deleteDeviceRewind(context, rewind.sessionId) }, Modifier.testTag("echo.local.delete.confirm")) {
                Text(stringResource(R.string.common_delete), color = LocalImpoColors.current.destructive)
            } },
            dismissButton = { TextButton({ deleting = null }) { Text(stringResource(R.string.common_cancel)) } })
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
        Eyebrow(stringResource(R.string.rewind_speakers))
        @OptIn(ExperimentalLayoutApi::class)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            labels.forEach { label ->
                // iOS: a compact 6dp-corner chip; the touch target stays 48dp.
                Surface(onClick = { vm.dismissError("echoSpeakerSave"); editing = label.speaker }, color = Sage, shape = RoundedCornerShape(6.dp),
                    modifier = Modifier.testTag("echo.speaker.${label.speaker}")) {
                    Box(Modifier.padding(horizontal = 10.dp, vertical = 8.dp), contentAlignment = Alignment.CenterStart) {
                        // An unconfirmed suggestion reads as a question next to the placeholder, as on iOS.
                        val placeholder = label.displayName ?: appString(R.string.rewind_speaker_1_s, labels.indexOf(label) + 1)
                        Text(label.name ?: label.suggestion?.let { stringResource(R.string.rewind_1_s_2_s_question, placeholder, it.name) } ?: placeholder, style = MaterialTheme.typography.labelMedium.copy(fontSize = 13.sp), color = Ink)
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
        RewindPageDialog(stringResource(R.string.rewind_name_speaker), dismiss = { editing = null }, dismissEnabled = !busy) {
            Text(stringResource(R.string.rewind_who_is_1_s_question, person.displayName ?: appString(R.string.rewind_speaker_1_s, interfaceInteger(labels.indexOf(person) + 1))), style = MaterialTheme.typography.headlineLarge, color = Ink)
            if (person.sample.isNotBlank()) PaperCard { Text("“${person.sample}”", color = Ink, maxLines = 4, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyLarge.copy(lineHeight = 26.sp)) }
            val suggestion = person.suggestion.takeIf { person.name == null }
            if (suggestion != null) Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Eyebrow(stringResource(R.string.rewind_suggested), Modifier.padding(bottom = 4.dp))
                Text("“${suggestion.evidence}”", color = Muted, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.testTag("echo.speaker-suggestion-evidence"))
                StudyRow(stringResource(R.string.rewind_this_is_1_s, suggestion.name), icon = ImpoIcons.User, modifier = Modifier.testTag("echo.speaker-suggestion"),
                    onClick = { if (!busy) vm.nameEchoSpeaker(session, person.speaker, suggestion.name) { editing = null } })
            }
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                RewindField(name, { name = it.take(80) }, label = stringResource(R.string.rewind_name), enabled = !busy, modifier = Modifier.testTag("echo.speaker-name"))
                Text(stringResource(R.string.rewind_updates_the_note_and_transcription), style = MaterialTheme.typography.labelMedium, color = Muted)
            }
            ErrorNotice(state.errors["echoSpeakerSave"])
            PrimaryCapsule(if (busy) stringResource(R.string.common_saving) else stringResource(R.string.common_save), { vm.nameEchoSpeaker(session, person.speaker, name) { editing = null } }, enabled = !busy && name.isNotBlank())
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Eyebrow(stringResource(R.string.rewind_saved_names), Modifier.padding(bottom = 4.dp))
                if (state.echoSpeakerNames.isEmpty() && "echoSpeakerNames" in state.busy) Text(stringResource(R.string.rewind_loading_names), color = Muted, style = MaterialTheme.typography.bodySmall)
                else if (state.echoSpeakerNames.isEmpty()) Text(if (name.isBlank()) stringResource(R.string.rewind_names_you_add_will_appear) else stringResource(R.string.rewind_no_saved_names_match), color = Muted, style = MaterialTheme.typography.bodySmall)
                else state.echoSpeakerNames.take(5).forEach { saved -> StudyRow(saved.name, icon = ImpoIcons.User, onClick = { if (!busy) name = saved.name }) }
            }
            if (person.name != null) TextButton(onClick = { vm.nameEchoSpeaker(session, person.speaker, null) { editing = null } }, enabled = !busy,
                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) { Text(stringResource(R.string.rewind_remove_name_from_this_rewind), color = Ink, style = MaterialTheme.typography.labelLarge) }
        }
    }
}

/** At most two yes/no checks at the top of the Note: "Yes" names the speaker, "No" and ✕ (not sure) drop the guess (contracts/echo-speaker-names.md, Questions). */
@Composable fun EchoSpeakerQuestions(vm: AppViewModel, state: AppState, session: EchoSession) {
    val questions = session.speakerLabels?.questions.orEmpty()
    if (questions.isEmpty()) return
    val busy = "echoSpeakerSave" in state.busy
    Column(verticalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.testTag("echo.questions")) {
        Eyebrow(stringResource(R.string.rewind_who_said_this_question))
        questions.forEach { question ->
            PaperCard(Modifier.testTag("echo.question.${question.speaker}"), tinted = true) {
                Row(verticalAlignment = Alignment.Top) {
                    Text("“${question.sample}”", Modifier.weight(1f), color = Ink, style = MaterialTheme.typography.bodyLarge.copy(lineHeight = 26.sp))
                    IconButton({ vm.nameEchoSpeaker(session, question.speaker, null, reject = true) {} }, Modifier.size(44.dp).offset(x = 12.dp, y = (-10).dp).testTag("echo.question.skip.${question.speaker}"), enabled = !busy) {
                        Icon(ImpoIcons.X, stringResource(R.string.rewind_not_sure_skip), Modifier.size(18.dp), tint = QuietIcon)
                    }
                }
                Text(if (question.owner) stringResource(R.string.rewind_did_you_say_this_question) else stringResource(R.string.rewind_did_1_s_say_this_question, question.name), color = Muted, style = MaterialTheme.typography.bodyMedium)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    SecondaryCapsule(stringResource(R.string.rewind_no), { vm.nameEchoSpeaker(session, question.speaker, null, reject = true) {} }, Modifier.weight(1f).testTag("echo.question.no.${question.speaker}"), enabled = !busy)
                    PrimaryCapsule(stringResource(R.string.rewind_yes), { vm.nameEchoSpeaker(session, question.speaker, question.name) {} }, Modifier.weight(1f).testTag("echo.question.yes.${question.speaker}"), enabled = !busy)
                }
            }
        }
        ErrorNotice(state.errors["echoSpeakerSave"])
    }
}

@Composable fun EchoTranscriptScreen(vm: AppViewModel, state: AppState, id: String, back: () -> Unit, at: Long? = null) {
    val debug by vm.debug.enabled.collectAsStateWithLifecycle()
    val clipboard = LocalClipboardManager.current
    var copied by remember(id) { mutableStateOf(false) }
    // Like the note reader: load once; `rewind` notices read it again while it is processed.
    VisibleLaunchedEffect(id, state.account?.contextScope) { vm.openEchoSession(id) }
    DisposableEffect(id) { vm.retainEchoSession(id); onDispose { vm.closeEchoSession(id) } }
    val session = state.selectedEchoSession?.takeIf { it.id == id }
    val list = rememberLazyListState()
    val focus = remember(id) { mutableStateOf<String?>(null) }
    var following by remember(id) { mutableStateOf(true) }
    var linkUsed by rememberSaveable(id, at) { mutableStateOf(false) }
    val player = if (session?.audioAvailable == true) rememberRewindAudioPlayer(vm, id, state.account?.contextScope, at.takeIf { !linkUsed }) else null
    LaunchedEffect(list) { list.interactionSource.interactions.collect { if (it is DragInteraction.Start) following = false } }
    Column(Modifier.fillMaxSize()) {
        PageHeader(stringResource(R.string.rewind_transcript), back = back, actions = {
            TextButton(onClick = { session?.let { clipboard.setText(AnnotatedString(transcriptPlainText(it))); copied = true } }, enabled = (session?.transcription ?: session?.live?.transcription).orEmpty().isNotEmpty()) {
                Icon(if (copied) ImpoIcons.Check else ImpoIcons.Copy, null, Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp)); Text(if (copied) stringResource(R.string.rewind_copied) else stringResource(R.string.common_copy))
            }
        })
        if (session == null && "echoNote" in state.busy) RewindLoading(id) { vm.openEchoSession(id) }
        ErrorNotice(state.errors["echoNote"], { vm.openEchoSession(id) })
        session?.let {
            val lines = session.transcription ?: session.live?.transcription.orEmpty()
            val paragraphs = remember(lines, session.speakers?.status) { transcriptParagraphs(session) }
            val spans = remember(paragraphs) { rewindParagraphSpans(paragraphs, lines) }
            val order = remember(paragraphs) { paragraphs.withIndex().associate { it.value.id to it.index } }
            val status = (session.transcription == null && session.live != null) || rewindCompletionMessages(session).isNotEmpty()
            val retry = rewindOffersRetry(session)
            val lead = 2 + (if (debug) 1 else 0) + (if (status) 1 else 0) + (if (retry) 1 else 0) + (if (lines.isEmpty()) 1 else 0)
            val top = with(LocalDensity.current) { 12.dp.roundToPx() }
            LaunchedEffect(at, spans) {
                if (at == null || linkUsed || spans.isEmpty()) return@LaunchedEffect
                val span = spans[rewindHighlight(spans, at) ?: 0]
                linkUsed = true
                focus.value = span.id
                order[span.id]?.let { list.scrollToItem(lead + it, -top) }
            }
            LaunchedEffect(player, spans) {
                if (player == null) return@LaunchedEffect
                snapshotFlow { if (player.engaged) player.time.longValue else REWIND_AUDIO_NO_TIME }
                    .map { time -> if (time == REWIND_AUDIO_NO_TIME) null else rewindHighlight(spans, time)?.let { spans[it].id } }
                    .distinctUntilChanged()
                    .collect { current -> if (current != null) focus.value = current }
            }
            LaunchedEffect(player, order, lead) {
                if (player == null) return@LaunchedEffect
                snapshotFlow { focus.value to following }.collectLatest { (current, follow) ->
                    val index = current?.let { order[it] }?.plus(lead)
                    if (index != null && follow && player.engaged) {
                        val info = list.layoutInfo
                        val item = info.visibleItemsInfo.firstOrNull { it.index == index }
                        if (item == null || item.offset < 0 || item.offset + item.size > info.viewportEndOffset - info.afterContentPadding) list.animateScrollToItem(index, -top)
                    }
                }
            }
            val tap = remember(player, spans) {
                player?.let { audio ->
                    val known = spans.associateBy { it.id }
                    val seek: (RewindParagraph) -> Unit = { paragraph ->
                        known[paragraph.id]?.let { span -> following = true; focus.value = span.id; audio.seek(span) }
                    }
                    seek
                }
            }
            LazyColumn(Modifier.weight(1f).frostedScrollEdges().fillMaxWidth().testTag("echo.transcript"), state = list, contentPadding = PaddingValues(start = RewindInset, end = RewindInset, top = 18.dp, bottom = 30.dp), verticalArrangement = Arrangement.spacedBy(RewindGap)) {
                item {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(session.title ?: stringResource(R.string.common_rewind), style = MaterialTheme.typography.headlineLarge, color = Ink, modifier = Modifier.semantics { heading() })
                        rewindSpan(session.startedAt, session.endedAt)?.let { span ->
                            val day = runCatching { Instant.parse(session.startedAt).atZone(ZoneId.systemDefault()).format(localePattern("MMMMd")) }.getOrNull()
                            Text(rewindHeaderLine(listOfNotNull(day, span).joinToString(" · "), session.author), style = MaterialTheme.typography.bodyLarge.copy(lineHeight = 24.sp), color = Muted)
                        }
                        if (!session.audioAvailable && session.audioRetention == RewindAudio.DELETE) Text(stringResource(R.string.rewind_audio_choice_audio_not_kept_for_this), style = MaterialTheme.typography.labelMedium, color = Muted, modifier = Modifier.testTag("echo.audio.not-kept"))
                    }
                }
                item { EchoPeople(vm, state, session) }
                if (debug) item { Text(session.transcriptionUsage?.displayText ?: stringResource(R.string.rewind_transcription_audio_unavailable_for_this), color = Muted, style = MaterialTheme.typography.labelMedium, modifier = Modifier.testTag("echo.transcription-usage")) }
                if (status) item { EchoTranscriptionStatus(session, notices = true) }
                if (retry) item { RewindRetry(vm, state, session) }
                if (lines.isEmpty()) item { Text(when { rewindSourceIncomplete(session) || !session.isProcessing -> rewindEmptyText(session); session.transcription == null && session.live == null -> stringResource(R.string.rewind_the_full_transcription_will_appear); else -> stringResource(R.string.rewind_nothing_transcribed_yet) }, color = Muted) }
                items(paragraphs, key = { it.id }) { paragraph ->
                    TranscriptParagraph(paragraph, if (paragraph.showSpeaker) speakerName(paragraph.source, session) else null, focus, tap)
                }
            }
            if (player != null) RewindAudioBar(player, remember(session.timeZone) { rewindAudioZone(session.timeZone) }, following, follow = { following = true })
        }
    }
}

@Composable private fun TranscriptParagraph(paragraph: RewindParagraph, speaker: String?, focus: State<String?>, tap: ((RewindParagraph) -> Unit)?) {
    val tint = AccentMuted
    val touch = remember { MutableInteractionSource() }
    Column(Modifier.fillMaxWidth()
        .drawBehind {
            if (focus.value == paragraph.id) {
                val pad = 10.dp.toPx()
                drawRoundRect(tint, Offset(-pad, -pad), Size(size.width + pad * 2, size.height + pad * 2), CornerRadius(12.dp.toPx()))
            }
        }
        .then(if (tap == null) Modifier else Modifier
            .clickable(touch, indication = null, onClickLabel = stringResource(R.string.rewind_play_from_here)) { tap(paragraph) }
            .semantics { selected = focus.value == paragraph.id }),
        verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (speaker != null) SpeakerBadge(speaker)
        SelectionContainer { Text(paragraph.text, style = MaterialTheme.typography.bodyLarge.copy(lineHeight = 28.sp), color = Ink) }
    }
}

internal fun rewindOffersRetry(session: EchoSession) = session.canRetry && (session.status == "failed" || session.transcriptionIncomplete == true)

@Composable internal fun RewindRetry(vm: AppViewModel, state: AppState, session: EchoSession) {
    val busy = "echoRetry" in state.busy
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        SecondaryCapsule(stringResource(R.string.common_try_again), { vm.retryEchoSession(session.id) }, Modifier.testTag("echo.retry"), enabled = !busy, fill = false)
        if (state.errors["echoRetry"] != null) StatusLine(stringResource(R.string.rewind_retry_failed), attention = true)
    }
}

@Composable internal fun EchoTranscriptionStatus(session: EchoSession, notices: Boolean = false) {
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        if (notices) {
            if (session.transcription == null && session.live != null) Text(if (session.status == "recording") stringResource(R.string.rewind_transcription_so_far_it_continues) else stringResource(R.string.rewind_transcription_so_far_the_rest), color = Muted, style = MaterialTheme.typography.labelMedium)
        }
        rewindCompletionMessages(session).forEach { StatusLine(it, attention = true) }
    }
}

@Composable internal fun EchoQuestionComposer(vm: AppViewModel, state: AppState, id: String, go: (String) -> Unit) {
    var text by rememberSaveable(id, state.account?.contextScope) { mutableStateOf("") }
    var editRevision by rememberSaveable(id, state.account?.contextScope) { mutableStateOf(0) }
    val owner = state.account?.contextScope
    val attachments = rememberComposerAttachments(vm, "echo.question", "$owner:$id")
    val current = rememberUpdatedState(id to owner)
    VisibleLaunchedEffect(attachments.consumedDraftRevision) {
        if (current.value == (id to owner) && attachments.consumedDraftRevision == editRevision) { text = ""; editRevision++ }
    }
    val visible by rememberUpdatedState(LocalTabVisible.current)
    val sending = "echoQuestion" in state.busy
    val lastFailed = state.echoOutgoing.lastOrNull { it.delivery?.phase == "failed" }?.clientMessageId
    Column(Modifier.frostedBackground(24.dp).imePadding()) {
        if (state.echoOutgoing.isNotEmpty()) Column(Modifier.heightIn(max = 280.dp).verticalScroll(rememberScrollState())) { state.echoOutgoing.forEach { entry ->
            LocalOutgoingRow(entry.outgoing(entry.delivery?.scope ?: "$owner:$id"), vm::downloadFile,
                dismiss = { vm.dismissEchoQuestionFailure(id, entry.clientMessageId) }, failureReason = state.errors["echoQuestion"].takeIf { entry.clientMessageId == lastFailed }) {
                vm.askEchoQuestion(id, "", emptyList(), retrying = entry.clientMessageId) { if (visible && current.value == (id to owner)) go("task/$it") }
            }
            entry.taskReceipt?.let { receipt -> TextButton(onClick = { if (visible && current.value == (id to owner)) go("task/${receipt.taskId}") }) { Text(stringResource(R.string.rewind_open_task)) } }
        } }
        ErrorNotice(state.errors["echoQuestion"])
        ServerVoiceComposer(vm, text, { text = it; editRevision++ }, sending, true,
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
            ask = NoteComposerLook, clearOnSend = false, attachments = attachments)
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

private val StripSurface = Color(0xFF1A1A1A)
private val StripInk = Color(0xFFF5F5F5)
private val StripPixel = Color(0xFFE6E6E6)
private const val ENERGY_SAMPLES = 32

@Composable internal fun FloatingRewind(recording: EchoRecordingState, overGroupList: Boolean, open: () -> Unit, pause: () -> Unit, stop: () -> Unit) {
    val context = LocalContext.current
    var mode by remember { mutableStateOf(RewindWindowStore.read(context)) }
    fun choose(next: RewindWindowMode) { mode = next; RewindWindowStore.save(context, next) }
    var now by remember { mutableStateOf(Instant.now()) }
    LaunchedEffect(recording.sessionId) { while (true) { now = Instant.now(); delay(1_000) } }
    val levels = remember(recording.sessionId) { mutableStateListOf<Float>() }
    val showLevels = recording.isCapturing && mode == RewindWindowMode.Full && motionEnabled()
    LaunchedEffect(recording.sessionId, showLevels) {
        levels.clear()
        if (!showLevels) return@LaunchedEffect
        while (true) {
            levels.add(NativeBridge.meter.value.level.coerceIn(0f, 1f))
            if (levels.size > ENERGY_SAMPLES) levels.removeAt(0)
            delay(200)
        }
    }
    var corner by remember { mutableStateOf<Offset?>(null) }
    var windowHeight by remember { mutableIntStateOf(0) }
    if (!mode.showsWindow(overGroupList)) return
    val density = LocalDensity.current
    val topInset = with(density) { 56.dp.toPx() }
    BoxWithConstraints(Modifier.fillMaxSize().safeDrawingPadding().imePadding().padding(8.dp)) {
        val width = minOf(maxWidth, mode.width)
        val widthPx = with(density) { width.toPx() }
        val areaWidth = constraints.maxWidth.toFloat()
        val areaHeight = constraints.maxHeight.toFloat()
        fun place(point: Offset?) = rewindWindowCorner(point, widthPx, windowHeight.toFloat(), areaWidth, areaHeight, topInset)
        val drag = Modifier.pointerInput(mode, areaWidth, areaHeight) {
            detectDragGestures { change, delta ->
                change.consume()
                corner = place(place(corner) + delta)
            }
        }
        val placed = Modifier.width(width).onSizeChanged { windowHeight = it.height }
            .absoluteOffset { place(corner).let { IntOffset((it.x - widthPx).roundToInt(), it.y.roundToInt()) } }
        if (mode == RewindWindowMode.Compact) {
            val timer = rewindTimer(recording, now)
            val expand = stringResource(R.string.nav_shell_expand_rewind_controls)
            val label = stringResource(GroupListRewind.title(recording))
            Row(placed.height(48.dp).background(StripSurface, CircleShape).clip(CircleShape).then(drag)
                .clickable(role = Role.Button) { choose(RewindWindowMode.Full) }.testTag("echo.expand")
                .clearAndSetSemantics { contentDescription = expand; stateDescription = "$label · $timer"; role = Role.Button }
                .padding(horizontal = 8.dp),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally)) {
                RewindSignal(recording)
                Text(timer, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, color = StripInk,
                    style = MaterialTheme.typography.labelLarge.copy(fontFeatureSettings = "tnum"))
            }
            return@BoxWithConstraints
        }
        Row(placed.background(StripSurface, RoundedCornerShape(16.dp)).padding(end = 6.dp, top = 4.dp, bottom = 4.dp)
            .testTag("echo.floating"),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            Box(Modifier.size(48.dp).then(drag), contentAlignment = Alignment.Center) {
                Icon(ImpoIcons.Menu, null, Modifier.size(14.dp), tint = StripInk)
            }
            Row(Modifier.weight(1f).heightIn(min = 48.dp).clip(RoundedCornerShape(8.dp))
                .clickable(onClickLabel = stringResource(R.string.rewind_start_page_see_all_rewinds), onClick = open),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                RewindSignal(recording, diameter = 26.dp)
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(if (recording.isCapturing) stringResource(R.string.common_rewind) else stringResource(GroupListRewind.title(recording)), fontSize = 14.sp, fontWeight = FontWeight.Medium,
                        lineHeight = 18.sp, color = StripInk)
                    val status = recording.message
                        ?: if (recording.isPaused) recording.message ?: appString(R.string.rewind_microphone_paused)
                        else recording.startedAt?.let { elapsedTime(it.toString(), now.toString()) } ?: "00:00:00"
                    Text(status, fontSize = 11.sp, lineHeight = 14.sp, color = StripInk.copy(alpha = .78f),
                        style = MaterialTheme.typography.labelMedium.copy(fontFeatureSettings = "tnum"))
                }
                if (showLevels && width >= 340.dp) RewindEnergy(levels, true, Modifier.width(32.dp).height(28.dp))
            }
            IconButton(onClick = pause) {
                Icon(if (recording.isPaused) ImpoIcons.Play else ImpoIcons.Pause,
                    if (recording.isPaused) stringResource(R.string.rewind_resume_rewind) else stringResource(R.string.rewind_pause_rewind), Modifier.size(18.dp), tint = StripInk)
            }
            IconButton(onClick = { choose(RewindWindowMode.Compact) }, Modifier.testTag("echo.minimize")) {
                Icon(ImpoIcons.ChevronDown, stringResource(R.string.nav_shell_minimize_rewind_controls), Modifier.size(16.dp), tint = StripInk)
            }
            StripButton(ImpoIcons.Square, stringResource(R.string.navigation_stop_rewind), stop, Modifier.testTag("echo.stop"))
        }
    }
}

@Composable private fun RewindEnergy(levels: List<Float>, isRecording: Boolean, modifier: Modifier) {
    val initial = remember { NativeBridge.meter.value.speech }
    val speech by remember { NativeBridge.meter.map { it.speech }.distinctUntilChanged() }.collectAsStateWithLifecycle(initial)
    EchoWaveform(levels, isRecording, speech, modifier)
}

@Composable private fun StripButton(icon: androidx.compose.ui.graphics.vector.ImageVector, label: String, onClick: () -> Unit, modifier: Modifier = Modifier) {
    Surface(onClick = onClick, shape = CircleShape, color = StripInk, contentColor = Color(0xFF264D3D), modifier = modifier.size(48.dp)) {
        Box(contentAlignment = Alignment.Center) { Icon(icon, label, Modifier.size(18.dp)) }
    }
}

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

internal fun Modifier.swipeCancelsClick(): Modifier = pointerInput(Unit) {
    awaitEachGesture {
        val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Final)
        val slop = viewConfiguration.touchSlop
        while (true) {
            val touch = awaitPointerEvent(PointerEventPass.Final).changes.firstOrNull { it.id == down.id } ?: break
            if (!touch.pressed || touch.isConsumed) break
            val moved = touch.position - down.position
            if (maxOf(abs(moved.x), abs(moved.y)) <= slop) continue
            if (abs(moved.x) > abs(moved.y) * 1.3f) touch.consume()
            break
        }
    }
}

package ai.impo.ui

import androidx.compose.ui.res.stringResource
import ai.impo.localePattern
import ai.impo.displayName
import ai.impo.title
import ai.impo.text
import ai.impo.span
import ai.impo.label
import ai.impo.appString
import ai.impo.R
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.*
import androidx.compose.runtime.*
import kotlinx.coroutines.launch
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.foundation.text.InlineTextContent
import androidx.compose.foundation.text.appendInlineContent
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.Placeholder
import androidx.compose.ui.text.PlaceholderVerticalAlign
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import ai.impo.client.*
import ai.impo.data.AppState
import ai.impo.data.AppViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle

/** Citation numbers are assigned once per document, in reading order, so the same utterance keeps its number everywhere. */
private class Citations(document: EchoNoteDocument, val speakers: List<String>) {
    private val numbers = LinkedHashMap<String, Int>()
    init {
        fun items(list: List<EchoNoteItem>) { list.forEach { item -> item.sourceIds.forEach { numbers.getOrPut(it) { numbers.size + 1 } }; items(item.children) } }
        document.overview.forEach { p -> p.sourceIds.forEach { numbers.getOrPut(it) { numbers.size + 1 } } }
        items(document.highlights); document.chapters.forEach { items(it.bullets) }
        document.sections.forEach { section -> items(section.bullets); section.table?.rows?.forEach { row -> row.forEach { cell -> cell.sourceIds.forEach { numbers.getOrPut(it) { numbers.size + 1 } } } } }
    }
    fun number(id: String) = numbers[id] ?: 0
}

@Composable internal fun RewindLoading(id: String, retry: () -> Unit) {
    var attempt by remember(id) { mutableIntStateOf(0) }
    var delayed by remember(id, attempt) { mutableStateOf(false) }
    LaunchedEffect(id, attempt) {
        kotlinx.coroutines.delay(4_000)
        delayed = true
    }
    BusyLine(true)
    if (delayed) Column(Modifier.fillMaxWidth().padding(18.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(appString(R.string.rewind_delayed), style = MaterialTheme.typography.bodyLarge, color = Ink)
        SecondaryCapsule(appString(R.string.common_try_again), { attempt++; retry() }, fill = false)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable fun EchoNoteScreen(vm: AppViewModel, state: AppState, id: String, go: (String) -> Unit, back: () -> Unit) {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val context = androidx.compose.ui.platform.LocalContext.current
    val scope = rememberCoroutineScope()
    var sharing by remember(id) { mutableStateOf(false) }
    var shareError by remember(id) { mutableStateOf<String?>(null) }
    LaunchedEffect(shareError) { if (shareError != null) { kotlinx.coroutines.delay(3_000); shareError = null } }
    var sourceId by remember(id, state.account?.contextScope) { mutableStateOf<String?>(null) }
    // Load once; `rewind` notices (contracts/sync.md) read it again while it is processed.
    LaunchedEffect(id, state.account?.contextScope) { vm.openEchoSession(id) }
    DisposableEffect(id) { vm.retainEchoSession(id); onDispose { vm.closeEchoSession(id) } }
    val session = state.selectedEchoSession?.takeIf { it.id == id }
    val note = state.selectedEchoNote?.takeIf { it.id == session?.noteId }
    var wasProcessing by remember(id, state.account?.contextScope) { mutableStateOf(false) }
    var completed by remember(id, state.account?.contextScope) { mutableStateOf<String?>(null) }
    LaunchedEffect(session?.isProcessing, note?.id) {
        if (session?.isProcessing == true) wasProcessing = true
        if (wasProcessing && note?.document != null) {
            wasProcessing = false
            completed = note.id
        }
    }
    ReviewAfter(completed, busy = sourceId != null || sharing || shareError != null || state.errors["echoNote"] != null)
    val document = note?.document ?: session?.live?.let { EchoNoteDocument(session.title ?: appString(R.string.common_rewind), emptyList(), chapters = it.chapters, sections = emptyList()) }
    val speakerNames = session?.speakerLabels?.items.orEmpty().mapIndexed { index, label -> label.name ?: label.displayName ?: appString(R.string.echo_notes_speaker_1_s, index + 1) }
    val citations = remember(document, speakerNames) { document?.let { Citations(it, speakerNames) } }
    val select: (String) -> Unit = { sourceId = it }
    val sources = note?.sources ?: session?.live?.transcription.orEmpty()
    Column(Modifier.fillMaxSize()) {
        PageHeader(appString(R.string.echo_notes_rewinds), back = back, actions = {
            note?.document?.let {
                // A public link to this Note, through the system share sheet (contracts/shares.md). There is no Copy
                // button: the Note's text is selectable.
                GlassCircleButton(ImpoIcons.Share, appString(R.string.common_share), {
                    if (!sharing) {
                        sharing = true
                        scope.launch {
                            try { val link = vm.shareRewind(note.id); shareLink(context, link.url, link.title) }
                            catch (error: kotlinx.coroutines.CancellationException) { throw error }
                            catch (_: Exception) { shareError = appString(R.string.echo_notes_couldnt_share_this_rewind) }
                            finally { sharing = false }
                        }
                    }
                }, Modifier.testTag("echo.note.share"), enabled = !sharing)
            }
        })
        ErrorNotice(shareError)
        if ("echoNote" in state.busy && (session == null || session.noteId != null && note == null)) {
            RewindLoading(id) { vm.openEchoSession(id) }
        }
        ErrorNotice(state.errors["echoNote"], { vm.openEchoSession(id) })
        LazyColumn(Modifier.frostedScrollEdges().weight(1f).widthIn(max = 680.dp).fillMaxWidth().align(Alignment.CenterHorizontally).testTag("echo.note-reader"),
            contentPadding = PaddingValues(start = RewindInset, end = RewindInset, top = 18.dp, bottom = 30.dp), verticalArrangement = Arrangement.spacedBy(RewindGap)) {
            if (session != null) {
                item { EchoPeople(vm, state, session) }
                if (rewindCompletionMessages(session).isNotEmpty()) item { EchoTranscriptionStatus(session) }
                item { NoteHeading(note?.title ?: session.title ?: appString(R.string.common_rewind), note?.startedAt ?: session.startedAt, note?.endedAt, session.author) }
                item {
                    StudyRow(appString(R.string.echo_notes_transcript), appString(R.string.echo_notes_read_the_full_conversation), ImpoIcons.FileText, Modifier.testTag("echo.open-transcript"), onClick = { go("echo-transcript/$id") })
                }
                if (note == null && rewindCompletionMessages(session).isEmpty()) item { StatusLine(rewindStatus(session), attention = session.status == "failed") }
                if (rewindOffersRetry(session)) item { RewindRetry(vm, state, session) }
                if (document != null && citations != null) {
                    item { EchoSpeakerQuestions(vm, state, session) }
                    // The Note's text is selectable (long press, then Copy), one block at a time.
                    if (document.overview.isNotEmpty()) item {
                        SelectionContainer { Column(verticalArrangement = Arrangement.spacedBy(12.dp)) { document.overview.forEach { paragraph -> CitedText(paragraph.text, null, paragraph.sourceIds, citations, NoteBody, select) } } }
                    }
                    if (document.highlights.isNotEmpty()) item {
                        SelectionContainer { Column(Modifier.fillMaxWidth().background(Sage, RoundedCornerShape(14.dp)).padding(16.dp).testTag("echo.note.highlights"), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                            document.highlights.forEach { Bullet(it, 0, citations, select) }
                        } }
                    }
                    itemsIndexed(document.chapters, key = { index, chapter -> "chapter:$index:${chapter.startedAt}" }) { index, chapter ->
                        val tone = chapterTone(index)
                        SelectionContainer { Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                                Text(chapter.heading, Modifier.weight(1f, fill = false).background(tone.copy(alpha = if (isDark()) .16f else .12f), RoundedCornerShape(8.dp))
                                    .padding(horizontal = 10.dp, vertical = 6.dp).semantics { heading() }, color = tone, fontSize = 16.sp, lineHeight = 21.sp)
                                Spacer(Modifier.width(12.dp))
                                Text(elapsedTime(session.startedAt, chapter.startedAt), color = Muted, fontSize = 10.sp, style = MaterialTheme.typography.labelMedium.copy(fontFeatureSettings = "tnum"))
                            }
                            Row(Modifier.padding(start = 12.dp).height(IntrinsicSize.Min)) {
                                Box(Modifier.width(2.dp).fillMaxHeight().background(tone))
                                Column(Modifier.padding(start = 16.dp, top = 2.dp, bottom = 2.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) { chapter.bullets.forEach { Bullet(it, 0, citations, select, ChapterBody) } }
                            }
                        } }
                    }
                    if (note == null && session.status == "recording") item {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            CircularProgressIndicator(Modifier.size(14.dp), strokeWidth = 2.dp)
                            Text(if (document.chapters.isEmpty()) appString(R.string.echo_notes_listening_the_first_notes_appear) else appString(R.string.echo_notes_still_listening_new_notes_are), color = Muted, style = MaterialTheme.typography.labelMedium)
                        }
                    }
                    itemsIndexed(document.sections, key = { index, section -> "section:$index:${section.heading}" }) { index, section ->
                        SelectionContainer { Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                            Text(section.heading, style = MaterialTheme.typography.headlineMedium, modifier = Modifier.semantics { heading() })
                            section.bullets.forEach { Bullet(it, 0, citations, select) }
                            section.table?.let { NoteTable(it, citations, select, Modifier.testTag("echo.note.table.$index")) }
                        } }
                    }
                    note?.let { item { Text(appString(R.string.echo_notes_from_your_rewinds_updated_1, shortDate(it.updatedAt)), color = Muted, style = MaterialTheme.typography.labelMedium) } }
                }
                if (note != null) {
                    item { ErrorNotice(state.errors["echoQuestions"], { vm.refreshEchoQuestions(id) }) }
                    if (state.echoQuestions.isNotEmpty()) item { Eyebrow(appString(R.string.common_tasks)) }
                    items(state.echoQuestions, key = { it.taskId }) { question ->
                        StudyRow(question.title, icon = ImpoIcons.MessageCircle, onClick = { go("task/${question.taskId}") })
                    }
                }
            }
        }
        if (note != null) EchoQuestionComposer(vm, state, id, go)
    }
    val source = sources.firstOrNull { it.id == sourceId }
    if (source != null && citations != null) {
        ModalBottomSheet(onDismissRequest = { sourceId = null }, containerColor = Paper, contentColor = Ink, modifier = Modifier.testTag("echo.note-source")) {
            Column(Modifier.fillMaxWidth().padding(start = RewindInset, end = RewindInset, bottom = 30.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                    CitationBadge(citations.number(source.id), 26.dp)
                    SpeakerBadge(speakerName(source, session))
                    Text("${if (source.timePrecision == "utterance") stringResource(R.string.echo_note_source_time_around) else appString(R.string.common_rewind)} · ${session?.let { elapsedTime(it.startedAt, source.startedAt) } ?: noteTime(source.startedAt)}", color = Muted, style = MaterialTheme.typography.labelMedium)
                }
                SelectionContainer { Text(source.text, style = NoteBody, color = Ink) }
                PrimaryCapsule(appString(R.string.echo_notes_open_original_rewind), { sourceId = null; go("echo/${source.recordingId}") })
            }
        }
    }
}

@Composable private fun isDark() = MaterialTheme.colorScheme.background.luminance() < 0.5f
/** A chapter's tone is its index modulo five ([impoTone]). */
@Composable private fun chapterTone(index: Int): Color = impoTone(index)

/** A comparison table: a header row, then one row per item. Wider tables scroll sideways; an empty cell is a dash. */
@Composable private fun NoteTable(table: EchoNoteTable, citations: Citations, select: (String) -> Unit, modifier: Modifier = Modifier) {
    val widths = table.columns.indices.map { if (it == 0) 150.dp else 132.dp }
    Column(modifier, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        table.caption?.let { Text(it, style = MaterialTheme.typography.titleSmall) }
        Column(Modifier.border(1.dp, MaterialTheme.colorScheme.outline, MaterialTheme.shapes.small).clip(MaterialTheme.shapes.small).horizontalScroll(rememberScrollState())) {
            Row(Modifier.background(MaterialTheme.colorScheme.surfaceContainerHigh)) {
                table.columns.forEachIndexed { index, column ->
                    Text(column, Modifier.width(widths[index]).padding(horizontal = 12.dp, vertical = 8.dp), color = Muted, style = MaterialTheme.typography.labelMedium, maxLines = 2)
                }
            }
            table.rows.forEach { row ->
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                Row(Modifier.height(IntrinsicSize.Min)) {
                    row.forEachIndexed { index, cell ->
                        Box(Modifier.width(widths.getOrElse(index) { 132.dp }).padding(horizontal = 12.dp, vertical = 8.dp)) {
                            if (cell.text.isEmpty()) Text("–", color = Muted, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.semantics { contentDescription = appString(R.string.echo_notes_not_said) })
                            else CitedText(cell.text, null, cell.sourceIds, citations, if (index == 0) MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium) else MaterialTheme.typography.bodyMedium, select)
                        }
                    }
                }
            }
        }
    }
}

/** A bullet with its bold lead, its text, inline citation markers, and one level of sub-bullets. */
@Composable private fun Bullet(item: EchoNoteItem, depth: Int, citations: Citations, select: (String) -> Unit, style: androidx.compose.ui.text.TextStyle = NoteBody) {
    Row(Modifier.padding(start = (depth * 22).dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(if (depth == 0) "•" else "◦", color = if (depth == 0) Ink else Muted, style = style)
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            CitedText(item.text, item.lead, item.sourceIds, citations, style, select)
            val widget = remember(item.widget) { GeneratedUI.from(item.widget) }
            if (widget != null) GeneratedWidget(widget, enabled = false, send = {})
            item.children.forEach { Bullet(it, depth + 1, citations, select, style) }
        }
    }
}

/** A citation number inside a drawn ring; font glyphs such as ⑱ vary in size and stop at ⑳. */
@Composable internal fun CitationBadge(number: Int, size: androidx.compose.ui.unit.Dp = 16.dp, modifier: Modifier = Modifier) {
    Box(modifier.heightIn(min = size).widthIn(min = size).border(1.dp, Forest, RoundedCornerShape(50)).padding(horizontal = size / 5), contentAlignment = Alignment.Center) {
        Text("$number", fontSize = (size.value * .62f).sp, lineHeight = (size.value * .62f).sp, fontWeight = FontWeight.SemiBold, color = Forest, maxLines = 1,
            style = androidx.compose.ui.text.TextStyle(fontFeatureSettings = "tnum"))
    }
}
private const val MARKERS_SHOWN = 4

/** Text followed by small inline citation markers; each marker is its own tappable node that opens that source. */
@Composable private fun CitedText(text: String, lead: String?, sourceIds: List<String>, citations: Citations, style: androidx.compose.ui.text.TextStyle, select: (String) -> Unit) {
    val shown = sourceIds.take(MARKERS_SHOWN)
    val hidden = sourceIds.drop(MARKERS_SHOWN)
    val numbers = shown.map { citations.number(it) }
    val labels = numbers.map { "$it" } + (if (hidden.isNotEmpty()) listOf("+${hidden.size}") else emptyList())
    val targets = shown + (if (hidden.isNotEmpty()) listOf(hidden.first()) else emptyList())
    val speakerBackground = Sage
    val annotated = buildAnnotatedString {
        if (!lead.isNullOrBlank()) { withStyle(SpanStyle(fontWeight = FontWeight.SemiBold)) { append(lead); append(if (lead.any { it.code > 0x2E7F }) "：" else ": ") } }
        val names = citations.speakers.filter { it.isNotBlank() }.sortedByDescending(String::length)
        val pattern = names.takeIf { it.isNotEmpty() }?.joinToString("|") { Regex.escape(it) }?.let { Regex("(?<![\\p{L}\\p{N}_])(?:$it)(?![\\p{L}\\p{N}_])") }
        var offset = 0
        pattern?.findAll(text)?.forEach { match ->
            append(text.substring(offset, match.range.first))
            withStyle(SpanStyle(background = speakerBackground, fontWeight = FontWeight.Normal)) { append(match.value) }
            offset = match.range.last + 1
        }
        append(text.substring(offset))
        labels.indices.forEach { index -> append(" "); appendInlineContent("marker$index", "[${labels[index]}]") }
    }
    val inline = labels.indices.associate { index ->
        val label = labels[index]
        "marker$index" to InlineTextContent(Placeholder((10 + 7 * label.length).sp, 18.sp, PlaceholderVerticalAlign.TextCenter)) {
            val description = appString(R.string.echo_notes_source_1_s, citations.number(targets[index]))
            Box(Modifier.fillMaxSize().clip(RoundedCornerShape(8.dp)).clickable { select(targets[index]) }.semantics { contentDescription = description }, contentAlignment = Alignment.Center) {
                if (index < numbers.size) CitationBadge(numbers[index])
                else Text(label, fontSize = 12.sp, lineHeight = 16.sp, fontWeight = FontWeight.SemiBold, color = Forest, maxLines = 1)
            }
        }
    }
    Text(annotated, inlineContent = inline, style = style, color = Ink)
}

/** Note reading type: 16sp body and 15sp chapter bullets, both at the study's 1.65 line height. */
private val NoteBody = androidx.compose.ui.text.TextStyle(fontSize = 16.sp, lineHeight = 26.sp)
private val ChapterBody = androidx.compose.ui.text.TextStyle(fontSize = 15.sp, lineHeight = 25.sp)

/** Date eyebrow, title and the time span: the order of the study's Rewind notes. The span also names who recorded someone else's Family Rewind. */
@Composable private fun NoteHeading(title: String, startedAt: String, endedAt: String?, author: MessageAuthor?) {
    val zone = java.time.ZoneId.systemDefault()
    val start = runCatching { java.time.Instant.parse(startedAt).atZone(zone) }.getOrNull()
    val span = rewindHeaderLine(rewindSpan(startedAt, endedAt) ?: noteTime(startedAt), author)
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        if (start != null) Eyebrow(start.format(localePattern("EEEEMMMMd")))
        SelectionContainer { Text(title, style = MaterialTheme.typography.headlineLarge, color = Ink, modifier = Modifier.semantics { heading() }) }
        Text(span, style = MaterialTheme.typography.bodyLarge.copy(lineHeight = 24.sp), color = Muted)
    }
}

private fun noteTime(value: String): String = runCatching {
    java.time.Instant.parse(value).atZone(java.time.ZoneId.systemDefault()).format(localePattern("MMMdjms"))
}.getOrDefault(value)

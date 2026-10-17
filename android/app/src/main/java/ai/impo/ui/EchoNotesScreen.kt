package ai.impo.ui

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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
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

@OptIn(ExperimentalMaterial3Api::class)
@Composable fun EchoNoteScreen(vm: AppViewModel, state: AppState, id: String, go: (String) -> Unit, back: () -> Unit) {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val context = androidx.compose.ui.platform.LocalContext.current
    var sourceId by remember(id, state.account?.requestScope) { mutableStateOf<String?>(null) }
    LaunchedEffect(id, state.account?.requestScope, lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            vm.openEchoSession(id)
            while (true) { kotlinx.coroutines.delay(30_000); if (vm.state.value.selectedEchoSession?.isProcessing != false) vm.openEchoSession(id) }
        }
    }
    DisposableEffect(id) { onDispose { vm.closeEchoSession(id) } }
    val session = state.selectedEchoSession?.takeIf { it.id == id }
    val note = state.selectedEchoNote?.takeIf { it.id == session?.noteId }
    val document = note?.document ?: session?.live?.let { EchoNoteDocument(session.title ?: "Rewind", emptyList(), chapters = it.chapters, sections = emptyList()) }
    val speakerNames = session?.speakerLabels?.items.orEmpty().mapIndexed { index, label -> label.name ?: label.displayName ?: "Speaker ${index + 1}" }
    val citations = remember(document, speakerNames) { document?.let { Citations(it, speakerNames) } }
    val select: (String) -> Unit = { sourceId = it }
    val sources = note?.sources ?: session?.live?.transcription.orEmpty()
    Column(Modifier.fillMaxSize()) {
        PageHeader("Rewinds", back = back, actions = {
            IconButton(onClick = { vm.openEchoSession(id) }) { Icon(ImpoIcons.RefreshCw, "Refresh note") }
            note?.document?.let { doc -> IconButton(onClick = {
                context.startActivity(android.content.Intent.createChooser(android.content.Intent(android.content.Intent.ACTION_SEND).apply {
                    type = "text/plain"; putExtra(android.content.Intent.EXTRA_TEXT, doc.plainText)
                }, "Share note"))
            }) { Icon(ImpoIcons.Share, "Share note") } }
        })
        BusyLine(session == null && "echoNote" in state.busy)
        ErrorNotice(state.errors["echoNote"], { vm.openEchoSession(id) })
        LazyColumn(Modifier.weight(1f).widthIn(max = 680.dp).fillMaxWidth().align(Alignment.CenterHorizontally).testTag("echo.note-reader"), contentPadding = PaddingValues(24.dp), verticalArrangement = Arrangement.spacedBy(24.dp)) {
            if (session != null) {
                item { EchoPeople(vm, state, session) }
                item { SelectionContainer { Text(note?.title ?: session.title ?: "Rewind", style = MaterialTheme.typography.headlineMedium) } }
                item { Text(if (note != null) "${noteTime(note.startedAt)} – ${noteTime(note.endedAt)}" else noteTime(session.startedAt), color = Muted, style = MaterialTheme.typography.labelMedium) }
                if (note == null) item { Text(rewindStatus(session), color = Muted, style = MaterialTheme.typography.bodyMedium) }
                if (document != null && citations != null) {
                    if (document.overview.isNotEmpty()) item {
                        Column(verticalArrangement = Arrangement.spacedBy(14.dp)) { document.overview.forEach { paragraph -> CitedText(paragraph.text, null, paragraph.sourceIds, citations, MaterialTheme.typography.bodyLarge, select) } }
                    }
                    if (document.highlights.isNotEmpty()) item {
                        Surface(color = Sage, shape = MaterialTheme.shapes.medium) {
                            Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) { document.highlights.forEach { Bullet(it, 0, citations, select) } }
                        }
                    }
                    itemsIndexed(document.chapters) { index, chapter ->
                        val tone = chapterTone(index)
                        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                            Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                                Surface(color = tone.copy(alpha = if (isDark()) .16f else .12f), shape = MaterialTheme.shapes.small, modifier = Modifier.weight(1f, fill = false)) {
                                    Text(chapter.heading, Modifier.padding(horizontal = 12.dp, vertical = 4.dp), color = tone, style = MaterialTheme.typography.titleMedium)
                                }
                                Text(elapsedTime(session.startedAt, chapter.startedAt), color = Muted, style = MaterialTheme.typography.labelMedium)
                            }
                            Row(Modifier.padding(start = 10.dp).height(IntrinsicSize.Min)) {
                                Box(Modifier.width(2.dp).fillMaxHeight().background(tone, RoundedCornerShape(1.dp)))
                                Column(Modifier.padding(start = 14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) { chapter.bullets.forEach { Bullet(it, 0, citations, select) } }
                            }
                        }
                    }
                    if (note == null && session.status == "recording") item {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            CircularProgressIndicator(Modifier.size(14.dp), strokeWidth = 2.dp)
                            Text(if (document.chapters.isEmpty()) "Listening. The first notes appear after a couple of minutes of conversation." else "Still listening. New notes are added as the conversation goes on.", color = Muted, style = MaterialTheme.typography.labelMedium)
                        }
                    }
                    itemsIndexed(document.sections) { index, section ->
                        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                            Text(section.heading, style = MaterialTheme.typography.titleLarge)
                            section.bullets.forEach { Bullet(it, 0, citations, select) }
                            section.table?.let { NoteTable(it, citations, select, Modifier.testTag("echo.note.table.$index")) }
                        }
                    }
                    note?.let { item { Text("From your Rewinds · Updated ${shortDate(it.updatedAt)}", color = Muted, style = MaterialTheme.typography.labelMedium) } }
                }
                item {
                    HorizontalDivider(color = Border)
                    Row(Modifier.fillMaxWidth().clickable { go("echo-transcript/$id") }.padding(vertical = 20.dp).testTag("echo.open-transcript"), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        Icon(ImpoIcons.FileText, null)
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text("Transcript", style = MaterialTheme.typography.titleMedium)
                            Text("Read the full conversation", color = Muted, style = MaterialTheme.typography.bodySmall)
                        }
                        Icon(ImpoIcons.ChevronRight, null, Modifier.size(18.dp))
                    }
                    EchoTranscriptionStatus(vm, state, session)
                }
                if (note != null) {
                    item { ErrorNotice(state.errors["echoQuestions"], { vm.refreshEchoQuestions(id) }) }
                    if (state.echoQuestions.isNotEmpty()) item { Text("Conversations", color = Muted, style = MaterialTheme.typography.labelMedium) }
                    items(state.echoQuestions, key = { it.taskId }) { question ->
                        Row(Modifier.fillMaxWidth().clickable { go("task/${question.taskId}") }.padding(vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                            Icon(ImpoIcons.MessageCircle, null, Modifier.size(18.dp)); Text(question.title, Modifier.weight(1f).padding(horizontal = 12.dp), style = MaterialTheme.typography.bodyMedium)
                            Icon(ImpoIcons.ChevronRight, null, Modifier.size(16.dp))
                        }
                    }
                }
            }
        }
        if (note != null) EchoQuestionComposer(vm, state, id, go)
    }
    val source = sources.firstOrNull { it.id == sourceId }
    if (source != null && citations != null) {
        ModalBottomSheet(onDismissRequest = { sourceId = null }, modifier = Modifier.testTag("echo.note-source")) {
            Column(Modifier.fillMaxWidth().padding(start = 24.dp, end = 24.dp, bottom = 32.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Marker(citations.number(source.id)); Text(speakerName(source, session), style = MaterialTheme.typography.titleSmall)
                }
                Text("${if (source.timePrecision == "utterance") "Around" else "Rewind"} · ${session?.let { elapsedTime(it.startedAt, source.startedAt) } ?: noteTime(source.startedAt)}", color = Muted, style = MaterialTheme.typography.labelMedium)
                SelectionContainer { Text(source.text, style = MaterialTheme.typography.bodyLarge) }
                TextButton(onClick = { sourceId = null; go("echo/${source.recordingId}") }) { Text("Open original Rewind") }
            }
        }
    }
}

/** Five chapter tones shared with iOS and Web; a chapter's tone is its index modulo five. */
private val lightTones = listOf(Color(0xFF1E7A4C), Color(0xFFB23A8A), Color(0xFFB9601A), Color(0xFF1F63B8), Color(0xFF6A47B8))
private val darkTones = listOf(Color(0xFF7CD3A4), Color(0xFFF08AD0), Color(0xFFF2A867), Color(0xFF7FB4F5), Color(0xFFB59CF0))
@Composable private fun isDark() = MaterialTheme.colorScheme.background.luminance() < 0.5f
@Composable private fun chapterTone(index: Int): Color = (if (isDark()) darkTones else lightTones)[index % lightTones.size]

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
                            if (cell.text.isEmpty()) Text("–", color = Muted, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.semantics { contentDescription = "Not said" })
                            else CitedText(cell.text, null, cell.sourceIds, citations, if (index == 0) MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium) else MaterialTheme.typography.bodyMedium, select)
                        }
                    }
                }
            }
        }
    }
}

@Composable private fun Marker(number: Int) {
    Surface(color = MaterialTheme.colorScheme.surfaceContainerHigh, shape = MaterialTheme.shapes.extraLarge) {
        Text("$number", Modifier.padding(horizontal = 7.dp, vertical = 1.dp), style = MaterialTheme.typography.labelSmall)
    }
}

/** A bullet with its bold lead, its text, inline citation markers, and one level of sub-bullets. */
@Composable private fun Bullet(item: EchoNoteItem, depth: Int, citations: Citations, select: (String) -> Unit) {
    Row(Modifier.padding(start = (depth * 18).dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Text(if (depth == 0) "•" else "◦", color = Muted, style = MaterialTheme.typography.bodyLarge)
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            CitedText(item.text, item.lead, item.sourceIds, citations, MaterialTheme.typography.bodyLarge, select)
            item.children.forEach { Bullet(it, depth + 1, citations, select) }
        }
    }
}

private fun citationGlyph(number: Int) = if (number in 1..20) (0x2460 + number - 1).toChar().toString() else "($number)"
private const val MARKERS_SHOWN = 4

/** Text followed by small inline citation markers; each marker is its own tappable node that opens that source. */
@Composable private fun CitedText(text: String, lead: String?, sourceIds: List<String>, citations: Citations, style: androidx.compose.ui.text.TextStyle, select: (String) -> Unit) {
    val shown = sourceIds.take(MARKERS_SHOWN)
    val hidden = sourceIds.drop(MARKERS_SHOWN)
    val labels = shown.map { citationGlyph(citations.number(it)) } + (if (hidden.isNotEmpty()) listOf("+${hidden.size}") else emptyList())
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
        "marker$index" to InlineTextContent(Placeholder((10 + 7 * label.length).sp, 16.sp, PlaceholderVerticalAlign.TextCenter)) {
            val description = "Source ${citations.number(targets[index])}"
            Surface(color = MaterialTheme.colorScheme.surfaceContainerHigh, shape = MaterialTheme.shapes.extraLarge,
                modifier = Modifier.clickable { select(targets[index]) }.semantics { contentDescription = description }) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { Text(label, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary, maxLines = 1) }
            }
        }
    }
    Text(annotated, inlineContent = inline, style = style)
}

private fun noteTime(value: String): String = runCatching {
    java.time.Instant.parse(value).atZone(java.time.ZoneId.systemDefault()).format(java.time.format.DateTimeFormatter.ofPattern("MMM d · HH:mm:ss"))
}.getOrDefault(value)

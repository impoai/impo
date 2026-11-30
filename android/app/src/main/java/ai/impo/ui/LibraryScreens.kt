package ai.impo.ui

import android.content.Intent
import androidx.compose.foundation.clickable
import androidx.compose.foundation.background
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.selection.DisableSelection
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.Lifecycle
import kotlinx.coroutines.delay
import ai.impo.client.*
import ai.impo.data.AppState
import ai.impo.data.AppViewModel
import ai.impo.nativebridge.NativeBridge
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import java.time.LocalDate

@OptIn(ExperimentalMaterial3Api::class)
@Composable fun BriefScreen(vm: AppViewModel, state: AppState, go: (String) -> Unit) {
    var date by rememberSaveable { mutableStateOf(state.briefDate.orEmpty()) }
    var filter by remember { mutableStateOf(false) }
    var deleting by remember { mutableStateOf<Brief?>(null) }
    val loading = "briefs" in state.busy
    // contracts/read-state.md: the position this visit began with marks its new posts until the next visit.
    val visitPosition = rememberPageVisitSnapshot(state.readState.today.takeIf { state.readStateLoaded })
    val resumed by LocalLifecycleOwner.current.lifecycle.currentStateFlow.collectAsState()
    val newest = newestReadableBrief(state.briefs)
    VisibleLaunchedEffect(newest?.id, resumed.isAtLeast(Lifecycle.State.RESUMED), visitPosition != null) {
        if (newest == null || visitPosition == null || !resumed.isAtLeast(Lifecycle.State.RESUMED)) return@VisibleLaunchedEffect
        delay(1000); vm.markTodayRead(newest)
    }
    Column(Modifier.fillMaxSize()) {
        PageHeader(FeatureNames.moments, space = state.spaceName, actions = {
            GlassCircleButton(ImpoIcons.Calendar, "Filter Moments by date", { filter = !filter })
            GlassCircleButton(ImpoIcons.SlidersHorizontal, "Moments preferences", { go("brief-settings") }, Modifier.testTag("brief.settings"))
        })
        ErrorNotice(state.errors["briefAction"])
        val author = momentAuthor(state.profile.assistantName, state.profile.avatar)
        val download = remember(vm) { vm::downloadFile }
        androidx.compose.material3.pulltorefresh.PullToRefreshBox(isRefreshing = loading && state.briefs.isNotEmpty(),
            onRefresh = { vm.refreshBriefs() }, modifier = Modifier.weight(1f)) {
        ImageViewerHost(state.account?.contextScope) {
        LazyColumn(Modifier.frostedScrollEdges().fillMaxSize().testTag("brief.list"), contentPadding = PaddingValues(start = 22.dp, end = 22.dp, top = 12.dp, bottom = 32.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
            if (filter) item {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(date, { date = it.take(10) }, label = { Text("Date · YYYY-MM-DD") }, singleLine = true, modifier = Modifier.weight(1f), shape = RoundedCornerShape(12.dp))
                    TextButton(onClick = { vm.refreshBriefs(date = date.ifBlank { null }) }, enabled = date.isBlank() || runCatching { LocalDate.parse(date) }.isSuccess, modifier = Modifier.heightIn(min = 48.dp)) { Text("Apply") }
                }
            }
            val failure = state.errors["briefs"]
            if (failure != null) item { LoadFailureCard(failure) { vm.refreshBriefs() } }
            if (state.briefs.isEmpty() && failure == null) item { TodayEmpty(loading, state.briefSettings?.enabled == false) }
            state.briefs.forEachIndexed { index, brief ->
                // One row per card, so a long brief composes only the cards on screen; posts sit 24dp apart, as on iOS.
                item(key = brief.id, contentType = "brief") { BriefHeader(brief, visitPosition?.let { briefIsNew(brief, it) } == true, author, first = index == 0, share = { vm.sharePost(brief.id) }) { deleting = brief } }
                brief.visibleContent?.cards?.forEachIndexed { cardIndex, card ->
                    item(key = "${brief.id}:$cardIndex", contentType = "briefCard") { BriefCardView(brief, card, go, "briefAction" in state.busy, download,
                        { item -> item.id?.let { vm.briefAction(brief.id, it, go) } },
                        { item, action -> item.id?.let { vm.briefFeedback(brief.id, it, action) } },
                        { item, completed -> vm.completeBriefItem(brief.id, item, completed) },
                        { item -> item.id?.let { vm.discussBriefCard(brief.id, it, go) } },
                        { item -> item.id?.let { vm.starBriefCard(brief.id, it, !item.starred) } }) }
                }
                brief.inputCutoff?.let { cutoff -> item(key = "${brief.id}:cutoff", contentType = "briefCutoff") {
                    Text("Based on information available ${briefTimestamp(cutoff, brief.timeZone)} · ${brief.timeZone}", color = Muted, style = MaterialTheme.typography.labelMedium, modifier = Modifier.padding(horizontal = 4.dp))
                } }
            }
            if (state.briefCursor != null) item { TextButton(onClick = { vm.refreshBriefs(more = true) }, enabled = !loading, modifier = Modifier.heightIn(min = 48.dp)) { Text("Earlier posts") } }
        }
        }
        }
    }
    deleting?.let { brief -> ConfirmRemoval("Delete this post?", "This removes the post from Moments. Your original conversations and transcripts stay saved.", { deleting = null }) { vm.deleteBrief(brief.id); deleting = null } }
}

/** The label row's icon names who posted it (contracts/brief.md, Origin). */
internal fun originIcon(origin: String) = when (origin) {
    "rewind" -> ImpoIcons.History; "trigger" -> ImpoIcons.Clock3; "profile" -> ImpoIcons.CircleUser; "connection" -> ImpoIcons.Plug; else -> ImpoIcons.Sparkles
}

internal data class MomentAuthor(val name: String, val avatar: Int)
internal fun momentAuthor(assistantName: String, avatar: Int) = MomentAuthor(assistantName.trim().ifEmpty { "Impo" }, avatar)

internal fun momentImageLabels(card: BriefCard): List<ImageLabel> =
    card.media.map { ImageLabel(card.title, it.alt.trim().ifEmpty { card.title }) }

internal fun momentSource(brief: Brief): String? = when (brief.origin) {
    "impo" -> null
    "profile" -> "Memory"
    else -> brief.label.trim().takeIf { it.isNotEmpty() }
}

internal fun momentTimeLabel(brief: Brief, now: java.time.Instant = java.time.Instant.now(), locale: java.util.Locale = java.util.Locale.getDefault()): String {
    val zone = runCatching { java.time.ZoneId.of(brief.timeZone) }.getOrDefault(java.time.ZoneId.systemDefault())
    val at = briefPublishedAt(brief)?.atZone(zone) ?: return briefDateLabel(brief, now)
    val today = now.atZone(zone).toLocalDate()
    return when (at.toLocalDate()) {
        today -> at.format(java.time.format.DateTimeFormatter.ofLocalizedTime(java.time.format.FormatStyle.SHORT).withLocale(locale))
        today.minusDays(1) -> "Yesterday"
        else -> at.format(java.time.format.DateTimeFormatter.ofPattern(if (at.year == today.year) "MMM d" else "MMM d, yyyy", locale))
    }
}

@Composable private fun BriefHeader(brief: Brief, new: Boolean, author: MomentAuthor, first: Boolean, share: suspend () -> ai.impo.client.ShareLink, remove: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val visible by rememberUpdatedState(LocalTabVisible.current)
    var exporting by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var menu by remember { mutableStateOf(false) }
    fun export(pdf: Boolean) {
        menu = false; exporting = true
        scope.launch {
            try {
                val uri = exportBrief(context, brief, pdf)
                val intent = Intent(Intent.ACTION_SEND).setType(if (pdf) "application/pdf" else "image/png").putExtra(Intent.EXTRA_STREAM, uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                if (visible) context.startActivity(Intent.createChooser(intent, "Share post"))
            } catch (e: kotlinx.coroutines.CancellationException) { throw e }
            catch (e: Exception) { error = e.message ?: "Couldn't create the full-page capture. Please try again." }
            finally { exporting = false }
        }
    }
    /** A public link to this post, through the system share sheet (contracts/shares.md). */
    fun shareLinkToPost() {
        menu = false; exporting = true; error = null
        scope.launch {
            try { val link = share(); if (visible) shareLink(context, link.url, link.title) }
            catch (e: kotlinx.coroutines.CancellationException) { throw e }
            catch (_: Exception) { error = "Couldn't share this post" }
            finally { exporting = false }
        }
    }
    VisibleLaunchedEffect(error) { if (error == "Couldn't share this post") { kotlinx.coroutines.delay(3_000); error = null } }
    val content = brief.visibleContent
    Column(Modifier.fillMaxWidth().padding(top = if (first) 0.dp else 8.dp).testTag("brief.${brief.id}"), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        if (!first) HorizontalDivider(Modifier.padding(bottom = 4.dp), thickness = 0.5.dp, color = Border)
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            AssistantAvatar(author.avatar, 40, description = null)
            Column(Modifier.weight(1f).semantics(mergeDescendants = true) {}, verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(author.name, Modifier.weight(1f, fill = false).testTag("brief.author.${brief.id}"), color = Ink, maxLines = 1, overflow = TextOverflow.Ellipsis,
                        style = MaterialTheme.typography.titleMedium.copy(fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold))
                    if (new) NewPostMark(Modifier.testTag("brief.new.${brief.id}"))
                }
                MomentTime(brief)
            }
            Box {
                IconButton(onClick = { menu = true }, enabled = !exporting, modifier = Modifier.size(44.dp)) { Icon(ImpoIcons.Ellipsis, "Post options", Modifier.size(20.dp), tint = QuietIcon) }
                DropdownMenu(menu && LocalTabVisible.current, { menu = false }) {
                    DropdownMenuItem(text = { Text("Share") }, onClick = { shareLinkToPost() }, enabled = content != null, leadingIcon = { Icon(ImpoIcons.Link, null, Modifier.size(18.dp)) },
                        modifier = Modifier.testTag("brief.share.${brief.id}"))
                    DropdownMenuItem(text = { Text("Share as PDF") }, onClick = { export(true) }, enabled = content != null, leadingIcon = { Icon(ImpoIcons.Printer, null, Modifier.size(18.dp)) })
                    DropdownMenuItem(text = { Text("Share as image") }, onClick = { export(false) }, enabled = content != null, leadingIcon = { Icon(ImpoIcons.Share, null, Modifier.size(18.dp)) })
                    DropdownMenuItem(text = { Text("Delete post", color = LocalImpoColors.current.destructive) }, onClick = { menu = false; remove() },
                        leadingIcon = { Icon(ImpoIcons.Trash2, null, Modifier.size(18.dp), tint = LocalImpoColors.current.destructive) })
                }
            }
        }
        BusyLine(exporting)
        ErrorNotice(error)
        if (content == null) Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            if (brief.status in setOf("pending", "generating")) ImpoLoadingIndicator(Modifier.padding(top = 2.dp).size(20.dp))
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(when (brief.status) { "failed" -> "This post couldn't be finished"; "withdrawn" -> "This post is no longer available"; else -> "Your post is taking shape" },
                    color = Ink, style = MaterialTheme.typography.bodyLarge.copy(fontWeight = androidx.compose.ui.text.font.FontWeight.Bold))
                Text(when (brief.status) { "failed" -> "Your earlier posts are still here. Impo will keep posting as usual."; "withdrawn" -> "A source was removed or changed."; else -> "You can close the app. It will appear here when it's ready." }, color = Muted, style = MaterialTheme.typography.bodyLarge.copy(lineHeight = 24.sp))
            }
        }
    }
}

/** iOS Today empty state: quiet sunrise, the h1 line and the muted explanation; no action. */
@Composable private fun TodayEmpty(loading: Boolean, off: Boolean) {
    Column(Modifier.fillMaxWidth().padding(start = 8.dp, end = 8.dp, top = 60.dp, bottom = 35.dp).testTag("today.empty"), verticalArrangement = Arrangement.spacedBy(20.dp)) {
        Icon(ImpoIcons.Sunrise, null, Modifier.padding(bottom = 8.dp).size(36.dp), tint = QuietIcon)
        Text(if (loading) "Gathering Moments…" else "Start your day with a clear next step.", style = MaterialTheme.typography.headlineLarge, color = Ink)
        Text("Impo checks your calendar, mail, task apps, Rewinds and chats about every four hours during the day, and adds something here only when it is worth your attention.",
            color = Muted, style = MaterialTheme.typography.bodyLarge.copy(lineHeight = 24.sp))
        if (off) Text("Suggestions in Moments are off. Turn them on in Moments preferences.", color = Forest, style = MaterialTheme.typography.labelMedium.copy(fontWeight = androidx.compose.ui.text.font.FontWeight.Medium))
    }
}

@Composable private fun BriefCardView(brief: Brief, card: BriefCard, go: (String) -> Unit, busy: Boolean, download: suspend (DeliveredFile) -> java.io.File,
    act: (BriefCard) -> Unit, feedback: (BriefCard, String) -> Unit, complete: (BriefCard, Boolean) -> Unit,
    discuss: (BriefCard) -> Unit, star: (BriefCard) -> Unit) {
    val context = LocalContext.current
    Column(Modifier.fillMaxWidth().testTag("brief.card.${card.id ?: brief.id}"), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        if (card.eyebrow.isNotBlank()) Text(card.eyebrow, color = Muted, style = MaterialTheme.typography.labelMedium, maxLines = 2, overflow = TextOverflow.Ellipsis,
            modifier = Modifier.testTag("brief.eyebrow.${card.id}"))
        if (card.media.isNotEmpty()) WithImageViewer { viewer ->
            val files = remember(card.media) { card.media.map { it.file } }
            val labels = remember(card.media, card.title) { momentImageLabels(card) }
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                card.media.forEachIndexed { index, media ->
                    key(media.fileId) {
                        FeedPicture(files[index], labels[index].description, media.aspectRatio, download,
                            Modifier.padding(vertical = 2.dp).testTag("brief.media.${media.fileId}")) { viewer(files, index, labels, download) }
                    }
                }
            }
        }
        SelectionContainer(Modifier.testTag("brief.title.${card.id ?: brief.id}")) {
            Text(card.title, color = Ink, style = MaterialTheme.typography.bodyLarge.copy(fontWeight = androidx.compose.ui.text.font.FontWeight.Bold,
                textDecoration = if (card.intent != null && card.completed) androidx.compose.ui.text.style.TextDecoration.LineThrough else null),
                modifier = Modifier.semantics { heading() })
        }
        RichResponse(card.body, showActions = false, selectable = true)
        if (card.bullets.isNotEmpty()) SelectionContainer(Modifier.testTag("brief.bullets.${card.id ?: brief.id}")) {
            Column(Modifier.fillMaxWidth().background(Sage, RoundedCornerShape(14.dp)).padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                card.bullets.forEach { bullet -> Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    DisableSelection { Text("•", style = MaterialTheme.typography.bodyMedium, color = Ink) }
                    Text(bullet, style = MaterialTheme.typography.bodyMedium, color = Ink)
                } }
            }
        }
        brief.sources.filter { it.id in card.sourceIds }.forEach { source ->
            Row(Modifier.heightIn(min = 32.dp).clickable { go("source/${brief.id}/${source.recordId}") }.testTag("brief.source.${source.recordId}"),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Icon(ImpoIcons.Quote, null, Modifier.size(15.dp), tint = Forest); Text(source.title, style = MaterialTheme.typography.labelMedium, color = Forest)
            }
        }
        card.links.forEach { link -> if (link.url.startsWith("https://")) Row(Modifier.heightIn(min = 32.dp).clickable { openWeb(context, link.url) },
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Icon(ImpoIcons.ArrowUpRight, null, Modifier.size(15.dp), tint = Forest); Text(link.title, style = MaterialTheme.typography.labelMedium, color = Forest)
        } }
        if (card.id != null) Row(Modifier.fillMaxWidth().offset(x = (-12).dp).testTag("brief.footer.${card.id}"), verticalAlignment = Alignment.CenterVertically) {
            Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = { discuss(card) }, enabled = !busy, modifier = Modifier.size(44.dp).testTag("brief.discuss.${card.id}")) {
                    Icon(ImpoIcons.MessageCircle, "Discuss", Modifier.size(18.dp), tint = QuietIcon)
                }
                IconButton(onClick = { star(card) }, modifier = Modifier.size(44.dp).testTag("brief.star.${card.id}")) {
                    Icon(if (card.starred) ImpoIcons.StarFill else ImpoIcons.Star, if (card.starred) "Starred" else "Star", Modifier.size(18.dp), tint = if (card.starred) Forest else QuietIcon)
                }
                if (card.intent != null) Box(Modifier.size(44.dp).clip(CircleShape)
                    .toggleable(card.completed, enabled = !busy, role = androidx.compose.ui.semantics.Role.Checkbox) { complete(card, it) }
                    .testTag("brief.complete.${card.id}")
                    .semantics { contentDescription = card.title; stateDescription = if (card.completed) "Completed" else "Not completed" },
                    contentAlignment = Alignment.Center) {
                    Icon(if (card.completed) ImpoIcons.CircleCheck else ImpoIcons.Circle, null, Modifier.size(19.dp), tint = if (card.completed) Forest else QuietIcon)
                }
                card.action?.let { action ->
                    Row(Modifier.weight(1f, fill = false).heightIn(min = 44.dp).clip(RoundedCornerShape(12.dp))
                        .clickable(enabled = !busy, role = androidx.compose.ui.semantics.Role.Button) { act(card) }.padding(horizontal = 10.dp)
                        .testTag("brief.action.${card.id}"), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        Icon(if (action.kind == "chat_draft") ImpoIcons.SquarePen else ImpoIcons.ArrowUpRight, null, Modifier.size(16.dp), tint = if (busy) Muted else Forest)
                        Text(action.label, color = if (busy) Muted else Forest, style = MaterialTheme.typography.labelLarge, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
            if (card.action?.kind != "open_rewind" && !brief.kind.startsWith("post-") && !brief.kind.startsWith("moments-")) Box {
                var options by remember(card.id) { mutableStateOf(false) }
                IconButton(onClick = { options = true }, modifier = Modifier.size(44.dp).offset(x = 24.dp).testTag("brief.options.${card.id}")) { Icon(ImpoIcons.Ellipsis, "Suggestion options", Modifier.size(20.dp), tint = QuietIcon) }
                DropdownMenu(options && LocalTabVisible.current, { options = false }) {
                    DropdownMenuItem(text = { Text("Hide for a week") }, onClick = { options = false; feedback(card, "snooze") })
                    DropdownMenuItem(text = { Text("Hide this suggestion") }, onClick = { options = false; feedback(card, "dismiss") })
                }
            }
        }
    }
}

internal fun briefPublishedAt(brief: Brief): java.time.Instant? =
    listOfNotNull(brief.completedAt, brief.createdAt).firstNotNullOfOrNull { runCatching { java.time.Instant.parse(it) }.getOrNull() }

@Composable private fun MomentTime(brief: Brief) {
    var now by remember { mutableStateOf(java.time.Instant.now()) }
    val lifecycle by LocalLifecycleOwner.current.lifecycle.currentStateFlow.collectAsState()
    val resumed = lifecycle.isAtLeast(Lifecycle.State.RESUMED)
    VisibleLaunchedEffect(brief.id, resumed) {
        if (!resumed) return@VisibleLaunchedEffect
        while (true) { now = java.time.Instant.now(); delay(60_000) }
    }
    val time = momentTimeLabel(brief, now)
    val source = momentSource(brief)
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(time, color = Muted, style = MaterialTheme.typography.labelMedium, maxLines = 1,
            modifier = Modifier.testTag("brief.published-time.${brief.id}").semantics { contentDescription = "Posted $time" })
        if (source != null) {
            Text("·", color = Muted, style = MaterialTheme.typography.labelMedium, modifier = Modifier.clearAndSetSemantics {})
            Icon(originIcon(brief.origin), null, Modifier.size(13.dp), tint = Muted)
            Text(source, color = Muted, style = MaterialTheme.typography.labelMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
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

@Composable internal fun AboutYou(vm: AppViewModel, state: AppState, go: (String) -> Unit) {
    // The row that opened this list read it; notices keep it current.
    ShowsResource(vm, state.account?.contextScope, "memories", load = false)
    var deleting by remember { mutableStateOf<Memory?>(null) }
    BusyLine("memories" in state.busy)
    ErrorNotice(state.errors["memories"], { vm.refreshMemories() })
    LazyColumn(Modifier.frostedScrollEdges().fillMaxSize().testTag("memories.list"), contentPadding = PaddingValues(start = 22.dp, end = 22.dp, top = 4.dp, bottom = 28.dp)) {
        item { PageHeading(state.memoryCategory?.let(::memoryCategoryTitle) ?: "All Memories") }
        if (state.memories.isEmpty() && "memories" !in state.busy) item { EmptyState("Getting to know you", "As you talk and collect Rewinds, useful details will appear here. You can forget a memory at any time.", icon = ImpoIcons.Brain) }
        // Study memory rows: the remembered sentence, its source line with Forget, then a hairline.
        items(state.memories, key = { it.id }) { memory -> Column(Modifier.fillMaxWidth().testTag("memory.${memory.id}").padding(top = 14.dp)) {
            SelectionContainer { Text(memory.content, style = MaterialTheme.typography.bodyLarge) }
            memory.sourceIds.filter { it.startsWith("echo:") }.map { it.removePrefix("echo:").substringBefore(":") }.distinct().forEach { id ->
                TextButton(onClick = { go("echo/$id") }, contentPadding = PaddingValues(horizontal = 0.dp)) { Text("View original Rewind") }
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                val source = if (memory.sourceIds.any { it.startsWith("chat:") }) "From your conversations" else null
                Text(listOfNotNull(source, memory.categories.joinToString(" · ") { humanStatus(it) }.ifBlank { null }).joinToString(" · "),
                    color = Muted, style = MaterialTheme.typography.labelMedium, modifier = Modifier.weight(1f))
                IconButton(onClick = { deleting = memory }) { Icon(ImpoIcons.Trash2, "Forget memory", Modifier.size(20.dp), tint = LocalImpoColors.current.iconStrong) }
            }
            HorizontalDivider(color = Border)
        } }
        if (state.memoryCursor != null) item { TextButton(onClick = { vm.refreshMemories(more = true) }, enabled = "memories" !in state.busy) { Text("More memories") } }
    }
    deleting?.let { memory -> ConfirmRemoval("Forget this memory?", "This removes the saved detail. Its original conversation or Rewind stays in your history.", { deleting = null }) { vm.forgetMemory(memory.id); deleting = null } }
}

/** Holds the recordings index for as long as the Original recordings screen is on the back stack. */
internal class EchoTimelineLease(private val vm: AppViewModel) : androidx.lifecycle.ViewModel() {
    init { vm.openEchoTimeline() }
    override fun onCleared() = vm.closeEchoTimeline()
}

private data class TimelineRow(val key: String, val date: String? = null, val recordId: String? = null)
@Composable internal fun EchoTimelineScreen(vm: AppViewModel, state: AppState, go: (String) -> Unit, recordEcho: () -> Unit) {
    val recording by NativeBridge.recording.collectAsStateWithLifecycle()
    val list = rememberLazyListState()
    var dates by remember { mutableStateOf(false) }
    var requestedDate by remember { mutableStateOf<String?>(null) }
    val rows = remember(state.timeline) { state.timeline?.days.orEmpty().flatMap { day -> listOf(TimelineRow("day:${day.date}", date = day.date)) + day.ids.map { TimelineRow(it, recordId = it) } } }
    val recordsByKey = remember(rows) { rows.associateBy { it.key } }
    VisibleLaunchedEffect(list, rows) {
        snapshotFlow { list.layoutInfo.visibleItemsInfo.mapNotNull { recordsByKey[it.key]?.recordId } }.distinctUntilChanged().collect { visible -> vm.hydrate(visible) }
    }
    VisibleLaunchedEffect(state.records.keys, state.recordErrors) {
        vm.hydrate(list.layoutInfo.visibleItemsInfo.mapNotNull { recordsByKey[it.key]?.recordId })
    }
    VisibleLaunchedEffect(requestedDate, rows, state.records.keys, state.recordErrors) {
        val date = requestedDate ?: return@VisibleLaunchedEffect
        val day = state.timeline?.days?.firstOrNull { it.date == date }
        if (day == null) { requestedDate = null; return@VisibleLaunchedEffect }
        // Position against hydrated card heights. Jumping to short placeholders can clamp
        // the list to a different anchor before the destination's real content arrives.
        if (day.ids.take(15).any { it !in state.records && it !in state.recordErrors }) return@VisibleLaunchedEffect
        val index = rows.indexOfFirst { it.date == date }
        if (index >= 0) {
            withFrameNanos { }
            list.scrollToItem(index)
        }
        requestedDate = null
    }
    Row(Modifier.fillMaxWidth().padding(horizontal = RewindInset).padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Box(Modifier.weight(1f)) {
            if (!recording.isRecording && !recording.isPaused) Button(onClick = recordEcho, shape = androidx.compose.foundation.shape.CircleShape,
                colors = ButtonDefaults.buttonColors(containerColor = Sage, contentColor = Ink), modifier = Modifier.heightIn(min = 48.dp).testTag("echo.start")) {
                RewindMark(22.dp); Spacer(Modifier.width(8.dp)); Text("Start Rewind", style = MaterialTheme.typography.labelLarge)
            }
        }
        Box {
            TextButton(onClick = { dates = true }, enabled = !state.timeline?.days.isNullOrEmpty(), modifier = Modifier.heightIn(min = 48.dp).testTag("echo.dates")) {
                Icon(ImpoIcons.CalendarDays, null, Modifier.size(18.dp)); Spacer(Modifier.width(6.dp)); Text("Browse Rewind by date", style = MaterialTheme.typography.labelLarge)
            }
            DropdownMenu(dates && LocalTabVisible.current, { dates = false }, modifier = Modifier.heightIn(max = 360.dp)) {
                state.timeline?.days?.forEach { day -> DropdownMenuItem(text = { Text("${day.date} · ${day.ids.size}") }, onClick = {
                    dates = false
                    requestedDate = day.date
                    vm.hydrate(day.ids.take(15), retry = true)
                }) }
            }
        }
    }
    if (recording.isRecording || recording.isPaused) PaperCard(Modifier.fillMaxWidth().padding(horizontal = RewindInset, vertical = 6.dp)) {
        StatusLine(if (recording.isPaused) "Rewind paused" else "Rewind")
        recording.stopAt?.let { stop -> Text("Stops ${java.time.format.DateTimeFormatter.ofPattern("EEE, MMM d · HH:mm z").withZone(java.time.ZoneId.systemDefault()).format(stop)}", color = Muted, style = MaterialTheme.typography.bodySmall) }
        RewindLevelBar()
    }
    if (recording.pendingBatches > 0) Row(Modifier.padding(horizontal = RewindInset), verticalAlignment = Alignment.CenterVertically) {
        Text("${recording.pendingBatches} saved on this phone · waiting to sync", color = Muted, modifier = Modifier.weight(1f), style = MaterialTheme.typography.labelMedium)
        TextButton(onClick = { NativeBridge.retryUploads(vm.app) }) { Text("Sync now") }
    }
    BusyLine(requestedDate != null)
    ErrorNotice(state.errors["echo"], { vm.refreshEcho() })
    LazyColumn(Modifier.frostedScrollEdges().fillMaxSize().testTag("echo.list"), state = list, contentPadding = PaddingValues(start = RewindInset, end = RewindInset, top = 18.dp, bottom = 30.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        if (rows.isEmpty()) item(key = "echo.placeholder") {
            EchoTimelinePlaceholder(loaded = state.timeline != null, refreshing = "echo" in state.busy)
        }
        items(rows, key = { it.key }, contentType = { if (it.date != null) "date" else "echo" }) { row ->
            if (row.date != null) SectionLabel(row.date) else {
                val record = state.records[row.recordId]
                if (record != null) PaperCard(Modifier.fillMaxWidth().clickable { go("echo/${record.id}") }.testTag("echo.${record.id}")) {
                    Row(verticalAlignment = Alignment.CenterVertically) { Text(shortDate(record.startedAt), color = Muted, style = MaterialTheme.typography.labelMedium, modifier = Modifier.weight(1f)); StatusLine(humanStatus(record.status), attention = record.status == "failed") }
                    Text(record.transcript.ifBlank { when (record.status) { "failed" -> "Couldn't transcribe this Rewind"; "transcribed" -> "No speech was detected."; "pending" -> "Queued for transcription…"; else -> "Transcribing…" } }, maxLines = 5, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyLarge.copy(lineHeight = 26.sp), color = Ink)
                    record.location?.let { location -> val place = location.label ?: location.spans.firstOrNull()?.let { listOfNotNull(it.district, it.city).joinToString(", ") }; if (!place.isNullOrBlank()) Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) { Icon(ImpoIcons.MapPin, null, Modifier.size(14.dp), tint = QuietIcon); Text(place, style = MaterialTheme.typography.labelMedium, color = Muted) } }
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
            EmptyState("Your words, kept in order.", "Start Rewind to keep the conversations and little moments you want to return to.", icon = ImpoIcons.AudioLines)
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
            GlassCircleButton(ImpoIcons.RefreshCw, "Refresh Rewind", { vm.openRecord(id) })
            GlassCircleButton(ImpoIcons.Trash2, "Delete Rewind", { deleting = true }, enabled = record != null)
        })
        BusyLine("record" in state.busy)
        ErrorNotice(state.errors["record"], { vm.openRecord(id) })
        if (record != null) Column(Modifier.fillMaxWidth().frostedScrollEdges().verticalScroll(rememberScrollState()).padding(start = RewindInset, end = RewindInset, top = 18.dp, bottom = 30.dp), verticalArrangement = Arrangement.spacedBy(RewindGap)) {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Eyebrow(shortDate(record.startedAt))
                StatusLine(humanStatus(record.status), attention = record.status == "failed")
            }
            EchoSpeakerTranscript(vm, state, record)
            if (record.transcript.isBlank() && record.utterances.isEmpty()) Text(when (record.status) { "transcribed" -> "No speech was detected."; "failed" -> "Couldn't transcribe this Rewind"; "pending" -> "Queued for transcription…"; else -> "Transcribing…" }, color = Muted)
            record.error?.let { ErrorNotice(it.message) }
            if (record.status == "failed") record.batchId?.let { batch -> Button(onClick = { vm.retryTranscription(batch) }, shape = androidx.compose.foundation.shape.CircleShape,
                colors = ButtonDefaults.buttonColors(containerColor = Sage, contentColor = Ink), modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) { Text("Retry transcription", style = MaterialTheme.typography.labelLarge) } }
            HorizontalDivider(color = Border)
            val places = record.location?.spans?.map { listOfNotNull(it.district, it.city, it.country).distinct().joinToString(", ") }?.distinct().orEmpty()
            if (record.location?.label != null || places.isNotEmpty()) Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                record.location?.label?.let { Text(it, style = MaterialTheme.typography.titleLarge, color = Ink) }
                places.forEach { Text(it, color = Muted, style = MaterialTheme.typography.bodyMedium) }
            }
            StudyRow(if (record.location == null) "Add location" else if (record.location?.label == null) "Add label" else "Edit label", icon = ImpoIcons.MapPinPen,
                modifier = Modifier.testTag("echo.label"), onClick = { editing = true })
        }
    }
    if (editing) RewindPageDialog("Location label", { editing = false }) {
        RewindField(label, { label = it.take(80) }, label = "Location label", placeholder = "Home, Office, or another place", modifier = Modifier.testTag("echo.label.input"))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            RewindChoiceChip("Home", label == "Home", { label = "Home" }); RewindChoiceChip("Office", label == "Office", { label = "Office" }); RewindChoiceChip("Clear", false, { label = "" })
        }
        Text("This is your annotation. Device location and transcript text stay unchanged. Leave blank to remove the label.", color = Muted, style = MaterialTheme.typography.bodyLarge.copy(lineHeight = 24.sp))
        PrimaryCapsule("Save", { vm.labelRecord(id, label.trim().ifEmpty { null }); editing = false }, Modifier.testTag("echo.label.save"))
        record?.location?.spans?.map { listOfNotNull(it.district, it.city, it.country).distinct().joinToString(", ") }?.distinct()?.takeIf { it.isNotEmpty() }?.let { places ->
            HorizontalDivider(color = Border)
            places.forEach { Text(it, color = Ink, style = MaterialTheme.typography.bodyLarge) }
        }
    }
    if (deleting) ConfirmRemoval("Delete this Rewind and its transcript?", "This Rewind and its transcript will be removed. Moments posts that rely on it will also be withdrawn.", { deleting = false }, confirmLabel = "Delete Rewind") { deleting = false; vm.deleteRecord(id, back) }
}

@Composable fun SourceScreen(vm: AppViewModel, state: AppState, back: () -> Unit) {
    Column(Modifier.fillMaxSize()) {
        PageHeader("Original source", back = back)
        BusyLine("source" in state.busy)
        ErrorNotice(state.errors["source"])
        state.source?.let { source -> Column(Modifier.frostedScrollEdges().verticalScroll(rememberScrollState()).padding(start = RewindInset, end = RewindInset, top = 18.dp, bottom = 30.dp), verticalArrangement = Arrangement.spacedBy(RewindGap)) {
            // iOS source sheet: the h1 title over a muted meta timestamp.
            Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
                Text(source.title, style = MaterialTheme.typography.headlineLarge, color = Ink)
                Text(shortDate(source.occurredAt), color = Muted, style = MaterialTheme.typography.labelMedium)
            }
            SelectionContainer { Text(source.text ?: "This source is unavailable. It may have been removed.", style = MaterialTheme.typography.bodyLarge.copy(lineHeight = 26.sp), color = Ink) }
            source.location?.label?.let { Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) { Icon(ImpoIcons.MapPin, null, Modifier.size(16.dp), tint = QuietIcon); Text(it, color = Muted, style = MaterialTheme.typography.bodyMedium) } }
        } }
    }
}

/** The study's confirmation card: what is removed, a destructive capsule, and Keep right below it. */
@Composable internal fun ConfirmRemoval(title: String, detail: String, dismiss: () -> Unit, confirmLabel: String = "Delete", remove: () -> Unit) {
    val colors = LocalImpoColors.current
    if (!LocalTabVisible.current) return
    androidx.compose.ui.window.Dialog(onDismissRequest = dismiss, properties = androidx.compose.ui.window.DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.fillMaxWidth().padding(horizontal = 24.dp).widthIn(max = 420.dp), shape = androidx.compose.foundation.shape.RoundedCornerShape(22.dp),
            color = colors.card, contentColor = Ink, border = androidx.compose.foundation.BorderStroke(1.dp, Border), shadowElevation = 8.dp) {
            Column(Modifier.padding(start = 26.dp, end = 26.dp, top = 26.dp, bottom = 18.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                Icon(ImpoIcons.Trash2, null, Modifier.size(30.dp), tint = colors.iconStrong)
                Text(title, style = MaterialTheme.typography.headlineMedium, color = Ink, modifier = Modifier.semantics { heading() })
                Text(detail, color = Muted, style = MaterialTheme.typography.bodyLarge.copy(lineHeight = 26.sp))
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Button(onClick = remove, shape = androidx.compose.foundation.shape.CircleShape, colors = ButtonDefaults.buttonColors(containerColor = colors.destructive, contentColor = colors.onDestructive),
                        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("confirm.delete")) { Text(confirmLabel, style = MaterialTheme.typography.labelLarge) }
                    TextButton(onClick = dismiss, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) { Text("Keep", color = Ink, style = MaterialTheme.typography.labelLarge) }
                }
            }
        }
    }
}

/** The live microphone level. The meter flow is read only in the bar's draw step, so a new level redraws the bar and nothing else. */
@Composable private fun RewindLevelBar() {
    val meter by NativeBridge.meter.collectAsStateWithLifecycle()
    LinearProgressIndicator(progress = { meter.level.coerceIn(0f, 1f) }, modifier = Modifier.fillMaxWidth(), color = Forest, trackColor = Sage)
}

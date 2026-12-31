package ai.impo.ui

import ai.impo.localePattern
import androidx.compose.ui.res.stringResource
import ai.impo.title
import ai.impo.detail
import ai.impo.text
import ai.impo.label
import ai.impo.appString
import ai.impo.R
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
import ai.impo.minigames.MiniGameMomentRequest
import ai.impo.minigames.MiniGameShareGroup
import ai.impo.nativebridge.NativeBridge
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

@OptIn(ExperimentalMaterial3Api::class)
@Composable fun BriefScreen(vm: AppViewModel, state: AppState, go: (String) -> Unit) {
    ShowsResource(vm, state.account?.contextScope, "today")
    ShowsResource(vm, state.account?.contextScope, "todaySettings")
    if (state.briefs.any { brief -> brief.visibleContent?.cards.orEmpty().any { it.action?.kind == "connect" } }) {
        ShowsResource(vm, state.account?.contextScope, "connectors")
    }
    val context = androidx.compose.ui.platform.LocalContext.current
    fun chooseDate() {
        val shown = state.briefDate?.let { runCatching { LocalDate.parse(it) }.getOrNull() } ?: LocalDate.now()
        android.app.DatePickerDialog(context, { _, year, month, day -> vm.refreshBriefs(date = LocalDate.of(year, month + 1, day).toString()) },
            shown.year, shown.monthValue - 1, shown.dayOfMonth).apply { datePicker.maxDate = System.currentTimeMillis() }.show()
    }
    var deleting by remember { mutableStateOf<Brief?>(null) }
    var capture by remember(state.account?.contextScope) { mutableStateOf<BriefCaptureRoute?>(null) }
    val briefList = androidx.compose.foundation.lazy.rememberLazyListState()
    fun visibleDate(): String? = briefList.layoutInfo.visibleItemsInfo.firstNotNullOfOrNull { info ->
        (info.key as? String)?.substringBefore(':')?.let { id -> state.briefs.firstOrNull { it.id == id && it.visibleContent != null }?.localDate }
    } ?: state.briefs.firstOrNull { it.visibleContent != null }?.localDate
    val loading = "briefs" in state.busy
    val access = state.groupWorkAccess
    // contracts/read-state.md: the position this visit began with marks its new posts until the next visit.
    val visitPosition = rememberPageVisitSnapshot(state.readState.today.takeIf { state.readStateLoaded })
    val resumed by LocalLifecycleOwner.current.lifecycle.currentStateFlow.collectAsState()
    val newest = newestReadableBrief(state.briefs)
    VisibleLaunchedEffect(newest?.id, resumed.isAtLeast(Lifecycle.State.RESUMED), visitPosition != null) {
        if (newest == null || visitPosition == null || !resumed.isAtLeast(Lifecycle.State.RESUMED)) return@VisibleLaunchedEffect
        delay(1000); vm.markTodayRead(newest)
    }
    val pageActions: @Composable (() -> Unit) -> Unit = { close ->
        DropdownMenuItem(text = { Text(stringResource(R.string.library_filter_moments_by_date)) }, onClick = { close(); chooseDate() },
            leadingIcon = { Icon(ImpoIcons.Calendar, null, Modifier.size(18.dp)) }, modifier = Modifier.testTag("brief.filter"))
        DropdownMenuItem(text = { Text(stringResource(R.string.library_capture_full_page)) }, onClick = { close(); visibleDate()?.let { capture = BriefCaptureRoute(it) } },
            enabled = state.briefs.any { it.visibleContent != null }, leadingIcon = { Icon(ImpoIcons.Copy, null, Modifier.size(18.dp)) }, modifier = Modifier.testTag("brief.capture"))
        DropdownMenuItem(text = { Text(stringResource(R.string.library_moments_preferences)) }, onClick = { close(); go("brief-settings") },
            leadingIcon = { Icon(ImpoIcons.SlidersHorizontal, null, Modifier.size(18.dp)) }, modifier = Modifier.testTag("brief.settings"))
    }
    capture?.takeIf { LocalTabVisible.current }?.let { route ->
        BriefCaptureDialog(vm, route, (state.briefs.map { it.localDate } + route.date).distinct().sortedDescending()) { capture = null }
    }
    Column(Modifier.fillMaxSize()) {
        ErrorNotice(state.errors["briefAction"])
        if (!access.allowsWork) GroupWorkNotice(Modifier.padding(horizontal = 22.dp, vertical = 8.dp))
        val author = momentAuthor()
        val download = remember(vm) { vm::downloadFile }
        val pull = rememberPullRefresh(loading) { vm.refreshBriefs() }
        androidx.compose.material3.pulltorefresh.PullToRefreshBox(isRefreshing = pull.refreshing,
            onRefresh = pull.onRefresh, modifier = Modifier.weight(1f)) {
        ImageViewerHost(state.account?.contextScope) {
        LazyColumn(Modifier.frostedScrollEdges().fillMaxSize().testTag("brief.list"), state = briefList, contentPadding = PaddingValues(start = 22.dp, end = 22.dp, top = 20.dp, bottom = 32.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
            state.briefDate?.let { day -> item(key = "filter") {
                Row(Modifier.fillMaxWidth().testTag("brief.activeFilter"), verticalAlignment = Alignment.CenterVertically) {
                    val label = runCatching { LocalDate.parse(day).format(DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM).withLocale(ai.impo.interfaceLocale())) }.getOrDefault(day)
                    TextButton(onClick = ::chooseDate, modifier = Modifier.heightIn(min = 44.dp).semantics { contentDescription = appString(R.string.library_filter_moments_by_date) + ", " + label },
                        colors = ButtonDefaults.textButtonColors(contentColor = Forest)) {
                        Icon(ImpoIcons.Calendar, null, Modifier.size(18.dp)); Spacer(Modifier.width(6.dp)); Text(label, style = MaterialTheme.typography.titleMedium)
                    }
                    Spacer(Modifier.weight(1f))
                    TextButton(onClick = { vm.refreshBriefs(date = null) }, modifier = Modifier.heightIn(min = 44.dp).testTag("brief.allDates"),
                        colors = ButtonDefaults.textButtonColors(contentColor = Forest)) { Text(stringResource(R.string.library_all_dates)) }
                }
            } }
            val failure = state.errors["briefs"]
            if (failure != null) item { LoadFailureCard(failure) { vm.refreshBriefs() } }
            if (state.briefs.isEmpty() && failure == null && state.briefDate != null) item {
                if (loading) ImpoLoadingIndicator(Modifier.size(24.dp))
                else Text(stringResource(R.string.library_no_posts_for_day), style = MaterialTheme.typography.bodyLarge, color = Muted, modifier = Modifier.testTag("brief.emptyDay"))
            } else if (state.briefs.isEmpty() && failure == null) item { TodayEmpty(loading && !state.briefsLoaded, state.briefSettings?.enabled == false, state.activeFamily != null, pageActions) { go("connections") } }
            state.briefs.forEachIndexed { index, brief ->
                // One row per card, so a long brief composes only the cards on screen; posts sit 24dp apart, as on iOS.
                item(key = brief.id, contentType = "brief") { BriefHeader(brief, visitPosition?.let { briefIsNew(brief, it) } == true, author, first = index == 0,
                    pageActions = pageActions.takeIf { index == 0 }, capture = { capture = BriefCaptureRoute(brief.localDate, brief) }, share = { vm.sharePost(brief.id) }) { deleting = brief } }
                brief.visibleContent?.cards?.forEachIndexed { cardIndex, card ->
                    item(key = "${brief.id}:$cardIndex", contentType = "briefCard") { BriefCardView(brief, card, go, "briefAction" in state.busy, access, download,
                        state.connectors.firstOrNull { it.toolkit == card.action?.target },
                        { item -> vm.briefAction(brief.id, item, go) { game, cardId -> playMomentGame(context, vm.state.value, game, brief.id, cardId) } },
                        { item, action -> item.id?.let { vm.briefFeedback(brief.id, it, action) } },
                        { item, completed -> vm.completeBriefItem(brief.id, item, completed) },
                        { item -> item.id?.let { vm.discussBriefCard(brief.id, it, go) } },
                        { item -> item.id?.let { vm.starBriefCard(brief.id, it, !item.starred) } }) }
                }
                brief.inputCutoff?.let { cutoff -> item(key = "${brief.id}:cutoff", contentType = "briefCutoff") {
                    Text(stringResource(R.string.library_based_on_information_available_1, briefTimestamp(cutoff, brief.timeZone), brief.timeZone), color = Muted, style = MaterialTheme.typography.labelMedium, modifier = Modifier.padding(horizontal = 4.dp))
                } }
            }
            if (state.briefCursor != null) item { TextButton(onClick = { vm.refreshBriefs(more = true) }, enabled = !loading, modifier = Modifier.heightIn(min = 48.dp)) { Text(stringResource(R.string.library_earlier_posts)) } }
        }
        }
        }
    }
    deleting?.let { brief -> ConfirmRemoval(stringResource(R.string.library_delete_this_post_question), stringResource(R.string.library_this_removes_the_post_from), { deleting = null }) { vm.deleteBrief(brief.id); deleting = null } }
}

/** The label row's icon names who posted it (contracts/brief.md, Origin). */
internal fun originIcon(origin: String) = when (origin) {
    "rewind" -> ImpoIcons.History; "trigger" -> ImpoIcons.Clock3; "profile" -> ImpoIcons.CircleUser; "connection" -> ImpoIcons.Plug; "game" -> ImpoIcons.Dice5
    else -> ImpoIcons.Sparkles
}

internal fun playMomentGame(context: android.content.Context, state: AppState, game: String, post: String, card: String): Boolean {
    val account = state.account ?: return false
    val groups = GroupListRules.sort(state.shareSpaces).mapNotNull { space ->
        space.ownerId?.takeIf { !state.groupWaits(it) }?.let { MiniGameShareGroup(it, space.name) }
    }
    val request = MiniGameMomentRequest.intent(context, account, game, MiniGameMoment(post, card), groups) ?: return false
    context.startActivity(request)
    return true
}

internal data class MomentAuthor(val name: String)
internal fun momentAuthor() = MomentAuthor(appString(R.string.impo_agent_name))

internal fun momentImageLabels(card: BriefCard): List<ImageLabel> =
    card.media.map { ImageLabel(card.title, it.alt.trim().ifEmpty { card.title.ifBlank { appString(R.string.library_picture) } }) }

internal fun momentSource(brief: Brief): String? = when (brief.origin) {
    "impo" -> null
    "profile" -> appString(R.string.common_memory)
    else -> brief.label.trim().takeIf { it.isNotEmpty() }
}

internal fun momentTimeLabel(brief: Brief, now: java.time.Instant = java.time.Instant.now(), locale: java.util.Locale = ai.impo.interfaceLocale()): String {
    val zone = runCatching { java.time.ZoneId.of(brief.timeZone) }.getOrDefault(java.time.ZoneId.systemDefault())
    val at = briefPublishedAt(brief)?.atZone(zone) ?: return briefDateLabel(brief, now)
    val today = now.atZone(zone).toLocalDate()
    return when (at.toLocalDate()) {
        today -> at.format(java.time.format.DateTimeFormatter.ofLocalizedTime(java.time.format.FormatStyle.SHORT).withLocale(locale))
        today.minusDays(1) -> appString(R.string.common_yesterday)
        else -> at.format(localePattern(if (at.year == today.year) "MMMd" else "yMMMd", locale))
    }
}

@Composable private fun BriefHeader(brief: Brief, new: Boolean, author: MomentAuthor, first: Boolean, pageActions: (@Composable (() -> Unit) -> Unit)? = null,
    capture: () -> Unit, share: suspend () -> ai.impo.client.ShareLink, remove: () -> Unit) {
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
                if (visible) context.startActivity(Intent.createChooser(intent, appString(R.string.library_share_post)))
            } catch (e: kotlinx.coroutines.CancellationException) { throw e }
            catch (_: Exception) { error = appString(R.string.library_couldnt_create_the_full_page) }
            finally { exporting = false }
        }
    }
    /** A public link to this post, through the system share sheet (contracts/shares.md). */
    fun shareLinkToPost() {
        menu = false; exporting = true; error = null
        scope.launch {
            try { val link = share(); if (visible) shareLink(context, link.url, link.title) }
            catch (e: kotlinx.coroutines.CancellationException) { throw e }
            catch (_: Exception) { error = appString(R.string.library_couldnt_share_this_post) }
            finally { exporting = false }
        }
    }
    VisibleLaunchedEffect(error) { if (error == appString(R.string.library_couldnt_share_this_post)) { kotlinx.coroutines.delay(3_000); error = null } }
    val content = brief.visibleContent
    Column(Modifier.fillMaxWidth().padding(top = if (first) 0.dp else 8.dp).testTag("brief.${brief.id}"), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        if (!first) HorizontalDivider(Modifier.padding(bottom = 4.dp), thickness = 0.5.dp, color = Border)
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            AssistantAvatar(40, description = null)
            Column(Modifier.weight(1f).semantics(mergeDescendants = true) {}, verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(author.name, Modifier.weight(1f, fill = false).testTag("brief.author.${brief.id}"), color = Ink, maxLines = 1, overflow = TextOverflow.Ellipsis,
                        style = MaterialTheme.typography.titleMedium.copy(fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold))
                    if (new) NewPostMark(Modifier.testTag("brief.new.${brief.id}"))
                }
                MomentTime(brief)
            }
            Box {
                GlassCircleButton(ImpoIcons.Ellipsis, if (pageActions != null) appString(R.string.moments_menu_options) else appString(R.string.library_post_options), { menu = true },
                    Modifier.testTag("brief.menu.${brief.id}"), enabled = !exporting)
                DropdownMenu(menu && LocalTabVisible.current, { menu = false }) {
                    if (pageActions != null) { pageActions { menu = false }; HorizontalDivider(color = Border) }
                    DropdownMenuItem(text = { Text(appString(R.string.library_capture_this_post)) }, onClick = { menu = false; capture() }, enabled = content != null,
                        leadingIcon = { Icon(ImpoIcons.Printer, null, Modifier.size(18.dp)) }, modifier = Modifier.testTag("brief.capturePost.${brief.id}"))
                    DropdownMenuItem(text = { Text(appString(R.string.common_share)) }, onClick = { shareLinkToPost() }, enabled = content != null, leadingIcon = { Icon(ImpoIcons.Share, null, Modifier.size(18.dp)) },
                        modifier = Modifier.testTag("brief.share.${brief.id}"))
                    DropdownMenuItem(text = { Text(appString(R.string.library_share_as_pdf)) }, onClick = { export(true) }, enabled = content != null, leadingIcon = { Icon(ImpoIcons.FileText, null, Modifier.size(18.dp)) })
                    DropdownMenuItem(text = { Text(appString(R.string.library_share_as_image)) }, onClick = { export(false) }, enabled = content != null, leadingIcon = { Icon(ImpoIcons.Image, null, Modifier.size(18.dp)) })
                    DropdownMenuItem(text = { Text(appString(R.string.library_delete_post), color = LocalImpoColors.current.destructive) }, onClick = { menu = false; remove() },
                        leadingIcon = { Icon(ImpoIcons.Trash2, null, Modifier.size(18.dp), tint = LocalImpoColors.current.destructive) })
                }
            }
        }
        BusyLine(exporting)
        ErrorNotice(error)
        if (content == null) Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            if (brief.status in setOf("pending", "generating")) ImpoLoadingIndicator(Modifier.padding(top = 2.dp).size(20.dp))
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(when (brief.status) { "failed" -> appString(R.string.library_this_post_couldnt_be_finished); "withdrawn" -> appString(R.string.library_this_post_is_no_longer); else -> appString(R.string.library_your_post_is_taking_shape) },
                    color = Ink, style = MaterialTheme.typography.bodyLarge.copy(fontWeight = androidx.compose.ui.text.font.FontWeight.Bold))
                Text(when (brief.status) { "failed" -> appString(R.string.library_your_earlier_posts_are_still); "withdrawn" -> appString(R.string.library_a_source_was_removed_or); else -> appString(R.string.library_you_can_close_the_app) }, color = Muted, style = MaterialTheme.typography.bodyLarge.copy(lineHeight = 24.sp))
            }
        }
    }
}

@Composable private fun TodayEmpty(loading: Boolean, off: Boolean, group: Boolean, pageActions: @Composable (() -> Unit) -> Unit, openConnections: () -> Unit) {
    var menu by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth().padding(start = 8.dp, end = 8.dp, bottom = 35.dp).testTag("today.empty"), verticalArrangement = Arrangement.spacedBy(20.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Icon(ImpoIcons.Sunrise, null, Modifier.size(36.dp), tint = QuietIcon)
            Spacer(Modifier.weight(1f))
            Box {
                GlassCircleButton(ImpoIcons.Ellipsis, stringResource(R.string.moments_menu_options), { menu = true }, Modifier.testTag("today.menu"))
                DropdownMenu(menu && LocalTabVisible.current, { menu = false }) { pageActions { menu = false } }
            }
        }
        Text(appString(when {
            loading -> R.string.library_gathering_moments
            group -> R.string.smart_group_moments_title
            else -> R.string.library_start_your_day_with_a
        }), style = MaterialTheme.typography.headlineLarge, color = Ink)
        if (group) Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(appString(R.string.group_rules_moments_empty), color = Muted, style = MaterialTheme.typography.bodyLarge.copy(lineHeight = 24.sp))
            SecondaryCapsule(appString(R.string.group_rules_moments_connect), openConnections, fill = false)
        } else Text(appString(R.string.library_impo_checks_your_calendar_mail),
            color = Muted, style = MaterialTheme.typography.bodyLarge.copy(lineHeight = 24.sp))
        if (off) Text(appString(R.string.library_suggestions_in_moments_are_off), color = Forest, style = MaterialTheme.typography.labelMedium.copy(fontWeight = androidx.compose.ui.text.font.FontWeight.Medium))
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable private fun BriefCardView(brief: Brief, card: BriefCard, go: (String) -> Unit, busy: Boolean, access: GroupWorkAccess, download: suspend (DeliveredFile) -> java.io.File,
    connector: Connector?, act: (BriefCard) -> Unit, feedback: (BriefCard, String) -> Unit, complete: (BriefCard, Boolean) -> Unit,
    discuss: (BriefCard) -> Unit, star: (BriefCard) -> Unit) {
    val context = LocalContext.current
    val canOpen = !busy && access.allowsMoment(card.action?.kind)
    val canDiscuss = !busy && access.allowsWork
    Column(Modifier.fillMaxWidth().testTag("brief.card.${card.id ?: brief.id}"), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        if (card.eyebrow.isNotBlank()) Text(card.eyebrow, color = Muted, style = MaterialTheme.typography.labelMedium, maxLines = 2, overflow = TextOverflow.Ellipsis,
            modifier = Modifier.testTag("brief.eyebrow.${card.id}"))
        val game = card.action?.kind == "open_game"
        if (card.media.isNotEmpty() && !game) WithImageViewer { viewer ->
            val files = remember(card.media) { card.media.map { it.file } }
            val labels = remember(card.media, card.title) { momentImageLabels(card) }
            val columns = when (files.size) {
                1 -> 1
                2, 4 -> 2
                else -> 3
            }
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                files.indices.chunked(columns).forEach { row ->
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        row.forEach { index ->
                            val media = card.media[index]
                            key(media.fileId) {
                                FeedPicture(files[index], labels[index].description, media.aspectRatio, download,
                                    Modifier.weight(1f).testTag("brief.media.${media.fileId}"), square = columns > 1) {
                                    viewer(files, index, labels, download)
                                }
                            }
                        }
                        repeat(columns - row.size) { Spacer(Modifier.weight(1f)) }
                    }
                }
            }
        }
        val words: @Composable () -> Unit = {
            if (card.title.isNotBlank()) SelectionContainer(Modifier.testTag("brief.title.${card.id ?: brief.id}")) {
                PhoneText(card.title, color = Ink, style = MaterialTheme.typography.bodyLarge.copy(fontWeight = androidx.compose.ui.text.font.FontWeight.Bold,
                    textDecoration = if (card.intent != null && card.completed) androidx.compose.ui.text.style.TextDecoration.LineThrough else null),
                    modifier = Modifier.semantics { heading() })
            }
            if (card.body.isNotBlank()) RichResponse(card.body, showActions = false, selectable = true, phoneLinks = true)
        }
        val cover = card.media.firstOrNull()
        if (game && cover != null) Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            MomentGameCover(cover.file, download, enabled = canOpen, modifier = Modifier.testTag("brief.gameCover.${card.id}")) { act(card) }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) { words() }
        } else words()
        if (card.bullets.isNotEmpty()) SelectionContainer(Modifier.testTag("brief.bullets.${card.id ?: brief.id}")) {
            Column(Modifier.fillMaxWidth().background(Sage, RoundedCornerShape(14.dp)).padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                card.bullets.forEach { bullet -> Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    DisableSelection { Text("•", style = MaterialTheme.typography.bodyMedium, color = Ink) }
                    PhoneText(bullet, style = MaterialTheme.typography.bodyMedium, color = Ink)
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
            FlowRow(Modifier.weight(1f)) {
                if (card.intent != null) Row(Modifier.heightIn(min = 44.dp).clip(CircleShape)
                    .toggleable(card.completed, enabled = !busy, role = androidx.compose.ui.semantics.Role.Checkbox) { complete(card, it) }
                    .testTag("brief.complete.${card.id}")
                    .semantics { stateDescription = if (card.completed) appString(R.string.library_completed) else appString(R.string.library_not_completed) }
                    .padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    val tint = if (card.completed) LocalImpoColors.current.success else QuietIcon
                    Icon(if (card.completed) ImpoIcons.CircleCheck else ImpoIcons.Circle, null, Modifier.size(18.dp), tint = tint)
                    Text(appString(if (card.completed) R.string.common_done else R.string.parity_mark_done), color = tint, style = MaterialTheme.typography.labelMedium)
                }
                Row(Modifier.heightIn(min = 44.dp).clip(CircleShape)
                    .clickable(enabled = canDiscuss, role = androidx.compose.ui.semantics.Role.Button) { discuss(card) }
                    .testTag("brief.discuss.${card.id}").padding(horizontal = 8.dp),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Icon(ImpoIcons.MessageCircle, null, Modifier.size(18.dp), tint = if (canDiscuss) QuietIcon else Muted)
                    Text(appString(R.string.library_discuss), color = if (canDiscuss) QuietIcon else Muted, style = MaterialTheme.typography.labelMedium)
                }
                IconButton(onClick = { star(card) }, modifier = Modifier.size(44.dp).testTag("brief.star.${card.id}")) {
                    Icon(if (card.starred) ImpoIcons.StarFill else ImpoIcons.Star, if (card.starred) appString(R.string.library_starred) else appString(R.string.library_star), Modifier.size(18.dp), tint = if (card.starred) Forest else QuietIcon)
                }
                card.action?.let { action ->
                    Row(Modifier.heightIn(min = 44.dp).clip(RoundedCornerShape(12.dp))
                        .clickable(enabled = canOpen, role = androidx.compose.ui.semantics.Role.Button) { act(card) }.padding(horizontal = 10.dp)
                        .testTag("brief.action.${card.id}"), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        if (action.kind == "connect") ConnectorLogo(action.target, connector?.name ?: action.target, connector?.logoURL, 24)
                        else Icon(when (action.kind) { "chat_draft" -> ImpoIcons.SquarePen; "open_game" -> ImpoIcons.Play; else -> ImpoIcons.ArrowUpRight }, null, Modifier.size(16.dp), tint = if (canOpen) Forest else Muted)
                        Text(action.label, color = if (canOpen) Forest else Muted, style = MaterialTheme.typography.labelLarge, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
            if (card.action?.kind != "open_rewind" && !brief.kind.startsWith("post-") && !brief.kind.startsWith("moments-")) Box {
                var options by remember(card.id) { mutableStateOf(false) }
                IconButton(onClick = { options = true }, modifier = Modifier.size(44.dp).offset(x = 24.dp).testTag("brief.options.${card.id}")) { Icon(ImpoIcons.Ellipsis, appString(R.string.library_suggestion_options), Modifier.size(20.dp), tint = QuietIcon) }
                DropdownMenu(options && LocalTabVisible.current, { options = false }) {
                    DropdownMenuItem(text = { Text(appString(R.string.library_hide_for_a_week)) }, onClick = { options = false; feedback(card, "snooze") })
                    DropdownMenuItem(text = { Text(appString(R.string.library_hide_this_suggestion)) }, onClick = { options = false; feedback(card, "dismiss") })
                }
            }
        }
    }
}

@Composable private fun MomentGameCover(file: DeliveredFile, download: suspend (DeliveredFile) -> java.io.File, enabled: Boolean, modifier: Modifier = Modifier,
    play: () -> Unit) {
    val shape = RoundedCornerShape(17.dp)
    Surface(shape = shape, color = Sage, modifier = modifier.size(68.dp).clip(shape)
        .clickable(enabled = enabled, role = androidx.compose.ui.semantics.Role.Button, onClick = play).clearAndSetSemantics {}) {
        DeliveredImage(file, download, maximumPixels = 320, thumbnail = true, description = "")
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
            modifier = Modifier.testTag("brief.published-time.${brief.id}").semantics { contentDescription = appString(R.string.library_posted_1_s, time) })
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
    return when (brief.localDate) { today.toString() -> appString(R.string.common_today); today.minusDays(1).toString() -> appString(R.string.common_yesterday); else -> brief.localDate }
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
        item { PageHeading(state.memoryCategory?.let(::memoryCategoryTitle) ?: appString(R.string.library_all_memories)) }
        if (state.memories.isEmpty() && "memories" !in state.busy) item { EmptyState(appString(R.string.library_getting_to_know_you), appString(R.string.library_as_you_talk_and_collect), icon = ImpoIcons.Brain) }
        // Study memory rows: the remembered sentence, its source line with Forget, then a hairline.
        items(state.memories, key = { it.id }) { memory -> Column(Modifier.fillMaxWidth().testTag("memory.${memory.id}").padding(top = 14.dp)) {
            SelectionContainer { Text(memory.content, style = MaterialTheme.typography.bodyLarge) }
            memory.sourceIds.filter { it.startsWith("echo:") }.map { it.removePrefix("echo:").substringBefore(":") }.distinct().forEach { id ->
                TextButton(onClick = { go("echo/$id") }, contentPadding = PaddingValues(horizontal = 0.dp)) { Text(appString(R.string.library_view_original_rewind)) }
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                val source = if (memory.sourceIds.any { it.startsWith("chat:") }) appString(R.string.library_from_your_conversations) else null
                Text(listOfNotNull(source, memory.categories.joinToString(" · ") { humanStatus(it) }.ifBlank { null }).joinToString(" · "),
                    color = Muted, style = MaterialTheme.typography.labelMedium, modifier = Modifier.weight(1f))
                IconButton(onClick = { deleting = memory }) { Icon(ImpoIcons.Trash2, appString(R.string.library_forget_memory), Modifier.size(20.dp), tint = LocalImpoColors.current.iconStrong) }
            }
            HorizontalDivider(color = Border)
        } }
        if (state.memoryCursor != null) item { TextButton(onClick = { vm.refreshMemories(more = true) }, enabled = "memories" !in state.busy) { Text(appString(R.string.library_more_memories)) } }
    }
    deleting?.let { memory -> ConfirmRemoval(appString(R.string.library_forget_this_memory_question), appString(R.string.library_this_removes_the_saved_detail), { deleting = null }) { vm.forgetMemory(memory.id); deleting = null } }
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
            if (!recording.isActive) Button(onClick = recordEcho, enabled = recording.canStart, shape = androidx.compose.foundation.shape.CircleShape,
                colors = ButtonDefaults.buttonColors(containerColor = Sage, contentColor = Ink), modifier = Modifier.heightIn(min = 48.dp).testTag("echo.start")) {
                RewindMark(22.dp); Spacer(Modifier.width(8.dp))
                Text(appString(if (recording.canStart) R.string.library_start_rewind else GroupListRewind.title(recording)), style = MaterialTheme.typography.labelLarge)
            }
        }
        Box {
            TextButton(onClick = { dates = true }, enabled = !state.timeline?.days.isNullOrEmpty(), modifier = Modifier.heightIn(min = 48.dp).testTag("echo.dates")) {
                Icon(ImpoIcons.CalendarDays, null, Modifier.size(18.dp)); Spacer(Modifier.width(6.dp)); Text(appString(R.string.library_browse_rewind_by_date), style = MaterialTheme.typography.labelLarge)
            }
            DropdownMenu(dates && LocalTabVisible.current, { dates = false }, modifier = Modifier.heightIn(max = 360.dp)) {
                state.timeline?.days?.forEach { day -> DropdownMenuItem(text = { Text(appString(R.string.library_1_s_2_s, day.date, day.ids.size)) }, onClick = {
                    dates = false
                    requestedDate = day.date
                    vm.hydrate(day.ids.take(15), retry = true)
                }) }
            }
        }
    }
    if (recording.isRecording || recording.isPaused) PaperCard(Modifier.fillMaxWidth().padding(horizontal = RewindInset, vertical = 6.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            RewindSignal(recording)
            Text(appString(GroupListRewind.title(recording)), color = Ink, style = MaterialTheme.typography.labelLarge)
        }
        recording.stopAt?.let { stop -> Text(appString(R.string.library_stops_1_s, localePattern("EEEMMMdjmz").withZone(java.time.ZoneId.systemDefault()).format(stop)), color = Muted, style = MaterialTheme.typography.bodySmall) }
        if (recording.isCapturing && motionEnabled()) RewindLevelBar()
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
                    Text(record.transcript.ifBlank { when (record.status) { "failed" -> appString(R.string.library_couldnt_transcribe_this_rewind); "transcribed" -> appString(R.string.library_no_speech_was_detected); "pending" -> appString(R.string.library_queued_for_transcription); else -> appString(R.string.library_transcribing) } }, maxLines = 5, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyLarge.copy(lineHeight = 26.sp), color = Ink)
                    record.location?.let { location -> val place = location.label ?: location.spans.firstOrNull()?.let { listOfNotNull(it.district, it.city).joinToString(", ") }; if (!place.isNullOrBlank()) Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) { Icon(ImpoIcons.MapPin, null, Modifier.size(14.dp), tint = QuietIcon); Text(place, style = MaterialTheme.typography.labelMedium, color = Muted) } }
                } else if (row.recordId in state.recordErrors) ErrorNotice(appString(R.string.library_couldnt_open_this_part_of)) { vm.hydrate(listOf(row.recordId!!), retry = true) }
                else PaperCard(Modifier.fillMaxWidth()) { Text(appString(R.string.library_loading_rewind), color = Muted) }
            }
        }
    }
}

/** A successful empty index stays visible while later refreshes run or fail. */
@Composable internal fun EchoTimelinePlaceholder(loaded: Boolean, refreshing: Boolean) {
    when {
        loaded -> Box(Modifier.fillMaxWidth().testTag("echo.empty")) {
            EmptyState(appString(R.string.library_your_words_kept_in_order), appString(R.string.library_start_rewind_to_keep_the), icon = ImpoIcons.AudioLines)
        }
        refreshing -> Row(Modifier.fillMaxWidth().padding(vertical = 24.dp).testTag("echo.loading"),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            ImpoLoadingIndicator(Modifier.size(22.dp))
            Text(appString(R.string.library_loading_your_timeline), color = Muted)
        }
        // Before the first request, or after its failure, there is no confirmed empty
        // result. The screen's existing error notice supplies the retry action.
    }
}

@Composable fun EchoDetailScreen(vm: AppViewModel, state: AppState, id: String, back: () -> Unit) {
    var deleting by remember { mutableStateOf(false) }
    var editing by remember { mutableStateOf(false) }
    val record = state.selectedRecord?.takeIf { it.id == id }
    var label by rememberSaveable(id) { mutableStateOf("") }
    val saving = editing && "record" in state.busy
    Column(Modifier.fillMaxSize()) {
        PageHeader(appString(R.string.common_rewind), back = back, actions = {
            GlassCircleButton(ImpoIcons.RefreshCw, appString(R.string.library_refresh_rewind), { vm.openRecord(id) })
            GlassCircleButton(ImpoIcons.Trash2, appString(R.string.library_delete_rewind), { deleting = true }, enabled = record != null)
        })
        BusyLine("record" in state.busy)
        if (!editing) ErrorNotice(state.errors["record"], { vm.openRecord(id) })
        if (record != null) Column(Modifier.fillMaxWidth().frostedScrollEdges().verticalScroll(rememberScrollState()).padding(start = RewindInset, end = RewindInset, top = 18.dp, bottom = 30.dp), verticalArrangement = Arrangement.spacedBy(RewindGap)) {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(shortDate(record.startedAt), style = MaterialTheme.typography.headlineMedium, modifier = Modifier.semantics { heading() })
                Text(listOfNotNull(rewindClock(record.startedAt), recordingDuration(record.startedAt, record.endedAt)).joinToString(" · "),
                    style = MaterialTheme.typography.bodyMedium, color = Muted)
            }
            FormDivider()
            OriginalRewindLocation(record.location, enabled = "record" !in state.busy) {
                vm.dismissError("record")
                label = record.location?.label.orEmpty()
                editing = true
            }
            EchoSpeakerTranscript(vm, state, record)
            if (record.transcript.isBlank() && record.utterances.isEmpty()) Text(when (record.status) { "transcribed" -> appString(R.string.library_no_speech_was_detected); "failed" -> appString(R.string.library_couldnt_transcribe_this_rewind); "pending" -> appString(R.string.library_queued_for_transcription); else -> appString(R.string.library_transcribing) }, color = Muted)
            record.error?.let { ErrorNotice(it.message) }
        }
    }
    if (editing) RewindPageDialog(appString(R.string.library_location_label), { editing = false }, dismissEnabled = !saving) {
        RewindField(label, { label = it.take(80) }, label = appString(R.string.parity_your_location_label),
            placeholder = appString(R.string.library_home_office_or_another_place), modifier = Modifier.testTag("echo.label.input"), enabled = !saving)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            val home = appString(R.string.common_home)
            val office = appString(R.string.library_office)
            RewindChoiceChip(home, label == home, { if (!saving) label = home })
            RewindChoiceChip(office, label == office, { if (!saving) label = office })
        }
        Text(appString(R.string.library_this_is_your_annotation_device), color = Muted, style = MaterialTheme.typography.bodyLarge.copy(lineHeight = 24.sp))
        ErrorNotice(state.errors["record"])
        PrimaryCapsule(appString(if (saving) R.string.common_saving else R.string.common_save),
            { vm.labelRecord(id, label.trim().ifEmpty { null }) { editing = false } }, Modifier.testTag("echo.label.save"), enabled = !saving)
    }
    if (deleting) ConfirmRemoval(appString(R.string.library_delete_this_rewind_and_its_question), appString(R.string.library_this_rewind_and_its_transcript), { deleting = false }, confirmLabel = appString(R.string.library_delete_rewind)) { deleting = false; vm.deleteRecord(id, back) }
}

@Composable private fun OriginalRewindLocation(location: ai.impo.client.EchoLocationContext?, enabled: Boolean, edit: () -> Unit) {
    val spans = remember(location) {
        buildList<ai.impo.client.EchoLocationSpan> {
            location?.spans.orEmpty().forEach { span ->
                val previous = lastOrNull()
                if (previous != null && previous.district == span.district && previous.city == span.city && previous.country == span.country) {
                    set(lastIndex, previous.copy(to = span.to))
                } else add(span)
            }
        }
    }
    fun place(span: ai.impo.client.EchoLocationSpan, country: Boolean = false) =
        listOfNotNull(span.district, span.city, span.country.takeIf { country }).distinct().joinToString(", ")
    val label = location?.label?.takeIf { it.isNotBlank() }
    val heading = label ?: when {
        spans.map { place(it, country = true) }.distinct().size > 1 -> appString(R.string.parity_multiple_locations)
        spans.isNotEmpty() -> appString(R.string.parity_rewind_near, place(spans.first()))
        else -> null
    }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (heading != null) {
                Icon(ImpoIcons.MapPin, null, Modifier.size(18.dp), tint = QuietIcon)
                Text(heading, Modifier.weight(1f).testTag("echo.detail.location"), style = MaterialTheme.typography.titleMedium)
            } else Spacer(Modifier.weight(1f))
            SecondaryCapsule(appString(when {
                label != null -> R.string.library_edit_label
                heading != null -> R.string.library_add_label
                else -> R.string.library_add_location
            }), edit, Modifier.testTag("echo.label"), enabled = enabled, fill = false)
        }
        if (label != null) Eyebrow(appString(R.string.parity_your_label))
        if (spans.size > 1 || label != null) spans.forEach { span ->
            Text(appString(R.string.parity_rewind_near, place(span, country = true)), style = MaterialTheme.typography.bodyMedium)
            val clocks = listOf(rewindClock(span.from), rewindClock(span.to)).filter { it.isNotBlank() }.distinct()
            if (clocks.isNotEmpty()) Text(clocks.joinToString(" – "), color = Muted, style = MaterialTheme.typography.labelMedium)
        }
    }
}

@Composable fun SourceScreen(vm: AppViewModel, state: AppState, back: () -> Unit) {
    Column(Modifier.fillMaxSize()) {
        PageHeader(appString(R.string.library_original_source), back = back)
        BusyLine("source" in state.busy)
        ErrorNotice(state.errors["source"])
        state.source?.let { source -> Column(Modifier.frostedScrollEdges().verticalScroll(rememberScrollState()).padding(start = RewindInset, end = RewindInset, top = 18.dp, bottom = 30.dp), verticalArrangement = Arrangement.spacedBy(RewindGap)) {
            // iOS source sheet: the h1 title over a muted meta timestamp.
            Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
                Text(source.title, style = MaterialTheme.typography.headlineLarge, color = Ink)
                Text(shortDate(source.occurredAt), color = Muted, style = MaterialTheme.typography.labelMedium)
            }
            SelectionContainer { Text(source.text ?: appString(R.string.library_this_source_is_unavailable_it), style = MaterialTheme.typography.bodyLarge.copy(lineHeight = 26.sp), color = Ink) }
            source.location?.label?.let { Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) { Icon(ImpoIcons.MapPin, null, Modifier.size(16.dp), tint = QuietIcon); Text(it, color = Muted, style = MaterialTheme.typography.bodyMedium) } }
        } }
    }
}

/** The study's confirmation card: what is removed, a destructive capsule, and Keep right below it. */
@Composable internal fun ConfirmRemoval(title: String, detail: String, dismiss: () -> Unit, confirmLabel: String = appString(R.string.common_delete), remove: () -> Unit) {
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
                    TextButton(onClick = dismiss, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) { Text(appString(R.string.common_keep), color = Ink, style = MaterialTheme.typography.labelLarge) }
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

package ai.impo.ui

import ai.impo.appString
import androidx.compose.ui.res.stringResource
import ai.impo.R
import ai.impo.client.StickerCatalog
import ai.impo.client.StickerRules
import ai.impo.client.StickerShelves
import ai.impo.data.StickerPrompt
import ai.impo.data.StickerStore
import android.content.Context
import android.os.PowerManager
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.airbnb.lottie.compose.LottieAnimation
import com.airbnb.lottie.compose.LottieConstants
import com.airbnb.lottie.compose.animateLottieCompositionAsState
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.max

internal val LocalStickerVisible = compositionLocalOf<State<Boolean>?> { null }

internal object StickerLayout {
    val message = 150.dp
    val panelHeight = 300.dp
    val cell = 72.dp
    var keyboard by mutableStateOf(0.dp)
    var panelOpen by mutableStateOf(false)
}

private fun saverMode(context: Context) = (context.getSystemService(Context.POWER_SERVICE) as? PowerManager)?.isPowerSaveMode == true

@OptIn(ExperimentalFoundationApi::class)
@Composable internal fun StickerView(id: String, emoji: String, size: Dp, modifier: Modifier = Modifier, replays: Boolean = false, still: Boolean = false,
    fallback: String? = null, label: String? = null, onLongClick: (() -> Unit)? = null) {
    var composition by remember(id) { mutableStateOf(StickerStore.cached(id)) }
    var failed by remember(id) { mutableStateOf(false) }
    LaunchedEffect(id) {
        if (composition == null) composition = StickerStore.composition(id)
        failed = composition == null
    }
    val context = LocalContext.current
    val once = remember { saverMode(context) }
    var replay by remember { mutableIntStateOf(0) }
    val visible = LocalTabVisible.current && !LocalPageCovered.current && LocalStickerVisible.current?.value != false
    val tap = if (replays && once && composition != null) ({ replay++; Unit }) else null
    val press = when {
        onLongClick != null -> Modifier.combinedClickable(onClickLabel = if (tap != null) stringResource(R.string.stickers_play_again) else null, onLongClickLabel = stringResource(R.string.stickers_message_actions),
            onLongClick = onLongClick, onClick = { tap?.invoke() })
        tap != null -> Modifier.clickable(onClickLabel = stringResource(R.string.stickers_play_again)) { tap() }
        else -> Modifier
    }
    Box(modifier.size(size).then(press).clearAndSetSemantics { contentDescription = label ?: appString(R.string.stickers_1_s_sticker, emoji) }, contentAlignment = Alignment.Center) {
        val shown = composition
        when {
            shown != null -> key(replay) {
                val progress by animateLottieCompositionAsState(shown, isPlaying = !still && visible,
                    iterations = if (once) 1 else LottieConstants.IterateForever)
                LottieAnimation(shown, { if (still) 0f else progress }, Modifier.fillMaxSize())
            }
            failed && fallback != null -> Text(fallback, style = MaterialTheme.typography.labelMedium, color = Muted, textAlign = TextAlign.Center)
            emoji.isEmpty() -> Box(Modifier.fillMaxSize().clip(RoundedCornerShape(16.dp)).background(Sage))
            else -> Text(emoji, fontSize = with(LocalDensity.current) { (size * 0.62f).toSp() }, lineHeight = with(LocalDensity.current) { (size * 0.7f).toSp() })
        }
    }
}

@Composable internal fun StickerReply(label: String, id: String, modifier: Modifier = Modifier, menu: Pair<String, ResponseMessageActions>? = null) {
    val context = LocalContext.current
    val once = saverMode(context)
    val emoji = StickerStore.emoji(id).orEmpty()
    var opened by remember(id) { mutableStateOf(false) }
    var menuOpen by remember(id) { mutableStateOf(false) }
    val open = when {
        menu != null -> modifier.messageMenuAnchor().combinedClickable(role = Role.Button, onLongClick = { menuOpen = true }) { if (!once) opened = true }
        once -> modifier
        else -> modifier.clickable(role = Role.Button) { opened = true }
    }
    StickerView(id, emoji, StickerLayout.message, open, replays = true, fallback = label, label = label)
    if (menuOpen && menu != null) {
        val (text, actions) = menu
        MessageActionsDialog(text, actions.copy(sticker = id), dismiss = { menuOpen = false },
            copy = { copyPlainText(context, plainResponseText(text)) }, select = null, share = { sharePlainText(context, plainResponseText(text)) })
    }
    if (opened && LocalTabVisible.current) Dialog(onDismissRequest = { opened = false }, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.fillMaxSize().testTag("reply.sticker.viewer"), color = Paper) {
            Column(Modifier.fillMaxSize().systemBarsPadding()) {
                TextButton(onClick = { opened = false }) { Text(stringResource(R.string.common_done)) }
                BoxWithConstraints(Modifier.fillMaxWidth().weight(1f).padding(16.dp), contentAlignment = Alignment.Center) {
                    CompositionLocalProvider(LocalStickerVisible provides null) {
                        StickerView(id, emoji, minOf(maxWidth, maxHeight), fallback = label, label = label)
                    }
                }
                val saved by StickerStore.saved.collectAsState()
                if (saved.none { it.id == id }) TextButton(onClick = { opened = false; StickerStore.add(id) },
                    modifier = Modifier.align(Alignment.CenterHorizontally).padding(bottom = 16.dp).testTag("reply.sticker.add")) {
                    Text(stringResource(R.string.stickers_add), color = Ink)
                }
            }
        }
    }
}

@Composable internal fun StickerToggle(open: Boolean, tag: String, onClick: () -> Unit) {
    val haptics = rememberHaptics()
    IconButton(onClick = { haptics.action(); onClick() }, modifier = Modifier.size(44.dp).testTag(tag)) {
        Icon(if (open) ImpoIcons.Keyboard else ImpoIcons.Smile, if (open) stringResource(R.string.stickers_show_keyboard) else stringResource(R.string.stickers_stickers), Modifier.size(22.dp), tint = QuietIcon)
    }
}

@Composable internal fun StickerPanel(account: String?, tag: String, onSend: (StickerCatalog.Sticker) -> Boolean, choosing: Boolean = false) {
    val catalog by StickerStore.catalog.collectAsState()
    val failed by StickerStore.catalogFailed.collectAsState()
    val saved by StickerStore.saved.collectAsState()
    val limit by StickerStore.limit.collectAsState()
    val scope = rememberCoroutineScope()
    var recent by remember { mutableStateOf(StickerStore.recent(account)) }
    LaunchedEffect(Unit) {
        launch { StickerStore.loadSaved() }
        StickerStore.loadCatalog()
    }
    val height = StickerLayout.keyboard.takeIf { it >= 240.dp }?.coerceAtMost(420.dp) ?: StickerLayout.panelHeight
    Surface(Modifier.fillMaxWidth().padding(horizontal = 18.dp).padding(bottom = 10.dp).height(height).testTag(tag),
        shape = RoundedCornerShape(16.dp), color = RaisedPaper, border = BorderStroke(1.dp, Border)) {
        val shown = catalog
        when {
            shown != null -> StickerGrid(shown, recent, saved, limit, tag, onSend, choosing) { id ->
                scope.launch { if (StickerStore.remove(listOf(id))) recent = recent - id }
            }
            failed -> Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
                Text(stringResource(R.string.stickers_stickers_couldnt_load), style = MaterialTheme.typography.labelMedium, color = Muted)
                TextButton(onClick = { scope.launch { StickerStore.loadCatalog(force = true) } }, modifier = Modifier.testTag("$tag.retry")) { Text(stringResource(R.string.common_try_again), color = Ink) }
            }
            else -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { ImpoLoadingIndicator(Modifier.size(28.dp), stringResource(R.string.stickers_loading_stickers)) }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable private fun StickerGrid(catalog: StickerCatalog, recent: List<String>, saved: List<StickerCatalog.Sticker>, limit: Int, tag: String,
    onSend: (StickerCatalog.Sticker) -> Boolean, choosing: Boolean, remove: (String) -> Unit) {
    val recentTitle = stringResource(R.string.stickers_recent)
    val savedTitle = stringResource(R.string.stickers_my_stickers)
    val shelves = remember(catalog, recent, saved, choosing, recentTitle, savedTitle) {
        if (choosing) StickerShelves.choosing(catalog, saved, savedTitle)
        else StickerShelves.of(catalog, recent, saved, recentTitle, savedTitle)
    }
    val grid = rememberLazyGridState()
    val tabs = rememberLazyListState()
    val scope = rememberCoroutineScope()
    val haptics = rememberHaptics()
    var jump by remember { mutableStateOf<String?>(null) }
    val following by remember(shelves) { derivedStateOf { shelves.shelfAt(grid.firstVisibleItemIndex) } }
    val selected = jump ?: following ?: shelves.shelves.firstOrNull()?.id
    LaunchedEffect(selected, shelves) {
        val index = shelves.shelves.indexOfFirst { it.id == selected }
        if (index >= 0) tabs.animateScrollToItem(max(0, index - 2))
    }
    Column(Modifier.fillMaxSize()) {
        LazyRow(Modifier.fillMaxWidth().height(48.dp).testTag("$tag.tabs"), state = tabs, contentPadding = PaddingValues(horizontal = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(2.dp), verticalAlignment = Alignment.CenterVertically) {
            itemsIndexed(shelves.shelves, key = { _, shelf -> shelf.id }) { _, shelf ->
                val isSelected = selected == shelf.id
                Box(Modifier.size(40.dp).clip(RoundedCornerShape(10.dp)).background(if (isSelected) Sage else androidx.compose.ui.graphics.Color.Transparent)
                    .clickable(role = Role.Tab) {
                        val target = shelves.titleIndex(shelf.id) ?: return@clickable
                        jump = shelf.id
                        scope.launch {
                            try {
                                if (abs(target - grid.firstVisibleItemIndex) > 60) grid.scrollToItem(target) else grid.animateScrollToItem(target)
                            } finally { jump = null }
                        }
                    }
                    .semantics { contentDescription = shelf.title; this.selected = isSelected }
                    .testTag("$tag.tab.${shelf.id}"), contentAlignment = Alignment.Center) {
                    when (shelf.id) {
                        StickerShelves.RECENT -> Icon(ImpoIcons.Clock, null, Modifier.size(20.dp), tint = QuietIcon)
                        StickerShelves.MADE -> Icon(ImpoIcons.Sparkles, null, Modifier.size(20.dp), tint = QuietIcon)
                        else -> shelf.stickers.firstOrNull()?.let { StickerView(it.id, it.emoji, 32.dp, still = true, label = shelf.title) }
                    }
                }
            }
        }
        HorizontalDivider(color = Border)
        BoxWithConstraints(Modifier.fillMaxSize()) {
            val columns = max(5, ((maxWidth - 16.dp) / StickerLayout.cell).toInt())
            val cell = max(44f, ((maxWidth - 16.dp) / columns).value).dp
            LazyVerticalGrid(GridCells.Fixed(columns), Modifier.fillMaxSize().testTag("$tag.grid"), state = grid,
                contentPadding = PaddingValues(horizontal = 8.dp)) {
                for (shelf in shelves.shelves) {
                    item(key = "title|${shelf.id}", span = { GridItemSpan(maxLineSpan) }, contentType = "title") {
                        Column(Modifier.fillMaxWidth().padding(start = 6.dp, end = 6.dp, top = 10.dp, bottom = 4.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(shelf.title, style = MaterialTheme.typography.labelMedium, color = Muted, modifier = Modifier.weight(1f))
                                if (shelf.id == StickerShelves.MADE && !choosing) {
                                    Text("${saved.size} / $limit", style = MaterialTheme.typography.labelMedium, color = ChatTertiary, modifier = Modifier.testTag("$tag.count"))
                                    TextButton(onClick = StickerStore::manage, modifier = Modifier.heightIn(min = 32.dp).testTag("$tag.manage"),
                                        contentPadding = PaddingValues(horizontal = 8.dp)) {
                                        Text(stringResource(R.string.stickers_manage), style = MaterialTheme.typography.labelMedium, color = Ink)
                                    }
                                }
                            }
                            if (shelf.id == StickerShelves.MADE && shelf.stickers.isEmpty()) Text(stringResource(R.string.stickers_empty_saved),
                                style = MaterialTheme.typography.labelMedium, color = ChatTertiary, modifier = Modifier.testTag("$tag.made.empty"))
                        }
                    }
                    items(shelf.stickers.size, key = { "${shelf.id}|${shelf.stickers[it].id}" }, contentType = { "sticker" }) { position ->
                        val sticker = shelf.stickers[position]
                        var menu by remember { mutableStateOf(false) }
                        val isMade = shelf.id == StickerShelves.MADE
                        val label = if (StickerRules.isMade(sticker.id)) sticker.name else appString(R.string.stickers_1_s_sticker, sticker.emoji)
                        Box(Modifier.size(cell).combinedClickable(role = Role.Button, onClickLabel = stringResource(R.string.common_send),
                            onLongClick = if (!choosing) ({ menu = true }) else null, onLongClickLabel = if (!choosing) stringResource(R.string.stickers_more) else null) {
                            if (onSend(sticker)) haptics.action()
                        }.semantics(mergeDescendants = true) { role = Role.Button }.testTag("$tag.sticker.${sticker.id}"), contentAlignment = Alignment.Center) {
                            val cellKey = "${shelf.id}|${sticker.id}"
                            val visible = remember(grid, cellKey) { derivedStateOf { grid.layoutInfo.visibleItemsInfo.any { it.key == cellKey } } }
                            CompositionLocalProvider(LocalStickerVisible provides visible) {
                                StickerView(sticker.id, sticker.emoji, cell - 10.dp, label = label)
                            }
                            if (!choosing) DropdownMenu(menu && LocalTabVisible.current, { menu = false }) {
                                if (isMade) DropdownMenuItem(text = { Text(stringResource(R.string.common_remove), color = LocalImpoColors.current.destructive) },
                                    leadingIcon = { Icon(ImpoIcons.Trash2, null, tint = LocalImpoColors.current.destructive) },
                                    onClick = { menu = false; remove(sticker.id) }, modifier = Modifier.testTag("$tag.remove"))
                                else StickerAddItem(sticker.id, "$tag.add") { menu = false }
                            }
                        }
                    }
                }
                item(key = "credit", span = { GridItemSpan(maxLineSpan) }) {
                    Text(catalog.credit, fontSize = 11.sp, lineHeight = 14.sp, color = ChatTertiary,
                        modifier = Modifier.fillMaxWidth().padding(start = 6.dp, end = 6.dp, top = 12.dp, bottom = 16.dp).testTag("$tag.credit"))
                }
            }
        }
    }
}

@Composable internal fun StickerAddItem(id: String, tag: String, close: () -> Unit) {
    val saved by StickerStore.saved.collectAsState()
    if (saved.any { it.id == id }) DropdownMenuItem(text = { Text(stringResource(R.string.stickers_in_my_stickers)) }, leadingIcon = { Icon(ImpoIcons.Check, null) },
        onClick = close, enabled = false, modifier = Modifier.testTag(tag))
    else DropdownMenuItem(text = { Text(stringResource(R.string.stickers_add)) }, leadingIcon = { Icon(ImpoIcons.Plus, null) },
        onClick = { close(); StickerStore.add(id) }, modifier = Modifier.testTag(tag))
}

@Composable internal fun StickerPrompts() {
    val haptics = rememberHaptics()
    LaunchedEffect(haptics) { StickerStore.added.collect { haptics.action() } }
    val prompt by StickerStore.prompt.collectAsState()
    val limit by StickerStore.limit.collectAsState()
    when (prompt) {
        StickerPrompt.Full -> AlertDialog(onDismissRequest = StickerStore::dismissPrompt,
            text = { Text(stringResource(R.string.stickers_full, limit)) },
            confirmButton = { TextButton(onClick = StickerStore::manage, modifier = Modifier.testTag("stickers.full.manage")) { Text(stringResource(R.string.stickers_manage)) } },
            dismissButton = { TextButton(onClick = StickerStore::dismissPrompt) { Text(stringResource(R.string.common_cancel)) } })
        StickerPrompt.Manage -> StickerManager(StickerStore::dismissPrompt)
        null -> Unit
    }
}

@Composable private fun StickerManager(close: () -> Unit) {
    val saved by StickerStore.saved.collectAsState()
    val limit by StickerStore.limit.collectAsState()
    val scope = rememberCoroutineScope()
    val haptics = rememberHaptics()
    var selected by remember { mutableStateOf(setOf<String>()) }
    var removing by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { StickerStore.loadSaved() }
    Dialog(onDismissRequest = close, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.fillMaxSize().testTag("stickers.manage"), color = Paper) {
            Column(Modifier.fillMaxSize().systemBarsPadding()) {
                Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text("${saved.size} / $limit", style = MaterialTheme.typography.labelMedium, color = Muted,
                        modifier = Modifier.padding(start = 8.dp).weight(1f).testTag("stickers.manage.count"))
                    Text(stringResource(R.string.stickers_my_stickers), style = MaterialTheme.typography.titleMedium, color = Ink)
                    Box(Modifier.weight(1f), contentAlignment = Alignment.CenterEnd) {
                        TextButton(onClick = close, modifier = Modifier.testTag("stickers.manage.done")) { Text(stringResource(R.string.common_done), color = Ink) }
                    }
                }
                if (saved.isEmpty()) Text(stringResource(R.string.stickers_empty_saved), style = MaterialTheme.typography.bodyMedium, color = Muted,
                    textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth().padding(24.dp))
                LazyVerticalGrid(GridCells.Adaptive(76.dp), Modifier.fillMaxWidth().weight(1f), contentPadding = PaddingValues(12.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(saved.size, key = { saved[it].id }) { position ->
                        val sticker = saved[position]
                        val on = sticker.id in selected
                        Box(Modifier.clip(RoundedCornerShape(16.dp)).background(if (on) Sage else androidx.compose.ui.graphics.Color.Transparent)
                            .clickable(role = Role.Checkbox) { selected = if (on) selected - sticker.id else selected + sticker.id; haptics.tap() }
                            .semantics { this.selected = on }.padding(6.dp).testTag("stickers.manage.${sticker.id}"), contentAlignment = Alignment.Center) {
                            StickerView(sticker.id, sticker.emoji, 64.dp, still = true, label = if (StickerRules.isMade(sticker.id)) sticker.name else null)
                            Box(Modifier.align(Alignment.TopEnd).size(18.dp)) {
                                if (on) Icon(ImpoIcons.CircleCheck, null, Modifier.fillMaxSize(), tint = Ink)
                                else Icon(ImpoIcons.Circle, null, Modifier.fillMaxSize(), tint = ChatTertiary)
                            }
                        }
                    }
                }
                HorizontalDivider(color = Border)
                TextButton(onClick = {
                    removing = true
                    scope.launch {
                        try { StickerStore.remove(selected) } finally {
                            selected = selected.filter { id -> StickerStore.saved.value.any { it.id == id } }.toSet()
                            removing = false
                        }
                    }
                }, enabled = selected.isNotEmpty() && !removing, modifier = Modifier.fillMaxWidth().padding(8.dp).testTag("stickers.manage.remove")) {
                    Text(stringResource(R.string.stickers_remove_count, selected.size), color = if (selected.isEmpty()) Muted else MaterialTheme.colorScheme.error)
                }
            }
        }
    }
}

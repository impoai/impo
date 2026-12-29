package ai.impo.minigames

import ai.impo.FamilyText
import ai.impo.R
import ai.impo.appString
import ai.impo.client.MiniGameLink
import ai.impo.client.ToymixHistory
import ai.impo.client.ToymixShare
import ai.impo.client.sameCircle
import ai.impo.data.AppState
import ai.impo.data.AppViewModel
import ai.impo.ui.*
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable internal fun ToymixPage(vm: AppViewModel, state: AppState) {
    val account = state.account ?: return
    val owner = account.context?.ownerId ?: return
    val group = state.spaceName ?: FamilyText.family
    val scope = account.contextScope
    val sync by vm.messageSyncState.collectAsStateWithLifecycle()
    val space = sync.space(owner)?.takeIf { it.kind == "family" && sync.ready && !sync.unsupported }
    val legacy = sync.unsupported
    val legacyRows = if (legacy) state.chat?.state?.collectAsStateWithLifecycle()?.value?.messages else null
    key(scope, space?.membershipId, space?.conversationId, legacy, space != null) {
        val access = rememberMiniGameChat(state, group)
        var history by remember { mutableStateOf(ToymixHistory()) }
        var retry by remember { mutableIntStateOf(0) }
        var loaded by remember { mutableStateOf(false) }
        var failed by remember { mutableStateOf(false) }
        var withoutGames by remember { mutableIntStateOf(0) }
        val uri = LocalUriHandler.current
        val coroutine = rememberCoroutineScope()
        var refreshing by remember { mutableStateOf(false) }
        fun current(): Boolean {
            val latest = vm.messageSyncState.value
            return vm.state.value.account?.contextScope == scope &&
                (if (legacy) latest.unsupported else space != null && space.sameCircle(latest.space(owner)))
        }
        suspend fun read(earlier: Boolean) {
            val gap = if (earlier) history.gap ?: return else null
            try {
                val next = vm.circleGames(scope, space, legacy, gap)
                if (!current()) return
                if (gap != null) withoutGames++
                if (gap != null && gap == next.gap) { failed = true; return }
                if (next.games.size > history.games.size) withoutGames = 0
                history = next
                loaded = true
                failed = false
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { if (current()) failed = true }
        }
        fun refresh() {
            if (refreshing) return
            refreshing = true
            coroutine.launch {
                try {
                    vm.syncMessages()?.join()
                    withoutGames = 0
                    retry++
                } finally { refreshing = false }
            }
        }
        VisibleLaunchedEffect(sync.revision, sync.failure, sync.ready, state.hiddenMessages, legacyRows, retry) {
            if (legacy || space != null) read(false)
            else {
                failed = sync.failure != null
                loaded = sync.ready
                history = ToymixHistory()
            }
        }
        Column(Modifier.fillMaxSize().testTag("group.toymix")) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp).heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(R.string.circle_toymix), Modifier.weight(1f), style = MaterialTheme.typography.titleLarge, color = Ink,
                    fontWeight = FontWeight.SemiBold)
            }
            if (state.groupWaiting) GroupWorkNotice(Modifier.padding(horizontal = 16.dp, vertical = 8.dp))
            androidx.compose.material3.pulltorefresh.PullToRefreshBox(refreshing, ::refresh, Modifier.weight(1f)) {
                LazyColumn(Modifier.fillMaxSize().frostedScrollEdges(top = 8.dp), contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp)) {
                    itemsIndexed(history.games, key = { _, game -> game.id }) { index, game ->
                        val end = history.games.lastIndex
                        val radius = 22.dp
                        val top = if (index == 0) radius else 0.dp
                        val bottom = if (index == end) radius else 0.dp
                        Column(Modifier.clip(RoundedCornerShape(top, top, bottom, bottom)).background(LocalImpoColors.current.card)) {
                            ToymixRow(game, group, access) {
                                if (!current() || game.messageId in vm.state.value.hiddenMessages) return@ToymixRow
                                val link = game.link
                                val page = game.page
                                if (link != null) access?.open?.invoke(link, game.messageId)
                                else if (page != null) access?.open(page) ?: uri.openUri(page.url)
                            }
                            if (index < end) HorizontalDivider(Modifier.padding(start = 80.dp, end = 12.dp), color = Border, thickness = .5.dp)
                        }
                    }
                    item(key = "toymix.footer") {
                        Column(Modifier.fillMaxWidth().padding(20.dp), horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(12.dp)) {
                            when {
                                failed -> {
                                    Text(stringResource(R.string.circle_game_error), style = MaterialTheme.typography.bodyMedium, color = Muted)
                                    SecondaryCapsule(stringResource(R.string.common_try_again), ::refresh, fill = false)
                                }
                                history.gap != null && withoutGames >= 5 ->
                                    SecondaryCapsule(stringResource(R.string.circle_older), { withoutGames = 0 })
                                history.gap != null -> {
                                    ImpoLoadingIndicator(Modifier.size(22.dp), stringResource(R.string.circle_game_loading))
                                    VisibleLaunchedEffect(history.gap) { read(true) }
                                }
                                !loaded -> ImpoLoadingIndicator(Modifier.size(28.dp))
                                history.games.isEmpty() -> {
                                    ToymixMark(60.dp)
                                    Text(stringResource(R.string.circle_none), style = MaterialTheme.typography.titleMedium, color = Ink, textAlign = TextAlign.Center)
                                    Text(stringResource(R.string.circle_share), style = MaterialTheme.typography.bodyMedium, color = Muted, textAlign = TextAlign.Center)
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable private fun ToymixRow(game: ToymixShare, group: String, access: MiniGameChatAccess?, open: () -> Unit) {
    val link = game.link
    val card = access?.cards?.card(game.id)
    val playsHere = link != null || game.page?.let { access?.playsHere(it) } == true
    if (access != null) WatchToymixCards(access.cards, remember(game.id) { listOf(game.id) })
    val title = card?.title ?: game.title ?: when {
        game.id == "five" -> stringResource(R.string.circle_five)
        game.id == "sketch" -> stringResource(R.string.circle_draw)
        game.id.startsWith("u-") -> stringResource(R.string.circle_toymix)
        else -> game.id.split('-').joinToString(" ") { it.replaceFirstChar(Char::uppercase) }
    }
    val enabled = link == null || access?.chat?.canOpen(link, game.messageId) == true
    val action = link?.actions()
    val detail = when {
        !enabled -> stringResource(R.string.circle_unavailable)
        link == null || action == null -> null
        link.kind == MiniGameLink.Kind.Score -> appString(action.second)
        else -> appString(action.second, group)
    }
    val label = stringResource(action?.first ?: if (playsHere) R.string.mini_game_play_now else R.string.circle_game_open)
    var unavailable by remember(game.messageId) { mutableStateOf(false) }
    Row(Modifier.fillMaxWidth().clickable(enabled, onClickLabel = label, role = Role.Button) {
        try { open() } catch (_: Exception) { unavailable = true }
    }.padding(12.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        if (card != null) ToymixCover(card, 54.dp, 14.dp) else ToymixMark(54.dp)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium, color = Ink, maxLines = 2, overflow = TextOverflow.Ellipsis)
            if (detail != null) Text(detail, style = MaterialTheme.typography.bodySmall, color = Muted)
            if (enabled) Text(if (unavailable) stringResource(R.string.mini_game_open_failed) else label, style = MaterialTheme.typography.labelLarge, color = Forest)
        }
        if (enabled) Box(Modifier.size(38.dp).background(Forest.copy(alpha = .1f), CircleShape), contentAlignment = Alignment.Center) {
            Icon(if (playsHere) ImpoIcons.Play else ImpoIcons.ArrowUpRight, null, Modifier.size(19.dp), tint = Forest)
        }
    }
}

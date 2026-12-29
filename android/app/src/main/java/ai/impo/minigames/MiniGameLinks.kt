package ai.impo.minigames

import ai.impo.AppLocale
import ai.impo.ImpoApplication
import ai.impo.R
import ai.impo.appString
import ai.impo.client.GameRuntimeUpdate
import ai.impo.client.ImpoClient
import ai.impo.client.MiniGame
import ai.impo.client.MiniGameCatalogException
import ai.impo.client.MiniGameFailure
import ai.impo.client.MiniGameStore
import ai.impo.client.PlayableMiniGame
import ai.impo.client.miniGameDiagnostic
import ai.impo.ui.ImpoIcons
import ai.impo.ui.ImpoLoadingIndicator
import ai.impo.ui.Ink
import ai.impo.ui.LocalImpoColors
import ai.impo.ui.MessageActionsDialog
import ai.impo.ui.Muted
import ai.impo.ui.Paper
import ai.impo.ui.ResponseMessageActions
import ai.impo.ui.copyPlainText
import ai.impo.ui.messageMenuAnchor
import ai.impo.ui.openWeb
import ai.impo.ui.plainResponseText
import ai.impo.ui.sharePlainText
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonElement

@OptIn(ExperimentalFoundationApi::class)
@Composable internal fun MiniGameLinkCard(label: String, id: String, version: Int, menu: Pair<String, ResponseMessageActions>? = null) {
    val context = LocalContext.current
    val colors = LocalImpoColors.current
    val scope = rememberCoroutineScope()
    var loading by remember(id, version) { mutableStateOf(false) }
    var unavailable by remember(id, version) { mutableStateOf(false) }
    var menuOpen by remember(id, version) { mutableStateOf(false) }
    fun play() {
        val app = context.applicationContext as? ImpoApplication
        val account = app?.auth?.state?.value?.account
        if (loading || account == null) return
        loading = true
        unavailable = false
        scope.launch {
            try {
                val playable = MiniGameHub.store(context, account).open(id, version)
                if (playable.game.multiplayer) unavailable = true
                else {
                    MiniGameHub.hand(playable)
                    context.startActivity(MiniGameLinkRequest.intent(context, account, id, version))
                }
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                unavailable = true
            } finally {
                loading = false
            }
        }
    }
    val shape = RoundedCornerShape(21.dp)
    val state = if (loading) appString(R.string.mini_game_downloading) else if (unavailable) appString(R.string.mini_game_unavailable) else ""
    Row(Modifier.padding(vertical = 6.dp).widthIn(max = 292.dp).clip(shape).background(colors.raisedPaper).border(1.dp, colors.forest.copy(alpha = 0.16f), shape)
        .then(if (menu != null) Modifier.messageMenuAnchor() else Modifier)
        .combinedClickable(enabled = !loading, role = Role.Button, onClickLabel = appString(R.string.mini_game_play), onClick = ::play,
            onLongClick = if (menu != null) ({ menuOpen = true }) else null)
        .semantics(mergeDescendants = true) { stateDescription = state }.padding(12.dp).testTag("reply.game.$id.$version"),
        verticalAlignment = Alignment.Top, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        GamePlainCover(58.dp, 15.dp)
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(label, style = MaterialTheme.typography.bodyLarge, color = Ink)
            if (loading) Row(Modifier.padding(vertical = 5.dp).testTag("reply.game.loading"), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                ImpoLoadingIndicator(Modifier.size(22.dp), appString(R.string.mini_game_downloading))
                Text(appString(R.string.mini_game_downloading), style = MaterialTheme.typography.bodySmall, color = Muted)
            }
            else Row(Modifier.clip(CircleShape).background(colors.forest).padding(horizontal = 12.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                Icon(ImpoIcons.Play, null, Modifier.size(14.dp), tint = colors.onForest)
                Text(appString(R.string.mini_game_play), style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.SemiBold), color = colors.onForest)
            }
            if (unavailable) Text(appString(R.string.mini_game_unavailable), Modifier.testTag("reply.game.unavailable"),
                style = MaterialTheme.typography.bodySmall, color = Muted)
        }
    }
    if (menuOpen && menu != null) {
        val (text, actions) = menu
        MessageActionsDialog(text, actions, dismiss = { menuOpen = false }, copy = { copyPlainText(context, plainResponseText(text)) }, select = null,
            share = { sharePlainText(context, plainResponseText(text)) })
    }
}

@Composable internal fun MiniGameLinkStage(request: MiniGameLinkRequest, store: MiniGameStore, storageScope: MiniGameSaveScope, close: () -> Unit,
    gameAI: GameAI, agent: suspend (String) -> JsonElement) {
    val context = LocalContext.current
    val language = remember { MiniGame.language(AppLocale.catalog.locale) }
    var playing by remember { mutableStateOf(request.version?.let { MiniGameHub.take(request.id, it) }?.takeIf { !it.game.multiplayer }) }
    var attempt by remember { mutableIntStateOf(0) }
    var round by remember { mutableIntStateOf(0) }
    var score by remember { mutableStateOf<Int?>(null) }
    var failure by remember { mutableStateOf<String?>(null) }
    var gone by remember { mutableStateOf(false) }

    fun open() {
        playing = null
        score = null
        failure = null
        attempt++
    }

    LaunchedEffect(attempt) {
        if (playing != null) return@LaunchedEffect
        try {
            val loaded = store.open(request.id, request.version)
            if (loaded.game.multiplayer || request.page != null && loaded.game.user) throw MiniGameCatalogException(MiniGameFailure.Missing)
            round++
            playing = loaded
        } catch (error: CancellationException) {
            throw error
        } catch (_: GameRuntimeUpdate) {
            gone = true
            failure = appString(R.string.rich_response_link_needs_update)
        } catch (error: Exception) {
            gone = (error as? MiniGameCatalogException)?.failure == MiniGameFailure.Missing
            if (gone && request.page != null) {
                (context.applicationContext as? ImpoApplication)?.auth?.state?.value?.account?.let { MiniGameHub.cards(context, it).forget(request.id) }
                if (runCatching { openWeb(context, request.page) }.isSuccess) return@LaunchedEffect close()
            }
            failure = if (gone) appString(R.string.mini_game_unavailable) else miniGameDiagnostic(error)
        }
    }
    BackHandler(onBack = close)

    val current = playing
    val error = failure
    Box(Modifier.fillMaxSize().background(if (current == null) Paper else Color.Black)) {
        when {
            error != null -> MiniGameFailureNote(appString(R.string.mini_game_open_failed), error, retry = if (gone) null else ::open, close = close,
                page = request.page?.let { page -> { runCatching { openWeb(context, page) } } })
            current == null -> MiniGameOpening(null)
            else -> key(round) {
                HideSystemBars()
                MiniGameStage(current, language, storageScope, finish = { score = it }, exit = close, fail = { code ->
                    playing = null
                    gone = false
                    failure = code
                }, gameAI = gameAI, agent = agent)
                val finished = score
                if (finished != null) MiniGameFinish(current.game, language, finished, "", null, canSend = false, source = null, leave = close, again = {
                    if (current.game.user) open()
                    else {
                        score = null
                        round++
                    }
                })
                else MiniGameCloseButton(appString(R.string.common_close), close, Modifier.align(Alignment.TopEnd).testTag("miniGames.close"))
            }
        }
    }
}

@Composable internal fun MiniGameMomentStage(request: MiniGameMomentRequest, store: MiniGameStore, storageScope: MiniGameSaveScope, close: () -> Unit,
    gameAI: GameAI, agent: suspend (String) -> JsonElement, client: (String) -> ImpoClient) {
    val language = remember { MiniGame.language(AppLocale.catalog.locale) }
    val share = remember(request) { MiniGameMomentShare(request.moment, request.groups, client) }
    var playing by remember { mutableStateOf<PlayableMiniGame?>(null) }
    var attempt by remember { mutableIntStateOf(0) }
    var round by remember { mutableIntStateOf(0) }
    var score by remember { mutableStateOf<Int?>(null) }
    var failure by remember { mutableStateOf<String?>(null) }
    var gone by remember { mutableStateOf(false) }

    fun open() {
        playing = null
        score = null
        failure = null
        attempt++
    }

    LaunchedEffect(attempt) {
        try {
            val loaded = store.open(request.game)
            if (loaded.game.multiplayer || loaded.game.user || loaded.game.id != request.game) throw MiniGameCatalogException(MiniGameFailure.Missing)
            round++
            playing = loaded
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            gone = (error as? MiniGameCatalogException)?.failure == MiniGameFailure.Missing
            failure = if (gone) appString(R.string.mini_game_unavailable) else miniGameDiagnostic(error)
        }
    }
    BackHandler(onBack = close)

    val current = playing
    val error = failure
    Box(Modifier.fillMaxSize().background(if (current == null) Paper else Color.Black).testTag("miniGames.moment")) {
        when {
            error != null -> MiniGameFailureNote(appString(R.string.mini_game_open_failed), error, retry = if (gone) null else ::open, close = close)
            current == null -> MiniGameOpening(null)
            else -> key(round) {
                HideSystemBars()
                MiniGameStage(current, language, storageScope, finish = { score = it }, exit = close, fail = { code ->
                    playing = null
                    gone = false
                    failure = code
                }, gameAI = gameAI, agent = agent)
                val finished = score
                if (finished != null) MiniGameFinish(current.game, language, finished, "", null, canSend = false, source = null, leave = close, again = {
                    score = null
                    round++
                }, moment = share)
                else MiniGameCloseButton(appString(R.string.common_close), close, Modifier.align(Alignment.TopEnd).testTag("miniGames.close"))
            }
        }
    }
}

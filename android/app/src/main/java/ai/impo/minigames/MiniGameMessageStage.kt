package ai.impo.minigames

import ai.impo.AppLocale
import ai.impo.R
import ai.impo.appString
import ai.impo.client.ApiException
import ai.impo.client.GameRuntimeUpdate
import ai.impo.client.IMPO_GAME_HOST
import ai.impo.client.ImpoClient
import ai.impo.client.MiniGame
import ai.impo.client.MiniGameRoomEnd
import ai.impo.client.MiniGameRoomSession
import ai.impo.client.PlayableMiniGame
import ai.impo.client.ToymixCard
import ai.impo.client.miniGameAI
import ai.impo.client.miniGameModel
import ai.impo.client.miniGameAgent
import ai.impo.client.miniGameDiagnostic
import ai.impo.client.miniGameMessagePack
import ai.impo.client.miniGameRoom
import ai.impo.ui.Border
import ai.impo.ui.ImpoIcons
import ai.impo.ui.ImpoLoadingIndicator
import ai.impo.ui.Ink
import ai.impo.ui.LocalImpoColors
import ai.impo.ui.Muted
import ai.impo.ui.PageHeader
import ai.impo.ui.Paper
import ai.impo.ui.SecondaryCapsule
import android.graphics.BitmapFactory
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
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
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import java.util.UUID

@Composable internal fun MiniGameMessageStage(request: MiniGameRequest, client: ImpoClient, cards: ToymixCards, storageScope: MiniGameSaveScope,
    background: CoroutineScope, close: () -> Unit) {
    val context = LocalContext.current
    val launch = request.launch
    val language = remember { MiniGame.language(AppLocale.catalog.locale) }
    var problem by remember { mutableStateOf<String?>(null) }
    var playing by remember { mutableStateOf<PlayableMiniGame?>(null) }
    var score by remember { mutableStateOf<Int?>(null) }
    var round by remember { mutableIntStateOf(0) }
    var loading by remember { mutableStateOf(false) }
    var closed by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()

    fun fail(message: String, ended: Boolean = false) {
        if (ended) {
            closed = true
            MiniGameHub.chat.expire(launch.messageId)
        }
        problem = message
    }

    fun needUpdate() {
        closed = true
        MiniGameHub.chat.requireUpdate(launch.messageId)
        problem = appString(R.string.rich_response_link_needs_update)
    }

    suspend fun load() {
        if (playing != null || loading || closed) return
        loading = true
        problem = null
        try {
            val loaded = client.miniGameMessagePack(launch.link, launch.messageId, IMPO_GAME_HOST) ?: return needUpdate()
            score = null
            round++
            playing = loaded
        } catch (error: CancellationException) {
            throw error
        } catch (_: GameRuntimeUpdate) {
            needUpdate()
        } catch (error: ApiException) {
            fail(error.message, ended = error.statusCode == 410)
        } catch (error: Exception) {
            problem = miniGameDiagnostic(error)
        } finally {
            loading = false
        }
    }

    LaunchedEffect(Unit) { load() }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    DisposableEffect(lifecycle) {
        var started = false
        val observer = LifecycleEventObserver { _, event ->
            if (event != Lifecycle.Event.ON_START) return@LifecycleEventObserver
            if (started && playing == null) scope.launch { load() }
            started = true
        }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }
    BackHandler(onBack = close)

    Box(Modifier.fillMaxSize().background(Paper)) {
        val current = playing
        if (current == null) {
            Column(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing)) {
                PageHeader(appString(R.string.mini_games_title), back = close, space = request.group) {}
                val error = problem
                if (error != null) MiniGameFailureNote(appString(R.string.mini_game_open_failed), error,
                    retry = if (closed) null else ({ scope.launch { load() } }), close = close)
                else MiniGameOpening(cards.card(launch.link.game))
            }
        } else key(round) {
            val roomSession = remember(current) {
                if (!current.game.multiplayer) null else {
                    val device = MiniGameHub.installation(context)
                    val session = UUID.randomUUID()
                    MiniGameRoomSession(scope, background, invited = true,
                        send = { command -> client.miniGameRoom(current.game.id, device, session, command, share = true, source = launch.messageId) },
                        end = { ending, message ->
                            playing = null
                            if (ending == MiniGameRoomEnd.Revoked) close() else fail(message, ended = ending == MiniGameRoomEnd.Ended)
                        })
                }
            }
            DisposableEffect(roomSession) { onDispose { roomSession?.stop() } }
            HideSystemBars()
            val room = current.game.multiplayer
            Box(Modifier.fillMaxSize().background(if (room) MiniGameRoomBackground else Color.Black)) {
                MiniGameStage(current, language, storageScope, finish = { score = it }, exit = close, fail = { code ->
                    playing = null
                    fail(code)
                }, modifier = if (room) Modifier.windowInsetsPadding(WindowInsets.safeDrawing).padding(top = 48.dp) else Modifier,
                    turns = roomSession?.let { session -> { input, reply -> session.turn(input, reply) } },
                    gameAI = GameAI(client::miniGameAI, client::miniGameModel), agent = { game -> client.miniGameAgent(game, source = launch.messageId) })
                val finished = score
                if (finished != null) MiniGameFinish(current.game, language, finished, request.group, client, canSend = !room,
                    source = launch.messageId, leave = close, again = {
                        score = null
                        round++
                    })
                else MiniGameCloseButton(appString(R.string.common_close), close, Modifier.align(Alignment.TopEnd).testTag("miniGames.close"))
            }
        }
    }
}

@Composable internal fun MiniGameFailureNote(title: String, detail: String, retry: (() -> Unit)?, close: (() -> Unit)?, page: (() -> Unit)? = null) {
    Column(Modifier.fillMaxSize().padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterVertically)) {
        Icon(ImpoIcons.CircleAlert, null, Modifier.size(31.dp), tint = Ink)
        Text(title, style = MaterialTheme.typography.titleMedium, color = Ink, textAlign = TextAlign.Center)
        Text(detail, style = MaterialTheme.typography.bodyMedium, color = Muted, textAlign = TextAlign.Center, modifier = Modifier.testTag("miniGames.error"))
        if (retry != null) SecondaryCapsule(appString(R.string.common_try_again), retry, Modifier.widthIn(max = 280.dp), fill = false)
        if (page != null) SecondaryCapsule(appString(R.string.circle_game_open), page, Modifier.widthIn(max = 280.dp), fill = false)
        if (close != null) SecondaryCapsule(appString(R.string.common_close), close, Modifier.widthIn(max = 280.dp), fill = false)
    }
}

@Composable internal fun MiniGameOpening(card: ToymixCard?) {
    Column(Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterVertically)) {
        if (card != null) {
            ToymixCover(card, 74.dp, 18.dp)
            Text(card.title, style = MaterialTheme.typography.titleMedium, color = Ink)
        }
        ImpoLoadingIndicator()
    }
}

@Composable internal fun ToymixCover(card: ToymixCard?, size: Dp, corner: Dp) = GameCover(card?.icon, size, corner) { card?.iconBytes() }

@Composable internal fun GameIcon(game: MiniGame, size: Dp, corner: Dp) = GameCover(game.icon, size, corner) { game.iconBytes() }

@Composable private fun GameCover(icon: String?, size: Dp, corner: Dp, bytes: () -> ByteArray?) {
    val bitmap = remember(icon) {
        runCatching { bytes()?.let { BitmapFactory.decodeByteArray(it, 0, it.size)?.asImageBitmap() } }.getOrNull()
    }
    if (bitmap == null) GamePlainCover(size, corner)
    else Image(bitmap, null, Modifier.size(size).clip(RoundedCornerShape(corner)).border(0.5.dp, Border, RoundedCornerShape(corner)))
}

@Composable internal fun GamePlainCover(size: Dp, corner: Dp) {
    val colors = LocalImpoColors.current
    Box(Modifier.size(size).clip(RoundedCornerShape(corner)).background(colors.forest.copy(alpha = 0.09f)).border(0.5.dp, Border, RoundedCornerShape(corner)),
        contentAlignment = Alignment.Center) {
        Icon(ImpoIcons.Dice5, null, Modifier.size(size * 0.46f), tint = colors.forest)
    }
}

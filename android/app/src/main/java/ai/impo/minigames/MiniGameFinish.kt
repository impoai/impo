package ai.impo.minigames

import ai.impo.R
import ai.impo.appString
import ai.impo.client.ImpoClient
import ai.impo.client.MiniGame
import ai.impo.client.MiniGameMoment
import ai.impo.client.shareMiniGame
import ai.impo.ui.ImpoIcons
import ai.impo.ui.ImpoLoadingIndicator
import ai.impo.ui.Ink
import ai.impo.ui.LocalImpoColors
import ai.impo.ui.Muted
import ai.impo.ui.PrimaryCapsule
import ai.impo.ui.QuietCapsule
import ai.impo.ui.RaisedPaper
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import java.util.UUID

internal class MiniGameShareGroup(val owner: String, val name: String)

internal class MiniGameMomentShare(val moment: MiniGameMoment, val groups: List<MiniGameShareGroup>, val client: (String) -> ImpoClient)

@Composable internal fun MiniGameFinish(game: MiniGame, language: String, score: Int, group: String, client: ImpoClient?, canSend: Boolean,
    source: String?, leave: () -> Unit, again: () -> Unit, moment: MiniGameMomentShare? = null) {
    val sendable = canSend && client != null && !game.user && !game.multiplayer
    val groups = moment?.groups?.takeIf { !game.user && !game.multiplayer }.orEmpty()
    val messageId = remember { UUID.randomUUID().toString() }
    val momentIds = remember { mutableMapOf<String, String>() }
    var sending by remember { mutableStateOf(false) }
    var shared by remember { mutableStateOf(false) }
    var sharedTo by remember { mutableStateOf<String?>(null) }
    var choosing by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val title = game.label(language).first
    fun deliver(share: suspend () -> Unit, done: () -> Unit) {
        sending = true
        failed = false
        scope.launch {
            try {
                share()
                done()
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                failed = true
            } finally {
                sending = false
            }
        }
    }
    fun send() {
        if (client == null || !sendable || sending || shared) return
        deliver({ client.shareMiniGame(game.id, title, score, messageId, source) }) { shared = true }
    }
    fun sendTo(target: MiniGameShareGroup) {
        val share = moment ?: return
        if (sending || sharedTo != null) return
        val id = momentIds.getOrPut(target.owner) { UUID.randomUUID().toString() }
        deliver({ share.client(target.owner).shareMiniGame(game.id, title, score, id, moment = share.moment) }) { sharedTo = target.name }
    }
    Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.46f))
        .pointerInput(Unit) { awaitPointerEventScope { while (true) awaitPointerEvent().changes.forEach { it.consume() } } }
        .verticalScroll(rememberScrollState()).windowInsetsPadding(WindowInsets.safeDrawing).padding(16.dp).testTag("miniGames.finish"),
        contentAlignment = Alignment.Center) {
        Column(Modifier.widthIn(max = 360.dp).fillMaxWidth().background(RaisedPaper, RoundedCornerShape(30.dp)).padding(20.dp),
            horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
            GameIcon(game, 74.dp, 18.dp)
            Text(title, style = MaterialTheme.typography.titleMedium, color = Ink, textAlign = TextAlign.Center)
            Text(appString(R.string.mini_game_score), style = MaterialTheme.typography.bodySmall, color = Muted)
            val digits = score.toString()
            Text(digits, color = Ink, maxLines = 1, softWrap = false, modifier = Modifier.testTag("miniGames.score"),
                fontSize = if (digits.length > 6) 44.sp else 66.sp, fontWeight = FontWeight.Bold, fontFamily = FontFamily.SansSerif)
            PrimaryCapsule(appString(R.string.mini_game_play_again), again, Modifier.testTag("miniGames.again"), enabled = !sending)
            if (sendable || shared) MiniGameSendButton(appString(if (shared) R.string.mini_game_sent_to else R.string.mini_game_send_score_to, group),
                sending, shared, ::send)
            val sent = sharedTo
            if (sent != null) MiniGameSendButton(appString(R.string.mini_game_sent_to, sent), sending = false, shared = true) {}
            else if (groups.isNotEmpty()) Box {
                val only = groups.singleOrNull()
                MiniGameSendButton(if (only != null) appString(R.string.mini_game_send_score_to, only.name) else appString(R.string.mini_game_send_score_to_group),
                    sending, shared = false) { if (only != null) sendTo(only) else choosing = true }
                DropdownMenu(choosing, { choosing = false }, Modifier.testTag("miniGames.groups")) {
                    groups.forEach { target ->
                        DropdownMenuItem(text = { Text(target.name) }, onClick = { choosing = false; sendTo(target) },
                            modifier = Modifier.testTag("miniGames.group.${target.owner.lowercase()}"))
                    }
                }
            }
            if (failed) Text(appString(R.string.mini_game_send_failed), style = MaterialTheme.typography.bodySmall, color = Muted, textAlign = TextAlign.Center)
            val canSkip = !shared && sharedTo == null && (sendable || groups.isNotEmpty())
            QuietCapsule(appString(if (canSkip) R.string.mini_game_skip else R.string.common_close), leave,
                Modifier.widthIn(min = 100.dp).testTag("miniGames.leave"), enabled = !sending, fill = false)
        }
    }
}

@Composable private fun MiniGameSendButton(words: String, sending: Boolean, shared: Boolean, send: () -> Unit) {
    val colors = LocalImpoColors.current
    Row(Modifier.fillMaxWidth().heightIn(min = 46.dp).clip(CircleShape).background(colors.forest.copy(alpha = 0.09f))
        .clickable(enabled = !shared && !sending, role = Role.Button, onClick = send).padding(horizontal = 12.dp).testTag("miniGames.send"),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally)) {
        if (sending) ImpoLoadingIndicator(Modifier.size(17.dp))
        else Icon(if (shared) ImpoIcons.Check else ImpoIcons.Send, null, Modifier.size(17.dp), tint = colors.forest)
        Text(words, style = MaterialTheme.typography.labelLarge, color = colors.forest, textAlign = TextAlign.Center)
    }
}

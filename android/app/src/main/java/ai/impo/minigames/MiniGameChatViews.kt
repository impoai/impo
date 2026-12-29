package ai.impo.minigames

import ai.impo.FamilyText
import ai.impo.R
import ai.impo.appString
import ai.impo.client.MiniGameLink
import ai.impo.client.ToymixCard
import ai.impo.client.ToymixLink
import ai.impo.data.AppState
import ai.impo.ui.groupWaiting
import ai.impo.ui.ImpoIcons
import ai.impo.ui.Ink
import ai.impo.ui.LocalImpoColors
import ai.impo.ui.Muted
import ai.impo.ui.openWeb
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp

@Stable internal class MiniGameChatAccess(val chat: MiniGameChat, val cards: ToymixCards, val group: String,
    private val play: (ToymixCard) -> Unit, private val browse: (String) -> Unit, val open: (MiniGameLink, String) -> Unit) {
    fun playsHere(link: ToymixLink): Boolean = !link.carriesScore && cards.card(link.game)?.opensInImpo == true

    fun open(link: ToymixLink) {
        val card = cards.card(link.game)
        if (card != null && playsHere(link)) play(card) else browse(if (link.carriesScore) link.url else card?.url ?: link.url)
    }
}

internal val LocalMiniGames = staticCompositionLocalOf<MiniGameChatAccess?> { null }

@Composable internal fun rememberMiniGameChat(state: AppState, group: String): MiniGameChatAccess? {
    val context = LocalContext.current
    val account = state.account
    val active = account?.context == null || state.groupChat && !state.groupWaiting
    val scope = account?.contextScope
    return remember(active, scope, group) {
        if (!active || account == null) null else MiniGameChatAccess(MiniGameHub.chat, MiniGameHub.cards(context, account), group, play = { card ->
            context.startActivity(MiniGameLinkRequest.toymix(context, account, card))
        }, browse = { openWeb(context, it) }) { link, messageId ->
            if (account.context != null && MiniGameHub.chat.canOpen(link, messageId)) {
                MiniGameRequest.message(context, account, group, link, messageId)?.let(context::startActivity)
            }
        }
    }
}

internal fun MiniGameLink.actions() = when (kind) {
    MiniGameLink.Kind.Score -> R.string.mini_game_play_now to R.string.mini_game_no_auto_share
    MiniGameLink.Kind.Invite -> R.string.mini_game_join to R.string.mini_game_join_notice
    MiniGameLink.Kind.Replay -> R.string.mini_game_start_group to R.string.mini_game_new_round_notice
}

@OptIn(ExperimentalFoundationApi::class)
@Composable internal fun MiniGameMessageCard(link: MiniGameLink?, text: String, open: () -> Unit, openMenu: (() -> Unit)?,
    modifier: Modifier = Modifier, card: ToymixCard? = null, opensToymix: Boolean = false) {
    val title = card?.title
    val (action, notice) = link?.actions() ?: ((if (opensToymix) R.string.circle_game_open else R.string.mini_game_play_now) to R.string.mini_game_no_auto_share)
    val colors = LocalImpoColors.current
    val shape = RoundedCornerShape(21.dp)
    Column(modifier.widthIn(max = 292.dp).clip(shape).background(colors.raisedPaper).border(1.dp, colors.forest.copy(alpha = 0.16f), shape)
        .combinedClickable(role = Role.Button, onClick = open, onLongClick = openMenu).padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            ToymixCover(card, 48.dp, 12.dp)
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                if (title != null && !text.contains(title, ignoreCase = true)) Text(title,
                    style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold), color = Ink)
                Text(text, style = MaterialTheme.typography.bodyLarge, color = Ink)
                if (!opensToymix && (link == null || link.kind == MiniGameLink.Kind.Score)) Text(appString(notice), style = MaterialTheme.typography.bodyMedium, color = Muted)
            }
        }
        if (link != null && link.kind != MiniGameLink.Kind.Score) {
            val group = LocalMiniGames.current?.group ?: FamilyText.family
            Text(appString(notice, group), style = MaterialTheme.typography.bodyMedium, color = Muted)
        }
        Row(Modifier.fillMaxWidth().heightIn(min = 44.dp).clip(CircleShape).background(colors.forest).padding(horizontal = 12.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally)) {
            Icon(if (opensToymix) ImpoIcons.ArrowUpRight else ImpoIcons.Play, null, Modifier.size(17.dp), tint = colors.onForest)
            Text(appString(action), style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold), color = colors.onForest)
        }
    }
}

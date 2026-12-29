package ai.impo.ui

import ai.impo.R
import ai.impo.client.ConversationState
import ai.impo.client.GroupUsageRules
import ai.impo.data.AppState
import ai.impo.data.AppViewModel
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map

internal val LocalAccountRecovering = compositionLocalOf { false }

@Composable internal fun accountOffline(vm: AppViewModel, state: AppState): Boolean {
    val available by vm.networkAvailable.collectAsStateWithLifecycle()
    val connected by vm.accountConnection.collectAsStateWithLifecycle()
    return LocalAccountRecovering.current || available == false || connected == false || (state.groupChat && state.syncConnected == false)
}

internal enum class ChatHistoryStatus {
    None, Updating, NotConnected;

    companion object {
        fun of(hasMessages: Boolean, receiving: Boolean, offline: Boolean): ChatHistoryStatus = when {
            !hasMessages -> None
            offline -> NotConnected
            receiving -> Updating
            else -> None
        }

        fun hasMessages(conversation: ConversationState): Boolean = conversation.messages.isNotEmpty() || conversation.outgoing.isNotEmpty()

        fun showsPill(hasMessages: Boolean, statusInHeader: Boolean, offline: Boolean): Boolean =
            offline && (!statusInHeader || !hasMessages)

        fun unreachable(conversation: ConversationState): Boolean = conversation.connectionLost && !conversation.loading
    }
}

@Composable internal fun GroupHeaderSubtitle(vm: AppViewModel, state: AppState) {
    val chat = state.chat
    val history by remember(chat) {
        chat?.state?.map { ChatHistoryStatus.hasMessages(it) to ChatHistoryStatus.unreachable(it) }?.distinctUntilChanged() ?: flowOf(false to false)
    }.collectAsStateWithLifecycle(false to false)
    val (hasHistory, unreachable) = history
    val hasMessages = hasHistory
    val available by vm.networkAvailable.collectAsStateWithLifecycle()
    val offline = accountOffline(vm, state) || unreachable
    val receiving = receivingCatchUp(vm, state.account?.requestScope, hasMessages && !offline)
    val status = ChatHistoryStatus.of(hasMessages, receiving, offline)
    val shownChat by rememberUpdatedState(chat)
    var previous by remember { mutableStateOf(available) }
    LaunchedEffect(available) {
        val session = shownChat
        if (session != null && previous == false && available == true && ChatHistoryStatus.unreachable(session.state.value)) vm.reloadChat()
        previous = available
    }
    val groupUsage by vm.openGroupUsage.state.collectAsStateWithLifecycle()
    val spent = groupUsage.usageIn(state.account?.contextScope)?.takeIf { it.usesLighterModel }
    val light = GroupUsageRules.lightMode(spent, rememberUsageClock(spent?.resetsAt))
    if (status == ChatHistoryStatus.None && (!light || state.activeFamily == null)) return
    val style = MaterialTheme.typography.labelMedium
    Row(Modifier.padding(top = 4.dp).impoGlass(LocalImpoColors.current, androidx.compose.foundation.shape.CircleShape)
        .padding(horizontal = 10.dp, vertical = 3.dp).testTag("chat.history.status"),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        when (status) {
            ChatHistoryStatus.Updating -> {
                ImpoLoadingIndicator(Modifier.size(12.dp), "")
                Text(stringResource(R.string.message_sync_updating), style = style, color = Muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            ChatHistoryStatus.NotConnected -> Text(stringResource(R.string.settings_not_connected), style = style, color = Muted, maxLines = 1,
                overflow = TextOverflow.Ellipsis, modifier = Modifier.clickable(onClickLabel = stringResource(R.string.chat_reload), role = Role.Button) { vm.reloadChat() })
            ChatHistoryStatus.None -> Text(stringResource(R.string.boost_light_mode), style = style, color = LocalImpoColors.current.apricot,
                maxLines = 1, modifier = Modifier.testTag("group.header.light"))
        }
    }
}

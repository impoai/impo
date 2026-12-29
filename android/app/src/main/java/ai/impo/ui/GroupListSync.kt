package ai.impo.ui

import ai.impo.R
import ai.impo.data.AppViewModel
import android.os.SystemClock
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

internal enum class GroupListSyncStatus {
    Idle, Receiving, NotConnected;

    companion object {
        const val DISPLAY_DELAY_MS = 600L
        const val MINIMUM_DISPLAY_MS = 1_000L

        fun showDelay(startedAt: Long, now: Long): Long = (startedAt + DISPLAY_DELAY_MS - now).coerceAtLeast(0)

        fun hideDelay(shownAt: Long, now: Long): Long = (shownAt + MINIMUM_DISPLAY_MS - now).coerceAtLeast(0)

        fun of(accountConnection: Boolean?, showSync: Boolean): GroupListSyncStatus = when {
            accountConnection == false -> NotConnected
            showSync -> Receiving
            else -> Idle
        }
    }
}

@Composable internal fun receivingCatchUp(vm: AppViewModel, account: String?, enabled: Boolean): Boolean {
    val catchUpStartedAt by remember(vm) { vm.messageSyncState.map { it.catchUpStartedAt }.distinctUntilChanged() }
        .collectAsStateWithLifecycle(null)
    val startedAt = catchUpStartedAt.takeIf { enabled && account != null }
    var shownAt by remember(account, enabled) { mutableStateOf<Long?>(null) }
    LaunchedEffect(account, enabled, startedAt) {
        val shown = shownAt
        when {
            startedAt != null && shown == null -> {
                delay(GroupListSyncStatus.showDelay(startedAt, SystemClock.elapsedRealtime()))
                if (vm.messageSyncState.value.catchUpStartedAt == startedAt) shownAt = SystemClock.elapsedRealtime()
            }
            startedAt == null && shown != null -> {
                delay(GroupListSyncStatus.hideDelay(shown, SystemClock.elapsedRealtime()))
                if (vm.messageSyncState.value.catchUpStartedAt == null) shownAt = null
            }
        }
    }
    return shownAt != null
}

@Composable private fun groupListSyncStatus(vm: AppViewModel, account: String?): GroupListSyncStatus {
    val connection by vm.accountConnection.collectAsStateWithLifecycle()
    val network by vm.networkAvailable.collectAsStateWithLifecycle()
    val actualConnection = if (LocalAccountRecovering.current || network == false) false else connection
    return GroupListSyncStatus.of(actualConnection, receivingCatchUp(vm, account, enabled = actualConnection != false))
}

@Composable private fun GroupListSyncRow(vm: AppViewModel, status: GroupListSyncStatus, modifier: Modifier, alignment: Alignment.Horizontal, lines: Int) {
    val reload = stringResource(R.string.chat_reload)
    Row(modifier.semantics { liveRegion = LiveRegionMode.Polite }
        .then(if (status == GroupListSyncStatus.NotConnected) Modifier.clickable(onClickLabel = reload, role = Role.Button) { vm.syncMessages() } else Modifier)
        .testTag("groups.syncStatus"),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp, alignment)) {
        if (status == GroupListSyncStatus.Receiving) ImpoLoadingIndicator(Modifier.size(12.dp), "")
        if (status == GroupListSyncStatus.NotConnected) Icon(ImpoIcons.RefreshCw, null, Modifier.size(13.dp), tint = Muted)
        Text(stringResource(if (status == GroupListSyncStatus.Receiving) R.string.message_sync_receiving else R.string.settings_not_connected),
            style = MaterialTheme.typography.labelMedium, color = Muted, maxLines = lines, overflow = TextOverflow.Ellipsis)
    }
}

@Composable internal fun GroupListTitle(vm: AppViewModel, account: String?, modifier: Modifier = Modifier) {
    val status = groupListSyncStatus(vm, account)
    Box(modifier.heightIn(min = 44.dp), contentAlignment = Alignment.Center) {
        Text(stringResource(R.string.settings_not_connected), Modifier.alpha(0f).clearAndSetSemantics { },
            style = MaterialTheme.typography.labelMedium, minLines = 2, maxLines = 2)
        if (status != GroupListSyncStatus.Idle) GroupListSyncRow(vm, status, Modifier.matchParentSize(), Alignment.CenterHorizontally, lines = 2)
    }
}

@Composable internal fun GroupListSyncIndicator(vm: AppViewModel, account: String?, modifier: Modifier = Modifier) {
    val status = groupListSyncStatus(vm, account)
    if (status != GroupListSyncStatus.Idle) GroupListSyncRow(vm, status, modifier.heightIn(min = 48.dp), Alignment.End, lines = 1)
}

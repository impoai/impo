package ai.impo.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull

internal class PullRefresh(val refreshing: Boolean, val onRefresh: () -> Unit)

private const val PULL_START_MILLIS = 1_000L

@Composable internal fun rememberPullRefresh(busy: Boolean, refresh: () -> Unit): PullRefresh {
    var pulled by remember { mutableStateOf(false) }
    val reading by rememberUpdatedState(busy)
    val latest by rememberUpdatedState(refresh)
    LaunchedEffect(pulled) {
        if (!pulled) return@LaunchedEffect
        withTimeoutOrNull(PULL_START_MILLIS) { snapshotFlow { reading }.first { it } }
        snapshotFlow { reading }.first { !it }
        pulled = false
    }
    val pull = remember { { pulled = true; latest() } }
    return PullRefresh(pulled, pull)
}

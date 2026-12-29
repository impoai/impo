package ai.impo.ui

import ai.impo.FeatureNames
import ai.impo.appString
import ai.impo.R
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import ai.impo.client.ShareLink
import ai.impo.data.AppState
import ai.impo.data.AppViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

internal fun shareKindLabel(kind: String) = when (kind) { "rewind" -> appString(R.string.common_rewind); "post" -> ai.impo.FeatureNames.moments; else -> appString(R.string.shared_links_reply) }

/** Settings → Shared links (contracts/shares.md): the account's public links, newest first. */
@Composable fun SharedLinksScreen(vm: AppViewModel, state: AppState, back: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var links by remember(state.account?.contextScope) { mutableStateOf<List<ShareLink>?>(null) }
    var error by remember(state.account?.contextScope) { mutableStateOf<String?>(null) }
    var stopping by remember(state.account?.contextScope) { mutableStateOf(emptySet<String>()) }
    var revoked by remember(state.account?.contextScope) { mutableStateOf(emptySet<String>()) }
    fun load() {
        error = null
        scope.launch {
            try { links = vm.shareLinks().filterNot { it.id in revoked } }
            catch (e: CancellationException) { throw e }
            catch (_: Exception) { error = appString(R.string.shared_links_couldnt_load_your_shared_links) }
        }
    }
    fun stop(link: ShareLink) {
        if (link.id in stopping) return
        stopping = stopping + link.id
        error = null
        scope.launch {
            try { vm.stopSharing(link.id); revoked = revoked + link.id; links = links?.filterNot { it.id == link.id } }
            catch (e: CancellationException) { throw e }
            catch (_: Exception) { error = appString(R.string.shared_links_couldnt_stop_sharing_try_again) }
            finally { stopping = stopping - link.id }
        }
    }
    LaunchedEffect(state.account?.contextScope) { load() }
    Column(Modifier.fillMaxSize().testTag("shares")) {
        PageHeader(appString(R.string.shared_links_shared_links), back = back, space = settingsSpaceTitle(state.spaceName))
        LazyColumn(Modifier.frostedScrollEdges().weight(1f).fillMaxWidth(), contentPadding = PaddingValues(horizontal = 20.dp, vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            item { Text(appString(R.string.parity_shared_links_explanation), color = Muted, style = MaterialTheme.typography.bodyMedium) }
            item { BusyLine(links == null && error == null) }
            error?.let { message -> item { ErrorNotice(message) { load() } } }
            val list = links
            if (list != null && list.isEmpty()) item { Text(appString(R.string.shared_links_links_you_share_appear_here), color = Muted, modifier = Modifier.testTag("shares.empty")) }
            if (!list.isNullOrEmpty()) item {
                FormSection {
                    list.forEachIndexed { index, link ->
                        if (index > 0) FormDivider()
                        Column(Modifier.fillMaxWidth().padding(vertical = 12.dp).testTag("shares.${link.id}"),
                            verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text(link.title, style = MaterialTheme.typography.bodyLarge, color = Ink, maxLines = 2, overflow = TextOverflow.Ellipsis)
                            Text("${shareKindLabel(link.kind)} · ${shortDate(link.createdAt)}", color = Muted, style = MaterialTheme.typography.labelMedium)
                            ShareLinkActions(link, link.id in stopping, share = { shareLink(context, link.url, link.title) },
                                open = { openWeb(context, link.url) }, stop = { stop(link) })
                        }
                    }
                }
            }
        }
    }
}

@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
private fun ShareLinkActions(link: ShareLink, stopping: Boolean, share: () -> Unit, open: () -> Unit, stop: () -> Unit) {
    androidx.compose.foundation.layout.FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        androidx.compose.material3.TextButton(share, Modifier.testTag("shares.share.${link.id}")) { Text(appString(R.string.common_share)) }
        androidx.compose.material3.TextButton(open, Modifier.testTag("shares.open.${link.id}")) { Text(appString(R.string.common_open)) }
        androidx.compose.material3.TextButton(stop, Modifier.testTag("shares.stop.${link.id}"), enabled = !stopping) {
            Text(appString(if (stopping) R.string.parity_shared_links_stopping else R.string.shared_links_stop_sharing))
        }
    }
}

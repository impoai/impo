package ai.impo.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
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

internal fun shareKindLabel(kind: String) = when (kind) { "rewind" -> "Rewind"; "post" -> ai.impo.client.FeatureNames.moments; else -> "Reply" }

/** Settings → Shared links (contracts/shares.md): the account's public links, newest first. */
@Composable fun SharedLinksScreen(vm: AppViewModel, state: AppState, back: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var links by remember(state.account?.contextScope) { mutableStateOf<List<ShareLink>?>(null) }
    var error by remember(state.account?.contextScope) { mutableStateOf<String?>(null) }
    var stopping by remember { mutableStateOf<String?>(null) }
    fun load() {
        error = null
        scope.launch {
            try { links = vm.shareLinks() }
            catch (e: CancellationException) { throw e }
            catch (_: Exception) { error = "Couldn't load your shared links." }
        }
    }
    fun stop(link: ShareLink) {
        if (stopping != null) return
        stopping = link.id; error = null
        scope.launch {
            try { vm.stopSharing(link.id); links = links?.filterNot { it.id == link.id } }
            catch (e: CancellationException) { throw e }
            catch (_: Exception) { error = "Couldn't stop sharing. Try again." }
            finally { stopping = null }
        }
    }
    LaunchedEffect(state.account?.contextScope) { load() }
    Column(Modifier.fillMaxSize().testTag("shares")) {
        PageHeader("Shared links", back = back, space = settingsSpaceTitle(state.spaceName))
        LazyColumn(Modifier.frostedScrollEdges().weight(1f).fillMaxWidth(), contentPadding = PaddingValues(horizontal = 20.dp, vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            item { BusyLine(links == null && error == null) }
            error?.let { message -> item { ErrorNotice(message) { load() } } }
            val list = links
            if (list != null && list.isEmpty()) item { Text("Links you share appear here.", color = Muted, modifier = Modifier.testTag("shares.empty")) }
            if (list != null) items(list, key = { it.id }) { link ->
                PaperCard(Modifier.testTag("shares.${link.id}")) {
                    Text(link.title, style = MaterialTheme.typography.bodyLarge, color = Ink, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    Text("${shareKindLabel(link.kind)} · ${shortDate(link.createdAt)}", color = Muted, style = MaterialTheme.typography.labelMedium)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        SecondaryCapsule("Share", { shareLink(context, link.url, link.title) }, Modifier.testTag("shares.share.${link.id}"), fill = false)
                        SecondaryCapsule("Open", { openWeb(context, link.url) }, Modifier.testTag("shares.open.${link.id}"), fill = false)
                        SecondaryCapsule("Stop sharing", { stop(link) }, Modifier.testTag("shares.stop.${link.id}"), enabled = stopping == null, fill = false)
                    }
                }
            }
        }
    }
}

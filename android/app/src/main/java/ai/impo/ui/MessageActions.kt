package ai.impo.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

data class ResponseMessageActions(
    val reply: (() -> Unit)? = null,
    val loadFeedback: (suspend () -> String?)? = null,
    val submitFeedback: (suspend (String, String) -> String)? = null,
)

@Composable internal fun MessageActionsDialog(
    text: String, actions: ResponseMessageActions?, requestID: (String) -> String, completedRequest: (String) -> Unit,
    dismiss: () -> Unit, copy: () -> Unit, select: () -> Unit, share: () -> Unit,
) {
    val colors = LocalImpoColors.current
    val scope = rememberCoroutineScope()
    var rating by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    var loaded by remember { mutableStateOf(actions?.loadFeedback == null) }
    var status by remember { mutableStateOf<String?>(null) }
    var loadVersion by remember { mutableIntStateOf(0) }
    LaunchedEffect(loadVersion) {
        val load = actions?.loadFeedback ?: return@LaunchedEffect
        busy = true; status = "Loading feedback…"
        try { rating = load(); rating?.let(completedRequest); loaded = true; status = if (rating == null) null else "Feedback saved" }
        catch (error: CancellationException) { throw error }
        catch (_: Exception) { status = "Could not load feedback. Tap a reaction to retry." }
        finally { busy = false }
    }
    fun submit(value: String) {
        if (busy) return
        if (!loaded) { loadVersion++; return }
        if (rating == value) { dismiss(); return }
        val send = actions?.submitFeedback ?: return
        val id = requestID(value)
        busy = true; status = "Saving feedback…"
        scope.launch {
            try { rating = send(value, id); completedRequest(value); status = "Feedback saved" }
            catch (error: CancellationException) { throw error }
            catch (_: Exception) { status = "Could not save feedback. Tap again to retry." }
            finally { busy = false }
        }
    }
    Dialog(onDismissRequest = dismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        BoxWithConstraints(Modifier.fillMaxWidth().fillMaxHeight(.94f).padding(horizontal = 16.dp)) {
            val previewMax = (maxHeight - 318.dp).coerceAtLeast(80.dp)
            Column(Modifier.align(Alignment.Center).widthIn(max = 720.dp).fillMaxWidth().verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (actions?.submitFeedback != null) Surface(color = colors.raisedPaper, shape = RoundedCornerShape(32.dp)) {
                    Column(Modifier.fillMaxWidth().padding(6.dp)) {
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
                            listOf(Triple("positive", "👍", "Good response"), Triple("negative", "👎", "Bad response")).forEach { (value, emoji, label) ->
                                TextButton(onClick = { submit(value) }, enabled = !busy,
                                    modifier = Modifier.weight(1f).heightIn(min = 52.dp)
                                        .background(if (rating == value) colors.forest.copy(alpha = .14f) else androidx.compose.ui.graphics.Color.Transparent, RoundedCornerShape(28.dp))
                                        .testTag("message.feedback.$value").semantics {
                                            contentDescription = label; selected = rating == value
                                        }) { Text(emoji, fontSize = 28.sp) }
                            }
                        }
                        status?.let { Text(it, style = MaterialTheme.typography.labelMedium, color = colors.ink,
                            modifier = Modifier.align(Alignment.CenterHorizontally).padding(horizontal = 12.dp, vertical = 4.dp)
                                .testTag("message.feedback.status").semantics { liveRegion = LiveRegionMode.Polite }) }
                    }
                }
                Surface(color = colors.raisedPaper, shape = RoundedCornerShape(22.dp)) {
                    Box(Modifier.fillMaxWidth().heightIn(max = previewMax).verticalScroll(rememberScrollState()).padding(16.dp).testTag("message.menu.preview")) {
                        RichResponse(text, showActions = false, selectable = false)
                    }
                }
                Surface(color = colors.raisedPaper, shape = RoundedCornerShape(24.dp), modifier = Modifier.fillMaxWidth(.68f)) {
                    Column(Modifier.padding(6.dp)) {
                        actions?.reply?.let { reply -> MessageMenuAction("Reply", ImpoIcons.Quote) { dismiss(); reply() } }
                        MessageMenuAction("Copy", ImpoIcons.Copy) { copy(); dismiss() }
                        MessageMenuAction("Select", ImpoIcons.TextSelect, select)
                        MessageMenuAction("Share", ImpoIcons.Share) { dismiss(); share() }
                    }
                }
            }
        }
    }
}

@Composable private fun MessageMenuAction(label: String, icon: ImageVector, action: () -> Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min = 50.dp).clickable(role = Role.Button, onClick = action)
        .testTag("message.menu.${label.lowercase()}").padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
        Icon(icon, null, Modifier.size(22.dp), tint = Ink)
        Text(label, style = MaterialTheme.typography.bodyLarge, color = Ink)
    }
}

internal fun messageReplyDraft(quote: String, draft: String): String =
    quote.take(1500).lines().joinToString("\n") { "> $it" } + (if (quote.length > 1500) "\n> …" else "") + "\n\n" + draft

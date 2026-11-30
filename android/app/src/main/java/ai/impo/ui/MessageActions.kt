package ai.impo.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import ai.impo.client.MessageUsage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

data class ResponseMessageActions(
    val reply: (() -> Unit)? = null,
    val loadFeedback: (suspend () -> String?)? = null,
    val submitFeedback: (suspend (String, String) -> String)? = null,
    /** A playable address for the reply read aloud. */
    val speech: (suspend () -> String)? = null,
    /** Main Chat only (`contracts/branches.md`): makes a branch with this request ID and opens it. */
    val branch: (suspend (String) -> Unit)? = null,
    /** A public link to the reply (`contracts/shares.md`). */
    val share: (suspend () -> ai.impo.client.ShareLink)? = null,
)

@Composable internal fun MessageActionsDialog(
    text: String, actions: ResponseMessageActions?,
    dismiss: () -> Unit, copy: () -> Unit, select: () -> Unit, share: () -> Unit,
    plain: Boolean = false,
) {
    val colors = LocalImpoColors.current
    if (!LocalTabVisible.current) return
    Dialog(onDismissRequest = dismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        BoxWithConstraints(Modifier.fillMaxWidth().fillMaxHeight(.94f).padding(horizontal = 16.dp)) {
            val previewMax = (maxHeight - 318.dp).coerceAtLeast(80.dp)
            Column(Modifier.align(Alignment.Center).widthIn(max = 720.dp).fillMaxWidth().verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Surface(color = colors.raisedPaper, shape = RoundedCornerShape(22.dp)) {
                    Box(Modifier.fillMaxWidth().heightIn(max = previewMax).verticalScroll(rememberScrollState()).padding(16.dp).testTag("message.menu.preview")) {
                        if (plain) Text(text, style = MaterialTheme.typography.bodySmall, color = colors.ink)
                        else RichResponse(text, showActions = false, selectable = false)
                    }
                }
                Surface(color = colors.raisedPaper, shape = RoundedCornerShape(24.dp), modifier = Modifier.fillMaxWidth(.68f)) {
                    Column(Modifier.padding(6.dp)) {
                        actions?.reply?.let { reply -> MessageMenuAction("Reply", ImpoIcons.Quote) { dismiss(); reply() } }
                        MessageMenuAction("Copy", ImpoIcons.Copy) { copy(); dismiss() }
                        MessageMenuAction("Select text", ImpoIcons.TextSelect, select)
                        MessageMenuAction("Share", ImpoIcons.Share) { dismiss(); share() }
                    }
                }
            }
        }
    }
}

@Composable internal fun ConversationMessageMenu(
    text: String, plain: Boolean, reply: () -> Unit, content: @Composable ((() -> Unit)?) -> Unit,
) {
    val context = LocalContext.current
    var menu by remember { mutableStateOf<String?>(null) }
    var selection by remember { mutableStateOf<String?>(null) }
    content(if (text.isBlank()) null else { { menu = text } })
    menu?.let { frozen ->
        fun readable() = if (plain) frozen else plainResponseText(frozen)
        MessageActionsDialog(frozen, ResponseMessageActions(reply = reply),
            dismiss = { menu = null }, copy = { copyPlainText(context, readable()) },
            select = { menu = null; selection = readable() }, share = { sharePlainText(context, readable()) }, plain = plain)
    }
    selection?.let { FullResponseSelection(it) { selection = null } }
}

@Composable private fun MessageMenuAction(label: String, icon: ImageVector, action: () -> Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min = 50.dp).clickable(role = Role.Button, onClick = action)
        .testTag("message.menu.${label.substringBefore(' ').lowercase()}").padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
        Icon(icon, null, Modifier.size(22.dp), tint = Ink)
        Text(label, style = MaterialTheme.typography.bodyLarge, color = Ink)
    }
}

internal fun messageReplyDraft(quote: String, draft: String): String =
    quote.take(1500).lines().joinToString("\n") { "> $it" } + (if (quote.length > 1500) "\n> …" else "") + "\n\n" + draft

/**
 * The visible row under a finished reply (`contracts/message-actions.md`): Copy, Read aloud,
 * Branch (Main Chat only), Share and More, whose menu ends with Good and Bad response, then the usage line when the server sent one.
 * It sits after the reply's files and cards.
 */
@Composable internal fun ReplyActions(
    messageId: String, text: String, actions: ResponseMessageActions, usage: MessageUsage?, feedbackVersion: Int, onSelectionChanged: (Boolean) -> Unit = {},
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val haptics = rememberHaptics()
    var rating by remember(messageId) { mutableStateOf<String?>(null) }
    var saving by remember(messageId) { mutableStateOf(false) }
    var status by remember(messageId) { mutableStateOf<String?>(null) }
    var more by remember { mutableStateOf(false) }
    var branching by remember(messageId) { mutableStateOf(false) }
    // One tap is one request; a retry after a failure sends the same ID and gets the same branch.
    var branchRequest by remember(messageId) { mutableStateOf<String?>(null) }
    var sharing by remember(messageId) { mutableStateOf(false) }
    var selection by remember(messageId) { mutableStateOf<String?>(null) }
    // A row released while its selection is open must still clear it, or Main Chat stops following new replies.
    val selectionListener by rememberUpdatedState(onSelectionChanged)
    DisposableEffect(Unit) { onDispose { if (selection != null) selectionListener(false) } }
    val requests = remember(messageId) { mutableMapOf<String, String>() }
    val reading = ReplySpeech.state.collectAsState().value?.takeIf { it.messageId == messageId }
    VisibleLaunchedEffect(status) { if (status != null) { delay(3_000); status = null } }
    VisibleLaunchedEffect(messageId, feedbackVersion) {
        val load = actions.loadFeedback ?: return@VisibleLaunchedEffect
        try { val saved = load(); if (!saving) rating = saved }
        catch (error: CancellationException) { throw error }
        catch (_: Exception) { }
    }
    VisibleLaunchedEffect(messageId) { ReplySpeech.failures.collect { if (it == messageId) status = "Couldn't read this reply aloud" } }
    // A reply that leaves the screen, or an app that leaves the foreground, stops reading.
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    DisposableEffect(messageId, lifecycle) {
        val observer = LifecycleEventObserver { _, event -> if (event == Lifecycle.Event.ON_STOP) ReplySpeech.stop(messageId) }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer); ReplySpeech.stop(messageId) }
    }
    fun rate(value: String) {
        val send = actions.submitFeedback ?: return
        if (saving || rating == value) return
        val previous = rating
        haptics.tap(); rating = value; saving = true
        scope.launch {
            try { rating = send(value, requests.getOrPut(value) { java.util.UUID.randomUUID().toString() }); requests.clear() }
            catch (error: CancellationException) { rating = previous; throw error }
            catch (_: Exception) { rating = previous; status = "Could not save feedback" }
            finally { saving = false }
        }
    }
    fun branch() {
        ReplySpeech.cancelRetries()
        val start = actions.branch ?: return
        if (branching) return
        haptics.tap(); branching = true
        val id = branchRequest ?: java.util.UUID.randomUUID().toString().also { branchRequest = it }
        scope.launch {
            try { start(id); branchRequest = null }
            catch (error: CancellationException) { throw error }
            catch (_: Exception) { status = "Couldn't branch this reply" }
            finally { branching = false }
        }
    }
    val tabVisible by rememberUpdatedState(LocalTabVisible.current)
    fun share() {
        ReplySpeech.cancelRetries()
        val make = actions.share ?: return
        if (sharing) return
        haptics.tap(); sharing = true
        scope.launch {
            try { val link = make(); if (tabVisible) shareLink(context, link.url, link.title) }
            catch (error: CancellationException) { throw error }
            catch (_: Exception) { status = "Couldn't share this reply" }
            finally { sharing = false }
        }
    }
    Column(Modifier.testTag("reply.actions")) {
        // The first icon lines up with the reply's text. A tap on another action in the row stops Auto read's
        // pending retries; Read aloud itself stops or replaces the read (contracts/message-actions.md).
        Row(Modifier.offset(x = (-15).dp), verticalAlignment = Alignment.CenterVertically) {
            CopyAction("reply.copy") { ReplySpeech.cancelRetries(); copyResponse(context, text) }
            actions.speech?.let { speech -> ReadAloudAction(reading?.phase) { haptics.tap(); ReplySpeech.toggle(context, messageId, speech) } }
            if (actions.branch != null) {
                if (branching) Box(Modifier.size(48.dp).testTag("reply.branch").semantics { contentDescription = "Branching" }, contentAlignment = Alignment.Center) {
                    if (LocalTabVisible.current) CircularProgressIndicator(Modifier.size(16.dp), color = Ink, strokeWidth = 2.dp)
                } else ReplyAction(ImpoIcons.GitBranch, "Branch", "reply.branch", onClick = ::branch)
            }
            if (actions.share != null) {
                if (sharing) Box(Modifier.size(48.dp).testTag("reply.share").semantics { contentDescription = "Sharing" }, contentAlignment = Alignment.Center) {
                    if (LocalTabVisible.current) CircularProgressIndicator(Modifier.size(16.dp), color = Ink, strokeWidth = 2.dp)
                } else ReplyAction(ImpoIcons.Share, "Share", "reply.share", onClick = ::share)
            }
            Box {
                ReplyAction(ImpoIcons.Ellipsis, "More", "reply.more") { ReplySpeech.cancelRetries(); more = true }
                DropdownMenu(more && LocalTabVisible.current, { more = false }, containerColor = LocalImpoColors.current.raisedPaper) {
                    actions.reply?.let { reply -> ReplyMenuItem("Reply", ImpoIcons.Quote) { more = false; reply() } }
                    ReplyMenuItem("Select text", ImpoIcons.TextSelect) { more = false; selection = plainResponseText(text); onSelectionChanged(true) }
                    if (actions.submitFeedback != null) {
                        HorizontalDivider(Modifier.padding(vertical = 4.dp), color = LocalImpoColors.current.border)
                        Row(Modifier.padding(horizontal = 8.dp), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                            ReplyFeedbackOptions.forEach { option ->
                                val chosen = rating == option.value
                                IconButton(onClick = { more = false; rate(option.value) },
                                    modifier = Modifier.testTag("reply.feedback.${option.value}").semantics { contentDescription = option.label; selected = chosen }) {
                                    Icon(when (replyFeedbackIcon(rating, option.value)) {
                                        ReplyFeedbackIcon.THUMBS_UP -> ImpoIcons.ThumbsUp
                                        ReplyFeedbackIcon.THUMBS_UP_FILLED -> ImpoIcons.ThumbsUpFill
                                        ReplyFeedbackIcon.THUMBS_DOWN -> ImpoIcons.ThumbsDown
                                        ReplyFeedbackIcon.THUMBS_DOWN_FILLED -> ImpoIcons.ThumbsDownFill
                                    }, null, Modifier.size(22.dp), tint = Ink)
                                }
                            }
                        }
                    }
                }
            }
        }
        status?.let { Text(it, style = MaterialTheme.typography.labelMedium, color = Muted,
            modifier = Modifier.padding(bottom = 4.dp).testTag("reply.status").semantics { liveRegion = LiveRegionMode.Polite }) }
        usage?.let { Text(it.summary, fontFamily = FontFamily.Monospace, fontSize = 11.sp, lineHeight = 15.sp, color = Muted,
            modifier = Modifier.testTag("reply.usage")) }
    }
    selection?.let { frozen -> FullResponseSelection(frozen) { selection = null; onSelectionChanged(false) } }
}

internal data class ReplyFeedbackOption(val value: String, val label: String)

/** The Feedback menu, in order. */
internal val ReplyFeedbackOptions = listOf(ReplyFeedbackOption("positive", "Good response"), ReplyFeedbackOption("negative", "Bad response"))

internal enum class ReplyFeedbackIcon { THUMBS_UP, THUMBS_UP_FILLED, THUMBS_DOWN, THUMBS_DOWN_FILLED }

/** A Feedback item's icon in the More menu: its thumb, filled once it is the saved rating. */
internal fun replyFeedbackIcon(rating: String?, option: String): ReplyFeedbackIcon = when (option) {
    "positive" -> if (rating == option) ReplyFeedbackIcon.THUMBS_UP_FILLED else ReplyFeedbackIcon.THUMBS_UP
    else -> if (rating == option) ReplyFeedbackIcon.THUMBS_DOWN_FILLED else ReplyFeedbackIcon.THUMBS_DOWN
}

/** Copy, then a check for 2 s. [copiedLabel] is what accessibility reads meanwhile. */
@Composable internal fun CopyAction(tag: String, copiedLabel: String = "Copy", copy: () -> Unit) {
    val haptics = rememberHaptics()
    var copied by remember { mutableStateOf(false) }
    VisibleLaunchedEffect(copied) { if (copied) { delay(2_000); copied = false } }
    ReplyAction(if (copied) ImpoIcons.Check else ImpoIcons.Copy, if (copied) copiedLabel else "Copy", tag) { haptics.tap(); copy(); copied = true }
}

@Composable private fun ReplyAction(icon: ImageVector, label: String, tag: String, onClick: () -> Unit) {
    IconButton(onClick = onClick, modifier = Modifier.size(48.dp).testTag(tag).semantics { contentDescription = label }) {
        Icon(icon, null, Modifier.size(18.dp), tint = QuietIcon)
    }
}

/**
 * Read aloud: the quiet `volume-2` when idle. While the reply loads or plays it is the one stop button on
 * screen, a filled forest circle (the full 32 dp button, like a selected circle button) with a white spinner
 * or `square` on it (contracts/message-actions.md).
 */
@Composable private fun ReadAloudAction(phase: ReplyReader.Phase?, onClick: () -> Unit) {
    val colors = LocalImpoColors.current
    IconButton(onClick = onClick, modifier = Modifier.size(48.dp).testTag("reply.read")
        .semantics { contentDescription = if (phase != null) "Stop reading" else "Read aloud" }) {
        if (phase == null) Icon(ImpoIcons.Volume2, null, Modifier.size(18.dp), tint = QuietIcon)
        else Box(Modifier.size(32.dp).background(colors.forest, CircleShape).testTag("reply.read.stop"), contentAlignment = Alignment.Center) {
            when (phase) {
                ReplyReader.Phase.LOADING -> if (LocalTabVisible.current) CircularProgressIndicator(Modifier.size(16.dp).testTag("reply.read.loading"), color = colors.onForest, strokeWidth = 2.dp)
                ReplyReader.Phase.PLAYING -> Icon(ImpoIcons.Square, null, Modifier.size(14.dp).testTag("reply.read.playing"), tint = colors.onForest)
            }
        }
    }
}

@Composable private fun ReplyMenuItem(label: String, icon: ImageVector, onClick: () -> Unit) {
    DropdownMenuItem(text = { Text(label, color = Ink) }, onClick = onClick, leadingIcon = { Icon(icon, null, Modifier.size(20.dp), tint = Ink) },
        modifier = Modifier.testTag("reply.menu.${label.lowercase().replace(' ', '.')}"))
}

/** The system share sheet with a public link to a reply, Rewind or post (`contracts/shares.md`). */
internal fun shareLink(context: android.content.Context, url: String, title: String) =
    context.startActivity(android.content.Intent.createChooser(android.content.Intent(android.content.Intent.ACTION_SEND).apply {
        type = "text/plain"; putExtra(android.content.Intent.EXTRA_TEXT, url)
        putExtra(android.content.Intent.EXTRA_SUBJECT, title); putExtra(android.content.Intent.EXTRA_TITLE, title)
    }, "Share"))

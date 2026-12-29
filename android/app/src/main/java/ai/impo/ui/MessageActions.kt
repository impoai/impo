package ai.impo.ui

import ai.impo.appString
import androidx.compose.ui.res.stringResource
import ai.impo.R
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
import androidx.compose.ui.window.DialogWindowProvider
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.graphics.ClipOp
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.toSize
import android.os.SystemClock
import kotlin.math.roundToInt
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import ai.impo.client.TraceLine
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
    val replyMap: (suspend (List<String>, Boolean) -> ByteArray)? = null,
    /** Main Chat only (`contracts/branches.md`): makes a branch with this request ID and opens it. */
    val branch: (suspend (String) -> Unit)? = null,
    /** A public link to the reply (`contracts/shares.md`). */
    val share: (suspend () -> ai.impo.client.ShareLink)? = null,
    val delete: (() -> Unit)? = null,
    val report: (() -> Unit)? = null,
    val saveImage: (() -> Unit)? = null,
    val openCode: (() -> Unit)? = null,
    val sticker: String? = null,
    val voiceText: Pair<Int, () -> Unit>? = null,
)

@Composable internal fun MessageActionsDialog(
    text: String, actions: ResponseMessageActions?,
    dismiss: () -> Unit, copy: (() -> Unit)?, select: (() -> Unit)?, share: (() -> Unit)?,
    plain: Boolean = false, askAgent: Pair<String, () -> Unit>? = null, fileActions: ChatFileActions? = null,
) {
    val colors = LocalImpoColors.current
    val driveLinks = LocalDriveLinks.current
    val forward = LocalMessageForward.current
    val files = remember(text, plain, driveLinks != null) { if (plain || driveLinks == null) emptyList() else ai.impo.client.DriveLink.all(text).distinctBy { it.second.itemId } }
    var choosingFile by remember(text) { mutableStateOf(false) }
    val anchor = remember { MessageMenuAnchor.take() }
    if (!LocalTabVisible.current) return
    if (choosingFile) AlertDialog(onDismissRequest = { choosingFile = false }, title = { Text(stringResource(R.string.drive_show_in_files)) },
        text = { Column {
            val unnamed = stringResource(R.string.drive_title)
            files.forEachIndexed { index, (label, link) ->
                TextButton({ choosingFile = false; dismiss(); driveLinks?.show?.invoke(link) }, Modifier.fillMaxWidth().testTag("message.menu.showInFiles.$index")) {
                    Text(label.ifBlank { unnamed }, Modifier.fillMaxWidth(), maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
            }
        } },
        confirmButton = {}, dismissButton = { TextButton({ choosingFile = false }) { Text(stringResource(R.string.common_cancel)) } })
    val actionsCard: @Composable (Modifier) -> Unit = { modifier ->
        Surface(color = colors.raisedPaper, shape = RoundedCornerShape(24.dp), modifier = modifier) {
            Column(Modifier.padding(6.dp)) {
                actions?.voiceText?.let { (label, toggle) -> MessageMenuAction(stringResource(if (label == R.string.voice_note_to_text) R.string.voice_note_text else label), "voiceText", ImpoIcons.CaseSensitive,
                    spoken = stringResource(label)) { dismiss(); toggle() } }
                actions?.reply?.let { reply -> MessageMenuAction(stringResource(R.string.message_actions_reply), "reply", ImpoIcons.Quote) { dismiss(); reply() } }
                askAgent?.let { (_, ask) ->
                    MessageMenuAction(stringResource(R.string.chat_parity_ask_impo), "askAgent", ImpoIcons.Sparkles) { dismiss(); ask() }
                }
                copy?.let { MessageMenuAction(stringResource(R.string.common_copy), "copy", ImpoIcons.Copy) { it(); dismiss() } }
                select?.let { MessageMenuAction(stringResource(R.string.message_actions_select_text), "select", ImpoIcons.TextSelect, action = it) }
                forward?.let { MessageMenuAction(stringResource(R.string.forward_action), "forward", ImpoIcons.Send) { dismiss(); it.forward() } }
                share?.let { MessageMenuAction(stringResource(R.string.common_share), "share", ImpoIcons.Share) { dismiss(); it() } }
                actions?.saveImage?.let { save -> MessageMenuAction(stringResource(R.string.image_save_to_photos), "saveToPhotos", ImpoIcons.Image) { dismiss(); save() } }
                actions?.openCode?.let { open -> MessageMenuAction(stringResource(R.string.image_open_qr_code), "openCode", ImpoIcons.Maximize) { dismiss(); open() } }
                actions?.sticker?.let { id ->
                    val saved by ai.impo.data.StickerStore.saved.collectAsState()
                    if (saved.any { it.id == id }) MessageMenuAction(stringResource(R.string.stickers_in_my_stickers), "stickerSaved", ImpoIcons.Check, Muted) { dismiss() }
                    else MessageMenuAction(stringResource(R.string.stickers_add), "addSticker", ImpoIcons.Plus) { dismiss(); ai.impo.data.StickerStore.add(id) }
                }
                fileActions?.let { file ->
                    file.showInFiles?.let { show ->
                        MessageMenuAction(stringResource(R.string.drive_show_in_files), "showInFiles", ImpoIcons.Folder) { dismiss(); show() }
                    }
                }
                if (files.isNotEmpty()) MessageMenuAction(stringResource(R.string.drive_show_in_files), "showInFiles", ImpoIcons.Folder) {
                    val only = files.singleOrNull()
                    if (only != null) { dismiss(); driveLinks?.show?.invoke(only.second) } else choosingFile = true
                }
                fileActions?.let { file ->
                    MessageMenuAction(stringResource(R.string.drive_download), "download", ImpoIcons.Download) { dismiss(); file.download() }
                }
                forward?.let { MessageMenuAction(stringResource(R.string.common_select), "selectMessages", ImpoIcons.CircleCheck) { dismiss(); it.select() } }
                actions?.report?.let { report -> MessageMenuAction(stringResource(R.string.report_action), "report", ImpoIcons.Flag) { dismiss(); report() } }
                actions?.delete?.let { delete ->
                    MessageMenuAction(stringResource(R.string.common_delete), "delete", ImpoIcons.Trash2, colors.destructive) { dismiss(); delete() }
                }
            }
        }
    }
    if (anchor != null) Dialog(onDismissRequest = dismiss, properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        InPlaceMessageMenu(anchor, dismiss) { actionsCard(Modifier.width(260.dp).verticalScroll(rememberScrollState()).pointerInput(Unit) { detectTapGestures { } }) }
    } else Dialog(onDismissRequest = dismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        BoxWithConstraints(Modifier.fillMaxWidth().fillMaxHeight(.94f).padding(horizontal = 16.dp)) {
            val previewMax = (maxHeight - 318.dp).coerceAtLeast(80.dp)
            Column(Modifier.align(Alignment.Center).widthIn(max = 720.dp).fillMaxWidth().verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (fileActions == null && text.isNotBlank()) Surface(color = colors.raisedPaper, shape = RoundedCornerShape(22.dp)) {
                    Box(Modifier.fillMaxWidth().heightIn(max = previewMax).verticalScroll(rememberScrollState()).padding(16.dp).testTag("message.menu.preview")) {
                        if (plain) Text(text, style = ChatText, color = colors.ink)
                        else RichResponse(text, showActions = false, selectable = false, chat = true)
                    }
                }
                actionsCard(Modifier.fillMaxWidth(.68f))
            }
        }
    }
}

internal object MessageMenuAnchor {
    private var bounds: Rect? = null
    private var at = 0L

    fun record(rect: Rect) { bounds = rect; at = SystemClock.uptimeMillis() }

    fun take(): Rect? = bounds?.takeIf { SystemClock.uptimeMillis() - at < 2_000 }.also { bounds = null }
}

@Composable internal fun Modifier.messageMenuAnchor(): Modifier {
    val placed = remember { arrayOfNulls<LayoutCoordinates>(1) }
    return onGloballyPositioned { placed[0] = it }.pointerInput(Unit) {
        awaitEachGesture {
            awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
            placed[0]?.takeIf { it.isAttached }?.let { MessageMenuAnchor.record(Rect(it.localToScreen(Offset.Zero), it.size.toSize())) }
        }
    }
}

@Composable private fun InPlaceMessageMenu(anchor: Rect, dismiss: () -> Unit, card: @Composable () -> Unit) {
    val view = LocalView.current
    SideEffect { (view.parent as? DialogWindowProvider)?.window?.setDimAmount(0f) }
    var origin by remember { mutableStateOf<Offset?>(null) }
    val insets = WindowInsets.safeDrawing
    Box(Modifier.fillMaxSize().onGloballyPositioned { origin = it.localToScreen(Offset.Zero) }
        .pointerInput(Unit) { detectTapGestures { dismiss() } }.testTag("message.menu.scrim")) {
        val hole = origin?.let { anchor.translate(-it) } ?: return@Box
        Canvas(Modifier.fillMaxSize()) {
            val radius = 12.dp.toPx()
            val cut = Path().apply { addRoundRect(RoundRect(hole, CornerRadius(radius))) }
            clipPath(cut, ClipOp.Difference) { drawRect(Color.Black.copy(alpha = .32f)) }
        }
        Layout(content = card, modifier = Modifier.fillMaxSize()) { measurables, constraints ->
            val margin = 12.dp.roundToPx()
            val gap = 8.dp.roundToPx()
            val top = insets.getTop(this) + margin
            val bottom = constraints.maxHeight - insets.getBottom(this) - margin
            val menu = measurables.first().measure(constraints.copy(minWidth = 0, minHeight = 0, maxHeight = (bottom - top).coerceAtLeast(0)))
            val left = insets.getLeft(this, layoutDirection) + margin
            val right = constraints.maxWidth - insets.getRight(this, layoutDirection) - margin
            val below = hole.bottom.roundToInt() + gap
            val above = hole.top.roundToInt() - gap - menu.height
            val y = when {
                below + menu.height <= bottom -> below
                above >= top -> above
                else -> (bottom - menu.height).coerceAtLeast(top)
            }
            val end = hole.center.x > constraints.maxWidth / 2f
            val x = (if (end) hole.right.roundToInt() - menu.width else hole.left.roundToInt()).coerceIn(left, (right - menu.width).coerceAtLeast(left))
            layout(constraints.maxWidth, constraints.maxHeight) { menu.place(x, y) }
        }
    }
}

@Composable internal fun ConversationMessageMenu(
    text: String, plain: Boolean, reply: (() -> Unit)?, select: (() -> Unit)?, askAgent: Pair<String, () -> Unit>? = null,
    delete: (() -> Unit)? = null, copy: (() -> Unit)? = null, share: (() -> Unit)? = null,
    copyable: Boolean = true, report: (() -> Unit)? = null, saveImage: (() -> Unit)? = null, openCode: (() -> Unit)? = null,
    sticker: String? = null, voiceText: Pair<Int, () -> Unit>? = null,
    content: @Composable ((() -> Unit)?) -> Unit,
) {
    val context = LocalContext.current
    var menu by remember { mutableStateOf<String?>(null) }
    var file by remember { mutableStateOf<ChatFileSelection?>(null) }
    val fileAction = rememberChatFileActionState()
    CompositionLocalProvider(LocalChatFileMenu provides { selected ->
        file = selected
        menu = text.ifBlank { selected.file.name }
    }) {
        Box(Modifier.messageMenuAnchor()) { content(if (text.isBlank() && voiceText == null) null else { { file = null; menu = text } }) }
    }
    ChatFileActionNotice(fileAction)
    menu?.let { frozen ->
        fun readable() = if (plain) frozen else plainResponseText(frozen)
        MessageActionsDialog(frozen, ResponseMessageActions(reply = reply, delete = delete, report = report, saveImage = saveImage, openCode = openCode, sticker = sticker,
            voiceText = voiceText?.takeIf { file == null }),
            dismiss = { menu = null }, copy = if (copyable && frozen.isNotBlank()) copy ?: { copyPlainText(context, readable()) } else null,
            select = select?.let { start -> { menu = null; start() } }, share = share ?: if (frozen.isBlank()) null else ({ sharePlainText(context, readable()) }),
            plain = plain, askAgent = askAgent, fileActions = file?.let(fileAction.actions))
    }
}

@Composable private fun MessageMenuAction(label: String, tag: String, icon: ImageVector, tint: androidx.compose.ui.graphics.Color = Ink, spoken: String = label, action: () -> Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min = 50.dp).clickable(role = Role.Button, onClick = action)
        .testTag("message.menu.$tag").padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
        Icon(icon, null, Modifier.size(22.dp), tint = tint)
        Text(label, Modifier.semantics { if (spoken != label) contentDescription = spoken }, style = MaterialTheme.typography.bodyLarge, color = tint)
    }
}

/**
 * The visible row under a finished reply (`contracts/message-actions.md`): Copy, Read aloud,
 * Reply, Share and More, whose menu has Branch (Main Chat only) and ends with Good and Bad response, then the usage line when the server sent one.
 * It sits after the reply's files and cards.
 */
@Composable internal fun ReplyActions(
    messageId: String, text: String, actions: ResponseMessageActions, usage: MessageUsage?, feedbackVersion: Int, selectText: () -> Unit,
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
    var partialLink by remember(messageId) { mutableStateOf<ai.impo.client.ShareLink?>(null) }
    val requests = remember(messageId) { mutableMapOf<String, String>() }
    val reading = ReplySpeech.state.collectAsState().value?.takeIf { it.messageId == messageId }
    VisibleLaunchedEffect(status) { if (status != null) { delay(3_000); status = null } }
    VisibleLaunchedEffect(messageId, feedbackVersion) {
        val load = actions.loadFeedback ?: return@VisibleLaunchedEffect
        try { val saved = load(); if (!saving) rating = saved }
        catch (error: CancellationException) { throw error }
        catch (_: Exception) { }
    }
    VisibleLaunchedEffect(messageId) { ReplySpeech.failures.collect { if (it == messageId) status = appString(R.string.message_actions_couldnt_read_this_reply_aloud) } }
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
            catch (_: Exception) { rating = previous; status = appString(R.string.message_actions_could_not_save_feedback) }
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
            catch (_: Exception) { status = appString(R.string.message_actions_couldnt_branch_this_reply) }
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
            try { val link = make(); if ((link.omittedFiles ?: 0) > 0) partialLink = link else if (tabVisible) shareLink(context, link.url, link.title) }
            catch (error: CancellationException) { throw error }
            catch (_: Exception) { status = appString(R.string.message_actions_couldnt_share_this_reply) }
            finally { sharing = false }
        }
    }
    partialLink?.takeIf { tabVisible }?.let { link ->
        val left = link.omittedFiles ?: 0
        AlertDialog(onDismissRequest = { partialLink = null }, title = { Text(appString(R.string.share_files_left_out_title)) },
            text = { Text(ai.impo.appQuantity(R.plurals.share_files_left_out, left, left), Modifier.testTag("reply.share.omitted")) },
            confirmButton = { TextButton({ partialLink = null; shareLink(context, link.url, link.title) }) { Text(appString(R.string.common_share)) } },
            dismissButton = { TextButton({ partialLink = null }) { Text(appString(R.string.common_cancel)) } })
    }
    Column(Modifier.testTag("reply.actions")) {
        // The first icon lines up with the reply's text. A tap on another action in the row stops Auto read's
        // pending retries; Read aloud itself stops or replaces the read (contracts/message-actions.md).
        Row(Modifier.offset(x = (-15).dp), verticalAlignment = Alignment.CenterVertically) {
            CopyAction("reply.copy") { ReplySpeech.cancelRetries(); copyResponse(context, text) }
            actions.speech?.let { speech -> ReadAloudAction(reading?.phase) { haptics.tap(); ReplySpeech.toggle(context, messageId, speech) } }
            actions.reply?.let { reply -> ReplyAction(ImpoIcons.Quote, appString(R.string.message_actions_reply), "reply.reply") { ReplySpeech.cancelRetries(); haptics.tap(); reply() } }
            if (actions.share != null) {
                if (sharing) Box(Modifier.size(48.dp).testTag("reply.share").semantics { contentDescription = appString(R.string.message_actions_sharing) }, contentAlignment = Alignment.Center) {
                    if (LocalTabVisible.current) CircularProgressIndicator(Modifier.size(16.dp), color = Ink, strokeWidth = 2.dp)
                } else ReplyAction(ImpoIcons.Share, appString(R.string.common_share), "reply.share", onClick = ::share)
            }
            Box {
                if (branching) IconButton({ ReplySpeech.cancelRetries(); more = true }, Modifier.size(48.dp).testTag("reply.more")
                    .semantics { contentDescription = appString(R.string.message_actions_more); stateDescription = appString(R.string.message_actions_branching) }) {
                    if (LocalTabVisible.current) CircularProgressIndicator(Modifier.size(16.dp), color = Ink, strokeWidth = 2.dp)
                } else ReplyAction(ImpoIcons.Ellipsis, appString(R.string.message_actions_more), "reply.more") { ReplySpeech.cancelRetries(); more = true }
                DropdownMenu(more && LocalTabVisible.current, { more = false }, containerColor = LocalImpoColors.current.raisedPaper) {
                    if (actions.branch != null) ReplyMenuItem(appString(R.string.message_actions_branch), "branch", ImpoIcons.GitBranch) { more = false; branch() }
                    ReplyMenuItem(appString(R.string.message_actions_select_text), "select.text", ImpoIcons.TextSelect) { more = false; selectText() }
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
        usage?.let { Text((if (ai.impo.chineseInterface()) it.copy(model = null) else it).summary, fontFamily = FontFamily.Monospace, fontSize = 11.sp, lineHeight = 15.sp, color = Muted,
            modifier = Modifier.testTag("reply.usage")) }
    }
}

@Composable internal fun ReplyTrace(trace: TraceLine, end: Boolean = false) {
    val context = LocalContext.current
    val haptics = rememberHaptics()
    var copied by remember(trace) { mutableStateOf(false) }
    VisibleLaunchedEffect(copied) { if (copied) { delay(2_000); copied = false } }
    Row(Modifier.fillMaxWidth().testTag("reply.trace"), horizontalArrangement = if (end) Arrangement.End else Arrangement.Start, verticalAlignment = Alignment.CenterVertically) {
        Text(trace.label, fontFamily = FontFamily.Monospace, fontSize = 11.sp, lineHeight = 15.sp, color = Muted,
            maxLines = 1, overflow = TextOverflow.MiddleEllipsis, modifier = Modifier.weight(1f, fill = false))
        IconButton(onClick = { haptics.tap(); copyPlainText(context, trace.id); copied = true },
            modifier = Modifier.size(36.dp).testTag("reply.trace.copy").semantics { contentDescription = if (copied) appString(R.string.message_actions_copied) else appString(R.string.message_actions_copy_trace_id) }) {
            Icon(if (copied) ImpoIcons.Check else ImpoIcons.Copy, null, Modifier.size(14.dp), tint = QuietIcon)
        }
    }
}

internal data class ReplyFeedbackOption(val value: String, val label: String)

/** The Feedback menu, in order. */
internal val ReplyFeedbackOptions get() = listOf(ReplyFeedbackOption("positive", appString(R.string.message_actions_good_response)), ReplyFeedbackOption("negative", appString(R.string.message_actions_bad_response)))

internal enum class ReplyFeedbackIcon { THUMBS_UP, THUMBS_UP_FILLED, THUMBS_DOWN, THUMBS_DOWN_FILLED }

/** A Feedback item's icon in the More menu: its thumb, filled once it is the saved rating. */
internal fun replyFeedbackIcon(rating: String?, option: String): ReplyFeedbackIcon = when (option) {
    "positive" -> if (rating == option) ReplyFeedbackIcon.THUMBS_UP_FILLED else ReplyFeedbackIcon.THUMBS_UP
    else -> if (rating == option) ReplyFeedbackIcon.THUMBS_DOWN_FILLED else ReplyFeedbackIcon.THUMBS_DOWN
}

/** Copy, then a check for 2 s. [copiedLabel] is what accessibility reads meanwhile. */
@Composable internal fun CopyAction(tag: String, copiedLabel: String = appString(R.string.common_copy), copy: () -> Unit) {
    val haptics = rememberHaptics()
    var copied by remember { mutableStateOf(false) }
    VisibleLaunchedEffect(copied) { if (copied) { delay(2_000); copied = false } }
    ReplyAction(if (copied) ImpoIcons.Check else ImpoIcons.Copy, if (copied) copiedLabel else appString(R.string.common_copy), tag) { haptics.tap(); copy(); copied = true }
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
        .semantics { contentDescription = if (phase != null) appString(R.string.message_actions_stop_reading) else appString(R.string.message_actions_read_aloud) }) {
        if (phase == null) Icon(ImpoIcons.Volume2, null, Modifier.size(18.dp), tint = QuietIcon)
        else Box(Modifier.size(32.dp).background(colors.forest, CircleShape).testTag("reply.read.stop"), contentAlignment = Alignment.Center) {
            when (phase) {
                ReplyReader.Phase.LOADING -> if (LocalTabVisible.current) CircularProgressIndicator(Modifier.size(16.dp).testTag("reply.read.loading"), color = colors.onForest, strokeWidth = 2.dp)
                ReplyReader.Phase.PLAYING -> Icon(ImpoIcons.Square, null, Modifier.size(14.dp).testTag("reply.read.playing"), tint = colors.onForest)
            }
        }
    }
}

@Composable private fun ReplyMenuItem(label: String, tag: String, icon: ImageVector, onClick: () -> Unit) {
    DropdownMenuItem(text = { Text(label, color = Ink) }, onClick = onClick, leadingIcon = { Icon(icon, null, Modifier.size(20.dp), tint = Ink) },
        modifier = Modifier.testTag("reply.menu.$tag"))
}

/** The system share sheet with a public link to a reply, Rewind or post (`contracts/shares.md`). */
internal fun shareLink(context: android.content.Context, url: String, title: String) =
    context.startActivity(android.content.Intent.createChooser(android.content.Intent(android.content.Intent.ACTION_SEND).apply {
        type = "text/plain"; putExtra(android.content.Intent.EXTRA_TEXT, url)
        putExtra(android.content.Intent.EXTRA_SUBJECT, title); putExtra(android.content.Intent.EXTRA_TITLE, title)
    }, appString(R.string.common_share)))

package ai.impo.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.collectIsDraggedAsState
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.compose.ui.graphics.graphicsLayer
import ai.impo.R
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.repeatOnLifecycle
import ai.impo.client.ApiException
import ai.impo.nativebridge.RecordedVoiceClip
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import ai.impo.client.ConversationState
import ai.impo.client.UploadedAttachment
import ai.impo.client.DeliveredFile
import java.io.File
import ai.impo.data.AppState
import ai.impo.data.AppViewModel

@Composable fun ChatScreen(vm: AppViewModel, state: AppState, go: (String) -> Unit, onOpenSidebar: () -> Unit, interactive: Boolean = true) {
    val conversation = state.chat?.state?.collectAsStateWithLifecycle()?.value ?: ConversationState()
    val owner = state.account?.requestScope
    val session = state.chat
    val registeredDeviceId by vm.devices.deviceId.collectAsStateWithLifecycle()
    var replyQuote by remember(owner, session) { mutableStateOf<String?>(null) }
    var searchOpen by rememberSaveable { mutableStateOf(false) }
    var search by rememberSaveable { mutableStateOf("") }
    Column(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onOpenSidebar, modifier = Modifier.testTag("chat.sidebar")) { Icon(ImpoIcons.Menu, "Open sidebar") }
            Row(Modifier.weight(1f).heightIn(min = 44.dp).testTag("assistant.open").clickable { go("assistant") }, verticalAlignment = Alignment.CenterVertically) {
                AssistantAvatar(state.profile.avatar, 28)
                Text(state.profile.assistantName, style = MaterialTheme.typography.titleMedium, maxLines = 1, modifier = Modifier.padding(start = 8.dp))
            }
            IconButton(onClick = { searchOpen = !searchOpen; if (!searchOpen) search = "" }) { Icon(ImpoIcons.Search, "Search conversation") }
            IconButton(onClick = { go("settings") }, modifier = Modifier.testTag("settings.open")) { Icon(ImpoIcons.Settings, "Settings") }
        }
        if (searchOpen) OutlinedTextField(search, { search = it }, label = { Text("Search this conversation") }, singleLine = true, modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp))
        ConversationBody(conversation, search, Modifier.weight(1f), state.profile.assistantName, vm::downloadFile, onReply = { if (vm.state.value.account?.requestScope == owner) replyQuote = it }, opening = {
            MainChatOpening(state.profile.displayName, state.profile.assistantName, enabled = !conversation.sending) { if (vm.state.value.account?.requestScope == owner && vm.state.value.chat === session) vm.send(it) }
        }, feedbackActions = { id ->
            ResponseMessageActions(loadFeedback = {
                if (vm.state.value.account?.requestScope != owner) throw ai.impo.client.AccountChangedException()
                vm.messageFeedback(id)?.rating
            }, submitFeedback = { rating, requestID ->
                if (vm.state.value.account?.requestScope != owner) throw ai.impo.client.AccountChangedException()
                vm.submitMessageFeedback(id, rating, requestID).rating
            })
        }, loadOlder = { if (vm.state.value.account?.requestScope == owner && vm.state.value.chat === session) vm.loadOlderChat() }, below = { messageId ->
            // A device request sits under the reply whose read timed out.
            state.deviceRecoveries.recoveries.filter { it.messageId == messageId }.forEach { recovery ->
                DeviceRecoveryLine(recovery, state.deviceRecoveries, registeredDeviceId, interactive, vm::continueDeviceRecovery, vm::cancelDeviceRecovery,
                    { go("connections") }, canContinue = !conversation.sending && !conversation.hasPendingMessage)
            }
        }) {
            if (vm.state.value.account?.requestScope == owner && vm.state.value.chat === session) vm.send(it) }
        ComposerNotices(conversation, state.errors["chat"], { vm.retryChat() }, { vm.reloadChat() })
        MessageComposer(vm, conversation, { text, files -> vm.send(text, attachmentIds = files) }, { vm.cancelChat() }, "chat", session != null,
            owner to session, { vm.state.value.account?.requestScope == owner && vm.state.value.chat === session }, interactive, replyQuote, { replyQuote = null })
    }
}
@Composable fun TaskConversationScreen(vm: AppViewModel, state: AppState, taskId: String, back: () -> Unit) {
    val conversation = state.taskSession?.state?.collectAsStateWithLifecycle()?.value ?: ConversationState(loading = true)
    val owner = state.account?.requestScope
    val session = state.taskSession
    val gadget = state.gadgets.firstOrNull { it.conversation?.taskId == taskId }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(owner, taskId) { vm.refreshGadgets() }
    LaunchedEffect(owner, gadget?.pairingId, lifecycle) {
        if (gadget != null) lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            while (true) { delay(10_000); vm.refreshGadgets() }
        }
    }
    var replyQuote by remember(owner, session) { mutableStateOf<String?>(null) }
    Column(Modifier.fillMaxSize()) {
        PageHeader(gadget?.name ?: conversation.title?.takeIf { it.isNotBlank() } ?: "Conversation", back = back,
            actions = { gadget?.let { GadgetConnectionStatus(it, Modifier.testTag("gadget.status.chat"), stale = state.errors["gadgets"] != null) } })
        ConversationBody(conversation, "", Modifier.weight(1f), state.profile.assistantName, vm::downloadFile, onReply = { if (vm.state.value.account?.requestScope == owner) replyQuote = it }, feedbackActions = { id ->
            ResponseMessageActions(loadFeedback = {
                if (vm.state.value.account?.requestScope != owner) throw ai.impo.client.AccountChangedException()
                vm.messageFeedback(id)?.rating
            }, submitFeedback = { rating, requestID ->
                if (vm.state.value.account?.requestScope != owner) throw ai.impo.client.AccountChangedException()
                vm.submitMessageFeedback(id, rating, requestID).rating
            })
        }, loadOlder = { if (vm.state.value.account?.requestScope == owner && vm.state.value.taskSession === session) vm.loadOlderChat(true) }) {
            if (vm.state.value.account?.requestScope == owner && vm.state.value.taskSession === session) vm.send(it, true) }
        ComposerNotices(conversation, state.errors["task"], { vm.retryChat(true) }, { vm.reloadChat(true) })
        MessageComposer(vm, conversation, { text, files -> vm.send(text, true, files) }, { vm.cancelChat(true) }, "task", session != null,
            owner to session, { vm.state.value.account?.requestScope == owner && vm.state.value.taskSession === session }, replyQuote = replyQuote, consumeReply = { replyQuote = null })
    }
}
@Composable internal fun ConversationBody(conversation: ConversationState, search: String, modifier: Modifier, assistant: String,
    download: suspend (DeliveredFile) -> File, onReply: (String) -> Unit = {}, feedbackActions: ((String) -> ResponseMessageActions)? = null,
    loadOlder: (() -> Unit)? = null, opening: (@Composable () -> Unit)? = null, below: @Composable (String) -> Unit = {}, send: (String) -> Unit) {
    val list = rememberLazyListState()
    var follow by remember { mutableStateOf(true) }
    var selecting by remember { mutableStateOf(emptySet<String>()) }
    val unread = remember(conversation.conversationId) { UnreadMessages() }
    var unreadCount by remember(conversation.conversationId) { mutableIntStateOf(0) }
    val dragging by list.interactionSource.collectIsDraggedAsState()
    val messages = remember(conversation.messages, search) { conversation.messages.filter { search.isBlank() || it.text.contains(search, true) } }
    val dayContext = rememberChatDayContext()
    val dayLabels = remember(messages, dayContext) { chatDayLabels(messages, dayContext) }
    val messageIds = remember(messages) { messages.map { it.id } }
    val dayPresentation = remember(conversation.conversationId, search) { ChatDayPresentation() }
    val dayAnchor = remember(messageIds, dayLabels) {
        // LazyColumn keeps the keyed row in place. When a same-day page removes that
        // row's former heading, also keep its message body at the same screen offset.
        val prepended = dayPresentation.ids.firstOrNull()?.let { messageIds.indexOf(it) > 0 } == true
        val visible = if (prepended && !follow) list.layoutInfo.visibleItemsInfo.firstOrNull { it.key in dayPresentation.ids } else null
        val id = visible?.key as? String
        if (visible != null && id != null && dayPresentation.labels[id] != null && dayLabels[id] == null) {
            val earlierRow = if (conversation.hasOlder && search.isBlank() && loadOlder != null) 1 else 0
            ChatDayScrollAnchor(messageIds.indexOf(id) + earlierRow, -visible.offset - (dayPresentation.heights[id] ?: 0))
        } else null
    }
    SideEffect {
        if (dayPresentation.ids != messageIds) dayAnchor?.let { list.requestScrollToItem(it.index, it.scrollOffset) }
        dayPresentation.ids = messageIds
        dayPresentation.labels = dayLabels
        dayPresentation.heights.keys.retainAll(messageIds.toSet())
    }
    val visiblePendingVoice = conversation.pendingVoice?.takeIf { search.isBlank() }
    val initialLoading = conversation.loading && conversation.conversationId == null
    val visibleIds by remember { derivedStateOf { list.layoutInfo.visibleItemsInfo.mapNotNull { it.key as? String }.toSet() } }
    LaunchedEffect(messages.map { it.id to it.sequence }, follow, visibleIds) {
        unreadCount = unread.update(messages.map { it.id to it.sequence }, follow, visibleIds)
    }
    LaunchedEffect(dragging) { if (dragging) follow = false }
    LaunchedEffect(list) { snapshotFlow { list.isScrollInProgress || list.canScrollForward }.collect { if (!it) follow = true } }
    LaunchedEffect(messages.lastOrNull()?.text, messages.size, visiblePendingVoice, follow, selecting) {
        if (follow && selecting.isEmpty() && (messages.isNotEmpty() || visiblePendingVoice != null)) {
            // Scaffold can compose this effect during measurement. Scroll after that pass.
            withFrameNanos { }
            if (list.layoutInfo.totalItemsCount == 0) return@LaunchedEffect
            list.scrollToItem(list.layoutInfo.totalItemsCount - 1)
            list.layoutInfo.visibleItemsInfo.lastOrNull()?.let { last ->
                list.scrollBy((last.offset + last.size - list.layoutInfo.viewportEndOffset).coerceAtLeast(0).toFloat())
            }
        }
    }
    Column(modifier) {
        // Foreground history synchronization must not look like a new reply.
        if (initialLoading || conversation.historyHydrating) Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
            ImpoLoading("Loading conversation…")
        }
        LazyColumn(Modifier.weight(1f).fillMaxWidth().testTag("conversation.messages"), state = list,
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 16.dp), verticalArrangement = Arrangement.spacedBy(24.dp)) {
            if (messages.isEmpty() && !initialLoading && visiblePendingVoice == null) item {
                if (search.isBlank() && opening != null) opening()
                else EmptyState(if (search.isBlank()) "What's on your mind today?" else "No messages found",
                    if (search.isBlank()) "Ask $assistant to think with you, plan your day, or take something off your plate." else "")
            }
            if (conversation.hasOlder && search.isBlank() && loadOlder != null) item(key = "older") {
                Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                    if (conversation.loadingOlder) ImpoLoading("Loading earlier messages…")
                    else TextButton(onClick = loadOlder, modifier = Modifier.testTag("conversation.older")) { Text("Load earlier messages") }
                }
            }
            items(messages, key = { it.id }) { message ->
                Column(Modifier.fillMaxWidth()) {
                    dayLabels[message.id]?.let { label ->
                        ChatDaySeparator(label, Modifier.testTag("conversation.day.${message.id}")
                            .onSizeChanged { dayPresentation.heights[message.id] = it.height })
                    }
                    if (message.role == "user") Surface(Modifier.align(Alignment.End).widthIn(max = 340.dp),
                        shape = RoundedCornerShape(topStart = 12.dp, topEnd = 12.dp, bottomStart = 12.dp, bottomEnd = 4.dp),
                        color = RaisedPaper, border = androidx.compose.foundation.BorderStroke(.5.dp, Border)) {
                        Column(Modifier.padding(12.dp)) {
                            if (message.text.isNotBlank()) SelectionContainer { Text(message.text, style = MaterialTheme.typography.bodySmall) }
                            if (message.files.isNotEmpty()) DeliveredFiles(message.files, download)
                        }
                    } else {
                        if (message.text.isNotBlank()) RichResponse(message.text, Modifier.fillMaxWidth(), message.status in setOf("queued", "running", "waiting_device"), onSelectionChanged = { active -> selecting = if (active) selecting + message.id else selecting - message.id },
                            messageActions = (feedbackActions?.invoke(message.id) ?: ResponseMessageActions()).copy(reply = { onReply(message.text) }))
                        else if (conversation.busy && message.status in setOf("queued", "running", "waiting_device") && conversation.pendingVoice == null && message.files.isEmpty() && message.actions.isEmpty() && message.generatedUI.isEmpty()) ImpoLoading("Thinking…", size = 24.dp)
                        if (message.files.isNotEmpty()) DeliveredFiles(message.files, download)
                        if (message.actions.isNotEmpty()) ClientActions(message.actions)
                        if (message.generatedUI.isNotEmpty()) GeneratedUICards(message.generatedUI, !conversation.sending && !conversation.hasPendingMessage, send)
                        if (message.status in setOf("failed", "cancelled")) Text(if (message.status == "failed") "Reply failed" else "Reply stopped", style = MaterialTheme.typography.labelSmall, color = Muted,
                            modifier = Modifier.testTag("conversation.status.${message.id}"))
                        below(message.id)
                    }
                }
            }
            visiblePendingVoice?.let { voice -> item(key = "voice:${voice.clientMessageId}") {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    Surface(shape = RoundedCornerShape(topStart = 12.dp, topEnd = 12.dp, bottomStart = 12.dp, bottomEnd = 4.dp),
                        color = RaisedPaper, border = androidx.compose.foundation.BorderStroke(.5.dp, Border),
                        modifier = Modifier.testTag("chat.voice.pending")) {
                        Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            if (voice.transcribing) ImpoLoadingIndicator(Modifier.size(16.dp))
                            Text(if (voice.transcribing) "Transcribing…" else "Voice message saved", style = MaterialTheme.typography.bodyLarge)
                        }
                    }
                }
            } }
            if (conversation.busy && conversation.steps.isNotEmpty()) item {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) { conversation.steps.takeLast(4).forEach { step ->
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(if (step.status == "completed") ImpoIcons.Check else ImpoIcons.Ellipsis, null, Modifier.size(16.dp), tint = Muted)
                        Text(step.activitySummary, style = MaterialTheme.typography.bodySmall, color = Muted, maxLines = 1,
                            overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis, modifier = Modifier.padding(start = 6.dp))
                    }
                } }
            }
        }
        if (!follow && messages.isNotEmpty()) TextButton(onClick = { follow = true }, modifier = Modifier.align(Alignment.CenterHorizontally).testTag("conversation.latest")) {
            Icon(ImpoIcons.ArrowDown, null)
            Text(if (unreadCount > 0) "$unreadCount new ${if (unreadCount == 1) "message" else "messages"}" else "Latest reply")
        }
    }
}
/** Problems with what is being sent, and with the connection, sit directly above the input as thin lines. */
@Composable internal fun ComposerNotices(conversation: ConversationState, error: String?, retry: () -> Unit, reload: () -> Unit) {
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp)) {
        if (conversation.connectionLost) NoticeLine(if (conversation.loading) "Reconnecting…" else "Can't reach Impo", "chat.connection",
            if (conversation.loading) null else "Reload" to reload)
        if (conversation.hasPendingMessage && !conversation.sending) NoticeLine(conversation.sendError
            ?: if (conversation.pendingVoice != null) "Voice message saved. Retry sends it once." else "Couldn't confirm your message. Retry sends it once.",
            "chat.pending", "Retry" to retry, actionTag = "chat.retry")
        else conversation.sendError?.let { NoticeLine(it, "chat.sendError") }
        error?.let { NoticeLine(it, "chat.error") }
    }
}
@Composable private fun NoticeLine(text: String, tag: String, action: Pair<String, () -> Unit>? = null, actionTag: String = "$tag.action") {
    Row(Modifier.fillMaxWidth().testTag(tag), verticalAlignment = Alignment.CenterVertically) {
        Text(text, style = MaterialTheme.typography.bodySmall, color = Muted, modifier = Modifier.weight(1f).padding(vertical = 4.dp))
        action?.let { (label, run) -> TextButton(onClick = run, modifier = Modifier.heightIn(min = 44.dp).testTag(actionTag)) { Text(label) } }
    }
}
@Composable private fun MessageComposer(vm: AppViewModel, conversation: ConversationState, send: (String, List<String>) -> Unit, cancel: () -> Unit,
    prefix: String, available: Boolean, sessionKey: Any?, isCurrent: () -> Boolean, interactive: Boolean = true, replyQuote: String? = null, consumeReply: () -> Unit = {}) {
    var text by rememberSaveable(sessionKey) { mutableStateOf("") }
    var replyRevision by remember(sessionKey) { mutableIntStateOf(0) }
    LaunchedEffect(replyQuote) {
        if (replyQuote != null && isCurrent()) { text = messageReplyDraft(replyQuote, text); replyRevision++; consumeReply() }
    }
    var files by remember(sessionKey) { mutableStateOf(emptyList<UploadedAttachment>()) }
    val appState by vm.state.collectAsStateWithLifecycle()
    val suggestion = appState.pendingBriefDraft.takeIf { prefix == "chat" }
    var chooseDraft by remember(sessionKey) { mutableStateOf(false) }
    LaunchedEffect(suggestion) {
        if (suggestion != null && isCurrent()) {
            if (text.isBlank()) { text = suggestion; vm.consumeBriefDraft() } else chooseDraft = true
        }
    }
    if (chooseDraft && suggestion != null) AlertDialog(onDismissRequest = { chooseDraft = false; vm.consumeBriefDraft() },
        title = { Text("Use this Today suggestion?") }, text = { Text("You already have a message in progress. Nothing will be sent automatically.") },
        confirmButton = { TextButton(onClick = { if (isCurrent()) text = suggestion; chooseDraft = false; vm.consumeBriefDraft() }) { Text("Replace draft") } },
        dismissButton = { TextButton(onClick = { chooseDraft = false; vm.consumeBriefDraft() }) { Text("Keep current draft") } })
    ServerVoiceComposer(vm, text, { text = it }, conversation.activeSubmissionIds.isNotEmpty() || (conversation.busy && conversation.pendingVoice == null),
        !conversation.hasPendingMessage && available && !conversation.loading, { value -> val selected = files; send(value, selected.map { it.id }); files = emptyList() }, cancel, prefix, sessionKey, isCurrent,
        sendVoiceToChat = prefix == "chat", allowVoice = available && interactive, admissionPending = conversation.pendingVoice?.transcribing == true, placeholder = if (prefix == "chat") "Chat or hold to speak..." else "Chat or hold to speak…",
        attachments = files, onAttachmentsChange = { files = it }, focusRequest = replyRevision)
}

/** Only draft transcription follows the view lifecycle. A released Chat command is durable. */
@Composable internal fun ServerVoiceComposer(vm: AppViewModel, value: String, onValueChange: (String) -> Unit, busy: Boolean, allowSend: Boolean,
    send: (String) -> Unit, cancel: () -> Unit, prefix: String, sessionKey: Any?, isCurrent: () -> Boolean,
    sendVoiceToChat: Boolean, allowVoice: Boolean = true, admissionPending: Boolean = false,
    inputTag: String = "$prefix.input", placeholder: String = "Chat or hold to speak…", maxLength: Int = 32768, showSendControl: Boolean = true, attachments: List<UploadedAttachment> = emptyList(),
    onAttachmentsChange: (List<UploadedAttachment>) -> Unit = {}, onAttachmentBlocked: (Boolean) -> Unit = {}, focusRequest: Int = 0, clearOnSend: Boolean = true) {
    var attachmentBlocked by remember(sessionKey) { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val appState by vm.state.collectAsStateWithLifecycle()
    val owner = appState.account?.requestScope
    var job by remember(sessionKey) { mutableStateOf<Job?>(null) }
    var pending by remember(sessionKey) { mutableStateOf(false) }
    var notice by remember(sessionKey) { mutableStateOf<String?>(null) }
    val latestValue by rememberUpdatedState(value)
    val latestCurrent by rememberUpdatedState(isCurrent)
    val latestBusy by rememberUpdatedState(busy)
    val latestAllowSend by rememberUpdatedState(allowSend)
    val latestChanged by rememberUpdatedState(onValueChange)
    val latestSend by rememberUpdatedState(send)
    DisposableEffect(lifecycle, sessionKey) {
        val observer = LifecycleEventObserver { _, event -> if (event == Lifecycle.Event.ON_STOP) { job?.cancel(); pending = false } }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer); job?.cancel() }
    }
    fun receive(clip: RecordedVoiceClip) {
        if (!latestCurrent() || owner == null || pending || admissionPending) return
        val sendToChat = sendVoiceToChat && latestAllowSend
        pending = true; notice = null
        job = scope.launch {
            try {
                if (sendToChat && vm.sendVoice(clip, owner)) return@launch
                val transcript = vm.transcribeVoice(clip, owner)
                if (!latestCurrent()) return@launch
                if (!sendVoiceToChat && latestValue.isBlank() && latestAllowSend && transcript.length <= maxLength) latestSend(transcript)
                else {
                    val draft = listOf(latestValue.trimEnd(), transcript).filter { it.isNotEmpty() }.joinToString(" ")
                    latestChanged(draft)
                    if (draft.length > maxLength) notice = "Shorten this draft to $maxLength characters before sending."
                }
            } catch (cancelled: CancellationException) { throw cancelled }
              catch (failure: Exception) {
                if (latestCurrent()) notice = if (failure is ApiException && failure.code == "empty_transcript")
                    "Didn't catch that. Hold the input field while you speak, then release."
                    else "Couldn't transcribe that. Check your connection and try again."
            } finally { pending = false }
        }
    }
    AttachmentPicker(vm, attachments, onAttachmentsChange, { attachmentBlocked = it; onAttachmentBlocked(it) }, sessionKey, allowSend, isCurrent) { attach, canAttach ->
    VoiceComposer(value, onValueChange, busy, allowSend && !attachmentBlocked && value.length <= maxLength, send, cancel, prefix, sessionKey,
        onVoiceClip = ::receive, isCurrent = isCurrent, voicePending = pending || admissionPending, voiceNotice = notice, allowVoice = allowVoice && attachments.isEmpty() && !attachmentBlocked, hasAttachments = attachments.isNotEmpty(),
        inputTag = inputTag, placeholder = placeholder, assistantName = appState.profile.assistantName, maxLength = maxLength, showSendControl = showSendControl, focusRequest = focusRequest, clearOnSend = clearOnSend,
        leading = { IconButton(onClick = attach, enabled = canAttach, modifier = Modifier.size(44.dp).testTag("attachments.add")) { Icon(ImpoIcons.Plus, "Attach", Modifier.size(20.dp)) } })
    }
}
@Composable fun NewTaskDialog(vm: AppViewModel, state: AppState, go: (String) -> Unit, onDismiss: () -> Unit) {
    var prompt by rememberSaveable { mutableStateOf("") }
    var taskFiles by remember(state.account?.requestScope) { mutableStateOf(emptyList<UploadedAttachment>()) }
    var attachmentBlocked by remember(state.account?.requestScope) { mutableStateOf(false) }
    val owner = state.account?.requestScope
    fun createTask(text: String) {
        if ((text.isBlank() && taskFiles.isEmpty()) || attachmentBlocked || text.length > 4000 || "createTask" in state.busy || state.pendingTask != null) return
        vm.createTask(text.trim(), taskFiles.map { it.id }) { id -> onDismiss(); prompt = ""; taskFiles = emptyList(); go("task/$id") }
    }
    AlertDialog(onDismissRequest = onDismiss, title = { Text("New conversation") }, text = {
        Column {
            ServerVoiceComposer(vm, prompt, { prompt = it }, "createTask" in state.busy, state.pendingTask == null,
                ::createTask, {}, "newTask", owner to "newTask", { vm.state.value.account?.requestScope == owner },
                sendVoiceToChat = false, allowVoice = "createTask" !in state.busy && state.pendingTask == null,
                inputTag = "tasks.prompt", placeholder = "What would you like to talk about?", maxLength = 4000, showSendControl = false, attachments = taskFiles, onAttachmentsChange = { taskFiles = it }, onAttachmentBlocked = { attachmentBlocked = it })
            ErrorNotice(state.errors["createTask"])
        }
    }, confirmButton = { TextButton(onClick = { createTask(prompt) }, enabled = (prompt.isNotBlank() || taskFiles.isNotEmpty()) && !attachmentBlocked && prompt.length <= 4000 && "createTask" !in state.busy && state.pendingTask == null,
        modifier = Modifier.testTag("tasks.create")) { Text("Create conversation") } }, dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } })
}

private val chatScenarios = listOf(
    Triple("Work & Projects", "Move your ideas and everyday projects forward", R.drawable.scene_work),
    Triple("Schedule & To-dos", "Make room for what matters in your day", R.drawable.scene_schedule),
    Triple("Health & Fitness", "Build a routine for movement and recovery", R.drawable.scene_health),
    Triple("Investing & Personal Finance", "Research options and organize your goals", R.drawable.scene_finance),
    Triple("Travel Planning", "Compare options, plan your itinerary, and get ready", R.drawable.scene_travel))

/** The iOS Main Chat opening: the greeting card, then two pages of scenario cards. Choosing one sends the same first message as iOS. */
@Composable internal fun MainChatOpening(displayName: String, assistantName: String, enabled: Boolean, send: (String) -> Unit) {
    var page by rememberSaveable { mutableStateOf(0) }
    val choose: (String) -> Unit = { title -> send(if (title == "Something else") "I have something else in mind" else "Let's start with ${title.lowercase()}.") }
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Surface(shape = RoundedCornerShape(topStart = 18.dp, topEnd = 18.dp, bottomStart = 18.dp, bottomEnd = 5.dp), color = Sage,
            border = androidx.compose.foundation.BorderStroke(1.dp, Border), modifier = Modifier.fillMaxWidth().padding(bottom = 4.dp)) {
            Row(Modifier.padding(18.dp), verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(13.dp)) {
                    Text("${if (displayName.isBlank()) "Hey" else "Hey $displayName"} — $assistantName, I like it. It feels both friendly and a little mysterious at the same time.",
                        style = MaterialTheme.typography.bodySmall, color = Ink.copy(alpha = 0.88f))
                    Text("What's on your mind today?", style = MaterialTheme.typography.headlineMedium, modifier = Modifier.testTag("chat.greeting"))
                }
                androidx.compose.foundation.Image(androidx.compose.ui.res.painterResource(R.drawable.journal_robin), null,
                    Modifier.size(width = 112.dp, height = 136.dp).graphicsLayer { rotationZ = -5f })
            }
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = { page = 0 }, enabled = page > 0) { Icon(ImpoIcons.ChevronLeft, "Previous scenarios") }
            Spacer(Modifier.weight(1f))
            Text("${page + 1} / 2", style = MaterialTheme.typography.labelSmall, color = Muted)
            Spacer(Modifier.weight(1f))
            IconButton(onClick = { page = 1 }, enabled = page < 1, modifier = Modifier.testTag("scenario.next")) { Icon(ImpoIcons.ChevronRight, "More scenarios") }
        }
        Text("What should we start with?", style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(bottom = 2.dp))
        if (page == 0) chatScenarios.forEachIndexed { index, (title, subtitle, art) ->
            ScenarioRow(title, subtitle, art, index + 1, enabled, Modifier.testTag("scenario.$index")) { choose(title) }
        } else {
            ScenarioRow("Everyday Life", "A little more space for the things you love", ImpoIcons.Sun, enabled = enabled) { choose("Everyday Life") }
            ScenarioRow("Learning & Ideas", "Explore a question, a book, or something new", ImpoIcons.BookOpen, enabled = enabled) { choose("Learning & Ideas") }
            ScenarioRow("Something else", "I have something else in mind", ImpoIcons.MessageCircle, enabled = enabled, modifier = Modifier.testTag("scenario.other")) { choose("Something else") }
        }
    }
}

@Composable private fun ScenarioRow(title: String, subtitle: String, art: Any, number: Int? = null, enabled: Boolean, modifier: Modifier = Modifier, onClick: () -> Unit) {
    Surface(onClick = onClick, enabled = enabled, shape = RoundedCornerShape(11.dp), color = LocalImpoColors.current.card,
        border = androidx.compose.foundation.BorderStroke(1.dp, Border), modifier = modifier.fillMaxWidth()) {
        Box {
            Row(Modifier.padding(start = 12.dp, end = 23.dp, top = 9.dp, bottom = 9.dp).heightIn(min = 68.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Box(Modifier.size(43.dp), contentAlignment = Alignment.Center) {
                    when (art) {
                        is Int -> androidx.compose.foundation.Image(androidx.compose.ui.res.painterResource(art), null, Modifier.fillMaxSize())
                        is androidx.compose.ui.graphics.vector.ImageVector -> Icon(art, null, Modifier.size(27.dp), tint = Forest)
                    }
                }
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(title, style = MaterialTheme.typography.titleMedium)
                    Text(subtitle, style = MaterialTheme.typography.bodySmall, color = Muted)
                }
            }
            if (number != null) Text(String.format(java.util.Locale.ROOT, "%02d", number), style = MaterialTheme.typography.labelSmall, color = Muted,
                modifier = Modifier.align(Alignment.TopEnd).padding(8.dp))
        }
    }
}

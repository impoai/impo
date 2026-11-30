package ai.impo.ui

import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.graphics.luminance
import androidx.core.view.WindowCompat
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController

import androidx.compose.foundation.clickable
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.interaction.collectIsDraggedAsState
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.animation.core.animateFloat
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.onLongClick
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import ai.impo.R
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.repeatOnLifecycle
import ai.impo.client.outgoing
import ai.impo.client.FeedTaskSource
import ai.impo.nativebridge.ComposerVoice
import ai.impo.nativebridge.ComposerVoiceSetup
import kotlinx.coroutines.delay
import ai.impo.client.ConversationState
import ai.impo.client.MainChatMentions
import ai.impo.client.GadgetMentionScope
import ai.impo.client.GadgetMentionTarget
import ai.impo.client.UnreadOpening
import ai.impo.client.highestReadSequence
import ai.impo.client.SessionReads
import ai.impo.client.SessionVisit
import ai.impo.client.following
import ai.impo.client.unreadOpening
import ai.impo.client.unreadSeparator
import ai.impo.client.LiveChoice
import ai.impo.client.ShareStep
import ai.impo.client.callAvailable
import ai.impo.client.UploadedAttachment
import ai.impo.client.canRetryPendingMessage
import ai.impo.client.notice
import ai.impo.client.DeliveredFile
import ai.impo.client.OtherAuthor
import ai.impo.client.otherAuthor
import java.io.File
import ai.impo.data.AppState
import ai.impo.data.AppViewModel
import ai.impo.data.briefDraftFor
import ai.impo.data.SharedInput

@Composable fun ChatScreen(vm: AppViewModel, state: AppState, go: (String) -> Unit, onOpenSidebar: () -> Unit, interactive: Boolean = true,
    rewindActive: Boolean = false, startRewind: () -> Unit = {}, sidebarOpen: Boolean = false) {
    val base = state.chat?.state?.collectAsStateWithLifecycle()?.value ?: ConversationState()
    val photo = vm.photoLife?.outgoing?.takeIf { state.account?.context?.ownerId == null }
    val conversation = if (photo == null) base else base.copy(outgoing = base.outgoing + photo)
    // The opening's set-up rows need the connections and the Rewinds (contracts/main-chat-opening.md).
    VisibleLaunchedEffect(state.account?.contextScope) {
        if (state.connectors.isEmpty()) vm.refreshConnectors(reconcilePending = false)
        if (!state.echoSessionsLoaded) vm.refreshEchoSessions()
    }
    val owner = state.account?.contextScope
    val session = state.chat
    // One key object per session, so the composer's inputs stay equal between deltas.
    val sessionKey = remember(owner, session) { owner to session }
    val download = remember(vm) { vm::downloadFile }
    val registeredDeviceId by vm.devices.deviceId.collectAsStateWithLifecycle()
    val showMentions = state.profile.familyChat == true
    if (showMentions) ShowsResource(vm, owner, "gadgets")
    var replyQuote by remember(owner, session) { mutableStateOf<String?>(null) }
    var liveNotice by remember(owner) { mutableStateOf<String?>(null) }
    var livePicker by remember(owner) { mutableStateOf<List<ai.impo.client.Gadget>?>(null) }
    // The opening's Connect Health row asks exactly as Settings does: the consent text, then Health Connect's screen.
    // Only a device with Health Connect shows the row; a denied or cancelled request leaves it.
    var healthAvailable by remember { mutableStateOf(vm.deviceAdapter.healthAvailable) }
    OnResume { healthAvailable = vm.deviceAdapter.healthAvailable }
    var healthConsent by remember { mutableStateOf(false) }
    val healthPermission = rememberLauncherForActivityResult(vm.deviceAdapter.healthPermissionContract()) { granted ->
        if (granted.any { it in vm.deviceAdapter.healthPermissions }) vm.saveProfile(vm.state.value.profile.copy(healthEnabled = true))
    }
    if (healthConsent && LocalTabVisible.current) AlertDialog(onDismissRequest = { healthConsent = false }, title = { Text("Connect Health?") }, text = { Text(HealthConsentDetail) },
        confirmButton = { TextButton(onClick = { healthConsent = false; if (vm.deviceAdapter.healthAvailable) healthPermission.launch(vm.deviceAdapter.healthPermissions) }) { Text("Choose read permissions") } },
        dismissButton = { TextButton(onClick = { healthConsent = false }) { Text("Not now") } })
    val reading = rememberSessionReading(vm, state, conversation.conversationId, sessionKey)
    val context = LocalContext.current
    val debugMode by (context.applicationContext as ai.impo.ImpoApplication).debug.enabled.collectAsStateWithLifecycle()
    // A reply read aloud, by a tap or by Auto read: the same request (contracts/message-actions.md).
    val speechLink: (String) -> (suspend () -> String) = { id -> {
        if (vm.state.value.account?.contextScope != owner) throw ai.impo.client.AccountChangedException()
        vm.messageSpeechUrl(id)
    } }
    val autoReadSwitch = remember { AutoReadSwitch.of(context) }
    val autoReadOn by autoReadSwitch.on.collectAsStateWithLifecycle()
    var autoReadNotice by remember { mutableStateOf<Pair<String, Int>?>(null) }
    VisibleLaunchedEffect(autoReadNotice) { if (autoReadNotice != null) { delay(2_000); autoReadNotice = null } }
    // Auto read follows every state of this Main Chat, also behind another tab, and reads a reply only when it ends
    // while Main Chat is in front: this page's lifecycle is resumed only then (RetainedTabs.kt).
    val pageLifecycle by rememberUpdatedState(LocalLifecycleOwner.current.lifecycle)
    val latestSpeechLink by rememberUpdatedState(speechLink)
    LaunchedEffect(session) {
        val chat = session ?: return@LaunchedEffect
        val autoRead = MainChatAutoRead(autoReadSwitch, { pageLifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED) }) { id ->
            ReplySpeech.autoRead(context, id, latestSpeechLink(id))
        }
        chat.state.collect(autoRead::observe)
    }
    Column(Modifier.fillMaxSize()) {
        // The phone top bar holds one button on each side, the sidebar and Auto read, so the switch (or the agent) stays on
        // the screen's centre (contracts/family-everyday.md, The bar's buttons). Call is the composer panel's tile; Settings
        // and conversation search are in the sidebar.
        MainChatBar(vm, state, openFamily = { create -> go(if (create) "family-create" else "family") }, openAgent = { go("assistant") },
            modifier = Modifier.fillMaxWidth().padding(start = 18.dp, end = 18.dp, top = 8.dp, bottom = 4.dp), leading = {
            SidebarButton(state.marks, onOpenSidebar, "chat.sidebar", sidebarOpen = sidebarOpen)
        }, trailing = {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            // Auto read: off `volume-x`, on `volume-2` on forest; a tap says what changed (contracts/message-actions.md).
            GlassCircleToggle(if (autoReadOn) ImpoIcons.Volume2 else ImpoIcons.VolumeX, "Read replies aloud", autoReadOn, {
                autoReadNotice = autoReadSwitch.toggle { ReplySpeech.stop() } to (autoReadNotice?.second ?: 0) + 1
            }, Modifier.testTag("chat.autoRead"))
            ai.impo.client.ConversationCallTarget.page(mainChat = true, name = state.profile.assistantName, family = !callAvailable(state.account?.context?.ownerId))?.let {
                ConversationCallButton(it, go)
            }
            }
        })
        if (state.groupChat && !conversation.connectionLost && (state.syncConnected == false || debugMode)) Text(
            when (state.syncConnected) {
                true -> "Connected"
                false -> "Reconnecting…"
                null -> "Connecting…"
            },
            color = Muted, style = MaterialTheme.typography.labelMedium,
            modifier = Modifier.align(Alignment.CenterHorizontally).testTag("chat.syncStatus"),
        )
        val browserCards = remember(owner) { BrowserCardHost({ go("browser") }, vm::browserPreview, vm.browserChanges, vm::signInUsername, vm::saveSignIn) }
        // This phone's photo links open its photos, in the person's own Main Chat where the photo tools run (contracts/photo-life.md).
        var photoSheet by remember { mutableStateOf<PhotoSheet?>(null) }
        val personal = state.activeFamily == null && vm.photos != null
        val photoLinks = remember(owner, personal) {
            if (!personal) null else PhotoLinks({ vm.state.value.account?.takeIf { it.contextScope == owner }?.let { vm.devices.deviceIdFor(it.dataKey) } }) { label, ids ->
                photoSheet = PhotoSheet(label, emptyList(), ids, null)
            }
        }
        photoSheet?.let { PhotoEvidenceSheet(it) { photoSheet = null } }
        Box(Modifier.weight(1f)) {
        CompositionLocalProvider(LocalPhotoLinks provides photoLinks) {
        ConversationBody(conversation, Modifier.fillMaxSize(), state.profile.assistantName, download, browser = browserCards, onReply = { if (vm.state.value.account?.contextScope == owner) replyQuote = it },
            groupChat = state.groupChat, agentAvatar = state.profile.avatar, retryPending = { vm.retryChat() }, retryOutgoing = { id -> if (id.startsWith("photos-ask:")) vm.photoLife?.retryAsk() else vm.retryChat() },
            reading = reading, opening = {
            val offerDraft: (String) -> Unit = { prompt ->
                if (vm.state.value.account?.contextScope == owner && vm.state.value.chat === session) vm.offerMainChatDraft(prompt)
            }
            if (state.groupChat) Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Group chat", style = MaterialTheme.typography.titleLarge, color = Ink)
                Text("Send a message or mention @${state.agentMentionName} or a gadget.", color = Muted, style = MaterialTheme.typography.bodyMedium)
                OutingStarter(state.agentMentionName, enabled = !conversation.sending, offerDraft = offerDraft)
            } else {
            val gmail = state.connectors.any { it.toolkit == "gmail" && (it.status == "connected" || it.status == "expired") }
            val calendar = state.profile.calendarEnabled || state.connectors.any { it.toolkit == "googlecalendar" && (it.status == "connected" || it.status == "expired") }
            // The shelf always lists connectors, so an empty list means it has not loaded (or failed).
            val setup = openingSetup(state.connectors.takeIf { it.isNotEmpty() }, state.profile.calendarEnabled,
                if (state.echoSessionsLoaded) state.echoSessions.size + state.localEchoSessions.size else null, rewindActive,
                healthAvailable = healthAvailable, healthShared = state.profile.healthEnabled)
            MainChatOpening(state.profile.displayName, state.profile.assistantName, enabled = !conversation.sending, research = state.profileResearch,
                setup = setup, connect = connectCopy(gmail, calendar), openConnections = { go("connections") }, connectHealth = { healthConsent = true },
                startRewind = startRewind, group = state.activeFamily != null, offerDraft = offerDraft) {
                if (vm.state.value.account?.contextScope == owner && vm.state.value.chat === session) { ReplySpeech.cancelRetries(); vm.send(it, toAgent = true) }
            }
            }
        }, feedbackActions = { id ->
            ResponseMessageActions(loadFeedback = {
                if (vm.state.value.account?.contextScope != owner) throw ai.impo.client.AccountChangedException()
                vm.messageFeedback(id)?.rating
            }, submitFeedback = { rating, requestID ->
                if (vm.state.value.account?.contextScope != owner) throw ai.impo.client.AccountChangedException()
                vm.submitMessageFeedback(id, rating, requestID).rating
            }, speech = speechLink(id), share = {
                if (vm.state.value.account?.contextScope != owner) throw ai.impo.client.AccountChangedException()
                vm.shareReply(id)
            }, branch = { requestID ->
                if (vm.state.value.account?.contextScope != owner) throw ai.impo.client.AccountChangedException()
                val taskId = vm.branchMessage(id, requestID)
                if (vm.state.value.account?.contextScope == owner) go("task/$taskId")
            })
        }, loadOlder = { if (vm.state.value.account?.contextScope == owner && vm.state.value.chat === session) vm.loadOlderChat() }, below = { messageId ->
            if (personal) PhotoReplyRecovery(vm.photoLife, messageId)
            // A device request sits under the reply whose read timed out.
            state.deviceRecoveries.recoveries.filter { it.messageId == messageId }.forEach { recovery ->
                DeviceRecoveryLine(recovery, state.deviceRecoveries, registeredDeviceId, interactive, vm::continueDeviceRecovery, vm::cancelDeviceRecovery,
                    { go("connections") }, canContinue = !conversation.sending && !conversation.hasPendingMessage)
            }
        }) {
            if (vm.state.value.account?.contextScope == owner && vm.state.value.chat === session) { ReplySpeech.cancelRetries(); vm.send(it, toAgent = true) } }
        }
        autoReadNotice?.let { (text) -> AutoReadNotice(text, Modifier.align(Alignment.TopCenter).padding(top = 4.dp)) }
        }
        ComposerNotices(conversation, state.errors["chat"], { vm.retryChat() }, { vm.reloadChat() })
        val shownLiveNotice = liveNotice ?: if (state.errors["liveChoice"] != null) "Couldn't load your gadgets. Try again." else null
        shownLiveNotice?.let { text -> ComposerNoticeCard(text, Modifier.testTag("chat.liveNotice"), "OK" to { liveNotice = null; vm.dismissError("liveChoice") }, "chat.liveNotice.action") }
        MessageComposer(vm, ComposerConversation(conversation), { text, files, target, captured, captureFailed ->
            ReplySpeech.cancelRetries()
            vm.send(text, attachmentIds = files.map { it.id }, gadgetTarget = target,
                groupFiles = files.map { it.deliveredFile }, captured = captured, captureFailed = captureFailed)
        }, { vm.cancelChat() }, "chat", state.canSendMainChat,
            sessionKey, ComposerVoice.conversation(null), { vm.state.value.account?.contextScope == owner && vm.state.value.chat === session }, interactive, replyQuote, { replyQuote = null },
            onCall = if (session != null && callAvailable(state.account?.context?.ownerId)) ({ go("call") }) else null,
            onLive = if (session != null) ({
                liveNotice = null
                vm.chooseLive { choice ->
                    if (vm.state.value.account?.contextScope != owner) return@chooseLive
                    when (choice) {
                        is LiveChoice.Start -> go("gadget-live/${choice.gadget.pairingId}")
                        is LiveChoice.Pick -> livePicker = choice.gadgets
                        else -> liveNotice = choice.notice
                    }
                }
            }) else null)
        livePicker?.takeIf { LocalTabVisible.current }?.let { gadgets -> LivePickerSheet(gadgets, { livePicker = null; go("gadget-live/${it.pairingId}") }, { livePicker = null }) }
    }
}
/** The brief notice after a tap on the Auto read switch, floating under the top bar for about 2 s. */
@Composable private fun AutoReadNotice(text: String, modifier: Modifier) {
    val shape = RoundedCornerShape(50)
    Text(text, style = MaterialTheme.typography.bodySmall, color = Ink, modifier = modifier.impoGlass(LocalImpoColors.current, shape).clip(shape)
        .padding(horizontal = 14.dp, vertical = 8.dp).testTag("chat.autoRead.notice").semantics { liveRegion = androidx.compose.ui.semantics.LiveRegionMode.Polite })
}
/** iOS tertiary text: placeholders and quiet numbers. */
internal val ChatTertiary: androidx.compose.ui.graphics.Color @Composable get() =
    if (LocalImpoColors.current === DarkImpoColors) androidx.compose.ui.graphics.Color(0xFF8D998F) else androidx.compose.ui.graphics.Color(0xFF7B867E)

internal fun taskNeedsOpening(openedFor: String?, owner: String?, openTaskId: String?, taskId: String) =
    openedFor == null || openedFor != owner || openTaskId != taskId

@Composable internal fun rememberTaskComposerAttachments(vm: AppViewModel, owner: String?, taskId: String) =
    rememberComposerAttachments(vm, "task", owner to taskId)

@Composable internal fun OpenTaskOnce(taskId: String, owner: () -> String?, openTaskId: () -> String?, open: () -> Unit) {
    var openedFor by rememberSaveable(taskId) { mutableStateOf<String?>(null) }
    VisibleLaunchedEffect(taskId) {
        val current = owner()
        if (taskNeedsOpening(openedFor, current, openTaskId(), taskId)) open()
        openedFor = current
    }
}

/** [embedded]: inside the gadget page, which has its own top bar and connection status. */
@Composable fun TaskConversationScreen(vm: AppViewModel, state: AppState, taskId: String, back: () -> Unit, openBrowser: () -> Unit = {}, embedded: Boolean = false,
    openMainChat: () -> Unit = {}, go: (String) -> Unit = {}) {
    val session = state.taskSession?.takeIf { it.taskId == taskId }
    val conversation = key(session) { session?.state?.collectAsStateWithLifecycle()?.value } ?: ConversationState(loading = true)
    val owner = state.account?.contextScope
    val sessionKey = remember(owner, taskId) { owner to taskId }
    val download = remember(vm) { vm::downloadFile }
    val gadget = state.gadgets.firstOrNull { it.conversation?.taskId == taskId }
    // Whether this is a gadget's conversation, and the gadget's online state, follow `gadgets` notices.
    ShowsResource(vm, owner, "gadgets")
    var replyQuote by remember(owner, session) { mutableStateOf<String?>(null) }
    val reading = rememberSessionReading(vm, state, conversation.conversationId, sessionKey)
    Column(Modifier.fillMaxSize()) {
        // Match the iOS conversation top bar: a glass back circle and the centred title.
        if (!embedded) Box(Modifier.fillMaxWidth().heightIn(min = 60.dp).padding(horizontal = 18.dp), contentAlignment = Alignment.Center) {
            Text(gadget?.name ?: conversation.title?.takeIf { it.isNotBlank() } ?: "Conversation", style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                color = Ink, maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                modifier = Modifier.padding(horizontal = 60.dp).semantics { heading() })
            GlassCircleButton(ImpoIcons.ArrowLeft, "Back", back, Modifier.align(Alignment.CenterStart).testTag("task.back"))
            ai.impo.client.ConversationCallTarget.page(taskId = taskId, name = gadget?.name ?: conversation.title.orEmpty().ifBlank { "Conversation" }, family = !callAvailable(state.account?.context?.ownerId))?.let {
                ConversationCallButton(it, go, Modifier.align(Alignment.CenterEnd))
            }
        }
        // Study gadget chat: the connection status opens the conversation, under the top bar.
        if (!embedded) gadget?.let { Box(Modifier.fillMaxWidth().padding(horizontal = 22.dp).padding(bottom = 4.dp)) {
            GadgetConnectionStatus(it, Modifier.testTag("gadget.status.chat"), stale = state.errors["gadgets"] != null)
        } }
        val browserCards = remember(owner) { BrowserCardHost(openBrowser, vm::browserPreview, vm.browserChanges, vm::signInUsername, vm::saveSignIn) }
        ConversationBody(conversation, Modifier.weight(1f), state.profile.assistantName, download, reading = reading, onReplyEnded = { vm.refreshTasks() }, gadgetName = gadget?.name, browser = browserCards, onReply = { if (vm.state.value.account?.contextScope == owner) replyQuote = it }, feedbackActions = { id ->
            ResponseMessageActions(loadFeedback = {
                if (vm.state.value.account?.contextScope != owner) throw ai.impo.client.AccountChangedException()
                vm.messageFeedback(id)?.rating
            }, submitFeedback = { rating, requestID ->
                if (vm.state.value.account?.contextScope != owner) throw ai.impo.client.AccountChangedException()
                vm.submitMessageFeedback(id, rating, requestID).rating
            }, speech = {
                if (vm.state.value.account?.contextScope != owner) throw ai.impo.client.AccountChangedException()
                vm.messageSpeechUrl(id)
            }, share = {
                if (vm.state.value.account?.contextScope != owner) throw ai.impo.client.AccountChangedException()
                vm.shareReply(id)
            })
        }, loadOlder = { if (vm.state.value.account?.contextScope == owner && vm.state.value.taskSession === session) vm.loadOlderChat(true) },
            header = conversation.branch?.let { branch -> { BranchHeader(branch, openMainChat) } }, retryPending = { vm.retryChat(true) }) {
            if (vm.state.value.account?.contextScope == owner && vm.state.value.taskSession === session) vm.send(it, true) }
        ComposerNotices(conversation, state.errors["task"], { vm.retryChat(true) }, { vm.reloadChat(true) })
        MessageComposer(vm, ComposerConversation(conversation), { text, files, _, captured, captureFailed -> vm.send(text, true, files.map { it.id }, groupFiles = files.map { it.deliveredFile }, captured = captured, captureFailed = captureFailed) }, { vm.cancelChat(true) }, "task", session != null,
            sessionKey, ComposerVoice.conversation(taskId), { vm.state.value.account?.contextScope == owner && vm.state.value.taskSession === session }, replyQuote = replyQuote, consumeReply = { replyQuote = null }, draftTaskId = session?.taskId,
            // A member of a shared gadget writes text and talks; files stay the owner's (contracts/gadget-sharing.md).
            allowAttachments = composerAllowsAttachments(conversation.access, gadget), attachments = rememberTaskComposerAttachments(vm, owner, taskId))
    }
}
/**
 * The one reply whose reply links can be tapped (`contracts/reply-parts.md`): the latest message,
 * when it is a completed assistant reply and nothing is being sent or run. [tapped] replies stay inactive.
 */
internal fun activeReplyLinksMessageId(conversation: ConversationState, tapped: Set<String>): String? {
    val last = conversation.messages.lastOrNull() ?: return null
    if (last.role != "assistant" || last.status != "completed" || last.id in tapped) return null
    if (conversation.busy || conversation.sending || conversation.hasPendingMessage || conversation.pendingVoice != null) return null
    return last.id
}
internal class SessionReading(val unreadFrom: Int?, val seen: (Int) -> Unit, val left: () -> Unit)

@Composable internal fun rememberSessionVisit(reads: SessionReads, loaded: Boolean, round: Int, sessionId: String?, identity: Any?): SessionVisit? {
    var held by remember(LocalTabVisit.current, identity, sessionId) { mutableStateOf<SessionVisit?>(null) }
    if (sessionId != null && loaded && LocalTabVisible.current) {
        val next = held.following(reads, sessionId, round)
        if (next != held) held = next
    }
    return held
}

@Composable internal fun rememberSessionReading(vm: AppViewModel, state: AppState, sessionId: String?, identity: Any?): SessionReading? {
    val visit = rememberSessionVisit(state.sessions, state.readStateLoaded, state.readStateRound, sessionId, identity)
    val lifecycle by LocalLifecycleOwner.current.lifecycle.currentStateFlow.collectAsState()
    val onScreen = sessionId != null && LocalTabVisible.current && !LocalPageCovered.current && lifecycle.isAtLeast(Lifecycle.State.STARTED)
    DisposableEffect(vm, sessionId, onScreen) {
        if (onScreen && sessionId != null) vm.viewing(sessionId, true)
        onDispose { if (onScreen && sessionId != null) vm.viewing(sessionId, false) }
    }
    return remember(vm, visit?.let { it.unreadFrom ?: -1 }, sessionId) {
        if (visit == null || sessionId == null) null
        else SessionReading(visit.unreadFrom, { seq -> vm.sessionSeen(sessionId, seq) }, { vm.sessionLeft(sessionId) })
    }
}

@Composable internal fun ConversationBody(conversation: ConversationState, modifier: Modifier, assistant: String,
    download: suspend (DeliveredFile) -> File, browser: BrowserCardHost? = null, onReply: (String) -> Unit = {}, feedbackActions: ((String) -> ResponseMessageActions)? = null,
    loadOlder: (() -> Unit)? = null, opening: (@Composable () -> Unit)? = null, below: @Composable (String) -> Unit = {},
    reading: SessionReading? = null, onReplyEnded: ((Boolean) -> Unit)? = null, gadgetName: String? = null,
    header: (@Composable () -> Unit)? = null, groupChat: Boolean = false, agentAvatar: Int = 3, retryPending: () -> Unit = {}, retryOutgoing: (String) -> Unit = { retryPending() }, send: (String) -> Unit) {
    val list = rememberLazyListState()
    val viewport = LocalTabViewport.current
    val preserveViewport = viewport?.preserving == true
    var liveTranscript by remember(conversation.conversationId) { mutableStateOf<ai.impo.client.GadgetOrigin.LiveSession?>(null) }
    liveTranscript?.takeIf { LocalTabVisible.current }?.let { GadgetLiveSheet(it, gadgetName) { liveTranscript = null } }
    var callTranscript by remember(conversation.conversationId) { mutableStateOf<ai.impo.client.CallRecord?>(null) }
    callTranscript?.takeIf { LocalTabVisible.current }?.let { CallSheet(it, gadgetName ?: assistant) { callTranscript = null } }
    // The usage line belongs to Debug mode; a reply read while it was on keeps its usage after it is turned off.
    val debugMode by (androidx.compose.ui.platform.LocalContext.current.applicationContext as ai.impo.ImpoApplication).debug.enabled.collectAsStateWithLifecycle()
    var follow by remember { mutableStateOf(true) }
    var selecting by remember { mutableStateOf(emptySet<String>()) }
    var menuClosed by remember { mutableStateOf(emptyMap<String, Int>()) }
    // The first tap on a reply link disables them all.
    var replyLinksTapped by remember(conversation.conversationId) { mutableStateOf(emptySet<String>()) }
    val replyLinksActive = activeReplyLinksMessageId(conversation, replyLinksTapped)
    val unread = remember(conversation.conversationId) { UnreadMessages() }
    var unreadCount by remember(conversation.conversationId) { mutableIntStateOf(0) }
    val dragging by list.interactionSource.collectIsDraggedAsState()
    // A light tick when the first words of a reply arrive.
    val haptics = rememberHaptics()
    val replyStarted = conversation.busy && conversation.messages.lastOrNull()?.let { it.role != "user" && it.text.isNotEmpty() } == true
    var replyWasStarted by remember(conversation.conversationId) { mutableStateOf(replyStarted) }
    VisibleLaunchedEffect(replyStarted) { if (replyStarted && !replyWasStarted) haptics.responseStarted(); replyWasStarted = replyStarted }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val endOnScreen = LocalTabVisible.current && !LocalPageCovered.current
    var seenEnd by remember(conversation.conversationId) { mutableStateOf(conversation.replyEnded) }
    LaunchedEffect(conversation.replyEnded) {
        val end = conversation.replyEnded
        if (end != null && end != seenEnd && endOnScreen && lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) onReplyEnded?.invoke(end.failed) ?: haptics.finished(end.failed)
        seenEnd = end
    }
    val messages = remember(conversation.messages) { conversation.messages.filter { !it.isEmptyReply } }
    val rows = remember(messages, conversation.outgoing, conversation.outgoingAfter) { ai.impo.client.conversationRows(messages, conversation.outgoing, conversation.outgoingAfter) }
    val shown = remember(rows) { rows.listed + rows.held }
    val dayContext = rememberChatDayContext()
    // A delta changes text, not ids or timestamps, so the labels are rebuilt only when those change.
    val dayKeys = shown.map { it.id to it.createdAt } + rows.local.map { outgoingRowKey(it) to it.createdAt }
    val dayLabels = remember(dayKeys, dayContext) { chatDayLabels(rows, dayContext) }
    val messageIds = remember(rows) { rows.listed.map { it.id } + rows.local.map { outgoingRowKey(it) } + rows.held.map { it.id } }
    val dayPresentation = remember(conversation.conversationId) { ChatDayPresentation() }
    val olderRow = conversation.hasOlder && loadOlder != null
    val prependAnchor = remember(messageIds, dayLabels) {
        // An earlier page keeps the message being read where it was. LazyColumn alone would keep the
        // first visible key, which is often the "Load earlier messages" row (or nothing on the last page).
        if (follow && !preserveViewport) null else prependScrollAnchor(dayPresentation.ids, messageIds, list.layoutInfo.visibleItemsInfo.map { it.key to it.offset },
            leadingRows = if (olderRow) 1 else 0) { id ->
            // A same-day page removes the row's former day heading; keep the message body in place.
            if (dayPresentation.labels[id] != null && dayLabels[id] == null) dayPresentation.heights[id] ?: 0 else 0
        }
    }
    SideEffect {
        if (dayPresentation.ids != messageIds) prependAnchor?.let { list.requestScrollToItem(it.index, it.scrollOffset) }
        dayPresentation.ids = messageIds
        dayPresentation.labels = dayLabels
        dayPresentation.heights.keys.retainAll(messageIds.toSet())
    }
    val visiblePendingVoice = conversation.pendingVoice?.takeUnless { voice -> conversation.outgoing.any { it.delivery.clientId == voice.clientMessageId } }
    val cardsEnabled = !conversation.sending && !conversation.hasPendingMessage
    // Row callbacks: one instance each for the life of the list, so they never make a row run again.
    val onSelecting = remember { { key: String, active: Boolean -> selecting = if (active) selecting + key else selecting - key } }
    val onMenuClosed = remember { { id: String -> menuClosed = menuClosed + (id to (menuClosed[id] ?: 0) + 1) } }
    val onDayHeight = remember(dayPresentation) { { id: String, height: Int -> dayPresentation.heights[id] = height } }
    val openLive = remember(conversation.conversationId) { { origin: ai.impo.client.GadgetOrigin.LiveSession -> liveTranscript = origin } }
    val openCall = remember(conversation.conversationId) { { call: ai.impo.client.CallRecord -> callTranscript = call } }
    val sendAndReveal: (String) -> Unit = { viewport?.reveal(); follow = true; send(it) }
    val latestSend by rememberUpdatedState(sendAndReveal)
    val onReplyLink = remember(conversation.conversationId) { { id: String, label: String -> replyLinksTapped = replyLinksTapped + id; latestSend(label) } }
    val initialLoading = conversation.loading && conversation.conversationId == null
    val visibleIds by remember { derivedStateOf { list.layoutInfo.visibleItemsInfo.mapNotNull { it.key as? String }.toSet() } }
    VisibleLaunchedEffect(messages.map { it.id to it.sequence }, follow, visibleIds, groupChat) {
        unreadCount = unread.update(messages.map { it.id to it.sequence }, follow, visibleIds,
            messages.filter { it.role == "assistant" || (groupChat && it.author?.kind == "member" && it.author?.self == false) }.map { it.id }.toSet())
    }
    val visit = LocalTabVisit.current
    val unreadFrom = reading?.unreadFrom
    val separatorId = remember(conversation.messages, unreadFrom, conversation.hasOlder) {
        unreadFrom?.let { unreadSeparator(conversation.messages, it, conversation.hasOlder) }
    }
    // A retained page updates New presentation without another automatic jump.
    var unreadOpened by remember(conversation.conversationId, visit) { mutableStateOf(visit > 0) }
    var olderLoads by remember(conversation.conversationId, visit) { mutableIntStateOf(0) }
    VisibleLaunchedEffect(visit, reading != null, unreadFrom, conversation.messages.size, conversation.loadingOlder, conversation.historyChecked) {
        if (unreadOpened || reading == null || conversation.loadingOlder) return@VisibleLaunchedEffect
        val opening = if (unreadFrom == null) UnreadOpening.Bottom else unreadOpening(conversation.messages, unreadFrom, conversation.hasOlder, olderLoads,
            canLoadOlder = loadOlder != null, historyChecked = conversation.historyChecked)
        when (opening) {
            UnreadOpening.Wait -> return@VisibleLaunchedEffect
            UnreadOpening.LoadOlder -> { olderLoads++; loadOlder?.invoke(); return@VisibleLaunchedEffect }
            is UnreadOpening.Separator -> {
                follow = false
                withFrameNanos { }
                val index = messageIds.indexOf(opening.messageId)
                if (index >= 0) list.scrollToItem(index + if (conversation.hasOlder && loadOlder != null) 1 else 0)
                withFrameNanos { }
            }
            UnreadOpening.Bottom -> Unit
        }
        unreadOpened = true
    }
    val resumed by LocalLifecycleOwner.current.lifecycle.currentStateFlow.collectAsState()
    val seen = remember(conversation.conversationId, visit) { mutableSetOf<String>() }
    val reads = reading != null && LocalTabVisible.current && !LocalPageCovered.current && resumed.isAtLeast(Lifecycle.State.RESUMED) && unreadOpened
    LaunchedEffect(reading, reads, visibleIds, messages) {
        if (!reads) return@LaunchedEffect
        seen += visibleIds
        reading?.seen?.invoke(highestReadSequence(messages, seen) ?: 0)
    }
    DisposableEffect(reading, reads) { onDispose { if (reads) reading?.left?.invoke() } }
    VisibleLaunchedEffect(dragging) { if (dragging) { viewport?.reveal(); follow = false } }
    VisibleLaunchedEffect(conversation.outgoing.lastOrNull()?.delivery?.clientId) {
        if (!preserveViewport && conversation.outgoing.lastOrNull()?.delivery?.phase in setOf("preparing", "sending")) follow = true
    }
    // Reading up near the top loads the earlier page before the button is reached; the button stays for a failed load.
    val autoLoadOlder by rememberUpdatedState(if (olderRow && !conversation.loadingOlder) loadOlder else null)
    VisibleLaunchedEffect(list, viewport) {
        snapshotFlow { viewport?.preserving != true && !follow && list.layoutInfo.totalItemsCount > 0 && list.firstVisibleItemIndex <= OlderAutoLoadRows }
            .collect { near -> if (near) autoLoadOlder?.invoke() }
    }
    VisibleLaunchedEffect(list, viewport) { snapshotFlow { viewport?.preserving == true || list.isScrollInProgress || list.canScrollForward }.collect { if (!it) follow = true } }
    VisibleLaunchedEffect(shown.lastOrNull()?.text, shown.size, conversation.outgoing, visiblePendingVoice, follow, selecting, preserveViewport) {
        if (!preserveViewport && follow && selecting.isEmpty() && (messages.isNotEmpty() || conversation.outgoing.isNotEmpty() || visiblePendingVoice != null)) {
            // Scaffold can compose this effect during measurement. Scroll after that pass.
            withFrameNanos { }
            if (list.layoutInfo.totalItemsCount == 0) return@VisibleLaunchedEffect
            list.scrollToItem(list.layoutInfo.totalItemsCount - 1)
            list.layoutInfo.visibleItemsInfo.lastOrNull()?.let { last ->
                list.scrollBy((last.offset + last.size - list.layoutInfo.viewportEndOffset).coerceAtLeast(0).toFloat())
            }
        }
    }
    ImageViewerHost(conversation.conversationId) { Column(modifier) {
        // Foreground history synchronization must not look like a new reply.
        if (initialLoading || conversation.historyHydrating) Box(Modifier.fillMaxWidth().heightIn(min = 60.dp), contentAlignment = Alignment.Center) {
            ChatLoadingLine("Loading your conversation…", 32.dp, MaterialTheme.typography.bodyMedium)
        }
        Box(Modifier.weight(1f).fillMaxWidth()) {
        // iOS rhythm: rows sit at the bottom, 8dp apart, then 22dp before a person's turn and 16dp before a reply.
        LazyColumn(Modifier.fillMaxSize().frostedScrollEdges(top = 28.dp).testTag("conversation.messages"), state = list,
            contentPadding = PaddingValues(start = 22.dp, end = 22.dp, top = 8.dp, bottom = 24.dp), verticalArrangement = Arrangement.spacedBy(8.dp, Alignment.Bottom)) {
            // A branch's header stands above its first message, so it shows once the start of history is loaded.
            if (header != null && !conversation.hasOlder && !initialLoading) item(key = "header") { header() }
            if (messages.isEmpty() && conversation.outgoing.isEmpty() && !initialLoading && visiblePendingVoice == null && header == null) item {
                // Like iOS, an empty conversation page shows nothing until its first message.
                if (opening != null) opening()
            }
            if (conversation.hasOlder && loadOlder != null) item(key = "older") {
                Box(Modifier.fillMaxWidth().padding(vertical = 6.dp), contentAlignment = Alignment.Center) {
                    if (conversation.loadingOlder) ChatLoadingLine("Loading earlier messages…", 20.dp, MaterialTheme.typography.bodySmall.copy(fontSize = 13.sp))
                    else TextButton(onClick = loadOlder, modifier = Modifier.testTag("conversation.older")) { Text("Load earlier messages", color = Muted, fontSize = 13.sp) }
                }
            }
            fun messageItems(list: List<ai.impo.client.ConversationMessage>) = items(list, key = { it.id }) { message ->
                // Every visible row runs this per list pass; the row itself is skipped unless one of its inputs changed.
                ConversationMessageRow(message, newMessages = message.id == separatorId, dayLabel = dayLabels[message.id],
                    groupAgent = if (groupChat) assistant to agentAvatar else null,
                    gadgetName = gadgetName, access = conversation.access, debugMode = debugMode, linksActive = message.id == replyLinksActive, cardsEnabled = cardsEnabled,
                    menuClosed = menuClosed[message.id] ?: 0, download = download, browser = browser, feedbackActions = feedbackActions, onReply = onReply,
                    onDayHeight = onDayHeight, onLive = openLive, onCall = openCall, onSelecting = onSelecting, onMenuClosed = onMenuClosed,
                    onReplyLink = onReplyLink, send = sendAndReveal, below = below,
                    outgoing = conversation.outgoing.firstOrNull { row -> message.author?.self != false && row.delivery.matches(ai.impo.client.OutgoingDelivery.Message(row.delivery.scope, message.id, message.role, message.clientMessageId)) }, retryOutgoing = {
                        val row = conversation.outgoing.firstOrNull { value -> value.delivery.matches(ai.impo.client.OutgoingDelivery.Message(value.delivery.scope, message.id, message.role, message.clientMessageId)) }
                        if (row != null) retryOutgoing(row.delivery.clientId)
                    })
            }
            messageItems(rows.listed)
            rows.local.forEach { row ->
                val key = outgoingRowKey(row)
                item(key = key) { Column {
                    dayLabels[key]?.let { label ->
                        ChatDaySeparator(label, Modifier.testTag("conversation.day.$key").onSizeChanged { onDayHeight(key, it.height) })
                    }
                    LocalOutgoingRow(row, download) { retryOutgoing(row.delivery.clientId) }
                    below(row.delivery.serverMessageId ?: row.delivery.clientId)
                } }
            }
            messageItems(rows.held)
            visiblePendingVoice?.let { voice -> item(key = "voice:${voice.clientMessageId}") {
                Column(Modifier.padding(top = 14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    // The iOS transcribing bubble: the loading mark in a sage tile with a hairline; a saved clip says so.
                    Row(Modifier.fillMaxWidth().padding(start = 55.dp), horizontalArrangement = Arrangement.End) {
                        Box(Modifier.testTag("chat.voice.pending").clip(RoundedCornerShape(16.dp)).background(Sage)
                            .border(0.7.dp, Border.copy(alpha = Border.alpha * .8f), RoundedCornerShape(16.dp))
                            .semantics { contentDescription = if (voice.transcribing) "Transcribing your message" else "Voice message saved" }
                            .padding(horizontal = 16.dp, vertical = 15.dp)) {
                            if (voice.transcribing) ImpoLoadingIndicator(Modifier.size(24.dp), "Transcribing your message")
                            else Text("Voice message saved", style = MaterialTheme.typography.bodySmall, color = Ink)
                        }
                    }
                    // The files attached before the hold go with the words.
                    if (voice.files.isNotEmpty()) DeliveredFiles(voice.files, download, Modifier.padding(start = SenderInset), alignEnd = true)
                }
            } }
            // One changing activity row while a reply runs: the current step, or Thinking… until there is one.
            if (ai.impo.client.showsReplyActivity(conversation.busy, conversation.outgoing) && visiblePendingVoice == null) item(key = "progress") {
                val summary = (conversation.steps.lastOrNull { it.status == "in_progress" } ?: conversation.steps.lastOrNull())?.activitySummary?.takeIf { it.isNotEmpty() } ?: "Thinking…"
                val forest = Forest
                Row(Modifier.fillMaxWidth().heightIn(min = 32.dp).testTag("conversation.progress"), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    androidx.compose.foundation.Canvas(Modifier.size(6.dp)) { drawCircle(forest) }
                    Text(summary, fontSize = 12.sp, fontWeight = FontWeight.Medium, color = Forest, maxLines = 1,
                        overflow = androidx.compose.ui.text.style.TextOverflow.MiddleEllipsis, modifier = Modifier.activityShimmer())
                }
            }
        }
        // The same floating capsule as iOS: a round arrow, widened with the count when new messages arrived.
        if ((!follow || preserveViewport && list.canScrollForward) && messages.isNotEmpty()) Surface(onClick = { viewport?.reveal(); follow = true },
            modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 10.dp).defaultMinSize(44.dp, 44.dp)
                .semantics { contentDescription = if (unreadCount == 0) "Scroll to bottom" else "$unreadCount new messages. Scroll to bottom" }
                .testTag("conversation.latest"),
            shape = RoundedCornerShape(50), color = RaisedPaper, contentColor = Ink, border = BorderStroke(0.8.dp, Border), shadowElevation = 4.dp) {
            Row(Modifier.defaultMinSize(44.dp, 44.dp).padding(horizontal = if (unreadCount == 0) 0.dp else 12.dp),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally)) {
                Icon(ImpoIcons.ArrowDown, null, Modifier.size(15.dp))
                if (unreadCount > 0) Text("$unreadCount new ${if (unreadCount == 1) "message" else "messages"}", fontWeight = FontWeight.Medium)
            }
        }
        }
    } }
}
/**
 * One message row. Its inputs are values that change only when this row's content changes, and callbacks that
 * the conversation creates once, so a streaming delta renders the streaming row and skips the others.
 */
@Composable private fun ConversationMessageRow(message: ai.impo.client.ConversationMessage, newMessages: Boolean, dayLabel: String?, gadgetName: String?,
    groupAgent: Pair<String, Int>?,
    access: ai.impo.client.ConversationAccess?, debugMode: Boolean, linksActive: Boolean, cardsEnabled: Boolean, menuClosed: Int, download: suspend (DeliveredFile) -> File, browser: BrowserCardHost?,
    feedbackActions: ((String) -> ResponseMessageActions)?, onReply: (String) -> Unit, onDayHeight: (String, Int) -> Unit,
    onLive: (ai.impo.client.GadgetOrigin.LiveSession) -> Unit, onCall: (ai.impo.client.CallRecord) -> Unit, onSelecting: (String, Boolean) -> Unit,
    onMenuClosed: (String) -> Unit, onReplyLink: (String, String) -> Unit, send: (String) -> Unit, below: @Composable (String) -> Unit, outgoing: ai.impo.client.OutgoingMessage? = null, retryOutgoing: () -> Unit = {}) {
    Column(Modifier.fillMaxWidth()) {
        // As on iOS, the new-messages line sits above the day label of its message.
        if (newMessages) NewMessagesSeparator(Modifier.testTag("conversation.newMessages"))
        dayLabel?.let { label ->
            ChatDaySeparator(label, Modifier.testTag("conversation.day.${message.id}")
                .onSizeChanged { onDayHeight(message.id, it.height) })
        }
        Spacer(Modifier.height(if (message.role == "user") 14.dp else 8.dp))
        val origin = message.gadget
        if (message.role == "user" && origin is ai.impo.client.GadgetOrigin.Event) GadgetEventRow(origin, message.createdAt, gadgetName, Modifier.testTag("conversation.gadgetEvent.${message.id}"))
        else if (message.role == "user" && origin is ai.impo.client.GadgetOrigin.LiveSession) SessionRow(liveRowLabel(origin), { onLive(origin) }, Modifier.testTag("conversation.gadgetLive.${message.id}"))
        else if (message.role == "user" && message.call != null) message.call?.let { call -> SessionRow(callRowLabel(call), { onCall(call) }, Modifier.testTag("conversation.call.${message.id}")) }
        else if (message.role == "user") {
            // Someone else's message sits on the left with their picture and name; the reader's own stays on the right.
            val other = message.otherAuthor(access)
            val text = message.text.ifBlank { message.files.joinToString("\n") { it.name } }
            ConversationMessageMenu(text, plain = true, reply = { onReply(text) }) { openMenu ->
                val words: @Composable () -> Unit = {
                    // As on iOS, the bubble holds only the words; files follow below it.
                    val shownText = message.text.ifBlank { outgoing?.delivery?.text.orEmpty() }
                    val sending = other == null && outgoing?.delivery?.sending == true
                    if (shownText.isNotBlank() && openMenu != null) SendingMark(sending) { UserBubble(shownText, leading = other != null, openMenu) }
                    if (message.files.isNotEmpty()) SendingMark(sending && shownText.isBlank()) { DeliveredFiles(message.files, download, alignEnd = other == null, onLongClick = openMenu) }
                    if (origin == ai.impo.client.GadgetOrigin.Voice) GadgetCaption(ImpoIcons.Mic, saidToCaption(gadgetName), end = other == null)
                }
                if (other != null) OthersMessage(other, Modifier.testTag("conversation.author.${message.id}"), words)
                else Column(Modifier.fillMaxWidth().padding(start = SenderInset), horizontalAlignment = Alignment.End,
                    verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    words()
                    if (outgoing != null) {
                        val missing = outgoing.files.filter { file -> message.files.none { it.fileId == file.fileId } }
                        if (missing.isNotEmpty()) DeliveredFiles(missing, download, alignEnd = true)
                        OutgoingDeliveryStatus(outgoing.delivery, retryOutgoing)
                    }
                }
            }
        } else Column(Modifier.fillMaxWidth().padding(end = 14.dp).impoReadingCard().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            groupAgent?.let { (name, avatar) ->
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    AssistantAvatar(avatar, 22)
                    Text(name, style = MaterialTheme.typography.labelMedium, color = Muted)
                }
            }
            // Made once per message, not per pass: a new actions value would make the reply's actions run again.
            val actions = remember(message.id, message.text, feedbackActions, onReply) {
                (feedbackActions?.invoke(message.id) ?: ResponseMessageActions()).copy(reply = { onReply(message.readableText) })
            }
            // Text and widgets in reading order (contracts/reply-parts.md, Widgets); decoded once per message value.
            var textIndex = 0
            message.answer.forEach { segment -> when (segment) {
                // A Family's trail and photo links alone on a line are cards between the text (contracts/reply-parts.md).
                is ai.impo.client.AnswerSegment.Markdown -> FamilyReplyText(segment.text) { text -> val index = textIndex++; key("text-$index") {
                    RichResponse(text, Modifier.fillMaxWidth(), message.status !in ai.impo.client.TERMINAL_MESSAGE_STATUSES,
                        onSelectionChanged = { active -> onSelecting(if (index == 0) message.id else "${message.id}:$index", active) },
                        messageActions = actions, onMenuClosed = { onMenuClosed(message.id) }, replyParts = true,
                        onReplyLink = if (linksActive) ({ label -> onReplyLink(message.id, label) }) else null, menuText = message.readableText)
                } }
                // Each widget view has its own surface manager, so the same widget in two messages stays separate.
                is ai.impo.client.AnswerSegment.Widget -> key("${message.id}:${segment.widget.surfaceId}") { GeneratedWidget(segment.widget, cardsEnabled, send) }
            } }
            if (message.files.isNotEmpty()) {
                val text = message.readableText.ifBlank { message.files.joinToString("\n") { it.name } }
                ConversationMessageMenu(text, plain = message.readableText.isBlank(), reply = { onReply(text) }) { openMenu ->
                    DeliveredFiles(message.files, download, onLongClick = openMenu)
                }
            }
            if (message.actions.isNotEmpty()) ClientActions(message.actions)
            if (browser != null && message.browserCards.isNotEmpty()) BrowserCards(message.browserCards, browser,
                if (linksActive) ({ text -> onReplyLink(message.id, text) }) else null)
            if (message.gadget == ai.impo.client.GadgetOrigin.Spoken) GadgetCaption(ImpoIcons.Volume2, SpokenCaption, end = false)
            if (message.status == "completed" && message.text.isNotBlank()) ReplyActions(message.id, message.readableText, actions, message.usage.takeIf { debugMode }, menuClosed,
                onSelectionChanged = { active -> onSelecting("row:${message.id}", active) })
            val replyNotice = when {
                message.status == "failed" && message.replyError == "content_policy_violation" -> "The model blocked this reply after a content safety check."
                message.status == "failed" -> "Reply failed"
                message.status == "cancelled" -> "Reply stopped"
                else -> null
            }
            if (replyNotice != null) Text(replyNotice, style = MaterialTheme.typography.labelMedium, color = Muted,
                modifier = Modifier.testTag("conversation.status.${message.id}"))
            below(message.id)
        }
    }
}
/** A dim band sweeps across the live activity line, then rests; same cycle on iOS and Web. */
@Composable private fun Modifier.activityShimmer(): Modifier {
    if (!LocalTabVisible.current) return this
    val center by androidx.compose.animation.core.rememberInfiniteTransition(label = "activityShimmer").animateFloat(-0.2f, 1.2f,
        androidx.compose.animation.core.infiniteRepeatable(androidx.compose.animation.core.keyframes {
            durationMillis = 2400
            -0.2f at 0 using androidx.compose.animation.core.FastOutSlowInEasing
            1.2f at 1440
        }), label = "activityShimmerCenter")
    return graphicsLayer(compositingStrategy = androidx.compose.ui.graphics.CompositingStrategy.Offscreen).drawWithContent {
        drawContent()
        val black = androidx.compose.ui.graphics.Color.Black
        drawRect(androidx.compose.ui.graphics.Brush.horizontalGradient(listOf(black, black.copy(alpha = 0.35f), black),
            startX = (center - 0.15f) * size.width, endX = (center + 0.15f) * size.width), blendMode = androidx.compose.ui.graphics.BlendMode.DstIn)
    }
}
/**
 * The iOS user bubble, words only, 21dp corners. The reader's own is the own colour (contracts/family.md, Own message
 * colour) with its small 5dp corner bottom trailing; someone else's is the card surface (the composer's fill) with the
 * small corner top leading, at their picture.
 */
internal fun userBubbleShape(leading: Boolean) =
    if (leading) RoundedCornerShape(topStart = 5.dp, topEnd = 21.dp, bottomEnd = 21.dp, bottomStart = 21.dp)
    else RoundedCornerShape(topStart = 21.dp, topEnd = 21.dp, bottomEnd = 5.dp, bottomStart = 21.dp)
private val SenderInset = 40.dp

@Composable private fun UserBubble(text: String, leading: Boolean, openMenu: () -> Unit) {
    val textColor = if (leading) Ink else OnOwnBubble
    val menu by rememberUpdatedState(openMenu)
    Surface(modifier = Modifier.pointerInput(Unit) { detectTapGestures(onLongPress = { menu() }) }
        .semantics { onLongClick("Message actions") { menu(); true } },
        shape = userBubbleShape(leading), color = if (leading) RaisedPaper else OwnBubble, contentColor = textColor) {
        Text(text, style = MaterialTheme.typography.bodySmall.copy(lineHeight = 22.sp), color = textColor, modifier = Modifier.padding(horizontal = 17.dp, vertical = 13.dp))
    }
}
/**
 * Someone else's message, as in a WeChat group (contracts/family.md, Others' messages on the left): a 36dp picture
 * top-aligned with the name, 8dp, then the name (12sp, muted, one line), 4dp, and the bubble with its files and
 * caption under it, leading. The row keeps 40dp free on the trailing side. Every message shows its picture and name.
 */
@Composable private fun OthersMessage(author: OtherAuthor, nameModifier: Modifier, content: @Composable () -> Unit) {
    Row(Modifier.fillMaxWidth().padding(end = SenderInset), verticalAlignment = Alignment.Top) {
        AuthorPicture(author)
        Spacer(Modifier.width(8.dp))
        Column(Modifier.weight(1f)) {
            Text(author.name, nameModifier, color = Muted, fontSize = 12.sp, lineHeight = 16.sp, maxLines = 1,
                overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
            Spacer(Modifier.height(4.dp))
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) { content() }
        }
    }
}
/** The writer's picture: a member's face or initials on the neutral circle, a gadget's icon on it. Decorative: no semantics, no tap. */
@Composable private fun AuthorPicture(author: OtherAuthor) {
    val size = 36.dp
    if (!author.gadget) PersonAvatar(author.name, author.imageUrl, size)
    else Box(Modifier.size(size).clip(androidx.compose.foundation.shape.CircleShape).background(Sage).clearAndSetSemantics { }, contentAlignment = Alignment.Center) {
        Icon(ImpoIcons.Waypoints, null, Modifier.size(size * .45f), tint = QuietIcon)
    }
}
/** iOS: connection trouble is one thin muted line; problems with what is being sent are composer notice cards. */
@Composable internal fun ComposerNotices(conversation: ConversationState, error: String?, retry: () -> Unit, reload: () -> Unit) {
    Column(Modifier.fillMaxWidth()) {
        conversation.deliveryRecovery?.let { ComposerNoticeCard(it, Modifier.testTag("chat.savedRecovery"), "Reload saved messages" to reload, "chat.savedRecovery.reload") }
        if (conversation.connectionLost) ConnectionLine(conversation.loading, reload)
        if (conversation.canRetryPendingMessage && conversation.outgoing.isEmpty()) ComposerNoticeCard(conversation.sendError
            ?: if (conversation.pendingVoice != null) "Voice message saved. Retry sends it once." else "Couldn't confirm your message. Retry sends it once.",
            Modifier.testTag("chat.pending"), "Retry" to retry, "chat.retry")
        else if (conversation.outgoing.isEmpty()) conversation.sendError?.let { ComposerNoticeCard(it, Modifier.testTag("chat.sendError")) }
        error?.let { ComposerNoticeCard(it, Modifier.testTag("chat.error")) }
    }
}
/** iOS ConversationConnectionLine: 12sp muted, a small mark while reconnecting, Reload in semibold ink. */
@Composable private fun ConnectionLine(reconnecting: Boolean, reload: () -> Unit) {
    Row(Modifier.fillMaxWidth().padding(horizontal = 28.dp).heightIn(min = 44.dp).testTag("chat.connection"), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        if (reconnecting) ImpoLoadingIndicator(Modifier.size(20.dp), "Reconnecting")
        Text(if (reconnecting) "Reconnecting…" else "Can't reach Impo", style = MaterialTheme.typography.labelMedium, color = Muted)
        if (!reconnecting) Text("Reload", style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold), color = Ink,
            modifier = Modifier.heightIn(min = 44.dp).clickable(onClick = reload).wrapContentHeight().testTag("chat.connection.action"))
    }
}
/** iOS ProgressView with a label: the loading mark, then a muted line. */
@Composable private fun ChatLoadingLine(label: String, size: androidx.compose.ui.unit.Dp, style: androidx.compose.ui.text.TextStyle) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(if (size < 24.dp) 8.dp else 12.dp)) {
        ImpoLoadingIndicator(Modifier.size(size), label)
        Text(label, style = style, color = Muted, modifier = Modifier.clearAndSetSemantics {})
    }
}
/** What the composer needs from the conversation. A data class of values, so a streaming delta that changes none of them skips the composer. */
internal data class ComposerConversation(val busy: Boolean, val ready: Boolean, val admissionPending: Boolean) {
    constructor(conversation: ConversationState) : this(
        busy = conversation.activeSubmissionIds.isNotEmpty() || (conversation.busy && conversation.pendingVoice == null),
        ready = !conversation.hasPendingMessage && !conversation.loading && conversation.deliveryRecovery == null,
        admissionPending = conversation.pendingVoice?.transcribing == true)
}
internal data class ChatMention(val name: String, val target: GadgetMentionTarget? = null)

internal fun mentionChoices(agent: String?, gadgets: List<ai.impo.client.Gadget>, group: Boolean, query: String): List<ChatMention> {
    val scope = if (group) GadgetMentionScope.Group else GadgetMentionScope.Personal
    return (listOfNotNull(agent?.let { ChatMention(it) }) + gadgets.map { ChatMention(it.name, GadgetMentionTarget(it.pairingId, scope)) })
        .filter { it.name.isNotBlank() && it.name.contains(query, ignoreCase = true) }.take(6)
}

@Composable private fun MessageComposer(vm: AppViewModel, conversation: ComposerConversation, send: (String, List<UploadedAttachment>, GadgetMentionTarget?, () -> Unit, () -> Unit) -> Unit, cancel: () -> Unit,
    prefix: String, available: Boolean, sessionKey: Any?, voiceKey: String, isCurrent: () -> Boolean, interactive: Boolean = true, replyQuote: String? = null, consumeReply: () -> Unit = {}, onCall: (() -> Unit)? = null, onLive: (() -> Unit)? = null, draftTaskId: String? = null,
    allowAttachments: Boolean = true, attachments: ComposerAttachments = rememberComposerAttachments(vm, prefix, sessionKey)) {
    var text by rememberSaveable(sessionKey) { mutableStateOf("") }
    var editRevision by rememberSaveable(sessionKey) { mutableIntStateOf(0) }
    var replyRevision by remember(sessionKey) { mutableIntStateOf(0) }
    VisibleLaunchedEffect(attachments.consumedDraftRevision) {
        if (isCurrent() && attachments.consumedDraftRevision == editRevision) { text = ""; editRevision++ }
    }
    VisibleLaunchedEffect(replyQuote) {
        if (replyQuote != null && isCurrent()) { text = messageReplyDraft(replyQuote, text); editRevision++; replyRevision++; consumeReply() }
    }
    // Files attached before the conversation said this account is a member never go with the words.
    VisibleLaunchedEffect(allowAttachments) { if (!allowAttachments) attachments.clear() }
    // Share to Impo (contracts/share-to-impo.md): shared files upload into this composer and shared text joins the draft; nothing is sent.
    val shared by vm.share.collectAsStateWithLifecycle()
    val appState by vm.state.collectAsStateWithLifecycle()
    val incoming = shared.takeIf { prefix == "chat" && available && appState.shareStep(it) == ShareStep.Take }
    val sharedDelivery = remember(sessionKey) { PageDelivery() }
    VisibleLaunchedEffect(incoming) {
        if (incoming != null && isCurrent() && sharedDelivery.accept(incoming)) {
            if (incoming.text.isNotEmpty()) { text = listOf(text.trimEnd(), incoming.text).filter { it.isNotEmpty() }.joinToString("\n"); editRevision++ }
            replyRevision++
        }
    }
    val mentionsEnabled = prefix == "chat" && appState.profile.familyChat == true
    val groupChat = mentionsEnabled && appState.groupChat
    val body = QuotedDraft(text).body
    var selectedMention by remember(sessionKey) { mutableStateOf<ChatMention?>(null) }
    var mentionX by remember(sessionKey) { mutableStateOf<Float?>(null) }
    val query = if (mentionsEnabled) MainChatMentions.query(body) else null
    if (query != null) {
        val choices = mentionChoices(appState.agentMentionName.takeIf { groupChat }, appState.gadgets, groupChat, query)
        if (choices.isNotEmpty()) MentionMenu(mentionX) {
            for (choice in choices) Row(Modifier.fillMaxWidth().heightIn(min = 44.dp).clip(RoundedCornerShape(12.dp)).clickable(role = androidx.compose.ui.semantics.Role.Button) {
                text = QuotedDraft(text).withBody(MainChatMentions.complete(body, choice.name)); editRevision++
                if (choice.target != null) selectedMention = choice
                replyRevision++
            }.padding(horizontal = 12.dp).testTag("chat.mention.${choice.target?.pairingId ?: "agent"}"),
                horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                if (choice.target == null) AssistantAvatar(appState.profile.avatar, 26)
                else Box(Modifier.size(26.dp), contentAlignment = Alignment.Center) { Icon(ImpoIcons.Waypoints, null, Modifier.size(17.dp), tint = QuietIcon) }
                Text(choice.name, Modifier.weight(1f, fill = false), style = MaterialTheme.typography.bodyMedium, color = Ink, maxLines = 1,
                    overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                Text(when (choice.target?.scope) {
                    GadgetMentionScope.Personal -> "Your gadget"
                    GadgetMentionScope.Group -> "Group gadget"
                    null -> "Agent"
                }, style = MaterialTheme.typography.bodySmall, color = Muted, maxLines = 1)
            }
        }
    }
    // A Today card's prompt fills this composer as an editable draft, focused and never sent; text already here is replaced only on confirmation.
    val suggestion = briefDraftFor(appState.pendingBriefDraft, prefix, draftTaskId)
    var chooseDraft by remember(sessionKey) { mutableStateOf(false) }
    val suggestionDelivery = remember(sessionKey) { PageDelivery() }
    VisibleLaunchedEffect(suggestion, sessionKey) {
        if (suggestion != null && isCurrent() && suggestionDelivery.accept(appState.pendingBriefDraft)) {
            if (text.isBlank() || text == suggestion) { text = suggestion; editRevision++; replyRevision++; vm.consumeBriefDraft() } else chooseDraft = true
        }
    }
    if (chooseDraft && suggestion != null && LocalTabVisible.current) AlertDialog(onDismissRequest = { chooseDraft = false; vm.consumeBriefDraft() },
        title = { Text("Use this suggestion?") }, text = { Text("You already have a message in progress. Nothing will be sent automatically.") },
        confirmButton = { TextButton(onClick = { if (isCurrent()) { text = suggestion; editRevision++; replyRevision++ }; chooseDraft = false; vm.consumeBriefDraft() }) { Text("Replace draft") } },
        dismissButton = { TextButton(onClick = { chooseDraft = false; vm.consumeBriefDraft() }) { Text("Keep current draft") } })
    ServerVoiceComposer(vm, text, { next ->
        editRevision++
        if (selectedMention?.let { !MainChatMentions.hasSelectedGadget(QuotedDraft(next).body, it.name) } == true) selectedMention = null
        text = next
    }, conversation.busy,
        conversation.ready && available, { value ->
            val target = selectedMention?.takeIf { mentionsEnabled && MainChatMentions.hasSelectedGadget(QuotedDraft(value).body, it.name) }?.target
            val revision = editRevision
            val files = attachments.files.takeIf { allowAttachments }.orEmpty()
            val notice = attachments.notice
            send(value, files, target, {
                if (isCurrent()) {
                    attachments.sent(files, notice, revision)
                    if (revision == editRevision) { text = ""; selectedMention = null; editRevision++ }
                }
            }, {
                if (isCurrent() && revision == editRevision && text.isEmpty()) { text = value; editRevision++ }
            })
        }, cancel, prefix, sessionKey, voiceKey, isCurrent,
        allowVoice = available && interactive, admissionPending = conversation.admissionPending, clearOnSend = false,
        placeholder = if (groupChat) "Message or @${appState.agentMentionName}" else "Chat or Hold to Speak",
        agentMentionName = appState.agentMentionName.takeIf { groupChat },
        attachments = attachments, focusRequest = replyRevision,
        incoming = incoming, consumeIncoming = { vm.share.value = null }, onCall = onCall, onLive = onLive, allowAttachments = allowAttachments,
        onMentionAnchor = if (mentionsEnabled) ({ mentionX = it }) else null)
}

@Composable private fun MentionMenu(at: Float?, rows: @Composable ColumnScope.() -> Unit) {
    var rowLeft by remember { mutableFloatStateOf(0f) }
    val inset = with(androidx.compose.ui.platform.LocalDensity.current) { 16.dp.toPx() }
    androidx.compose.ui.layout.Layout({
        Surface(Modifier.width(IntrinsicSize.Max).widthIn(min = 180.dp, max = 340.dp).testTag("chat.mentions"), shape = RoundedCornerShape(16.dp),
            color = RaisedPaper, border = BorderStroke(1.dp, Border), shadowElevation = 6.dp) {
            Column(Modifier.padding(4.dp), content = rows)
        }
    }, Modifier.fillMaxWidth().padding(horizontal = 18.dp).padding(bottom = 4.dp)
        .onGloballyPositioned { rowLeft = it.positionInWindow().x }) { measurables, constraints ->
        val menu = measurables.first().measure(constraints.copy(minWidth = 0))
        val x = (((at ?: rowLeft) - rowLeft - inset).toInt()).coerceAtMost(constraints.maxWidth - menu.width).coerceAtLeast(0)
        layout(constraints.maxWidth, menu.height) { menu.place(x, 0) }
    }
}

@Composable internal fun ServerVoiceComposer(vm: AppViewModel, value: String, onValueChange: (String) -> Unit, busy: Boolean, allowSend: Boolean,
    send: (String) -> Unit, cancel: () -> Unit, prefix: String, sessionKey: Any?, voiceKey: String, isCurrent: () -> Boolean,
    allowVoice: Boolean = true, admissionPending: Boolean = false,
    inputTag: String = "$prefix.input", placeholder: String = "Chat or hold to speak…", maxLength: Int = 32768, showSendControl: Boolean = true,
    attachments: ComposerAttachments = rememberComposerAttachments(vm, prefix, sessionKey), focusRequest: Int = 0, clearOnSend: Boolean = true,
    incoming: SharedInput? = null, consumeIncoming: () -> Unit = {}, onCall: (() -> Unit)? = null, onLive: (() -> Unit)? = null,
    /** False hides the camera button and the panel's Camera, Photos and Files; Call and Live stay. */
    allowAttachments: Boolean = true, agentMentionName: String? = null, onMentionAnchor: ((Float?) -> Unit)? = null) {
    val viewport = LocalTabViewport.current
    val attachmentBlocked = attachments.blocked
    val appState by vm.state.collectAsStateWithLifecycle()
    val account = appState.account
    var voiceToAgent by remember(sessionKey, agentMentionName) { mutableStateOf(false) }
    val latestValue by rememberUpdatedState(value)
    val latestCurrent by rememberUpdatedState(isCurrent)
    val latestAllowSend by rememberUpdatedState(allowSend && !attachmentBlocked && !admissionPending)
    val latestSend by rememberUpdatedState(send)
    val latestAgent by rememberUpdatedState(agentMentionName.takeIf { voiceToAgent })
    val voice = remember(account, prefix, sessionKey, voiceKey) {
        account?.let { owner ->
            ComposerVoice.streamUrl(owner.baseUrl)?.let { url ->
                val tokens = vm.auth.tokenProvider(owner)
                ComposerVoiceSetup(url, ComposerVoice.target(owner.dataKey, prefix, voiceKey), "${owner.baseUrl}|${owner.id}") { tokens.token().value }
            }
        }
    }
    fun sendVoice(text: String): Boolean {
        val message = ComposerVoice.addressed(text, latestAgent)
        if (!latestCurrent() || !latestAllowSend || latestValue.isNotBlank() || message.length > maxLength) return false
        viewport?.reveal()
        latestSend(message)
        voiceToAgent = false
        return true
    }
    val context = LocalContext.current
    val voiceMode by ComposerInputMode.voice(context).collectAsStateWithLifecycle()
    var panelOpen by remember(sessionKey) { mutableStateOf(false) }
    val focusManager = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    BackHandler(panelOpen) { panelOpen = false }
    AttachmentPicker(vm, attachments, sessionKey, allowSend, isCurrent, incoming, consumeIncoming) { actions ->
    VoiceComposer(value, onValueChange, busy, allowSend && !attachmentBlocked && value.length <= maxLength, { viewport?.reveal(); send(it) }, cancel, prefix, sessionKey,
        voice = voice, onVoiceSend = { text, _ -> sendVoice(text) }, isCurrent = isCurrent, voicePending = admissionPending, allowVoice = allowVoice && !attachmentBlocked, uploading = attachmentBlocked, hasAttachments = attachments.files.isNotEmpty(),
        inputTag = inputTag, placeholder = placeholder, assistantName = appState.profile.assistantName, maxLength = maxLength, showSendControl = showSendControl, focusRequest = focusRequest, clearOnSend = clearOnSend,
        voiceMode = voiceMode, onVoiceModeChange = { ComposerInputMode.set(context, it) }, onInputFocused = { panelOpen = false },
        agentMentionName = agentMentionName, voiceToAgent = voiceToAgent, onVoiceAgentChange = { voiceToAgent = it }, onMentionAnchor = onMentionAnchor,
        leading = if (allowAttachments) ({ IconButton(onClick = { panelOpen = false; actions.camera() }, enabled = actions.enabled, modifier = Modifier.size(44.dp).testTag("$prefix.camera")) { Icon(ImpoIcons.Camera, "Take a photo", Modifier.size(20.dp), tint = QuietIcon) } }) else null,
        trailing = if (allowAttachments || onCall != null || onLive != null) ({ IconButton(onClick = { if (panelOpen) panelOpen = false else { focusManager.clearFocus(); keyboard?.hide(); panelOpen = true } },
            modifier = Modifier.size(44.dp).testTag("attachments.add")) { Icon(if (panelOpen) ImpoIcons.X else ImpoIcons.Plus, if (panelOpen) "Close attachments" else "Attach", Modifier.size(20.dp), tint = QuietIcon) } }) else null,
        panel = if (panelOpen) ({ AttachmentPanel(actions, onCall, onLive, { panelOpen = false }, prefix, attachments = allowAttachments) }) else null)
    }
}
@Composable fun NewTaskDialog(vm: AppViewModel, state: AppState, go: (String) -> Unit, onDismiss: () -> Unit) {
    val draftBriefId by rememberSaveable { mutableStateOf(state.pendingTaskDraft?.feedSource?.briefId) }
    val draftCardId by rememberSaveable { mutableStateOf(state.pendingTaskDraft?.feedSource?.cardId) }
    val feedSource = if (draftBriefId != null && draftCardId != null) FeedTaskSource(draftBriefId!!, draftCardId!!) else null
    var prompt by rememberSaveable { mutableStateOf(state.pendingTaskDraft?.text ?: "") }
    var editRevision by rememberSaveable { mutableStateOf(0) }
    VisibleLaunchedEffect(Unit) { vm.consumeTaskDraft() }
    val owner = state.account?.contextScope
    val taskFiles = rememberComposerAttachments(vm, "newTask", owner to "newTask")
    VisibleLaunchedEffect(taskFiles.consumedDraftRevision) {
        if (vm.state.value.account?.contextScope == owner && taskFiles.consumedDraftRevision == editRevision) { prompt = ""; editRevision++ }
    }
    var visible by remember { mutableStateOf(true) }
    DisposableEffect(Unit) { onDispose { visible = false } }
    fun dismiss() { visible = false; onDismiss() }
    fun openTask(id: String) { if (visible && vm.state.value.account?.contextScope == owner) { dismiss(); go("task/$id") } }
    fun createTask(text: String) {
        if ((text.isBlank() && taskFiles.files.isEmpty()) || taskFiles.blocked || text.length > 4000 || "createTask" in state.busy || state.pendingTask != null) return
        val revision = editRevision
        val files = taskFiles.files
        val notice = taskFiles.notice
        vm.createTask(text.trim(), files.map { it.id }, feedSource, files = files.map { it.deliveredFile }, captured = {
            if (vm.state.value.account?.contextScope == owner) {
                taskFiles.sent(files, notice, revision)
                if (editRevision == revision) { prompt = ""; editRevision++ }
            }
        }, captureFailed = {
            if (vm.state.value.account?.contextScope == owner && editRevision == revision && prompt.isEmpty()) { prompt = text; editRevision++ }
        }) { id -> openTask(id) }
    }
    Dialog(onDismissRequest = ::dismiss, properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        val view = LocalView.current
        val dark = Paper.luminance() < 0.5f
        SideEffect { (view.parent as? DialogWindowProvider)?.window?.let { window ->
            WindowCompat.getInsetsController(window, view).apply { isAppearanceLightStatusBars = !dark; isAppearanceLightNavigationBars = !dark }
        } }
        Surface(Modifier.fillMaxSize().frostedBackground(), color = androidx.compose.ui.graphics.Color.Transparent, contentColor = Ink) {
            Column(Modifier.fillMaxSize().systemBarsPadding().imePadding()) {
                PageHeader("New conversation", back = ::dismiss)
                Column(Modifier.weight(1f).fillMaxWidth().padding(18.dp)) {
                    state.taskOutgoing?.let { entry ->
                        LocalOutgoingRow(entry.outgoing(entry.delivery?.scope ?: owner.orEmpty()), vm::downloadFile) { vm.recoverTask(::openTask) }
                        entry.taskReceipt?.let { receipt -> TextButton(onClick = { openTask(receipt.taskId) }) { Text("Open conversation") } }
                    }
                }
                Column(Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 12.dp)) {
                    ErrorNotice(state.errors["createTask"])
                    if (state.pendingTask != null && state.taskOutgoing == null) TextButton(onClick = { vm.recoverTask(::openTask) }, enabled = "createTask" !in state.busy) {
                        Text("Retry last message")
                    }
                    ServerVoiceComposer(vm, prompt, { prompt = it; editRevision++ }, "createTask" in state.busy, state.pendingTask == null,
                        ::createTask, {}, "newTask", owner to "newTask", ComposerVoice.NEW_TASK, { vm.state.value.account?.contextScope == owner },
                        allowVoice = "createTask" !in state.busy && state.pendingTask == null,
                        inputTag = "tasks.prompt", placeholder = "What would you like to talk about?", maxLength = 4000,
                        attachments = taskFiles,
                        focusRequest = if (feedSource != null) 1 else 0, clearOnSend = false)
                }
            }
        }
    }
}

private val chatScenarios = listOf(
    Triple("Work & Projects", "Move your ideas and everyday projects forward", R.drawable.scene_work),
    Triple("Schedule & To-dos", "Make room for what matters in your day", R.drawable.scene_schedule),
    Triple("Health & Fitness", "Build a routine for movement and recovery", R.drawable.scene_health),
    Triple("Investing & Personal Finance", "Research options and organize your goals", R.drawable.scene_finance))

internal enum class OpeningSetup(val tag: String) { Connect("connect"), Health("health"), Rewind("rewind") }
internal fun connectCopy(gmail: Boolean, calendar: Boolean): Pair<String, String>? = when {
    !gmail && !calendar -> "Connect Gmail and Calendar" to "Let Impo read your inbox and schedule when you ask"
    !gmail -> "Connect Gmail" to "Let Impo read your inbox when you ask"
    !calendar -> "Connect your calendar" to "Let Impo read your schedule when you ask"
    else -> null
}
internal fun openingSetup(connectors: List<ai.impo.client.Connector>?, calendarShared: Boolean, rewinds: Int?, recording: Boolean,
    healthAvailable: Boolean = false, healthShared: Boolean = false): List<OpeningSetup> {
    fun linked(toolkit: String) = connectors.orEmpty().any { it.toolkit == toolkit && (it.status == "connected" || it.status == "expired") }
    return listOfNotNull(
        OpeningSetup.Connect.takeIf { connectors != null && connectCopy(linked("gmail"), calendarShared || linked("googlecalendar")) != null },
        OpeningSetup.Health.takeIf { healthAvailable && !healthShared },
        OpeningSetup.Rewind.takeIf { rewinds == 0 && !recording },
    )
}
private object RewindArt

@Composable internal fun MainChatOpening(displayName: String, assistantName: String, enabled: Boolean, research: ai.impo.client.ProfileResearch? = null,
    setup: List<OpeningSetup> = emptyList(), connect: Pair<String, String>? = null, openConnections: () -> Unit = {}, connectHealth: () -> Unit = {},
    startRewind: () -> Unit = {}, group: Boolean = false, offerDraft: (String) -> Unit, send: (String) -> Unit) {
    var page by rememberSaveable { mutableStateOf(0) }
    val choose: (String) -> Unit = { title -> send(if (title == "Something else") "I have something else in mind" else "Let's start with ${title.lowercase()}.") }
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Row(Modifier.fillMaxWidth().padding(top = 32.dp, bottom = 8.dp), verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("${if (displayName.isBlank()) "Hey" else "Hey $displayName"}! I’m $assistantName, your agent.",
                    style = MaterialTheme.typography.bodyLarge.copy(lineHeight = 24.sp), color = Muted)
                Text("What's on your mind today?", style = MaterialTheme.typography.headlineLarge, color = Ink, modifier = Modifier.testTag("chat.greeting"))
            }
            androidx.compose.foundation.Image(androidx.compose.ui.res.painterResource(R.drawable.greeting_orb), null,
                Modifier.size(96.dp))
        }
        ProfileResearchOpening(assistantName, research, enabled) { found, index -> send(found.suggestions[index].prompt) }
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = { page = 0 }, enabled = page > 0) { Icon(ImpoIcons.ChevronLeft, "Previous scenarios", tint = QuietIcon) }
            Spacer(Modifier.weight(1f))
            Text("${page + 1} / 2", style = MaterialTheme.typography.labelMedium, color = QuietIcon)
            Spacer(Modifier.weight(1f))
            IconButton(onClick = { page = 1 }, enabled = page < 1, modifier = Modifier.testTag("scenario.next")) { Icon(ImpoIcons.ChevronRight, "More scenarios", tint = QuietIcon) }
        }
        Text("What should we start with?", style = MaterialTheme.typography.titleLarge, color = Ink, modifier = Modifier.padding(bottom = 2.dp))
        if (page == 0) {
            setup.forEachIndexed { index, row ->
                when (row) {
                    OpeningSetup.Connect -> connect?.let { (title, line) -> ScenarioRow(title, line, ImpoIcons.Plug, index + 1, enabled, Modifier.testTag("scenario.setup.connect"), openConnections) }
                    OpeningSetup.Health -> ScenarioRow("Connect Health", "Let Impo see your sleep, activity and heart rate when you ask", ImpoIcons.Heart, index + 1, enabled,
                        Modifier.testTag("scenario.setup.health"), connectHealth)
                    OpeningSetup.Rewind -> ScenarioRow("Start a Rewind", "Capture every second of your day. Impo turns it into notes.", RewindArt, index + 1, enabled,
                        Modifier.testTag("scenario.setup.rewind"), startRewind)
                }
            }
            if (group) OutingStarter(assistantName, setup.size + 1, enabled, offerDraft)
            else {
                ScenarioRow("Generate an image", "Describe the image you want to make", ImpoIcons.Image, setup.size + 1, enabled) {
                    offerDraft("Help me generate an image. Ask what I want it to show.")
                }
                ScenarioRow("Make a short video", "Start with a script and a shot list", ImpoIcons.FileVideo, setup.size + 2, enabled) {
                    offerDraft("Help me make a short video. Ask about my idea, then draft a script and a shot list.")
                }
            }
            val starterCount = if (group) 1 else 2
            chatScenarios.forEachIndexed { index, (title, subtitle, art) ->
                ScenarioRow(title, subtitle, art, setup.size + starterCount + index + 1, enabled, Modifier.testTag("scenario.$index")) { choose(title) }
            }
        } else {
            ScenarioRow("Everyday Life", "A little more space for the things you love", ImpoIcons.Sun, enabled = enabled) { choose("Everyday Life") }
            ScenarioRow("Learning & Ideas", "Explore a question, a book, or something new", ImpoIcons.BookOpen, enabled = enabled) { choose("Learning & Ideas") }
            ScenarioRow("Something else", "I have something else in mind", ImpoIcons.MessageCircle, enabled = enabled, modifier = Modifier.testTag("scenario.other")) { choose("Something else") }
        }
    }
}

@Composable private fun OutingStarter(agent: String, number: Int? = null, enabled: Boolean, offerDraft: (String) -> Unit) {
    ScenarioRow("Plan a group outing", "Ask @$agent to suggest ideas for everyone", R.drawable.scene_travel, number, enabled,
        Modifier.testTag("scenario.group.outing")) {
        offerDraft("@$agent Help us plan an outing together. Ask what dates and activities work for everyone.")
    }
}

@Composable private fun ScenarioRow(title: String, subtitle: String, art: Any, number: Int? = null, enabled: Boolean, modifier: Modifier = Modifier, onClick: () -> Unit) {
    Row(modifier.fillMaxWidth().heightIn(min = 60.dp).clip(RoundedCornerShape(12.dp)).clickable(enabled = enabled, onClick = onClick)
        .padding(horizontal = 12.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Box(Modifier.size(40.dp), contentAlignment = Alignment.Center) {
            when (art) {
                is Int -> androidx.compose.foundation.Image(androidx.compose.ui.res.painterResource(art), null, Modifier.fillMaxSize())
                is androidx.compose.ui.graphics.vector.ImageVector -> Icon(art, null, Modifier.size(24.dp), tint = LocalImpoColors.current.iconStrong)
                RewindArt -> RewindMark(32.dp)
            }
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium, color = Ink)
            Text(subtitle, style = MaterialTheme.typography.labelMedium, color = Muted)
        }
        if (number != null) Text(String.format(java.util.Locale.ROOT, "%02d", number), style = MaterialTheme.typography.labelMedium, color = Muted,
            modifier = Modifier.clearAndSetSemantics { })
        Icon(ImpoIcons.ChevronRight, null, Modifier.size(14.dp), tint = QuietIcon)
    }
}

@Composable internal fun OutgoingDeliveryStatus(delivery: ai.impo.client.OutgoingDelivery, retry: () -> Unit) {
    if (!delivery.showsLine) return
    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.End) {
        Text("Couldn't confirm this message.", style = MaterialTheme.typography.labelMedium, color = Muted,
            modifier = Modifier.semantics { contentDescription = "Message delivery unconfirmed" })
        if (delivery.canRetry) TextButton(onClick = retry, modifier = Modifier.heightIn(min = 48.dp).testTag("message.retry.${delivery.clientId}")) { Text("Retry message") }
    }
}
@Composable internal fun SendingMark(sending: Boolean, content: @Composable () -> Unit) {
    Box {
        content()
        if (sending) CircularProgressIndicator(Modifier.align(Alignment.CenterStart).offset(x = (-24).dp).size(14.dp).testTag("message.sending")
            .semantics { contentDescription = "Sending message" }, color = Muted, strokeWidth = 1.5.dp)
    }
}
@Composable internal fun LocalOutgoingRow(row: ai.impo.client.OutgoingMessage, download: suspend (DeliveredFile) -> File, retry: () -> Unit) {
    val sending = row.delivery.sending
    Column(Modifier.fillMaxWidth().padding(start = SenderInset, top = 14.dp), horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (row.delivery.text.isNotEmpty()) SendingMark(sending) { UserBubble(row.delivery.text, leading = false, openMenu = {}) }
        else if (row.files.isEmpty()) SendingMark(sending) { Text("Voice message saved", style = MaterialTheme.typography.bodySmall, color = Ink) }
        if (row.files.isNotEmpty()) SendingMark(sending && row.delivery.text.isEmpty()) { DeliveredFiles(row.files, download, alignEnd = true) }
        OutgoingDeliveryStatus(row.delivery, retry)
    }
}

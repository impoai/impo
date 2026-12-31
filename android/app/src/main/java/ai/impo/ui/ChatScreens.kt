package ai.impo.ui


import ai.impo.client.isVideo
import ai.impo.replyErrorNotice
import ai.impo.unreadDescription
import ai.impo.title
import ai.impo.detail
import ai.impo.text
import ai.impo.summary
import ai.impo.label
import ai.impo.displayName
import ai.impo.appString
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.activity.compose.BackHandler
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
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.animation.core.animateFloat
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.onLongClick
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.unit.sp
import ai.impo.R
import ai.impo.visibleActivitySummary
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.repeatOnLifecycle
import ai.impo.FamilyText
import ai.impo.client.outgoing
import ai.impo.client.bodyUnavailable
import ai.impo.client.FeedTaskSource
import ai.impo.client.FamilyPerson
import ai.impo.nativebridge.ComposerVoice
import ai.impo.nativebridge.ComposerVoiceSetup
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import ai.impo.client.ConversationState
import ai.impo.client.Connector
import ai.impo.client.DRIVE_RESOURCE
import ai.impo.client.DRIVE_FILE_UNAVAILABLE
import ai.impo.client.DriveFileReference
import ai.impo.client.DriveSkill
import ai.impo.client.groupEvent
import ai.impo.client.unknownSystemRow
import ai.impo.client.ProtocolJson
import ai.impo.client.MainChatMentions
import ai.impo.client.inserting
import ai.impo.client.memberChoices
import ai.impo.client.mentionsReader
import ai.impo.client.sentMentions
import ai.impo.client.unreadMention
import ai.impo.client.SkillCommands
import ai.impo.client.messageReplyDraft
import ai.impo.client.GroupAskAgent
import ai.impo.client.MainChatComposerMode
import ai.impo.client.isAgentQuestion
import ai.impo.client.ADDRESSED_TO_AGENT
import ai.impo.client.GadgetMentionScope
import ai.impo.client.GadgetMentionTarget
import ai.impo.client.UnreadOpening
import ai.impo.client.GroupOpening
import ai.impo.client.groupOpening
import ai.impo.client.SessionReads
import ai.impo.client.SessionVisit
import ai.impo.client.following
import ai.impo.client.unreadOpening
import ai.impo.client.LiveChoice
import ai.impo.client.ShareStep
import ai.impo.client.callAvailable
import ai.impo.client.canRetryPendingMessage
import ai.impo.client.DeliveredFile
import ai.impo.client.VoiceDelivery
import ai.impo.client.OtherAuthor
import ai.impo.client.otherAuthor
import java.io.File
import ai.impo.data.AppState
import ai.impo.data.AppViewModel
import ai.impo.data.GroupVoice
import ai.impo.data.briefDraftFor
import ai.impo.data.inviteGroup
import ai.impo.data.SharedInput
import ai.impo.nativebridge.DeviceCoordinator
import kotlinx.serialization.encodeToString

@Composable fun ChatScreen(vm: AppViewModel, state: AppState, go: (String) -> Unit, interactive: Boolean = true, entry: String? = null,
    headerHeight: androidx.compose.ui.unit.Dp = 0.dp, typeRequest: Int = 0, listAlongside: Boolean = false, startRewind: () -> Unit = {}, aboveComposer: @Composable () -> Unit = {}) {
    val base = state.chat?.state?.collectAsStateWithLifecycle()?.value ?: ConversationState()
    val photo = vm.photoLife?.outgoing?.takeIf { state.account?.context?.ownerId == null }
    val conversation = if (photo == null) base else base.copy(outgoing = base.outgoing + photo)
    VisibleLaunchedEffect(state.account?.contextScope) {
        if (state.activeFamily == null && state.connectors.isEmpty()) vm.refreshConnectors(reconcilePending = false)
    }
    val owner = state.account?.contextScope
    ShowsResource(vm, owner, DRIVE_RESOURCE, load = false)
    VisibleLaunchedEffect(owner) {
        val scope = owner ?: return@VisibleLaunchedEffect
        vm.redrawDriveChat()
        launch { vm.refreshDriveSkills(scope) }
        vm.driveChanges.collect { vm.refreshDriveSkills(scope) }
    }
    val session = state.chat
    var previousEntry by remember { mutableStateOf<String?>(null) }
    val newEntry = remember(entry, LocalTabVisit.current) { entry != null && entry != previousEntry }
    SideEffect { if (entry != null) previousEntry = entry }
    val waiting = state.groupWaiting
    val sessionKey = owner
    val download = remember(vm) { vm::downloadFile }
    val registeredDeviceId by vm.devices.deviceId.collectAsStateWithLifecycle()
    val showMentions = state.profile.familyChat == true
    val usedReplyLinks by vm.usedReplyLinks.collectAsStateWithLifecycle()
    if (showMentions) ShowsResource(vm, owner, "gadgets")
    val context = LocalContext.current
    val groupId = state.activeFamily?.ownerId
    val groupOpen by vm.groupOpens.collectAsStateWithLifecycle()
    val askGroup = groupId?.let { "$it#$groupOpen" }
    val askAvailable = groupId != null
    val askIdle = if (vm.debugAskShortIdle) GroupAskAgent.SHORT_IDLE_MILLIS else GroupAskAgent.IDLE_MILLIS
    var askState by rememberSaveable(stateSaver = GroupAskSaver) { mutableStateOf(GroupAskAgent(askGroup, askIdle)) }
    val ask = askState.inGroup(askGroup, askIdle)
    val askOn = askAvailable && ask.isOn
    val composerMode = MainChatComposerMode.of(inGroup = groupId != null)
    var inviting by remember(owner) { mutableStateOf(false) }
    val groupChatVisit = groupId.takeIf { LocalTabVisible.current }
    var askHint by remember(owner, groupChatVisit) { mutableStateOf(false) }
    var introVisit by remember(owner, groupChatVisit) { mutableStateOf(GroupAgentIntroVisit(GroupAskPrefs.introSeen(context))) }
    fun keepIntro(next: GroupAgentIntroVisit) {
        if (next.seen && !introVisit.seen) GroupAskPrefs.markIntroSeen(context)
        introVisit = next
    }
    fun setAsk(on: Boolean) {
        val current = askState.inGroup(askGroup, askIdle)
        val next = current.set(on && askAvailable, System.currentTimeMillis())
        askState = next
        if (next.isOn && !current.isOn) {
            val (visit, allowsHint) = introVisit.afterTurningOn()
            keepIntro(visit)
            if (allowsHint && !GroupAskPrefs.hintSeen(context)) { GroupAskPrefs.markHintSeen(context); askHint = true }
        }
    }
    val newCircle by vm.newCircle.collectAsStateWithLifecycle()
    VisibleLaunchedEffect(newCircle, groupId, groupOpen) {
        if (groupId != null && groupOpen == vm.groupOpens.value && vm.arriveInNewCircle(groupId)) setAsk(true)
    }
    val circleTemplates = rememberGroupTemplates(vm, state, enabled = waiting)
    val scene = if (waiting && groupId != null) CircleScene.of(state.groupPicture(groupId), circleTemplates) else null
    var changingScene by remember(owner) { mutableStateOf(false) }
    val usedOpeners = remember(scene, conversation.messages, conversation.outgoing) {
        val asked = conversation.messages.filter { it.role == "user" }.map { it.text } + conversation.outgoing.map { it.delivery.text }
        scene?.openers.orEmpty().filter { it in asked }.toSet()
    }
    val showsIntro = introVisit.shouldShow(inGroupChat = groupChatVisit != null, allowsWork = askAvailable)
    VisibleLaunchedEffect(ask.deadline) {
        val deadline = ask.deadline ?: return@VisibleLaunchedEffect
        delay((deadline - System.currentTimeMillis()).coerceAtLeast(0))
        askState = askState.inGroup(askGroup, askIdle).expire(System.currentTimeMillis())
    }
    VisibleLaunchedEffect(askOn) { if (!askOn) askHint = false }
    VisibleLaunchedEffect(askHint) { if (askHint) { delay(8_000); askHint = false } }
    var pendingReply by remember(owner, session, waiting) { mutableStateOf<MessageReply?>(null) }
    var pendingMention by remember(owner, session, waiting) { mutableStateOf<ai.impo.client.MemberMention?>(null) }
    val mentionMember = remember(owner, session, waiting) { { person: ai.impo.client.MemberMention -> pendingMention = person } }
    val login = state.account?.requestScope
    val selfName = state.account?.name.orEmpty()
    val forward = remember(owner, groupId, login, selfName) { ChatForward(vm.forwarding, owner, groupId, login, selfName) }
    val choosing = vm.forwarding.selecting(owner)
    val chatShown = interactive && LocalTabVisible.current
    val startGroup = LocalStartGroup.current
    var personCard by remember(owner, chatShown, choosing) { mutableStateOf<FamilyPerson?>(null) }
    val showPerson = remember(owner, chatShown, choosing) { { person: FamilyPerson -> personCard = person } }
    if (owner != null && chatShown && !choosing && startGroup != null) personCard?.let { person ->
        GroupPersonCard(vm, owner, person, dismiss = { personCard = null }, startGroup = startGroup)
    }
    LaunchedEffect(owner, chatShown) { if (!chatShown || !vm.forwarding.selecting(owner)) vm.forwarding.cancel() }
    GroupUsageReads(vm, owner, state.activeFamily != null && chatShown)
    val groupUsage by vm.openGroupUsage.state.collectAsStateWithLifecycle()
    val canUpgrade = groupId == null && state.billing.plan?.isPro != true && !state.profile.planPro
    val usageNote = remember(groupUsage, owner, conversation.entries, choosing, groupId, canUpgrade) {
        groupUsage.noteIn(owner, java.time.Instant.now())?.takeIf {
            !choosing && it.spent.applies(groupId != null) && (groupId != null || canUpgrade)
        }?.let { note ->
            ai.impo.client.GroupUsageRules.noteReply(conversation.entries, note.submissionId)?.let { it to note }
        }
    }
    DisposableEffect(Unit) { onDispose { vm.forwarding.cancel() } }
    androidx.activity.compose.BackHandler(enabled = choosing && chatShown) { vm.forwarding.cancel() }
    val reply: ((MessageReply) -> Unit)? = if (waiting) null else { request ->
        val current = vm.state.value
        if (current.account?.contextScope == owner && !current.groupWaiting &&
            (!request.toAgent || current.groupChat)) {
            pendingReply = request
            if (groupId != null) setAsk(request.toAgent)
        }
    }
    var closeInputs by remember { mutableIntStateOf(0) }
    var liveNotice by remember(owner) { mutableStateOf<String?>(null) }
    var livePicker by remember(owner) { mutableStateOf<List<ai.impo.client.Gadget>?>(null) }
    var reviewingAccess by remember(owner) { mutableStateOf(false) }
    val mainSession = conversation.conversationId ?: state.sessions.mainChat(groupId)?.conversationId ?: state.readState.mainChat.conversationId
    val reading = rememberSessionReading(vm, state, mainSession.takeIf { chatShown }, sessionKey)
    // A reply read aloud, by a tap or by Auto read: the same request (contracts/message-actions.md).
    val speechLink: (String) -> (suspend () -> String) = { id -> {
        if (vm.state.value.account?.contextScope != owner) throw ai.impo.client.AccountChangedException()
        vm.messageSpeechUrl(id)
    } }
    val autoReadSwitch = remember { AutoReadSwitch.of(context) }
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
    fun askImpo(text: String, settled: () -> Unit): Boolean {
        val current = vm.state.value
        if (current.account?.contextScope != owner || current.chat !== session || !current.canSendMainChat) return false
        ReplySpeech.cancelRetries()
        vm.send(text, toAgent = true, captured = settled, captureFailed = settled)
        setAsk(true)
        return true
    }
    val welcome: @Composable () -> Unit = {
        if (scene != null) key(scene) {
            val boosted = newCircle?.creation?.group?.takeIf { it.id.equals(groupId, ignoreCase = true) }?.boosted == true && conversation.entries.isEmpty()
            CircleWelcome(scene, usedOpeners, boosted, ::askImpo, change = { changingScene = true }, invite = if (state.inviteGroup == null) null else ({ inviting = true }),
                retry = if (state.errors["family"] == null) null else ({ vm.refreshFamily() }))
        }
    }
    Column(Modifier.fillMaxSize()) {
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
        val miniGames = ai.impo.minigames.rememberMiniGameChat(state, state.spaceName ?: FamilyText.family)
        CompositionLocalProvider(LocalPhotoLinks provides photoLinks, LocalMentionMember provides mentionMember.takeIf { state.groupChat && !waiting && interactive && !choosing },
            LocalPersonCard provides showPerson.takeIf { groupId != null && startGroup != null && chatShown && !choosing },
            LocalVoiceNotes provides vm.voiceNotes.takeIf { state.groupChat },
            ai.impo.minigames.LocalMiniGames provides miniGames.takeIf { interactive && !choosing }) {
        ConversationBody(conversation, Modifier.fillMaxSize().padding(top = headerHeight), state.profile.agentName, download, browser = browserCards, onReply = reply,
            openTaskResult = { id ->
                if (chatShown && !choosing && owner != null && vm.state.value.account?.contextScope == owner && vm.state.value.chat === session) {
                    closeInputs++
                    go("task/$id")
                }
            },
            photo = photo, devices = vm.devices, reload = { vm.reloadChat() }, statusInHeader = true, accountOffline = accountOffline(vm, state), notices = {
                ComposerNotices(conversation, state.errors["chat"], { vm.retryChat() }, { vm.reloadChat() })
                state.errors["messageDelete"]?.let { error ->
                    ComposerNoticeCard(error, Modifier.testTag("chat.deleteFailed"))
                    LaunchedEffect(error) { kotlinx.coroutines.delay(4000); vm.dismissError("messageDelete") }
                }
                if (askHint && askOn) ComposerNoticeCard(stringResource(R.string.chat_ask_impo_hint), Modifier.testTag("chat.askHint"))
                ForwardNotice(vm, state, vm.forwarding)
                if (groupId != null && !choosing && chatShown) StoryDoor(vm, state)
            },
            groupChat = state.groupChat, agentMentionName = state.agentMentionName.takeIf { state.groupChat },
            groupReplyLinks = if (!state.groupChat) null else GroupReplyLinks(usedReplyLinks[state.account?.dataKey].orEmpty()) { message, label ->
                if (vm.state.value.account?.contextScope == owner && vm.state.value.chat === session) { ReplySpeech.cancelRetries(); vm.sendReplyLink(message, label) }
            },
            hidden = state.hiddenMessages, deletable = state::canDeleteMessage, onDelete = vm::deleteMessage, chatImages = true, forward = forward,
            onTapClose = { closeInputs++ }, retryPending = { vm.retryChat() }, retryOutgoing = { id -> if (id.startsWith("photos-ask:")) vm.photoLife?.retryAsk() else vm.retryChat(clientId = id) },
            dismissOutgoing = { id -> if (id.startsWith("photos-ask:")) vm.photoLife?.dismissFailedQuestion(id) else vm.dismissChatFailure(id) },
            photoReplyFailed = photo?.delivery?.phase == "accepted" && vm.photoLife?.asked?.failed != null,
            resolveDriveFile = vm::resolveDriveFileRefusal,
            reading = reading, newEntry = newEntry,
            seekUnread = if (session?.readsStore == true) { after, gap ->
                if (vm.state.value.account?.contextScope == owner && vm.state.value.chat === session) vm.openUnreadChat(after, gap)
            } else null, opening = {
            val activeFamily = state.activeFamily
            val opening = groupOpening(activeFamily?.ownerId, state.family, state.familyLoaded)
            if (activeFamily == null) {
                val connect = openingConnection(state.connectors.takeIf { it.isNotEmpty() }, state.profile.calendarEnabled)
                val shopProducts = rememberGadgetShopProducts()
                val listOffersGadgets = listAlongside && !state.familyOnly && GroupListRules.showsGadgetShop(state.shareSpaces, state.shareSpacesKnown, hasProducts = true)
                GadgetShopRefresh(Unit, 600)
                Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text(stringResource(R.string.smart_group_personal_title), style = MaterialTheme.typography.titleLarge, color = Ink,
                        modifier = Modifier.semantics { heading() })
                    Text(stringResource(R.string.smart_group_personal_body), style = MaterialTheme.typography.bodyMedium, color = Muted)
                    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        OpeningRow(stringResource(R.string.chat_parity_capture_day), RewindArt, Modifier.testTag("scenario.setup.rewind"), onClick = startRewind)
                        if (connect != null) OpeningRow(connect.title, connect, Modifier.testTag("scenario.setup.connect")) { go("connections") }
                        if (state.familyVisible && state.canCreateFamily) {
                            OpeningRow(stringResource(R.string.circle_create), ImpoIcons.Users, Modifier.testTag("chat.createGroup")) { go("family-create") }
                        }
                        OpeningRow(stringResource(R.string.chat_parity_join_code), ImpoIcons.UserPlus, Modifier.testTag("chat.joinGroup")) { vm.startFamilyJoin() }
                    }
                    if (!listOffersGadgets) GadgetShopOffer(shopProducts, Modifier.padding(top = 8.dp))
                }
            } else if (opening == GroupOpening.Gone) {
                val error = state.errors["family"]
                if (error != null) ErrorNotice(error, vm::refreshFamily)
                else Text(FamilyText.unavailablePage, style = MaterialTheme.typography.bodyMedium, color = Muted, modifier = Modifier.testTag("chat.groupGone"))
            } else if (waiting) {
                welcome()
            } else {
                Text(stringResource(R.string.chat_send_the_first_message), style = MaterialTheme.typography.titleLarge, color = Ink)
            }
        }, header = if (waiting && (conversation.messages.any { !it.isEmptyReply } || conversation.outgoing.isNotEmpty())) ({
            if (conversation.gaps.isEmpty()) welcome() else SoloGroupInviteAction(vm, state, "chat.invite") { inviting = true }
        }) else null, feedbackActions = { id ->
            ResponseMessageActions(loadFeedback = {
                if (vm.state.value.account?.contextScope != owner) throw ai.impo.client.AccountChangedException()
                vm.messageFeedback(id)?.rating
            }, submitFeedback = { rating, requestID ->
                if (vm.state.value.account?.contextScope != owner) throw ai.impo.client.AccountChangedException()
                vm.submitMessageFeedback(id, rating, requestID).rating
            }, replyMap = { places, dark ->
                if (vm.state.value.account?.contextScope != owner) throw ai.impo.client.AccountChangedException()
                vm.replyMap(id, places, dark)
            }, speech = speechLink(id), share = {
                if (vm.state.value.account?.contextScope != owner) throw ai.impo.client.AccountChangedException()
                vm.shareReply(id)
            }, branch = if (waiting) null else ({ requestID ->
                if (vm.state.value.account?.contextScope != owner) throw ai.impo.client.AccountChangedException()
                val taskId = vm.branchMessage(id, requestID)
                if (vm.state.value.account?.contextScope == owner) go("task/$taskId")
            }))
        }, loadOlder = { if (vm.state.value.account?.contextScope == owner && vm.state.value.chat === session) vm.loadOlderChat() },
        loadGap = { before -> if (vm.state.value.account?.contextScope == owner && vm.state.value.chat === session) vm.loadChatGap(before) }, below = { messageId ->
            // A device request sits under the reply whose read timed out.
            state.deviceRecoveries.recoveries.filter { it.messageId == messageId }.forEach { recovery ->
                val accessMissing = when (recovery.toolName) {
                    ai.impo.nativebridge.DeviceDataAdapter.CALENDAR_TOOL -> !state.profile.calendarEnabled || !vm.deviceAdapter.calendarGranted
                    ai.impo.nativebridge.DeviceDataAdapter.CONTACTS_TOOL -> !state.profile.contactsEnabled || !vm.deviceAdapter.contactsGranted
                    else -> false
                }
                DeviceRecoveryLine(recovery, state.deviceRecoveries, registeredDeviceId, interactive, vm::continueDeviceRecovery, vm::cancelDeviceRecovery,
                    if (accessMissing) ({ reviewingAccess = true }) else null, canContinue = !conversation.sending)
            }
            if (usageNote != null && usageNote.first == messageId) UsageNoteRow(vm, usageNote.second, groupUsage.noteBoosts) {
                if (vm.state.value.account?.contextScope == owner && vm.openGroupUsage.state.value.noteIn(owner, java.time.Instant.now()) == usageNote.second)
                    go(if (usageNote.second.spent.action == "upgrade") "plan" else GroupRoutes.BOOST)
            }
        }) {
            if (vm.state.value.account?.contextScope == owner && vm.state.value.chat === session) { ReplySpeech.cancelRetries(); vm.send(it, toAgent = true) } }
        }
        }
        val shownLiveNotice = liveNotice ?: if (state.errors["liveChoice"] != null) appString(R.string.chat_couldnt_load_your_gadgets_try) else null
        shownLiveNotice?.let { text -> ComposerNoticeCard(text, Modifier.testTag("chat.liveNotice"), stringResource(R.string.common_ok) to { liveNotice = null; vm.dismissError("liveChoice") }, "chat.liveNotice.action") }
        aboveComposer()
        if (choosing) ForwardSelectionBar(vm, state, vm.forwarding) else MessageComposer(vm, ComposerConversation(conversation), { text, files, target, file, captured, captureFailed, once, mentions ->
            ReplySpeech.cancelRetries()
            val now = System.currentTimeMillis()
            val current = askState.inGroup(askGroup, askIdle)
            vm.send(text, attachmentIds = files.ids, gadgetTarget = target, toAgent = groupId != null && current.addressesAgent(once, now),
                groupFiles = files.files, captured = captured, captureFailed = captureFailed, driveFile = file, pendingUploads = files.uploads, mentions = mentions)
            askState = current.sent(now)
        }, { vm.cancelChat() }, "chat", state.canSendMainChat,
            sessionKey, ComposerVoice.conversation(null), { vm.state.value.account?.contextScope == owner && vm.state.value.chat === session }, interactive, pendingReply, { pendingReply = null },
            pendingMention = pendingMention, consumeMention = { pendingMention = null }, typeRequest = typeRequest,
            onCall = if (session != null && !waiting && callAvailable(state.account?.context?.ownerId)) ({ go("call") }) else null,
            onLive = if (session != null && !waiting) ({
                liveNotice = null
                vm.chooseLive { choice ->
                    if (vm.state.value.account?.contextScope != owner) return@chooseLive
                    when (choice) {
                        is LiveChoice.Start -> go("chat-live/${choice.gadget.pairingId}")
                        is LiveChoice.Pick -> livePicker = choice.gadgets
                        else -> liveNotice = choice.notice
                    }
                }
            }) else null,
            onSticker = if (state.groupChat && session != null) ({ sticker -> vm.state.value.account?.contextScope == owner && vm.sendSticker(sticker) }) else null,
            groupVoice = if (state.groupChat && session != null) ({ vm.groupVoice(session) }) else null,
            closeRequest = closeInputs, setDriveAsk = { setAsk(it) }, ask = ComposerAsk(askOn, { setAsk(it) }, if (showsIntro) ({ keepIntro(introVisit.acknowledge()) }) else null, composerMode))
        if (changingScene && scene != null && groupId != null && LocalTabVisible.current)
            CircleSceneSheet(vm, state, groupId, scene, circleTemplates) { changingScene = false }
        if (inviting && LocalTabVisible.current) state.inviteGroup?.let { FamilyInviteSheet(vm, state, it) { inviting = false } }
        livePicker?.takeIf { LocalTabVisible.current }?.let { gadgets -> LivePickerSheet(gadgets, { livePicker = null; go("chat-live/${it.pairingId}") }, { livePicker = null }) }
        if (reviewingAccess && LocalTabVisible.current) ReviewConnectionSheet(vm, state) { reviewingAccess = false }
        if (chatShown) ForwardSheet(vm, state, vm.forwarding)
    }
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
    val waiting = !state.groupAllowsSend(task = true)
    // Whether this is a gadget's conversation, and the gadget's online state, follow `gadgets` notices.
    ShowsResource(vm, owner, "gadgets")
    var pendingReply by remember(owner, session, waiting) { mutableStateOf<MessageReply?>(null) }
    fun canWrite() = vm.state.value.let { it.account?.contextScope == owner && session != null && it.taskSession === session && it.groupAllowsSend(task = true) }
    val reply: ((MessageReply) -> Unit)? = if (waiting) null else { request -> if (canWrite()) pendingReply = request }
    val retry: (() -> Unit)? = if (waiting) null else ({ if (canWrite()) vm.retryChat(true) })
    val retryOne: ((String) -> Unit)? = if (waiting) null else { id -> if (canWrite()) vm.retryChat(true, id) }
    val ownerId = state.activeFamily?.ownerId ?: state.readState.spaces.firstOrNull()?.ownerId
    val reading = rememberSessionReading(vm, state, conversation.conversationId ?: state.sessions.taskSession(taskId, ownerId), sessionKey, showUnread = false)
    Column(Modifier.fillMaxSize()) {
        // Match the iOS conversation top bar: a glass back circle and the centred title.
        if (!embedded) Box(Modifier.fillMaxWidth().heightIn(min = 60.dp).padding(horizontal = 18.dp), contentAlignment = Alignment.Center) {
            val callTarget = ai.impo.client.ConversationCallTarget.page(taskId = taskId, name = gadget?.name ?: conversation.title.orEmpty().ifBlank { stringResource(R.string.chat_task) }, family = !callAvailable(state.account?.context?.ownerId))
            val speech = headerSpeech()
            Text(gadget?.name ?: conversation.title?.takeIf { it.isNotBlank() } ?: stringResource(R.string.chat_task), style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                color = Ink, maxLines = 1, softWrap = false, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                modifier = Modifier.padding(horizontal = if (speech.speaking && callTarget != null) 112.dp else 60.dp).semantics { heading() })
            GlassCircleButton(ImpoIcons.ArrowLeft, stringResource(R.string.common_back), back, Modifier.align(Alignment.CenterStart).testTag("task.back"))
            Row(Modifier.align(Alignment.CenterEnd), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                HeaderStopReading("task.header.stopReading", speech)
                callTarget?.let { ConversationCallButton(it, go) }
            }
        }
        // Study gadget chat: the connection status opens the conversation, under the top bar.
        if (!embedded) gadget?.let { Box(Modifier.fillMaxWidth().padding(horizontal = 22.dp).padding(bottom = 4.dp)) {
            GadgetConnectionStatus(it, Modifier.testTag("gadget.status.chat"), stale = state.errors["gadgets"] != null)
        } }
        val browserCards = remember(owner) { BrowserCardHost(openBrowser, vm::browserPreview, vm.browserChanges, vm::signInUsername, vm::saveSignIn) }
        ConversationBody(conversation, Modifier.weight(1f), state.profile.agentName, download, reading = reading, devices = vm.devices, onReplyEnded = { vm.refreshTasks() }, gadgetName = gadget?.name, browser = browserCards, onReply = reply,
            reload = { vm.reloadChat(true) }, accountOffline = accountOffline(vm, state), notices = { ComposerNotices(conversation, state.errors["task"], retry, { vm.reloadChat(true) }) }, feedbackActions = { id ->
            ResponseMessageActions(loadFeedback = {
                if (vm.state.value.account?.contextScope != owner) throw ai.impo.client.AccountChangedException()
                vm.messageFeedback(id)?.rating
            }, submitFeedback = { rating, requestID ->
                if (vm.state.value.account?.contextScope != owner) throw ai.impo.client.AccountChangedException()
                vm.submitMessageFeedback(id, rating, requestID).rating
            }, replyMap = { places, dark ->
                if (vm.state.value.account?.contextScope != owner) throw ai.impo.client.AccountChangedException()
                vm.replyMap(id, places, dark)
            }, speech = {
                if (vm.state.value.account?.contextScope != owner) throw ai.impo.client.AccountChangedException()
                vm.messageSpeechUrl(id)
            }, share = {
                if (vm.state.value.account?.contextScope != owner) throw ai.impo.client.AccountChangedException()
                vm.shareReply(id)
            })
        }, loadOlder = { if (vm.state.value.account?.contextScope == owner && vm.state.value.taskSession === session) vm.loadOlderChat(true) },
            header = conversation.branch?.let { branch -> { BranchHeader(branch, openMainChat) } },
            emptyTask = gadget == null && !waiting && conversation.branch == null,
            canSend = !waiting, retryOutgoing = retryOne, dismissOutgoing = { vm.dismissChatFailure(it, task = true) }) {
            if (canWrite()) vm.send(it, true) }
        if (waiting) GroupWaitingPanel(vm, state, "task.waiting")
        else MessageComposer(vm, ComposerConversation(conversation), { text, files, _, _, captured, captureFailed, _, _ ->
            vm.send(text, true, files.ids, groupFiles = files.files, captured = captured, captureFailed = captureFailed, pendingUploads = files.uploads)
        }, { vm.cancelChat(true) }, "task", session != null,
            sessionKey, ComposerVoice.conversation(taskId), ::canWrite, pendingReply = pendingReply, consumeReply = { pendingReply = null }, draftTaskId = session?.taskId,
            // A member of a shared gadget writes text and talks; files stay the owner's (contracts/gadget-sharing.md).
            allowAttachments = composerAllowsAttachments(conversation.access, gadget), attachments = rememberTaskComposerAttachments(vm, owner, taskId),
            ask = TaskComposerLook)
    }
}
/**
 * The one reply whose reply links can be tapped (`contracts/reply-parts.md`): the latest message,
 * when it is a completed assistant reply and nothing is being sent or run. [tapped] replies stay inactive.
 */
internal fun activeReplyLinksMessageId(conversation: ConversationState, tapped: Set<String>): String? {
    val last = conversation.messages.lastOrNull() ?: return null
    if (!offersReplyLinks(last) || last.id in tapped) return null
    if (conversation.busy || conversation.sending || conversation.outgoing.any { it.delivery.sending } || conversation.pendingVoice != null) return null
    return last.id
}
internal fun offersReplyLinks(message: ai.impo.client.ConversationMessage): Boolean =
    message.role == "assistant" && message.status == "completed" && message.taskResult == null

internal fun groupReplyLinkText(reply: String, label: String): String =
    plainResponseText(reply).takeIf { it.isNotBlank() }?.let { ai.impo.client.messageReplyDraft(it, label) } ?: label

internal class GroupReplyLinks(val used: Set<String>, val send: (ai.impo.client.ConversationMessage, String) -> Unit)
internal class SessionReading(val unreadFrom: Int?, val opened: (List<ai.impo.client.ConversationMessage>, Boolean) -> Unit)

@Composable internal fun rememberSessionVisit(reads: SessionReads, loaded: Boolean, round: Int, sessionId: String?, identity: Any?): SessionVisit? {
    var held by remember(LocalTabVisit.current, identity, sessionId) { mutableStateOf<SessionVisit?>(null) }
    if (sessionId != null && loaded && LocalTabVisible.current) {
        val next = held.following(reads, sessionId, round)
        if (next != held) held = next
    }
    return held
}

@Composable internal fun rememberSessionReading(vm: AppViewModel, state: AppState, sessionId: String?, identity: Any?, showUnread: Boolean = true): SessionReading? {
    val scope = state.account?.contextScope
    val visit = rememberSessionVisit(state.sessions, state.readStateLoaded || state.sessions.hasCounts, state.readStateRound, sessionId, identity)
    val lifecycle by LocalLifecycleOwner.current.lifecycle.currentStateFlow.collectAsState()
    val onScreen = sessionId != null && LocalTabVisible.current && !LocalPageCovered.current && lifecycle.isAtLeast(Lifecycle.State.STARTED)
    DisposableEffect(vm, scope, sessionId, onScreen) {
        if (onScreen && sessionId != null && vm.state.value.account?.contextScope == scope) vm.viewing(sessionId, true)
        onDispose { if (onScreen && sessionId != null && vm.state.value.account?.contextScope == scope) vm.viewing(sessionId, false) }
    }
    val newest = state.sessions.entry(sessionId)?.newestUnreadSeq
    return remember(vm, scope, visit, sessionId, newest, showUnread) {
        if (scope == null || sessionId == null || (showUnread && visit == null)) null
        else SessionReading(visit?.unreadFrom.takeIf { showUnread }) { messages, loaded -> vm.sessionOpened(scope, sessionId, messages, loaded) }
    }
}

internal data class MessageReply(val quote: String, val toAgent: Boolean = false)

@Composable internal fun ConversationBody(conversation: ConversationState, modifier: Modifier, assistant: String,
    download: suspend (DeliveredFile) -> File, browser: BrowserCardHost? = null, onReply: ((MessageReply) -> Unit)? = {}, feedbackActions: ((String) -> ResponseMessageActions)? = null,
    openTaskResult: ((String) -> Unit)? = null,
    loadOlder: (() -> Unit)? = null, loadGap: ((Int) -> Unit)? = null, opening: (@Composable () -> Unit)? = null, below: @Composable (String) -> Unit = {},
    reading: SessionReading? = null, onReplyEnded: ((Boolean) -> Unit)? = null, gadgetName: String? = null,
    newEntry: Boolean = false, seekUnread: ((Int, ai.impo.client.SyncGap?) -> Unit)? = null,
    header: (@Composable () -> Unit)? = null, groupChat: Boolean = false, agentMentionName: String? = null,
    canSend: Boolean = true, retryPending: () -> Unit = {}, retryOutgoing: ((String) -> Unit)? = { retryPending() },
    resolveDriveFile: ((String, Boolean) -> Unit)? = null,
    onTapClose: () -> Unit = {}, photo: ai.impo.client.OutgoingMessage? = null, reload: () -> Unit = {}, notices: @Composable () -> Unit = {},
    hidden: Set<String> = emptySet(), deletable: ((ai.impo.client.ConversationMessage) -> Boolean)? = null,
    onDelete: (ai.impo.client.ConversationMessage) -> Unit = {}, chatImages: Boolean = false, statusInHeader: Boolean = false,
    dismissOutgoing: ((String) -> Unit)? = null, photoReplyFailed: Boolean = false, emptyTask: Boolean = false,
    devices: DeviceCoordinator? = null, accountOffline: Boolean = false, forward: ChatForward? = null, groupReplyLinks: GroupReplyLinks? = null, send: (String) -> Unit) {
    val list = rememberLazyListState()
    val viewport = LocalTabViewport.current
    val preserveViewport = viewport?.preserving == true
    var liveTranscript by remember(conversation.conversationId) { mutableStateOf<ai.impo.client.GadgetOrigin.LiveSession?>(null) }
    liveTranscript?.takeIf { LocalTabVisible.current }?.let { GadgetLiveSheet(it, gadgetName) { liveTranscript = null } }
    var callTranscript by remember(conversation.conversationId) { mutableStateOf<ai.impo.client.CallRecord?>(null) }
    callTranscript?.takeIf { LocalTabVisible.current }?.let { CallSheet(it, gadgetName ?: assistant) { callTranscript = null } }
    // The usage line belongs to Debug mode; a reply read while it was on keeps its usage after it is turned off.
    val debugMode by (androidx.compose.ui.platform.LocalContext.current.applicationContext as ai.impo.ImpoApplication).debug.enabled.collectAsStateWithLifecycle()
    val atBottom by remember(list) { derivedStateOf { !list.canScrollBackward } }
    val follow = atBottom && !preserveViewport
    var selecting by remember { mutableStateOf(emptySet<String>()) }
    var menuClosed by remember { mutableStateOf(emptyMap<String, Int>()) }
    // The first tap on a reply link disables them all.
    var replyLinksTapped by remember(conversation.conversationId) { mutableStateOf(emptySet<String>()) }
    val replyLinksActive = if (canSend) activeReplyLinksMessageId(conversation, replyLinksTapped) else null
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
    val end = conversation.replyEnded
    val replyFailed = end?.failed == true
    val sendFailed = conversation.sendError != null || conversation.deliveryRecovery != null
        || conversation.outgoing.any { it.delivery.phase == "failed" }
    NoteReviewError(conversation.sendError ?: conversation.deliveryRecovery ?: "chatConnection".takeIf { conversation.connectionLost || sendFailed })
    key(conversation.conversationId) {
        ReviewAfter(end, goodMoment = end?.completed == true, failed = replyFailed,
            busy = liveTranscript != null || callTranscript != null || sendFailed
                || conversation.busy || conversation.sending || conversation.connectionLost)
    }
    var seenEnd by remember(conversation.conversationId) { mutableStateOf(conversation.replyEnded) }
    LaunchedEffect(conversation.replyEnded) {
        val end = conversation.replyEnded
        if (end != null && end != seenEnd && endOnScreen && lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) onReplyEnded?.invoke(end.failed) ?: haptics.finished(end.failed)
        seenEnd = end
    }
    val messages = remember(conversation.messages, hidden) { conversation.messages.filter { !it.isEmptyReply && it.id !in hidden } }
    val rows = remember(conversation.entries, photo, hidden) { ai.impo.client.conversationRows(conversation.entries, photo).filter { it.message.id !in hidden && !it.message.unknownSystemRow } }
    val traces = remember(rows, debugMode) { if (debugMode) ai.impo.client.ConversationTraces(rows) else null }
    val choosing = forward != null && forward.forwarding.selecting(forward.scope)
    val forwardItems = remember(rows, assistant, forward?.self, conversation.access) {
        if (forward == null) emptyMap() else rows.associate { it.message.id to forwardItem(it, assistant, forward.self, conversation.access) }
    }
    if (forward != null) SideEffect {
        forward.forwarding.items = forwardItems.values.toList()
        forward.forwarding.messages = rows.associate { it.message.id to it.message }
    }
    LaunchedEffect(forwardItems, choosing) { if (choosing) forward?.forwarding?.keep(forwardItems.filterValues { it.isSelectable }.keys) }
    var deleting by remember(conversation.conversationId) { mutableStateOf<ai.impo.client.ConversationMessage?>(null) }
    deleting?.takeIf { LocalTabVisible.current }?.let { message ->
        AlertDialog(onDismissRequest = { deleting = null }, title = { Text(stringResource(R.string.forward_delete_one_title)) }, text = { Text(stringResource(R.string.message_delete_confirm)) },
            confirmButton = { TextButton({ deleting = null; onDelete(message) }, Modifier.testTag("message.delete.confirm")) {
                Text(stringResource(R.string.common_delete), color = LocalImpoColors.current.destructive)
            } },
            dismissButton = { TextButton({ deleting = null }) { Text(stringResource(R.string.common_cancel)) } })
    }
    LocalVoiceNotes.current?.let { player ->
        val voiceNotes = remember(rows, conversation.access) { rows.mapNotNull { VoiceNoteItem.of(it, conversation.access) } }
        SideEffect { player.items = voiceNotes }
        VoiceNoteStops(player)
    }
    val rowKeys = remember(rows) { ChatRowKeys(rows) }
    val questions = remember(rows, groupChat) { if (groupChat) ai.impo.client.replyQuestions(rows) else emptyMap() }
    val timeContext = rememberChatTimeContext()
    val timeRows = remember(rows) { chatTimeRows(rows) }
    val timeLabels = remember(timeRows, timeContext) { chatTimeLabels(timeRows, timeContext) }
    val stepActivity = (conversation.steps.lastOrNull { it.status == "in_progress" } ?: conversation.steps.lastOrNull())
        ?.visibleActivitySummary?.takeIf { it.isNotEmpty() }
    val read = devices?.readProgress?.collectAsStateWithLifecycle()?.value
    fun activityFor(run: String?): String = stepActivity ?: when {
        run != null && read != null && read.invocationId in conversation.deviceInvocations[run].orEmpty() -> appString(read.label)
        run != null && run in conversation.waitingOnDevice -> appString(R.string.chat_parity_waiting_device)
        else -> appString(R.string.chat_thinking)
    }
    val initialLoading = conversation.loading && conversation.conversationId == null
    val gapsByRow = remember(conversation.gaps, rows) { if (conversation.gaps.isEmpty()) emptyMap() else ai.impo.client.gapRows(conversation.gaps, rows.map { it.message.sequence }) }
    val olderAvailable = conversation.hasOlder && loadOlder != null
    val olderRow = olderAvailable && gapsByRow[0] == null
    val headerRow = header != null && !conversation.hasOlder && !initialLoading
    val empty = rows.isEmpty()
    val offline = accountOffline || conversation.connectionLost
    val connectionPill = ChatHistoryStatus.showsPill(ChatHistoryStatus.hasMessages(conversation), statusInHeader, offline)
    val openingRow = opening != null && empty && (conversation.historyChecked && !conversation.connectionLost || conversation.keptEmpty) &&
        !conversation.hasOlder && !conversation.historyHydrating
    val listKeys = remember(rowKeys.keys, olderRow, openingRow, headerRow, gapsByRow) { chatListKeys(rowKeys.keys, olderRow, openingRow, headerRow, gapsByRow) }
    ChatJumpLog(list, rowKeys.keys, follow, conversation.timelineEvent, debugMode, conversation.conversationId)
    val chatViewport = remember(conversation.conversationId) { ChatViewport() }
    val visible = LocalTabVisible.current
    val visit = LocalTabVisit.current
    val returning = visit > 0 && !newEntry
    var unreadOpened by remember(conversation.conversationId, visit) { mutableStateOf(returning) }
    val ownFileChange = if (groupChat) messages.lastOrNull { it.driveFile?.change != null && it.author?.self != false }?.id else null
    var shownFileChange by remember(conversation.conversationId) { mutableStateOf(ownFileChange) }
    val ownSend = rows.lastOrNull()?.takeIf { it.outgoing != null }?.key
    var shownOwnSend by remember(conversation.conversationId) { mutableStateOf(ownSend) }
    SideEffect {
        val newFileChange = visible && ownFileChange != null && ownFileChange != shownFileChange
        val newOwnSend = visible && ownSend != null && ownSend != shownOwnSend
        if (newOwnSend && selecting.isEmpty()) {
            unreadOpened = true
            viewport?.reveal()
            list.requestScrollToItem(0)
        } else if (newFileChange && list.firstVisibleItemIndex == 0 && selecting.isEmpty()) {
            viewport?.reveal()
            list.requestScrollToItem(0)
        } else if ((preserveViewport || selecting.isNotEmpty()) && list.firstVisibleItemIndex == 0) {
            val visible = list.layoutInfo.visibleItemsInfo.map { it.key to it.offset }
            chatViewport.preserveOnChange(listKeys, visible)?.let { list.requestScrollToItem(it.index, it.scrollOffset) }
        }
        if (visible) shownFileChange = ownFileChange
        if (visible) shownOwnSend = ownSend
        chatViewport.keys = listKeys
    }
    val cardsEnabled = canSend && conversation.canSendMore
    // Row callbacks: one instance each for the life of the list, so they never make a row run again.
    val onSelecting = remember { { key: String, active: Boolean -> selecting = if (active) selecting + key else selecting - key } }
    val onMenuClosed = remember { { id: String -> menuClosed = menuClosed + (id to (menuClosed[id] ?: 0) + 1) } }
    val openLive = remember(conversation.conversationId) { { origin: ai.impo.client.GadgetOrigin.LiveSession -> liveTranscript = origin } }
    val openCall = remember(conversation.conversationId) { { call: ai.impo.client.CallRecord -> callTranscript = call } }
    val revealNewest: () -> Unit = { unreadOpened = true; viewport?.reveal(); list.requestScrollToItem(0) }
    val sendAndReveal: (String) -> Unit = { revealNewest(); send(it) }
    val latestSend by rememberUpdatedState(sendAndReveal)
    val latestReveal by rememberUpdatedState(revealNewest)
    val latestGroupLinks by rememberUpdatedState(groupReplyLinks)
    val onSignIn = remember(conversation.conversationId) { { id: String, label: String -> replyLinksTapped = replyLinksTapped + id; latestSend(label) } }
    val onReplyLink: (ai.impo.client.ConversationMessage, String) -> Unit = remember(conversation.conversationId) { { reply, label ->
        val group = latestGroupLinks
        if (group == null) onSignIn(reply.id, label)
        else if (reply.id !in group.used) { latestReveal(); group.send(reply, label) }
    } }
    val currentRowKeys by rememberUpdatedState(rowKeys)
    val visibleIds by remember { derivedStateOf { list.layoutInfo.visibleItemsInfo.mapNotNull { it.key as? String }.map(currentRowKeys::messageId).toSet() } }
    VisibleLaunchedEffect(messages.map { it.id to it.sequence }, follow, visibleIds, groupChat) {
        unreadCount = unread.update(messages.map { it.id to it.sequence }, follow, visibleIds,
            messages.filter { (it.role == "assistant" && it.taskResult?.countsAsUnread != false) ||
                (groupChat && it.role == "user" && it.author?.kind == "member" && it.author?.self == false) }.map { it.id }.toSet())
    }
    val unreadFrom = reading?.unreadFrom
    val topFade = 28.dp
    val openingInset = with(androidx.compose.ui.platform.LocalDensity.current) { topFade.roundToPx() }
    var visitSeparator by remember(conversation.conversationId, visit, unreadFrom) { mutableStateOf<String?>(null) }
    var olderLoads by remember(conversation.conversationId, visit) { mutableIntStateOf(0) }
    val target = if (unreadFrom == null) UnreadOpening.Bottom else unreadOpening(messages, unreadFrom, conversation.hasOlder, olderLoads,
        canLoadOlder = loadOlder != null, historyChecked = conversation.historyChecked,
        gaps = conversation.gaps.takeIf { seekUnread != null }, checkedAfter = conversation.checkedUnreadAfter)
    val separatorKey = visitSeparator ?: (target as? UnreadOpening.Separator)?.let { rowKeys.key(it.messageId) }
    SideEffect { if (visitSeparator == null) visitSeparator = separatorKey }
    VisibleLaunchedEffect(visit, reading != null, unreadFrom, target, conversation.loadingOlder, conversation.failedGaps, dragging, selecting.isNotEmpty()) {
        if (dragging || selecting.isNotEmpty()) unreadOpened = true
        if (unreadOpened || reading == null || conversation.loadingOlder) return@VisibleLaunchedEffect
        when (target) {
            UnreadOpening.Wait -> return@VisibleLaunchedEffect
            UnreadOpening.LoadOlder -> { olderLoads++; loadOlder?.invoke(); return@VisibleLaunchedEffect }
            is UnreadOpening.Seek -> {
                val gap = target.gap
                if (gap != null && gap.beforeSequence in conversation.failedGaps) {
                    val index = listKeys.indexOf(chatGapKey(gap))
                    if (index >= 0) list.scrollToItem(index)
                } else seekUnread?.invoke(target.after, gap)
                return@VisibleLaunchedEffect
            }
            is UnreadOpening.Separator -> {
                val rowKey = rowKeys.key(target.messageId)
                val index = listKeys.indexOf(rowKey)
                if (index >= 0) {
                    viewport?.reveal()
                    list.scrollToItem(index)
                    val info = list.layoutInfo
                    info.visibleItemsInfo.firstOrNull { it.key == rowKey }?.let { item ->
                        list.scrollToItem(index, item.size - info.viewportEndOffset + maxOf(info.afterContentPadding, openingInset))
                    }
                }
            }
            UnreadOpening.Bottom -> if (newEntry && visit > 0) {
                viewport?.reveal()
                list.requestScrollToItem(0)
            }
        }
        unreadOpened = true
    }
    val resumed by LocalLifecycleOwner.current.lifecycle.currentStateFlow.collectAsState()
    val reads = reading != null && LocalTabVisible.current && !LocalPageCovered.current && resumed.isAtLeast(Lifecycle.State.RESUMED)
    LaunchedEffect(reading, reads, conversation.messages, conversation.historyChecked) {
        if (reads) reading?.opened?.invoke(conversation.messages, conversation.historyChecked)
    }
    VisibleLaunchedEffect(dragging) { if (dragging) viewport?.reveal() }
    val autoLoadOlder by rememberUpdatedState(if (olderAvailable && !conversation.loadingOlder && !conversation.olderFailed && conversation.failedGaps.isEmpty()) loadOlder else null)
    VisibleLaunchedEffect(list, viewport) {
        snapshotFlow {
            val layout = list.layoutInfo
            viewport?.preserving != true && list.canScrollBackward &&
                nearConversationStart(layout.totalItemsCount, layout.visibleItemsInfo.lastOrNull()?.index)
        }.collect { near -> if (near) autoLoadOlder?.invoke() }
    }
    var gallery by remember(conversation.conversationId) { mutableStateOf<String?>(null) }
    var marked by remember(conversation.conversationId) { mutableStateOf<String?>(null) }
    var showing by remember(conversation.conversationId) { mutableStateOf<String?>(null) }
    val openImage = if (chatImages) remember(conversation.conversationId) { { messageId: String, fileId: String -> gallery = ai.impo.client.chatImageId(messageId, fileId) } } else null
    gallery?.takeIf { LocalTabVisible.current }?.let { start ->
        val withOlder = conversation.hasOlder && loadOlder != null
        val gaps = if (loadGap != null) conversation.gaps else emptyList()
        val items = remember(rows, withOlder, gaps) {
            ai.impo.client.ChatImageList.items(rows.filter { !it.placeholder }.map { row ->
                row.message to if (row.message.role == "user") ai.impo.client.conversationFiles(row.message, row.outgoing) else row.message.files
            }, withOlder, ::isDeliveredMedia, gaps = gaps)
        }
        ChatImageGallery(items, start, assistant, Triple(conversation.messages.size, conversation.messages.firstOrNull()?.sequence, conversation.hasOlder),
            conversation.loadingOlder || conversation.loadingGap != null, loadOlder, download, showInChat = { showing = it }, close = { gallery = null }, loadGap = loadGap)
    }
    LaunchedEffect(showing) {
        val id = showing ?: return@LaunchedEffect
        unreadOpened = true
        val index = listKeys.indexOf(rowKeys.key(id))
        if (index >= 0) { viewport?.reveal(); list.scrollToItem(index) }
        marked = id
        showing = null
    }
    LaunchedEffect(marked) { if (marked != null) { kotlinx.coroutines.delay(2000); marked = null } }
    var seenMentions by remember(conversation.conversationId, visit) { mutableStateOf(emptySet<String>()) }
    val mentionIds = remember(messages, groupChat) { if (groupChat) messages.filter { it.mentionsReader }.map { it.id }.toSet() else emptySet() }
    LaunchedEffect(visibleIds, mentionIds, visible) {
        if (visible) (mentionIds intersect visibleIds).takeIf { !seenMentions.containsAll(it) }?.let { seenMentions = seenMentions + it }
    }
    val mentionTarget = if (mentionIds.isEmpty()) null else MainChatMentions.unreadMention(messages, reading?.unreadFrom, seenMentions,
        { it.id }, { it.sequence }, { it.mentionsReader })
    val markColor = LocalImpoColors.current.sage
    ImageViewerHost(conversation.conversationId) { Column(modifier) {
        val loading = empty && !offline && (initialLoading || conversation.historyHydrating ||
            opening != null && !conversation.historyChecked && !conversation.keptEmpty)
        Box(Modifier.weight(1f).fillMaxWidth().endsMessageSelectionOnTap().closesComposerOnTap(onTapClose)) {
        LazyColumn(Modifier.fillMaxSize().frostedScrollEdges(top = topFade).testTag("conversation.messages"), state = list, reverseLayout = true,
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp, Alignment.Bottom)) {
            item(key = ChatBottomKey) { Spacer(Modifier.height(0.dp)) }
            val messageItem: @Composable androidx.compose.foundation.lazy.LazyItemScope.(ai.impo.client.ConversationRow) -> Unit = { row ->
                val message = row.message
                val outgoing = row.outgoing
                val canDelete = deletable != null && !row.placeholder && (outgoing == null || message.id != outgoing.delivery.clientId) && deletable(message)
                val deleteRow = if (canDelete) remember(message.id, message.sequence) { { deleting = message } } else null
                val visible = remember(list, row.key) { derivedStateOf { list.layoutInfo.visibleItemsInfo.any { it.key == row.key } } }
                val item = forwardItems[message.id]
                val forwardMenu = if (forward != null && item != null && item.isSelectable && !choosing) remember(item, forward) {
                    MessageForwardMenu({ forward.forwarding.forward(listOf(item), forward.source, forward.login) }, { forward.forwarding.select(item, forward.scope) })
                } else null
                val forwardMark = when {
                    !choosing || message.role == "system" -> null
                    item?.isSelectable == true -> if (forward != null && message.id in forward.forwarding.selection) ForwardRowMark.Selected else ForwardRowMark.Open
                    else -> ForwardRowMark.Unavailable
                }
                val forwardLabel = if (forwardMark != null && item != null) stringResource(R.string.group_list_sender_message, item.author,
                    ai.impo.client.ForwardRules.oneLine(item.text).ifEmpty { item.fileNames.joinToString(", ") }) else ""
                CompositionLocalProvider(LocalStickerVisible provides visible, LocalMessageForward provides forwardMenu) { ForwardSelectable(forwardMark, forwardLabel, { item?.let { forward?.forwarding?.toggle(it) } }) {
                    Box(Modifier.fillMaxWidth().then(if (marked == message.id) Modifier.background(markColor, RoundedCornerShape(12.dp)).testTag("conversation.marked") else Modifier)) {
                        ConversationMessageRow(message, rowKey = row.key, newMessages = row.key == separatorKey, timeLabel = timeLabels[row.key],
                            groupAgent = if (groupChat) assistant else null, agentMentionName = agentMentionName,
                            question = questions[message.id],
                            gadgetName = gadgetName, access = conversation.access, debugMode = debugMode, signInActive = message.id == replyLinksActive,
                            linksActive = if (groupReplyLinks == null) message.id == replyLinksActive else offersReplyLinks(message) && message.id !in groupReplyLinks.used,
                            cardsEnabled = cardsEnabled && message.taskResult == null, openTaskResult = openTaskResult,
                            menuClosed = menuClosed[message.id] ?: 0, download = download, browser = browser, feedbackActions = feedbackActions, onReply = onReply,
                            onLive = openLive, onCall = openCall, onSelecting = onSelecting, onMenuClosed = onMenuClosed,
                            onReplyLink = onReplyLink, onSignIn = onSignIn, send = sendAndReveal, below = below, outgoing = outgoing,
                            retryOutgoing = retryOutgoing?.let { retry -> { if (outgoing != null) retry(outgoing.delivery.clientId) } },
                            dismissOutgoing = outgoing?.delivery?.clientId?.let { id ->
                                dismissOutgoing?.let { dismiss -> { dismiss(id) } }
                            },
                            resolveDriveFile = resolveDriveFile,
                            deliveryError = outgoing?.delivery?.clientId?.let(conversation.failureReasons::get),
                            photoReplyFailed = photoReplyFailed && outgoing?.delivery?.clientId == photo?.delivery?.clientId,
                            activity = row.takeIf { it.open }?.let { activityFor(it.submissionId) }, placeholder = row.placeholder, onDelete = deleteRow, openImage = openImage,
                            trace = traces?.let { if (message.role == "assistant") it.reply(message) else it.own[row.key] })
                    }
                } }
            }
            gapsByRow[rows.size]?.asReversed()?.forEach { gap -> item(key = chatGapKey(gap)) { ChatGapRow(gap, conversation, loadGap) } }
            var upper = rows.size
            for (cut in (gapsByRow.keys.filter { it < rows.size } + 0).distinct().sortedDescending()) {
                items(rows.subList(cut, upper).asReversed(), key = { it.key }, itemContent = messageItem)
                if (cut < rows.size) gapsByRow[cut]?.asReversed()?.forEach { gap -> item(key = chatGapKey(gap)) { ChatGapRow(gap, conversation, loadGap) } }
                upper = cut
            }
            if (olderRow && loadOlder != null) item(key = "older") {
                Box(Modifier.fillMaxWidth().padding(vertical = 6.dp), contentAlignment = Alignment.Center) {
                    if (conversation.loadingOlder) ChatLoadingLine(stringResource(R.string.chat_loading_earlier_messages), 20.dp, MaterialTheme.typography.bodySmall.copy(fontSize = 13.sp))
                    else TextButton(onClick = loadOlder, modifier = Modifier.testTag("conversation.older")) {
                        Text(stringResource(if (conversation.olderFailed) R.string.chat_parity_retry_earlier else R.string.chat_load_earlier_messages), color = Muted, fontSize = 13.sp)
                    }
                }
            }
            if (openingRow && opening != null) item(key = "opening") { opening() }
            if (headerRow && header != null) item(key = "header") { header() }
        }
        mentionTarget?.takeUnless { choosing }?.let { target ->
            MentionJumpButton(Modifier.align(Alignment.TopEnd).padding(top = 8.dp, end = 8.dp)) {
                seenMentions = seenMentions + target.id
                showing = target.id
            }
        }
        if (loading) Surface(Modifier.align(Alignment.TopCenter).padding(top = 12.dp).testTag("conversation.loading"),
            shape = CircleShape, color = RaisedPaper, border = BorderStroke(1.dp, Border)) {
            Box(Modifier.padding(horizontal = 14.dp, vertical = 8.dp)) {
                ChatLoadingLine(stringResource(R.string.chat_loading_messages), 20.dp, MaterialTheme.typography.bodySmall)
            }
        }
        if (emptyTask && empty && !loading && conversation.historyChecked && !offline && !conversation.hasOlder) {
            Text(stringResource(R.string.parity_empty_task), Modifier.align(Alignment.Center).padding(horizontal = 20.dp).testTag("task.empty"),
                style = MaterialTheme.typography.bodyMedium, color = Muted, textAlign = androidx.compose.ui.text.style.TextAlign.Center)
        }
        // The same floating capsule as iOS: a round arrow, widened with the count when new messages arrived.
        val unreadDescription = if (unreadCount == 0) stringResource(R.string.chat_scroll_to_bottom)
            else pluralStringResource(R.plurals.chat_scroll_to_unread, unreadCount, unreadCount)
        Column(Modifier.align(Alignment.BottomCenter).fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
        if (!atBottom && messages.isNotEmpty()) Surface(onClick = { viewport?.reveal(); list.requestScrollToItem(0) },
            modifier = Modifier.padding(bottom = 10.dp).defaultMinSize(44.dp, 44.dp)
                .semantics { contentDescription = unreadDescription }
                .testTag("conversation.latest"),
            shape = RoundedCornerShape(50), color = RaisedPaper, contentColor = Ink, border = BorderStroke(0.8.dp, Border), shadowElevation = 4.dp) {
            Row(Modifier.defaultMinSize(44.dp, 44.dp).padding(horizontal = if (unreadCount == 0) 0.dp else 12.dp),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally)) {
                Icon(ImpoIcons.ArrowDown, null, Modifier.size(15.dp))
                if (unreadCount > 0) Text(pluralStringResource(R.plurals.chat_unread_messages, unreadCount, unreadCount), fontWeight = FontWeight.Medium)
            }
        }
        if (connectionPill) ConnectionPill(!accountOffline && conversation.loading, reload)
        notices()
        }
        }
    } }
}
@Composable private fun ChatGapRow(gap: ai.impo.client.SyncGap, conversation: ConversationState, loadGap: ((Int) -> Unit)?) {
    Box(Modifier.fillMaxWidth().heightIn(min = 44.dp), contentAlignment = Alignment.Center) {
        if (conversation.loadingGap == gap.beforeSequence) ChatLoadingLine(stringResource(R.string.chat_loading_earlier_messages), 20.dp, MaterialTheme.typography.bodySmall.copy(fontSize = 13.sp))
        else TextButton(onClick = { loadGap?.invoke(gap.beforeSequence) }, enabled = loadGap != null && !conversation.loadingOlder,
            modifier = Modifier.testTag("conversation.gap.${gap.beforeSequence}")) {
            Text(stringResource(if (gap.beforeSequence in conversation.failedGaps) R.string.chat_parity_retry_earlier else R.string.chat_load_earlier_messages), color = Muted, fontSize = 13.sp)
        }
    }
}
/**
 * One message row. Its inputs are values that change only when this row's content changes, and callbacks that
 * the conversation creates once, so a streaming delta renders the streaming row and skips the others.
 */
@Composable private fun ConversationMessageRow(message: ai.impo.client.ConversationMessage, rowKey: String, newMessages: Boolean, timeLabel: String?, gadgetName: String?,
    openTaskResult: ((String) -> Unit)?,
    groupAgent: String?, agentMentionName: String?, question: String?,
    access: ai.impo.client.ConversationAccess?, debugMode: Boolean, linksActive: Boolean, signInActive: Boolean, cardsEnabled: Boolean, menuClosed: Int, download: suspend (DeliveredFile) -> File, browser: BrowserCardHost?,
    feedbackActions: ((String) -> ResponseMessageActions)?, onReply: ((MessageReply) -> Unit)?,
    onLive: (ai.impo.client.GadgetOrigin.LiveSession) -> Unit, onCall: (ai.impo.client.CallRecord) -> Unit, onSelecting: (String, Boolean) -> Unit,
    onMenuClosed: (String) -> Unit, onReplyLink: (ai.impo.client.ConversationMessage, String) -> Unit, onSignIn: (String, String) -> Unit, send: (String) -> Unit, below: @Composable (String) -> Unit, outgoing: ai.impo.client.OutgoingMessage? = null, retryOutgoing: (() -> Unit)? = null,
    activity: String? = null, placeholder: Boolean = false, onDelete: (() -> Unit)? = null, openImage: ((String, String) -> Unit)? = null,
    dismissOutgoing: (() -> Unit)? = null, deliveryError: String? = null, photoReplyFailed: Boolean = false,
    resolveDriveFile: ((String, Boolean) -> Unit)? = null, trace: ai.impo.client.TraceLine? = null) {
    val rowViewer: ImageViewer? = openImage?.let { open -> remember(message.id, open) { { files, index, _, _ -> files.getOrNull(index)?.let { open(message.id, it.fileId) } } } }
    CompositionLocalProvider(LocalImageViewer provides (rowViewer ?: LocalImageViewer.current)) {
    val origin = message.gadget
    val author = message.author
    val driveFile = message.driveFile ?: outgoing?.driveFile
    val fileChange = driveFile?.takeIf { groupAgent != null && it.change in setOf("created", "edited") }
    val memberAgentName = agentMentionName?.takeIf { origin == null && (author?.kind == "member" || (author == null && outgoing != null)) }
    fun replyTo(text: String, toAgent: Boolean = false): (() -> Unit)? = onReply?.let { reply -> { reply(MessageReply(text, toAgent)) } }
    fun askAgent(text: String): Pair<String, () -> Unit>? = memberAgentName?.let { name -> replyTo(text, true)?.let { name to it } }
    val asksAgent = groupAgent != null && message.isAgentQuestion(outgoing?.addressedTo)
    val contentActions = LocalContentActions.current
    val groupEvent = message.groupEvent
    val accessGames = ai.impo.minigames.LocalMiniGames.current
    val miniGames = accessGames?.takeIf { groupAgent != null && author?.kind == "member" }
    val sharedGames = remember(message, accessGames != null) {
        if (accessGames == null) emptyList() else ai.impo.client.ToymixShare.read(message).mapNotNull { it.page }
    }
    val gameMessage = remember(message, miniGames != null) { if (miniGames != null) ai.impo.client.MiniGameMessage.of(message) else null }
    val gameLink = gameMessage?.link
    val gameIds = remember(gameLink, sharedGames) {
        gameLink?.let { listOf(it.game) } ?: sharedGames.map { it.game }.distinct().take(ai.impo.minigames.ToymixCards.MESSAGE_LIMIT)
    }
    if (accessGames != null && gameIds.isNotEmpty()) ai.impo.minigames.WatchToymixCards(accessGames.cards, gameIds)
    val gameNeedsUpdate = miniGames != null && gameMessage != null &&
        (if (gameLink != null) miniGames.chat.needsUpdate(message.id) else gameMessage == ai.impo.client.MiniGameMessage.NeedsUpdate)
    val report = contentActions?.takeIf { !placeholder && ai.impo.client.reportableMessage(message) }?.let { host -> { host.reportMessage(message.id) } }
    val voicePlayer = LocalVoiceNotes.current
    val voiceItem = remember(voicePlayer != null, rowKey, message, outgoing, access) { if (voicePlayer == null) null else VoiceNoteItem.of(rowKey, message, outgoing, access) }
    val own = message.role == "user" && author?.self != false
    val badge: @Composable () -> Unit = { if (asksAgent) Row(Modifier.fillMaxWidth().padding(end = if (own && LocalOwnFace.current != null) PictureSize + PictureGap else 0.dp, bottom = 6.dp),
        horizontalArrangement = if (message.otherAuthor(access) == null) Arrangement.End else Arrangement.Start) { AskImpoBadge() } }
    Column(Modifier.fillMaxWidth()) {
        if (newMessages) NewMessagesSeparator(Modifier.testTag("conversation.newMessages"))
        if (message.role == "user") Spacer(Modifier.height(6.dp))
        timeLabel?.let { label ->
            ChatTimeLabel(label, Modifier.testTag("chat.timeLabel.${message.id}"))
        }
        Spacer(Modifier.height(8.dp))
        if (placeholder) ReplyActivityLine(activity ?: appString(R.string.chat_thinking))
        else if (groupEvent != null) GroupEventLine(groupEvent, author, groupAgent ?: appString(R.string.impo_agent_name))
        else if (fileChange != null) DriveChangeCard(fileChange, author?.takeUnless { it.self }?.name)
        else if (message.role == "user" && origin is ai.impo.client.GadgetOrigin.Event) GadgetEventRow(origin, message.createdAt, gadgetName, Modifier.testTag("conversation.gadgetEvent.${message.id}"))
        else if (message.role == "user" && origin is ai.impo.client.GadgetOrigin.LiveSession) SessionRow(liveRowLabel(origin), { onLive(origin) }, Modifier.testTag("conversation.gadgetLive.${message.id}"))
        else if (message.role == "user" && message.call != null) message.call?.let { call ->
            SessionRow(callRowLabel(call), { onCall(call) }, Modifier.testTag("conversation.call.${message.id}"), delete = onDelete)
        }
        else if (voicePlayer != null && voiceItem != null) {
            val notes by voicePlayer.state.collectAsStateWithLifecycle()
            val other = message.otherAuthor(access)
            val words = ai.impo.client.VoiceNote.words(message.text)
            val tag = "conversation.voice.${message.id}"
            val files = remember(message, outgoing?.files) { ai.impo.client.conversationFiles(message, outgoing) }
            ConversationMessageMenu(words, plain = true, reply = if (words.isEmpty()) null else replyTo(words), select = null,
                askAgent = if (words.isEmpty()) null else askAgent(words), delete = onDelete, report = report,
                voiceText = (if (rowKey in notes.texts) R.string.voice_note_hide_text else R.string.voice_note_to_text) to { voicePlayer.toggleText(rowKey) }) { openMenu ->
                val shown: @Composable () -> Unit = {
                    DeliveryMark(outgoing?.delivery.takeIf { other == null }, retryOutgoing, dismissOutgoing, deliveryError, photoReplyFailed, resolveDriveFile) {
                        VoiceNoteBubble(voiceItem, notes, tag, openMenu) { voicePlayer.toggle(voiceItem) { voiceNoteAudio(it, voicePlayer.recorded, download) } }
                    }
                    VoiceNoteWords(voiceItem, message.text, notes, tag)
                    driveFile?.takeIf { it.change == null }?.let { DriveChatFile(it) }
                    if (files.isNotEmpty()) DeliveredFiles(files, download, alignEnd = other == null, onLongClick = openMenu)
                }
                if (other != null) OthersMessage(other, Modifier.testTag("conversation.author.${message.id}"), shown, author?.personCardTarget())
                else OwnMessage(own) {
                    shown()
                    below(message.id)
                }
            }
        }
        else if (message.role == "user" && message.shownSticker != null) {
            val other = message.otherAuthor(access)
            val sticker = message.shownSticker.orEmpty()
            ConversationMessageMenu(message.text, plain = true, reply = replyTo(message.text), select = null, askAgent = askAgent(message.text), delete = onDelete,
                report = report, sticker = sticker) { openMenu ->
                val shown: @Composable () -> Unit = {
                    DeliveryMark(outgoing?.delivery.takeIf { other == null }, retryOutgoing, dismissOutgoing, deliveryError) {
                        StickerView(sticker, message.text, StickerLayout.message, Modifier.testTag("conversation.sticker.${message.id}").messageMenuAnchor(), replays = true, onLongClick = openMenu)
                    }
                }
                if (other != null) OthersMessage(other, Modifier.testTag("conversation.author.${message.id}"), shown, author?.personCardTarget())
                else OwnMessage(own) { shown() }
            }
        }
        else if (message.role == "user" && gameLink != null && miniGames != null && miniGames.chat.canOpen(gameLink, message.id)) {
            val other = message.otherAuthor(access)
            ConversationMessageMenu(message.text, plain = true, reply = replyTo(message.text), select = null, askAgent = askAgent(message.text), delete = onDelete,
                report = report) { openMenu ->
                val card: @Composable () -> Unit = {
                    ai.impo.minigames.MiniGameMessageCard(gameLink, message.text,
                        { miniGames.open(gameLink, message.id) }, openMenu,
                        Modifier.testTag("chat.message.miniGame.${gameLink.game}").messageMenuAnchor(), miniGames.cards.card(gameLink.game))
                }
                if (other != null) OthersMessage(other, Modifier.testTag("conversation.author.${message.id}"), card, author?.personCardTarget())
                else OwnMessage(own) {
                    card()
                    below(message.id)
                }
            }
        }
        else if (message.role == "user") {
            // Someone else's message sits on the left with their picture and name; the reader's own stays on the right.
            badge()
            val other = message.otherAuthor(access)
            val files = remember(message, outgoing?.files) { ai.impo.client.conversationFiles(message, outgoing) }
            val text = message.text.ifBlank { files.joinToString("\n") { it.name } }.let { messageQuote(it).second }
            val raw = message.text.ifBlank { outgoing?.delivery?.text.orEmpty() }
            val selectedPassage = if (driveFile != null) QuotedDraft("$raw\n\n").takeIf { it.body.isBlank() }?.quote else null
            val (quote, shownText) = if (selectedPassage == null) messageQuote(raw) else selectedPassage to ""
            val sharedLink = sharedGames.singleOrNull()?.takeIf { quote == null && message.mentions.isEmpty() && message.addressedTo == null }
            val caption = remember(raw, sharedLink) { sharedLink?.let { toymixCaption(raw, it.game) } }
            val sharedCard = sharedLink?.takeIf { caption != null }?.let { accessGames?.cards?.card(it.game) }
            val openShared: ((String) -> Boolean)? = if (accessGames == null || sharedGames.isEmpty()) null else { href ->
                val link = ai.impo.client.ToymixLink.of(href)?.takeIf { link -> sharedGames.any { it.game == link.game } && accessGames.cards.card(link.game) != null }
                if (link != null) accessGames.open(link)
                link != null
            }
            val bubble = remember(rowKey) { BubbleSelection() }
            val imageOnly = openImage != null && shownText.isBlank() && files.any(::isDeliveredMedia)
            val imageMenu = rememberImageMenuActions(download)
            var pressedImage by remember(rowKey) { mutableStateOf<DeliveredFile?>(null) }
            val pressed = pressedImage?.takeIf { imageOnly }
            ConversationMessageMenu(text, plain = true, reply = replyTo(text),
                select = if (shownText.isNotBlank()) ({ bubble.selectFromMenu(messageFold(shownText) ?: shownText) }) else null, askAgent = askAgent(text), delete = onDelete,
                copy = pressed?.let { file -> { imageMenu.copy(file) } }, share = pressed?.let { file -> { imageMenu.share(file) } },
                report = report, copyable = pressed?.isVideo != true, saveImage = pressed?.let { file -> { imageMenu.save(file) } }, openCode = imageCodeOpener(pressed)) { openMenu ->
                val words: @Composable () -> Unit = {
                    // As on iOS, the bubble holds only the words; files follow below it.
                    val delivery = outgoing?.delivery.takeIf { other == null }
                    if ((shownText.isNotBlank() || driveFile != null && quote != null) && openMenu != null) {
                        DeliveryMark(delivery, retryOutgoing, dismissOutgoing, deliveryError, photoReplyFailed, resolveDriveFile) {
                            if (shownText.isEmpty() && quote != null) MessageQuoteBox(quote, Modifier.testTag("message.quote"))
                            else if (sharedCard != null && sharedLink != null && accessGames != null) {
                                ai.impo.minigames.MiniGameMessageCard(null, caption?.takeIf { it.isNotEmpty() } ?: appString(R.string.circle_toymix),
                                    { accessGames.open(sharedLink) },
                                    openMenu, Modifier.testTag("chat.message.miniGame.${sharedLink.game}").messageMenuAnchor(), sharedCard,
                                    opensToymix = !accessGames.playsHere(sharedLink))
                            } else UserBubble(shownText, leading = other != null, bubble, { active -> onSelecting("text:$rowKey", active) }, openMenu, quote,
                                message.mentions, message.mentionsReader, openShared)
                        }
                    }
                    driveFile?.takeIf { it.change == null }?.let {
                        DeliveryMark(delivery.takeIf { shownText.isBlank() && quote == null && files.isEmpty() },
                            retryOutgoing, dismissOutgoing, deliveryError, photoReplyFailed, resolveDriveFile) { DriveChatFile(it) }
                    }
                    if (gameNeedsUpdate && driveFile == null && files.isEmpty()) {
                        Text(appString(R.string.rich_response_link_needs_update), style = MaterialTheme.typography.bodySmall, color = Muted)
                    }
                    if (message.bodyUnavailable && shownText.isBlank() && files.isEmpty()) {
                        Text(appString(R.string.message_unavailable), style = MaterialTheme.typography.labelMedium, color = Muted, modifier = Modifier.testTag("conversation.unavailable.${message.id}"))
                    }
                    if (outgoing != null && message.id == outgoing.delivery.clientId && shownText.isBlank() && files.isEmpty() && driveFile == null) {
                        DeliveryMark(delivery, retryOutgoing, dismissOutgoing, deliveryError, photoReplyFailed, resolveDriveFile) {
                            Text(appString(R.string.chat_voice_message_saved), style = MaterialTheme.typography.bodySmall, color = Ink)
                        }
                    }
                    if (files.isNotEmpty()) {
                        val fileDelivery = delivery.takeIf { shownText.isBlank() && (driveFile == null || quote == null) }
                        DeliveredFiles(files, download, alignEnd = other == null, onLongClick = openMenu?.let { open -> { bubble.pressed = null; pressedImage = null; open() } },
                            onImageLongClick = openMenu?.takeIf { imageOnly }?.let { open -> { file -> bubble.pressed = null; pressedImage = file; open() } },
                            loadingImage = imageMenu.loading,
                            firstMark = if (fileDelivery != null) ({ content -> DeliveryMark(fileDelivery, retryOutgoing, dismissOutgoing, deliveryError, photoReplyFailed, resolveDriveFile, content) }) else null)
                    }
                    imageMenu.error?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = Muted) }
                    if (origin == ai.impo.client.GadgetOrigin.Voice) GadgetCaption(ImpoIcons.Mic, saidToCaption(gadgetName), end = other == null)
                }
                if (other != null) OthersMessage(other, Modifier.testTag("conversation.author.${message.id}"), words, author?.personCardTarget())
                else OwnMessage(own) {
                    words()
                    trace?.let { ReplyTrace(it, end = true) }
                    below(message.id)
                }
            }
        } else {
            val decorated = groupAgent != null && message.role == "assistant" && origin == null && author?.isGadget != true
            val header: @Composable () -> Unit = { groupAgent?.let { name ->
                Row(Modifier.testTag("chat.message.agent"), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    AssistantAvatar(22)
                    Text(name, Modifier.weight(1f, fill = false), style = MaterialTheme.typography.labelMedium, color = Muted, maxLines = 1,
                        overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                    if (decorated) AgentBadge(stringResource(R.string.chat_ask_agent_ai_badge))
                }
            } }
            val replyCard: @Composable (Boolean) -> Unit = { withHeader -> Column(Modifier.fillMaxWidth().padding(end = 8.dp).impoReadingCard().padding(horizontal = 12.dp, vertical = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (withHeader) header()
            val selection = remember(message.id) { MessageSelection() }
            // Made once per message, not per pass: a new actions value would make the reply's actions run again.
            val replyToAgent = agentMentionName != null && decorated
            val reportable = report != null
            val actions = remember(message.id, message.text, feedbackActions, onReply, replyToAgent, onDelete, reportable) {
                (feedbackActions?.invoke(message.id) ?: ResponseMessageActions()).copy(reply = replyTo(message.readableText, replyToAgent), delete = onDelete, report = report)
            }
            // Text and widgets in reading order (contracts/reply-parts.md, Widgets); decoded once per message value.
            var textIndex = 0
            message.answer.forEach { segment -> when (segment) {
                // A Family's trail and photo links alone on a line are cards between the text (contracts/reply-parts.md).
                is ai.impo.client.AnswerSegment.Markdown -> FamilyReplyText(segment.text, message.readableText to actions, message.id.takeIf { message.status == "completed" }) { text -> val index = textIndex++; key("text-$index") {
                    RichResponse(text, Modifier.fillMaxWidth(), message.status !in ai.impo.client.TERMINAL_MESSAGE_STATUSES, chat = true,
                        onSelectionChanged = { active -> onSelecting(if (index == 0) message.id else "${message.id}:$index", active) },
                        messageActions = actions, onMenuClosed = { onMenuClosed(message.id) }, replyParts = true,
                        onReplyLink = if (linksActive) ({ label -> onReplyLink(message, label) }) else null, menuText = message.readableText,
                        selection = selection, part = index, phoneLinks = message.status == "completed")
                } }
                // Each widget view has its own surface manager, so the same widget in two messages stays separate.
                is ai.impo.client.AnswerSegment.Widget -> key("${message.id}:${segment.widget.surfaceId}") { GeneratedWidget(segment.widget, cardsEnabled, send) }
            } }
            if (message.files.isNotEmpty()) {
                val text = message.readableText.ifBlank { message.files.joinToString("\n") { it.name } }
                val imageOnly = openImage != null && message.readableText.isBlank() && message.files.any(::isDeliveredMedia)
                val imageMenu = rememberImageMenuActions(download)
                var pressedImage by remember(message.id) { mutableStateOf<DeliveredFile?>(null) }
                val pressed = pressedImage?.takeIf { imageOnly }
                ConversationMessageMenu(text, plain = message.readableText.isBlank(), reply = replyTo(text, replyToAgent),
                    select = if (message.readableText.isNotBlank()) selection::selectWhole else null, delete = onDelete,
                    copy = pressed?.let { file -> { imageMenu.copy(file) } }, share = pressed?.let { file -> { imageMenu.share(file) } },
                    report = report, copyable = pressed?.isVideo != true, saveImage = pressed?.let { file -> { imageMenu.save(file) } }, openCode = imageCodeOpener(pressed)) { openMenu ->
                    DeliveredFiles(message.files, download, onLongClick = openMenu?.let { open -> { pressedImage = null; open() } },
                        onImageLongClick = openMenu?.takeIf { imageOnly }?.let { open -> { file -> pressedImage = file; open() } }, loadingImage = imageMenu.loading)
                }
                imageMenu.error?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = Muted) }
            }
            if (message.actions.isNotEmpty()) ClientActions(message.actions)
            if (browser != null && message.browserCards.isNotEmpty()) BrowserCards(message.browserCards, browser,
                if (signInActive) ({ text -> onSignIn(message.id, text) }) else null)
            if (message.gadget == ai.impo.client.GadgetOrigin.Spoken) GadgetCaption(ImpoIcons.Volume2, SpokenCaption, end = false)
            val unavailable = message.bodyUnavailable && message.text.isBlank()
            val replyNotice = when {
                unavailable -> appString(R.string.message_unavailable)
                message.status == "failed" -> ai.impo.replyErrorNotice(message.replyError) ?: appString(R.string.chat_reply_failed)
                message.status == "cancelled" -> appString(R.string.chat_reply_stopped)
                else -> null
            }
            val hasText = message.text.isNotBlank()
            val result = message.taskResult
            if (result != null && openTaskResult != null) TaskResultButton(result, openTaskResult)
            if (hasText || result == null) Box(Modifier.fillMaxWidth().heightIn(min = if (hasText) ReplyActionsHeight else ReplyActivityHeight).testTag("reply.footer"), contentAlignment = Alignment.CenterStart) {
                when (replyFooter(activity != null, message.status, hasText, unavailable)) {
                    ReplyFooter.Activity -> ReplyActivityLine(activity.orEmpty())
                    ReplyFooter.Actions -> ReplyActions(message.id, message.readableText, actions, message.usage.takeIf { debugMode }, menuClosed, selectText = selection::selectWhole)
                    ReplyFooter.Ended -> Text(replyNotice.orEmpty(), style = MaterialTheme.typography.labelMedium, color = Muted, modifier = Modifier.testTag("conversation.status.${message.id}"))
                    ReplyFooter.Reserved -> Unit
                }
            }
            trace?.let { ReplyTrace(it) }
            below(message.id)
            } }
            if (decorated) {
                val bar = Forest
                Column(Modifier.fillMaxWidth().drawBehind {
                    val width = 3.dp.toPx()
                    val inset = 3.dp.toPx()
                    drawRoundRect(bar, androidx.compose.ui.geometry.Offset(0f, inset), androidx.compose.ui.geometry.Size(width, (size.height - inset * 2).coerceAtLeast(0f)),
                        androidx.compose.ui.geometry.CornerRadius(width / 2))
                }.padding(start = 9.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    header()
                    question?.let { MessageQuoteBox(it, Modifier.testTag("chat.message.question.${message.id}")) }
                    replyCard(false)
                }
            } else replyCard(true)
        }
    }
    }
}

@Composable private fun TaskResultButton(link: ai.impo.client.TaskResultLink, open: (String) -> Unit) {
    Row(Modifier.clip(RoundedCornerShape(8.dp))
        .clickable(role = androidx.compose.ui.semantics.Role.Button, onClickLabel = stringResource(R.string.chat_open_task)) { open(link.taskId) }
        .heightIn(min = 48.dp).testTag("chat.message.openTask"),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        Icon(if (link.scheduled) ImpoIcons.Clock else ImpoIcons.SquareCheckBig,
            stringResource(if (link.scheduled) R.string.scheduled_task_trigger else R.string.chat_task), Modifier.size(15.dp), tint = Muted)
        Text(link.title, Modifier.weight(1f, fill = false), style = MaterialTheme.typography.bodySmall, color = Muted,
            maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
        Icon(ImpoIcons.ChevronRight, null, Modifier.size(13.dp), tint = Muted)
    }
}

/** What the one footer place of a reply row shows (contracts/timeline.md, What the list does). */
internal enum class ReplyFooter { Activity, Actions, Ended, Reserved }

/**
 * The activity line while the reply is the newest open reply, the action row when it completed with text, the ending
 * notice when it stopped or failed. Else the place stays empty: the end of a reply never makes its row shorter.
 */
internal fun replyFooter(open: Boolean, status: String, hasText: Boolean, unavailable: Boolean = false): ReplyFooter = when {
    open -> ReplyFooter.Activity
    unavailable -> ReplyFooter.Ended
    status == "completed" && hasText -> ReplyFooter.Actions
    status == "failed" || status == "cancelled" -> ReplyFooter.Ended
    else -> ReplyFooter.Reserved
}
/** A reply with text keeps the action row's height from its first words; a reply without text keeps the activity line's. */
private val ReplyActionsHeight = 48.dp
private val ReplyActivityHeight = 32.dp

/** Thinking…, or the step the reply is at. It is the footer of the reply's own row, never a row of its own. */
@Composable private fun ReplyActivityLine(summary: String) {
    val forest = Forest
    Row(Modifier.fillMaxWidth().heightIn(min = ReplyActivityHeight).testTag("conversation.progress"), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        androidx.compose.foundation.Canvas(Modifier.size(6.dp)) { drawCircle(forest) }
        Text(summary, fontSize = 12.sp, fontWeight = FontWeight.Medium, color = Forest, maxLines = 1,
            overflow = androidx.compose.ui.text.style.TextOverflow.MiddleEllipsis, modifier = Modifier.activityShimmer())
    }
}
/**
 * Debug mode: writes `chat.jump` to logcat when a visible row moves down while the list follows the latest row, or a
 * row leaves and comes back within two seconds. A line names keys, a distance and the Timeline event, never content.
 */
@Composable private fun ChatJumpLog(list: androidx.compose.foundation.lazy.LazyListState, keys: List<String>, following: Boolean, event: String, enabled: Boolean, conversationId: String?) {
    if (!enabled) return
    val detector = remember(conversationId) { ai.impo.client.ConversationJumpDetector() }
    val rows by rememberUpdatedState(keys)
    val follows by rememberUpdatedState(following)
    val cause by rememberUpdatedState(event)
    val density = androidx.compose.ui.platform.LocalDensity.current.density
    LaunchedEffect(list, detector, density) {
        snapshotFlow { list.layoutInfo }.collect { layout ->
            val shown = rows.toSet()
            // The list is laid out from the bottom, so an item's offset is its bottom edge above the viewport's bottom.
            val visible = layout.visibleItemsInfo.mapNotNull { item -> (item.key as? String)?.takeIf { it in shown }?.let { it to item.offset / density.toDouble() } }
            for (jump in detector.pass(rows, visible, follows, android.os.SystemClock.elapsedRealtime() / 1000.0, cause)) {
                val amount = if (jump.kind == ai.impo.client.ConversationJump.Kind.MovedDown) "points" else "seconds"
                android.util.Log.i("ImpoChat", "chat.jump status=${jump.kind.value} messageId=${jump.row} rows=${jump.rows} $amount=${"%.1f".format(java.util.Locale.US, jump.amount)} reason=${jump.cause}")
            }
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
private val PictureSize = 36.dp
private val PictureGap = 8.dp

@Composable private fun UserBubble(text: String, leading: Boolean, bubble: BubbleSelection? = null,
    onSelectionChanged: (Boolean) -> Unit = {}, openMenu: (() -> Unit)? = null, quote: String? = null,
    mentions: List<ai.impo.client.MessageMention> = emptyList(), mentioned: Boolean = false, openShared: ((String) -> Boolean)? = null) {
    Column(horizontalAlignment = if (leading) Alignment.Start else Alignment.End, verticalArrangement = Arrangement.spacedBy(4.dp)) {
        UserBubbleWords(text, leading, bubble, onSelectionChanged, openMenu, mentions, mentioned, openShared)
        if (quote != null) MessageQuoteBox(quote, Modifier.testTag("message.quote"))
    }
}
@Composable private fun UserBubbleWords(whole: String, leading: Boolean, bubble: BubbleSelection?,
    onSelectionChanged: (Boolean) -> Unit, openMenu: (() -> Unit)?, mentions: List<ai.impo.client.MessageMention> = emptyList(), mentioned: Boolean = false,
    openShared: ((String) -> Boolean)? = null) {
    val preview = remember(whole) { messageFold(whole) }
    val text = preview ?: whole
    var showsAll by remember { mutableStateOf(false) }
    val openURL by rememberUpdatedState(openShared)
    if (showsAll) FullMessageDialog(whole, openURL) { showsAll = false }
    val textColor = if (leading) Ink else OnOwnBubble
    val forest = Forest
    val ownHandle = OwnBubbleHandle
    val visible = LocalTabVisible.current
    val menu by rememberUpdatedState(openMenu)
    val selectionListener by rememberUpdatedState(onSelectionChanged)
    val layout = remember { arrayOfNulls<TextLayoutResult>(1) }
    val target = bubble?.range
    val context = LocalContext.current
    val linkColor = LocalImpoColors.current.link
    var contact by remember { mutableStateOf<MessageLink?>(null) }
    contact?.let { MessageContactDialog(it, context) { contact = null } }
    DisposableEffect(Unit) { onDispose { selectionListener(false) } }
    val links = remember(text) { messageLinks(text).filter { preview == null || it.end < text.length - 1 } }
    val shown = remember(text, textColor, linkColor, mentions, forest) {
        linkedMessageText(text, links, if (leading) linkColor else textColor).withMentions(mentionText(text, mentions.map { it.name }), links, if (leading) forest else null)
    }
    val fill = if (!leading) OwnBubble else if (mentioned) LocalImpoColors.current.accentMuted else RaisedPaper
    val linkAt: (Offset, Float, Float) -> MessageLink? = { at, side, edge ->
        layout[0]?.let { result -> messageLinkAt(links, result, at - Offset(side, edge)) }
    }
    val selecting = bubble != null && target != null
    val press = if (selecting) Modifier else Modifier.pointerInput(bubble, openMenu != null, links) {
        detectTapGestures(
            onTap = { at -> linkAt(at, BubbleSide.toPx(), BubbleEdge.toPx())?.let { openMessageLink(context, it, openURL) { link -> contact = link } } },
            onLongPress = if (openMenu == null || bubble == null) null else { at ->
                bubble.pressed = layout[0]?.getOffsetForPosition(at - Offset(BubbleSide.toPx(), BubbleEdge.toPx()))
                menu?.invoke()
            })
    }.then(if (openMenu == null || bubble == null) Modifier else Modifier.semantics { onLongClick(appString(R.string.chat_message_actions)) { bubble.pressed = null; menu?.invoke(); true } })
    Surface(modifier = press.messageMenuAnchor(), shape = userBubbleShape(leading), color = fill, contentColor = textColor) {
        Column {
            if (!selecting) Text(shown, style = ChatText, color = textColor,
                onTextLayout = { layout[0] = it }, modifier = Modifier.padding(horizontal = BubbleSide, vertical = BubbleEdge))
            else AndroidView(factory = { context ->
                MessageTextView(context).apply {
                    applyBubbleStyle()
                    setTextIsSelectable(true)
                    setText(text)
                    selectRange(target) { started -> if (!started) bubble.range = null }
                }
            }, update = { view ->
                view.setTextColor(textColor.toArgb())
                view.selectionColor((if (leading) forest else textColor).toArgb(), (if (leading) forest else ownHandle).toArgb())
                view.menuRequested = if (openMenu != null) ({ bubble.pressed = view.pressedOffset(); menu?.invoke() }) else null
                view.selectionChanged = { active -> selectionListener(active); if (!active) bubble.range = null }
                if (!visible) view.endSelection()
            })
            if (preview != null) Text(stringResource(R.string.chat_message_show_all), style = MaterialTheme.typography.labelLarge, color = if (leading) linkColor else textColor,
                modifier = Modifier.testTag("chat.message.showAll").clickable(role = androidx.compose.ui.semantics.Role.Button) { showsAll = true }
                    .heightIn(min = 48.dp).padding(horizontal = BubbleSide).wrapContentHeight())
        }
    }
}
internal const val BubbleSideDp = 15
internal const val BubbleEdgeDp = 10
private val BubbleSide = BubbleSideDp.dp
private val BubbleEdge = BubbleEdgeDp.dp
/**
 * Someone else's message, as in a WeChat group (contracts/family.md, Others' messages on the left): a 36dp picture
 * top-aligned with the name, 8dp, then the name (12sp, muted, one line), 4dp, and the bubble with its files and
 * caption under it, leading. The row keeps 40dp free on the trailing side. Every message shows its picture and name.
 */
@Composable private fun OthersMessage(author: OtherAuthor, nameModifier: Modifier, content: @Composable () -> Unit, person: FamilyPerson?) {
    Row(Modifier.fillMaxWidth().padding(end = SenderInset), verticalAlignment = Alignment.Top) {
        Box(Modifier.authorActions(person)) { AuthorPicture(author) }
        Spacer(Modifier.width(PictureGap))
        Column(Modifier.weight(1f)) {
            GroupPersonName(author.displayName, author.pro, MaterialTheme.typography.labelMedium.copy(lineHeight = 16.sp),
                nameModifier, color = Muted, spoken = stringResource(R.string.group_message_from, author.displayName))
            Spacer(Modifier.height(4.dp))
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) { content() }
        }
    }
}
@Composable private fun OwnMessage(own: Boolean = true, top: androidx.compose.ui.unit.Dp = 0.dp, content: @Composable () -> Unit) {
    Row(Modifier.fillMaxWidth().padding(start = SenderInset, top = top), verticalAlignment = Alignment.Top) {
        Column(Modifier.weight(1f), horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.spacedBy(8.dp)) { content() }
        if (own) LocalOwnFace.current?.let { face ->
            Spacer(Modifier.width(PictureGap))
            PersonAvatar(face.name, face.imageUrl, PictureSize, Modifier.testTag("chat.message.own.picture"))
        }
    }
}
@Composable private fun AuthorPicture(author: OtherAuthor) {
    val size = PictureSize
    if (!author.gadget) PersonAvatar(author.displayName, author.imageUrl, size)
    else Box(Modifier.size(size).clip(androidx.compose.foundation.shape.CircleShape).background(Sage).clearAndSetSemantics { }, contentAlignment = Alignment.Center) {
        Icon(ImpoIcons.Waypoints, null, Modifier.size(size * .45f), tint = QuietIcon)
    }
}
/**
 * Problems with what is being sent, as notice cards. They are drawn over the bottom of the list, so none of them
 * changes the height of the list or of the composer (contracts/timeline.md, invariant 7).
 */
@Composable internal fun ComposerNotices(conversation: ConversationState, error: String?, retry: (() -> Unit)?, reload: () -> Unit) {
    Column(Modifier.fillMaxWidth()) {
        conversation.deliveryRecovery?.let { ComposerNoticeCard(it.text(), Modifier.testTag("chat.savedRecovery"), appString(R.string.chat_reload_saved_messages) to reload, "chat.savedRecovery.reload") }
        if (retry != null && conversation.canRetryPendingMessage && conversation.outgoing.isEmpty()) ComposerNoticeCard(conversation.sendError
            ?: if (conversation.pendingVoice != null) appString(R.string.chat_voice_message_saved_retry_sends) else appString(R.string.chat_couldnt_confirm_your_message_retry),
            Modifier.testTag("chat.pending"), appString(R.string.common_retry) to retry, "chat.retry")
        else if (conversation.outgoing.isEmpty()) conversation.sendError?.let { ComposerNoticeCard(it, Modifier.testTag("chat.sendError")) }
        error?.let { ComposerNoticeCard(it, Modifier.testTag("chat.error")) }
    }
}
/** iOS ConversationConnectionPill: the connection line on a paper surface, over the bottom of the list at its leading side. */
@Composable private fun ConnectionPill(reconnecting: Boolean, reload: () -> Unit) {
    Box(Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 5.dp)) {
        Box(Modifier.clip(RoundedCornerShape(16.dp)).background(RaisedPaper).border(1.dp, Border, RoundedCornerShape(16.dp))) { ConnectionLine(reconnecting, reload) }
    }
}
@Composable private fun ConnectionLine(reconnecting: Boolean, reload: () -> Unit) {
    var slow by remember(reconnecting) { mutableStateOf(false) }
    LaunchedEffect(reconnecting) {
        if (reconnecting) {
            delay(4_000)
            slow = true
        }
    }
    Row(Modifier.padding(horizontal = 14.dp).heightIn(min = 44.dp).testTag("chat.connection"), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        if (reconnecting) ImpoLoadingIndicator(Modifier.size(20.dp))
        val label = when {
            !reconnecting -> R.string.chat_cant_reach_impo
            slow -> R.string.chat_reconnect_help
            else -> R.string.chat_reconnecting_auto
        }
        Text(appString(label), Modifier.weight(1f, fill = false), style = MaterialTheme.typography.bodyMedium, color = Ink)
        if (!reconnecting || slow) Text(appString(R.string.chat_reload), style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold), color = Ink,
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
internal data class ComposerConversation(val busy: Boolean, val ready: Boolean) {
    constructor(conversation: ConversationState) : this(
        busy = conversation.activeSubmissionIds.isNotEmpty() || (conversation.busy && conversation.pendingVoice == null),
        ready = !conversation.loading && conversation.deliveryRecovery == null)
}
internal data class ChatMention(val name: String, val target: GadgetMentionTarget? = null, val member: ai.impo.client.MemberMention? = null, val imageUrl: String? = null)

internal fun mentionChoices(agent: String?, gadgets: List<ai.impo.client.Gadget>, group: Boolean, query: String,
    members: List<ai.impo.client.FamilyPerson> = emptyList()): List<ChatMention> {
    val scope = if (group) GadgetMentionScope.Group else GadgetMentionScope.Personal
    val alias = query.lowercase().let { typed -> "impo".startsWith(typed) || "eno".startsWith(typed) }
    fun matches(choice: ChatMention) = choice.name.isNotBlank() && (choice.name.contains(query, ignoreCase = true) || choice.target == null && alias)
    val people = MainChatMentions.memberChoices(members, query) { it.name }
        .map { ChatMention(it.name, member = ai.impo.client.MemberMention(it.userId, it.name), imageUrl = it.imageUrl) }
    return listOfNotNull(agent?.let { ChatMention(it) }).filter(::matches) + people +
        gadgets.map { ChatMention(it.name, GadgetMentionTarget(it.pairingId, scope)) }.filter(::matches)
}

@Composable private fun MessageComposer(vm: AppViewModel, conversation: ComposerConversation, send: (String, ComposerSendFiles, GadgetMentionTarget?, DriveFileReference?, () -> Unit, () -> Unit, Boolean, List<String>) -> Unit, cancel: () -> Unit,
    prefix: String, available: Boolean, sessionKey: Any?, voiceKey: String, isCurrent: () -> Boolean, interactive: Boolean = true, pendingReply: MessageReply? = null, consumeReply: () -> Unit = {}, onCall: (() -> Unit)? = null, onLive: (() -> Unit)? = null, draftTaskId: String? = null,
    allowAttachments: Boolean = true, attachments: ComposerAttachments = rememberComposerAttachments(vm, prefix, sessionKey),
    onSticker: ((ai.impo.client.StickerCatalog.Sticker) -> Boolean)? = null, closeRequest: Int = 0, ask: ComposerAsk? = null,
    groupVoice: (() -> GroupVoice?)? = null,
    setDriveAsk: ((Boolean) -> Unit)? = null, pendingMention: ai.impo.client.MemberMention? = null, consumeMention: () -> Unit = {},
    typeRequest: Int = 0) {
    val context = LocalContext.current
    val drafts = remember(context.applicationContext) { ai.impo.data.ChatDrafts(context.applicationContext) }
    val account = vm.state.value.account
    val draftKey = account?.let { drafts.key(it, prefix, draftTaskId) }
    var text by remember(sessionKey, draftKey) { mutableStateOf(draftKey?.let(drafts::text).orEmpty()) }
    var gadgetId by remember(sessionKey, draftKey) { mutableStateOf(draftKey?.let(drafts::gadget)) }
    var fileJson by remember(sessionKey, draftKey) { mutableStateOf(draftKey?.let(drafts::file)) }
    var picked by remember(sessionKey, draftKey) { mutableStateOf(draftKey?.let(drafts::members).orEmpty()) }
    fun updateDraft(value: String, gadget: String? = gadgetId, file: String? = fileJson, added: List<ai.impo.client.MemberMention> = emptyList()) {
        text = value
        gadgetId = gadget
        fileJson = file
        val members = (picked + added).distinctBy { it.userId }.filter { value.contains("@" + it.name) }
        if (draftKey != null && isCurrent()) {
            drafts.save(draftKey, value, gadget, file)
            if (members != picked) drafts.saveMembers(draftKey, members)
        }
        picked = members
    }
    var editRevision by rememberSaveable(sessionKey) { mutableIntStateOf(0) }
    var replyRevision by remember(sessionKey) { mutableIntStateOf(0) }
    VisibleLaunchedEffect(attachments.consumedDraftRevision) {
        if (isCurrent() && attachments.consumedDraftRevision == editRevision) { updateDraft("", null, null); editRevision++ }
    }
    VisibleLaunchedEffect(pendingReply) {
        if (pendingReply != null && isCurrent() && vm.state.value.groupWorkAccess.allowsWork) {
            updateDraft(messageReplyDraft(pendingReply.quote, text), if (pendingReply.toAgent) null else gadgetId)
            editRevision++
            replyRevision++
            consumeReply()
        }
    }
    // Files attached before the conversation said this account is a member never go with the words.
    VisibleLaunchedEffect(allowAttachments) { if (!allowAttachments) attachments.clear() }
    // Share to Impo (contracts/share-to-impo.md): shared files upload into this composer and shared text joins the draft; nothing is sent.
    val shared by vm.share.collectAsStateWithLifecycle()
    val appState by vm.state.collectAsStateWithLifecycle()
    val fromDrive by vm.driveChatDraft.collectAsStateWithLifecycle()
    val driveFile = remember(fileJson) { fileJson?.let { runCatching { ProtocolJson.decodeFromString<DriveFileReference>(it) }.getOrNull() } }
    VisibleLaunchedEffect(fromDrive, sessionKey, available) {
        val asked = fromDrive ?: return@VisibleLaunchedEffect
        if (prefix == "chat" && available && isCurrent() && asked.scope == appState.account?.contextScope &&
            vm.state.value.groupWorkAccess.allowsFileDraft(asked.toAgent) &&
            vm.driveChatDraft.compareAndSet(asked, null)) {
            val draft = asked.quote?.let { messageReplyDraft(it, QuotedDraft(text).body) } ?: text
            updateDraft(draft, null, ProtocolJson.encodeToString(asked.file))
            setDriveAsk?.invoke(asked.toAgent)
            editRevision++
            replyRevision++
        }
    }
    val forwarded by vm.forwarding.personalDraft.collectAsStateWithLifecycle()
    VisibleLaunchedEffect(forwarded, sessionKey, available) {
        val draft = forwarded ?: return@VisibleLaunchedEffect
        val account = appState.account ?: return@VisibleLaunchedEffect
        if (draft.login != account.requestScope) { vm.forwarding.personalDraft.compareAndSet(draft, null); return@VisibleLaunchedEffect }
        if (prefix == "chat" && available && allowAttachments && isCurrent() && account.context == null && vm.forwarding.personalDraft.compareAndSet(draft, null)) {
            updateDraft(messageReplyDraft(draft.quote, QuotedDraft(text).body), null)
            val placed = draft.attachments.count(attachments::place)
            if (draft.dropped + draft.attachments.size - placed > 0) attachments.notice = appString(R.string.forward_files_dropped)
            editRevision++
            replyRevision++
        }
    }
    val spoken by vm.homeWords.collectAsStateWithLifecycle()
    VisibleLaunchedEffect(spoken, sessionKey, available) {
        val words = spoken ?: return@VisibleLaunchedEffect
        if (prefix == "chat" && available && isCurrent() && vm.state.value.account?.context == null && vm.takeHomeWords(words)) {
            updateDraft(ai.impo.data.ChatDrafts.withSpoken(text, words.text))
            editRevision++
        }
    }
    val incoming = shared.takeIf { prefix == "chat" && available && allowAttachments && appState.shareStep(it) == ShareStep.Take }
    val mentionsEnabled = prefix == "chat" && appState.profile.familyChat == true
    val groupChat = mentionsEnabled && appState.groupChat
    val body = QuotedDraft(text).body
    val selectedMention = appState.gadgets.firstOrNull { it.pairingId == gadgetId }?.let { gadget ->
        ChatMention(gadget.name, GadgetMentionTarget(gadget.pairingId, if (groupChat) GadgetMentionScope.Group else GadgetMentionScope.Personal))
    }
    val gadgetUnavailable = gadgetId != null && (!mentionsEnabled || selectedMention == null || !MainChatMentions.hasSelectedGadget(body, selectedMention.name))
    if (gadgetUnavailable) ComposerNoticeCard(selectedMention?.name?.let { stringResource(R.string.chat_parity_gadget_named_unavailable, it) }
        ?: stringResource(R.string.chat_parity_gadget_unavailable),
        action = stringResource(R.string.chat_parity_clear_gadget) to { updateDraft(text, null) })
    var mentionFocusCursor by remember(sessionKey) { mutableStateOf<Int?>(null) }
    var mentionX by remember(sessionKey) { mutableStateOf<Float?>(null) }
    var skillCursor by remember(sessionKey) { mutableStateOf<Int?>(null) }
    val skillDraft = appState.newSkillDraft.takeIf { prefix == "chat" && available }
    VisibleLaunchedEffect(skillDraft, sessionKey) {
        if (skillDraft != null && isCurrent()) {
            val quoted = QuotedDraft(text)
            updateDraft(quoted.withBody(skillDraft + quoted.body), null)
            editRevision++
            replyRevision++
            vm.consumeNewSkillDraft(appState.account?.contextScope)
        }
    }
    val skillsEnabled = prefix == "chat" && available && interactive
    val skillChoices = if (skillsEnabled) skillCursor?.let { cursor ->
        SkillCommands.suggestions(text, cursor, appState.driveSkills?.skills.orEmpty())
    }.orEmpty() else emptyList()
    if (skillChoices.isNotEmpty()) SkillCommandMenu(skillChoices) { skill ->
        updateDraft(SkillCommands.insert(skill.command), null)
        editRevision++
        replyRevision++
    }
    val query = if (mentionsEnabled) skillCursor?.let { MainChatMentions.queryAt(body, it) } else null
    if (query != null) {
        val members = if (groupChat) appState.family?.takeIf { it.id.equals(appState.account?.context?.ownerId, ignoreCase = true) }
            ?.let { appState.familyMembers.filter { !it.isPending }.mapNotNull { it.person }.filter { !it.self } }.orEmpty() else emptyList()
        val choices = mentionChoices(appState.agentMentionName.takeIf { groupChat }, appState.gadgets.takeIf { driveFile == null }.orEmpty(), groupChat, query, members)
        if (choices.isNotEmpty()) MentionMenu(mentionX) {
            for (choice in choices) Row(Modifier.fillMaxWidth().heightIn(min = 44.dp).clip(RoundedCornerShape(12.dp)).clickable(role = androidx.compose.ui.semantics.Role.Button) {
                val cursor = skillCursor ?: return@clickable
                val isAgent = choice.target == null && choice.member == null
                val (completed, nextCursor) = MainChatMentions.completeAt(body, cursor, choice.name, isAgent) ?: return@clickable
                if (choice.member != null) updateDraft(QuotedDraft(text).withBody(completed), added = listOf(choice.member))
                else updateDraft(QuotedDraft(text).withBody(completed), choice.target?.pairingId)
                if (isAgent) ask?.set(true)
                mentionFocusCursor = nextCursor
                editRevision++
                replyRevision++
            }.padding(horizontal = 12.dp).testTag("chat.mention.${choice.member?.let { "member.${it.userId}" } ?: choice.target?.pairingId ?: "agent"}"),
                horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                if (choice.member != null) PersonAvatar(choice.name, choice.imageUrl, 26.dp)
                else if (choice.target == null) AssistantAvatar(26)
                else Box(Modifier.size(26.dp), contentAlignment = Alignment.Center) { Icon(ImpoIcons.Waypoints, null, Modifier.size(17.dp), tint = QuietIcon) }
                Text(choice.name, Modifier.weight(1f, fill = false), style = MaterialTheme.typography.bodyMedium, color = Ink, maxLines = 1,
                    overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                Text(when {
                    choice.member != null -> appString(R.string.family_text_member)
                    choice.target?.scope == GadgetMentionScope.Personal -> appString(R.string.chat_your_gadget)
                    choice.target?.scope == GadgetMentionScope.Group -> appString(R.string.chat_group_gadget)
                    else -> appString(R.string.common_agent)
                }, style = MaterialTheme.typography.bodySmall, color = Muted, maxLines = 1)
            }
        }
    }
    VisibleLaunchedEffect(pendingMention) {
        val person = pendingMention ?: return@VisibleLaunchedEffect
        if (isCurrent() && groupChat && !vm.state.value.groupWaiting) {
            val quoted = QuotedDraft(text)
            val next = MainChatMentions.inserting(quoted.body, person.name)
            updateDraft(quoted.withBody(next), added = listOf(person))
            mentionFocusCursor = next.length
            editRevision++
            replyRevision++
        }
        consumeMention()
    }
    // A Today card's prompt fills this composer as an editable draft, focused and never sent; text already here is replaced only on confirmation.
    val acceptsDraft = appState.groupWorkAccess.allowsWork
    val proposed = appState.pendingBriefDraft
    val suggestion = briefDraftFor(proposed, prefix, draftTaskId)?.takeIf { acceptsDraft }
    var chooseDraft by remember(sessionKey, acceptsDraft, proposed) { mutableStateOf(false) }
    val suggestionDelivery = remember(sessionKey, acceptsDraft) { PageDelivery() }
    fun finishSuggestion(replace: Boolean) {
        chooseDraft = false
        if (!isCurrent() || suggestion == null || proposed == null || !vm.consumeBriefDraft(proposed)) return
        if (replace) { updateDraft(suggestion, null); editRevision++; replyRevision++ }
    }
    VisibleLaunchedEffect(suggestion, sessionKey, proposed) {
        if (suggestion != null && isCurrent() && suggestionDelivery.accept(proposed)) {
            if (text.isBlank() || text == suggestion) finishSuggestion(true) else chooseDraft = true
        }
    }
    if (chooseDraft && suggestion != null && LocalTabVisible.current) AlertDialog(onDismissRequest = { finishSuggestion(false) },
        title = { Text(appString(if (draftTaskId != null) R.string.chat_use_this_suggestion_from_moments else R.string.chat_use_this_suggestion_question)) }, text = { Text(appString(R.string.chat_you_already_have_a_message)) },
        confirmButton = { TextButton(onClick = { finishSuggestion(true) }) { Text(appString(R.string.chat_replace_draft)) } },
        dismissButton = { TextButton(onClick = { finishSuggestion(false) }) { Text(appString(R.string.chat_keep_current_draft)) } })
    fun submit(value: String, once: Boolean) {
        if (gadgetUnavailable || !isCurrent() || allowAttachments && attachments.sendBlocked) return
        val target = selectedMention?.takeIf { driveFile == null && mentionsEnabled && MainChatMentions.hasSelectedGadget(QuotedDraft(value).body, it.name) }?.target
        val revision = editRevision
        val files = if (allowAttachments) attachments.snapshot() else ComposerSendFiles()
        val notice = attachments.notice
        val sentPicked = picked
        val mentions = if (groupChat) MainChatMentions.sentMentions(value, sentPicked) else emptyList()
        send(value, files, target, driveFile, {
            attachments.sentIds(files.ids, notice, revision)
            if (isCurrent() && revision == editRevision) { updateDraft("", null, null); editRevision++ }
        }, {
            if (isCurrent() && revision == editRevision && text.isEmpty()) { updateDraft(value, added = sentPicked); editRevision++ }
        }, once, mentions)
    }
    fun captureVoice(place: GroupVoice?): HoldClip? {
        if (place == null || !isCurrent() || attachments.blocked) return null
        val held = attachments.snapshot()
        val notice = attachments.notice
        val file = fileJson
        val reference = driveFile
        return HoldClip { voice, sends ->
            val here = isCurrent()
            val files = if (here) held.only(attachments.order) else ComposerSendFiles()
            val takesFile = here && reference != null && fileJson == file
            if (sends) ReplySpeech.cancelRetries()
            vm.keepVoice(place, voice, files, if (takesFile) reference else null, sends)
            if (here) attachments.sentIds(files.ids, notice, null)
            if (takesFile) updateDraft(text, file = null)
        }
    }
    if (driveFile != null) DriveChatFile(driveFile, Modifier.padding(horizontal = 18.dp).testTag("chat.input.file")) {
        updateDraft(text, file = null)
        editRevision++
    }
    val sendLabel = if (prefix == "chat") {
        val group = appState.spaceName
        val gadget = selectedMention?.takeIf { driveFile == null && !gadgetUnavailable }
        if (group != null) appString(R.string.chat_recipient_group, group)
        else appString(R.string.chat_send_to, gadget?.name ?: appState.profile.agentName)
    } else null
    ServerVoiceComposer(vm, text, { next ->
        editRevision++
        mentionFocusCursor = null
        val stillMentioned = selectedMention == null || MainChatMentions.hasSelectedGadget(QuotedDraft(next).body, selectedMention.name)
        updateDraft(next, gadgetId.takeIf { stillMentioned })
    }, conversation.busy,
        conversation.ready && available && !gadgetUnavailable, { submit(it, false) }, cancel, prefix, sessionKey, voiceKey, isCurrent,
        allowVoice = available && interactive, clearOnSend = false, sendLabel = sendLabel,
        placeholder = appString(R.string.chat_chat_or_hold_to_speak),
        maxLength = if (groupChat && ask?.on != true) remember(text) { ai.impo.client.GroupMessageText.limit(text) } else ai.impo.client.ForwardRules.TEXT_LIMIT,
        ask = ask, askOnce = if (ask?.asksOnce == true) ({ submit(it, true) }) else null,
        attachments = attachments, focusRequest = replyRevision + typeRequest,
        incoming = incoming, consumeIncoming = { input ->
            if (input.text.isNotEmpty()) { updateDraft(listOf(text.trimEnd(), input.text).filter { it.isNotEmpty() }.joinToString("\n")); editRevision++ }
            if (input.toAgent) ask?.set(true)
            replyRevision++
            vm.takeSharedInput(input)
        }, onCall = onCall, onLive = onLive, allowAttachments = allowAttachments, allowUploadHandoff = true,
        onDraftCursor = if (skillsEnabled || mentionsEnabled) ({ skillCursor = it }) else null,
        requestedCursor = mentionFocusCursor,
        onMentionAnchor = if (mentionsEnabled) ({ mentionX = it }) else null, onSticker = onSticker.takeIf { groupChat && ask?.on != true }, closeRequest = closeRequest,
        clips = groupVoice?.takeIf { groupChat && allowAttachments }?.let { place -> ComposerClips(holds = ask?.summoning == false) { captureVoice(place()) } })
}

@Composable private fun SkillCommandMenu(skills: List<DriveSkill>, choose: (DriveSkill) -> Unit) {
    Surface(Modifier.fillMaxWidth().padding(horizontal = 18.dp).padding(bottom = 4.dp).testTag("chat.skillCommands"),
        shape = RoundedCornerShape(16.dp), color = RaisedPaper, border = BorderStroke(1.dp, Border), shadowElevation = 6.dp) {
        Column(Modifier.heightIn(max = 192.dp).verticalScroll(rememberScrollState()).padding(4.dp)) {
            for (skill in skills) Column(
                Modifier.fillMaxWidth().heightIn(min = 48.dp).clip(RoundedCornerShape(12.dp))
                    .clickable(role = androidx.compose.ui.semantics.Role.Button) { choose(skill) }
                    .padding(horizontal = 12.dp, vertical = 6.dp),
                verticalArrangement = Arrangement.Center,
            ) {
                Text(skill.command, style = MaterialTheme.typography.bodyMedium, color = Ink, maxLines = 1,
                    overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                if (skill.description.isNotEmpty()) Text(skill.description, style = MaterialTheme.typography.bodySmall,
                    color = Muted, maxLines = 2, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
            }
        }
    }
}

@Composable private fun MentionMenu(at: Float?, rows: @Composable ColumnScope.() -> Unit) {
    var rowLeft by remember { mutableFloatStateOf(0f) }
    val inset = with(androidx.compose.ui.platform.LocalDensity.current) { 16.dp.toPx() }
    androidx.compose.ui.layout.Layout({
        Surface(Modifier.width(IntrinsicSize.Max).widthIn(min = 180.dp, max = 340.dp).testTag("chat.mentions"), shape = RoundedCornerShape(16.dp),
            color = RaisedPaper, border = BorderStroke(1.dp, Border), shadowElevation = 6.dp) {
            Column(Modifier.heightIn(max = 264.dp).verticalScroll(rememberScrollState()).padding(4.dp), content = rows)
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
    allowVoice: Boolean = true, admissionPending: Boolean = false, sendLabel: String? = null,
    inputTag: String = "$prefix.input", placeholder: String = appString(R.string.chat_chat_or_hold_to_speak_short), maxLength: Int = 32768, showSendControl: Boolean = true,
    attachments: ComposerAttachments = rememberComposerAttachments(vm, prefix, sessionKey), focusRequest: Int = 0, clearOnSend: Boolean = true,
    incoming: SharedInput? = null, consumeIncoming: (SharedInput) -> Unit = {}, onCall: (() -> Unit)? = null, onLive: (() -> Unit)? = null,
    /** False hides the camera button and the panel's Camera, Photos and Files; Call and Live stay. */
    allowAttachments: Boolean = true, allowUploadHandoff: Boolean = false, ask: ComposerAsk? = null, askOnce: ((String) -> Unit)? = null, onMentionAnchor: ((Float?) -> Unit)? = null,
    onSticker: ((ai.impo.client.StickerCatalog.Sticker) -> Boolean)? = null, closeRequest: Int = 0, onDraftCursor: ((Int?) -> Unit)? = null, requestedCursor: Int? = null,
    clips: ComposerClips? = null) {
    val viewport = LocalTabViewport.current
    val attachmentBlocked = attachments.blocked
    val sendBlocked = if (allowUploadHandoff) attachments.sendBlocked else attachmentBlocked
    val appState by vm.state.collectAsStateWithLifecycle()
    val account = appState.account
    val latestValue by rememberUpdatedState(value)
    val latestCurrent by rememberUpdatedState(isCurrent)
    val latestAllowSend by rememberUpdatedState(allowSend && !attachmentBlocked && !admissionPending)
    val asked = ask?.summoning == true
    val voice = remember(account, prefix, sessionKey, voiceKey) {
        account?.let { owner ->
            ComposerVoice.streamUrl(owner.baseUrl, owner.context?.ownerId)?.let { url ->
                val tokens = vm.auth.tokenProvider(owner)
                ComposerVoiceSetup(url, ComposerVoice.target(owner.dataKey, prefix, voiceKey), "${owner.baseUrl}|${owner.id}|${owner.context?.ownerId ?: "personal"}") { tokens.voiceTicket() }
            }
        }
    }
    fun sendVoice(text: String): Boolean {
        if (!latestCurrent() || !latestAllowSend || latestValue.isNotBlank() || text.length > maxLength) return false
        viewport?.reveal()
        if (asked && askOnce != null) askOnce(text) else send(text)
        return true
    }
    val context = LocalContext.current
    val voiceMode by ComposerInputMode.voice(context).collectAsStateWithLifecycle()
    var panelOpen by remember(sessionKey) { mutableStateOf(false) }
    var stickersOpen by remember(sessionKey) { mutableStateOf(false) }
    var keyboardRequest by remember(sessionKey) { mutableIntStateOf(0) }
    val focusManager = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    BackHandler(panelOpen) { panelOpen = false }
    BackHandler(stickersOpen && onSticker != null) { stickersOpen = false }
    VisibleLaunchedEffect(closeRequest) { if (closeRequest > 0) { panelOpen = false; stickersOpen = false } }
    VisibleLaunchedEffect(onSticker == null) { if (onSticker == null) stickersOpen = false }
    val density = androidx.compose.ui.platform.LocalDensity.current
    val imeBottom = androidx.compose.foundation.layout.WindowInsets.ime.getBottom(density)
    val navigationBottom = androidx.compose.foundation.layout.WindowInsets.navigationBars.getBottom(density)
    var keyboardPeak by remember { mutableIntStateOf(0) }
    SideEffect {
        if (imeBottom == 0) keyboardPeak = 0
        else if (imeBottom - navigationBottom > keyboardPeak) {
            keyboardPeak = imeBottom - navigationBottom
            StickerLayout.keyboard = with(density) { keyboardPeak.toDp() }
        }
    }
    val sticker = onSticker
    val stickersShown = stickersOpen && sticker != null && LocalTabVisible.current
    SideEffect { if (StickerLayout.panelOpen != stickersShown) StickerLayout.panelOpen = stickersShown }
    DisposableEffect(Unit) { onDispose { StickerLayout.panelOpen = false } }
    AttachmentPicker(vm, attachments, sessionKey, allowSend, isCurrent, incoming, consumeIncoming) { actions ->
    VoiceComposer(value, onValueChange, busy, allowSend && !sendBlocked && value.length <= maxLength, { viewport?.reveal(); send(it) }, cancel, prefix, sessionKey,
        voice = voice, onVoiceSend = ::sendVoice, clips = clips?.let { given -> ComposerClips(given.holds) { given.capture()?.let { clip -> HoldClip { recorded, sends -> if (sends) viewport?.reveal(); clip.keep(recorded, sends) } } } }, isCurrent = isCurrent, voicePending = admissionPending, allowVoice = allowVoice && !attachmentBlocked, uploading = attachmentBlocked, uploadFailed = attachments.drafts.any { it.failed },
        uploadLabel = when {
            attachments.videos.any { it.failed } -> stringResource(R.string.video_cant_send)
            attachments.videos.isNotEmpty() -> stringResource(R.string.video_preparing)
            else -> null
        },
        hasAttachments = allowAttachments && (if (allowUploadHandoff) attachments.count > 0 else attachments.files.isNotEmpty()),
        inputTag = inputTag, placeholder = placeholder, sendLabel = sendLabel, assistantName = appState.profile.agentName, maxLength = maxLength, showSendControl = showSendControl, focusRequest = focusRequest + keyboardRequest, clearOnSend = clearOnSend,
        voiceMode = voiceMode, onVoiceModeChange = { ComposerInputMode.set(context, it) }, onInputFocused = { panelOpen = false; stickersOpen = false },
        ask = ask, onAskOnce = askOnce?.let { once -> { value: String -> viewport?.reveal(); once(value) } }, onMentionAnchor = onMentionAnchor,
        onDraftCursor = onDraftCursor, requestedCursor = requestedCursor,
        leading = if (allowAttachments && ask == null) ({ IconButton(onClick = { panelOpen = false; stickersOpen = false; actions.camera() }, enabled = actions.enabled, modifier = Modifier.size(44.dp).testTag("$prefix.camera")) { Icon(ImpoIcons.Camera, appString(R.string.chat_take_a_photo), Modifier.size(20.dp), tint = QuietIcon) } }) else null,
        trailing = if (allowAttachments || onCall != null || onLive != null) ({ IconButton(onClick = { if (panelOpen) panelOpen = false else { focusManager.clearFocus(); keyboard?.hide(); stickersOpen = false; panelOpen = true } },
            modifier = Modifier.size(44.dp).testTag("attachments.add")) { Icon(if (panelOpen) ImpoIcons.X else ImpoIcons.Plus, if (panelOpen) appString(R.string.chat_close_attachments) else appString(R.string.chat_attach), Modifier.size(20.dp)) } }) else null,
        afterField = if (sticker != null) ({ StickerToggle(stickersOpen, "$prefix.stickers.toggle") {
            if (stickersOpen) { stickersOpen = false; if (!showsVoiceBar(voiceMode, allowVoice && !attachmentBlocked, value)) keyboardRequest++ }
            else { focusManager.clearFocus(); keyboard?.hide(); panelOpen = false; stickersOpen = true }
        } }) else null,
        panel = if (panelOpen) ({ AttachmentPanel(actions, onCall, onLive, { panelOpen = false }, prefix, attachments = allowAttachments) })
            else if (stickersOpen && sticker != null) ({ StickerPanel(account?.dataKey, "$prefix.stickers", sticker) }) else null)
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
        if ((text.isBlank() && taskFiles.count == 0) || taskFiles.sendBlocked || text.length > 32_768) return
        val revision = editRevision
        val files = taskFiles.snapshot()
        val notice = taskFiles.notice
        vm.createTask(text.trim(), files.ids, feedSource, files = files.files, pendingUploads = files.uploads, captured = {
            if (vm.state.value.account?.contextScope == owner) {
                taskFiles.sentIds(files.ids, notice, revision)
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
                PageHeader(appString(R.string.chat_new_task), back = ::dismiss)
                Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()).padding(18.dp)) {
                    val lastFailed = state.taskOutgoing.lastOrNull { it.delivery?.phase == "failed" }?.clientMessageId
                    state.taskOutgoing.forEach { entry ->
                        LocalOutgoingRow(entry.outgoing(entry.delivery?.scope ?: owner.orEmpty()), vm::downloadFile,
                            dismiss = { vm.dismissTaskFailure(entry.clientMessageId) }, failureReason = state.errors["createTask"].takeIf { entry.clientMessageId == lastFailed }) {
                            vm.recoverTask(::openTask, entry.clientMessageId)
                        }
                        entry.taskReceipt?.let { receipt -> TextButton(onClick = { openTask(receipt.taskId) }) { Text(appString(R.string.chat_open_task)) } }
                    }
                }
                if (accountOffline(vm, state)) ConnectionPill(false) { vm.reloadChat() }
                Column(Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 12.dp)) {
                    ErrorNotice(state.errors["createTask"])
                    ServerVoiceComposer(vm, prompt, { prompt = it; editRevision++ }, "createTask" in state.busy, true,
                        ::createTask, {}, "newTask", owner to "newTask", ComposerVoice.NEW_TASK, { vm.state.value.account?.contextScope == owner },
                        allowVoice = true,
                        inputTag = "tasks.prompt", ask = TaskComposerLook,
                        attachments = taskFiles, allowUploadHandoff = true,
                        focusRequest = if (feedSource != null) 1 else 0, clearOnSend = false)
                }
            }
        }
    }
}

internal data class OpeningConnection(val title: String, val connectors: List<Connector>)

internal fun openingConnection(connectors: List<Connector>?, calendarShared: Boolean): OpeningConnection? {
    if (connectors == null) return null
    fun linked(toolkit: String) = connectors.any { it.toolkit == toolkit && (it.status == "connected" || it.status == "expired") }
    val gmail = linked("gmail")
    val calendar = calendarShared || linked("googlecalendar")
    if (gmail && calendar) return null
    val label = when {
        !gmail && !calendar -> R.string.chat_connect_gmail_or_calendar
        !gmail -> R.string.chat_connect_gmail
        else -> R.string.chat_connect_your_calendar
    }
    val offers = listOfNotNull("gmail".takeUnless { gmail }, "googlecalendar".takeUnless { calendar })
        .map { toolkit -> connectors.firstOrNull { it.toolkit == toolkit } ?: Connector(toolkit, toolkit, "disconnected") }
    return OpeningConnection(appString(label), offers)
}

private object RewindArt

@Composable private fun OpeningRow(title: String, art: Any, modifier: Modifier = Modifier, detail: String? = null, onClick: () -> Unit) {
    Row(modifier.fillMaxWidth().heightIn(min = 48.dp).clip(RoundedCornerShape(12.dp)).clickable(onClick = onClick)
        .padding(horizontal = 8.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Box(Modifier.size(if (art is OpeningConnection && art.connectors.size > 1) 52.dp else 36.dp, 36.dp), contentAlignment = Alignment.Center) {
            when (art) {
                is androidx.compose.ui.graphics.vector.ImageVector -> Icon(art, null, Modifier.size(22.dp), tint = LocalImpoColors.current.icon)
                RewindArt -> RewindMark(28.dp)
                is OpeningConnection -> Row(horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                    art.connectors.forEach { ConnectorLogo(it, if (art.connectors.size == 1) 32 else 24) }
                }
            }
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium, color = Ink)
            if (detail != null) Text(detail, style = MaterialTheme.typography.labelMedium, color = Muted)
        }
        Icon(ImpoIcons.ChevronRight, null, Modifier.size(14.dp), tint = QuietIcon)
    }
}

@Composable internal fun DeliveryMark(
    delivery: ai.impo.client.OutgoingDelivery?, retry: (() -> Unit)?,
    dismiss: (() -> Unit)? = null, failureReason: String? = null, replyFailed: Boolean = false,
    resolveDriveFile: ((String, Boolean) -> Unit)? = null, content: @Composable () -> Unit,
) {
    Box {
        content()
        if (delivery != null) {
            val presentation = if (replyFailed) ai.impo.client.OutgoingDelivery.Presentation.Failed else delivery.presentation
            when (presentation) {
                ai.impo.client.OutgoingDelivery.Presentation.Indicator -> Box(Modifier.matchParentSize(), contentAlignment = Alignment.CenterStart) {
                    CircularProgressIndicator(Modifier.offset(x = (-25).dp).requiredSize(14.dp).testTag("message.sending")
                        .semantics { contentDescription = appString(R.string.chat_sending_message) }, color = Muted, strokeWidth = 1.5.dp)
                }
                ai.impo.client.OutgoingDelivery.Presentation.Failed -> Box(Modifier.matchParentSize(), contentAlignment = Alignment.CenterStart) {
                    val fileGone = delivery.failureCode == DRIVE_FILE_UNAVAILABLE
                    val fileAction = resolveDriveFile.takeIf { fileGone }
                    val delete = fileAction?.let { action -> { action(delivery.clientId, false) } } ?: dismiss
                    val interactiveRetry = retry.takeIf { replyFailed || delivery.canRetry && !fileGone }
                    val reason = when {
                        replyFailed -> appString(R.string.chat_reply_failed)
                        fileGone -> appString(R.string.drive_file_gone)
                        delivery.failureCode == "empty_transcript" -> appString(R.string.chat_parity_no_speech)
                        delivery.failureCode == "storage" -> appString(R.string.chat_parity_unsaved_message)
                        delivery.failureCode == "local_upload_missing" -> appString(R.string.chat_parity_not_sent_file_gone)
                        delivery.failureCode == "attachment_upload_failed" -> appString(R.string.composer_attachment_upload_failed)
                        delivery.failureCode == VoiceDelivery.UNSAVED -> appString(R.string.voice_hold_unsaved)
                        delivery.failureCode == VoiceDelivery.NOT_ENCODED -> appString(R.string.voice_hold_not_prepared)
                        delivery.failureCode == VoiceDelivery.OVER_LIMIT -> appString(R.string.client_notice_too_many_unsent)
                        delivery.failureCode == VoiceDelivery.HELD -> appString(R.string.chat_parity_not_sent)
                        else -> failureReason ?: appString(if (delivery.retryable) R.string.chat_parity_not_confirmed else R.string.chat_parity_not_sent)
                    }
                    DeliveryFailedMark(delivery.clientId, reason, interactiveRetry,
                        appString(if (replyFailed) R.string.my_photos_reload_reply else R.string.chat_retry_message),
                        delete.takeUnless { replyFailed }, fileAction?.let { action -> { action(delivery.clientId, true) } }, uncertain = delivery.retryable && !VoiceDelivery.neverSent(delivery) || delivery.serverMessageId != null)
                }
                ai.impo.client.OutgoingDelivery.Presentation.None -> Unit
            }
        }
    }
}

@Composable private fun DeliveryFailedMark(clientId: String, reason: String, retry: (() -> Unit)?, retryLabel: String,
    dismiss: (() -> Unit)?, sendWithoutFile: (() -> Unit)?, uncertain: Boolean) {
    var shown by remember(clientId) { mutableStateOf(false) }
    var confirm by remember(clientId) { mutableStateOf(false) }
    val deleteLabel = stringResource(R.string.common_delete)
    val withoutFileLabel = stringResource(R.string.cowrite_send_without)
    Box(Modifier.offset(x = (-38).dp).requiredSize(40.dp).clip(androidx.compose.foundation.shape.CircleShape)
        .clickable(role = androidx.compose.ui.semantics.Role.Button) { shown = true }.testTag("message.failed.$clientId")
        .semantics {
            contentDescription = reason
            customActions = buildList {
                if (sendWithoutFile != null) add(androidx.compose.ui.semantics.CustomAccessibilityAction(withoutFileLabel) { sendWithoutFile(); true })
                if (retry != null) add(androidx.compose.ui.semantics.CustomAccessibilityAction(retryLabel) { retry(); true })
                if (dismiss != null) add(androidx.compose.ui.semantics.CustomAccessibilityAction(deleteLabel) { confirm = true; true })
            }
        }, contentAlignment = Alignment.Center) {
        Box(Modifier.size(20.dp).background(LocalImpoColors.current.unreadRed, androidx.compose.foundation.shape.CircleShape), contentAlignment = Alignment.Center) {
            Text("!", color = androidx.compose.ui.graphics.Color.White, fontSize = 14.sp, lineHeight = 14.sp, fontWeight = FontWeight.Bold, modifier = Modifier.clearAndSetSemantics { })
        }
        DropdownMenu(shown && LocalTabVisible.current, { shown = false }, containerColor = LocalImpoColors.current.raisedPaper) {
            Text(reason, style = MaterialTheme.typography.labelMedium, color = Muted, modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp).testTag("message.failed.reason"))
            if (retry != null) DropdownMenuItem(text = { Text(retryLabel, color = Ink) }, onClick = { shown = false; retry() },
                leadingIcon = { Icon(ImpoIcons.RefreshCw, null, Modifier.size(20.dp), tint = Ink) }, modifier = Modifier.testTag("message.retry.$clientId"))
            if (sendWithoutFile != null) DriveMenuItem(withoutFileLabel, ImpoIcons.Send, "message.withoutFile.$clientId") {
                shown = false
                sendWithoutFile()
            }
            if (dismiss != null) DriveMenuItem(deleteLabel, ImpoIcons.Trash2, "message.deleteFailed.$clientId", destructive = true) {
                shown = false
                confirm = true
            }
        }
    }
    if (confirm && dismiss != null && LocalTabVisible.current) AlertDialog(
        onDismissRequest = { confirm = false },
        title = { Text(stringResource(R.string.chat_parity_delete_unsent_confirm)) },
        text = { Text(stringResource(if (uncertain) R.string.chat_parity_delete_local_confirm else R.string.chat_parity_delete_unsent_body)) },
        confirmButton = { TextButton(onClick = { confirm = false; dismiss() }) { Text(deleteLabel) } },
        dismissButton = { TextButton(onClick = { confirm = false }) { Text(stringResource(R.string.common_cancel)) } },
    )
}

@Composable internal fun LocalOutgoingRow(row: ai.impo.client.OutgoingMessage, download: suspend (DeliveredFile) -> File,
    top: androidx.compose.ui.unit.Dp = 14.dp, dismiss: (() -> Unit)? = null, failureReason: String? = null, retry: () -> Unit) {
    val delivery = row.delivery
    OwnMessage(top = top) {
        val sticker = row.sticker
        if (sticker == null && row.addressedTo == ADDRESSED_TO_AGENT) AskImpoBadge()
        if (sticker != null) DeliveryMark(delivery, retry, dismiss, failureReason) { StickerView(sticker, delivery.text, StickerLayout.message, Modifier.testTag("conversation.sticker.${delivery.clientId}")) }
        else if (delivery.text.isNotEmpty()) DeliveryMark(delivery, retry, dismiss, failureReason) { messageQuote(delivery.text).let { (quote, words) -> UserBubble(words, leading = false, quote = quote) } }
        else if (row.files.isEmpty()) DeliveryMark(delivery, retry, dismiss, failureReason) { Text(appString(R.string.chat_voice_message_saved), style = MaterialTheme.typography.bodySmall, color = Ink) }
        if (row.files.isNotEmpty()) DeliveredFiles(row.files, download, alignEnd = true,
            firstMark = if (delivery.text.isEmpty()) ({ content -> DeliveryMark(delivery, retry, dismiss, failureReason, content = content) }) else null)
    }
}

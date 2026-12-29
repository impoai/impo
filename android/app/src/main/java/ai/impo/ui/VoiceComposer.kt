package ai.impo.ui

import ai.impo.nativebridge.*
import ai.impo.appString
import ai.impo.interfaceInteger
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import ai.impo.R
import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.input.pointer.AwaitPointerEventScope
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerId
import androidx.compose.ui.input.pointer.PointerInputChange
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.style.LineHeightStyle
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import ai.impo.client.MainChatMentions
import com.nomoat.voiceinput.MicrophoneCapture
import com.nomoat.voiceinput.ui.VoiceEnvironment
import com.nomoat.voiceinput.ui.VoiceInputConfig
import com.nomoat.voiceinput.ui.VoicePanelColors
import com.nomoat.voiceinput.ui.VoiceRecoveryBanner
import com.nomoat.voiceinput.ui.rememberVoiceInputController
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

@Composable internal fun VoiceComposer(
    value: String,
    onValueChange: (String) -> Unit,
    busy: Boolean,
    allowSend: Boolean,
    onSend: (String) -> Unit,
    onCancel: () -> Unit,
    prefix: String,
    sessionKey: Any?,
    voice: ComposerVoiceSetup?,
    onVoiceSend: (String) -> Boolean = { false },
    clips: ComposerClips? = null,
    isCurrent: () -> Boolean = { true },
    allowVoice: Boolean = true,
    voicePending: Boolean = false,
    voiceNotice: String? = null,
    inputTag: String = "$prefix.input",
    placeholder: String = stringResource(R.string.voice_composer_chat_or_hold_to_speak),
    assistantName: String = stringResource(R.string.app_name),
    maxLength: Int = 32768,
    showSendControl: Boolean = true,
    hasAttachments: Boolean = false,
    uploading: Boolean = false,
    uploadFailed: Boolean = false,
    uploadLabel: String? = null,
    voiceEnvironment: VoiceEnvironment? = null,
    focusRequest: Int = 0,
    clearOnSend: Boolean = true,
    leading: (@Composable () -> Unit)? = null,
    trailing: (@Composable () -> Unit)? = null,
    afterField: (@Composable () -> Unit)? = null,
    panel: (@Composable () -> Unit)? = null,
    voiceMode: Boolean? = null,
    onVoiceModeChange: (Boolean) -> Unit = {},
    onInputFocused: () -> Unit = {},
    ask: ComposerAsk? = null,
    onAskOnce: ((String) -> Unit)? = null,
    onMentionAnchor: ((Float?) -> Unit)? = null,
    onDraftCursor: ((Int?) -> Unit)? = null,
    requestedCursor: Int? = null,
    sendLabel: String? = null,
) {
    val context = LocalContext.current
    var inputFocused by remember { mutableStateOf(false) }
    var fieldLeft by remember { mutableFloatStateOf(0f) }
    var fieldLayout by remember { mutableStateOf<TextLayoutResult?>(null) }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val keyboard = LocalSoftwareKeyboardController.current
    val focusManager = LocalFocusManager.current
    val focus = remember { FocusRequester() }
    // A draft set from outside (a Feed quote, a reply quote) shows with the cursor at its end.
    val quoted = remember(value) { QuotedDraft(value) }
    val body = quoted.body
    var fieldValue by remember { mutableStateOf(TextFieldValue(body, TextRange(body.length))) }
    val shownField = if (fieldValue.text == body) fieldValue else TextFieldValue(body, TextRange(body.length))
    val latestCurrent by rememberUpdatedState(isCurrent)
    var focusedRequest by remember(sessionKey) { mutableIntStateOf(0) }
    VisibleLaunchedEffect(sessionKey, focusRequest) {
        if (focusRequest > focusedRequest && latestCurrent()) {
            focusedRequest = focusRequest
            requestedCursor?.let { cursor -> fieldValue = TextFieldValue(body, TextRange(cursor.coerceIn(0, body.length))) }
            runCatching { focus.requestFocus() }
            keyboard?.show()
        }
    }
    // Switching to text focuses the field once it is composed again.
    var typeRequest by remember { mutableIntStateOf(0) }
    var focusedTypeRequest by remember { mutableIntStateOf(0) }
    VisibleLaunchedEffect(typeRequest) { if (typeRequest > focusedTypeRequest) { focusedTypeRequest = typeRequest; runCatching { focus.requestFocus() }; keyboard?.show() } }
    val typing = prefix == "chat" && (inputFocused || focusRequest > focusedRequest)
    val voiceBar = showsVoiceBar(voiceMode, allowVoice, value) && !typing
    val draftCursor = shownField.selection.start.takeIf { inputFocused && !voiceBar && shownField.selection.collapsed }
    val reportDraftCursor by rememberUpdatedState(onDraftCursor)
    LaunchedEffect(draftCursor, onDraftCursor != null) { reportDraftCursor?.invoke(draftCursor) }
    val fieldInset = with(LocalDensity.current) { 6.dp.toPx() }
    val mentionAt = if (onMentionAnchor != null && draftCursor != null) MainChatMentions.queryAt(body, draftCursor)?.let { draftCursor - it.length - 1 } ?: -1 else -1
    val mentionX = fieldLayout?.takeIf { mentionAt in 0 until it.layoutInput.text.length }?.let { fieldLeft + fieldInset + it.getHorizontalPosition(mentionAt, true) }
    val reportMention by rememberUpdatedState(onMentionAnchor)
    LaunchedEffect(mentionX) { reportMention?.invoke(mentionX) }
    val latestValue by rememberUpdatedState(value)
    val latestCanRecord by rememberUpdatedState(voice != null && allowVoice && !voicePending && !uploading)
    val latestBusy by rememberUpdatedState(busy)
    val rootView = LocalView.current.rootView
    val latestAssistant by rememberUpdatedState(assistantName)
    val latestChange by rememberUpdatedState(onValueChange)
    val latestModeChange by rememberUpdatedState(onVoiceModeChange)
    val haptics = rememberHaptics()
    var notice by remember(sessionKey) { mutableStateOf<String?>(null) }
    var externalNoticeDismissed by remember(sessionKey, voiceNotice) { mutableStateOf(false) }
    val configuration = LocalConfiguration.current
    val languages = remember(configuration) { ComposerVoice.languages(configuration.locales.toLanguageTags().split(',')) }

    fun place(text: String) {
        val current = QuotedDraft(latestValue)
        val draft = ComposerVoice.draft(current.body, text)
        latestChange(current.withBody(draft))
        latestModeChange(false)
        typeRequest++
        notice = null
    }

    val tabVisible = LocalTabVisible.current
    val scope = rememberCoroutineScope()
    val hold = remember(sessionKey) { VoiceHold(scope) { notice = it } }
    val microphone = if (voiceEnvironment != null) voiceEnvironment.capture else remember(context) { MicrophoneCapture.factory(context) }
    val capture = remember(hold, microphone) { microphone?.let(hold.tape::tap) }
    val config = VoiceInputConfig(
        url = voice?.url.orEmpty(),
        languages = languages,
        target = voice?.target ?: prefix,
        onText = { text, info -> hold.delivered(text, info.stoppedBy) },
        token = voice?.token,
        surface = prefix,
        capture = capture,
        socket = voiceEnvironment?.socket ?: ComposerVoice.socket,
        // Tests that bring their own socket run without a standby socket.
        standbyAccount = voice?.account?.takeIf { voiceEnvironment == null && tabVisible },
    )
    val controller = key(sessionKey) { rememberVoiceInputController(config, ComposerVoice.strings, voiceEnvironment) }
    val dictation = remember(controller) { ControllerDictation(controller) }
    val holding by remember(hold) { hold.view.map { it.stage.covers }.distinctUntilChanged() }.collectAsStateWithLifecycle(false)
    val gate = remember(controller) {
        ComposerVoiceGate(blocked = {
            when {
                !latestCurrent() -> appString(R.string.voice_composer_this_conversation_changed_hold_again)
                !latestCanRecord || latestValue.isNotEmpty() -> appString(R.string.voice_composer_voice_input_is_no_longer)
                !lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED) -> appString(R.string.voice_composer_open_impo_to_use_voice)
                NativeBridge.recording.value.isRecording -> appString(R.string.voice_composer_rewind_is_using_the_microphone, latestAssistant)
                else -> null
            }
        }, beforeCapture = { ReplySpeech.stop() })
    }
    LaunchedEffect(controller, gate) {
        combine(controller.view, hold.tape.running) { _, _ -> }.collect { if (!controller.active && !hold.tape.running.value) gate.close() }
    }
    DisposableEffect(gate) { onDispose { gate.close() } }
    val echo by NativeBridge.recording.collectAsStateWithLifecycle()
    var permissionPending by remember(sessionKey) { mutableStateOf(false) }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        context.noteDevicePermission(Manifest.permission.RECORD_AUDIO)
        if (permissionPending) {
            permissionPending = false
            notice = if (granted) appString(R.string.voice_composer_youre_all_set_hold_the) else appString(R.string.voice_composer_allow_microphone_access_in_android)
        }
    }
    VisibleLaunchedEffect(hold, echo.isRecording, value, allowVoice, voicePending) {
        if (hold.view.value.stage == HoldStage.Holding && (echo.isRecording || value.isNotEmpty() || !allowVoice || voicePending)) {
            hold.interrupted()
            if (echo.isRecording) notice = appString(R.string.voice_composer_rewind_is_using_the_microphone, assistantName)
        }
    }
    LaunchedEffect(hold, tabVisible) { if (!tabVisible) hold.leave() }
    DisposableEffect(hold) { onDispose { hold.leave() } }
    var surface by remember { mutableStateOf<LayoutCoordinates?>(null) }
    fun begin(fromField: Boolean): Boolean {
        if (!latestCurrent() || !latestCanRecord || latestValue.isNotEmpty() || hold.view.value.stage.covers) return false
        focusManager.clearFocus(); keyboard?.hide()
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            if (!permissionPending) {
                permissionPending = true
                permission.launch(Manifest.permission.RECORD_AUDIO)
            }
            return false
        }
        val clip = clips?.takeIf { it.holds && !fromField }?.let { it.capture() ?: return false }
        gate.open()?.let { notice = it; return false }
        notice = null
        return hold.begin(HoldTarget(dictation, isCurrent, onVoiceSend, ::place, clip, inserts = fromField, frame = surface?.onScreen())).also { if (!it) gate.close() }
    }
    fun submit(send: (String) -> Unit = onSend) {
        if ((value.isNotBlank() || hasAttachments) && value.length <= maxLength && allowSend && isCurrent()) { haptics.action(); send(value.trim()); if (clearOnSend) onValueChange("") }
    }
    val holdEnabled = value.isEmpty() && allowVoice && !voicePending && !uploading && voice != null
    val beginCurrent by rememberUpdatedState { fromField: Boolean -> begin(fromField) }
    val tapCurrent by rememberUpdatedState { if (!voiceBar) { runCatching { focus.requestFocus() }; keyboard?.show() } }
    val latestVoiceBar by rememberUpdatedState(voiceBar)
    var coordinates by remember { mutableStateOf<LayoutCoordinates?>(null) }
    var rowBounds by remember { mutableStateOf<Rect?>(null) }
    var barBounds by remember { mutableStateOf<Rect?>(null) }
    var leadingBounds by remember { mutableStateOf<Rect?>(null) }
    var trailingBounds by remember { mutableStateOf<Rect?>(null) }
    var agentBounds by remember(ask != null) { mutableStateOf<Rect?>(null) }
    var afterFieldBounds by remember { mutableStateOf<Rect?>(null) }
    var toggleBounds by remember { mutableStateOf<Rect?>(null) }
    var micBounds by remember { mutableStateOf<Rect?>(null) }
    var cancelReplyBounds by remember { mutableStateOf<Rect?>(null) }
    var sendBounds by remember { mutableStateOf<Rect?>(null) }
    var fit by remember { mutableStateOf(ComposerFit.All) }
    val latestFit by rememberUpdatedState(fit)
    val movementSlop = with(LocalDensity.current) { 12.dp.toPx() }
    val press = if (!holdEnabled && !holding) Modifier else Modifier.pointerInput(hold, movementSlop) {
        fun window(position: Offset) = coordinates?.takeIf { it.isAttached }?.localToWindow(position) ?: position
        suspend fun AwaitPointerEventScope.record(id: PointerId, start: Offset, fromField: Boolean) {
            if (!beginCurrent(fromField)) return
            haptics.press()
            followHold(hold, id, haptics) {
                val at = window(it.position)
                HoldRules.zone(at.x / density, at.y / density, start.y / density, rootView.width / density, rootView.height / density)
            }
        }
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
            val start = window(down.position)
            val lane = if (latestVoiceBar) barBounds?.let { start.x in it.left..it.right } else rowBounds?.let { start.y in it.top..it.bottom }
            if (lane == false) return@awaitEachGesture
            // A running reply remains independently cancellable, including during a voice hold.
            if ((latestFit.leading && leadingBounds?.contains(start) == true) || trailingBounds?.contains(start) == true || (latestFit.agent && agentBounds?.contains(start) == true) || (afterField != null && latestFit.afterField && afterFieldBounds?.contains(start) == true) || toggleBounds?.contains(start) == true || sendBounds?.contains(start) == true || (latestBusy && cancelReplyBounds?.contains(start) == true)) return@awaitEachGesture
            down.consume()
            if (hold.view.value.stage.covers) return@awaitEachGesture
            if (latestVoiceBar || micBounds?.contains(start) == true) {
                record(down.id, start, fromField = false)
                return@awaitEachGesture
            }
            var released = false
            var movedBeforeHold = false
            var cancelled = false
            val quick = withTimeoutOrNull(350L) {
                while (true) {
                    val event = awaitPointerEvent(PointerEventPass.Initial)
                    val change = event.changes.firstOrNull { it.id == down.id }
                    if (change == null || event.changes.count { it.pressed } > 1) { cancelled = true; return@withTimeoutOrNull true }
                    if ((window(change.position) - start).getDistance() > movementSlop) movedBeforeHold = true
                    change.consume()
                    if (!change.pressed) { released = true; return@withTimeoutOrNull true }
                    if (movedBeforeHold) return@withTimeoutOrNull true
                }
                @Suppress("UNREACHABLE_CODE") false
            }
            if (quick == true) {
                if (released && !movedBeforeHold && !cancelled) tapCurrent()
            } else record(down.id, start, fromField = true)
        }
    }
    val colors = LocalImpoColors.current
    val voiceColors = colors.voice
    val panelColors = VoicePanelColors(
        background = RaisedPaper, content = Ink, muted = Muted, border = Border,
        accent = voiceColors.blue, danger = voiceColors.cancel, onDanger = voiceColors.onCancel,
    )
    val agentButton: @Composable (ComposerAsk, Modifier) -> Unit = { switch, modifier ->
        SummonControl(switch, enabled = !voicePending, modifier = modifier.testTag("$prefix.agent"))
    }
    val chatEm = with(LocalDensity.current) { ChatTextSp.sp.toDp().value }
    val chatLine = with(LocalDensity.current) { ChatLineSp.sp.toDp() }
    val lineInset = maxOf((44.dp - chatLine) / 2, 0.dp)
    val lineLift = with(LocalDensity.current) { maxOf((chatLine - 44.dp) / 2, 0.dp).roundToPx() }
    val lastLine = remember(lineLift) { object : Alignment.Vertical { override fun align(size: Int, space: Int) = maxOf(space - size - lineLift, 0) } }
    val fieldText = remember { ChatText.copy(lineHeightStyle = LineHeightStyle(LineHeightStyle.Alignment.Center, LineHeightStyle.Trim.None)) }
    Column(Modifier.fillMaxWidth().imePadding().frostedBackground(24.dp)) {
        val over = value.length - maxLength
        if (over > 0) ComposerNoticeCard(pluralStringResource(R.plurals.composer_over_limit, over, interfaceInteger(over)), Modifier.testTag("$prefix.overLimit"))
        // iOS composer notices: a paper card with a 12sp muted line, 16dp corners, above the input.
        (notice ?: voiceNotice?.takeUnless { externalNoticeDismissed })?.let {
            ComposerNoticeCard(it, Modifier.testTag("$prefix.voice.notice"), dismiss = {
                if (notice != null) notice = null else externalNoticeDismissed = true
            })
        }
        if (voice != null && !holding) VoiceRecoveryBanner(voice.target, voice.url, { text, _ -> check(latestCurrent()) { ComposerVoice.CHANGED }; place(text) },
            Modifier.padding(horizontal = 18.dp, vertical = 5.dp).testTag("$prefix.voice.recovery"), token = voice.token,
            store = voiceEnvironment?.store, socket = voiceEnvironment?.socket ?: ComposerVoice.socket, strings = ComposerVoice.strings, colors = panelColors,
            exclude = dictation.spent, refreshKey = holding)
        if (tabVisible) VoiceHoldOverlay(hold, prefix)
        val agentStyle = ask?.agentStyle == true
        val speaks = agentStyle && voiceBar
        val tool = if (speaks) colors.onForest.copy(alpha = .9f) else colors.icon
        val pressed by animateFloatAsState(if (speaks && holding && motionEnabled()) .98f else 1f, tween(120), label = "$prefix.hold")
        val showsIntro = ask?.acknowledgeIntro != null && !inputFocused && !holding
        Column(Modifier.fillMaxWidth().padding(start = 18.dp, end = 18.dp, top = 8.dp, bottom = 14.dp).onGloballyPositioned { surface = it }
            .graphicsLayer { scaleX = pressed; scaleY = pressed }
            .then(if (speaks) Modifier.impoForest(colors) else Modifier.impoGlass(colors, RoundedCornerShape(24.dp)))
            .then(if (agentStyle && !speaks) Modifier.background(colors.accentMuted.copy(alpha = .7f), RoundedCornerShape(24.dp))
                .border(1.5.dp, colors.forest.copy(alpha = .55f), RoundedCornerShape(24.dp)) else Modifier)
            .padding(horizontal = 8.dp).testTag("$prefix.composer")) {
        val headed = quoted.quote != null || showsIntro
        if (headed) Spacer(Modifier.height(8.dp))
        if (quoted.quote != null) ComposerQuote(quoted.quote, prefix) { onValueChange(body) }
        ask?.acknowledgeIntro?.let { gotIt -> if (showsIntro) GroupAgentIntroCard(gotIt, Modifier.padding(bottom = 6.dp)) }
        BoxWithConstraints(Modifier.fillMaxWidth()) {
        val rowFit = ComposerFit.of(maxWidth.value, chatEm, leading != null, afterField != null, ask != null, trailing != null)
        SideEffect { if (fit != rowFit) fit = rowFit }
        Row(Modifier.fillMaxWidth().onGloballyPositioned { coordinates = it }
            .then(press).semantics {
                if (holdEnabled && !holding) customActions = listOf(CustomAccessibilityAction(appString(R.string.voice_composer_start_voice_input)) { begin(!voiceBar) })
            }.padding(top = if (headed) 0.dp else 8.dp, bottom = 8.dp).onGloballyPositioned { rowBounds = it.boundsInWindow() }, verticalAlignment = if (voiceBar) Alignment.CenterVertically else lastLine, horizontalArrangement = Arrangement.spacedBy(3.dp)) {
            if (ask != null && rowFit.agent) agentButton(ask, Modifier.onGloballyPositioned { agentBounds = it.boundsInWindow() })
            if (leading != null && rowFit.leading) Box(Modifier.onGloballyPositioned { leadingBounds = it.boundsInWindow() }) { leading() }
            if (voiceBar) Box(Modifier.weight(1f).heightIn(min = 44.dp).onGloballyPositioned { barBounds = it.boundsInWindow() }.semantics(mergeDescendants = true) {
                role = androidx.compose.ui.semantics.Role.Button
                if (holdEnabled && !holding) onClick(appString(R.string.voice_composer_start_voice_input)) { begin(false) } else disabled()
            }.testTag("$prefix.holdToTalk").padding(horizontal = 6.dp), contentAlignment = Alignment.Center) {
                val prompt = if (agentStyle) appString(R.string.voice_composer_hold_to_ask_1_s) else appString(R.string.voice_composer_hold_to_talk)
                val label = when {
                    holding -> stringResource(R.string.voice_composer_listening)
                    uploadLabel != null -> uploadLabel
                    uploadFailed -> stringResource(R.string.attachment_picker_upload_failed)
                    uploading -> stringResource(R.string.common_uploading)
                    else -> prompt
                }
                HoldBarText(label, if (agentStyle) colors.onForest else if (holding) voiceColors.blue else if (uploading) ChatTertiary else Ink)
            } else BasicTextField(shownField, { next ->
                if (!draftHolds(next.text, body)) { notice = appString(R.string.composer_text_too_large); return@BasicTextField }
                fieldValue = next
                onValueChange(quoted.withBody(next.text))
            }, readOnly = holding,
                modifier = Modifier.weight(1f).padding(end = 6.dp).onGloballyPositioned { fieldLeft = it.positionInWindow().x }.focusRequester(focus).onFocusChanged { inputFocused = it.isFocused; if (it.isFocused) onInputFocused() }.testTag(inputTag), maxLines = 6,
                onTextLayout = { fieldLayout = it },
                textStyle = fieldText.copy(color = Ink), cursorBrush = SolidColor(colors.forest),
                decorationBox = { field ->
                    Box(Modifier.heightIn(min = 44.dp).padding(horizontal = 6.dp, vertical = lineInset), contentAlignment = Alignment.CenterStart) {
                        if (body.isEmpty()) Text(if (holding) stringResource(R.string.voice_composer_listening) else ask?.let { stringResource(it.placeholder) } ?: placeholder, style = fieldText,
                            color = if (holding) voiceColors.blue else if (agentStyle) colors.forest else ChatTertiary, maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                        field()
                    }
                },
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send), keyboardActions = KeyboardActions(onSend = { submit() }))
            if (afterField != null && rowFit.afterField) Box(Modifier.onGloballyPositioned { afterFieldBounds = it.boundsInWindow() }) { afterField() }
            val control = composerControl(voiceMode, value.isNotBlank() || hasAttachments, allowVoice, holdEnabled, showSendControl, busy)
            if (showsReplyCancel(busy, value, hasAttachments) && !holding) IconButton(onClick = { haptics.action(); onCancel() },
                modifier = Modifier.size(44.dp).onGloballyPositioned { cancelReplyBounds = it.boundsInWindow() }.testTag("$prefix.cancel")) {
                Icon(ImpoIcons.Square, stringResource(R.string.voice_composer_cancel_reply), Modifier.size(17.dp), tint = tool)
            } else if (control == ComposerControl.InputMode) IconButton(onClick = {
                if (voiceBar) {
                    onVoiceModeChange(false)
                    typeRequest++
                } else {
                    focusManager.clearFocus()
                    keyboard?.hide()
                    onVoiceModeChange(true)
                }
            }, modifier = Modifier.size(44.dp).onGloballyPositioned { toggleBounds = it.boundsInWindow() }.testTag("$prefix.inputMode"),
                colors = IconButtonDefaults.iconButtonColors(containerColor = if (speaks) colors.onForest.copy(alpha = .12f) else Sage, contentColor = if (speaks) colors.onForest else colors.iconStrong)) {
                // iOS mode control: a sage circle showing the mode a tap switches to.
                Icon(if (voiceBar) ImpoIcons.Keyboard else ImpoIcons.AudioLines, if (voiceBar) stringResource(R.string.voice_composer_use_keyboard) else stringResource(R.string.voice_composer_use_voice), Modifier.size(20.dp))
            } else if (control == ComposerControl.Mic) Surface(Modifier.size(44.dp).onGloballyPositioned { micBounds = it.boundsInWindow() }.testTag("$prefix.voice"), shape = CircleShape, color = Sage, contentColor = colors.iconStrong) {
                Box(contentAlignment = Alignment.Center) { Icon(ImpoIcons.Mic, stringResource(R.string.voice_composer_hold_to_talk), Modifier.size(20.dp)) }
            } else if (control == ComposerControl.Send) SendButton(enabled = (value.isNotBlank() || hasAttachments) && value.length <= maxLength && allowSend,
                label = sendLabel ?: stringResource(R.string.voice_composer_send_message),
                onSend = { submit() }, onAskOnce = onAskOnce?.let { once -> { submit(once) } },
                modifier = Modifier.onGloballyPositioned { sendBounds = it.boundsInWindow() }.testTag("$prefix.send"))
            if (trailing != null) CompositionLocalProvider(LocalContentColor provides tool) { Box(Modifier.onGloballyPositioned { trailingBounds = it.boundsInWindow() }) { trailing() } }
        }
        }
        }
        if (panel != null && !holding) {
            val foldedSticker = afterField != null && !fit.afterField
            val foldedAgent = ask != null && !fit.agent
            if (foldedSticker || foldedAgent) Row(Modifier.fillMaxWidth().padding(start = 22.dp, end = 22.dp, bottom = 8.dp).testTag("$prefix.folded"),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (foldedSticker) afterField?.invoke()
                if (foldedAgent && ask != null) agentButton(ask, Modifier)
            }
            panel()
        }
    }
}

internal suspend fun AwaitPointerEventScope.followHold(hold: VoiceHold, id: PointerId, haptics: Haptics, zone: (PointerInputChange) -> HoldZone) {
    var ended = false
    try {
        while (!ended) {
            val change = awaitPointerEvent(PointerEventPass.Initial).changes.firstOrNull { it.id == id } ?: continue
            val clean = change.pressed || !change.isConsumed
            change.consume()
            if (clean && hold.move(zone(change))) haptics.tap()
            if (change.pressed) continue
            ended = true
            if (clean) { haptics.action(); hold.release() } else hold.interrupted()
        }
    } finally {
        if (!ended) hold.interrupted()
    }
}

@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable private fun SendButton(enabled: Boolean, label: String, onSend: () -> Unit, onAskOnce: (() -> Unit)?, modifier: Modifier = Modifier) {
    val colors = IconButtonDefaults.filledIconButtonColors()
    val askLabel = stringResource(R.string.chat_ask_impo_once)
    Box(modifier.size(44.dp).clip(CircleShape).background(if (enabled) colors.containerColor else colors.disabledContainerColor)
        .combinedClickable(enabled = enabled, role = androidx.compose.ui.semantics.Role.Button, onClickLabel = label,
            onLongClickLabel = if (onAskOnce != null) askLabel else null, onLongClick = onAskOnce, onClick = onSend)
        .semantics { contentDescription = label }, contentAlignment = Alignment.Center) {
        Icon(ImpoIcons.ArrowUp, null, Modifier.size(20.dp), tint = if (enabled) colors.contentColor else colors.disabledContentColor)
    }
}

internal const val DRAFT_TEXT_LIMIT = 100_000
internal fun draftHolds(next: String, current: String): Boolean = next.length <= DRAFT_TEXT_LIMIT || next.length < current.length

/** In voice mode the field is a Hold to talk bar until there is text; attachments keep it (docs/composer.md). */
internal fun showsVoiceBar(voiceMode: Boolean?, allowVoice: Boolean, value: String) =
    voiceMode == true && allowVoice && value.isEmpty()

/** The control after the field when no voice input is running. */
internal enum class ComposerControl { InputMode, Mic, Send, None }

/**
 * A draft shows Send; an empty composer with a toggle ([voiceMode] not null) shows the text/voice
 * toggle; without one it keeps the hold-to-talk microphone, or a disabled Send while idle.
 */
internal fun composerControl(voiceMode: Boolean?, hasDraft: Boolean, allowVoice: Boolean, holdEnabled: Boolean, showSend: Boolean, busy: Boolean): ComposerControl = when {
    voiceMode != null && !hasDraft -> if (allowVoice) ComposerControl.InputMode else ComposerControl.None
    voiceMode == null && holdEnabled && !hasDraft -> ComposerControl.Mic
    showSend && (hasDraft || (voiceMode == null && !busy)) -> ComposerControl.Send
    else -> ComposerControl.None
}

/** iOS ComposerNotice: a paper card, 16dp corners and a hairline, holding a 12sp muted line and an optional action. */
@Composable internal fun ComposerNoticeCard(text: String, modifier: Modifier = Modifier, action: Pair<String, () -> Unit>? = null, actionTag: String? = null, dismiss: (() -> Unit)? = null,
    inset: Dp = 18.dp) {
    BoxWithConstraints(modifier.fillMaxWidth().padding(horizontal = inset, vertical = 5.dp)) {
    val actionMax = maxWidth * NOTICE_ACTION_SHARE
    Row(Modifier.fillMaxWidth().heightIn(min = 44.dp).clip(RoundedCornerShape(16.dp)).background(RaisedPaper)
        .border(1.dp, Border, RoundedCornerShape(16.dp)).padding(start = 14.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(text, style = MaterialTheme.typography.labelMedium, color = Muted, modifier = Modifier.weight(1f).padding(vertical = 8.dp))
        action?.let { (label, run) -> TextButton(onClick = run, modifier = Modifier.widthIn(max = actionMax).heightIn(min = 44.dp).then(if (actionTag != null) Modifier.testTag(actionTag) else Modifier),
            colors = ButtonDefaults.textButtonColors(contentColor = Ink)) { Text(label, style = MaterialTheme.typography.labelMedium.copy(fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold), textAlign = androidx.compose.ui.text.style.TextAlign.Center) } }
        if (dismiss != null) IconButton(onClick = dismiss, modifier = Modifier.size(44.dp).testTag("composer.voice.notice.close")) {
            Icon(ImpoIcons.X, stringResource(R.string.common_dismiss), Modifier.size(16.dp), tint = QuietIcon)
        }
    }
    }
}

/** Inline bold survives the compact, two-line quote preview. Block marks are stripped by QuotedDraft. */
@Composable private fun ComposerQuote(quote: String, prefix: String, remove: () -> Unit) {
    val preview = QuotedDraft.preview(quote)
    val styled = androidx.compose.ui.text.buildAnnotatedString {
        var start = 0
        Regex("\\*\\*(.+?)\\*\\*").findAll(preview).forEach { match ->
            append(preview.substring(start, match.range.first))
            pushStyle(androidx.compose.ui.text.SpanStyle(fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold))
            append(match.groupValues[1]); pop(); start = match.range.last + 1
        }
        append(preview.substring(start))
    }
    Row(Modifier.fillMaxWidth().padding(start = 10.dp, bottom = 4.dp).testTag("$prefix.quote"), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.width(3.dp).height(30.dp).background(Forest, RoundedCornerShape(2.dp)))
        Text(styled, Modifier.weight(1f).padding(horizontal = 10.dp), maxLines = 2, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
            style = MaterialTheme.typography.bodySmall, color = Muted)
        IconButton(onClick = remove, modifier = Modifier.size(48.dp).testTag("$prefix.quote.remove")) { Icon(ImpoIcons.X, stringResource(R.string.voice_composer_remove_quote), Modifier.size(16.dp), tint = QuietIcon) }
    }
}

@Composable internal fun Modifier.closesComposerOnTap(close: () -> Unit): Modifier {
    val focusManager = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    val latestClose by rememberUpdatedState(close)
    return pointerInput(Unit) {
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
            var tap = true
            while (true) {
                val change = awaitPointerEvent(PointerEventPass.Initial).changes.firstOrNull { it.id == down.id } ?: break
                if ((change.position - down.position).getDistance() > viewConfiguration.touchSlop) tap = false
                if (change.uptimeMillis - down.uptimeMillis >= viewConfiguration.longPressTimeoutMillis) tap = false
                if (!change.pressed) break
            }
            if (tap) { focusManager.clearFocus(); keyboard?.hide(); latestClose() }
        }
    }
}

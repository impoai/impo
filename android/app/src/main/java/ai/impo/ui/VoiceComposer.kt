package ai.impo.ui

import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.core.view.HapticFeedbackConstantsCompat
import androidx.core.view.ViewCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import ai.impo.client.MainChatMentions
import ai.impo.nativebridge.*
import com.nomoat.voiceinput.VoiceMode
import com.nomoat.voiceinput.VoiceStop
import com.nomoat.voiceinput.ui.VoiceEnvironment
import com.nomoat.voiceinput.ui.VoiceInputConfig
import com.nomoat.voiceinput.ui.VoiceLivePanel
import com.nomoat.voiceinput.ui.VoicePanelColors
import com.nomoat.voiceinput.ui.VoiceRecoveryBanner
import com.nomoat.voiceinput.ui.VoiceTextInfo
import com.nomoat.voiceinput.ui.awaitVoiceRelease
import com.nomoat.voiceinput.ui.rememberVoiceInputController
import com.nomoat.voiceinput.ui.trackVoicePress
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

@Composable fun VoiceComposer(
    value: String,
    onValueChange: (String) -> Unit,
    busy: Boolean,
    allowSend: Boolean,
    onSend: (String) -> Unit,
    onCancel: () -> Unit,
    prefix: String,
    sessionKey: Any?,
    voice: ComposerVoiceSetup?,
    onVoiceSend: suspend (String, VoiceTextInfo) -> Boolean = { _, _ -> false },
    isCurrent: () -> Boolean = { true },
    allowVoice: Boolean = true,
    voicePending: Boolean = false,
    voiceNotice: String? = null,
    inputTag: String = "$prefix.input",
    placeholder: String = "Chat or Hold to Speak",
    assistantName: String = "Impo",
    maxLength: Int = 32768,
    showSendControl: Boolean = true,
    hasAttachments: Boolean = false,
    uploading: Boolean = false,
    voiceEnvironment: VoiceEnvironment? = null,
    focusRequest: Int = 0,
    clearOnSend: Boolean = true,
    leading: (@Composable () -> Unit)? = null,
    trailing: (@Composable () -> Unit)? = null,
    panel: (@Composable () -> Unit)? = null,
    voiceMode: Boolean? = null,
    onVoiceModeChange: (Boolean) -> Unit = {},
    onInputFocused: () -> Unit = {},
    agentMentionName: String? = null,
    voiceToAgent: Boolean = false,
    onVoiceAgentChange: (Boolean) -> Unit = {},
    onMentionAnchor: ((Float?) -> Unit)? = null,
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
    val latestCurrent by rememberUpdatedState(isCurrent)
    var focusedRequest by remember(sessionKey) { mutableIntStateOf(0) }
    VisibleLaunchedEffect(sessionKey, focusRequest) {
        if (focusRequest > focusedRequest && latestCurrent()) { focusedRequest = focusRequest; runCatching { focus.requestFocus() }; keyboard?.show() }
    }
    // Switching to text focuses the field once it is composed again.
    var typeRequest by remember { mutableIntStateOf(0) }
    var focusedTypeRequest by remember { mutableIntStateOf(0) }
    VisibleLaunchedEffect(typeRequest) { if (typeRequest > focusedTypeRequest) { focusedTypeRequest = typeRequest; runCatching { focus.requestFocus() }; keyboard?.show() } }
    val voiceBar = showsVoiceBar(voiceMode, allowVoice, value)
    val fieldInset = with(LocalDensity.current) { 6.dp.toPx() }
    val mentionAt = if (onMentionAnchor != null && !voiceBar && MainChatMentions.query(body) != null) body.lastIndexOf('@') else -1
    val mentionX = fieldLayout?.takeIf { mentionAt in 0 until it.layoutInput.text.length }?.let { fieldLeft + fieldInset + it.getHorizontalPosition(mentionAt, true) }
    val reportMention by rememberUpdatedState(onMentionAnchor)
    LaunchedEffect(mentionX) { reportMention?.invoke(mentionX) }
    val latestValue by rememberUpdatedState(value)
    val latestCanRecord by rememberUpdatedState(voice != null && allowVoice && !voicePending && !uploading)
    val latestBusy by rememberUpdatedState(busy)
    val latestHapticView by rememberUpdatedState(LocalView.current)
    val latestAssistant by rememberUpdatedState(assistantName)
    val latestChange by rememberUpdatedState(onValueChange)
    val latestModeChange by rememberUpdatedState(onVoiceModeChange)
    val latestVoiceSend by rememberUpdatedState(onVoiceSend)
    val latestAgent by rememberUpdatedState(agentMentionName?.takeIf { voiceToAgent })
    val latestAgentChange by rememberUpdatedState(onVoiceAgentChange)
    val latestMaxLength by rememberUpdatedState(maxLength)
    val haptics = rememberHaptics()
    var notice by remember(sessionKey) { mutableStateOf<String?>(null) }
    var fieldSession by remember(sessionKey) { mutableStateOf<String?>(null) }
    val configuration = LocalConfiguration.current
    val languages = remember(configuration) { ComposerVoice.languages(configuration.locales.toLanguageTags().split(',')) }

    suspend fun deliverVoice(text: String, info: VoiceTextInfo) {
        if (!latestCurrent()) throw IllegalStateException(ComposerVoice.CHANGED)
        if (ComposerVoice.sends(info, fieldSession) && latestVoiceSend(text, info)) return
        val current = QuotedDraft(latestValue)
        val agent = latestAgent?.takeIf { !MainChatMentions.mentionsAgent(current.body) }
        val draft = ComposerVoice.draft(current.body, ComposerVoice.addressed(text, agent))
        latestChange(current.withBody(draft))
        if (latestAgent != null) latestAgentChange(false)
        latestModeChange(false)
        typeRequest++
        notice = if (current.prefix.length + draft.length > latestMaxLength) "Shorten this draft to $latestMaxLength characters before sending." else null
    }

    val config = VoiceInputConfig(
        url = voice?.url.orEmpty(),
        languages = languages,
        target = voice?.target ?: prefix,
        onText = { text, info -> deliverVoice(text, info) },
        token = voice?.token,
        surface = prefix,
        // Tests that bring their own socket run without a standby socket.
        standbyAccount = voice?.account?.takeIf { voiceEnvironment == null },
    )
    val controller = key(sessionKey) { rememberVoiceInputController(config, ComposerVoice.strings, voiceEnvironment) }
    val voiceActive by remember(controller) { controller.view.map { it.active }.distinctUntilChanged() }.collectAsStateWithLifecycle(false)
    val voiceOpen by remember(controller) { controller.view.map { it.open }.distinctUntilChanged() }.collectAsStateWithLifecycle(false)
    val gate = remember(controller) {
        ComposerVoiceGate(blocked = {
            when {
                !latestCurrent() -> "This conversation changed. Hold again to talk."
                !latestCanRecord || latestValue.isNotEmpty() -> "Voice input is no longer available for this draft."
                !lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED) -> "Open Impo to use voice input."
                NativeBridge.recording.value.isRecording -> "Rewind is using the microphone. Stop Rewind to talk to $latestAssistant."
                else -> null
            }
        }, beforeCapture = { ReplySpeech.stop() })
    }
    LaunchedEffect(controller, gate) { controller.view.collect { if (!it.active) gate.close() } }
    DisposableEffect(gate) { onDispose { gate.close() } }
    val echo by NativeBridge.recording.collectAsStateWithLifecycle()
    var permissionPending by remember(sessionKey) { mutableStateOf(false) }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (permissionPending) {
            permissionPending = false
            notice = if (granted) "You're all set. Hold the input field again to talk." else "Allow Microphone access in Android settings to talk to Impo."
        }
    }
    VisibleLaunchedEffect(controller, echo.isRecording, value, allowVoice, voicePending) {
        if (controller.active && (echo.isRecording || value.isNotEmpty() || !allowVoice || voicePending)) {
            controller.finish(VoiceStop.Interrupted)
            if (echo.isRecording) notice = "Rewind is using the microphone. Stop Rewind to talk to $assistantName."
        }
    }
    BackHandler(voiceOpen) { if (controller.active) controller.finish(VoiceStop.Interrupted) else controller.close() }
    fun begin(mode: VoiceMode, fromField: Boolean): Boolean {
        if (!latestCurrent() || !latestCanRecord || latestValue.isNotEmpty() || controller.active) return false
        focusManager.clearFocus(); keyboard?.hide()
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            if (!permissionPending) {
                permissionPending = true
                permission.launch(Manifest.permission.RECORD_AUDIO)
            }
            return false
        }
        gate.open()?.let { notice = it; return false }
        notice = null
        val before = controller.session
        val started = controller.begin(mode) ?: return false
        if (started !== before) fieldSession = if (fromField) started.id else null
        return true
    }
    fun submit() {
        if ((value.isNotBlank() || hasAttachments) && value.length <= maxLength && allowSend && isCurrent()) { haptics.action(); onSend(value.trim()); if (clearOnSend) onValueChange("") }
    }
    fun mentionAgent(name: String) {
        val draft = MainChatMentions.appendAgent(body, name)
        fieldValue = TextFieldValue(draft, TextRange(draft.length))
        onValueChange(quoted.withBody(draft))
        onVoiceAgentChange(false)
    }
    val holdEnabled = value.isEmpty() && allowVoice && !voicePending && !uploading && voice != null
    val beginCurrent by rememberUpdatedState { mode: VoiceMode, fromField: Boolean -> begin(mode, fromField) }
    val tapCurrent by rememberUpdatedState { if (!voiceBar) { runCatching { focus.requestFocus() }; keyboard?.show() } }
    val latestVoiceBar by rememberUpdatedState(voiceBar)
    var coordinates by remember { mutableStateOf<LayoutCoordinates?>(null) }
    var leadingBounds by remember { mutableStateOf<Rect?>(null) }
    var trailingBounds by remember { mutableStateOf<Rect?>(null) }
    var agentBounds by remember(agentMentionName) { mutableStateOf<Rect?>(null) }
    var toggleBounds by remember { mutableStateOf<Rect?>(null) }
    var micBounds by remember { mutableStateOf<Rect?>(null) }
    var cancelVoiceBounds by remember { mutableStateOf<Rect?>(null) }
    var cancelReplyBounds by remember { mutableStateOf<Rect?>(null) }
    var sendBounds by remember { mutableStateOf<Rect?>(null) }
    val movementSlop = with(LocalDensity.current) { 12.dp.toPx() }
    val hold = if (!holdEnabled && !voiceActive) Modifier else Modifier.pointerInput(controller, movementSlop) {
        fun window(position: Offset) = coordinates?.takeIf { it.isAttached }?.localToWindow(position) ?: position
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
            val start = window(down.position)
            val active = controller.view.value
            // A running reply remains independently cancellable, including during a voice hold.
            if (leadingBounds?.contains(start) == true || trailingBounds?.contains(start) == true || agentBounds?.contains(start) == true || toggleBounds?.contains(start) == true || sendBounds?.contains(start) == true || (latestBusy && cancelReplyBounds?.contains(start) == true) ||
                (active.active && cancelVoiceBounds?.contains(start) == true)) return@awaitEachGesture
            down.consume()
            if (active.active) {
                if (awaitVoiceRelease(down.id, PointerEventPass.Initial) && active.state?.mode == VoiceMode.HandsFree) {
                    controller.finish()
                    ViewCompat.performHapticFeedback(latestHapticView, HapticFeedbackConstantsCompat.CONFIRM)
                }
                return@awaitEachGesture
            }
            if (latestVoiceBar || micBounds?.contains(start) == true) {
                if (beginCurrent(VoiceMode.Undecided, false)) trackVoicePress(controller, down, latestHapticView, pass = PointerEventPass.Initial) { window(it.position) }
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
            } else if (beginCurrent(VoiceMode.Hold, true)) {
                trackVoicePress(controller, down, latestHapticView, hold = true, pass = PointerEventPass.Initial) { window(it.position) }
            }
        }
    }
    val colors = LocalImpoColors.current
    val voiceColors = colors.voice
    val panelColors = VoicePanelColors(
        background = RaisedPaper, content = Ink, muted = Muted, border = Border,
        accent = voiceColors.blue, danger = voiceColors.cancel, onDanger = voiceColors.onCancel,
    )
    Column(Modifier.fillMaxWidth().imePadding().frostedBackground(24.dp)) {
        // iOS composer notices: a paper card with a 12sp muted line, 16dp corners, above the input.
        (notice ?: voiceNotice)?.let { ComposerNoticeCard(it, Modifier.testTag("$prefix.voice.notice")) }
        if (voice != null && !voiceOpen) VoiceRecoveryBanner(voice.target, voice.url, { text, info -> deliverVoice(text, info) },
            Modifier.padding(horizontal = 18.dp, vertical = 5.dp).testTag("$prefix.voice.recovery"), token = voice.token,
            store = voiceEnvironment?.store, socket = voiceEnvironment?.socket, strings = ComposerVoice.strings, colors = panelColors,
            exclude = controller.session?.id, refreshKey = voiceOpen)
        if (voiceOpen) VoiceLivePanel(controller, Modifier.align(Alignment.CenterHorizontally).padding(horizontal = 18.dp, vertical = 5.dp).testTag("$prefix.voice.panel"),
            ComposerVoice.panelStrings(fieldSession != null), panelColors)
        Column(Modifier.fillMaxWidth().padding(start = 18.dp, end = 18.dp, top = 8.dp, bottom = 14.dp)
            .impoGlass(colors, RoundedCornerShape(24.dp))
            .padding(8.dp).testTag("$prefix.composer")) {
        if (quoted.quote != null && !voiceActive) ComposerQuote(quoted.quote, prefix) { onValueChange(body) }
        Row(Modifier.fillMaxWidth().onGloballyPositioned { coordinates = it }
            .then(hold).semantics {
                customActions = if (voiceActive) listOf(
                    CustomAccessibilityAction("Finish voice input") { controller.finish(); true },
                    CustomAccessibilityAction("Cancel voice input") { controller.cancel(); true },
                ) else if (holdEnabled) listOf(CustomAccessibilityAction("Start voice input") { begin(VoiceMode.HandsFree, !voiceBar); true }) else emptyList()
            }, verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(3.dp)) {
            if (leading != null && !voiceActive) Box(Modifier.onGloballyPositioned { leadingBounds = it.boundsInWindow() }) { leading() }
            if (voiceBar) Box(Modifier.weight(1f).heightIn(min = 44.dp).padding(horizontal = 6.dp).testTag("$prefix.holdToTalk"), contentAlignment = Alignment.Center) {
                val prompt = agentMentionName?.takeIf { voiceToAgent }?.let { "Hold to ask $it" } ?: "Hold to talk"
                Text(if (voiceActive) "Listening…" else if (uploading) "Uploading…" else prompt, style = MaterialTheme.typography.bodyMedium.copy(fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold),
                    color = if (voiceActive) voiceColors.blue else if (uploading) ChatTertiary else Ink, maxLines = 1)
            } else BasicTextField(if (fieldValue.text == body) fieldValue else TextFieldValue(body, TextRange(body.length)), { next ->
                val bodyLimit = (maxLength - quoted.prefix.length).coerceAtLeast(0)
                val text = if (next.text.length <= bodyLimit || next.text.length < body.length) next.text
                    else if (body.length <= bodyLimit) next.text.take(bodyLimit) else return@BasicTextField
                fieldValue = if (text == next.text) next else TextFieldValue(text, TextRange(text.length))
                onValueChange(quoted.withBody(text))
            }, readOnly = voiceActive,
                modifier = Modifier.weight(1f).padding(end = 6.dp).onGloballyPositioned { fieldLeft = it.positionInWindow().x }.focusRequester(focus).onFocusChanged { inputFocused = it.isFocused; if (it.isFocused) onInputFocused() }.testTag(inputTag), maxLines = 6,
                onTextLayout = { fieldLayout = it },
                // iOS input: 15sp text, a tertiary prompt and a forest caret.
                textStyle = MaterialTheme.typography.bodyMedium.copy(color = Ink), cursorBrush = SolidColor(colors.forest),
                decorationBox = { field ->
                    Box(Modifier.heightIn(min = 44.dp).padding(horizontal = 6.dp, vertical = 11.dp), contentAlignment = Alignment.CenterStart) {
                        if (body.isEmpty()) Text(if (voiceActive) "Listening…" else placeholder, style = MaterialTheme.typography.bodyMedium, color = if (voiceActive) voiceColors.blue else ChatTertiary, maxLines = 1)
                        field()
                    }
                },
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send), keyboardActions = KeyboardActions(onSend = { submit() }))
            if (agentMentionName != null && !voiceActive) {
                val agentSelected = voiceBar && voiceToAgent
                IconButton(onClick = {
                    haptics.action()
                    if (voiceBar) onVoiceAgentChange(!voiceToAgent)
                    else {
                        mentionAgent(agentMentionName)
                        typeRequest++
                    }
                }, enabled = !voicePending, modifier = Modifier.size(44.dp).onGloballyPositioned { agentBounds = it.boundsInWindow() }
                    .testTag("$prefix.mentionAgent").semantics {
                        contentDescription = when {
                            agentSelected -> "Next voice message goes to $agentMentionName"
                            voiceBar -> "Send the next voice message to $agentMentionName"
                            else -> "Mention $agentMentionName"
                        }
                        if (voiceBar) selected = agentSelected
                    }) {
                    Box(Modifier.size(34.dp)
                        .then(if (agentSelected) Modifier.border(2.dp, colors.forest, RoundedCornerShape(11.dp)) else Modifier)
                        .clearAndSetSemantics {}, contentAlignment = Alignment.Center) {
                        AssistantAvatar(size = 28)
                    }
                }
            }
            val control = composerControl(voiceMode, value.isNotBlank() || (hasAttachments && !voiceBar), allowVoice, holdEnabled, showSendControl, busy)
            if (voiceActive) FilledIconButton(onClick = { controller.cancel() },
                colors = IconButtonDefaults.filledIconButtonColors(containerColor = Sage, contentColor = colors.iconStrong),
                modifier = Modifier.size(48.dp).onGloballyPositioned { cancelVoiceBounds = it.boundsInWindow() }.testTag("$prefix.voice.cancel")) {
                Icon(ImpoIcons.X, "Cancel voice input")
            } else if (control == ComposerControl.InputMode) IconButton(onClick = {
                if (voiceMode == true) {
                    if (voiceToAgent && agentMentionName != null) mentionAgent(agentMentionName)
                    onVoiceModeChange(false)
                    typeRequest++
                } else {
                    focusManager.clearFocus()
                    keyboard?.hide()
                    onVoiceModeChange(true)
                }
            }, modifier = Modifier.size(44.dp).onGloballyPositioned { toggleBounds = it.boundsInWindow() }.testTag("$prefix.inputMode"),
                colors = IconButtonDefaults.iconButtonColors(containerColor = Sage, contentColor = colors.iconStrong)) {
                // iOS mode control: a sage circle showing the mode a tap switches to.
                Icon(if (voiceMode == true) ImpoIcons.Keyboard else ImpoIcons.AudioLines, if (voiceMode == true) "Use keyboard" else "Use voice", Modifier.size(20.dp))
            } else if (control == ComposerControl.Mic) Surface(Modifier.size(44.dp).onGloballyPositioned { micBounds = it.boundsInWindow() }.testTag("$prefix.voice"), shape = CircleShape, color = Sage, contentColor = colors.iconStrong) {
                Box(contentAlignment = Alignment.Center) { Icon(ImpoIcons.Mic, "Tap or hold to talk", Modifier.size(20.dp)) }
            } else if (control == ComposerControl.Send) FilledIconButton(onClick = { submit() }, enabled = (value.isNotBlank() || hasAttachments) && value.length <= maxLength && allowSend,
                modifier = Modifier.size(44.dp).onGloballyPositioned { sendBounds = it.boundsInWindow() }.testTag("$prefix.send")) {
                Icon(ImpoIcons.ArrowUp, "Send message", Modifier.size(20.dp))
            }
            if (busy && value.isBlank() && !hasAttachments) FilledIconButton(onClick = { haptics.action(); onCancel() },
                modifier = Modifier.size(44.dp).onGloballyPositioned { cancelReplyBounds = it.boundsInWindow() }.testTag("$prefix.cancel")) {
                Icon(ImpoIcons.Square, "Cancel reply", Modifier.size(18.dp))
            }
            if (trailing != null && !voiceActive) Box(Modifier.onGloballyPositioned { trailingBounds = it.boundsInWindow() }) { trailing() }
        }
        }
        if (panel != null && !voiceActive) panel()
    }
}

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
@Composable internal fun ComposerNoticeCard(text: String, modifier: Modifier = Modifier, action: Pair<String, () -> Unit>? = null, actionTag: String? = null) {
    Row(modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 5.dp).heightIn(min = 44.dp).clip(RoundedCornerShape(16.dp)).background(RaisedPaper)
        .border(1.dp, Border, RoundedCornerShape(16.dp)).padding(start = 14.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(text, style = MaterialTheme.typography.labelMedium, color = Muted, modifier = Modifier.weight(1f).padding(vertical = 8.dp))
        action?.let { (label, run) -> TextButton(onClick = run, modifier = Modifier.heightIn(min = 44.dp).then(if (actionTag != null) Modifier.testTag(actionTag) else Modifier),
            colors = ButtonDefaults.textButtonColors(contentColor = Ink)) { Text(label, style = MaterialTheme.typography.labelMedium.copy(fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold)) } }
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
        IconButton(onClick = remove, modifier = Modifier.size(48.dp).testTag("$prefix.quote.remove")) { Icon(ImpoIcons.X, "Remove quote", Modifier.size(16.dp), tint = QuietIcon) }
    }
}

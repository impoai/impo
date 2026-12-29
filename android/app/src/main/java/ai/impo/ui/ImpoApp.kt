package ai.impo.ui

import ai.impo.data.inviteGroup
import ai.impo.data.*
import ai.impo.FeatureNames
import ai.impo.FamilyText
import ai.impo.title
import ai.impo.text
import ai.impo.label
import ai.impo.appString
import androidx.compose.ui.res.stringResource
import ai.impo.R
import ai.impo.userText
import android.Manifest
import android.content.pm.PackageManager
import androidx.core.content.ContextCompat
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.browser.customtabs.CustomTabsIntent
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.text.withLink
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.compose.*
import ai.impo.BuildConfig
import ai.impo.client.PushContextDecision
import ai.impo.client.pushContextDecision
import ai.impo.client.UnreadMark
import ai.impo.client.OwnerContext
import ai.impo.client.FamilyPerson
import ai.impo.client.ShareSpace
import ai.impo.client.ShareSpaces
import ai.impo.client.mainChatMark
import ai.impo.nativebridge.NativeBridge
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

fun openWeb(context: Context, raw: String) {
    val uri = Uri.parse(raw)
    require(uri.scheme in setOf("https", "http")) { appString(R.string.navigation_unsupported_link) }
    CustomTabsIntent.Builder().setShowTitle(true).build().launchUrl(context, uri)
}
/** While composed, this screen shows [resource] (contracts/sync.md): notices refresh it, and with [load] it reads it when stale. */
@Composable fun ShowsResource(vm: AppViewModel, owner: String?, resource: String, load: Boolean = true) {
    val visible = LocalTabVisible.current
    DisposableEffect(vm, owner, resource, visible) {
        val release = if (visible) vm.show(resource, load) else ({})
        onDispose { release() }
    }
}

@Composable private fun BoxScope.StatusPill(text: String, tag: String, modifier: Modifier = Modifier, problem: Boolean = false, alignment: Alignment = Alignment.TopCenter, dismiss: (() -> Unit)? = null) {
    val shape = RoundedCornerShape(16.dp)
    val ink = if (problem) MaterialTheme.colorScheme.onErrorContainer else Muted
    Row(modifier.align(alignment).padding(start = 16.dp, top = 4.dp, end = 16.dp)
        .background(if (problem) MaterialTheme.colorScheme.errorContainer else LocalImpoColors.current.card, shape).border(0.5.dp, Border, shape)
        .semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite }.testTag(tag)
        .padding(start = 12.dp, end = if (dismiss == null) 12.dp else 0.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(text, style = if (problem) MaterialTheme.typography.bodySmall else MaterialTheme.typography.labelMedium, color = ink,
            modifier = Modifier.weight(1f, fill = false).padding(vertical = 4.dp))
        if (dismiss != null) IconButton(onClick = dismiss, modifier = Modifier.size(44.dp)) { Icon(ImpoIcons.X, stringResource(R.string.common_dismiss), Modifier.size(16.dp), tint = ink) }
    }
}

@Composable private fun AccountRestoreFailure(message: String, retry: () -> Unit, signOut: () -> Unit) {
    Column(Modifier.fillMaxSize().safeDrawingPadding().padding(24.dp), verticalArrangement = Arrangement.spacedBy(20.dp, Alignment.CenterVertically),
        horizontalAlignment = Alignment.CenterHorizontally) {
        Text(stringResource(R.string.navigation_restore_your_account), style = MaterialTheme.typography.headlineLarge, color = Ink)
        Text(message, style = MaterialTheme.typography.bodyLarge.copy(lineHeight = 24.sp), color = Muted, textAlign = androidx.compose.ui.text.style.TextAlign.Center)
        PrimaryCapsule(stringResource(R.string.common_try_again), retry)
        QuietCapsule(stringResource(R.string.common_sign_out), signOut)
    }
}

@Composable fun ImpoApp(vm: AppViewModel) {
    val auth by vm.auth.state.collectAsStateWithLifecycle()
    val state by vm.state.collectAsStateWithLifecycle()
    val phone by vm.auth.phone.collectAsStateWithLifecycle()
    var phonePromptClosed by rememberSaveable(auth.account?.id) { mutableStateOf(false) }
    var declinedSetupAi by rememberSaveable(auth.account?.id) { mutableStateOf(false) }
    val join by vm.familyJoin.collectAsStateWithLifecycle()
    val joinState = join?.state?.collectAsStateWithLifecycle()?.value
    val personalSetup by vm.personalSetup.collectAsStateWithLifecycle()
    val refusedFamilies by vm.refusedFamilies.collectAsStateWithLifecycle()
    val signInReconnecting by vm.auth.reconnecting.collectAsStateWithLifecycle()
    val groupListShown by vm.groupListOnScreen.collectAsStateWithLifecycle()
    // Someone with only a Family gets no Personal setup and no phone prompt (contracts/family-everyday.md).
    val familyOnly = state.familyOnly
    val setupShown = !state.profile.onboarded && (state.account?.development != true || vm.debugOnboarding)
    val login = auth.account
    val recording by NativeBridge.recording.collectAsStateWithLifecycle()
    val joinVisible = join != null && joinState?.waitingForSignIn != true && !auth.loading &&
        (login == null || state.account?.requestScope == login.requestScope && state.accountReady)
    val rewindActive = login != null && NativeBridge.rewindBelongsTo(login.id) && (recording.isRecording || recording.isPaused)
    var confirmStop by remember(login?.requestScope, recording.sessionId, rewindActive) { mutableStateOf(false) }
    val focused = androidx.compose.ui.platform.LocalWindowInfo.current.isWindowFocused
    LaunchedEffect(focused) { vm.copiedInviteFocus(focused) }
    LaunchedEffect(vm) { ReplySpeech.failures.collect { vm.app.appReview.showedError() } }
    DisposableEffect(vm) { onDispose { vm.copiedInviteFocus(false) } }
    if (!auth.loading && login == null) AccountDeletionStatusDialog(vm)
    val reconnectingShown = login != null && state.account?.requestScope == login.requestScope && state.accountReady && !auth.refused && !joinVisible &&
        showsReconnecting(auth.restoring, signInReconnecting, state.profileOffline)
    Surface(Modifier.fillMaxSize().frostedBackground(), color = androidx.compose.ui.graphics.Color.Transparent, contentColor = Ink) {
        CompositionLocalProvider(LocalAccountRecovering provides reconnectingShown, LocalOwnFace provides ownFace(state)) { Box(Modifier.fillMaxSize()) {
        when {
            auth.loading -> Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(16.dp, Alignment.CenterVertically),
                horizontalAlignment = Alignment.CenterHorizontally) {
                ImpoLoadingIndicator()
                if (signInReconnecting) Text(stringResource(R.string.chat_reconnecting), style = MaterialTheme.typography.bodyLarge.copy(lineHeight = 24.sp),
                    color = Muted, modifier = Modifier.testTag("account.reconnecting"))
            }
            auth.account == null -> WelcomeScreen(vm)
            auth.refused -> AccountRestoreFailure(stringResource(R.string.navigation_your_sign_in_could_not_be_restored), vm::retrySignIn, vm::signOut)
            // Another sign-in: nothing of the earlier account shows. A switch keeps the same account, and its new
            // space draws as soon as its state is built from memory or this device.
            state.account?.requestScope != auth.account?.requestScope -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { ImpoLoadingIndicator() }
            // iOS AccountAccessView: a spinner and a muted line while restoring; on failure an h1, the message, Try again and Sign out.
            !state.accountReady -> state.errors["profile"]?.takeIf { !state.profileWorking }?.let { failure -> AccountRestoreFailure(failure, vm::retryProfile, vm::signOut) }
                ?: Column(Modifier.fillMaxSize().safeDrawingPadding().padding(24.dp), verticalArrangement = Arrangement.spacedBy(20.dp, Alignment.CenterVertically),
                    horizontalAlignment = Alignment.CenterHorizontally) {
                    ImpoLoadingIndicator()
                    Text(stringResource(if (showsReconnecting(auth.restoring, signInReconnecting, state.profileOffline)) R.string.chat_reconnecting
                        else R.string.navigation_restoring_your_account), style = MaterialTheme.typography.bodyLarge.copy(lineHeight = 24.sp), color = Muted)
                }
            joinVisible && (state.nameRequired == true || joinState?.step == FamilyJoinFlow.Step.Name) -> Unit
            state.nameRequired == true -> key(state.account?.requestScope) {
                RequiredNameScreen(vm, state)
            }
            // Setting up an own agent, offered by the switch to someone with only a Family; closing returns to it.
            personalSetup && state.activeFamily == null && join == null -> key(state.account?.contextScope) { OnboardingScreen(vm, state, close = vm::closePersonalSetup) { phonePromptClosed = true } }
            !familyOnly && !setupShown && join == null && state.account?.development != true && phone?.shouldPrompt == true && !phonePromptClosed -> key(state.account?.contextScope) {
                AddPhoneScreen(remember { vm.auth.addPhoneFlow() }, prompt = true) { phonePromptClosed = true }
            }
            declinedSetupAi && state.profile.aiConsent == false && join == null ->
                key(state.account?.requestScope) { AiConsentGate(vm, state, startReviewing = false) }
            !familyOnly && setupShown && join == null -> key(state.account?.contextScope) {
                OnboardingScreen(vm, state, decline = { declinedSetupAi = true }) { phonePromptClosed = true }
                FamilyNoticeAlert(vm)
            }
            // Someone with only a Family waits for it here; with no Family either, they set up.
            familyOnly && state.activeFamily == null -> {
                // None to enter: no Family, or only ones that refused during this launch (they are not entered again).
                val none = needsPersonalSetupWithoutGroup(state.contextsRead, state.contexts, state.family, refusedFamilies)
                if (none && setupShown && join == null) key(state.account?.contextScope) {
                    OnboardingScreen(vm, state, decline = { declinedSetupAi = true }) { phonePromptClosed = true }
                    FamilyNoticeAlert(vm)
                }
                else if (none) key(state.account?.contextScope) { SignedInApp(vm, state, reviewCovered = joinVisible || confirmStop, reconnecting = reconnectingShown) { confirmStop = true } }
                else { FamilyLoadingScreen(vm, state); FamilyNoticeAlert(vm) }
            }
            // No AI work before the account agrees (contracts/client-protocol.md, AI data consent); unknown is not a refusal.
            state.profile.aiConsent == false -> key(state.account?.requestScope) { AiConsentGate(vm, state) }
            else -> key(state.account?.contextScope) { SignedInApp(vm, state, reviewCovered = joinVisible || confirmStop, reconnecting = reconnectingShown) { confirmStop = true } }
        }
        if (joinVisible) join?.let { flow -> FamilyJoinScreen(vm, state, flow) { vm.endFamilyJoin(flow) } }
        if (rewindActive && state.nameRequired == false && join == null) key(login?.requestScope) {
            FloatingRewind(recording, overGroupList = groupListShown,
                open = { vm.openGroup(null, recording.sessionId?.takeIf { !recording.queued }?.let { "echo-note/$it" } ?: "memories") },
                pause = { if (recording.isRecording) NativeBridge.pauseEcho(vm.app) else NativeBridge.resumeEcho(vm.app) },
                stop = { confirmStop = true })
        }
    } } }
    if (rewindActive && confirmStop) AlertDialog(onDismissRequest = { confirmStop = false }, title = { Text(stringResource(R.string.navigation_stop_rewind_question)) },
        text = { Text(stringResource(if (recording.syncStatus != null) R.string.rewind_stop_while_waiting else R.string.navigation_impo_finishes_the_notes_from)) },
        confirmButton = { TextButton(onClick = { confirmStop = false; NativeBridge.stopEcho(vm.app) }, Modifier.testTag("echo.stop.confirm")) { Text(stringResource(R.string.navigation_stop_rewind)) } },
        dismissButton = { TextButton(onClick = { confirmStop = false }) { Text(stringResource(R.string.navigation_keep_going)) } })
    if (login != null && state.account?.requestScope == login.requestScope && state.accountReady && state.nameRequired == false) FamilyLocationReporting(vm, state)
    // So does the copy of the photos the person shares with it (contracts/family-everyday.md, Shared photos).
    if (login != null && state.account?.requestScope == login.requestScope && state.accountReady && state.nameRequired == false) FamilyLibrarySharing(vm, state)
    LaunchedEffect(join, joinState?.step, joinState?.waitingForSignIn, auth.account?.id, state.profileReady, state.nameRequired) {
        val flow = join ?: return@LaunchedEffect
        if (joinState?.step == FamilyJoinFlow.Step.Joined) vm.endFamilyJoin(flow)
        else if (joinState?.waitingForSignIn == true && vm.joinSignedIn) flow.resumeAfterSignIn()
    }
}
/** Someone with only a Family, while it opens: its name when known, or what went wrong and Try again. */
/**
 * The notice after a Family went, over setup or the wait for a Family, where the app's notice line is not drawn
 * (iOS familyNoticeAlert): for someone with only a Family it is how they learn why their Family is not there.
 */
@Composable private fun FamilyNoticeAlert(vm: AppViewModel) {
    val notice by vm.contextNotice.collectAsStateWithLifecycle()
    val text = notice ?: return
    AlertDialog(onDismissRequest = vm::dismissContextNotice, title = { Text(ai.impo.FamilyText.family) }, text = { Text(text) },
        confirmButton = { TextButton(vm::dismissContextNotice) { Text(stringResource(R.string.common_ok)) } }, modifier = Modifier.testTag("family.notice"))
}
@Composable private fun FamilyLoadingScreen(vm: AppViewModel, state: AppState) {
    Column(Modifier.fillMaxSize().safeDrawingPadding().padding(24.dp).testTag("family.opening"), verticalArrangement = Arrangement.spacedBy(16.dp, Alignment.CenterVertically),
        horizontalAlignment = Alignment.CenterHorizontally) {
        val failure = (state.errors["family"] ?: state.errors["familyContexts"])?.takeIf { "family" !in state.busy && "familyContexts" !in state.busy }
        if (failure == null) {
            ImpoLoadingIndicator()
            Text(stringResource(R.string.navigation_opening_your_group), style = MaterialTheme.typography.bodyLarge, color = Muted)
        } else {
            Text(failure, style = MaterialTheme.typography.bodyLarge, color = Muted, textAlign = androidx.compose.ui.text.style.TextAlign.Center)
            PrimaryCapsule(stringResource(R.string.common_try_again), { vm.refreshContexts(); vm.refreshFamily() })
            QuietCapsule(stringResource(R.string.common_sign_out), vm::signOut)
        }
    }
}
@Composable private fun WelcomeScreen(vm: AppViewModel) {
    val auth by vm.auth.state.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    val join by vm.familyJoin.collectAsStateWithLifecycle()
    val waitingJoin = join?.state?.collectAsStateWithLifecycle()?.value?.takeIf { it.waitingForSignIn }
    // The brand cover opens a signed-out visit; "Let's begin" continues to sign-in, as on iOS. A join waiting for
    // sign-in goes straight to it.
    var begun by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(waitingJoin != null) { if (waitingJoin != null) begun = true }
    var connecting by remember { mutableStateOf<SignInProvider?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var development by rememberSaveable { mutableStateOf(false) }
    var endpoint by rememberSaveable { mutableStateOf("http://10.0.2.2:3011") }
    var passwordSignIn by remember { mutableStateOf<PasswordSignInFlow?>(null) }
    val phoneSignIn = remember { vm.auth.phoneSignInFlow() }
    passwordSignIn?.let { flow ->
        PasswordSignInScreen(flow) { passwordSignIn = null }
        return
    }
    if (!begun && auth.error == null) {
        LaunchCover(joinWithCode = { vm.startFamilyJoin() }) { begun = true }
        return
    }
    androidx.activity.compose.BackHandler(enabled = connecting == null) {
        if (waitingJoin != null) join?.resumeAfterSignIn() else begun = false
        error = null
    }
    fun signIn(provider: SignInProvider) {
        connecting = provider
        error = null
        scope.launch {
            try { vm.auth.signIn(provider)?.let { passwordSignIn = it } }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (failure: Exception) { error = failure.userText(appString(R.string.nav_shell_sign_in_failed)) }
            finally { connecting = null }
        }
    }
    Column(Modifier.fillMaxSize().safeDrawingPadding().imePadding().verticalScroll(rememberScrollState()).padding(horizontal = 22.dp, vertical = 24.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)) {
        // iOS login: the mark tile, "Let's begin" in the display style, then phone, or, Google, Apple and email.
        Spacer(Modifier.height(24.dp))
        BrandTile(64.dp)
        Text(appString(R.string.navigation_lets_begin), style = MaterialTheme.typography.headlineLarge.copy(fontSize = 39.sp, lineHeight = 43.sp, letterSpacing = (-1.75).sp), color = Ink,
            modifier = Modifier.padding(top = 14.dp).semantics { heading() })
        // Came here from an invite code: say what the sign-in is for.
        waitingJoin?.invite?.family?.name?.let { family ->
            Text(appString(R.string.navigation_sign_in_to_join_1, family), style = MaterialTheme.typography.bodyLarge, color = Muted, modifier = Modifier.testTag("auth.join"))
        }
        Spacer(Modifier.height(28.dp))
        PhoneSignInSection(phoneSignIn, enabled = connecting == null)
        Text(stringResource(R.string.common_or), color = Muted, style = MaterialTheme.typography.labelMedium, modifier = Modifier.align(Alignment.CenterHorizontally))
        val darkLook = LocalImpoColors.current.paper.luminance() < .5f
        val appleFill = if (darkLook) androidx.compose.ui.graphics.Color.White else androidx.compose.ui.graphics.Color.Black
        val appleText = if (darkLook) androidx.compose.ui.graphics.Color.Black else androidx.compose.ui.graphics.Color.White
        Button({ signIn(SignInProvider.Apple) }, Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("auth.apple"), enabled = connecting == null,
            shape = androidx.compose.foundation.shape.CircleShape, colors = ButtonDefaults.buttonColors(containerColor = appleFill, contentColor = appleText,
                disabledContainerColor = appleFill.copy(alpha = .4f), disabledContentColor = appleText.copy(alpha = .7f))) {
            Icon(androidx.compose.ui.res.painterResource(R.drawable.apple_sign_in_mark), null, Modifier.size(22.dp))
            Spacer(Modifier.width(10.dp))
            if (connecting == SignInProvider.Apple) ImpoLoadingIndicator(Modifier.size(16.dp).padding(end = 4.dp))
            Text(appString(R.string.navigation_continue_with_apple), style = MaterialTheme.typography.labelLarge.copy(fontSize = 16.sp))
        }
        if (SignInProvider.Google in SignInProvider.offered(ai.impo.chineseInterface())) Button({ signIn(SignInProvider.Google) }, Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("auth.google"), enabled = connecting == null,
            shape = androidx.compose.foundation.shape.CircleShape, colors = ButtonDefaults.buttonColors(containerColor = Sage, contentColor = Ink)) {
            // iOS draws the Google "G" as a bold letter with a sweep of the brand colours.
            Text(stringResource(R.string.sign_in_google_mark), fontSize = 22.sp, fontWeight = androidx.compose.ui.text.font.FontWeight.Bold, style = androidx.compose.ui.text.TextStyle(brush = androidx.compose.ui.graphics.Brush.sweepGradient(
                listOf(androidx.compose.ui.graphics.Color(0xFF4285F4), androidx.compose.ui.graphics.Color(0xFF34A853), androidx.compose.ui.graphics.Color(0xFFFBBC05),
                    androidx.compose.ui.graphics.Color(0xFFEA4335), androidx.compose.ui.graphics.Color(0xFF4285F4)))))
            Spacer(Modifier.width(10.dp))
            if (connecting == SignInProvider.Google) ImpoLoadingIndicator(Modifier.size(16.dp).padding(end = 4.dp))
            Text(appString(R.string.navigation_continue_with_google), style = MaterialTheme.typography.labelLarge.copy(fontSize = 16.sp))
        }
        TextButton({ error = null; passwordSignIn = vm.auth.passwordSignInFlow() }, Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("auth.emailLogin"), enabled = connecting == null,
            shape = androidx.compose.foundation.shape.CircleShape, colors = ButtonDefaults.textButtonColors(contentColor = Ink)) {
            Icon(ImpoIcons.Mail, null, Modifier.size(17.dp)); Spacer(Modifier.width(8.dp)); Text(appString(R.string.navigation_sign_in_with_email), style = MaterialTheme.typography.labelLarge.copy(fontSize = 16.sp))
        }
        TextButton({
            if (waitingJoin != null) join?.resumeAfterSignIn() else vm.startFamilyJoin()
        }, Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag(if (waitingJoin != null) "auth.backToInvite" else "auth.joinCode"), enabled = connecting == null,
            shape = androidx.compose.foundation.shape.CircleShape, colors = ButtonDefaults.textButtonColors(contentColor = Ink)) {
            if (waitingJoin == null) { Icon(ImpoIcons.Users, null, Modifier.size(17.dp)); Spacer(Modifier.width(8.dp)) }
            Text(appString(if (waitingJoin != null) R.string.parity_back_to_invite else R.string.navigation_join_a_group_with_a), style = MaterialTheme.typography.labelLarge.copy(fontSize = 16.sp))
        }
        ErrorNotice(error ?: auth.error)
        Text(androidx.compose.ui.text.buildAnnotatedString {
            val linkStyle = androidx.compose.ui.text.TextLinkStyles(androidx.compose.ui.text.SpanStyle(textDecoration = androidx.compose.ui.text.style.TextDecoration.Underline))
            append(appString(R.string.navigation_by_proceeding_to_use_impo))
            withLink(androidx.compose.ui.text.LinkAnnotation.Url("https://impo.ai/terms/", linkStyle)) { append(appString(R.string.navigation_terms_of_use)) }
            append(appString(R.string.navigation_and_acknowledge_that_you_have))
            withLink(androidx.compose.ui.text.LinkAnnotation.Url("https://impo.ai/privacy/", linkStyle)) { append(appString(R.string.navigation_privacy_policy)) }
            append(appString(R.string.navigation_by_proceeding_end))
        }, color = Muted, style = MaterialTheme.typography.labelMedium, modifier = Modifier.padding(top = 10.dp))
        if (BuildConfig.DEBUG) {
            TextButton(onClick = { development = !development }, colors = ButtonDefaults.textButtonColors(contentColor = Muted)) { Text(appString(R.string.navigation_developer_connection)) }
            if (development) {
                StudyField(endpoint, { endpoint = it }, appString(R.string.navigation_local_api_url), Modifier.testTag("auth.endpoint"), supporting = appString(R.string.navigation_connects_to_an_explicitly_configured))
                SecondaryCapsule(appString(R.string.navigation_connect_local_server), { scope.launch { runCatching { vm.auth.connectDevelopment(endpoint) }.onFailure { error = it.message } } }, Modifier.testTag("auth.development"))
            }
        }
    }
}
@Composable internal fun OnboardingScreen(vm: AppViewModel, state: AppState, close: (() -> Unit)? = null, decline: (() -> Unit)? = null, onStart: () -> Unit) {
    var saving by remember { mutableStateOf(false) }
    var tryAutomatically by remember { mutableStateOf(true) }
    fun complete(allowAI: Boolean?) {
        if (saving) return
        saving = true
        onStart()
        vm.completeOnboarding(allowAI) { saving = false }
    }
    val consented = state.profile.aiConsent != false
    LaunchedEffect(consented, tryAutomatically) {
        if (consented && tryAutomatically) {
            tryAutomatically = false
            complete(null)
        }
    }
    if (!consented) {
        AiDisclosurePrompt(saving, state.errors["profile"]?.takeIf { !saving },
            allow = { complete(true) }, notNow = close ?: decline ?: vm::signOut)
    } else {
        if (close != null) androidx.activity.compose.BackHandler(enabled = !saving, onBack = close)
        Box(Modifier.fillMaxSize().safeDrawingPadding().padding(24.dp)) {
            val error = state.errors["profile"]
            Column(Modifier.align(Alignment.Center), horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(16.dp)) {
                if (!saving && error != null) {
                    NoteReviewError(error)
                    Text(appString(R.string.navigation_couldnt_open_your_chat), color = Ink, textAlign = androidx.compose.ui.text.style.TextAlign.Center)
                    PrimaryCapsule(appString(R.string.common_try_again), { complete(null) })
                    if (close != null) QuietCapsule(appString(R.string.common_not_now), close)
                } else {
                    ImpoLoadingIndicator()
                    Text(appString(R.string.navigation_opening_your_chat), color = Muted)
                }
            }
        }
    }
}
internal fun unreadEntry(route: String, state: AppState): UnreadMark = when (route) {
    "chat" -> state.readState.mainChatMark(state.sessions, state.account?.context?.ownerId)
    else -> UnreadMark.None
}
private fun groupContext(state: AppState, space: ShareSpace): OwnerContext? = space.ownerId?.let { id ->
    state.contexts.firstOrNull { it.isFamily && it.ownerId.equals(id, ignoreCase = true) } ?: OwnerContext(id, "family", space.name)
}

@Composable internal fun SignedInApp(vm: AppViewModel, state: AppState, reviewCovered: Boolean = false, reconnecting: Boolean = false, stopEcho: () -> Unit) {
    val context = LocalContext.current
    val inFamily = state.activeFamily != null
    val tabs = remember(inFamily) { GroupTab.tabs(inFamily) }
    val tabRoutes = remember(inFamily) { (listOf(GroupTab.Chat) + tabs).mapTo(linkedSetOf()) { it.route } }
    val nav = rememberNavController()
    val backStack by nav.currentBackStackEntryAsState()
    val route = backStack?.destination?.route ?: GroupRoutes.LIST
    val details = route == GroupRoutes.DETAILS
    val inGroup = route == GroupRoutes.GROUP || details
    var tabName by rememberSaveable { mutableStateOf(tabs.first().name) }
    val selected = if (details) tabs.firstOrNull { it.name == tabName } ?: tabs.first() else GroupTab.Chat
    LaunchedEffect(inGroup, selected) { vm.familyHomeOnScreen.value = inGroup && selected == GroupTab.Home }
    DisposableEffect(Unit) { onDispose { vm.familyHomeOnScreen.value = false } }
    val screen = if (inGroup) selected.analyticsRoute else route
    LaunchedEffect(screen, state.account?.development) { vm.app.analytics.screen(if (state.account?.development == true) null else screen) }
    DisposableEffect(Unit) { onDispose { vm.app.analytics.screen(null) } }
    LaunchedEffect(state.account?.contextScope) { vm.refreshGadgets() }
    LaunchedEffect(inGroup && selected == GroupTab.Tasks) { if (inGroup && selected == GroupTab.Tasks) vm.refreshTasks() }
    var newTask by remember { mutableStateOf(false) }
    val groupWaiting = state.groupWaiting
    LaunchedEffect(inFamily) { if (inFamily) newTask = false }
    var inviteAfterCreate by remember { mutableStateOf(false) }
    val recording by NativeBridge.recording.collectAsStateWithLifecycle()
    var explainEcho by remember { mutableStateOf(false) }
    var startPicks by remember { mutableStateOf(RewindStartPicks()) }
    var microphoneDenied by remember { mutableStateOf(false) }
    var echoLength by remember { mutableStateOf(NativeBridge.sessionLengthSeconds(context)) }
    var echoAudio by remember { mutableStateOf<String?>(null) }
    val personalPro = personalPlanProfile(state.profile, inFamily, state.billing.plan).planPro
    val personalAudio by vm.personalRewindAudio.collectAsStateWithLifecycle()
    val microphonePermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { grants ->
        if (Manifest.permission.RECORD_AUDIO in grants) context.noteDevicePermission(Manifest.permission.RECORD_AUDIO)
        if (state.familyOnly || state.account?.requestScope != vm.auth.state.value.account?.requestScope) return@rememberLauncherForActivityResult
        if (grants[Manifest.permission.RECORD_AUDIO] == true) {
            microphoneDenied = false
            val seconds = if (personalPro) echoLength else minOf(echoLength, NativeBridge.freeMaxLengthSeconds)
            NativeBridge.startEcho(context, state.profile.recordingLocation, seconds, echoAudio)
        } else microphoneDenied = true
    }
    val requestEcho: () -> Unit = {
        microphoneDenied = false; echoLength = NativeBridge.sessionLengthSeconds(context)
        vm.refreshPersonalRewindAudio(); startPicks = RewindStartPicks(); explainEcho = true
    }
    val openListRewind: () -> Unit = {
        if (GroupListRewind.opensLive(recording)) { if (!state.familyOnly) vm.openGroup(null, GroupTab.Rewind.route) }
        else if (!state.familyOnly) requestEcho()
    }
    LaunchedEffect(state.profileRead, state.account?.contextScope) { vm.refreshDeviceCity() }
    val shortcutRecording = recording.isActive || recording.isStarting
    val shortcutAvailable = state.account != null && !state.familyOnly
    LaunchedEffect(shortcutRecording, shortcutAvailable) { ai.impo.RewindShortcut.publish(context, shortcutRecording, shortcutAvailable || shortcutRecording) }
    val shortcutTap by ai.impo.RewindShortcut.inbox.collectAsStateWithLifecycle()
    LaunchedEffect(shortcutTap, shortcutAvailable) {
        if (shortcutTap == null || !shortcutAvailable) return@LaunchedEffect
        when (ai.impo.RewindShortcut.take()) {
            ai.impo.RewindShortcut.Start -> if (!recording.isActive && !recording.isStarting && !recording.isStopping) {
                vm.openGroup(null, GroupTab.Rewind.route)
                if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED)
                    NativeBridge.startEcho(context, state.profile.recordingLocation, ai.impo.RewindShortcut.LENGTH_SECONDS, null)
                else requestEcho()
            }
            ai.impo.RewindShortcut.Stop -> if (recording.isActive || recording.isStarting) {
                vm.openGroup(null, GroupTab.Rewind.route)
                NativeBridge.stopEcho(context)
            }
            null -> Unit
        }
    }
    val rewindProblem = if (microphoneDenied) appString(R.string.navigation_microphone_access_is_off_enable) else recording.notice
    var closedNotice by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(rewindProblem) { if (rewindProblem == null) closedNotice = null }
    val rewindNotice = rewindProblem.takeIf { it != closedNotice && !reconnecting }
    val closeRewindNotice = { microphoneDenied = false; closedNotice = recording.notice }
    val configuration = androidx.compose.ui.platform.LocalConfiguration.current
    val columns = configuration.smallestScreenWidthDp >= 600 && configuration.screenWidthDp >= 660
    val listEntry = remember(backStack) { runCatching { nav.getBackStackEntry(GroupRoutes.LIST) }.getOrNull() }
    val backBlur = rememberSwipeBackBlur(listEntry?.lifecycle.takeIf { route == GroupRoutes.GROUP && !columns })
    LaunchedEffect(route, columns) { vm.groupListOnScreen.value = route == GroupRoutes.LIST || columns }
    DisposableEffect(Unit) { onDispose { vm.groupListOnScreen.value = false } }
    fun hasGroup() = runCatching { nav.getBackStackEntry(GroupRoutes.GROUP) }.isSuccess
    val notice = rewindNotice?.let { text ->
        RewindNotice(text, start = if (!state.familyOnly && RewindNoticeRules.restarts(text, recording)) ({ closeRewindNotice(); openListRewind() }) else null,
            dismiss = closeRewindNotice)
    }
    val noticeInList = !columns && route == GroupRoutes.LIST
    val noticeInChat = inGroup && selected == GroupTab.Chat
    var startWith by remember(state.account?.contextScope) { mutableStateOf<FamilyPerson?>(null) }
    val go: (String) -> Unit = { asked ->
        when (val move = GroupRoutes.move(asked, inFamily)) {
            GroupMove.List -> nav.popBackStack(GroupRoutes.LIST, inclusive = false)
            GroupMove.NewTask -> newTask = vm.state.value.activeFamily == null
            is GroupMove.Tab -> {
                if (hasGroup()) nav.popBackStack(GroupRoutes.GROUP, inclusive = false)
                else nav.navigate(GroupRoutes.GROUP) { launchSingleTop = true }
                if (move.tab != GroupTab.Chat) {
                    tabName = move.tab.name
                    nav.navigate(GroupRoutes.DETAILS) { launchSingleTop = true }
                }
            }
            is GroupMove.Page -> {
                if (move.inGroup && !hasGroup()) {
                    nav.popBackStack(GroupRoutes.LIST, inclusive = false)
                    nav.navigate(GroupRoutes.GROUP)
                    if (move.tab != null && move.tab in tabs) {
                        tabName = move.tab.name
                        nav.navigate(GroupRoutes.DETAILS)
                    }
                }
                nav.navigate(move.route) { launchSingleTop = true }
            }
        }
    }
    val startGroup: (FamilyPerson) -> Unit = { person ->
        if (inFamily && !person.self && person.userId.isNotBlank() && vm.state.value.account?.contextScope == state.account?.contextScope) {
            startWith = person
            go("family-create")
        }
    }
    val land: (String) -> Unit = { target -> nav.popBackStack(GroupRoutes.LIST, inclusive = false); go(target) }
    val linkGo by rememberUpdatedState(go)
    val rewindLinks = remember(inFamily) { if (inFamily) null else ({ link: ai.impo.client.RewindLink -> linkGo(rewindTranscriptRoute(link)) }) }
    val driveLinkHost = rememberDriveLinkHost(vm, backStack?.id to selected.route, openChat = { linkGo("chat") }) { linkGo(GroupRoutes.FILES) }
    val contentActions = rememberContentActionsHost(vm)
    val focusManager = LocalFocusManager.current
    val openListChat: (ShareSpace) -> Unit = { focusManager.clearFocus(); vm.openGroup(groupContext(state, it)) }
    var typeRequest by remember { mutableIntStateOf(0) }
    val request by vm.groupRequest.collectAsStateWithLifecycle()
    LaunchedEffect(request) {
        val asked = request ?: return@LaunchedEffect
        val account = vm.state.value.account ?: return@LaunchedEffect
        if (account.contextScope != state.account?.contextScope) return@LaunchedEffect
        if (asked.account != account.id || asked.owner != ShareSpaces.key(account.context?.ownerId)) return@LaunchedEffect
        vm.consumeGroupRequest(asked)
        land(asked.route)
        if (asked.invite) inviteAfterCreate = true
        if (asked.typing) typeRequest++
    }
    LaunchedEffect(Unit) { vm.debugTab?.let { tab -> vm.debugTab = null; land(tab) } }
    val pushRoute by vm.app.push.route.collectAsStateWithLifecycle()
    LaunchedEffect(pushRoute, state.contexts, state.contextsRead, state.profileRead, state.profile.family, state.familyOnly) {
        pushRoute?.let { route ->
            if (state.account?.contextScope != vm.auth.state.value.account?.contextScope) return@LaunchedEffect
            if (state.familyOnly) {
                if (!inFamily) return@LaunchedEffect
                if (route.category == "family" && GroupRoutes.isPersonalAlert(route.ownerId, state.contexts)) {
                    land(GroupRoutes.invite(route.targetId))
                    vm.app.push.consumeRoute()
                    return@LaunchedEffect
                }
            }
            val gate = if (state.profileRead) state.profile.family else null
            val switched = route.eventId != null && vm.app.push.switchedRoute == route.eventId
            when (val decision = pushContextDecision(route.ownerId, state.activeFamily?.ownerId, state.contexts, state.contextsRead, gate, !state.familyOnly, switched)) {
                PushContextDecision.Wait -> return@LaunchedEffect
                PushContextDecision.Drop -> { vm.app.push.consumeRoute(); return@LaunchedEffect }
                is PushContextDecision.Switch -> { vm.app.push.switchedRoute = route.eventId; vm.switchContext(decision.context); return@LaunchedEffect }
                PushContextDecision.Open -> Unit
            }
            when (route.category) {
                "chat" -> land("chat")
                "tasks", "scheduledTasks" -> {
                    val pairing = state.gadgets.firstOrNull { it.conversation?.taskId.equals(route.targetId, ignoreCase = true) }?.pairingId
                    if (pairing == null) land("chat") else land(GadgetNavigation(pairing).route)
                }
                "reminders" -> { land("scheduled-tasks"); vm.openReminder(route.targetId) { go("schedule/$it") } }
                "brief" -> { vm.openNotificationBrief(route.targetId); land("brief") }
                "gadgets" -> { vm.openGadget.value = route.targetId; land("gadgets") }
                "family" -> land(GroupRoutes.familyAlert(route.ownerId, state.contexts, inFamily, route.targetId))
            }
            vm.app.push.consumeRoute()
        }
    }
    OpenWaitingInvite(state, inFamily) { land(GroupRoutes.invite(it)) }
    val shared by vm.share.collectAsStateWithLifecycle()
    LaunchedEffect(shared) { if (shared != null) land("chat") }
    ShareSpaceChoice(vm, state)
    val back: () -> Unit = { nav.popBackStack() }
    val chatMark = unreadEntry("chat", state)
    val density = LocalDensity.current
    var headerHeight by remember { mutableStateOf(112.dp) }
    val choosing = inGroup && !details && vm.forwarding.selecting(state.account?.contextScope)
    val reviewDay = rememberChatTimeContext().today
    LaunchedEffect(reviewDay) { vm.app.appReview.used(reviewDay) }
    val groupJoin by vm.reviewGroupJoin.collectAsStateWithLifecycle()
    val reviewScreen = ReviewScreen(backStack?.id, selected.route.takeIf { inGroup }, state.account?.contextScope)
    val videoSource = remember(vm) { VideoSource.of(vm) }
    CompositionLocalProvider(LocalPageCovered provides newTask, LocalRewindLinks provides rewindLinks, LocalDriveLinks provides driveLinkHost.links,
        LocalVideoSource provides videoSource, LocalReviewScreen provides reviewScreen, LocalReviewBlocked provides (LocalReviewBlocked.current || reviewCovered || explainEcho),
        LocalContentActions provides contentActions.actions, LocalStartGroup provides startGroup.takeIf { inFamily }) {
    ReviewAfter(groupJoin?.second, goodMoment = groupJoin?.first == state.activeFamily?.ownerId && inGroup)
    driveLinkHost.Dialogs(state.account?.contextScope)
    contentActions.Dialogs(state.account?.contextScope)

    Row(Modifier.fillMaxSize()) {
    if (columns) {
        Box(Modifier.width(minOf(320f, configuration.screenWidthDp * .44f).dp).fillMaxHeight()
            .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Start + WindowInsetsSides.Vertical)).testTag("groups.column")) {
            GroupListScreen(vm, state, open = openListChat, go = go, rewind = openListRewind,
                chatShown = inGroup && selected == GroupTab.Chat)
        }
        VerticalDivider(color = Border)
    }
    Box(Modifier.weight(1f).fillMaxHeight().then(if (columns) Modifier.consumeWindowInsets(WindowInsets.safeDrawing.only(WindowInsetsSides.Start)) else Modifier)) {
    Scaffold(containerColor = androidx.compose.ui.graphics.Color.Transparent, contentWindowInsets = WindowInsets.safeDrawing) { padding ->
        Column(Modifier.padding(padding).consumeWindowInsets(padding).fillMaxSize()) {
            if (choosing) ForwardSelectionHeader(vm.forwarding.selection.ids.size) { vm.forwarding.cancel() }
            if (details) GroupDetailsHeader(vm, state, tabs, selected, chatMark, recording.isRecording, back, go) {
                tabName = it.name
            }
            if (inGroup) BoostIntro(state) { go(GroupRoutes.BOOST) }
            ContextNotice(vm)
            Box(Modifier.weight(1f)) {
            Box(Modifier.fillMaxSize().swipeBackBlur(backBlur)) {
            RetainedTabHost(if (inGroup) selected.route else "", tabRoutes, Modifier.fillMaxSize()) { tab, visible ->
                if (tab != GroupTab.Chat.route && (tab != tabs.firstOrNull { it.name == tabName }?.route || route == GroupRoutes.GROUP || route == GroupRoutes.LIST)) return@RetainedTabHost
                var displayed by remember { mutableStateOf(state) }
                if (visible) displayed = state
                val visibleNow by rememberUpdatedState(visible)
                val latestGo by rememberUpdatedState(go)
                val pageGo = remember { { target: String -> if (visibleNow) latestGo(target) } }
                when (tab) {
                    GroupTab.Chat.route -> ChatScreen(vm, displayed, pageGo, interactive = visible, entry = backStack?.id.takeIf { visible },
                        headerHeight = if (choosing) 0.dp else headerHeight, typeRequest = typeRequest, listAlongside = columns,
                        startRewind = {
                            if (visibleNow) {
                                if (!recording.isRecording && !recording.isPaused) requestEcho()
                                go("memories")
                            }
                        }, aboveComposer = {
                            RewindNoticeCard(notice.takeIf { noticeInChat }, Modifier.padding(start = 12.dp, end = 12.dp, bottom = 8.dp))
                        })
                    GroupTab.Tasks.route -> GroupTasksPage(vm, displayed, pageGo, onNewTask = { if (visibleNow) newTask = true })
                    GroupTab.Home.route -> FamilyLocationScreen(vm, displayed, pageGo)
                    GroupTab.Rewind.route -> RewindScreen(vm, displayed, pageGo, requestEcho, stopEcho, titled = false)
                    GroupTab.Files.route -> DriveScreen(vm, displayed, back = { pageGo("chat") }, openChat = { pageGo("chat") }, embeddedGo = pageGo)
                    GroupTab.Members.route -> GroupInfoScreen(vm, displayed, { pageGo("chat") }, pageGo, embedded = true)
                    GroupTab.Gadgets.route -> GadgetsScreen(vm, displayed, pageGo)
                    GroupTab.Agent.route -> AssistantProfileScreen(vm, displayed, pageGo, { pageGo("chat") }, embedded = true)
                    GroupTab.Toymix.route -> ai.impo.minigames.ToymixPage(vm, displayed)
                }
            }
            if (inGroup && !details && !choosing) FloatingChatHeader(vm, state, back.takeIf { !columns },
                settings = { go(tabs.first().route) },
                modifier = Modifier.onSizeChanged { headerHeight = with(density) { it.height.toDp() } })
            }
            NavHost(nav, GroupRoutes.LIST, Modifier.fillMaxSize()) {
                composable(GroupRoutes.LIST) {
                    if (columns) Column(Modifier.fillMaxSize().testTag("groups.columns.empty"), horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterVertically)) {
                        Icon(ImpoIcons.MessageCircle, null, Modifier.size(28.dp), tint = Muted)
                        Text(stringResource(R.string.group_columns_select_a_group), color = Muted, style = MaterialTheme.typography.bodyLarge)
                    } else GroupListScreen(vm, state, open = openListChat, go = go, rewind = openListRewind,
                        dock = true, notice = notice.takeIf { noticeInList })
                }
                composable(GroupRoutes.GROUP) { }
                composable(GroupRoutes.DETAILS) { }
                composable("schedule/{id}") { entry ->
                    val id = entry.arguments?.getString("id")!!
                    if (inFamily && id == "new") LaunchedEffect(Unit) { go(GroupTab.Tasks.route) }
                    else ScheduledTaskEditor(vm, state, id, go, back)
                }
                composable("family-gadget/{id}") { entry ->
                    val destination = GadgetNavigation.fromFamilyHome(entry.arguments?.getString("id")!!)
                    GadgetsScreen(vm, state, go, page = destination,
                        onBack = { if (!nav.popBackStack()) go(destination.returnRoute) })
                }
                for (route in listOf("gadget-live", "chat-live")) composable("$route/{id}") { entry ->
                    val id = entry.arguments?.getString("id")!!
                    val gadget = state.gadgets.firstOrNull { it.pairingId == id }
                    if (gadget == null || groupWaiting) LaunchedEffect(id, groupWaiting) { back() }
                    else GadgetLiveScreen(gadget, ticket = { vm.gadgetLiveTicket(gadget) }, back = back, fromChat = route == "chat-live")
                }
                composable("call/{taskId}/{name}") { entry ->
                    CallScreen(entry.arguments?.getString("name") ?: appString(R.string.navigation_task), ticket = { vm.callTicket(entry.arguments?.getString("taskId")) }, back = back, doneLabel = appString(R.string.navigation_back_to_task))
                }
                composable("call") { CallScreen(state.profile.agentName, ticket = { vm.callTicket() }, back = back) }
                composable("about-you") { AboutYouScreen(vm, state, go, back) }
                composable("memory-category") { Column { PageHeader(state.memoryCategory?.let(::memoryCategoryTitle) ?: appString(R.string.navigation_all_memories), back = back, space = settingsSpaceTitle(state.spaceName)); AboutYou(vm, state, go) } }
                composable("rewind-settings") { SettingsScreen(vm, state, go, back, section = "rewind") }
                composable("notifications") { SettingsScreen(vm, state, go, back, section = "notifications") }
                composable(GroupRoutes.LANGUAGE_REGION) { Column(Modifier.fillMaxSize()) {
                    PageHeader(appString(R.string.agent_language_region), back = back, space = settingsSpaceTitle(state.spaceName))
                    Column(Modifier.frostedScrollEdges().verticalScroll(rememberScrollState()).imePadding().padding(horizontal = 22.dp, vertical = 12.dp)) {
                        if (state.spaceName != null) FormNote(appString(R.string.group_rules_language))
                        LanguageRegionForm(vm, state)
                        CityForm(vm, state, agentReference(state.profile))
                    }
                } }
                composable("saved-logins") { Column(Modifier.fillMaxSize()) {
                    PageHeader(appString(R.string.common_saved_logins), back = back, space = settingsSpaceTitle(state.spaceName))
                    SavedLoginsTab(vm, state, go)
                } }
                composable("vault/{id}") { entry -> VaultLoginEditor(vm, state, entry.arguments?.getString("id")!!, back) }
                composable("shared-links") { SharedLinksScreen(vm, state, back) }
                composable("plan") { PlanScreen(vm, state, back) }
                composable("plan/{reason}") { entry ->
                    val boostPage = remember(entry) { nav.previousBackStackEntry?.takeIf { it.destination.route == GroupRoutes.BOOST }?.id }
                    PlanScreen(vm, state, back, entry.arguments?.getString("reason"), boostPage) {
                        if (nav.currentBackStackEntry?.id == entry.id && nav.previousBackStackEntry?.id == boostPage) nav.popBackStack()
                    }
                }
                composable("recordings") { entry ->
                    androidx.lifecycle.viewmodel.compose.viewModel(entry, "echoTimeline") { EchoTimelineLease(vm) }
                    Column { PageHeader(appString(R.string.navigation_original_recordings), back = back); EchoTimelineScreen(vm, state, go, requestEcho) } }
                composable("settings") { SettingsScreen(vm, state, go, back, openDeletionGroup = { vm.openGroup(it, GroupRoutes.GROUP_INFO) }) }
                composable("family") { if (state.activeFamily != null) GroupInfoScreen(vm, state, back, go) else FamilyScreen(vm, state, back) }
                composable(GroupRoutes.RECOVERY) { GroupRecoveryScreen(vm, state, back) }
                composable(GroupRoutes.INVITES) { FamilyScreen(vm, state, back, invitesOnly = true) }
                composable("${GroupRoutes.INVITES}/{inviteId}") { entry ->
                    FamilyScreen(vm, state, back, invitesOnly = true, highlightedInvite = entry.arguments?.getString("inviteId"))
                }
                composable("family-create") {
                    FamilyScreen(vm, state, back, create = true, startWith = startWith)
                    LaunchedEffect(Unit) { startWith = null }
                }
                composable(GroupRoutes.BOOST) {
                    val owner = state.activeFamily?.ownerId
                    if (owner != null) GroupBoostScreen(vm, state, owner, back, go) else GroupInfoScreen(vm, state, back, go)
                }
                composable(GroupRoutes.INSTRUCTIONS) { CustomInstructionsScreen(vm, state, back) }
                composable("my-photos") { MyPhotosScreen(vm, state, back) {
                    vm.openPhotoMainChat()
                    if (state.activeFamily == null) go("chat") else go("photo-main-chat")
                } }
                composable("photo-main-chat") { PhotoMainChatScreen(vm, state, back) }
                composable("family-photos") { FamilySharedPhotosScreen(vm, state, back) }
                composable("model") { ModelScreen(vm, state, go, back) }
                composable("usage") { UsageScreen(vm, state, go, back) }
                composable("connections") { ConnectionsScreen(vm, state, back) }
                composable("connections/{toolkit}") { entry -> ConnectionsScreen(vm, state, back, initialToolkit = entry.arguments?.getString("toolkit")) }
                composable("brief-settings") { SettingsScreen(vm, state, go, back, section = "today") }
                composable("task/{id}") { entry -> val id = entry.arguments?.getString("id")!!; OpenTaskOnce(id, { vm.state.value.account?.contextScope }, { vm.state.value.taskSession?.taskId }) { vm.openTask(id) }; TaskConversationScreen(vm, state, id, back, openBrowser = { go("browser") }, openMainChat = { go("chat") }, go = go) }
                composable("browser") { val session = remember(state.account?.contextScope) { vm.personalBrowser() }; PersonalBrowserScreen(session, back) }
                composable("echo/{id}") { entry -> val id = entry.arguments?.getString("id")!!; LaunchedEffect(id) { vm.openRecord(id) }; EchoDetailScreen(vm, state, id, back) }
                composable("echo-transcript/{id}?at={at}", arguments = listOf(androidx.navigation.navArgument("at") { type = androidx.navigation.NavType.LongType; defaultValue = -1L })) { entry ->
                    EchoTranscriptScreen(vm, state, entry.arguments?.getString("id")!!, back, at = entry.arguments?.getLong("at")?.takeIf { it >= 0 })
                }
                composable("echo-note/{id}") { entry -> val id = entry.arguments?.getString("id")!!; EchoNoteScreen(vm, state, id, go, back) }
                composable("source/{brief}/{record}") { entry -> val brief = entry.arguments?.getString("brief")!!; val record = entry.arguments?.getString("record")!!; LaunchedEffect(brief, record) { vm.loadSource(brief, record) }; SourceScreen(vm, state, back) }
            }
            driveLinkHost.notice(state.account?.contextScope)?.let { StatusPill(it, "drive.link.notice", problem = true, alignment = Alignment.BottomCenter, dismiss = driveLinkHost::clearNotice) }
            NoteReviewError(rewindNotice)
            RewindNoticeCard(notice.takeIf { !noticeInList && !noticeInChat }, Modifier.align(Alignment.BottomCenter).padding(12.dp))
            }
        }
    }
    }
    }
    }
    if (newTask && !inFamily) NewTaskDialog(vm, state, go, onDismiss = { newTask = false })
    if (inviteAfterCreate) state.inviteGroup?.let { group -> GroupCreatedFlow(vm, state, group) { inviteAfterCreate = false } }
    var linksPromptDone by rememberSaveable(state.account?.contextScope) { mutableStateOf(false) }
    if (!linksPromptDone && needsLinksPrompt(state, vm.debugOnboarding) && inGroup && selected == GroupTab.Chat) ProfileLinksPromptSheet(vm, state) { linksPromptDone = true }
    if (rewindStartShown(explainEcho, route)) RewindStartPage(state, echoLength, personalPro,
        personalAudio.takeIf { it.scope == state.account?.requestScope } ?: PersonalRewindAudio(state.account?.requestScope, state.profile.rewindAudio.takeIf { !inFamily }),
        startPicks, { startPicks = it }, dismiss = { explainEcho = false }, pro = { go("plan/rewind") },
        seeAll = if (state.familyOnly) null else ({ vm.openGroup(null, GroupTab.Rewind.route) })) { seconds, audio ->
        explainEcho = false
        echoLength = seconds
        echoAudio = audio
        NativeBridge.setSessionLengthSeconds(context, seconds)
        val permissions = buildList {
            add(Manifest.permission.RECORD_AUDIO)
            if (context.canRequestNotificationPermission()) {
                context.noteNotificationRequest()
                add(Manifest.permission.POST_NOTIFICATIONS)
            }
        }
        microphonePermission.launch(permissions.toTypedArray())
    }
}

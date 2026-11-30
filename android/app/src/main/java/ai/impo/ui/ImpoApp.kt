package ai.impo.ui

import android.Manifest
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.browser.customtabs.CustomTabsIntent
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.layout.positionInParent
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.text.withStyle
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.compose.*
import ai.impo.BuildConfig
import ai.impo.data.*
import ai.impo.client.PushContextDecision
import ai.impo.client.SpaceNavigation
import ai.impo.client.pushContextDecision
import ai.impo.client.UnreadMark
import ai.impo.client.unreadDescription
import ai.impo.client.mainChatMark
import ai.impo.client.todayEntryMark
import ai.impo.nativebridge.NativeBridge
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

fun openWeb(context: Context, raw: String) {
    val uri = Uri.parse(raw)
    require(uri.scheme in setOf("https", "http")) { "Unsupported link" }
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

@Composable fun ImpoApp(vm: AppViewModel) {
    val auth by vm.auth.state.collectAsStateWithLifecycle()
    val state by vm.state.collectAsStateWithLifecycle()
    val phone by vm.auth.phone.collectAsStateWithLifecycle()
    var phonePromptClosed by rememberSaveable(auth.account?.id) { mutableStateOf(false) }
    val join by vm.familyJoin.collectAsStateWithLifecycle()
    val joinState = join?.state?.collectAsStateWithLifecycle()?.value
    val personalSetup by vm.personalSetup.collectAsStateWithLifecycle()
    val refusedFamilies by vm.refusedFamilies.collectAsStateWithLifecycle()
    // Someone with only a Family gets no Personal setup and no phone prompt (contracts/family-everyday.md).
    val familyOnly = state.familyOnly
    val setupShown = !state.profile.onboarded && (state.account?.development != true || vm.debugOnboarding)
    val login = auth.account
    val recording by NativeBridge.recording.collectAsStateWithLifecycle()
    val rewindActive = login != null && NativeBridge.rewindBelongsTo(login.id) && (recording.isRecording || recording.isPaused)
    var rewindRoute by remember(login?.requestScope) { mutableStateOf<String?>(null) }
    var confirmStop by remember(login?.requestScope, recording.sessionId, rewindActive) { mutableStateOf(false) }
    AccountDeletionStatusDialog(vm)
    Surface(Modifier.fillMaxSize().frostedBackground(), color = androidx.compose.ui.graphics.Color.Transparent, contentColor = Ink) {
        when {
            auth.loading -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { ImpoLoadingIndicator() }
            auth.account == null -> WelcomeScreen(vm)
            // Another sign-in: nothing of the earlier account shows. A switch keeps the same account, and its new
            // space draws as soon as its state is built from memory or this device.
            state.account?.id != auth.account?.id -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { ImpoLoadingIndicator() }
            // iOS AccountAccessView: a spinner and a muted line while restoring; on failure an h1, the message, Try again and Sign out.
            !state.profileReady -> Column(Modifier.fillMaxSize().safeDrawingPadding().padding(24.dp), verticalArrangement = Arrangement.spacedBy(20.dp, Alignment.CenterVertically),
                horizontalAlignment = Alignment.CenterHorizontally) {
                val failure = state.errors["profile"]?.takeIf { "profile" !in state.busy }
                if (failure == null) {
                    ImpoLoadingIndicator()
                    Text("Restoring your account…", style = MaterialTheme.typography.bodyLarge.copy(lineHeight = 24.sp), color = Muted)
                } else {
                    Text("Restore your account", style = MaterialTheme.typography.headlineLarge, color = Ink)
                    Text(failure, style = MaterialTheme.typography.bodyLarge.copy(lineHeight = 24.sp), color = Muted, textAlign = androidx.compose.ui.text.style.TextAlign.Center)
                    PrimaryCapsule("Try again", vm::retryProfile)
                    QuietCapsule("Sign out", vm::signOut)
                }
            }
            // Setting up an own agent, offered by the switch to someone with only a Family; closing returns to it.
            personalSetup && state.activeFamily == null && join == null -> key(state.account?.contextScope) { OnboardingScreen(vm, state, close = vm::closePersonalSetup) { phonePromptClosed = true } }
            !familyOnly && !setupShown && join == null && state.account?.development != true && phone?.shouldPrompt == true && !phonePromptClosed -> key(state.account?.contextScope) {
                AddPhoneScreen(remember { vm.auth.addPhoneFlow() }, prompt = true) { phonePromptClosed = true }
            }
            !familyOnly && setupShown && join == null -> key(state.account?.contextScope) { OnboardingScreen(vm, state) { phonePromptClosed = true }; FamilyNoticeAlert(vm) }
            // Someone with only a Family waits for it here; with no Family either, they set up.
            familyOnly && state.activeFamily == null -> {
                // None to enter: no Family, or only ones that refused during this launch (they are not entered again).
                val none = state.familyLoaded && ai.impo.client.familyOnlyOwner(state.contexts, state.family, refusedFamilies) == null
                if (none && setupShown && join == null) key(state.account?.contextScope) { OnboardingScreen(vm, state) { phonePromptClosed = true }; FamilyNoticeAlert(vm) }
                else if (none) key(state.account?.contextScope) { SignedInApp(vm, state, rewindRoute, { rewindRoute = null }, { confirmStop = true }) }
                else { FamilyLoadingScreen(vm, state); FamilyNoticeAlert(vm) }
            }
            // No AI work before the account agrees (contracts/client-protocol.md, AI data consent); unknown is not a refusal.
            state.profile.aiConsent == false -> key(state.account?.contextScope) { AiConsentGate(vm, state) }
            else -> key(state.account?.contextScope) { SignedInApp(vm, state, rewindRoute, { rewindRoute = null }, { confirmStop = true }) }
        }
        // A join shows over whatever is on screen; while the person signs in with their own account it steps aside.
        join?.let { flow ->
            if (joinState?.waitingForSignIn != true) FamilyJoinScreen(vm, state, flow) { vm.endFamilyJoin(flow) }
        }
        if (rewindActive) key(login?.requestScope) {
            FloatingRewind(recording,
                open = {
                    rewindRoute = recording.sessionId?.let { "echo-note/$it" } ?: "memories"
                    vm.switchContext(null)
                },
                pause = { if (recording.isRecording) NativeBridge.pauseEcho(vm.app) else NativeBridge.resumeEcho(vm.app) },
                stop = { confirmStop = true })
        }
    }
    if (rewindActive && confirmStop) AlertDialog(onDismissRequest = { confirmStop = false }, title = { Text("Stop Rewind?") },
        text = { Text("Impo finishes the notes from what it heard so far.") },
        confirmButton = { TextButton(onClick = { confirmStop = false; NativeBridge.stopEcho(vm.app) }, Modifier.testTag("echo.stop.confirm")) { Text("Stop Rewind") } },
        dismissButton = { TextButton(onClick = { confirmStop = false }) { Text("Keep going") } })
    if (auth.account != null && state.account?.id == auth.account?.id && state.profileReady) FamilyLocationReporting(vm, state)
    // So does the copy of the photos the person shares with it (contracts/family-everyday.md, Shared photos).
    if (auth.account != null && state.account?.id == auth.account?.id && state.profileReady) FamilyLibrarySharing(vm, state)
    LaunchedEffect(join, joinState?.step, joinState?.waitingForSignIn, auth.account?.id, state.profileReady) {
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
    AlertDialog(onDismissRequest = vm::dismissContextNotice, title = { Text(ai.impo.client.FamilyText.family) }, text = { Text(text) },
        confirmButton = { TextButton(vm::dismissContextNotice) { Text("OK") } }, modifier = Modifier.testTag("family.notice"))
}
@Composable private fun FamilyLoadingScreen(vm: AppViewModel, state: AppState) {
    Column(Modifier.fillMaxSize().safeDrawingPadding().padding(24.dp).testTag("family.opening"), verticalArrangement = Arrangement.spacedBy(16.dp, Alignment.CenterVertically),
        horizontalAlignment = Alignment.CenterHorizontally) {
        val failure = (state.errors["family"] ?: state.errors["familyContexts"])?.takeIf { "family" !in state.busy && "familyContexts" !in state.busy }
        if (failure == null) {
            ImpoLoadingIndicator()
            Text("Opening your group…", style = MaterialTheme.typography.bodyLarge, color = Muted)
        } else {
            Text(failure, style = MaterialTheme.typography.bodyLarge, color = Muted, textAlign = androidx.compose.ui.text.style.TextAlign.Center)
            PrimaryCapsule("Try again", { vm.refreshContexts(); vm.refreshFamily() })
            QuietCapsule("Sign out", vm::signOut)
        }
    }
}
@Composable private fun WelcomeScreen(vm: AppViewModel) {
    val auth by vm.auth.state.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val join by vm.familyJoin.collectAsStateWithLifecycle()
    val waitingJoin = join?.state?.collectAsStateWithLifecycle()?.value?.takeIf { it.waitingForSignIn }
    // The brand cover opens a signed-out visit; "Let's begin" continues to sign-in, as on iOS. A join waiting for
    // sign-in goes straight to it.
    var begun by rememberSaveable { mutableStateOf(false) }
    val focused = androidx.compose.ui.platform.LocalWindowInfo.current.isWindowFocused
    LaunchedEffect(focused, begun, join) { vm.welcomeInviteFocus(focused && !begun && join == null) }
    DisposableEffect(vm) { onDispose { vm.welcomeInviteFocus(false) } }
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
    androidx.activity.compose.BackHandler(enabled = connecting == null) { begun = false; error = null }
    fun signIn(provider: SignInProvider) {
        connecting = provider
        error = null
        scope.launch {
            try { vm.auth.signIn(provider) }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (failure: Exception) { error = failure.message }
            finally { connecting = null }
        }
    }
    Column(Modifier.fillMaxSize().safeDrawingPadding().imePadding().verticalScroll(rememberScrollState()).padding(horizontal = 22.dp, vertical = 24.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)) {
        // iOS login: the mark tile, "Let's begin" in the display style, then phone, or, Google, Apple and email.
        Spacer(Modifier.height(24.dp))
        BrandTile(64.dp)
        Text("Let's begin", style = MaterialTheme.typography.headlineLarge.copy(fontSize = 39.sp, lineHeight = 43.sp, letterSpacing = (-1.75).sp), color = Ink,
            modifier = Modifier.padding(top = 14.dp).semantics { heading() })
        // Came here from an invite code: say what the sign-in is for.
        waitingJoin?.invite?.family?.name?.let { family ->
            Text("Sign in to join $family. Any way below works.", style = MaterialTheme.typography.bodyLarge, color = Muted, modifier = Modifier.testTag("auth.join"))
        }
        Spacer(Modifier.height(28.dp))
        ErrorNotice(error ?: auth.error)
        PhoneSignInSection(phoneSignIn, enabled = connecting == null)
        Text("or", color = Muted, style = MaterialTheme.typography.labelMedium, modifier = Modifier.align(Alignment.CenterHorizontally))
        // Android: Google first; Apple stays for accounts made with Apple on iPhone, on the same secondary well.
        Button({ signIn(SignInProvider.Google) }, Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("auth.google"), enabled = connecting == null,
            shape = androidx.compose.foundation.shape.CircleShape, colors = ButtonDefaults.buttonColors(containerColor = Sage, contentColor = Ink)) {
            // iOS draws the Google "G" as a bold letter with a sweep of the brand colours.
            Text("G", fontSize = 22.sp, fontWeight = androidx.compose.ui.text.font.FontWeight.Bold, style = androidx.compose.ui.text.TextStyle(brush = androidx.compose.ui.graphics.Brush.sweepGradient(
                listOf(androidx.compose.ui.graphics.Color(0xFF4285F4), androidx.compose.ui.graphics.Color(0xFF34A853), androidx.compose.ui.graphics.Color(0xFFFBBC05),
                    androidx.compose.ui.graphics.Color(0xFFEA4335), androidx.compose.ui.graphics.Color(0xFF4285F4)))))
            Spacer(Modifier.width(10.dp))
            Text(if (connecting == SignInProvider.Google) "Opening Google…" else "Continue with Google", style = MaterialTheme.typography.labelLarge.copy(fontSize = 16.sp))
        }
        Button({ signIn(SignInProvider.Apple) }, Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("auth.apple"), enabled = connecting == null,
            shape = androidx.compose.foundation.shape.CircleShape, colors = ButtonDefaults.buttonColors(containerColor = Sage, contentColor = Ink)) {
            Text(if (connecting == SignInProvider.Apple) "Opening Apple…" else "Continue with Apple", style = MaterialTheme.typography.labelLarge.copy(fontSize = 16.sp))
        }
        TextButton({ error = null; passwordSignIn = vm.auth.passwordSignInFlow() }, Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("auth.emailLogin"), enabled = connecting == null,
            shape = androidx.compose.foundation.shape.CircleShape, colors = ButtonDefaults.textButtonColors(contentColor = Ink)) {
            Icon(ImpoIcons.Mail, null, Modifier.size(17.dp)); Spacer(Modifier.width(8.dp)); Text("Sign in with email", style = MaterialTheme.typography.labelLarge.copy(fontSize = 16.sp))
        }
        TextButton({ join?.let(vm::endFamilyJoin); vm.startFamilyJoin() }, Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("auth.joinCode"), enabled = connecting == null,
            shape = androidx.compose.foundation.shape.CircleShape, colors = ButtonDefaults.textButtonColors(contentColor = Ink)) {
            Icon(ImpoIcons.Users, null, Modifier.size(17.dp)); Spacer(Modifier.width(8.dp)); Text("Join a group with a code", style = MaterialTheme.typography.labelLarge.copy(fontSize = 16.sp))
        }
        Text(androidx.compose.ui.text.buildAnnotatedString {
            append("By proceeding to use Impo, you agree to our ")
            withStyle(androidx.compose.ui.text.SpanStyle(fontWeight = androidx.compose.ui.text.font.FontWeight.Bold)) { append("terms of use") }
            append(" and acknowledge that you have read our ")
            withStyle(androidx.compose.ui.text.SpanStyle(fontWeight = androidx.compose.ui.text.font.FontWeight.Bold)) { append("privacy policy") }
            append(".")
        }, color = Muted, style = MaterialTheme.typography.labelMedium, modifier = Modifier.padding(top = 10.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            TextButton(onClick = { openWeb(context, "https://impo.ai/privacy/") }, colors = ButtonDefaults.textButtonColors(contentColor = Ink)) { Text("Privacy") }
            TextButton(onClick = { openWeb(context, "https://impo.ai/terms/") }, colors = ButtonDefaults.textButtonColors(contentColor = Ink)) { Text("Terms") }
        }
        if (BuildConfig.DEBUG) {
            TextButton(onClick = { development = !development }, colors = ButtonDefaults.textButtonColors(contentColor = Muted)) { Text("Developer connection") }
            if (development) {
                StudyField(endpoint, { endpoint = it }, "Local API URL", Modifier.testTag("auth.endpoint"), supporting = "Connects to an explicitly configured local development server.")
                SecondaryCapsule("Connect local server", { scope.launch { runCatching { vm.auth.connectDevelopment(endpoint) }.onFailure { error = it.message } } }, Modifier.testTag("auth.development"))
            }
        }
    }
}
@Composable internal fun OnboardingScreen(vm: AppViewModel, state: AppState, close: (() -> Unit)? = null, onStart: () -> Unit) {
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
            allow = { complete(true) }, notNow = close ?: vm::signOut)
    } else {
        if (close != null) androidx.activity.compose.BackHandler(enabled = !saving, onBack = close)
        Box(Modifier.fillMaxSize().safeDrawingPadding().padding(24.dp)) {
            val error = state.errors["profile"]
            Column(Modifier.align(Alignment.Center), horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(16.dp)) {
                if (!saving && error != null) {
                    ErrorNotice(error)
                    PrimaryCapsule("Try again", { complete(null) })
                    if (close != null) QuietCapsule("Not now", close)
                } else {
                    ImpoLoadingIndicator()
                    Text("Opening your chat…", color = Muted)
                }
            }
        }
    }
}
/**
 * Main Chat shows its unread count and Today a dot for new posts (contracts/read-state.md, Unread marks); after a switch,
 * until the new space's read answers, both come from the last answer (Spaces, Switching).
 */
internal fun unreadEntry(route: String, state: AppState): UnreadMark = when (route) {
    "chat" -> state.readState.mainChatMark(state.sessions, state.account?.context?.ownerId)
    "brief" -> state.readState.todayEntryMark(state.readStateLoaded, state.account?.context?.ownerId)
    "gadgets" -> ai.impo.client.chatMark(state.marks.gadgets)
    else -> UnreadMark.None
}
private data class MainTab(val route: String, val label: String, val icon: androidx.compose.ui.graphics.vector.ImageVector)
private val allTabs = listOf(MainTab("chat", "Main Chat", ImpoIcons.MessageCircle), MainTab("brief", ai.impo.client.FeatureNames.moments, ImpoIcons.Aperture))
private fun dockTabs(family: Boolean) = SpaceNavigation.dockTabs(family).map { route -> allTabs.first { it.route == route } }
/** The same app for Personal and every Family (contracts/family-everyday.md, One app, one owner at a time). */
@Composable internal fun SignedInApp(vm: AppViewModel, state: AppState, rewindRoute: String?, consumeRewindRoute: () -> Unit, stopEcho: () -> Unit) {
    val context = LocalContext.current
    val inFamily = state.activeFamily != null
    val tabs = remember(inFamily) { dockTabs(inFamily) }
    val rootPages = remember(inFamily) { SpaceNavigation.rootPages(inFamily).toCollection(linkedSetOf()) }
    val nav = rememberNavController()
    val backStack by nav.currentBackStackEntryAsState()
    val route = backStack?.destination?.route ?: "chat"
    LaunchedEffect(route) { vm.familyHomeOnScreen.value = route == SpaceNavigation.LOCATION }
    DisposableEffect(Unit) { onDispose { vm.familyHomeOnScreen.value = false } }
    LaunchedEffect(route, state.account?.development) { vm.app.analytics.screen(if (state.account?.development == true) null else route) }
    DisposableEffect(Unit) { onDispose { vm.app.analytics.screen(null) } }
    var drawerOpen by remember { mutableStateOf(false) }
    var newTask by remember { mutableStateOf(false) }
    LaunchedEffect(route) {
        drawerOpen = route == "chat" && vm.debugSidebar
        vm.debugSidebar = false
    }
    val recording by NativeBridge.recording.collectAsStateWithLifecycle()
    var explainEcho by remember { mutableStateOf(false) }
    var microphoneDenied by remember { mutableStateOf(false) }
    var echoLength by remember { mutableStateOf(NativeBridge.sessionLengthSeconds(context)) }
    val microphonePermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { grants ->
        if (inFamily || state.account?.contextScope != vm.auth.state.value.account?.contextScope) return@rememberLauncherForActivityResult
        if (grants[Manifest.permission.RECORD_AUDIO] == true) {
            microphoneDenied = false
            val seconds = if (state.profile.planPro) echoLength else minOf(echoLength, NativeBridge.freeMaxLengthSeconds)
            NativeBridge.startEcho(context, state.profile.recordingLocation, seconds)
        } else microphoneDenied = true
    }
    val requestEcho: () -> Unit = { microphoneDenied = false; echoLength = NativeBridge.sessionLengthSeconds(context); explainEcho = true }
    // Nothing opens Rewind in a Family, nor Location in Personal (SpaceNavigation.route).
    val go: (String) -> Unit = { asked -> drawerOpen = false; val target = SpaceNavigation.route(asked, inFamily)
        if (target == "new-task") newTask = true else nav.navigate(target) {
            if (target in rootPages) { popUpTo("chat") { saveState = true }; restoreState = true }
            launchSingleTop = true
        } }
    LaunchedEffect(rewindRoute, inFamily) {
        if (rewindRoute != null && !inFamily && state.account?.contextScope == vm.auth.state.value.account?.contextScope) {
            go(rewindRoute)
            consumeRewindRoute()
        }
    }
    val pushRoute by vm.app.push.route.collectAsStateWithLifecycle()
    LaunchedEffect(pushRoute, state.contexts, state.familyOnly) {
        pushRoute?.let { route ->
            // Someone with only a Family has no Personal space to open: a Family alert opens the Family page, an
            // alert of another space nothing.
            if (state.familyOnly) {
                if (!inFamily) return@LaunchedEffect
                if (route.category == "family") { go("family"); vm.app.push.consumeRoute(); return@LaunchedEffect }
                if (!route.ownerId.equals(state.activeFamily?.ownerId, ignoreCase = true)) { vm.app.push.consumeRoute(); return@LaunchedEffect }
            }
            // An alert of another context switches to it first (contracts/family.md, Notifications); this screen then
            // recomposes for the new context and opens the alert there.
            when (val decision = pushContextDecision(route.ownerId, state.activeFamily?.ownerId, state.contexts)) {
                PushContextDecision.Wait -> return@LaunchedEffect
                PushContextDecision.Drop -> { vm.app.push.consumeRoute(); return@LaunchedEffect }
                is PushContextDecision.Switch -> { vm.switchContext(decision.context); return@LaunchedEffect }
                PushContextDecision.Open -> Unit
            }
            when (route.category) {
                "chat" -> go("chat")
                "tasks", "scheduledTasks" -> go("task/${route.targetId}")
                // A fired one-time reminder is gone; the list is the fallback.
                "reminders" -> { go("scheduled-tasks"); vm.openReminder(route.targetId) { go("schedule/$it") } }
                "brief" -> { vm.openNotificationBrief(route.targetId); go("brief") }
                // Opens the gadget when it is in the list (someone joined it), else Gadgets with its invites.
                "gadgets" -> { vm.openGadget.value = route.targetId; go("gadgets") }
                // An invite (target: the invite) or a join (target: the Family) opens Family settings.
                "family" -> go("family")
            }
            vm.app.push.consumeRoute()
        }
    }
    // Something shared from another app opens Main Chat, whose composer takes it.
    val shared by vm.share.collectAsStateWithLifecycle()
    LaunchedEffect(shared) { if (shared != null) go("chat") }
    ShareSpaceChoice(vm, state)
    val back: () -> Unit = { nav.popBackStack() }
    ChatDrawer(open = drawerOpen, onOpenChange = { drawerOpen = it }, enabled = route in rootPages,
        sidebar = { ChatSidebar(vm, state, go, onScreen = route, onNewTask = { drawerOpen = false; newTask = true }, onClose = { drawerOpen = false },
            rewindActive = recording.isRecording || recording.isPaused, onRewind = {
                drawerOpen = false
                if (recording.isRecording || recording.isPaused) stopEcho() else requestEcho()
            }) }) {
    CompositionLocalProvider(LocalPageCovered provides newTask) {
    Scaffold(containerColor = androidx.compose.ui.graphics.Color.Transparent, contentWindowInsets = WindowInsets.safeDrawing,
        bottomBar = { if (route in rootPages) {
            // iOS dock: a floating glass capsule on the page paper, which also fills the gesture area. A Family's has
            // Main Chat, Location raised in the middle, and Today; Gadgets opens from the sidebar, with no pill.
            Surface(color = androidx.compose.ui.graphics.Color.Transparent, modifier = Modifier.fillMaxWidth().frostedBackground(24.dp)) {
                Column(Modifier.navigationBarsPadding().padding(start = 14.dp, end = 14.dp, top = 8.dp, bottom = 4.dp)) {
                    LiquidDock(tabs, route, middle = SpaceNavigation.DOCK_MIDDLE, unread = { tab -> if (route == tab.route) UnreadMark.None else unreadEntry(tab.route, state) }, select = { go(it.route) }) {
                        if (inFamily) LocationDockButton(route == SpaceNavigation.LOCATION) { go(SpaceNavigation.LOCATION) }
                        else EchoDockButton(recording.isRecording || recording.isPaused) {
                            if (recording.isRecording || recording.isPaused) stopEcho() else requestEcho()
                        }
                    }
                }
            }
        } }) { padding ->
        // The Scaffold's padding already holds the dock (root pages) or the safe insets with the keyboard (other pages):
        // consumed here, so a page's imePadding adds only the part of the keyboard not covered yet. Without it the
        // composer stood one dock height above the keyboard (2026-11-22).
        Column(Modifier.padding(padding).consumeWindowInsets(padding).fillMaxSize()) {
            ContextNotice(vm)
            ErrorNotice(state.errors["profile"], if ("profile" !in state.busy) vm::retryProfile else null)
            ErrorNotice(if (microphoneDenied) "Microphone access is off. Enable it in Android Settings → Impo to start Rewind." else recording.message)
            Box(Modifier.weight(1f)) {
            RetainedTabHost(route, rootPages, Modifier.fillMaxSize()) { tab, visible ->
                // Inactive pages keep the last displayed snapshot and stop lifecycle-aware collectors.
                var displayed by remember { mutableStateOf(state) }
                if (visible) displayed = state
                val visibleNow by rememberUpdatedState(visible)
                val latestGo by rememberUpdatedState(go)
                val pageGo = remember { { target: String -> if (visibleNow) latestGo(target) } }
                when (tab) {
                    "chat" -> ChatScreen(vm, displayed, pageGo, onOpenSidebar = { if (visibleNow) drawerOpen = true }, interactive = visible && !drawerOpen,
                        rewindActive = recording.isRecording || recording.isPaused, startRewind = { if (visibleNow) { requestEcho(); go("memories") } }, sidebarOpen = drawerOpen)
                    "brief" -> BriefScreen(vm, displayed, pageGo)
                    "gadgets" -> GadgetsScreen(vm, displayed, pageGo)
                    "memories" -> RewindScreen(vm, displayed, pageGo, requestEcho, stopEcho)
                    SpaceNavigation.LOCATION -> FamilyLocationScreen(vm, displayed, pageGo, openSidebar = { if (visibleNow) drawerOpen = true }, sidebarOpen = drawerOpen)
                }
            }
            NavHost(nav, "chat", Modifier.fillMaxSize()) {
                // Navigation still owns history/deep links; root page compositions live in the retained host.
                composable("chat") { }
                composable("brief") { }
                composable("scheduled-tasks") { ScheduledTasksScreen(vm, state, go, back) }
                composable("schedule/{id}") { entry -> ScheduledTaskEditor(vm, state, entry.arguments?.getString("id")!!, go, back) }
                composable("memories") { }
                composable("gadgets") { }
                composable(SpaceNavigation.LOCATION) { }
                composable("family-gadget/{id}") { entry ->
                    val destination = GadgetNavigation.fromFamilyHome(entry.arguments?.getString("id")!!)
                    GadgetsScreen(vm, state, go, page = destination,
                        onBack = { if (!nav.popBackStack()) go(destination.returnRoute) })
                }
                composable("gadget-live/{id}") { entry ->
                    val id = entry.arguments?.getString("id")!!
                    // The gadget list is refreshed by the Gadgets tab; a Live outlives one refresh, so the entry keeps the last known gadget.
                    val gadget = remember(id) { state.gadgets.firstOrNull { it.pairingId == id } }
                    if (gadget == null) LaunchedEffect(id) { back() } else GadgetLiveScreen(gadget, ticket = { vm.gadgetLiveTicket(gadget) }, back = back)
                }
                composable("call/{taskId}/{name}") { entry ->
                    CallScreen(entry.arguments?.getString("name") ?: "Conversation", socket = { vm.callTicket(entry.arguments?.getString("taskId")).socketUrl }, back = back, doneLabel = "Back to conversation")
                }
                composable("call") { CallScreen(state.profile.assistantName, socket = { vm.callTicket().socketUrl }, back = back) }
                composable("about-you") { AboutYouScreen(vm, state, go, back) }
                composable("memory-category") { Column { PageHeader(state.memoryCategory?.let(::memoryCategoryTitle) ?: "All Memories", back = back, space = settingsSpaceTitle(state.spaceName)); AboutYou(vm, state, go) } }
                composable("rewind-settings") { SettingsScreen(vm, state, go, back, section = "rewind") }
                composable("notifications") { SettingsScreen(vm, state, go, back, section = "notifications") }
                composable("language-region") { Column(Modifier.fillMaxSize()) {
                    PageHeader("Language & region", back = back, space = settingsSpaceTitle(state.spaceName))
                    Column(Modifier.frostedScrollEdges().verticalScroll(rememberScrollState()).imePadding().padding(horizontal = 22.dp, vertical = 12.dp)) {
                        LanguageRegionForm(vm, state)
                        CityForm(vm, state, agentReference(state.profile))
                    }
                } }
                composable("saved-logins") { Column(Modifier.fillMaxSize()) {
                    PageHeader("Saved logins", back = back, space = settingsSpaceTitle(state.spaceName))
                    SavedLoginsTab(vm, state, go)
                } }
                composable("vault/{id}") { entry -> VaultLoginEditor(vm, state, entry.arguments?.getString("id")!!, back) }
                composable("shared-links") { SharedLinksScreen(vm, state, back) }
                composable("plan") { PlanScreen(vm, state, back) }
                composable("plan/{reason}") { entry -> PlanScreen(vm, state, back, entry.arguments?.getString("reason")) }
                composable("recordings") { entry ->
                    // The index loads when this screen opens and is released when it leaves the back stack.
                    androidx.lifecycle.viewmodel.compose.viewModel(entry, "echoTimeline") { EchoTimelineLease(vm) }
                    Column { PageHeader("Original recordings", back = back); EchoTimelineScreen(vm, state, go, requestEcho) } }
                composable("settings") { SettingsScreen(vm, state, go, back) }
                composable("family") { FamilyScreen(vm, state, back, plan = { go("plan") }) }
                composable("family-create") { FamilyScreen(vm, state, back, plan = { go("plan") }, create = true) }
                composable("my-photos") { MyPhotosScreen(vm, state, back) {
                    vm.openPhotoMainChat()
                    if (state.activeFamily == null) go("chat") else go("photo-main-chat")
                } }
                composable("photo-main-chat") { PhotoMainChatScreen(vm, state, back) }
                composable("family-photos") { FamilySharedPhotosScreen(vm, state, back) }
                composable("model") { ModelScreen(vm, state, go, back) }
                composable("usage") { UsageScreen(vm, state, back) }
                composable("assistant") { AssistantProfileScreen(vm, state, go, back) }
                composable("connections") { ConnectionsScreen(vm, state, back) }
                composable("connections/{toolkit}") { entry -> ConnectionsScreen(vm, state, back, initialToolkit = entry.arguments?.getString("toolkit")) }
                composable("brief-settings") { SettingsScreen(vm, state, go, back, section = "today") }
                composable("task/{id}") { entry -> val id = entry.arguments?.getString("id")!!; OpenTaskOnce(id, { vm.state.value.account?.contextScope }, { vm.state.value.taskSession?.taskId }) { vm.openTask(id) }; TaskConversationScreen(vm, state, id, back, openBrowser = { go("browser") }, openMainChat = { go("chat") }, go = go) }
                composable("browser") { val session = remember(state.account?.contextScope) { vm.personalBrowser() }; PersonalBrowserScreen(session, back) }
                composable("echo/{id}") { entry -> val id = entry.arguments?.getString("id")!!; LaunchedEffect(id) { vm.openRecord(id) }; EchoDetailScreen(vm, state, id, back) }
                composable("echo-transcript/{id}") { entry -> EchoTranscriptScreen(vm, state, entry.arguments?.getString("id")!!, back) }
                composable("echo-note/{id}") { entry -> val id = entry.arguments?.getString("id")!!; EchoNoteScreen(vm, state, id, go, back) }
                composable("source/{brief}/{record}") { entry -> val brief = entry.arguments?.getString("brief")!!; val record = entry.arguments?.getString("record")!!; LaunchedEffect(brief, record) { vm.loadSource(brief, record) }; SourceScreen(vm, state, back) }
            }
            }
        }
    }
    }
    }
    if (newTask) NewTaskDialog(vm, state, go, onDismiss = { newTask = false })
    // An account that finished onboarding before links existed is asked once (ProfileLinksScreens.kt).
    var linksPromptDone by rememberSaveable(state.account?.contextScope) { mutableStateOf(false) }
    if (!linksPromptDone && needsLinksPrompt(state, vm.debugOnboarding) && route == "chat") ProfileLinksPromptSheet(vm, state) { linksPromptDone = true }
    if (explainEcho) RewindStartSheet(state, echoLength, { echoLength = it }, { explainEcho = false }, pro = { explainEcho = false; go("plan/rewind") }) {
        explainEcho = false
        microphonePermission.launch(buildList { add(Manifest.permission.RECORD_AUDIO); if (Build.VERSION.SDK_INT >= 33) add(Manifest.permission.POST_NOTIFICATIONS) }.toTypedArray())
    }
}
// Liquid dock (iOS 26 tab bar feel): one pill slides to the chosen tab on a soft spring, stretches and thins with its speed,
// and while a finger is down the dock swells and the pill turns to lit glass. The pill heads for the pressed tab on finger-down,
// so it is already moving before the new screen's first frame. Positions come from the laid-out tabs.
@Composable private fun LiquidDock(tabs: List<MainTab>, route: String, middle: Int, unread: (MainTab) -> UnreadMark, select: (MainTab) -> Unit, echo: @Composable RowScope.() -> Unit) {
    val slots = remember { mutableStateMapOf<String, Pair<Float, Float>>() }
    val touches = remember(tabs) { tabs.associate { it.route to androidx.compose.foundation.interaction.MutableInteractionSource() } }
    val presses = tabs.map { it.route to touches.getValue(it.route).collectIsPressedAsState() }
    val held = presses.firstOrNull { it.second.value }?.first
    val pressed = held != null
    val press by androidx.compose.animation.core.animateFloatAsState(if (pressed) 1f else 0f, androidx.compose.animation.core.spring(0.55f, 420f), label = "dock press")
    val x = remember { androidx.compose.animation.core.Animatable(0f) }
    val w = remember { androidx.compose.animation.core.Animatable(0f) }
    val slot = slots[held ?: route]
    LaunchedEffect(slot) {
        val (left, width) = slot ?: return@LaunchedEffect
        if (w.value == 0f) { x.snapTo(left); w.snapTo(width); return@LaunchedEffect }
        launch { w.animateTo(width, androidx.compose.animation.core.spring(0.6f, 240f)) }
        x.animateTo(left, androidx.compose.animation.core.spring(0.55f, 200f))
    }
    val fill = AccentMuted
    val glass = Ink
    val colors = LocalImpoColors.current
    val dockShape = androidx.compose.foundation.shape.RoundedCornerShape(32.dp)
    // iOS: the tabs sit on a 32dp glass capsule (8dp side and 6dp vertical inset); the pill is 44dp tall.
    Row(Modifier.graphicsLayer { scaleX = 1f + 0.03f * press; scaleY = scaleX }
        .fillMaxWidth().impoGlass(colors, dockShape)
        .padding(horizontal = 8.dp, vertical = 6.dp)
        .drawBehind {
            if (w.value == 0f || slot == null) return@drawBehind
            val stretch = (kotlin.math.abs(x.velocity) / 5000f).coerceAtMost(0.35f)
            val width = w.value * (1f + stretch) * (1f + 0.06f * press)
            val height = 52.dp.toPx() * (1f - 0.22f * stretch) * (1f + 0.06f * press)
            val topLeft = androidx.compose.ui.geometry.Offset((x.value + w.value / 2f - width / 2f).coerceIn(0f, (size.width - width).coerceAtLeast(0f)), (size.height - height) / 2f)
            val pill = androidx.compose.ui.geometry.Size(width, height)
            val corner = androidx.compose.ui.geometry.CornerRadius(height / 2f)
            drawRoundRect(fill, topLeft, pill, corner)
            val lit = (press + stretch * 2f).coerceAtMost(1f)
            if (lit > 0f) {
                drawRoundRect(glass.copy(alpha = 0.07f * lit), topLeft, pill, corner)
                drawRoundRect(glass.copy(alpha = 0.16f * lit), topLeft, pill, corner, style = androidx.compose.ui.graphics.drawscope.Stroke(1.dp.toPx()))
            }
        },
        verticalAlignment = Alignment.CenterVertically) {
        tabs.forEachIndexed { index, tab ->
            if (index == middle) echo()
            val chosen = route == tab.route
            val mark = unread(tab)
            Box(Modifier.weight(1f).height(56.dp)
                .onPlaced { slots[tab.route] = it.positionInParent().x to it.size.width.toFloat() }
                .clickable(touches.getValue(tab.route), indication = null) { select(tab) }
                .testTag("nav.${tab.route}").semantics { selected = chosen; contentDescription = unreadDescription(tab.label, mark) },
                contentAlignment = Alignment.Center) {
                Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Box(Modifier.size(26.dp), contentAlignment = Alignment.Center) {
                    Icon(tab.icon, null, Modifier.size(20.dp), tint = if (chosen) Ink else colors.iconStrong)
                    // iOS overlay offsets on the 44dp icon frame: badge (2, 3), dot (-6, 7).
                    UnreadIndicator(mark, Modifier.align(Alignment.TopEnd).offset(x = if (mark is UnreadMark.Count) 2.dp else (-6).dp, y = if (mark is UnreadMark.Count) 3.dp else 7.dp)
                        .testTag("nav.${tab.route}.unread"))
                }
                Text(tab.label, fontSize = 10.sp, lineHeight = 13.sp, fontWeight = if (chosen) androidx.compose.ui.text.font.FontWeight.SemiBold else androidx.compose.ui.text.font.FontWeight.Normal, maxLines = 1, color = colors.iconStrong)
                }
            }
        }
    }
}
/** A Family's middle button, raised like Rewind's in Personal: the Home tab, the Family's home page and where its people are (contracts/family-everyday.md, Map). */
@Composable private fun RowScope.LocationDockButton(selected: Boolean, onClick: () -> Unit) {
    val colors = LocalImpoColors.current
    val scale by androidx.compose.animation.core.animateFloatAsState(if (selected) 1.04f else 1f, androidx.compose.animation.core.spring(0.6f, 500f), label = "location")
    Box(Modifier.weight(1f).height(56.dp), contentAlignment = Alignment.Center) {
        Box(Modifier.size(54.dp).graphicsLayer { scaleX = scale; scaleY = scale }.clip(androidx.compose.foundation.shape.CircleShape)
            .background(colors.forest.copy(alpha = if (selected) .22f else 0f)), contentAlignment = Alignment.Center) {
            Surface(onClick = onClick, color = colors.forest, contentColor = colors.onForest, shape = androidx.compose.foundation.shape.CircleShape,
                shadowElevation = if (selected) 6.dp else 3.dp,
                modifier = Modifier.size(48.dp).testTag("nav.location").semantics { contentDescription = "Home"; this.selected = selected }) {
                Box(contentAlignment = Alignment.Center) { Icon(ImpoIcons.House, null, Modifier.size(22.dp)) }
            }
        }
    }
}
@Composable private fun RowScope.EchoDockButton(active: Boolean, onClick: () -> Unit) {
    // iOS: a 44dp circle in the middle slot; the unchanged Rewind mark on a light neutral well, a running Rewind shows Stop on forest.
    val colors = LocalImpoColors.current
    Box(Modifier.weight(1f).height(56.dp), contentAlignment = Alignment.Center) {
        Surface(onClick = onClick, color = if (active) colors.forest else colors.rewindWell, contentColor = if (active) colors.onForest else colors.forest,
            shape = androidx.compose.foundation.shape.CircleShape, modifier = Modifier.size(44.dp)
            .testTag("nav.echo").semantics { contentDescription = if (active) "Stop Rewind" else "Start Rewind" }) {
            Box(contentAlignment = Alignment.Center) {
                if (active) Icon(ImpoIcons.Square, null, Modifier.size(20.dp)) else RewindMark(32.dp)
            }
        }
    }
}

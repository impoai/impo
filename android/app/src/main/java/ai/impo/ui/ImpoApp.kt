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
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.compose.*
import ai.impo.BuildConfig
import ai.impo.data.*
import ai.impo.nativebridge.NativeBridge
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

fun openWeb(context: Context, raw: String) {
    val uri = Uri.parse(raw)
    require(uri.scheme in setOf("https", "http")) { "Unsupported link" }
    CustomTabsIntent.Builder().setShowTitle(true).build().launchUrl(context, uri)
}
@Composable fun ImpoApp(vm: AppViewModel) {
    val auth by vm.auth.state.collectAsStateWithLifecycle()
    val state by vm.state.collectAsStateWithLifecycle()
    AccountDeletionStatusDialog(vm)
    Surface(Modifier.fillMaxSize(), color = Paper) {
        when {
            auth.loading -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { ImpoLoadingIndicator() }
            auth.account == null -> WelcomeScreen(vm)
            state.account?.requestScope != auth.account?.requestScope -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { ImpoLoadingIndicator() }
            !state.profileLoaded -> Column(Modifier.fillMaxSize().safeDrawingPadding().padding(28.dp), verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
                if (state.errors["profile"] == null || "profile" in state.busy) ImpoLoadingIndicator()
                Text("Restoring your account", style = MaterialTheme.typography.titleLarge, modifier = Modifier.padding(vertical = 20.dp))
                ErrorNotice(state.errors["profile"], if ("profile" !in state.busy) vm::retryProfile else null)
                if (state.errors["profile"] != null) TextButton(onClick = vm::signOut) { Text("Sign out") }
            }
            !state.profile.onboarded && state.account?.development != true -> key(state.account?.requestScope) { OnboardingScreen(vm, state) }
            else -> key(state.account?.requestScope) { SignedInApp(vm, state) }
        }
    }
}
@Composable private fun WelcomeScreen(vm: AppViewModel) {
    val auth by vm.auth.state.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    var connecting by remember { mutableStateOf<SignInProvider?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var development by rememberSaveable { mutableStateOf(false) }
    var endpoint by rememberSaveable { mutableStateOf("http://10.0.2.2:3011") }
    var passwordSignIn by remember { mutableStateOf<PasswordSignInFlow?>(null) }
    passwordSignIn?.let { flow ->
        PasswordSignInScreen(flow) { passwordSignIn = null }
        return
    }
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
    Column(Modifier.fillMaxSize().safeDrawingPadding().imePadding().verticalScroll(rememberScrollState()).padding(28.dp), verticalArrangement = Arrangement.spacedBy(20.dp)) {
        Spacer(Modifier.height(32.dp))
        AssistantAvatar(3, 80)
        Text("Meet Impo,", style = MaterialTheme.typography.headlineLarge)
        Text("A proactive agent, always around you.", color = Muted, style = MaterialTheme.typography.bodyLarge)
        ErrorNotice(error ?: auth.error)
        if (error == null && auth.waitlisted) Button(onClick = { openWeb(context, WAITLIST_URL) },
            modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp).testTag("auth.waitlist")) { Text("Join the waitlist") }
        Button(onClick = { signIn(SignInProvider.Google) }, enabled = connecting == null,
            modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp).testTag("auth.google")) {
            Text(if (connecting == SignInProvider.Google) "Opening Google…" else "Continue with Google")
        }
        OutlinedButton(onClick = { signIn(SignInProvider.Apple) }, enabled = connecting == null,
            modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp).testTag("auth.apple")) {
            Text(if (connecting == SignInProvider.Apple) "Opening Apple…" else "Continue with Apple")
        }
        OutlinedButton(onClick = { error = null; passwordSignIn = vm.auth.passwordSignInFlow() }, enabled = connecting == null,
            modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp).testTag("auth.emailLogin")) { Text("Sign in with email") }
        Text("By proceeding to use Impo, you agree to our terms of use and acknowledge that you have read our privacy policy.", color = Muted, style = MaterialTheme.typography.bodySmall)
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            TextButton(onClick = { openWeb(context, "https://impo.ai/privacy/") }) { Text("Privacy") }
            TextButton(onClick = { openWeb(context, "https://impo.ai/terms/") }) { Text("Terms") }
        }
        if (BuildConfig.DEBUG) {
            TextButton(onClick = { development = !development }) { Text("Developer connection") }
            if (development) {
                OutlinedTextField(endpoint, { endpoint = it }, label = { Text("Local API URL") }, singleLine = true, modifier = Modifier.fillMaxWidth().testTag("auth.endpoint"))
                Text("Connects to an explicitly configured local development server.", color = Muted, style = MaterialTheme.typography.bodySmall)
                OutlinedButton(onClick = { scope.launch { runCatching { vm.auth.connectDevelopment(endpoint) }.onFailure { error = it.message } } }, modifier = Modifier.testTag("auth.development")) { Text("Connect local server") }
            }
        }
    }
}
@Composable private fun OnboardingScreen(vm: AppViewModel, state: AppState) {
    var consent by rememberSaveable { mutableStateOf(false) }
    var connections by rememberSaveable { mutableStateOf(false) }
    if (!consent) Column(Modifier.fillMaxSize().safeDrawingPadding().verticalScroll(rememberScrollState()).padding(24.dp), verticalArrangement = Arrangement.spacedBy(20.dp)) {
        Text("AI Data Processing Notice", style = MaterialTheme.typography.headlineLarge, color = Forest)
        listOf(
            "What Data We Send" to "Your messages and selected connected data go to Impo, Rebyte, and its AI model providers, including OpenAI, to answer requests. Google Gemini processes voice audio and creates memory search embeddings.",
            "How Your Data Is Used" to "Impo stores your conversations. Rebyte and its AI model providers also process saved messages, completed Rewind transcripts and conversation history in background Brief and memory jobs. Include only information you want to share.",
            "Your Connections" to "Calendar and Health use Android\u2019s permission screens. Gmail and other apps connect through their own sign-in screens. When you ask about connected data, selected results go to Impo and its AI service. Every connection is optional.",
            "Your Choice" to "Continue only with information you want to include in the conversation. You can cancel to return to the welcome screen.",
        ).forEach { (title, text) ->
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(title, style = MaterialTheme.typography.titleMedium)
                Text(text, color = Muted, style = MaterialTheme.typography.bodyMedium)
            }
        }
        Text("By tapping I Agree, you allow this AI processing of the information you choose to share.", color = Muted, style = MaterialTheme.typography.bodySmall)
        Button(onClick = { consent = true }, modifier = Modifier.fillMaxWidth()) { Text("I Agree") }
        TextButton(onClick = vm::signOut) { Text("Cancel") }
    } else if (connections) {
        ConnectionsScreen(vm, state, back = { connections = false }, onContinue = {
            vm.saveProfile(vm.state.value.profile.copy(onboarded = true))
        })
    } else PersonalizeScreen(state.profile, saving = "profile" in state.busy, error = state.errors["profile"]) {
        vm.saveProfile(it, onSaved = { connections = true })
    }
}
@Composable fun PersonalizeScreen(profile: UserSettings, saving: Boolean = false, error: String? = null,
    buttonLabel: String = "Continue", save: (UserSettings) -> Unit) {
    var name by rememberSaveable { mutableStateOf(profile.displayName) }
    var assistant by rememberSaveable { mutableStateOf(profile.assistantName) }
    var avatar by rememberSaveable { mutableIntStateOf(profile.avatar) }
    Column(Modifier.fillMaxSize().safeDrawingPadding().imePadding().verticalScroll(rememberScrollState()).padding(24.dp), verticalArrangement = Arrangement.spacedBy(22.dp)) {
        Spacer(Modifier.height(16.dp))
        AssistantAvatar(avatar, 96)
        Text(if (name.isBlank()) "Nice to meet you." else "Nice to meet you, ${name.trim()}.", style = MaterialTheme.typography.headlineLarge, color = Forest)
        Text("I'd like a name too. What would you call me?", style = MaterialTheme.typography.titleLarge, color = Forest)
        OutlinedTextField(name, { name = it.take(100) }, label = { Text("Your name") }, singleLine = true, modifier = Modifier.fillMaxWidth().testTag("onboarding.name"))
        OutlinedTextField(assistant, { assistant = it.take(30) }, label = { Text("Name your agent") }, singleLine = true, modifier = Modifier.fillMaxWidth().testTag("onboarding.assistant"))
        TextButton(onClick = { assistant = listOf("Momo", "Luna", "Nova", "Milo", "Sora", "Cleo").filter { it != assistant }.random() }, modifier = Modifier.testTag("onboarding.surprise")) { Text("Surprise me") }
        Text("Pick a look for ${assistant.trim().ifEmpty { "Momo" }}!", style = MaterialTheme.typography.titleLarge)
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) { avatarChoices.forEach { index ->
            Surface(Modifier.testTag("onboarding.avatar.$index").semantics { contentDescription = "${avatarNames[index]} avatar"; selected = avatar == index }
                .clickable { avatar = index }, shape = MaterialTheme.shapes.medium, color = if (avatar == index) Sage else Paper) { AssistantAvatar(index, 48) }
        } }
        ErrorNotice(error)
        Button(onClick = { save(profile.copy(displayName = name.trim(), assistantName = assistant.trim().ifEmpty { "Momo" }, avatar = avatar)) }, enabled = !saving,
            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("onboarding.continue")) { Text(if (saving) "Saving…" else buttonLabel) }
    }
}
private data class MainTab(val route: String, val label: String, val icon: androidx.compose.ui.graphics.vector.ImageVector)
private val tabs = listOf(MainTab("chat", "Main Chat", ImpoIcons.MessageCircle), MainTab("brief", "Today", ImpoIcons.Newspaper), MainTab("gadgets", "Gadgets", ImpoIcons.Waypoints), MainTab("memories", "Rewind", ImpoIcons.History))
@Composable private fun SignedInApp(vm: AppViewModel, state: AppState) {
    val context = LocalContext.current
    val nav = rememberNavController()
    val backStack by nav.currentBackStackEntryAsState()
    val route = backStack?.destination?.route ?: "chat"
    var drawerOpen by remember { mutableStateOf(false) }
    var newTask by remember { mutableStateOf(false) }
    LaunchedEffect(route) { drawerOpen = false }
    val recording by NativeBridge.recording.collectAsStateWithLifecycle()
    var explainEcho by remember { mutableStateOf(false) }
    var microphoneDenied by remember { mutableStateOf(false) }
    var echoLength by remember { mutableStateOf(NativeBridge.sessionLengthSeconds(context)) }
    val microphonePermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { grants ->
        if (grants[Manifest.permission.RECORD_AUDIO] == true) { microphoneDenied = false; NativeBridge.startEcho(context, state.profile.recordingLocation, if (state.profile.planPro) echoLength else minOf(echoLength, NativeBridge.freeMaxLengthSeconds)) } else microphoneDenied = true
    }
    val requestEcho: () -> Unit = { microphoneDenied = false; echoLength = NativeBridge.sessionLengthSeconds(context); explainEcho = true }
    val go: (String) -> Unit = { target -> drawerOpen = false; nav.navigate(target) {
        if (tabs.any { it.route == target }) { popUpTo("chat") { saveState = true }; restoreState = true }
        launchSingleTop = true
    } }
    val pushRoute by vm.app.push.route.collectAsStateWithLifecycle()
    LaunchedEffect(pushRoute) {
        pushRoute?.let { route ->
            when (route.category) {
                "chat" -> go("chat")
                "tasks", "scheduledTasks" -> go("task/${route.targetId}")
                "brief" -> { vm.openNotificationBrief(route.targetId); go("brief") }
            }
            vm.app.push.consumeRoute()
        }
    }
    val back: () -> Unit = { nav.popBackStack() }
    ChatDrawer(open = drawerOpen, onOpenChange = { drawerOpen = it }, enabled = route == "chat",
        sidebar = { ChatSidebar(vm, state, go, onNewTask = { drawerOpen = false; newTask = true }) }) {
    Scaffold(containerColor = Paper, contentWindowInsets = WindowInsets.safeDrawing,
        bottomBar = { if (tabs.any { it.route == route }) {
            Surface(color = RaisedPaper, shape = androidx.compose.foundation.shape.RoundedCornerShape(33.dp), modifier = Modifier.navigationBarsPadding().padding(horizontal = 16.dp, vertical = 8.dp)) {
                Row(Modifier.padding(6.dp), verticalAlignment = Alignment.CenterVertically) {
                    tabs.forEachIndexed { index, tab ->
                        if (index == 2) EchoDockButton(recording.isRecording || recording.isPaused, Modifier.weight(1f)) {
                            if (recording.isRecording || recording.isPaused) NativeBridge.stopEcho(context) else requestEcho()
                        }
                        Surface(onClick = { go(tab.route) }, color = if (route == tab.route) Sage else androidx.compose.ui.graphics.Color.Transparent,
                            shape = androidx.compose.foundation.shape.RoundedCornerShape(28.dp), modifier = Modifier.weight(1f).testTag("nav.${tab.route}").semantics { selected = route == tab.route; contentDescription = tab.label }) {
                            Box(Modifier.heightIn(min = 50.dp), contentAlignment = Alignment.Center) {
                                Icon(tab.icon, null, Modifier.size(22.dp), tint = if (route == tab.route) Ink else Muted)
                            }
                        }
                    }
                }
            }
        } }) { padding ->
        Column(Modifier.padding(padding).fillMaxSize()) {
            ErrorNotice(state.errors["profile"], if ("profile" !in state.busy) vm::retryProfile else null)
            ErrorNotice(if (microphoneDenied) "Microphone access is off. Enable it in Android Settings → Impo to start Rewind." else recording.message)
            if (recording.isRecording || recording.isPaused) RewindStatusBanner(recording,
                open = { go(recording.sessionId?.let { "echo-note/$it" } ?: "memories") },
                pause = { if (recording.isRecording) NativeBridge.pauseEcho(vm.app) else NativeBridge.resumeEcho(vm.app) },
                stop = { NativeBridge.stopEcho(vm.app) })
            NavHost(nav, "chat", Modifier.weight(1f)) {
                composable("chat") { ChatScreen(vm, state, go, onOpenSidebar = { drawerOpen = true }, interactive = !drawerOpen) }
                composable("brief") { BriefScreen(vm, state, go) }
                composable("scheduled-tasks") { ScheduledTasksScreen(vm, state, go, back) }
                composable("schedule/{id}") { entry -> ScheduledTaskEditor(vm, state, entry.arguments?.getString("id")!!, go, back) }
                composable("memories") { RewindScreen(vm, state, go, requestEcho) }
                composable("gadgets") { GadgetsScreen(vm, state, go) }
                composable("about-you") { AboutYouOverview(vm, state, go, back) }
                composable("memory-category") { Column { PageHeader(state.memoryCategory?.let(::memoryCategoryTitle) ?: "All Memories", back = back); AboutYou(vm, state, go) } }
                composable("rewind-settings") { SettingsScreen(vm, state, go, back, section = "rewind") }
                composable("notifications") { SettingsScreen(vm, state, go, back, section = "notifications") }
                composable("profile") { YourProfileScreen(vm, state, back) }
                composable("plan") { PlanScreen(vm, state, back) }
                composable("plan/{reason}") { entry -> PlanScreen(vm, state, back, entry.arguments?.getString("reason")) }
                composable("recordings") { Column { PageHeader("Original recordings", back = back); EchoTimelineScreen(vm, state, go, requestEcho) } }
                composable("settings") { SettingsScreen(vm, state, go, back) }
                composable("assistant") { AssistantProfileScreen(vm, state, go, back) }
                composable("connections") { ConnectionsScreen(vm, state, back) }
                composable("connections/{toolkit}") { entry -> ConnectionsScreen(vm, state, back, initialToolkit = entry.arguments?.getString("toolkit")) }
                composable("brief-settings") { BriefSettingsScreen(vm, state, back) }
                composable("task/{id}") { entry -> val id = entry.arguments?.getString("id")!!; LaunchedEffect(id) { vm.openTask(id) }; TaskConversationScreen(vm, state, id, back) }
                composable("echo/{id}") { entry -> val id = entry.arguments?.getString("id")!!; LaunchedEffect(id) { vm.openRecord(id) }; EchoDetailScreen(vm, state, id, back) }
                composable("echo-transcript/{id}") { entry -> EchoTranscriptScreen(vm, state, entry.arguments?.getString("id")!!, back) }
                composable("echo-note/{id}") { entry -> val id = entry.arguments?.getString("id")!!; EchoNoteScreen(vm, state, id, go, back) }
                composable("source/{brief}/{record}") { entry -> val brief = entry.arguments?.getString("brief")!!; val record = entry.arguments?.getString("record")!!; LaunchedEffect(brief, record) { vm.loadSource(brief, record) }; SourceScreen(vm, state, back) }
            }
        }
    }
    }
    if (newTask) NewTaskDialog(vm, state, go, onDismiss = { newTask = false })
    if (explainEcho) RewindStartSheet(state, echoLength, { echoLength = it }, { explainEcho = false }, pro = { explainEcho = false; go("plan/rewind") }) {
        explainEcho = false
        microphonePermission.launch(buildList { add(Manifest.permission.RECORD_AUDIO); if (Build.VERSION.SDK_INT >= 33) add(Manifest.permission.POST_NOTIFICATIONS) }.toTypedArray())
    }
}
@Composable private fun EchoDockButton(active: Boolean, modifier: Modifier = Modifier, onClick: () -> Unit) {
    Surface(onClick = onClick, color = Sage, shape = androidx.compose.foundation.shape.RoundedCornerShape(28.dp), modifier = modifier.heightIn(min = 50.dp)
        .testTag("nav.echo").semantics { contentDescription = if (active) "Stop Rewind" else "Start Rewind" }) {
        Box(Modifier.heightIn(min = 50.dp), contentAlignment = Alignment.Center) {
            if (active) Icon(ImpoIcons.Square, null, Modifier.size(22.dp)) else RewindMark(32.dp)
        }
    }
}

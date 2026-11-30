package ai.impo.ui

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.border
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.sp
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.unit.dp
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.health.connect.client.HealthConnectClient
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import ai.impo.BuildConfig
import ai.impo.R
import ai.impo.client.SpeechInput
import androidx.compose.ui.res.stringResource
import ai.impo.client.BriefSettings
import ai.impo.client.Connector
import ai.impo.client.reconnectNotice
import ai.impo.client.FamilyRules
import ai.impo.client.FamilyText
import ai.impo.client.SettingsText
import androidx.compose.foundation.selection.selectable
import ai.impo.client.wireTimestamp
import ai.impo.data.AppState
import ai.impo.data.AppViewModel
import ai.impo.data.UserSettings
import ai.impo.nativebridge.NativeBridge
import ai.impo.nativebridge.BriefCityReader
import kotlinx.coroutines.launch
import java.time.Instant
import java.util.UUID

/** Settings groups and native detail panels (contracts/settings.md). */
@Composable fun SettingsScreen(vm: AppViewModel, state: AppState, go: (String) -> Unit, back: () -> Unit, section: String? = null) {
    val context = LocalContext.current
    // The profile is always current (contracts/sync.md); the Saved logins row needs the Vault.
    ShowsResource(vm, state.account?.contextScope, "vault")
    ShowsResource(vm, state.account?.contextScope, "todaySettings")
    val scope = rememberCoroutineScope()
    val recording by NativeBridge.recording.collectAsStateWithLifecycle()
    val appearanceStore = (context.applicationContext as ai.impo.ImpoApplication).appearance
    val appearance by appearanceStore.appearance.collectAsStateWithLifecycle()
    val haptics = androidx.compose.ui.platform.LocalHapticFeedback.current
    val analytics = (context.applicationContext as ai.impo.ImpoApplication).analytics
    val analyticsEnabled by analytics.enabled.collectAsStateWithLifecycle()
    // Detail panels keep the index on the back stack.
    var panel by rememberSaveable(state.account?.contextScope) { mutableStateOf<String?>(null) }
    fun closePanel() { panel = if (panel == "notices") "about" else null }
    BackHandler(enabled = panel != null) { closePanel() }
    val indexScroll = androidx.compose.foundation.lazy.rememberLazyListState()
    val detailScroll = rememberSaveable(panel, section, saver = androidx.compose.foundation.lazy.LazyListState.Saver) {
        androidx.compose.foundation.lazy.LazyListState()
    }
    var signOut by remember { mutableStateOf(false) }
    var deletion by remember { mutableStateOf(false) }
    var locationConsent by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var notifications by remember { mutableStateOf(NotificationManagerCompat.from(context).areNotificationsEnabled()) }
    // Seven taps on the version line, each within two seconds of the last, switch Debug mode (contracts/internal/debug.md).
    var versionTaps by remember { mutableIntStateOf(0) }
    var lastVersionTap by remember { mutableLongStateOf(0L) }
    var debugNotice by remember { mutableStateOf<String?>(null) }
    val debugMode by vm.debug.enabled.collectAsStateWithLifecycle()
    var debug by remember { mutableStateOf(false) }
    var endpoint by rememberSaveable { mutableStateOf(state.account?.baseUrl.orEmpty()) }
    val notificationPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        notifications = NotificationManagerCompat.from(context).areNotificationsEnabled()
    }
    val locationPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { grants ->
        val granted = grants[Manifest.permission.ACCESS_COARSE_LOCATION] == true || grants[Manifest.permission.ACCESS_FINE_LOCATION] == true
        if (granted) {
            NativeBridge.setRecordingLocation(context, true)
            vm.saveProfile(vm.state.value.profile.copy(recordingLocation = true))
        } else error = "Location wasn't allowed. Rewind still works without location."
    }
    // Counts returns to the app, so This phone rereads its permission lines.
    var resumes by remember { mutableIntStateOf(0) }
    OnResume { notifications = NotificationManagerCompat.from(context).areNotificationsEnabled(); resumes++ }
    var healthGrants by remember { mutableStateOf<Set<String>>(emptySet()) }
    LaunchedEffect(resumes) {
        try { healthGrants = vm.deviceAdapter.grantedHealthPermissions() }
        catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
        catch (_: Exception) { /* An unavailable provider does not establish permission denial. */ }
    }
    fun launch(intent: Intent) { runCatching { context.startActivity(intent) }.onFailure { error = "No app is available to open this action." } }
    val phone by vm.auth.phone.collectAsStateWithLifecycle()
    var addingPhone by remember { mutableStateOf(false) }
    if (addingPhone) {
        AddPhoneScreen(remember { vm.auth.addPhoneFlow() }, prompt = false) { addingPhone = false }
        return
    }
    val title = when {
        section == "rewind" -> "Rewind settings"
        section == "notifications" -> "Notifications"
        section == "today" -> ai.impo.client.FeatureNames.moments
        panel == "voice" -> stringResource(R.string.settings_voice_input)
        else -> settingsPanels[panel] ?: "Settings"
    }
    val person = personalPlanProfile(state.profile, state.activeFamily != null, state.billing.plan)
    val email = state.account?.email ?: if (state.account?.development == true) "Connected to your Impo server" else null
    // Rewind on this phone: shared by This phone and the Rewind settings opened from Rewind.
    val rewindDevice: @Composable () -> Unit = {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            SettingsLink("Location permission settings", null, ImpoIcons.MapPin, external = true) { launch(appSettings(context)) }
            SettingsToggle("Add location to Rewind", "Adds the city or area of each Rewind, including while your phone is locked. Stops when the Rewind stops. Coordinates are not sent to Impo.", state.profile.recordingLocation, "settings.location") { enabled ->
                if (enabled) locationConsent = true else {
                    NativeBridge.setRecordingLocation(context, false)
                    vm.saveProfile(state.profile.copy(recordingLocation = false))
                }
            }
            SettingsToggle("Upload on Wi-Fi only", "Rewinds upload while they run. The summary is written when a Rewind ends.", state.profile.wifiOnly, "settings.wifi") {
                vm.saveProfile(state.profile.copy(wifiOnly = it))
            }
            if (recording.pendingBatches > 0) Box(Modifier.padding(vertical = 8.dp)) {
                StatusLine("${recording.pendingBatches} ${if (recording.pendingBatches == 1) "recording" else "recordings"} saved on this device, waiting to sync.", attention = true)
            }
            SecondaryCapsule("Sync now", { NativeBridge.retryUploads(context) }, Modifier.padding(top = 8.dp))
        }
    }
    Column(Modifier.fillMaxSize()) {
        PageHeader(title, back = if (panel != null) (::closePanel) else back,
            space = if (section == "today") settingsSpaceTitle(state.spaceName) else null)
        ErrorNotice(error ?: state.errors["profile"])
        val inset = if (section == "notifications") 16.dp else 22.dp
        LazyColumn(Modifier.frostedScrollEdges().weight(1f).imePadding().testTag("settings.list"), state = if (panel == null && section == null) indexScroll else detailScroll, contentPadding = PaddingValues(start = inset, end = inset, top = 4.dp, bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)) {
            // As on iOS, only the index has a large title; a panel names itself in the header.
            if (section == null && panel == null) item(key = "heading.$title") { PageHeading(title) }
            if (section == null && panel == null) {
                item {
                    SettingsIndex(vm, state, notifications, resumes.let { buildList {
                        if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) add("Microphone")
                        if (listOf(Manifest.permission.ACCESS_COARSE_LOCATION, Manifest.permission.ACCESS_FINE_LOCATION).any {
                            ContextCompat.checkSelfPermission(context, it) == PackageManager.PERMISSION_GRANTED }) add("Location")
                        if (notifications) add("Notifications")
                        if (healthGrants.any { it in vm.deviceAdapter.healthPermissions }) add("Health Connect")
                        if (ContextCompat.checkSelfPermission(context, Manifest.permission.READ_CALENDAR) == PackageManager.PERMISSION_GRANTED) add("Calendar")
                        if (ContextCompat.checkSelfPermission(context, Manifest.permission.READ_CONTACTS) == PackageManager.PERMISSION_GRANTED) add("Contacts")
                    } }, appearance.title, analyticsEnabled, analytics::setEnabled, debugMode, { panel = it }, go)
                }
                item { FormSection { FormButton("Sign out", { signOut = true }, Modifier.testTag("settings.signOut"), color = LocalImpoColors.current.destructive, textAlign = TextAlign.Center) } }
                item {
                    Text("${productName()} ${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})", color = Muted, textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)
                        .clickable {
                            val now = System.currentTimeMillis()
                            versionTaps = if (now - lastVersionTap < 2000) versionTaps + 1 else 1
                            lastVersionTap = now
                            if (versionTaps >= 7) {
                                versionTaps = 0
                                vm.debug.setEnabled(!debugMode)
                                debugNotice = if (!debugMode) "Debug mode on" else "Debug mode off"
                                haptics.performHapticFeedback(androidx.compose.ui.hapticfeedback.HapticFeedbackType.LongPress)
                            }
                        }.padding(vertical = 14.dp).testTag("settings.version"), style = MaterialTheme.typography.labelMedium)
                    debugNotice?.let { Text(it, color = Muted, textAlign = TextAlign.Center, style = MaterialTheme.typography.labelMedium, modifier = Modifier.fillMaxWidth().testTag("settings.debugNotice")) }
                }
            }
            if (section == null && panel == "account") {
                item { AccountNameForm(vm, state) }
                item { SettingsEyebrow("Sign-in and security") }
                item {
                    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        Text(email ?: "Not signed in", style = MaterialTheme.typography.bodyLarge, color = if (email != null) Ink else Muted, modifier = Modifier.testTag("settings.email"))
                        phone?.let { current ->
                            current.number?.let { if (it != email) Text(it, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.testTag("settings.phone")) }
                                ?: SecondaryCapsule("Add phone number", { addingPhone = true }, Modifier.testTag("settings.phone"), fill = false)
                        }
                        ErrorNotice(state.errors["account"])
                    }
                }
                item { SettingsEyebrow("Plan") }
                item {
                    PaperCard(Modifier.testTag("settings.plan")) {
                        ImpoBrandMark(Modifier.size(24.dp, 32.dp))
                        if (state.activeFamily != null && state.billing.plan == null) {
                            if (state.billing.error == null) ImpoLoading("Checking your subscription…")
                            ErrorNotice(state.billing.error, vm::openPlan)
                        } else {
                            Text(if (person.planPro) "Impo Pro" else "Free", style = MaterialTheme.typography.titleLarge)
                            Text(planDescription(person), style = MaterialTheme.typography.bodyLarge)
                            SecondaryCapsule(if (person.planPro) "Manage plan" else "See Impo Pro", { go("plan") }, Modifier.testTag("settings.plan.open"), fill = false)
                        }
                    }
                }
                if (settingsHasPersonalRows(state.activeFamily != null)) item { NameAndLinks(vm, state, agentReference(state.profile)) }
                item { QuietCapsule("Delete account", { deletion = true }, Modifier.padding(top = 8.dp).testTag("settings.deleteAccount"), color = LocalImpoColors.current.destructive, fill = false) }
            }
            if (section == null && panel == "appearance") {
                item { AppearanceSettings(appearance, appearanceStore::set) }
            }
            if (section == null && panel == "ai") {
                item { AiDataSharingPanel(vm, state) }
                item { SettingsLink("Privacy Policy", null, ImpoIcons.ShieldCheck, external = true) { openWeb(context, "https://impo.ai/privacy/") } }
            }
            if (section == null && panel == "voice") item { VoiceInputSettings(vm, state) }
            if (section == null && panel == "debug") item {
                DebugSection(vm, localServer = { debug = true }) { vm.debug.setEnabled(false); debugNotice = null; panel = null }
            }
            // This phone: what lives only on this device (the Web/Desktop "This computer"), in iOS ThisPhoneView's order.
            if (section == null && panel == "device") {
                val canAsk = Build.VERSION.SDK_INT >= 33 && ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
                val microphone = resumes.let { ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED }
                val location = resumes.let { listOf(Manifest.permission.ACCESS_COARSE_LOCATION, Manifest.permission.ACCESS_FINE_LOCATION)
                    .any { ContextCompat.checkSelfPermission(context, it) == PackageManager.PERMISSION_GRANTED } }
                item { SettingsEyebrow("Notifications") }
                item {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(if (notifications) "Allowed" else if (canAsk) "Not asked yet" else "Off in Android settings", style = MaterialTheme.typography.bodyLarge, modifier = Modifier.testTag("phone.notifications"))
                        if (!notifications && canAsk) SecondaryCapsule("Enable notifications", { notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS) }, fill = false)
                        else SettingsLink("Open notification settings", null, null, external = true) { launch(notificationSettings(context)) }
                    }
                }
                item { SettingsEyebrow("Microphone") }
                item {
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(if (microphone) "Allowed" else "Asked the first time you talk to your agent or start a Rewind", style = MaterialTheme.typography.bodyLarge, modifier = Modifier.testTag("phone.microphone"))
                        Text("Used for voice messages, Calls and Rewind. Rewind never starts automatically after a restart.", color = Muted, style = MaterialTheme.typography.labelMedium)
                    }
                }
                item { SettingsEyebrow("Location") }
                item {
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(if (location) "Allowed while using Impo" else "Not allowed", style = MaterialTheme.typography.bodyLarge, modifier = Modifier.testTag("phone.location"))
                        Text("Sets your city in Language & region when you ask, and adds places to Rewinds while Rewind is on. Coordinates stay on your phone.", color = Muted, style = MaterialTheme.typography.labelMedium)
                    }
                }
                if (settingsHasPersonalRows(state.activeFamily != null)) {
                    item { SettingsEyebrow("Rewind") }
                    item { rewindDevice() }
                }
                item { SettingsEyebrow("Android permissions") }
                item {
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        SettingsLink("Android permissions", "Microphone, location, notifications, calendar and contacts", ImpoIcons.ShieldCheck, "settings.permissions", external = true) { launch(appSettings(context)) }
                        Text("Calendar, Health Connect and Contacts are chosen in Connections.", color = Muted, style = MaterialTheme.typography.labelMedium)
                    }
                }
            }
            if (section == null && panel == "help") {
                item {
                    Column {
                        SettingsLink("Contact support", "info@impo.ai", ImpoIcons.Mail, "settings.support", external = true) { launch(mail("Impo support", "Account: ${state.account?.email.orEmpty()}")) }
                        SettingsLink("Discord support", "Get help from the Impo community", ImpoIcons.MessageCircle, "settings.discord", external = true) { openWeb(context, "https://discord.gg/84ZYn3xcGV") }

                    }
                }
                item { Text("${productName()} ${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})", color = Muted, textAlign = TextAlign.Center, style = MaterialTheme.typography.labelMedium,
                    modifier = Modifier.fillMaxWidth().padding(vertical = 14.dp)) }
            }
            if (section == null && panel == "about") {
                item { FormSection {
                    SettingsLink("Impo on your other devices", "iOS, Android, Web and Mac", ImpoIcons.Smartphone, external = true) { openWeb(context, "https://impo.ai/#download") }
                    SettingsLink("Privacy Policy", null, ImpoIcons.ShieldCheck, external = true) { openWeb(context, "https://impo.ai/privacy/") }
                    SettingsLink("Terms of Service", null, ImpoIcons.FileText, external = true) { openWeb(context, "https://impo.ai/terms/") }
                    SettingsLink("Open-source notices", null, ImpoIcons.FileText) { panel = "notices" }
                    FormNote("Impo ${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})")
                } }
            }
            if (section == null && panel == "notices") item {
                val notices = remember { listOf("ImpoLicense.txt", "IconLicenses.txt", "AGenUILicenses.txt", "PlaceDataLicenses.txt", "ModelMakerNotices.txt").joinToString("\n\n") { file ->
                    context.assets.open(file).bufferedReader().use { it.readText() }
                } }
                Text(notices, style = MaterialTheme.typography.bodySmall, color = Ink)
            }
            // Rewind settings follow the study's order: the system permission row, then the switches, sync status and its action.
            if (section == "rewind" && settingsHasPersonalRows(state.activeFamily != null)) item {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    rewindDevice()
                    HorizontalDivider(color = Border, modifier = Modifier.padding(vertical = 12.dp))
                    SettingsLink("Original recordings", "Review sources and voice ownership", ImpoIcons.FileText) { go("recordings") }
                    Text("Microphone access is requested when you start Rewind. Rewind never starts automatically after a restart.", color = Muted, style = MaterialTheme.typography.labelMedium,
                        modifier = Modifier.padding(top = 8.dp))
                }
            }
            // iOS NotificationsTodayView: grouped sections; a phone with notifications off says so inside the first one.
            if (section == "notifications") item {
                val canAsk = Build.VERSION.SDK_INT >= 33 && ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
                NotificationCategories(vm, offNotice = if (notifications) null else ({
                    if (canAsk) FormButton("Notifications are off on this phone. Enable notifications", { notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS) }, small = true)
                    else FormButton("Notifications are off on this phone. Open notification settings", { launch(notificationSettings(context)) }, small = true)
                }))
            }
            if (section == "today") item(key = "today") { TodaySettingsForm(vm, state) }
        }
    }
    if (locationConsent) AlertDialog(onDismissRequest = { locationConsent = false }, title = { Text("Add location to Rewind?") },
        text = { Text("While Rewind is on, Impo can resolve your location to a city or area and attach it to the Rewind, including while your phone is locked. Coordinates are not sent to Impo. Approximate location is enough, and Rewind works without it.") },
        confirmButton = { TextButton(onClick = { locationConsent = false; locationPermission.launch(arrayOf(Manifest.permission.ACCESS_COARSE_LOCATION, Manifest.permission.ACCESS_FINE_LOCATION)) }) { Text("Allow location") } },
        dismissButton = { TextButton(onClick = { locationConsent = false }) { Text("Not now") } })
    if (signOut) AlertDialog(onDismissRequest = { signOut = false }, title = { Text("Sign out of Impo?") },
        text = { Text("Your conversations and memories stay in your account. Rewinds still waiting to upload on this device resume when you sign back in.") },
        confirmButton = { TextButton(onClick = { signOut = false; vm.signOut() }) { Text("Sign out") } },
        dismissButton = { TextButton(onClick = { signOut = false }) { Text("Cancel") } })
    if (deletion) DeleteAccountDialog(vm, openFamily = { go("family") }) { deletion = false }
    if (debug && BuildConfig.DEBUG) AlertDialog(onDismissRequest = { debug = false }, title = { Text("Use local API server") }, text = {
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text("Chat connects to your Impo API server. API keys stay on that server. This signs you into its development account.")
            OutlinedTextField(endpoint, { endpoint = it }, label = { Text("API URL") }, singleLine = true)
        }
    }, confirmButton = { TextButton(onClick = { scope.launch { runCatching { vm.auth.connectDevelopment(endpoint); debug = false }.onFailure { error = it.message } } }) { Text("Connect") } },
        dismissButton = { TextButton(onClick = { debug = false }) { Text("Cancel") } })
}

/** The index panels and their page titles, in index order. */
internal val settingsPanels = linkedMapOf("account" to "Account", "appearance" to "Appearance", "ai" to "Privacy & AI data", "device" to "Permissions", "debug" to "Debug", "help" to "Help & support", "about" to "About Impo", "notices" to "Open-source notices")

/** The plan card's line in Settings → Account (web/src/Settings.tsx). */
internal fun planDescription(profile: UserSettings): String =
    if (profile.planPro) "You're on Impo Pro${profile.planExpiresAt?.let { " · ${if (profile.planWillRenew) "renews" else "ends"} ${planDate(it)}" } ?: ""}. Your plan applies on every device."
    else "Free · Pro adds Power mode, better images and Rewinds up to 8 hours. Your account's plan applies on every device."
private fun planDate(value: String) = runCatching {
    java.time.format.DateTimeFormatter.ofLocalizedDate(java.time.format.FormatStyle.MEDIUM).format(Instant.parse(value).atZone(java.time.ZoneId.systemDefault()))
}.getOrDefault(value)

@Composable fun ConnectionsScreen(vm: AppViewModel, state: AppState, back: () -> Unit, onContinue: (() -> Unit)? = null, initialToolkit: String? = null) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var search by rememberSaveable(initialToolkit) { mutableStateOf(initialToolkit.orEmpty()) }
    var calendarGranted by remember { mutableStateOf(vm.deviceAdapter.calendarGranted) }
    var contactsGranted by remember { mutableStateOf(vm.deviceAdapter.contactsGranted) }
    var healthGrants by remember { mutableStateOf(emptySet<String>()) }
    var healthAvailable by remember { mutableStateOf(vm.deviceAdapter.healthAvailable) }
    var consent by remember { mutableStateOf<String?>(null) }
    var disconnect by remember { mutableStateOf<Connector?>(null) }
    var custom by remember { mutableStateOf<Connector?>(null) }
    var addingCustom by remember { mutableStateOf(false) }
    LaunchedEffect(state.account?.contextScope) { custom = null; addingCustom = false }
    var error by remember { mutableStateOf<String?>(null) }
    val deviceError by vm.devices.error.collectAsStateWithLifecycle()
    fun refreshNative() {
        calendarGranted = vm.deviceAdapter.calendarGranted; contactsGranted = vm.deviceAdapter.contactsGranted
        healthAvailable = vm.deviceAdapter.healthAvailable
        scope.launch { runCatching { vm.deviceAdapter.grantedHealthPermissions() }.onSuccess { healthGrants = it }.onFailure { error = "Health permissions couldn't refresh." } }
    }
    val calendarPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        calendarGranted = granted
        if (granted) vm.saveProfile(vm.state.value.profile.copy(calendarEnabled = true))
        else error = "Calendar access wasn't allowed. You can review it in Android settings."
    }
    val contactsPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        contactsGranted = granted
        if (granted) vm.saveProfile(vm.state.value.profile.copy(contactsEnabled = true))
        else error = "Contacts access wasn't allowed. Your other connections still work."
    }
    val healthPermission = rememberLauncherForActivityResult(vm.deviceAdapter.healthPermissionContract()) { granted ->
        healthGrants = granted
        if (granted.any { it in vm.deviceAdapter.healthPermissions }) vm.saveProfile(vm.state.value.profile.copy(healthEnabled = true))
        else error = "No Health read permissions were granted. Your other connections still work."
    }
    // Opening, and returning from a sign-in page, checks pending connections (OnResume also runs on first show);
    // `connectors` notices cover the rest.
    ShowsResource(vm, state.account?.contextScope, "connectors", load = false)
    OnResume { refreshNative(); vm.refreshConnectors() }
    // The server lists connections that need reconnecting first.
    val filtered = state.connectors.filter { search.isBlank() || it.name.contains(search, true) || it.toolkit.contains(search, true) || it.description?.contains(search, true) == true }
    Column(Modifier.fillMaxSize().then(if (onContinue != null) Modifier.safeDrawingPadding() else Modifier)) {
        PageHeader("Connections", back = back, space = state.spaceName.takeIf { onContinue == null }) {
            IconButton(onClick = { refreshNative(); vm.refreshConnectors() }) { Icon(ImpoIcons.RefreshCw, "Refresh connections", tint = QuietIcon) }
        }
        BusyLine("connectors" in state.busy)
        ErrorNotice(error)
        if (onContinue != null) ErrorNotice(state.errors["profile"], if ("profile" !in state.busy) vm::retryProfile else null)
        // No item spacing: the app rows join into one surface.
        LazyColumn(Modifier.frostedScrollEdges().weight(1f).testTag("connections.list"), contentPadding = PaddingValues(start = 22.dp, end = 22.dp, top = 4.dp, bottom = 24.dp)) {
            // A connection made while a Family is open is the Family's: say so before anything is connected.
            if (onContinue == null && state.spaceName != null) item { FamilySpaceNote(state, Modifier.padding(bottom = 12.dp)) { ai.impo.client.FamilyText.connectionsNote(it) } }
            if (initialToolkit == null) item {
                if (onContinue != null) PageHeading("I need to know you to help you.")
                else PageHeading("Make a little more possible.", subtitle = "Choose what your agent can read on this Android device and from connected accounts. When you ask, the relevant results are sent to Impo and its AI service to answer you.")
            }
            if (initialToolkit == null) item {
                SettingsEyebrow("On this Android device")
                SettingsToggle("Calendar", when {
                    !state.profile.calendarEnabled -> "Not connected"
                    calendarGranted -> "Connected · read-only"
                    else -> "Permission needed in Android settings"
                }, state.profile.calendarEnabled, "connections.calendar") { enabled ->
                    if (enabled) consent = "calendar" else vm.saveProfile(state.profile.copy(calendarEnabled = false))
                }
                ConnectionNote("Read events to help plan your day. Impo does not create or change events.")
                if (state.profile.calendarEnabled && !calendarGranted) QuietCapsule("Review access", { calendarPermission.launch(Manifest.permission.READ_CALENDAR) })
                HorizontalDivider(color = Border, modifier = Modifier.padding(vertical = 10.dp))
                SettingsToggle("Health Connect", when {
                    !healthAvailable -> "Unavailable or needs an update on this device"
                    !state.profile.healthEnabled -> "Not connected"
                    healthGrants.containsAll(vm.deviceAdapter.healthPermissions) -> "Connected · all ${vm.deviceAdapter.healthPermissions.size} read permissions"
                    healthGrants.any { it in vm.deviceAdapter.healthPermissions } -> "Connected · some read permissions"
                    else -> "Read permissions needed"
                }, state.profile.healthEnabled, "connections.health", enabled = healthAvailable || state.profile.healthEnabled) { enabled ->
                    if (enabled) consent = "health" else vm.saveProfile(state.profile.copy(healthEnabled = false))
                }
                ConnectionNote("Read the Health data you choose to share: activity, heart and vitals, body measurements, sleep, workouts and nutrition. Your agent gets the full records it asks for, not a summary. Impo does not write to Health.")
                ConnectionNote("Health Connect keeps read permission private. No returned data can mean no records or no access. Missing samples stay unknown; Impo never treats missing health data as zero activity.")
                if (healthAvailable) QuietCapsule("Review access", { consent = "health" })
                else QuietCapsule("Get Health Connect", { openWeb(context, "https://play.google.com/store/apps/details?id=com.google.android.apps.healthdata") })
                HorizontalDivider(color = Border, modifier = Modifier.padding(vertical = 10.dp))
                SettingsToggle("Contacts", when {
                    !state.profile.contactsEnabled -> "Not connected"
                    contactsGranted -> "Connected · read-only"
                    else -> "Permission needed in Android settings"
                }, state.profile.contactsEnabled, "connections.contacts") { enabled ->
                    if (enabled) consent = "contacts" else vm.saveProfile(state.profile.copy(contactsEnabled = false))
                }
                ConnectionNote("Look up people you ask about. Impo does not change your contacts.")
                if (state.profile.contactsEnabled && !contactsGranted) QuietCapsule("Review access", { contactsPermission.launch(Manifest.permission.READ_CONTACTS) })
                SecondaryCapsule("Open Android permissions", { runCatching { context.startActivity(appSettings(context)) }.onFailure { error = "Couldn't open Android settings." } },
                    Modifier.padding(top = 10.dp))
                ErrorNotice(deviceError)
                HorizontalDivider(color = Border, modifier = Modifier.padding(top = 18.dp, bottom = 4.dp))
            }
            item {
                // iOS ConnectorsSection: an "Apps" heading with its icon, then the rows in one paper surface.
                Row(Modifier.padding(top = 12.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Icon(ImpoIcons.LayoutGrid, null, Modifier.size(18.dp), tint = Ink)
                    Text("Apps", style = MaterialTheme.typography.titleLarge)
                }
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    StudyField(search, { search = it }, "Search apps", Modifier.testTag("connections.search"), supporting = "Connect an account and ask Impo to work in it for you.",
                        leadingIcon = { Icon(ImpoIcons.Search, null, tint = QuietIcon) })
                    if (state.connectorCatalogUnavailable) ConnectionNote("The app catalog is temporarily unavailable. Your custom connections are still available.")
                    if (state.customConnectorsAvailable) SecondaryCapsule("Add custom connector", { addingCustom = true })
                    ErrorNotice(state.errors["connectors"], vm::refreshConnectors)
                }
            }
            if (filtered.isEmpty() && "connectors" !in state.busy && state.errors["connectors"] == null) item {
                EmptyState(if (search.isBlank()) "No apps available yet" else "No apps match “$search”.", if (search.isBlank()) "The service directory is empty. Refresh to check again." else "Try another app name.", icon = ImpoIcons.Link)
            }
            // Urgent: connections the agent relied on stopped working; they are listed right below.
            if (state.connectorsExpired > 0) item {
                val colors = LocalImpoColors.current
                Text(reconnectNotice(state.connectorsExpired), color = colors.onDestructive, style = MaterialTheme.typography.titleSmall,
                    modifier = Modifier.fillMaxWidth().padding(bottom = 10.dp).background(colors.destructive, RoundedCornerShape(12.dp))
                        .padding(horizontal = 14.dp, vertical = 10.dp).testTag("connections.reconnect.notice"))
            }
            itemsIndexed(filtered, key = { _, it -> it.toolkit }) { index, connector ->
                val first = index == 0; val last = index == filtered.lastIndex
                val shape = RoundedCornerShape(topStart = if (first) 22.dp else 0.dp, topEnd = if (first) 22.dp else 0.dp,
                    bottomStart = if (last) 22.dp else 0.dp, bottomEnd = if (last) 22.dp else 0.dp)
                Column(Modifier.fillMaxWidth().padding(top = if (first) 8.dp else 0.dp).clip(shape).background(LocalImpoColors.current.card).padding(horizontal = 16.dp)
                    .testTag("connector.${connector.toolkit}")) {
                    if (!first) HorizontalDivider(color = Border, modifier = Modifier.padding(start = 46.dp))
                    // iOS ConnectorRow: a 34dp logo tile (the initial stands in for the logo), name, status or description in one muted line.
                    Row(Modifier.fillMaxWidth().heightIn(min = 60.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        Box(Modifier.size(34.dp).clip(RoundedCornerShape(10.dp)).background(LocalImpoColors.current.raisedPaper)
                            .border(1.dp, Border, RoundedCornerShape(10.dp)), contentAlignment = Alignment.Center) {
                            Text(connector.name.take(1).uppercase(), color = Forest, style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold))
                        }
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text(connector.name, style = MaterialTheme.typography.titleMedium, color = Ink)
                            val description = connector.description?.takeIf { it.isNotBlank() && connector.status == "disconnected" }
                            Text(description ?: connectorStatus(connector), style = MaterialTheme.typography.labelMedium, maxLines = if (description != null) 1 else 2,
                                overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis, color = if (connector.status == "connected") Forest else Muted)
                        }
                        if (connector.isCustom) TextButton(onClick = { custom = connector }, enabled = "connectors" !in state.busy) { Text("Manage") }
                        else if (connector.status == "connected") TextButton(onClick = { disconnect = connector }, enabled = "connectors" !in state.busy,
                            colors = ButtonDefaults.textButtonColors(contentColor = Ink)) { Text("Disconnect") }
                        else Button(onClick = { vm.connect(connector.toolkit) { openWeb(context, it) } }, enabled = "connectors" !in state.busy,
                            shape = CircleShape, colors = ButtonDefaults.buttonColors(containerColor = Sage, contentColor = Ink)) {
                            Text(if (connector.status == "expired") "Reconnect" else if (connector.status == "pending") "Continue connection" else "Connect")
                        }
                    }
                    if (connector.status == "pending") {
                        ConnectionNote("Authorize in the secure browser, then return here. Your account is connected only after the server verifies it. Impo uses ${connector.name} only when you ask. Relevant content is sent to Impo and its AI service when you ask.", Modifier.padding(start = 46.dp))
                        TextButton(onClick = vm::refreshConnectors, modifier = Modifier.padding(start = 34.dp), colors = ButtonDefaults.textButtonColors(contentColor = Ink)) { Text("Refresh") }
                    }
                }
            }
        }
        if (onContinue != null) Column(Modifier.fillMaxWidth().padding(horizontal = 22.dp, vertical = 12.dp), horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(8.dp)) {
            PrimaryCapsule(if ("profile" in state.busy) "Saving…" else "Continue", onContinue, Modifier.testTag("onboarding.finish"), enabled = "profile" !in state.busy)
            Text("Choose what to share · all optional", color = Muted, style = MaterialTheme.typography.labelMedium)
        }
    }
    consent?.let { kind ->
        val title = when (kind) { "calendar" -> "Connect Calendar?"; "contacts" -> "Connect Contacts?"; else -> "Connect Health?" }
        val detail = when (kind) {
            "calendar" -> "When your agent requests calendar context, Impo can read events on this device and send the requested event details to your Impo account. It cannot create, change or delete events."
            "contacts" -> "When you ask about someone, Impo can search contacts on this device and send the matching contact cards (names, companies, roles, phone numbers, email and postal addresses, websites, messaging handles, dates and relations) to your Impo account. It does not upload your whole address book or change contacts."
            else -> HealthConsentDetail
        }
        AlertDialog(onDismissRequest = { consent = null }, title = { Text(title) }, text = { Text(detail) },
            confirmButton = { TextButton(onClick = {
                consent = null
                when (kind) {
                    "calendar" -> calendarPermission.launch(Manifest.permission.READ_CALENDAR)
                    "contacts" -> contactsPermission.launch(Manifest.permission.READ_CONTACTS)
                    else -> if (healthAvailable) healthPermission.launch(vm.deviceAdapter.healthPermissions)
                }
            }) { Text("Choose read permissions") } }, dismissButton = { TextButton(onClick = { consent = null }) { Text("Not now") } })
    }
    if (addingCustom || custom != null) key(state.account?.contextScope) { CustomConnectorDialog(
        initial = custom, state = state, vm = vm,
        dismiss = { addingCustom = false; custom = null }, browse = { openWeb(context, it) },
    ) }
    disconnect?.let { connector -> AlertDialog(onDismissRequest = { disconnect = null }, title = { Text("Disconnect ${connector.name}?") },
        text = { Text("Your agent will no longer be able to use this connection. You can connect it again later.") },
        confirmButton = { TextButton(onClick = { disconnect = null; vm.disconnect(connector.toolkit) }) { Text("Disconnect") } },
        dismissButton = { TextButton(onClick = { disconnect = null }) { Text("Cancel") } }) }
}

/** Today choices are saved when they change; the switch shows only the server's acknowledged value. */
@Composable fun TodaySettingsForm(vm: AppViewModel, state: AppState) {
    ShowsResource(vm, state.account?.contextScope, "todaySettings")
    val busy = "briefSettings" in state.busy
    var restore by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth().testTag("briefSettings.form")) {
        BusyLine(busy)
        FormSection(footer = TODAY_SUGGESTIONS_HELP) {
            FormToggle("Suggestions in ${ai.impo.client.FeatureNames.moments}", state.briefSettings?.enabled ?: true, "briefSettings.enabled", enabled = !busy && state.briefSettings != null) {
                vm.saveBriefSettings(BriefSettings(enabled = it)) {}
            }
            ErrorNotice(state.errors["briefSettings"])
        }
        FormSection(footer = "Suggestions you dismissed or snoozed can appear in Moments again. Manage push alerts in Notifications.") {
            FormButton("Restore hidden suggestions", { restore = true }, enabled = !busy)
        }
    }
    if (restore) AlertDialog(onDismissRequest = { restore = false }, title = { Text("Restore hidden suggestions?") },
        text = { Text("Suggestions you dismissed or snoozed can appear in Moments again.") },
        confirmButton = { TextButton(onClick = { restore = false; vm.resetBriefTopics() }) { Text("Restore") } },
        dismissButton = { TextButton(onClick = { restore = false }) { Text("Cancel") } })
}

/** An iOS inset-grouped Form section: eyebrow header, a raised rounded card whose rows are split by hairlines, a muted footer. */
@Composable internal fun FormSection(header: String? = null, footer: String? = null, modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    Column(modifier.fillMaxWidth().padding(bottom = 12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (header != null) Eyebrow(header, Modifier.padding(start = 16.dp, top = 8.dp))
        Column(Modifier.fillMaxWidth().impoReadingCard().padding(horizontal = 16.dp), content = content)
        if (footer != null) Text(footer, color = Muted, style = MaterialTheme.typography.labelMedium.copy(fontSize = 13.sp, lineHeight = 19.sp), modifier = Modifier.padding(horizontal = 16.dp))
    }
}
/** The hairline between two Form rows. */
@Composable internal fun FormDivider() { HorizontalDivider(color = Border, thickness = 0.5.dp) }
/** A Form row with a switch: ink label, switch at the end. */
@Composable internal fun FormToggle(title: String, checked: Boolean, tag: String, enabled: Boolean = true, change: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min = 52.dp).padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(title, style = MaterialTheme.typography.bodyLarge.copy(lineHeight = 22.sp), color = if (enabled) Ink else Muted, modifier = Modifier.weight(1f))
        Switch(checked, onCheckedChange = change, enabled = enabled, modifier = Modifier.testTag(tag).semantics { contentDescription = title })
    }
}
/** A Form row that is a button: leading ink text, as iOS's Form buttons. */
@Composable internal fun FormButton(label: String, onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true, color: Color = Ink, small: Boolean = false, textAlign: TextAlign = TextAlign.Start) {
    Text(label, style = if (small) MaterialTheme.typography.labelMedium.copy(fontSize = 13.sp, lineHeight = 19.sp) else MaterialTheme.typography.bodyLarge.copy(lineHeight = 22.sp),
        color = if (enabled) color else Muted, textAlign = textAlign,
        modifier = modifier.fillMaxWidth().heightIn(min = if (small) 48.dp else 52.dp).clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .wrapContentHeight(Alignment.CenterVertically).padding(vertical = 10.dp))
}
/** A Form text row: optional icon and fixed-width title, then a borderless field with a placeholder (iOS TextField in a Form). */
@Composable internal fun FormField(value: String, onChange: (String) -> Unit, placeholder: String, modifier: Modifier = Modifier, icon: ImageVector? = null, title: String? = null,
    enabled: Boolean = true, keyboard: KeyboardOptions = KeyboardOptions.Default,
    transformation: androidx.compose.ui.text.input.VisualTransformation = androidx.compose.ui.text.input.VisualTransformation.None, trailing: (@Composable () -> Unit)? = null) {
    val style = MaterialTheme.typography.bodyLarge.copy(lineHeight = 22.sp, color = if (enabled) Ink else Muted)
    Row(Modifier.fillMaxWidth().heightIn(min = 52.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        if (icon != null) Box(Modifier.width(24.dp), contentAlignment = Alignment.Center) { Icon(icon, null, Modifier.size(18.dp), tint = QuietIcon) }
        if (title != null) Text(title, style = MaterialTheme.typography.titleMedium, color = Ink, modifier = Modifier.width(92.dp))
        androidx.compose.foundation.text.BasicTextField(value, onChange, modifier.weight(1f).semantics { contentDescription = title ?: placeholder }, enabled = enabled, singleLine = true,
            textStyle = style, keyboardOptions = keyboard, visualTransformation = transformation, cursorBrush = androidx.compose.ui.graphics.SolidColor(Forest),
            decorationBox = { inner -> Box { if (value.isEmpty()) Text(placeholder, style = style, color = Muted.copy(alpha = .6f), maxLines = 1); inner() } })
        trailing?.invoke()
    }
}
/** Muted text inside a Form row. */
@Composable internal fun FormNote(text: String, modifier: Modifier = Modifier) {
    Text(text, color = Muted, style = MaterialTheme.typography.bodyMedium, modifier = modifier.fillMaxWidth().padding(vertical = 12.dp))
}
/** iOS segmented picker: a sage track with the chosen segment raised in paper. */
@Composable internal fun SegmentedControl(options: List<Pair<String, String>>, selected: String, modifier: Modifier = Modifier, tag: (String) -> String = { it }, choose: (String) -> Unit) {
    val colors = LocalImpoColors.current
    Row(modifier.fillMaxWidth().height(36.dp).clip(CircleShape).background(colors.sage).padding(2.dp)) {
        options.forEach { (value, label) ->
            val on = value == selected
            Box(Modifier.weight(1f).fillMaxHeight().clip(CircleShape).background(if (on) colors.card else Color.Transparent)
                .selectable(on, role = Role.Tab) { choose(value) }.testTag(tag(value)), contentAlignment = Alignment.Center) {
                Text(label, style = MaterialTheme.typography.labelLarge.copy(fontSize = 13.sp, fontWeight = if (on) FontWeight.SemiBold else FontWeight.Medium),
                    color = Ink, maxLines = 1, softWrap = false)
            }
        }
    }
}

internal const val TODAY_SUGGESTIONS_HELP = "Impo checks your calendar, mail, task apps, Rewinds and chats about every four hours during the day, and adds something only when it is worth your attention. Nothing is sent between 23:00 and 07:00."

/** Full-width study switch: the label leads, the switch sits at the end. */
@Composable internal fun SettingsToggle(title: String, detail: String?, checked: Boolean, tag: String, enabled: Boolean = true, change: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min = 60.dp).padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(title, style = MaterialTheme.typography.bodyLarge.copy(lineHeight = 22.sp), color = if (enabled) Ink else Muted)
            if (!detail.isNullOrBlank()) Text(detail, style = MaterialTheme.typography.labelMedium, color = Muted)
        }
        Switch(checked, onCheckedChange = change, enabled = enabled, modifier = Modifier.testTag(tag).semantics { contentDescription = title })
    }
}
/** A settings row: the study row with a chevron, or an outward arrow for a page outside the app. */
@Composable internal fun SettingsLink(title: String, detail: String?, icon: ImageVector?, tag: String? = null, external: Boolean = false, click: () -> Unit) {
    StudyRow(title, detail, icon, if (tag != null) Modifier.testTag(tag) else Modifier,
        end = if (external) ({ Icon(ImpoIcons.ArrowUpRight, null, Modifier.size(16.dp), tint = QuietIcon) }) else null, onClick = click)
}
@Composable internal fun SettingsEyebrow(text: String) { Eyebrow(text, Modifier.padding(top = 14.dp, bottom = 4.dp)) }
/** Small strong label above a group of choice chips. */
@Composable internal fun ChoiceLabel(text: String) {
    Text(text, style = MaterialTheme.typography.labelLarge.copy(fontSize = 13.sp, fontWeight = FontWeight.SemiBold), color = Ink)
}
/** Study choice chip: a 48dp capsule, forest when selected. */
@Composable internal fun ChoiceChip(label: String, selected: Boolean, modifier: Modifier = Modifier, enabled: Boolean = true,
    badge: String? = null, badgeDescription: String? = null, badgeLocked: Boolean = false, onClick: () -> Unit) {
    val colors = LocalImpoColors.current
    val content = if (selected) colors.onForest else colors.ink
    Row(modifier.heightIn(min = 48.dp).clip(CircleShape).background(if (selected) colors.forest else colors.sage)
        .selectable(selected, enabled = enabled, role = Role.RadioButton, onClick = onClick)
        .alpha(if (enabled) 1f else 0.6f).padding(horizontal = 16.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(label, style = MaterialTheme.typography.bodyLarge, color = content)
        // iOS: a small "Pro" capsule — light on the chosen chip, quiet while locked, forest otherwise.
        if (badge != null) Text(badge, style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
            color = if (selected) colors.forest else if (badgeLocked) colors.muted else colors.onForest,
            modifier = Modifier.clip(CircleShape).background(if (selected) colors.onForest else if (badgeLocked) colors.card else colors.forest)
                .padding(horizontal = 6.dp, vertical = 2.dp).then(if (badgeDescription != null) Modifier.semantics { contentDescription = badgeDescription } else Modifier))
    }
}
/** Solid destructive capsule for the final step of a destructive action. */
@Composable internal fun DestructiveCapsule(label: String, onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true) {
    val colors = LocalImpoColors.current
    Button(onClick, modifier.fillMaxWidth().heightIn(min = 48.dp), enabled = enabled, shape = CircleShape,
        colors = ButtonDefaults.buttonColors(containerColor = colors.destructive, contentColor = colors.onDestructive)) {
        Text(label, style = MaterialTheme.typography.labelLarge)
    }
}
/** Neutral capsule for a secondary action. */
@Composable internal fun SecondaryCapsule(label: String, onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true, icon: ImageVector? = null, fill: Boolean = true) {
    // fill = false fits the label, as iOS's SecondaryButtonStyle().fixedSize().
    Button(onClick, modifier.then(if (fill) Modifier.fillMaxWidth() else Modifier).heightIn(min = 48.dp), enabled = enabled, shape = CircleShape,
        colors = ButtonDefaults.buttonColors(containerColor = Sage, contentColor = Ink)) {
        if (icon != null) { Icon(icon, null, Modifier.size(18.dp)); Spacer(Modifier.width(8.dp)) }
        Text(label, style = MaterialTheme.typography.labelLarge)
    }
}
/** Ghost capsule: a full-width text action. */
@Composable internal fun QuietCapsule(label: String, onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true, color: Color = Ink, fill: Boolean = true) {
    TextButton(onClick, modifier.then(if (fill) Modifier.fillMaxWidth() else Modifier).heightIn(min = 48.dp), enabled = enabled, shape = CircleShape,
        colors = ButtonDefaults.textButtonColors(contentColor = color)) { Text(label, style = MaterialTheme.typography.labelLarge) }
}
/** Study text field: a muted label above an opaque 12dp field. The modifier (and test tag) applies to the field. */
@Composable internal fun StudyField(value: String, onValueChange: (String) -> Unit, label: String, modifier: Modifier = Modifier,
    supporting: String? = null, enabled: Boolean = true, singleLine: Boolean = true,
    keyboardOptions: KeyboardOptions = KeyboardOptions.Default, visualTransformation: androidx.compose.ui.text.input.VisualTransformation = androidx.compose.ui.text.input.VisualTransformation.None,
    leadingIcon: (@Composable () -> Unit)? = null) {
    val colors = LocalImpoColors.current
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(label, style = MaterialTheme.typography.bodyLarge.copy(lineHeight = 22.sp), color = Muted)
        OutlinedTextField(value, onValueChange, modifier.fillMaxWidth().heightIn(min = 48.dp), enabled = enabled, singleLine = singleLine,
            textStyle = MaterialTheme.typography.bodyLarge.copy(lineHeight = 22.sp), shape = RoundedCornerShape(12.dp),
            keyboardOptions = keyboardOptions, visualTransformation = visualTransformation, leadingIcon = leadingIcon,
            colors = OutlinedTextFieldDefaults.colors(focusedContainerColor = colors.raisedPaper, unfocusedContainerColor = colors.raisedPaper,
                disabledContainerColor = colors.raisedPaper, unfocusedBorderColor = colors.borderStrong, focusedBorderColor = colors.forest))
        if (supporting != null) Text(supporting, style = MaterialTheme.typography.labelMedium, color = Muted)
    }
}
@Composable private fun ConnectionNote(text: String, modifier: Modifier = Modifier) {
    Text(text, color = Muted, style = MaterialTheme.typography.labelMedium, modifier = modifier.padding(bottom = 4.dp))
}
/** The Health consent text, shown before Health Connect's own screen here and from the Main Chat opening. */
internal const val HealthConsentDetail = "Choose which Health Connect data Impo may read. When your agent asks for it, Impo sends the requested records for the time span you asked about (for example every heart-rate reading of a night, as raw records) to your Impo account. Impo never writes Health data."
@Composable internal fun OnResume(action: () -> Unit) {
    val owner = LocalLifecycleOwner.current
    val latest by rememberUpdatedState(action)
    DisposableEffect(owner) {
        val observer = LifecycleEventObserver { _, event -> if (event == Lifecycle.Event.ON_RESUME) latest() }
        owner.lifecycle.addObserver(observer)
        onDispose { owner.lifecycle.removeObserver(observer) }
    }
}
internal fun planSummary(profile: UserSettings): String = when {
    !profile.planPro -> "Free · Pro adds Power mode, better images and Rewinds up to 8 hours"
    profile.planExpiresAt == null -> "Impo Pro"
    else -> "Impo Pro · ${if (profile.planWillRenew) "Renews" else "Ends"} ${planDate(profile.planExpiresAt)}"
}
private fun connectorStatus(connector: Connector) = when (connector.status) {
    "connected" -> connector.email ?: "Connected"
    "pending" -> "Waiting for authorization"
    "expired" -> "Connection expired · connect again"
    "disconnected" -> "Not connected"
    else -> humanStatus(connector.status)
}
private fun notificationSettings(context: Context) = Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
private fun appSettings(context: Context) = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${context.packageName}"))
private fun mail(subject: String, body: String) = Intent(Intent.ACTION_SENDTO, Uri.parse("mailto:info@impo.ai"))
    .putExtra(Intent.EXTRA_SUBJECT, subject).putExtra(Intent.EXTRA_TEXT, body)

@Composable private fun AppearanceSettings(appearance: ai.impo.data.Appearance, select: (ai.impo.data.Appearance) -> Unit) {
    // iOS AppearancePicker: a segmented picker and one muted line.
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        SegmentedControl(ai.impo.data.Appearance.entries.map { it.value to it.title }, appearance.value, tag = { "settings.appearance.$it" }) { chosen ->
            ai.impo.data.Appearance.entries.firstOrNull { it.value == chosen }?.let(select)
        }
        Text("Choose a look for this phone. System follows your device settings.", color = Muted, style = MaterialTheme.typography.labelMedium)
    }
}

/** Debug mode's tools (contracts/internal/debug.md): the performance overlay, and the usage note. Models live on the Model page. */
@Composable private fun VoiceInputSettings(vm: AppViewModel, state: AppState) {
    val current = state.profile.speechInput
    var saving by remember(state.account?.contextScope) { mutableStateOf<String?>(null) }
    var failure by remember(state.account?.contextScope) { mutableStateOf<String?>(null) }
    FormSection(footer = stringResource(R.string.speech_input_note)) {
        SpeechInput.all.forEachIndexed { index, value ->
            if (index > 0) FormDivider()
            val selected = value == current
            Row(Modifier.fillMaxWidth().heightIn(min = 52.dp)
                .selectable(selected, enabled = saving == null && current != null, role = Role.RadioButton) {
                    if (!selected) { saving = value; failure = null; vm.setSpeechInput(value) { saving = null; failure = it } }
                }.testTag("settings.voiceInput.$value"),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(speechInputName(value), style = MaterialTheme.typography.bodyLarge.copy(lineHeight = 22.sp), color = Ink, modifier = Modifier.weight(1f))
                when {
                    value == saving -> CircularProgressIndicator(Modifier.size(16.dp), color = Forest, strokeWidth = 2.dp)
                    selected -> Icon(ImpoIcons.Check, null, Modifier.size(18.dp), tint = Forest)
                }
            }
        }
        failure?.let {
            FormDivider()
            Text(it, color = LocalImpoColors.current.destructive, style = MaterialTheme.typography.labelMedium,
                modifier = Modifier.fillMaxWidth().padding(vertical = 12.dp).testTag("settings.voiceInput.error"))
        }
    }
}

@Composable private fun DebugSection(vm: AppViewModel, localServer: () -> Unit, turnOff: () -> Unit) {
    val overlay by vm.debug.overlay.collectAsStateWithLifecycle()
    Column(verticalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.testTag("settings.debug")) {
        SettingsToggle("Show frame rate and memory", "Frames per second, slow frames and memory, at the left edge of the screen.", overlay, "settings.performanceOverlay", change = vm.debug::setOverlay)
        Text("Under each reply, Debug mode also shows its model, tokens (with cached) and credits.", color = Muted, style = MaterialTheme.typography.labelMedium,
            modifier = Modifier.padding(vertical = 4.dp))
        if (BuildConfig.DEBUG) SettingsLink("Use local API server", "Development builds only", ImpoIcons.Link, "settings.localServer", click = localServer)
        QuietCapsule("Turn off Debug mode", turnOff, Modifier.testTag("settings.debugOff"))
    }
}

/** "The Smiths · 3 people", or what the person can do without a Family (iOS Settings). */
internal fun familyRowDetail(state: ai.impo.data.AppState): String {
    state.family?.let { return "${it.name} · ${FamilyText.people(it.members)}" }
    if (state.familyInvites.isNotEmpty()) return "You have a group invite"
    return if (state.familyCanCreate) "Create a group to share a chat, Moments and gadgets" else "Join a group with an invite code"
}

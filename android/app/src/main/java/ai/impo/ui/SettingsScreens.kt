package ai.impo.ui

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.Saver
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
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
import ai.impo.client.BriefLocation
import ai.impo.client.BriefSettings
import ai.impo.client.BriefSlot
import ai.impo.client.Connector
import androidx.compose.foundation.selection.selectable
import ai.impo.client.ProtocolJson
import ai.impo.client.wireTimestamp
import ai.impo.data.AppState
import ai.impo.data.AppViewModel
import ai.impo.data.UserSettings
import ai.impo.nativebridge.NativeBridge
import ai.impo.nativebridge.BriefCityReader
import kotlinx.coroutines.launch
import kotlinx.serialization.encodeToString
import java.time.Instant
import java.time.ZoneId
import java.util.Locale
import java.util.UUID

@Composable fun SettingsScreen(vm: AppViewModel, state: AppState, go: (String) -> Unit, back: () -> Unit, section: String? = null) {
    val context = LocalContext.current
    LaunchedEffect(state.account?.id) { vm.retryProfile() }
    val scope = rememberCoroutineScope()
    val recording by NativeBridge.recording.collectAsStateWithLifecycle()
    var signOut by remember { mutableStateOf(false) }
    var deletion by remember { mutableStateOf(false) }
    var locationConsent by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var notifications by remember { mutableStateOf(NotificationManagerCompat.from(context).areNotificationsEnabled()) }
    var versionTaps by remember { mutableIntStateOf(0) }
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
    OnResume { notifications = NotificationManagerCompat.from(context).areNotificationsEnabled() }
    fun launch(intent: Intent) { runCatching { context.startActivity(intent) }.onFailure { error = "No app is available to open this action." } }
    Column(Modifier.fillMaxSize()) {
        PageHeader(when (section) { "rewind" -> "Rewind settings"; "notifications" -> "Notifications"; else -> "Settings" }, back = back)
        if (section != null) ErrorNotice(error ?: state.errors["profile"])
        LazyColumn(Modifier.weight(1f).testTag("settings.list"), contentPadding = PaddingValues(horizontal = 20.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(18.dp)) {
            if (section == null) item {
                PaperCard(Modifier.fillMaxWidth().clickable { go("profile") }) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                        AssistantAvatar(state.profile.avatar, 54)
                        Column(Modifier.weight(1f)) {
                            Text(state.profile.displayName.ifBlank { state.account?.name ?: "Welcome" }, style = MaterialTheme.typography.titleLarge)
                            PlanBadge(state.profile.planPro)
                            Text(state.account?.email ?: if (state.account?.development == true) "Connected to your Impo server" else "Signed in", color = Muted)
                        }
                    }
                }
            }
            if (section == null) item {
                SectionLabel("You")
                PaperCard {
                    SettingsLink("Your profile", "Your name and what ${state.profile.assistantName} knows about you", ImpoIcons.User) { go("profile") }
                    SettingsLink("Connections", "Calendar, Health, Gmail and 100+ apps", ImpoIcons.Plug, "settings.connections") { go("connections") }
                    SettingsLink("Gadgets", "Set up hardware that talks to ${state.profile.assistantName}", ImpoIcons.Waypoints) { go("gadgets") }
                    SettingsLink("Notifications", "Conversations, triggers and Today", ImpoIcons.Bell) { go("notifications") }
                    SettingsLink("Plan", planSummary(state.profile), ImpoIcons.Sparkles, "settings.plan") { go("plan") }
                }
            }
            if (section == null) item {
                SectionLabel("Mode")
                PaperCard {
                    listOf(
                        "Balanced" to "Fast and economical for everyday tasks.",
                        "Power" to "More capable for reasoning and detailed work.",
                    ).forEach { (mode, description) ->
                        // Power is part of Impo Pro (contracts/subscriptions.md): a Free account sees the plan, not a refused request.
                        val locked = mode == "Power" && !state.profile.planPro
                        Row(Modifier.fillMaxWidth().selectable(
                            selected = state.profile.mode == mode,
                            enabled = "profile" !in state.busy,
                            role = androidx.compose.ui.semantics.Role.RadioButton,
                            onClick = { if (locked) go("plan/power") else vm.saveProfile(state.profile.copy(mode = mode)) },
                        ).testTag("settings.mode.${mode.lowercase()}").padding(vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                            RadioButton(selected = state.profile.mode == mode, onClick = null)
                            Column(Modifier.padding(start = 12.dp).weight(1f)) {
                                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    Text(mode, style = MaterialTheme.typography.titleMedium)
                                    if (mode == "Power") Surface(color = Sage, shape = MaterialTheme.shapes.small, modifier = Modifier.semantics { contentDescription = if (locked) "Part of Impo Pro" else "Included in your plan" }) {
                                        Text("Pro", style = MaterialTheme.typography.labelMedium, color = Muted, modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp))
                                    }
                                }
                                Text(description, style = MaterialTheme.typography.bodySmall, color = Muted)
                            }
                        }
                    }
                    Text("Applies to your next conversation reply and Brief on all your devices. Work already running keeps its current model.", color = Muted, style = MaterialTheme.typography.bodySmall)
                    if ("profile" in state.busy) Text("Saving mode…", color = Muted)
                    ErrorNotice(state.errors["profile"], if ("profile" !in state.busy) vm::retryProfile else null)
                }
            }
            if (section == null) item {
                SectionLabel("Appearance")
                AppearanceSettings()
            }
            if (section == "rewind") item {
                SectionLabel("Location")
                PaperCard {
                    SettingsToggle("Add location to Rewind", "Adds the city or area of each Rewind, including while your phone is locked. Stops when the Rewind stops. Coordinates are not sent to Impo.", state.profile.recordingLocation, "settings.location") { enabled ->
                        if (enabled) locationConsent = true else {
                            NativeBridge.setRecordingLocation(context, false)
                            vm.saveProfile(state.profile.copy(recordingLocation = false))
                        }
                    }
                    TextButton(onClick = { launch(appSettings(context)) }) { Text("Location permission settings") }
                }
            }
            if (section == "rewind") item {
                SectionLabel("Sync")
                PaperCard {
                    SettingsToggle("Upload on Wi-Fi only", "Rewinds upload while they run. The summary is written when a Rewind ends.", state.profile.wifiOnly, "settings.wifi") {
                        vm.saveProfile(state.profile.copy(wifiOnly = it))
                    }
                    if (recording.pendingBatches > 0) Text("${recording.pendingBatches} ${if (recording.pendingBatches == 1) "recording" else "recordings"} saved on this device, waiting to sync.", color = Muted)
                    TextButton(onClick = { NativeBridge.retryUploads(context) }) { Text("Sync now") }
                    SettingsLink("Original recordings", "Review sources and voice ownership", ImpoIcons.FileText) { go("recordings") }
                    Text("Microphone access is requested when you start Rewind. Rewind never starts automatically after a restart.", color = Muted, style = MaterialTheme.typography.bodySmall)
                }
            }
            if (section == "notifications") item {
                SectionLabel("Notify me about")
                PaperCard { NotificationCategories(vm) }
            }
            if (section == "notifications") item {
                SectionLabel("On this device")
                PaperCard {
                    val canAsk = Build.VERSION.SDK_INT >= 33 && ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
                    if (!notifications && canAsk) TextButton(onClick = { notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS) }) { Text("Enable notifications") }
                    else {
                        Text(if (notifications) "Notifications are allowed" else "Notifications are off in Android settings")
                        TextButton(onClick = { launch(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)) }) { Text("Open notification settings") }
                    }
                }
            }
            if (section == null) item {
                SectionLabel("About")
                PaperCard {
                    SettingsLink("Privacy Policy", null, ImpoIcons.ShieldCheck) { openWeb(context, "https://impo.ai/privacy/") }
                    SettingsLink("Terms of Service", null, ImpoIcons.FileText) { openWeb(context, "https://impo.ai/terms/") }
                    SettingsLink("Contact support", "info@impo.ai", ImpoIcons.Mail) { launch(mail("Impo support", "Account: ${state.account?.email.orEmpty()}")) }
                    SettingsLink("Discord support", "Get help from the Impo community", ImpoIcons.MessageCircle) { openWeb(context, "https://discord.gg/84ZYn3xcGV") }
                    Text("Impo ${BuildConfig.VERSION_NAME}", color = Muted, modifier = Modifier.fillMaxWidth().clickable {
                        if (BuildConfig.DEBUG && ++versionTaps >= 5) debug = true
                    }.padding(vertical = 14.dp), style = MaterialTheme.typography.bodySmall)
                }
            }
            if (section == null) item {
                SectionLabel("Account")
                ErrorNotice(error ?: state.errors["account"])
                OutlinedButton(onClick = { signOut = true }, modifier = Modifier.fillMaxWidth().testTag("settings.signOut")) { Text("Sign out") }
                TextButton(onClick = { deletion = true }, modifier = Modifier.fillMaxWidth()) { Text("Delete account", color = MaterialTheme.colorScheme.error) }
                Spacer(Modifier.height(20.dp))
            }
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
    if (deletion) DeleteAccountDialog(vm) { deletion = false }
    if (debug && BuildConfig.DEBUG) AlertDialog(onDismissRequest = { debug = false }, title = { Text("Use local API server") }, text = {
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text("Chat connects to your Impo API server. API keys stay on that server. This signs you into its development account.")
            OutlinedTextField(endpoint, { endpoint = it }, label = { Text("API URL") }, singleLine = true)
        }
    }, confirmButton = { TextButton(onClick = { scope.launch { runCatching { vm.auth.connectDevelopment(endpoint); debug = false }.onFailure { error = it.message } } }) { Text("Connect") } },
        dismissButton = { TextButton(onClick = { debug = false }) { Text("Cancel") } })
}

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
    LaunchedEffect(Unit) { refreshNative(); vm.refreshConnectors() }
    OnResume { refreshNative(); vm.refreshConnectors() }
    val filtered = state.connectors.filter { search.isBlank() || it.name.contains(search, true) || it.toolkit.contains(search, true) || it.description?.contains(search, true) == true }
    Column(Modifier.fillMaxSize().then(if (onContinue != null) Modifier.safeDrawingPadding() else Modifier)) {
        PageHeader("Connections", if (onContinue != null) "I need to know you to help you." else "Make a little more possible.", back) {
            IconButton(onClick = { refreshNative(); vm.refreshConnectors() }) { Icon(ImpoIcons.RefreshCw, "Refresh connections") }
        }
        BusyLine("connectors" in state.busy)
        ErrorNotice(error)
        if (onContinue != null) ErrorNotice(state.errors["profile"], if ("profile" !in state.busy) vm::retryProfile else null)
        LazyColumn(Modifier.weight(1f).testTag("connections.list"), contentPadding = PaddingValues(20.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
            if (onContinue == null && initialToolkit == null) item {
                Text("Choose what your agent can read on this Android device and from connected accounts. When you ask, the relevant results are sent to Impo and its AI service to answer you.", color = Muted)
            }
            if (initialToolkit == null) item {
                SectionLabel("On this Android device")
                PaperCard {
                    SettingsToggle("Calendar", when {
                        !state.profile.calendarEnabled -> "Not connected"
                        calendarGranted -> "Connected · read-only"
                        else -> "Permission needed in Android settings"
                    }, state.profile.calendarEnabled, "connections.calendar") { enabled ->
                        if (enabled) consent = "calendar" else vm.saveProfile(state.profile.copy(calendarEnabled = false))
                    }
                    Text("Read events to help plan your day. Impo does not create or change events.", color = Muted, style = MaterialTheme.typography.bodySmall)
                    if (state.profile.calendarEnabled && !calendarGranted) TextButton(onClick = { calendarPermission.launch(Manifest.permission.READ_CALENDAR) }) { Text("Review access") }
                    HorizontalDivider(color = Border)
                    SettingsToggle("Health Connect", when {
                        !healthAvailable -> "Unavailable or needs an update on this device"
                        !state.profile.healthEnabled -> "Not connected"
                        healthGrants.containsAll(vm.deviceAdapter.healthPermissions) -> "Connected · all ${vm.deviceAdapter.healthPermissions.size} read permissions"
                        healthGrants.any { it in vm.deviceAdapter.healthPermissions } -> "Connected · some read permissions"
                        else -> "Read permissions needed"
                    }, state.profile.healthEnabled, "connections.health", enabled = healthAvailable || state.profile.healthEnabled) { enabled ->
                        if (enabled) consent = "health" else vm.saveProfile(state.profile.copy(healthEnabled = false))
                    }
                    Text("Read the Health data you choose to share: activity, heart and vitals, body measurements, sleep, workouts and nutrition. Your agent gets the full records it asks for, not a summary. Impo does not write to Health.", color = Muted, style = MaterialTheme.typography.bodySmall)
                    Text("Health Connect keeps read permission private. No returned data can mean no records or no access. Missing samples stay unknown; Impo never treats missing health data as zero activity.", color = Muted, style = MaterialTheme.typography.bodySmall)
                    if (healthAvailable) TextButton(onClick = { consent = "health" }) { Text("Review access") }
                    else TextButton(onClick = { openWeb(context, "https://play.google.com/store/apps/details?id=com.google.android.apps.healthdata") }) { Text("Get Health Connect") }
                    HorizontalDivider(color = Border)
                    SettingsToggle("Contacts", when {
                        !state.profile.contactsEnabled -> "Not connected"
                        contactsGranted -> "Connected · read-only"
                        else -> "Permission needed in Android settings"
                    }, state.profile.contactsEnabled, "connections.contacts") { enabled ->
                        if (enabled) consent = "contacts" else vm.saveProfile(state.profile.copy(contactsEnabled = false))
                    }
                    Text("Look up people you ask about. Impo does not change your contacts.", color = Muted, style = MaterialTheme.typography.bodySmall)
                    if (state.profile.contactsEnabled && !contactsGranted) TextButton(onClick = { contactsPermission.launch(Manifest.permission.READ_CONTACTS) }) { Text("Review access") }
                    TextButton(onClick = { runCatching { context.startActivity(appSettings(context)) }.onFailure { error = "Couldn't open Android settings." } }) { Text("Open Android permissions") }
                    ErrorNotice(deviceError)
                }
            }
            item {
                SectionLabel("Apps")
                OutlinedTextField(search, { search = it }, modifier = Modifier.fillMaxWidth().testTag("connections.search"), singleLine = true,
                    label = { Text("Search apps") }, leadingIcon = { Icon(ImpoIcons.Search, null) })
                Text("Connect an account and ask Impo to work in it for you.", color = Muted, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = 8.dp))
                ErrorNotice(state.errors["connectors"], vm::refreshConnectors)
            }
            if (filtered.isEmpty() && "connectors" !in state.busy && state.errors["connectors"] == null) item {
                EmptyState(if (search.isBlank()) "No apps available yet" else "No apps match “$search”.", if (search.isBlank()) "The service directory is empty. Refresh to check again." else "Try another app name.")
            }
            items(filtered, key = { it.toolkit }) { connector ->
                PaperCard(Modifier.fillMaxWidth().testTag("connector.${connector.toolkit}")) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        Icon(ImpoIcons.Plug, null, tint = Forest)
                        Column(Modifier.weight(1f)) {
                            Text(connector.name, style = MaterialTheme.typography.titleMedium)
                            Text(connectorStatus(connector), color = Muted, style = MaterialTheme.typography.bodySmall)
                        }
                    }
                    connector.description?.takeIf { it.isNotBlank() }?.let { Text(it, color = Muted, style = MaterialTheme.typography.bodySmall) }
                    if (connector.status == "connected") TextButton(onClick = { disconnect = connector }, enabled = "connectors" !in state.busy) { Text("Disconnect") }
                    else Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(onClick = { vm.connect(connector.toolkit) { openWeb(context, it) } }, enabled = "connectors" !in state.busy) {
                            Text(if (connector.status == "expired") "Reconnect" else if (connector.status == "pending") "Continue connection" else "Connect")
                        }
                        if (connector.status == "pending") TextButton(onClick = vm::refreshConnectors) { Text("Refresh") }
                    }
                    if (connector.status == "pending") Text("Authorize in the secure browser, then return here. Your account is connected only after the server verifies it. Impo uses ${connector.name} only when you ask. Relevant content is sent to Impo and its AI service when you ask.", color = Muted, style = MaterialTheme.typography.bodySmall)
                }
            }
        }
        if (onContinue != null) Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 12.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Button(onClick = onContinue, enabled = "profile" !in state.busy,
                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("onboarding.finish")) {
                Text(if ("profile" in state.busy) "Saving…" else "Continue")
            }
            Text("Choose what to share · all optional", color = Muted, style = MaterialTheme.typography.bodySmall)
        }
    }
    consent?.let { kind ->
        val title = when (kind) { "calendar" -> "Connect Calendar?"; "contacts" -> "Connect Contacts?"; else -> "Connect Health?" }
        val detail = when (kind) {
            "calendar" -> "When your agent requests calendar context, Impo can read events on this device and send the requested event details to your Impo account. It cannot create, change or delete events."
            "contacts" -> "When you ask about someone, Impo can search contacts on this device and send the matching contact cards (names, companies, roles, phone numbers, email and postal addresses, websites, messaging handles, dates and relations) to your Impo account. It does not upload your whole address book or change contacts."
            else -> "Choose which Health Connect data Impo may read. When your agent asks for it, Impo sends the requested records for the time span you asked about (for example every heart-rate reading of a night, as raw records) to your Impo account. Impo never writes Health data."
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
    disconnect?.let { connector -> AlertDialog(onDismissRequest = { disconnect = null }, title = { Text("Disconnect ${connector.name}?") },
        text = { Text("Your agent will no longer be able to use this connection. You can connect it again later.") },
        confirmButton = { TextButton(onClick = { disconnect = null; vm.disconnect(connector.toolkit) }) { Text("Disconnect") } },
        dismissButton = { TextButton(onClick = { disconnect = null }) { Text("Cancel") } }) }
}

@Composable fun BriefSettingsScreen(vm: AppViewModel, state: AppState, back: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val initial = state.briefSettings ?: vm.defaultBriefSettings()
    var content by rememberSaveable(initial, stateSaver = Saver<ai.impo.client.BriefContentPreferences, String>(
        save = { ProtocolJson.encodeToString(it) }, restore = { ProtocolJson.decodeFromString(it) })) { mutableStateOf(initial.contentPreferences ?: ai.impo.client.BriefContentPreferences()) }
    var name by rememberSaveable(initial) { mutableStateOf(initial.displayName) }
    var zone by rememberSaveable(initial) { mutableStateOf(initial.timeZone) }
    var locale by rememberSaveable(initial) { mutableStateOf(initial.locale) }
    var city by rememberSaveable(initial) { mutableStateOf(initial.location?.city.orEmpty()) }
    var country by rememberSaveable(initial) { mutableStateOf(initial.location?.country.orEmpty()) }
    var slots by rememberSaveable(initial, stateSaver = Saver<List<BriefSlot>, String>(
        save = { ProtocolJson.encodeToString(it) }, restore = { ProtocolJson.decodeFromString(it) })) { mutableStateOf(initial.slots.filter { it.id == "morning" }.ifEmpty { listOf(BriefSlot("morning", "Morning Brief", 8, false)) }) }
    var chosenLocation by remember(initial) { mutableStateOf(initial.location) }
    var locating by remember { mutableStateOf(false) }
    var validation by remember { mutableStateOf<String?>(null) }
    fun findCity() {
        locating = true; validation = null
        scope.launch {
            runCatching { BriefCityReader.read(context) }.onSuccess { value ->
                chosenLocation = value; city = value.city; country = value.country
            }.onFailure { validation = "Your city couldn't be found. Check location access or enter it manually." }
            locating = false
        }
    }
    val cityPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { grants ->
        if (grants[Manifest.permission.ACCESS_COARSE_LOCATION] == true || grants[Manifest.permission.ACCESS_FINE_LOCATION] == true) findCity()
        else validation = "Location wasn't allowed. You can still enter a city manually."
    }
    Column(Modifier.fillMaxSize()) {
        PageHeader("Today preferences", back = back)
        BusyLine("briefSettings" in state.busy)
        Column(Modifier.weight(1f).imePadding().verticalScroll(rememberScrollState()).padding(20.dp), verticalArrangement = Arrangement.spacedBy(18.dp)) {
            PaperCard {
                Text("What appears in Today", style = MaterialTheme.typography.titleLarge)
                listOf("suggestion" to "Next steps", "connect" to "Connection suggestions", "recap" to "Earlier brief updates").forEach { (key, label) ->
                    SettingsToggle(label, "", content.categories[key] != false, "briefSettings.category.$key") { value -> content = content.copy(categories = content.categories + (key to value)) }
                }
                Text("Show or hide historical summaries with Earlier brief updates. Rewind-ready posts remain in Today. Manage push alerts in Notifications.", color = Muted, style = MaterialTheme.typography.bodySmall)
                TextButton(onClick = { vm.resetBriefTopics() }, enabled = "briefSettings" !in state.busy) { Text("Restore hidden suggestions") }
            }
            PaperCard {
                Text("Your context", style = MaterialTheme.typography.titleLarge)
                OutlinedTextField(name, { name = it.take(100) }, label = { Text("Your name") }, singleLine = true, modifier = Modifier.fillMaxWidth().testTag("briefSettings.name"))
                OutlinedTextField(locale, { locale = it.take(40) }, label = { Text("Today language") }, supportingText = { Text("Language code, such as en-US or zh-CN") }, singleLine = true, modifier = Modifier.fillMaxWidth().testTag("briefSettings.locale"))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    TextButton(onClick = { locale = "en-US" }) { Text("English") }
                    TextButton(onClick = { locale = "zh-CN" }) { Text("Chinese") }
                    TextButton(onClick = { locale = Locale.getDefault().toLanguageTag() }) { Text("Device") }
                }
                OutlinedTextField(zone, { zone = it.take(100) }, label = { Text("Time zone") }, singleLine = true, modifier = Modifier.fillMaxWidth().testTag("briefSettings.zone"))
                TextButton(onClick = { zone = ZoneId.systemDefault().id }) { Text("Use device time zone") }
            }
            PaperCard {
                Text("Morning Brief", style = MaterialTheme.typography.titleLarge)
                Text("Once each day, on the first check within three hours of this time. Checks run about an hour apart.", color = Muted)
                slots.forEach { slot -> key(slot.id) {
                    BriefSlotEditor(slot, canRemove = false,
                        update = { edited -> slots = slots.map { if (it.id == edited.id) edited else it } },
                        remove = { slots = slots.filterNot { it.id == slot.id } })
                } }

            }
            PaperCard {
                Text("Your city", style = MaterialTheme.typography.titleLarge)
                Text("Morning Brief follows your time zone. Rewind can attach nearby places while it is on, including with the screen locked. Coordinates stay on this device.", color = Muted)
                OutlinedTextField(city, { city = it.take(100) }, label = { Text("City") }, singleLine = true, modifier = Modifier.fillMaxWidth().testTag("briefSettings.city"))
                OutlinedTextField(country, { country = it.take(100) }, label = { Text("Country or region") }, singleLine = true, modifier = Modifier.fillMaxWidth().testTag("briefSettings.country"))
                OutlinedButton(onClick = { cityPermission.launch(arrayOf(Manifest.permission.ACCESS_COARSE_LOCATION, Manifest.permission.ACCESS_FINE_LOCATION)) }, enabled = !locating) {
                    Icon(ImpoIcons.LocateFixed, null); Spacer(Modifier.width(8.dp)); Text(if (locating) "Updating your city…" else "Refresh current city")
                }
                if (chosenLocation?.source == "device" && city == chosenLocation?.city && country == chosenLocation?.country)
                    Text("Device city captured ${shortDate(chosenLocation!!.capturedAt)}. It expires from Brief context after 24 hours.", color = Muted, style = MaterialTheme.typography.bodySmall)
                if (city.isNotBlank() || country.isNotBlank()) TextButton(onClick = { city = ""; country = "" }) { Text("Remove chosen city") }
            }
            ErrorNotice(validation ?: state.errors["briefSettings"])
            Button(onClick = {
                validation = validateBriefSettings(zone, locale, slots, city, country)
                if (validation == null) {
                    val location = when {
                        city.isBlank() -> null
                        chosenLocation?.let { city.trim() == it.city && country.trim() == it.country } == true -> chosenLocation
                        else -> BriefLocation(city.trim(), country.trim(), wireTimestamp(Instant.now()), "manual")
                    }
                    vm.saveBriefSettings(BriefSettings(zone.trim(), locale.trim(), name.trim(), location, slots.map { it.copy(label = it.label.trim()) }, content), back)
                }
            }, enabled = "briefSettings" !in state.busy, modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp).testTag("briefSettings.save")) { Text("Save") }
            Spacer(Modifier.height(20.dp))
        }
    }
}

internal fun validateBriefSettings(zone: String, locale: String, slots: List<BriefSlot>, city: String, country: String): String? = when {
    zone.trim() !in ZoneId.getAvailableZoneIds() && zone.trim() !in setOf("UTC", "GMT") -> "Choose a valid time zone, such as Asia/Shanghai."
    !locale.trim().matches(Regex("[A-Za-z0-9_-]{2,40}")) -> "Enter a valid language code, such as en-US or zh-CN."
    slots.size !in 1..6 -> "Choose between one and six Brief times."
    slots.any { !it.id.matches(Regex("[a-z][a-z0-9-]{0,39}")) } || slots.map { it.id }.distinct().size != slots.size -> "Every Brief time needs a unique identifier."
    slots.any { it.label.isBlank() || it.label.length > 60 || it.hour !in 0..23 } -> "Give every Brief a name and a valid hour."
    slots.filter { it.enabled }.map { it.hour }.let { it.distinct().size != it.size } -> "Enabled Brief times must use different hours."
    city.isNotBlank() && country.isBlank() -> "Add a country for your city."
    city.length > 100 || country.length > 100 -> "Keep the city and country names under 100 characters."
    else -> null
}

@Composable private fun BriefSlotEditor(slot: BriefSlot, canRemove: Boolean, update: (BriefSlot) -> Unit, remove: () -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Switch(checked = slot.enabled, onCheckedChange = { update(slot.copy(enabled = it)) })
            Text(if (slot.enabled) "Enabled" else "Paused", Modifier.weight(1f), color = Muted)
            if (canRemove) IconButton(onClick = remove) { Icon(ImpoIcons.X, "Remove ${slot.label}") }
        }
        OutlinedTextField(slot.label, { update(slot.copy(label = it.take(60))) }, label = { Text("Brief name") }, singleLine = true, modifier = Modifier.fillMaxWidth())
        Box {
            OutlinedButton(onClick = { expanded = true }, modifier = Modifier.fillMaxWidth()) {
                Icon(ImpoIcons.Clock, null); Spacer(Modifier.width(8.dp)); Text("%02d:00".format(slot.hour)); Spacer(Modifier.weight(1f)); Icon(ImpoIcons.ChevronDown, null)
            }
            DropdownMenu(expanded, onDismissRequest = { expanded = false }, modifier = Modifier.heightIn(max = 300.dp)) {
                (0..23).forEach { hour -> DropdownMenuItem(text = { Text("%02d:00".format(hour)) }, onClick = { update(slot.copy(hour = hour)); expanded = false }) }
            }
        }
        HorizontalDivider(color = Border, modifier = Modifier.padding(vertical = 8.dp))
    }
}

@Composable internal fun SettingsToggle(title: String, detail: String, checked: Boolean, tag: String, enabled: Boolean = true, change: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min = 56.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            Text(detail, style = MaterialTheme.typography.bodySmall, color = Muted)
        }
        Switch(checked, onCheckedChange = change, enabled = enabled, modifier = Modifier.testTag(tag))
    }
}
@Composable internal fun SettingsLink(title: String, detail: String?, icon: ImageVector, tag: String? = null, click: () -> Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min = 54.dp).then(if (tag != null) Modifier.testTag(tag) else Modifier).clickable(onClick = click),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Icon(icon, null, tint = Forest)
        Column(Modifier.weight(1f).padding(vertical = 8.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            detail?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = Muted) }
        }
        Icon(ImpoIcons.ChevronRight, null, tint = Muted)
    }
}
@Composable private fun OnResume(action: () -> Unit) {
    val owner = LocalLifecycleOwner.current
    val latest by rememberUpdatedState(action)
    DisposableEffect(owner) {
        val observer = LifecycleEventObserver { _, event -> if (event == Lifecycle.Event.ON_RESUME) latest() }
        owner.lifecycle.addObserver(observer)
        onDispose { owner.lifecycle.removeObserver(observer) }
    }
}
internal fun planSummary(profile: UserSettings): String = when {
    !profile.planPro -> "Free · Pro adds Power mode and Rewinds up to 8 hours"
    profile.planExpiresAt == null -> "Impo Pro"
    else -> "Impo Pro · ${if (profile.planWillRenew) "Renews" else "Ends"} ${shortDate(profile.planExpiresAt)}"
}
private fun connectorStatus(connector: Connector) = when (connector.status) {
    "connected" -> connector.email ?: "Connected"
    "pending" -> "Waiting for authorization"
    "expired" -> "Connection expired · connect again"
    "disconnected" -> "Not connected"
    else -> humanStatus(connector.status)
}
private fun appSettings(context: Context) = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${context.packageName}"))
private fun mail(subject: String, body: String) = Intent(Intent.ACTION_SENDTO, Uri.parse("mailto:info@impo.ai"))
    .putExtra(Intent.EXTRA_SUBJECT, subject).putExtra(Intent.EXTRA_TEXT, body)

@Composable private fun AppearanceSettings() {
    val store = (LocalContext.current.applicationContext as ai.impo.ImpoApplication).appearance
    val appearance by store.appearance.collectAsStateWithLifecycle()
    PaperCard(Modifier.fillMaxWidth()) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            ai.impo.data.Appearance.entries.forEach { value ->
                Column(Modifier.weight(1f).selectable(appearance == value, role = androidx.compose.ui.semantics.Role.RadioButton,
                    onClick = { store.set(value) }).testTag("settings.appearance.${value.value}").padding(vertical = 8.dp),
                    horizontalAlignment = Alignment.CenterHorizontally) {
                    RadioButton(selected = appearance == value, onClick = null)
                    Text(value.title)
                }
            }
        }
        Text("Choose a look for this device. System follows your device settings.", color = Muted, style = MaterialTheme.typography.bodySmall)
    }
}

package ai.impo.ui

import ai.impo.FeatureNames
import ai.impo.client.IMPO_GAME_HOST
import ai.impo.client.MiniGameRuntime
import ai.impo.displayName
import ai.impo.title
import ai.impo.detail
import ai.impo.text
import ai.impo.label
import ai.impo.appString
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
import ai.impo.client.FamilyRules
import ai.impo.FamilyText
import androidx.compose.foundation.selection.selectable
import ai.impo.client.wireTimestamp
import ai.impo.data.AppState
import ai.impo.data.AppViewModel
import ai.impo.data.UserSettings
import ai.impo.nativebridge.NativeBridge
import kotlinx.coroutines.launch
import java.time.Instant
import java.util.UUID

/** Settings groups and native detail panels (contracts/settings.md). */
@Composable fun SettingsScreen(vm: AppViewModel, state: AppState, go: (String) -> Unit, back: () -> Unit, section: String? = null, aiOff: Boolean = false, openDeletionGroup: ((ai.impo.client.OwnerContext) -> Unit)? = null) {
    val context = LocalContext.current
    // The profile is always current (contracts/sync.md); the Saved logins row needs the Vault.
    if (!aiOff) {
        ShowsResource(vm, state.account?.contextScope, "vault")
        ShowsResource(vm, state.account?.contextScope, "todaySettings")
    }
    val scope = rememberCoroutineScope()
    val appearanceStore = (context.applicationContext as ai.impo.ImpoApplication).appearance
    val appearance by appearanceStore.appearance.collectAsStateWithLifecycle()
    val updates = vm.app.updates
    val analytics = (context.applicationContext as ai.impo.ImpoApplication).analytics
    val analyticsEnabled by analytics.enabled.collectAsStateWithLifecycle()
    // Detail panels keep the index on the back stack.
    var panel by rememberSaveable(state.account?.contextScope) { mutableStateOf<String?>(null) }
    LaunchedEffect(section, panel) { if (section == null && panel == "updates") updates.pageOpened() }
    fun closePanel() { panel = settingsPanelParent(panel) }
    BackHandler(enabled = panel != null) { closePanel() }
    val indexScroll = androidx.compose.foundation.lazy.rememberLazyListState()
    val detailScroll = rememberSaveable(panel, section, saver = androidx.compose.foundation.lazy.LazyListState.Saver) {
        androidx.compose.foundation.lazy.LazyListState()
    }
    var signOut by remember { mutableStateOf(false) }
    var deletion by remember { mutableStateOf(false) }
    var locationConsent by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val notificationAccess = rememberNotificationAccess { error = appString(R.string.settings_no_app_is_available_to) }
    val notifications = notificationAccess.enabled
    val debugMode by vm.debug.enabled.collectAsStateWithLifecycle()
    var debug by remember { mutableStateOf(false) }
    var endpoint by rememberSaveable { mutableStateOf(state.account?.baseUrl.orEmpty()) }
    val accountScope = state.account?.contextScope
    val cityPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { grants ->
        if (grants.isNotEmpty()) context.noteDevicePermission(Manifest.permission.ACCESS_COARSE_LOCATION)
        if (grants.values.any { it }) scope.launch {
            try {
                val city = ai.impo.nativebridge.BriefCityReader.read(context)
                val current = vm.state.value
                if (current.account?.contextScope == accountScope && current.activeFamily == null) vm.saveLocation(city.copy(source = "device"))
            } catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
            catch (_: Exception) { error = appString(R.string.about_you_your_city_couldnt_be_found) }
        } else if (grants.isNotEmpty()) error = appString(R.string.about_you_location_wasnt_allowed_you_can)
    }
    val locationPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { grants ->
        if (grants.isNotEmpty()) context.noteDevicePermission(Manifest.permission.ACCESS_COARSE_LOCATION)
        val granted = grants[Manifest.permission.ACCESS_COARSE_LOCATION] == true || grants[Manifest.permission.ACCESS_FINE_LOCATION] == true
        if (granted) {
            NativeBridge.setRecordingLocation(context, true)
            vm.saveProfile(vm.state.value.profile.copy(recordingLocation = true))
        } else error = appString(R.string.settings_location_wasnt_allowed_rewind_still)
    }
    // Counts returns to the app, so This phone rereads its permission lines.
    var resumes by remember { mutableIntStateOf(0) }
    OnResume { resumes++ }
    var healthGrants by remember { mutableStateOf<Set<String>>(emptySet()) }
    LaunchedEffect(resumes) {
        try { healthGrants = vm.deviceAdapter.grantedHealthPermissions() }
        catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
        catch (_: Exception) { /* An unavailable provider does not establish permission denial. */ }
    }
    fun launch(intent: Intent) { runCatching { context.startActivity(intent) }.onFailure { error = appString(R.string.settings_no_app_is_available_to) } }
    val phone by vm.auth.phone.collectAsStateWithLifecycle()
    var addingPhone by remember { mutableStateOf(false) }
    if (addingPhone) {
        AddPhoneScreen(remember { vm.auth.addPhoneFlow() }, prompt = false) { addingPhone = false }
        return
    }
    val title = when {
        section == "rewind" -> appString(R.string.settings_rewind_settings)
        section == "notifications" -> appString(R.string.common_notifications)
        section == "today" -> ai.impo.FeatureNames.moments
        panel == "voice" -> stringResource(R.string.settings_voice_input)
        else -> settingsPanels[panel] ?: appString(R.string.common_settings)
    }
    val person = personalPlanProfile(state.profile, state.activeFamily != null, state.billing.plan)
    val email = state.account?.email ?: if (state.account?.development == true) appString(R.string.settings_connected_to_your_impo_server) else null
    // Rewind on this phone: shared by This phone and the Rewind settings opened from Rewind.
    val rewindDevice: @Composable () -> Unit = {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            SettingsLink(appString(R.string.settings_location_permission_settings), null, ImpoIcons.MapPin, external = true) { launch(appSettings(context)) }
            SettingsToggle(appString(R.string.settings_add_location_to_rewind), appString(R.string.settings_adds_the_city_or_area), state.profile.recordingLocation, "settings.location") { enabled ->
                if (enabled) locationConsent = true else {
                    NativeBridge.setRecordingLocation(context, false)
                    vm.saveProfile(state.profile.copy(recordingLocation = false))
                }
            }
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
                        if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) add(appString(R.string.common_microphone))
                        if (listOf(Manifest.permission.ACCESS_COARSE_LOCATION, Manifest.permission.ACCESS_FINE_LOCATION).any {
                            ContextCompat.checkSelfPermission(context, it) == PackageManager.PERMISSION_GRANTED }) add(appString(R.string.common_location))
                        if (notifications) add(appString(R.string.common_notifications))
                        if (healthGrants.any { it in vm.deviceAdapter.healthPermissions }) add(appString(R.string.common_health_connect))
                        if (ContextCompat.checkSelfPermission(context, Manifest.permission.READ_CALENDAR) == PackageManager.PERMISSION_GRANTED) add(appString(R.string.common_calendar))
                        if (ContextCompat.checkSelfPermission(context, Manifest.permission.READ_CONTACTS) == PackageManager.PERMISSION_GRANTED) add(appString(R.string.common_contacts))
                    } }, appearance.title, { panel = it }, go, appLanguage = { launch(appLanguageSettings(context)) })
                }
                item { FormSection { FormButton(appString(R.string.common_sign_out), { signOut = true }, Modifier.testTag("settings.signOut"), color = LocalImpoColors.current.destructive, textAlign = TextAlign.Center) } }
                item {
                    Text(appString(R.string.settings_build_version, productName(), BuildConfig.VERSION_NAME, BuildConfig.VERSION_CODE, appChannel), color = Muted, textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)
                        .padding(vertical = 14.dp).testTag("settings.version"), style = MaterialTheme.typography.labelMedium)
                }
            }
            if (section == null && panel == "account") {
                item { AccountNameForm(vm, state) }
                item { SettingsEyebrow(appString(R.string.settings_sign_in_and_security)) }
                item {
                    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        Text(email ?: appString(R.string.settings_not_signed_in), style = MaterialTheme.typography.bodyLarge, color = if (email != null) Ink else Muted, modifier = Modifier.testTag("settings.email"))
                        phone?.let { current ->
                            current.number?.let { if (it != email) Text(it, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.testTag("settings.phone")) }
                                ?: SecondaryCapsule(appString(R.string.settings_add_phone_number), { addingPhone = true }, Modifier.testTag("settings.phone"), fill = false)
                        }
                        ErrorNotice(state.errors["account"])
                    }
                }
                if (!aiOff) item { NameAndLinks(vm, state, agentReference(state.profile)) }
                item { QuietCapsule(appString(R.string.settings_delete_account), { deletion = true }, Modifier.padding(top = 8.dp).testTag("settings.deleteAccount"), color = LocalImpoColors.current.destructive, fill = false) }
            }
            if (section == null && panel == "plan") {
                item {
                    PaperCard(Modifier.testTag("settings.plan.card")) {
                        ImpoBrandMark(Modifier.size(24.dp, 32.dp))
                        val known = state.activeFamily == null || state.billing.plan != null
                        val pro = known && person.planPro
                        Text(if (!known) appString(R.string.settings_plan) else if (pro) appString(R.string.settings_impo_pro) else appString(R.string.settings_free), style = MaterialTheme.typography.titleLarge)
                        Text(if (known) planDescription(person) else appString(R.string.settings_plan_every_device), style = MaterialTheme.typography.bodyLarge,
                            modifier = Modifier.testTag("settings.plan.summary"))
                        if (pro) planProvider(person.planStore)?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = Muted) }
                        if (pro) duplicateNotice(person)?.let { DuplicatePlanNotice(it, "settings.plan.duplicate") }
                        SecondaryCapsule(if (pro) appString(R.string.settings_manage_plan) else appString(R.string.settings_see_impo_pro), { go("plan") }, Modifier.testTag("settings.plan.open"), fill = false)
                        if (!known) ErrorNotice(state.billing.error, vm::openPlan)
                    }
                }
                item {
                    FormSection(modifier = Modifier.padding(top = 12.dp)) {
                        SettingsLink(appString(R.string.usage_usage), appString(R.string.usage_this_week), ImpoIcons.ChartPie, "settings.plan.usage") { panel = "planUsage" }
                    }
                }
            }
            if (section == null && panel == "planUsage") item { PersonalUsage(vm, state, go) }
            if (section == null && panel == "appearance") {
                item { AppearanceSettings(appearance, appearanceStore::set) }
            }
            if (section == null && panel == "textSize") item { TextSizeSettings() }
            if (section == null && panel == "ai") {
                item { AiDataSharingPanel(vm, state) }
                item { RewindAudioSetting(vm, state) }
                item { UsageAnalyticsSetting(analyticsEnabled, analytics::setEnabled) }
            }
            if (section == null && panel == "voice") item { VoiceInputSettings(vm, state) }
            if (section == null && panel == "debug") item {
                DebugSection(vm, localServer = { debug = true })
            }
            // This phone: what lives only on this device (the Web/Desktop "This computer"), in iOS ThisPhoneView's order.
            if (section == null && panel == "device") {
                val canAsk = notificationAccess.mayRequest
                val microphone = resumes.let { ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED }
                val location = resumes.let { listOf(Manifest.permission.ACCESS_COARSE_LOCATION, Manifest.permission.ACCESS_FINE_LOCATION)
                    .any { ContextCompat.checkSelfPermission(context, it) == PackageManager.PERMISSION_GRANTED } }
                val microphoneDenied = !microphone && resumes.let { context.devicePermissionAsked(Manifest.permission.RECORD_AUDIO) }
                val locationDenied = !location && resumes.let { context.devicePermissionAsked(Manifest.permission.ACCESS_COARSE_LOCATION) }
                item { SettingsEyebrow(appString(R.string.common_notifications)) }
                item {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(if (notifications) appString(R.string.settings_allowed) else if (canAsk) appString(R.string.settings_not_asked_yet) else appString(R.string.settings_off_in_android_settings), style = MaterialTheme.typography.bodyLarge, modifier = Modifier.testTag("phone.notifications"))
                        if (canAsk) SecondaryCapsule(appString(R.string.settings_enable_notifications), notificationAccess.turnOn, fill = false)
                        else SettingsLink(appString(R.string.settings_open_notification_settings), null, null, external = true, click = notificationAccess.settings)
                    }
                }
                item { SettingsEyebrow(appString(R.string.common_microphone)) }
                item {
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(appString(when {
                            microphone -> R.string.settings_allowed
                            microphoneDenied -> R.string.settings_off_in_android_settings
                            else -> R.string.settings_asked_the_first_time_you
                        }), style = MaterialTheme.typography.bodyLarge, modifier = Modifier.testTag("phone.microphone"))
                        Text(appString(R.string.settings_used_for_voice_messages_calls), color = Muted, style = MaterialTheme.typography.labelMedium)
                        if (microphoneDenied) SettingsLink(appString(R.string.parity_open_android_settings), null, null, external = true) { launch(appSettings(context)) }
                    }
                }
                item { SettingsEyebrow(appString(R.string.common_location)) }
                item {
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(appString(when {
                            location -> R.string.settings_allowed_while_using_impo
                            locationDenied -> R.string.settings_off_in_android_settings
                            else -> R.string.settings_not_asked_yet
                        }), style = MaterialTheme.typography.bodyLarge, modifier = Modifier.testTag("phone.location"))
                        Text(appString(R.string.parity_nearby_location_use), color = Muted, style = MaterialTheme.typography.labelMedium)
                        if (!location && !locationDenied) {
                            SecondaryCapsule(appString(R.string.parity_enable_automatic_location), {
                                cityPermission.launch(arrayOf(Manifest.permission.ACCESS_COARSE_LOCATION, Manifest.permission.ACCESS_FINE_LOCATION))
                            }, fill = false)
                        } else SettingsLink(appString(R.string.settings_location_permission_settings), null, null, external = true) { launch(appSettings(context)) }
                    }
                }
                item { SettingsEyebrow(appString(R.string.settings_on_this_android_device)) }
                item { DeviceDataControls(vm, state) }
                item { SettingsEyebrow(appString(R.string.common_rewind)) }
                item { rewindDevice() }
                item { SettingsEyebrow(appString(R.string.settings_android_permissions)) }
                item {
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        SettingsLink(appString(R.string.settings_android_permissions), appString(R.string.settings_microphone_location_notifications_calendar_and), ImpoIcons.ShieldCheck, "settings.permissions", external = true) { launch(appSettings(context)) }
                    }
                }
            }
            if (section == null && panel == "storage") item { StorageSettings(vm) }
            if (section == null && panel == "updates") item { AppUpdateSettings(updates) }
            if (section == null && panel == "help") {
                item {
                    Column {
                        SettingsLink(appString(R.string.settings_contact_support), "info@impo.ai", ImpoIcons.Mail, "settings.support", external = true) { launch(mail(appString(R.string.settings_impo_support), appString(R.string.settings_account_1_s, state.account?.email.orEmpty()))) }
                        SettingsLink(appString(R.string.settings_discord_support), appString(R.string.settings_get_help_from_the_impo), ImpoIcons.MessageCircle, "settings.discord", external = true) { openWeb(context, "https://discord.gg/84ZYn3xcGV") }

                    }
                }
            }
            if (section == null && panel == "about") {
                item { FormSection(appString(R.string.settings_impo_on_your_other_devices)) {
                    SettingsLink(appString(R.string.parity_download_impo), null, ImpoIcons.Download, external = true) { openWeb(context, "https://impo.ai/#download") }
                } }
                item { FormSection(appString(R.string.parity_policies)) {
                    SettingsLink(appString(R.string.settings_privacy_policy), null, ImpoIcons.ShieldCheck, external = true) { openWeb(context, "https://impo.ai/privacy/") }
                    FormDivider()
                    SettingsLink(appString(R.string.settings_terms_of_service), null, ImpoIcons.FileText, external = true) { openWeb(context, "https://impo.ai/terms/") }
                } }
                item { FormSection {
                    SettingsLink(appString(R.string.settings_open_source_notices), null, ImpoIcons.FileText) { panel = "notices" }
                    FormNote(appString(R.string.settings_about_build_version, BuildConfig.VERSION_NAME, BuildConfig.VERSION_CODE, appChannel))
                    DisplayDiagnosticsNote()
                } }
                item { FormSection { SettingsLink(appString(R.string.settings_debug), settingsDebugValue(debugMode), ImpoIcons.Wrench, "settings.debug") { panel = "debug" } } }
            }
            if (section == null && panel == "notices") item {
                val notices = remember { listOf("ImpoLicense.txt", "IconLicenses.txt", "AGenUILicenses.txt", "PlaceDataLicenses.txt", "StickerLicenses.txt", "ModelMakerNotices.txt").joinToString("\n\n") { file ->
                    context.assets.open(file).bufferedReader().use { it.readText() }
                } }
                Text(notices, style = MaterialTheme.typography.bodySmall, color = Ink)
            }
            // Rewind settings follow the study's order: the system permission row, then the switches, sync status and its action.
            if (section == "rewind") item {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    rewindDevice()
                    HorizontalDivider(color = Border, modifier = Modifier.padding(vertical = 12.dp))
                    SettingsLink(appString(R.string.settings_original_recordings), appString(R.string.settings_review_sources_and_voice_ownership), ImpoIcons.FileText) { go("recordings") }
                    Text(appString(R.string.settings_microphone_access_is_requested_when), color = Muted, style = MaterialTheme.typography.labelMedium,
                        modifier = Modifier.padding(top = 8.dp))
                }
            }
            if (section == "rewind") item { RewindAudioSetting(vm, state) }
            // iOS NotificationsTodayView: grouped sections; a phone with notifications off says so inside the first one.
            if (section == "notifications") item {
                val canAsk = notificationAccess.mayRequest
                NotificationCategories(vm, offNotice = if (notifications) null else ({
                    if (canAsk) FormButton(appString(R.string.settings_enable_notifications), notificationAccess.turnOn)
                    else FormButton(appString(R.string.settings_notifications_are_off_on_this_phone), notificationAccess.settings, small = true)
                }))
            }
            if (section == "today") item(key = "today") { TodaySettingsForm(vm, state) }
        }
    }
    if (locationConsent) AlertDialog(onDismissRequest = { locationConsent = false }, title = { Text(appString(R.string.settings_add_location_to_rewind_question)) },
        text = { Text(appString(R.string.settings_while_rewind_is_on_impo)) },
        confirmButton = { TextButton(onClick = { locationConsent = false; locationPermission.launch(arrayOf(Manifest.permission.ACCESS_COARSE_LOCATION, Manifest.permission.ACCESS_FINE_LOCATION)) }) { Text(appString(R.string.settings_allow_location)) } },
        dismissButton = { TextButton(onClick = { locationConsent = false }) { Text(appString(R.string.common_not_now)) } })
    if (signOut) AlertDialog(onDismissRequest = { signOut = false }, title = { Text(appString(R.string.settings_sign_out_of_impo_question)) },
        text = { Text(appString(R.string.settings_your_chats_tasks_and_memories)) },
        confirmButton = { TextButton(onClick = { signOut = false; vm.signOut() }) { Text(appString(R.string.common_sign_out)) } },
        dismissButton = { TextButton(onClick = { signOut = false }) { Text(appString(R.string.common_cancel)) } })
    if (deletion) DeleteAccountDialog(vm, openFamily = openDeletionGroup) { deletion = false }
    if (debug && BuildConfig.DEBUG) AlertDialog(onDismissRequest = { debug = false }, title = { Text(appString(R.string.settings_use_local_api_server)) }, text = {
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(appString(R.string.settings_chat_connects_to_your_impo))
            OutlinedTextField(endpoint, { endpoint = it }, label = { Text(appString(R.string.settings_api_url)) }, singleLine = true)
        }
    }, confirmButton = { TextButton(onClick = { scope.launch { runCatching { vm.auth.connectDevelopment(endpoint); debug = false }.onFailure { error = it.message } } }) { Text(appString(R.string.settings_connect)) } },
        dismissButton = { TextButton(onClick = { debug = false }) { Text(appString(R.string.common_cancel)) } })
}

/** The index panels and their page titles, in index order. */
internal val settingsPanels get() = linkedMapOf("account" to appString(R.string.common_account), "plan" to appString(R.string.settings_plan), "planUsage" to appString(R.string.usage_usage), "appearance" to appString(R.string.common_appearance), "textSize" to appString(R.string.text_size_title), "ai" to appString(R.string.common_privacy_ai_data), "device" to appString(R.string.settings_permissions), "storage" to appString(R.string.storage_title), "updates" to appString(R.string.updates_title), "help" to appString(R.string.settings_help_support), "about" to appString(R.string.settings_about_impo), "debug" to appString(R.string.settings_debug), "notices" to appString(R.string.settings_open_source_notices))

/** The plan card's line in Settings → Account (web/src/Settings.tsx). */
internal fun planDescription(profile: UserSettings): String =
    if (profile.planPro) profile.planExpiresAt?.let { appString(R.string.plan_all_devices_with_date, planStatusDate(profile.planWillRenew, it)) }
        ?: appString(R.string.plan_all_devices)
    else appString(R.string.settings_free_pro_adds_power_mode)
internal fun planProvider(store: String?): String? = when {
    store == "google" -> appString(R.string.pro_plan_managed_through_google_play)
    store == "apple" -> appString(R.string.pro_plan_managed_through_the_app_store)
    ai.impo.billing.billedOnWeb(store) -> appString(R.string.pro_plan_subscribed_on_the_web_manage)
    else -> null
}
private fun planDate(value: String) = runCatching {
    java.time.format.DateTimeFormatter.ofLocalizedDate(java.time.format.FormatStyle.MEDIUM).format(Instant.parse(value).atZone(java.time.ZoneId.systemDefault()))
}.getOrDefault(value)

/** Calendar, Health Connect and Contacts for this space's agent, read on this device: Settings → This phone → Permissions (iOS keeps them there). */
@Composable internal fun DeviceDataControls(vm: AppViewModel, state: AppState) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var calendarGranted by remember { mutableStateOf(vm.deviceAdapter.calendarGranted) }
    var contactsGranted by remember { mutableStateOf(vm.deviceAdapter.contactsGranted) }
    var healthGrants by remember { mutableStateOf(emptySet<String>()) }
    var healthAvailable by remember { mutableStateOf(vm.deviceAdapter.healthAvailable) }
    var consent by remember { mutableStateOf<String?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    val deviceError by vm.devices.error.collectAsStateWithLifecycle()
    fun refreshNative() {
        calendarGranted = vm.deviceAdapter.calendarGranted; contactsGranted = vm.deviceAdapter.contactsGranted
        healthAvailable = vm.deviceAdapter.healthAvailable
        scope.launch { runCatching { vm.deviceAdapter.grantedHealthPermissions() }.onSuccess { healthGrants = it }.onFailure { error = appString(R.string.settings_health_permissions_couldnt_refresh) } }
    }
    val calendarPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        calendarGranted = granted
        if (granted) vm.saveProfile(vm.state.value.profile.copy(calendarEnabled = true))
        else error = appString(R.string.settings_calendar_access_wasnt_allowed_you)
    }
    val contactsPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        contactsGranted = granted
        if (granted) vm.saveProfile(vm.state.value.profile.copy(contactsEnabled = true))
        else error = appString(R.string.settings_contacts_access_wasnt_allowed_your)
    }
    val healthPermission = rememberLauncherForActivityResult(vm.deviceAdapter.healthPermissionContract()) { granted ->
        healthGrants = granted
        if (granted.any { it in vm.deviceAdapter.healthPermissions }) vm.saveProfile(vm.state.value.profile.copy(healthEnabled = true))
        else error = appString(R.string.settings_no_health_read_permissions_were)
    }
    OnResume { refreshNative() }
    Column(Modifier.fillMaxWidth().testTag("device.data")) {
        ErrorNotice(error)
        SettingsToggle(appString(R.string.common_calendar), when {
            !state.profile.calendarEnabled -> appString(R.string.settings_not_connected)
            calendarGranted -> appString(R.string.settings_connected_read_only)
            else -> appString(R.string.settings_permission_needed_in_android_settings)
        }, state.profile.calendarEnabled, "connections.calendar") { enabled ->
            if (enabled) consent = "calendar" else vm.saveProfile(state.profile.copy(calendarEnabled = false))
        }
        ConnectionNote(appString(R.string.settings_read_events_to_help_plan))
        if (state.profile.calendarEnabled && !calendarGranted) QuietCapsule(appString(R.string.settings_review_access), { calendarPermission.launch(Manifest.permission.READ_CALENDAR) })
        HorizontalDivider(color = Border, modifier = Modifier.padding(vertical = 10.dp))
        SettingsToggle(appString(R.string.common_health_connect), when {
            !healthAvailable -> appString(R.string.settings_unavailable_or_needs_an_update)
            !state.profile.healthEnabled -> appString(R.string.settings_not_connected)
            healthGrants.containsAll(vm.deviceAdapter.healthPermissions) -> appString(R.string.settings_connected_all_1_s_read, vm.deviceAdapter.healthPermissions.size)
            healthGrants.any { it in vm.deviceAdapter.healthPermissions } -> appString(R.string.settings_connected_some_read_permissions)
            else -> appString(R.string.settings_read_permissions_needed)
        }, state.profile.healthEnabled, "connections.health", enabled = healthAvailable || state.profile.healthEnabled) { enabled ->
            if (enabled) consent = "health" else vm.saveProfile(state.profile.copy(healthEnabled = false))
        }
        ConnectionNote(appString(R.string.settings_read_the_health_data_you))
        ConnectionNote(appString(R.string.settings_health_connect_keeps_read_permission))
        if (healthAvailable) QuietCapsule(appString(R.string.settings_review_access), { consent = "health" })
        else QuietCapsule(appString(R.string.settings_get_health_connect), { openWeb(context, "https://play.google.com/store/apps/details?id=com.google.android.apps.healthdata") })
        HorizontalDivider(color = Border, modifier = Modifier.padding(vertical = 10.dp))
        SettingsToggle(appString(R.string.common_contacts), when {
            !state.profile.contactsEnabled -> appString(R.string.settings_not_connected)
            contactsGranted -> appString(R.string.settings_connected_read_only)
            else -> appString(R.string.settings_permission_needed_in_android_settings)
        }, state.profile.contactsEnabled, "connections.contacts") { enabled ->
            if (enabled) consent = "contacts" else vm.saveProfile(state.profile.copy(contactsEnabled = false))
        }
        ConnectionNote(appString(R.string.settings_look_up_people_you_ask))
        if (state.profile.contactsEnabled && !contactsGranted) QuietCapsule(appString(R.string.settings_review_access), { contactsPermission.launch(Manifest.permission.READ_CONTACTS) })
        SecondaryCapsule(appString(R.string.settings_open_android_permissions), { runCatching { context.startActivity(appSettings(context)) }.onFailure { error = appString(R.string.settings_couldnt_open_android_settings) } },
            Modifier.padding(top = 10.dp))
        ErrorNotice(deviceError)
    }
    consent?.let { kind ->
        val title = when (kind) { "calendar" -> appString(R.string.settings_connect_calendar_question); "contacts" -> appString(R.string.settings_connect_contacts_question); else -> appString(R.string.settings_connect_health_question) }
        val detail = when (kind) {
            "calendar" -> appString(R.string.settings_when_your_agent_requests_calendar)
            "contacts" -> appString(R.string.settings_when_you_ask_about_someone)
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
            }) { Text(appString(R.string.settings_choose_read_permissions)) } }, dismissButton = { TextButton(onClick = { consent = null }) { Text(appString(R.string.common_not_now)) } })
    }
}

/** Today choices are saved when they change; the switch shows only the server's acknowledged value. */
@Composable fun TodaySettingsForm(vm: AppViewModel, state: AppState) {
    val scope = state.account?.contextScope
    ShowsResource(vm, scope, "todaySettings")
    val busy = "briefSettings" in state.busy
    val owner = state.mayEditAgent(scope)
    var restore by remember(scope, owner) { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth().testTag("briefSettings.form")) {
        BusyLine(busy)
        OwnerSettingsNote(state, Modifier.padding(bottom = 8.dp))
        FormSection(footer = TODAY_SUGGESTIONS_HELP) {
            FormToggle(appString(R.string.settings_suggestions_in_1_s, ai.impo.FeatureNames.moments), state.briefSettings?.enabled ?: true, "briefSettings.enabled", enabled = owner && !busy && state.briefSettings != null) {
                vm.saveBriefSettings(scope, BriefSettings(enabled = it))
            }
            ErrorNotice(state.errors["briefSettings"])
        }
        FormSection(footer = appString(R.string.settings_suggestions_you_dismissed_or_snoozed)) {
            FormButton(appString(R.string.settings_restore_hidden_suggestions), { restore = true }, enabled = owner && !busy)
        }
    }
    if (restore && owner) AlertDialog(onDismissRequest = { restore = false }, title = { Text(appString(R.string.settings_restore_hidden_suggestions_question)) },
        text = { Text(appString(R.string.settings_suggestions_you_dismissed_or_snoozed_can)) },
        confirmButton = { TextButton(onClick = { restore = false; vm.resetBriefTopics(scope) }, enabled = !busy) { Text(appString(R.string.settings_restore)) } },
        dismissButton = { TextButton(onClick = { restore = false }) { Text(appString(R.string.common_cancel)) } })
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
    Row(modifier.fillMaxWidth().heightIn(min = 36.dp).height(IntrinsicSize.Min).clip(CircleShape).background(colors.sage).padding(2.dp)) {
        options.forEach { (value, label) ->
            val on = value == selected
            Box(Modifier.weight(1f).fillMaxHeight().clip(CircleShape).background(if (on) colors.card else Color.Transparent)
                .selectable(on, role = Role.Tab) { choose(value) }.testTag(tag(value)), contentAlignment = Alignment.Center) {
                Text(label, style = MaterialTheme.typography.labelLarge.copy(fontSize = 13.sp, fontWeight = if (on) FontWeight.SemiBold else FontWeight.Medium),
                    color = Ink, textAlign = TextAlign.Center,
                    modifier = Modifier.padding(horizontal = 5.dp, vertical = 4.dp))
            }
        }
    }
}

internal val TODAY_SUGGESTIONS_HELP get() = appString(R.string.settings_impo_checks_your_calendar_mail)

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
    badge: String? = null, badgeDescription: String? = null, badgeLocked: Boolean = false, role: Role = Role.RadioButton, onClick: () -> Unit) {
    val colors = LocalImpoColors.current
    val content = if (selected) colors.onForest else colors.ink
    Row(modifier.heightIn(min = 48.dp).clip(CircleShape).background(if (selected) colors.forest else colors.sage)
        .selectable(selected, enabled = enabled, role = role, onClick = onClick)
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
@Composable internal fun SecondaryCapsule(label: String, onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true, icon: ImageVector? = null, fill: Boolean = true,
    color: Color = Ink) {
    // fill = false fits the label, as iOS's SecondaryButtonStyle().fixedSize().
    Button(onClick, modifier.then(if (fill) Modifier.fillMaxWidth() else Modifier).heightIn(min = 48.dp), enabled = enabled, shape = CircleShape,
        colors = ButtonDefaults.buttonColors(containerColor = Sage, contentColor = color)) {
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
internal val HealthConsentDetail get() = appString(R.string.settings_choose_which_health_connect_data)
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
    !profile.planPro -> appString(R.string.settings_free_pro_adds_power_mode_better)
    profile.planExpiresAt == null -> appString(R.string.settings_impo_pro)
    else -> planStatusDate(profile.planWillRenew, profile.planExpiresAt)
}
internal fun connectorStatus(connector: Connector, showEmail: Boolean = true) = when (connector.status) {
    "connected" -> connector.email?.takeIf { showEmail } ?: appString(R.string.settings_connected)
    "pending" -> appString(R.string.settings_waiting_for_authorization)
    "expired" -> appString(R.string.settings_connection_expired_connect_again)
    "disconnected" -> appString(R.string.settings_not_connected)
    else -> humanStatus(connector.status)
}
private fun appSettings(context: Context) = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${context.packageName}"))
private fun appLanguageSettings(context: Context) =
    if (AppLanguage.perApp(Build.VERSION.SDK_INT)) Intent(Settings.ACTION_APP_LOCALE_SETTINGS, Uri.fromParts("package", context.packageName, null))
    else Intent(Settings.ACTION_LOCALE_SETTINGS)
private fun mail(subject: String, body: String) = Intent(Intent.ACTION_SENDTO, Uri.parse("mailto:info@impo.ai"))
    .putExtra(Intent.EXTRA_SUBJECT, subject).putExtra(Intent.EXTRA_TEXT, body)

@Composable private fun AppearanceSettings(appearance: ai.impo.data.Appearance, select: (ai.impo.data.Appearance) -> Unit) {
    // iOS AppearancePicker: a segmented picker and one muted line.
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        SegmentedControl(ai.impo.data.Appearance.entries.map { it.value to it.title }, appearance.value, tag = { "settings.appearance.$it" }) { chosen ->
            ai.impo.data.Appearance.entries.firstOrNull { it.value == chosen }?.let(select)
        }
        Text(appString(R.string.settings_choose_a_look_for_this), color = Muted, style = MaterialTheme.typography.labelMedium)
    }
}

/** Debug mode's tools (contracts/internal/debug.md): the performance overlay, and the usage note. Models live on the Model page. */
@Composable private fun VoiceInputSettings(vm: AppViewModel, state: AppState) {
    val current = state.profile.speechInput
    var saving by remember(state.account?.contextScope) { mutableStateOf<String?>(null) }
    var failure by remember(state.account?.contextScope) { mutableStateOf<String?>(null) }
    FormSection(footer = stringResource(if (ai.impo.interfaceLocale().language == "zh") R.string.speech_input_note_chinese else R.string.speech_input_note)) {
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

@Composable private fun DebugSection(vm: AppViewModel, localServer: () -> Unit) {
    val enabled by vm.debug.enabled.collectAsStateWithLifecycle()
    val overlay by vm.debug.overlay.collectAsStateWithLifecycle()
    Column(verticalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.testTag("settings.debug")) {
        SettingsToggle(appString(R.string.settings_debug_mode), appString(R.string.settings_under_each_reply_shows_its), enabled, "settings.debugMode", change = vm.debug::setEnabled)
        if (enabled) {
            SettingsToggle(appString(R.string.settings_show_frame_rate_and_memory), appString(R.string.settings_frames_per_second_slow_frames), overlay, "settings.performanceOverlay", change = vm.debug::setOverlay)
            if (BuildConfig.DEBUG) SettingsLink(appString(R.string.settings_use_local_api_server), appString(R.string.settings_development_builds_only), ImpoIcons.Link, "settings.localServer", click = localServer)
            Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("settings.toymixRuntime"),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(appString(R.string.settings_toymix_runtime), Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge, color = Ink)
                Text(MiniGameRuntime.displayVersion(IMPO_GAME_HOST.value), style = MaterialTheme.typography.bodyLarge, color = Muted)
            }
            NetworkMeterSection()
        }
    }
}

private fun planStatusDate(renews: Boolean, date: String): String =
    appString(if (renews) R.string.plan_pro_renewal else R.string.plan_pro_expiration, planDate(date))

package ai.impo.ui

import ai.impo.R
import ai.impo.client.GadgetSetupException
import ai.impo.client.GadgetSetupIssue
import ai.impo.client.GadgetSetupState
import ai.impo.client.GadgetWifiRequest
import ai.impo.client.runGadgetSetup
import ai.impo.data.AppViewModel
import ai.impo.nativebridge.AndroidGadgetBluetooth
import ai.impo.nativebridge.GadgetBluetoothAccess
import ai.impo.nativebridge.NearbyGadget
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

@Composable
internal fun GadgetSetupScreen(accountScope: String, groupName: String?, vm: AppViewModel, back: () -> Unit) {
    val context = LocalContext.current
    val bluetooth = remember(context) { AndroidGadgetBluetooth(context.applicationContext) }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val visible = LocalTabVisible.current && !LocalPageCovered.current
    val scope = rememberCoroutineScope()
    var access by remember { mutableStateOf(bluetooth.access()) }
    var requestedPermission by remember { mutableStateOf(false) }
    var handoff by remember { mutableStateOf(false) }
    var devices by remember { mutableStateOf(emptyMap<String, NearbyGadget>()) }
    var scanning by remember { mutableStateOf(false) }
    var scanned by remember { mutableStateOf(false) }
    var scanJob by remember { mutableStateOf<Job?>(null) }
    var attempt by remember { mutableStateOf<Job?>(null) }
    var selected by remember { mutableStateOf<NearbyGadget?>(null) }
    var progress by remember { mutableStateOf<GadgetSetupState?>(null) }
    var issue by remember { mutableStateOf<GadgetSetupIssue?>(null) }
    var wifiRequests by remember { mutableStateOf<Channel<GadgetWifiRequest>?>(null) }
    var ssid by remember { mutableStateOf("") }
    var wifiAttempt by remember { mutableIntStateOf(0) }
    val unnamedGadget = stringResource(R.string.profile_gadget_gadget)

    fun stop() {
        scanJob?.cancel()
        attempt?.cancel()
        wifiRequests?.cancel()
        devices = emptyMap()
        scanning = false
        scanned = false
        selected = null
        progress = null
        issue = null
        ssid = ""
    }

    fun scan() {
        access = bluetooth.access()
        if (access != GadgetBluetoothAccess.READY || scanning || !visible || !lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) return
        val previous = scanJob
        selected = null
        progress = null
        issue = null
        devices = emptyMap()
        scanning = true
        scanned = true
        scanJob = scope.launch {
            try {
                previous?.cancelAndJoin()
                scanning = true
                withTimeoutOrNull(25_000) {
                    bluetooth.nearby().collect { found ->
                        val known = devices[found.address]
                        devices = devices + (found.address to found.copy(name = found.name ?: known?.name))
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                access = bluetooth.access()
                issue = GadgetSetupIssue.CONNECTION
            } finally {
                scanning = false
            }
        }
    }

    fun connect(gadget: NearbyGadget) {
        if (gadget.isSetUp || selected != null) return
        val account = vm.gadgetSetupAccount(accountScope) ?: return
        val discovery = scanJob
        discovery?.cancel()
        val requests = Channel<GadgetWifiRequest>(1)
        wifiRequests = requests
        selected = gadget
        progress = null
        issue = null
        attempt = scope.launch {
            try {
                discovery?.join()
                runGadgetSetup({ bluetooth.connect(gadget) }, account, gadget.name ?: unnamedGadget, requests) { step ->
                    progress = step
                    if (step == GadgetSetupState.Preparing) wifiAttempt++
                    if (step == GadgetSetupState.Done) vm.refreshGadgets(explicit = true)
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                access = bluetooth.access()
                issue = (failure as? GadgetSetupException)?.issue ?: GadgetSetupIssue.CONNECTION
                if (issue == GadgetSetupIssue.ONLINE_TIMEOUT) vm.refreshGadgets(explicit = true)
            } finally {
                requests.cancel()
            }
        }
    }

    val permissionRequest = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        requestedPermission = true
        access = bluetooth.access()
        if (access == GadgetBluetoothAccess.READY) scan()
    }
    val systemSettings = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        access = bluetooth.access()
    }
    val stopWhenHidden by rememberUpdatedState {
        if (progress != GadgetSetupState.Done && issue != GadgetSetupIssue.ONLINE_TIMEOUT) stop()
    }
    DisposableEffect(lifecycle) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP) stopWhenHidden()
            if (event == Lifecycle.Event.ON_RESUME) access = bluetooth.access()
        }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }
    LaunchedEffect(visible) { if (!visible) stopWhenHidden() }
    val lifecycleState by lifecycle.currentStateFlow.collectAsState()
    LaunchedEffect(access, visible, handoff, scanned, lifecycleState) {
        if (access == GadgetBluetoothAccess.READY && !handoff && !scanned && selected == null && issue == null && lifecycleState.isAtLeast(Lifecycle.State.STARTED)) scan()
    }

    val close = { stop(); back() }
    BackHandler(enabled = visible) { if (handoff) handoff = false else close() }
    if (handoff) {
        GadgetSetupHandoff(back = { handoff = false })
        return
    }

    val gadget = selected
    val name = gadget?.name ?: unnamedGadget
    Column(Modifier.fillMaxSize()) {
        PageHeader(stringResource(R.string.profile_gadget_set_up_a_gadget), back = close, space = groupName)
        Column(
            Modifier.fillMaxWidth().weight(1f).frostedScrollEdges().verticalScroll(rememberScrollState())
                .imePadding().padding(horizontal = 24.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            when {
                issue != null -> {
                    val failure = checkNotNull(issue)
                    PageHeading(stringResource(R.string.gadget_setup_didnt_finish), subtitle = stringResource(failure.message))
                    if (failure == GadgetSetupIssue.ONLINE_TIMEOUT) {
                        PrimaryCapsule(stringResource(R.string.profile_gadget_back_to_gadgets), close)
                    } else {
                        PrimaryCapsule(stringResource(R.string.common_try_again), { stop(); scan() })
                    }
                }
                gadget == null -> {
                    NearbyGadgets(access, devices.values.toList(), scanning, scanned, requestedPermission, onDevice = ::connect) {
                        when (access) {
                            GadgetBluetoothAccess.READY -> scan()
                            GadgetBluetoothAccess.PERMISSION -> {
                                if (requestedPermission) {
                                    systemSettings.launch(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null)))
                                } else {
                                    permissionRequest.launch(bluetooth.permissions())
                                }
                            }
                            GadgetBluetoothAccess.BLUETOOTH_OFF -> systemSettings.launch(Intent(Settings.ACTION_BLUETOOTH_SETTINGS))
                            GadgetBluetoothAccess.LOCATION_OFF -> systemSettings.launch(Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS))
                            GadgetBluetoothAccess.UNAVAILABLE -> Unit
                        }
                    }
                }
                else -> when (val step = progress) {
                    null -> {
                        PageHeading(stringResource(R.string.gadget_setup_connecting, name), subtitle = stringResource(R.string.gadget_setup_keep_close))
                        GadgetSetupProgress(stringResource(R.string.gadget_setup_opening_secure))
                    }
                    GadgetSetupState.Confirm -> {
                        PageHeading(stringResource(R.string.gadget_setup_press_button), subtitle = stringResource(R.string.gadget_setup_button_help, name))
                        GadgetSetupProgress(stringResource(R.string.gadget_setup_waiting_button))
                    }
                    is GadgetSetupState.Wifi -> key(wifiAttempt) {
                        GadgetWifiForm(name, step, ssid, { ssid = it }) { request ->
                            wifiRequests?.trySend(request)?.isSuccess == true
                        }
                    }
                    GadgetSetupState.Done -> {
                        val detail = if (groupName == null) stringResource(R.string.gadget_setup_ready_personal)
                            else stringResource(R.string.gadget_setup_ready_group, groupName)
                        PageHeading(stringResource(R.string.gadget_setup_ready, name), subtitle = detail)
                        PrimaryCapsule(stringResource(R.string.common_done), close, icon = ImpoIcons.Check)
                    }
                    GadgetSetupState.Preparing -> GadgetJoining(name, stringResource(R.string.gadget_setup_preparing))
                    GadgetSetupState.JoiningWifi -> GadgetJoining(name, stringResource(R.string.gadget_setup_joining))
                    GadgetSetupState.ConnectingToImpo -> GadgetJoining(name, stringResource(R.string.gadget_setup_connecting_impo))
                    GadgetSetupState.WaitingOnline -> GadgetJoining(name, stringResource(R.string.gadget_setup_waiting_online, name))
                }
            }
            if (progress != GadgetSetupState.Done && issue != GadgetSetupIssue.ONLINE_TIMEOUT) {
                if (gadget != null || scanning) {
                    TextButton(onClick = close, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                        Text(stringResource(R.string.common_cancel))
                    }
                }
                if (gadget == null || issue != null) {
                    SecondaryCapsule(stringResource(R.string.profile_gadget_start_with_your_iphone), { stop(); handoff = true })
                }
                if (gadget == null && issue == null) Box(Modifier.padding(top = 20.dp)) { GadgetDiscoveryLinks() }
            }
        }
    }
}

@Composable
private fun NearbyGadgets(
    access: GadgetBluetoothAccess,
    gadgets: List<NearbyGadget>,
    scanning: Boolean,
    scanned: Boolean,
    permissionsRequested: Boolean,
    onDevice: (NearbyGadget) -> Unit,
    action: () -> Unit,
) {
    PageHeading(stringResource(R.string.gadget_setup_nearby), subtitle = stringResource(R.string.gadget_setup_discovery_help))
    if (access != GadgetBluetoothAccess.READY) {
        val message = when (access) {
            GadgetBluetoothAccess.UNAVAILABLE -> R.string.gadget_setup_no_bluetooth
            GadgetBluetoothAccess.PERMISSION -> if (android.os.Build.VERSION.SDK_INT >= 31)
                R.string.gadget_setup_nearby_permission else R.string.gadget_setup_location_permission
            GadgetBluetoothAccess.BLUETOOTH_OFF -> R.string.gadget_setup_turn_on_bluetooth
            GadgetBluetoothAccess.LOCATION_OFF -> R.string.gadget_setup_turn_on_location
            GadgetBluetoothAccess.READY -> error("Bluetooth already available")
        }
        Text(stringResource(message), color = Muted, style = MaterialTheme.typography.bodyMedium)
        if (access != GadgetBluetoothAccess.UNAVAILABLE) {
            val label = if (access == GadgetBluetoothAccess.PERMISSION && !permissionsRequested)
                R.string.gadget_setup_allow_access else R.string.gadget_setup_open_settings
            PrimaryCapsule(stringResource(label), action)
        }
        return
    }

    if (scanning) {
        GadgetSetupProgress(stringResource(R.string.gadget_setup_scanning))
    } else {
        if (scanned && gadgets.isEmpty()) Text(stringResource(R.string.gadget_setup_no_devices), color = Muted)
        PrimaryCapsule(
            stringResource(if (scanned) R.string.gadget_setup_scan_again else R.string.gadget_setup_find),
            action,
            Modifier.testTag("gadget.setup.scan"),
            icon = ImpoIcons.Bluetooth,
        )
    }
    if (gadgets.isNotEmpty()) PaperCard {
        for (gadget in gadgets.sortedWith(compareBy<NearbyGadget> { it.isSetUp }.thenByDescending { it.signal })) {
            key(gadget.address) {
                StudyRow(
                    title = gadget.name ?: stringResource(R.string.profile_gadget_gadget),
                    detail = if (gadget.isSetUp) stringResource(R.string.gadget_setup_already_set_up_row) else null,
                    icon = ImpoIcons.Bluetooth,
                    onClick = if (gadget.isSetUp) null else ({ onDevice(gadget) }),
                )
            }
        }
    }
}

@Composable
private fun GadgetWifiForm(
    name: String,
    wifi: GadgetSetupState.Wifi,
    ssid: String,
    setSsid: (String) -> Unit,
    send: (GadgetWifiRequest) -> Boolean,
) {
    var password by remember { mutableStateOf("") }
    var submitted by remember { mutableStateOf(false) }
    val keyboard = LocalSoftwareKeyboardController.current
    val openNetwork = wifi.networks.any { it.ssid == ssid && !it.secure }
    PageHeading(stringResource(R.string.gadget_setup_choose_wifi, name), subtitle = stringResource(R.string.gadget_setup_wifi_help))
    OutlinedTextField(
        ssid, setSsid, Modifier.fillMaxWidth().testTag("gadget.wifi.ssid"),
        label = { Text(stringResource(R.string.gadget_setup_network_name)) },
        singleLine = true, keyboardOptions = KeyboardOptions(autoCorrectEnabled = false),
    )
    OutlinedTextField(
        password, { password = it }, Modifier.fillMaxWidth().testTag("gadget.wifi.password"),
        label = { Text(stringResource(R.string.common_password)) }, singleLine = true,
        visualTransformation = PasswordVisualTransformation(),
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, autoCorrectEnabled = false),
    )
    val reason = if (openNetwork) R.string.gadget_setup_error_credentials else wifi.issue?.message
    ErrorNotice(reason?.let { stringResource(it) })
    PrimaryCapsule(
        stringResource(R.string.gadget_setup_join),
        {
            if (send(GadgetWifiRequest.Join(ssid, password))) {
                submitted = true
                password = ""
                keyboard?.hide()
            }
        },
        Modifier.testTag("gadget.wifi.connect"),
        enabled = !submitted && !openNetwork && ssid.isNotBlank() && password.isNotEmpty(),
        icon = ImpoIcons.Wifi,
    )
    if (wifi.scanning) {
        GadgetSetupProgress(stringResource(R.string.gadget_setup_scanning_wifi))
    } else {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            SectionLabel(stringResource(R.string.gadget_setup_networks))
            Spacer(Modifier.weight(1f))
            TextButton(onClick = { send(GadgetWifiRequest.Scan) }, enabled = !submitted) {
                Text(stringResource(R.string.gadget_setup_scan_again))
            }
        }
        if (wifi.scanningFailed) Text(stringResource(R.string.gadget_setup_wifi_scan_failed), color = Muted)
    }
    if (wifi.networks.isNotEmpty()) PaperCard {
        for (network in wifi.networks) {
            StudyRow(
                title = network.ssid,
                icon = if (network.secure) ImpoIcons.Lock else ImpoIcons.Wifi,
                end = if (ssid == network.ssid) ({ Icon(ImpoIcons.Check, null, tint = Forest) }) else null,
                onClick = { setSsid(network.ssid) },
            )
        }
    }
}

@Composable
private fun GadgetJoining(name: String, status: String) {
    PageHeading(stringResource(R.string.gadget_setup_setting_up, name), subtitle = stringResource(R.string.gadget_setup_takes_a_minute))
    GadgetSetupProgress(status)
}

@Composable
private fun GadgetSetupProgress(label: String) {
    Row(
        Modifier.fillMaxWidth().semantics { liveRegion = LiveRegionMode.Polite },
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        ImpoLoadingIndicator(Modifier.size(24.dp), label = "")
        Text(label, color = Muted, style = MaterialTheme.typography.bodyMedium)
    }
}

private val GadgetSetupIssue.message: Int
    get() = when (this) {
        GadgetSetupIssue.CONNECTION -> R.string.gadget_setup_error_connection
        GadgetSetupIssue.NO_RESPONSE -> R.string.gadget_setup_error_no_response
        GadgetSetupIssue.UNSUPPORTED -> R.string.gadget_setup_error_unsupported
        GadgetSetupIssue.VERIFICATION -> R.string.gadget_setup_error_verification
        GadgetSetupIssue.CONFIRM_TIMEOUT -> R.string.gadget_setup_error_confirm
        GadgetSetupIssue.ALREADY_SETUP -> R.string.gadget_setup_reset
        GadgetSetupIssue.WIFI_FAILED -> R.string.gadget_setup_error_wifi
        GadgetSetupIssue.MISSING_CREDENTIALS -> R.string.gadget_setup_error_credentials
        GadgetSetupIssue.PREPARATION -> R.string.gadget_setup_error_preparation
        GadgetSetupIssue.JOIN_TIMEOUT -> R.string.gadget_setup_error_join
        GadgetSetupIssue.GATEWAY -> R.string.gadget_setup_error_gateway
        GadgetSetupIssue.DEVICE -> R.string.gadget_setup_error_device
        GadgetSetupIssue.ONLINE_TIMEOUT -> R.string.gadget_setup_error_online
        GadgetSetupIssue.IDLE_TIMEOUT -> R.string.gadget_setup_error_idle
    }

package ai.impo.ui

import ai.impo.displayName
import ai.impo.title
import ai.impo.detail
import ai.impo.text
import ai.impo.ago
import ai.impo.label
import ai.impo.appString
import ai.impo.R
import ai.impo.client.FAMILY_DAY_BUSY_HOURS
import ai.impo.client.FAMILY_DAY_HOURS
import ai.impo.client.FAMILY_LOCATIONS_RESOURCE
import ai.impo.client.Family
import ai.impo.client.FamilyDayPlaces
import ai.impo.client.FamilyGeo
import ai.impo.FamilyMapText
import ai.impo.client.FamilyMemberLocation
import ai.impo.client.UnreadMark
import ai.impo.FamilyText
import ai.impo.client.FamilyTrail
import ai.impo.client.GroupCoordinate
import ai.impo.client.LookPerson
import ai.impo.client.ShareSpaces
import ai.impo.familyError
import ai.impo.client.familyLocationTarget
import ai.impo.client.familyTrailRange
import ai.impo.data.ApiTransport
import ai.impo.data.AppState
import ai.impo.data.AppViewModel
import ai.impo.data.FamilyCheckInRunner
import ai.impo.data.FamilyCheckIns
import ai.impo.data.FamilyLocationAccess
import ai.impo.data.FamilyLocationReporter
import ai.impo.data.familyLocationGranted
import ai.impo.data.FamilyPlaceNamer
import ai.impo.data.FamilyPlaceNames
import ai.impo.data.FamilyPlaces
import ai.impo.data.FamilyPlacesSource
import ai.impo.data.SharedInput
import ai.impo.data.familyLocationAccess
import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.location.Location
import android.location.LocationManager
import android.net.Uri
import android.os.Build
import android.os.CancellationSignal
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import org.maplibre.android.maps.MapLibreMap
import androidx.core.content.edit
import androidx.core.location.LocationManagerCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.time.Instant
import java.time.ZoneId
import kotlin.math.roundToInt

/** The open Family's places for this account, made again when the account, its context or the Family changes. */
@Composable internal fun rememberFamilyPlaces(vm: AppViewModel, state: AppState): FamilyPlacesSource? {
    val account = state.account; val family = state.family
    return remember(account?.contextScope, account?.baseUrl, family?.id, FamilyPlaces.fixture) { FamilyPlaces.source(vm.auth, account, family, vm.downloads) }
}

/** The Family's latest points (`GET /family/locations`). A read that fails keeps what it had. */
@Stable private class FamilyLocationsModel(val source: FamilyPlacesSource?, val hasPersonal: () -> Boolean) {
    var members by mutableStateOf<List<FamilyMemberLocation>>(emptyList())
    var loaded by mutableStateOf(false)
    var error by mutableStateOf<String?>(null)

    suspend fun refresh() {
        val source = source ?: run { error = appString(R.string.group_location_couldnt_load_where_everyone_is); loaded = true; return }
        try { members = source.locations(); error = null }
        catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
        catch (failure: Exception) { error = familyError(failure, hasPersonal()) }
        loaded = true
    }
}

/**
 * Each sharing member's last 24 hours of points (`GET /family/locations/trail`; iOS FamilyStaysModel): how long they
 * have been where they are, today's places and the chosen member's route. A member's trail is read again only when
 * their latest point changed; a read that fails keeps what it had.
 */
@Stable private class FamilyStaysModel(val source: FamilyPlacesSource?) {
    var trails by mutableStateOf<Map<String, FamilyTrail>>(emptyMap())
        private set
    private val readFor = mutableMapOf<String, String>()

    suspend fun refresh(members: List<FamilyMemberLocation>) {
        val source = source ?: return
        for (member in members) {
            val latest = member.location
            if (!member.sharing || latest == null) { trails = trails - member.id; readFor -= member.id; continue }
            if (readFor[member.id] == latest.at) continue
            // A phone may stamp its points up to 5 minutes ahead of this one's clock.
            val now = Instant.now(); val to = now.plusSeconds(300)
            try {
                var trail = source.trail(familyTrailRange(member.id, now.minusSeconds(FAMILY_DAY_HOURS * 3600), to))
                if (trail.truncated) trail = source.trail(familyTrailRange(member.id, now.minusSeconds(FAMILY_DAY_BUSY_HOURS * 3600), to))
                trails = trails + (member.id to trail); readFor[member.id] = latest.at
            } catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
            catch (_: Exception) { continue }
        }
    }
}

private const val LocationAskedPreference = "familyLocationAsked"
private fun placesPreferences(context: Context) = context.getSharedPreferences("family_places", Context.MODE_PRIVATE)
internal fun Context.findActivity(): Activity? { var context: Context? = this; while (context is ContextWrapper) { if (context is Activity) return context; context = context.baseContext }; return null }

/** This phone's location access, read again each time the screen resumes (the person changes it in Settings). */
@Composable private fun rememberLocationAccess(sharing: Boolean): FamilyLocationAccess {
    val context = LocalContext.current
    var access by remember(sharing) { mutableStateOf(familyLocationAccess(context, placesPreferences(context).getBoolean(LocationAskedPreference, false))) }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    DisposableEffect(lifecycle, sharing) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) access = familyLocationAccess(context, placesPreferences(context).getBoolean(LocationAskedPreference, false))
        }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }
    return access
}

private fun openAppSettings(context: Context, locationServices: Boolean) {
    val intent = if (locationServices) Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS)
        else Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null))
    runCatching { context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
}

internal data class FamilyLocationControl(val saving: Boolean, val denied: Boolean, val error: String?, val waiting: Boolean, val change: (Boolean) -> Unit)

@Composable internal fun rememberFamilyLocationSharing(vm: AppViewModel, state: AppState, family: Family?): FamilyLocationControl {
    val context = LocalContext.current
    val familyId = family?.id
    val accountScope = state.account?.contextScope
    var asking by rememberSaveable(accountScope, familyId) { mutableStateOf(false) }
    var denied by rememberSaveable(accountScope, familyId) { mutableStateOf(false) }
    val saving = "familyLocationSharing" in state.busy
    val waiting = state.groupWaits(familyId)
    LaunchedEffect(waiting) { if (waiting) { asking = false; denied = false } }
    fun permitted(sharing: Boolean) = vm.state.value.let {
        it.account?.contextScope == accountScope && it.family?.id == familyId && it.groupWorkAccess(familyId).allowsSharing(sharing)
    }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        if (asking && familyId != null && permitted(true)) {
            denied = !familyLocationGranted(context)
            if (!denied) vm.setFamilyLocationSharing(familyId, true)
        }
        asking = false
    }
    return FamilyLocationControl(asking || saving || familyId == null || (waiting && family?.sharesLocation != true),
        !waiting && denied && !familyLocationGranted(context), state.errors["familyLocationSharing"], waiting) change@{ sharing ->
        if (familyId == null || asking || saving || !permitted(sharing)) return@change
        vm.dismissError("familyLocationSharing")
        denied = false
        if (!sharing || familyLocationGranted(context)) {
            vm.setFamilyLocationSharing(familyId, sharing)
        } else {
            asking = true
            placesPreferences(context).edit { putBoolean(LocationAskedPreference, true) }
            permission.launch(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION))
        }
    }
}

@Composable internal fun FamilyLocationSharingNotice(control: FamilyLocationControl) {
    val context = LocalContext.current
    if (control.waiting) GroupWorkNotice()
    control.error?.let { StatusLine(it, attention = true) }
    if (control.denied) {
        StatusLine(appString(R.string.group_location_allow_location_for_impo_in), attention = true)
        QuietCapsule(appString(R.string.group_location_open_settings), { openAppSettings(context, locationServices = false) })
    }
}

/** Where this phone last was, when the person lets Impo know: "Your location" goes there. */
@SuppressLint("MissingPermission")
private fun lastKnownLocation(context: Context): Location? {
    val access = familyLocationAccess(context, true)
    if (access != FamilyLocationAccess.Precise && access != FamilyLocationAccess.Approximate) return null
    val manager = context.getSystemService(LocationManager::class.java) ?: return null
    return runCatching { manager.getProviders(true).mapNotNull { manager.getLastKnownLocation(it) }.maxByOrNull { it.time } }.getOrNull()
}

/** The room a pin (face, point and callout) takes above the point it marks. */
private val PinHeight = 64.dp

@Composable internal fun FamilyLocationScreen(vm: AppViewModel, state: AppState, go: (String) -> Unit) {
    val context = LocalContext.current
    val density = LocalDensity.current
    val colors = LocalImpoColors.current
    val source = rememberFamilyPlaces(vm, state)
    val model = remember(source?.scope) { FamilyLocationsModel(source) { vm.state.value.personalSetUp } }
    val stays = remember(source?.scope) { FamilyStaysModel(source) }
    val scope = rememberCoroutineScope()
    val haptics = rememberHaptics()
    val visible = LocalTabVisible.current
    val names = remember { FamilyPlaceNames(FamilyPlaceNamer(context)) }
    val placeNames by names.names.collectAsState()
    val mapState = remember(source?.scope) { FamilyMapState() }
    val motion = remember(density) { FamilySheetMotion(scope, density.density) }
    val family = state.family?.takeIf { it.id.equals(state.activeFamily?.ownerId, ignoreCase = true) }
    val sharing = family?.sharesLocation == true
    val location = rememberFamilyLocationSharing(vm, state, family)
    val access = rememberLocationAccess(sharing)
    LaunchedEffect(family?.id) {
        if (family != null && !sharing && motion.detent == FamilySheetDetent.Peek) motion.moveTo(FamilySheetDetent.Half)
    }
    // "N min ago" and "Here for" move on while the tab is on screen; a hidden tab does not redraw.
    var now by remember { mutableStateOf(Instant.now()) }
    LaunchedEffect(visible) { if (visible) while (true) { now = Instant.now(); delay(30_000) } }
    var selected by remember(source?.scope) { mutableStateOf<String?>(null) }
    DisposableEffect(vm) {
        val release = vm.show(FAMILY_LOCATIONS_RESOURCE, load = false)
        onDispose { release() }
    }
    // The person's own switch (state.family.sharesLocation, saved by the view model) changes their row and pin too.
    LaunchedEffect(model, visible, state.family?.sharesLocation) { if (visible) model.refresh() }
    VisibleLaunchedEffect(model) {
        vm.familyPlacesChanges.collect { if (it == FAMILY_LOCATIONS_RESOURCE) model.refresh() }
    }
    // A member's trail is read again when their latest point changes.
    LaunchedEffect(stays, model.members) { stays.refresh(model.members) }
    // The phone that reported names most points; this phone names the rest (older points, or a failed lookup).
    LaunchedEffect(model.members) { names.want(model.members.mapNotNull { it.location?.takeIf { point -> point.place == null } }.map { it.latitude to it.longitude }) }

    val members = remember(model.members, sharing) {
        model.members.map { if (it.person.self && !sharing) it.copy(sharing = false, location = null) else it }
    }
    val located = members.filter { it.location != null }
    val dark = colors.paper.luminance() < .5f
    // Each member keeps one colour on the map and in the list: their place in the Family.
    val tones = remember(members, dark) { members.withIndex().associate { (index, member) -> member.id to impoTone(index, dark) } }
    fun tone(member: FamilyMemberLocation) = tones[member.id] ?: colors.forest
    val zone = ZoneId.systemDefault()
    val day = now.atZone(zone).toLocalDate()
    // Worked out once per change of the points (a trail has up to 1,000), not on each frame.
    val since = remember(members, stays.trails) {
        members.associate { member -> member.id to member.location?.takeIf { member.sharing }?.let { FamilyDayPlaces.since(stays.trails[member.id], it) } }
    }
    val selectedMember = selected?.let { id -> members.firstOrNull { it.id == id } }
    val route = remember(selectedMember?.id, selectedMember?.sharing, stays.trails, day) {
        selectedMember?.takeIf { it.sharing }?.let { FamilyDayPlaces.route(stays.trails[it.id], now) }.orEmpty()
    }
    val familyName = family?.name ?: state.spaceName ?: FamilyText.family
    val self = members.firstOrNull { it.person.self }
    var editingLocation by remember(source?.scope) { mutableStateOf(false) }

    fun ask(question: String) {
        if (vm.state.value.account?.contextScope != state.account?.contextScope || !vm.state.value.groupWorkAccess.allowsWork) return
        // Main Chat with the question in its composer, not sent, as a shared text arrives (the shell opens Main Chat).
        vm.share.value = SharedInput(question, emptyList(), null, ShareSpaces.key(state.activeFamily?.ownerId), toAgent = true)
    }
    fun fitEveryone(animate: Boolean = true) {
        FamilyGeo.fit(located.mapNotNull { it.location }.map { it.latitude to it.longitude }, leastMetres = 1500.0)?.let { mapState.show(it, animate) }
    }
    fun select(member: FamilyMemberLocation) {
        haptics.tap()
        selected = member.id
        // What the person taps to see on the map lowers the sheet to the peek.
        if (motion.detent != FamilySheetDetent.Peek) motion.moveTo(FamilySheetDetent.Peek)
        val location = member.location ?: return
        val points = FamilyDayPlaces.route(stays.trails[member.id], now).map { it.latitude to it.longitude } + (location.latitude to location.longitude)
        FamilyGeo.fit(points, leastMetres = maxOf(800.0, location.accuracy * 4))?.let { mapState.show(it) }
    }
    fun deselect() { selected = null; fitEveryone() }
    fun locate() {
        val here = lastKnownLocation(context)
        val point = here?.let { Triple(it.latitude, it.longitude, it.accuracy.toDouble()) } ?: self?.location?.let { Triple(it.latitude, it.longitude, it.accuracy) } ?: return
        mapState.show(FamilyGeo.around(point.first, point.second, maxOf(800.0, point.third * 4)))
    }

    // Who is on the map changed: show them all, unless one is chosen.
    LaunchedEffect(located.map { it.id }, mapState) {
        if (selected != null && located.none { it.id == selected }) selected = null
        if (selected == null) fitEveryone(animate = false)
    }
    BackHandler(enabled = visible && selectedMember != null) { deselect() }

    val controlsHeight = remember { mutableIntStateOf(0) }
    // What covers the map: the sheet's peek with the controls above it. The map fits what it shows
    // into the space between, and keeps still while the sheet moves (the peek changes only with the page or header).
    val pinHeight = with(density) { PinHeight.roundToPx() }
    LaunchedEffect(mapState, pinHeight) {
        snapshotFlow { pinHeight to (motion.layout.peek + controlsHeight.intValue).roundToInt() }
            .collect { (top, bottom) -> mapState.cover(top, bottom) }
    }

    Box(Modifier.fillMaxSize().frostedBackground()
        .onSizeChanged { motion.measuredPage(it.height.toFloat()) }
        .testTag("familyMap")) {
        FamilyLiveMap(mapState, Modifier.fillMaxSize().testTag("familyMap.map"),
            route = route.map { it.latitude to it.longitude }, routeColor = selectedMember?.let(::tone), attribution = false) {
            AccuracyRings(mapState, located.mapNotNull { it.location }.map { Triple(it.latitude, it.longitude, it.accuracy) }, located.map(::tone))
            located.forEach { member ->
                val point = member.location ?: return@forEach
                key(member.id) {
                    val chosen = selected == member.id || (selected == null && located.size == 1)
                    val callout = point.instant?.takeIf { chosen }?.let { FamilyMapText.callout(it, since[member.id], now) }
                    FamilyMemberPin(member.person, tone(member), selected == member.id, callout, onClick = { select(member) },
                        modifier = Modifier.onMap(mapState, point.latitude, point.longitude).zIndex(if (selected == member.id) 1f else 0f))
                }
            }
        }
        if (model.loaded && located.isEmpty() && model.error == null) {
            Box(Modifier.fillMaxSize().padding(bottom = with(density) { mapState.clearBottom.toDp() }), contentAlignment = Alignment.Center) {
                Text(appString(R.string.circle_location_hint), style = MaterialTheme.typography.bodySmall, color = Muted, textAlign = TextAlign.Center,
                    modifier = Modifier.padding(20.dp).clip(RoundedCornerShape(14.dp)).background(Paper.copy(alpha = .92f)).padding(16.dp).testTag("familyMap.empty"))
            }
        }
        // The controls ride just above the sheet; they and the map's credit are placed, never composed, as it moves. Below
        // the page's bottom edge the sheet is cut off.
        Box(Modifier.matchParentSize().clipToBounds()) {
            Column(Modifier.fillMaxWidth().layout { measurable, constraints ->
                val placeable = measurable.measure(constraints.copy(minHeight = 0))
                layout(constraints.maxWidth, constraints.maxHeight) { placeable.place(0, (constraints.maxHeight - motion.visible - placeable.height).roundToInt()) }
            }.onSizeChanged { controlsHeight.intValue = it.height }) {
                HomeControls(motion, ask = if (state.groupWaiting) null else ({ ask(FamilyMapText.askEveryone) }), locate = ::locate)
            }
            Box(Modifier.fillMaxWidth().layout { measurable, constraints ->
                val height = motion.layout.full.roundToInt().coerceIn(0, constraints.maxHeight)
                val placeable = measurable.measure(Constraints.fixed(constraints.maxWidth, height))
                layout(constraints.maxWidth, constraints.maxHeight) { placeable.place(0, (constraints.maxHeight - motion.visible).roundToInt()) }
            }) {
                HomeSheet(motion, header = {
                    if (selectedMember != null) MemberHeader(selectedMember, tone(selectedMember), placeNames, since[selectedMember.id], now, close = ::deselect)
                    else FamilyHeader(access.takeIf { sharing }, model.error, retry = { scope.launch { model.refresh() } }, count = members.size)
                }) {
                    if (selectedMember != null) MemberDay(selectedMember, tone(selectedMember), stays.trails[selectedMember.id]?.takeIf { selectedMember.sharing }, now, familyName, sharing, location,
                        ask = { ask(FamilyMapText.askAbout(selectedMember.person.displayName)) })
                    else Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 18.dp)
                        .padding(bottom = 24.dp).testTag("familyMap.section.people"), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        if (family != null) FamilyHomeCard {
                            FamilyShareLocationSwitch(sharing, location.saving, location.change)
                            FamilyLocationSharingNotice(location)
                        }
                        self?.locationControl?.let { control ->
                            SecondaryCapsule(appString(if (control.point == null) R.string.group_fixed_set else R.string.group_fixed_change),
                                { editingLocation = true }, icon = ImpoIcons.MapPin)
                        }
                        if (members.isNotEmpty() || !model.loaded && model.error == null)
                            PeopleCard(model.loaded, members, ::tone, placeNames, since, now, ::select)
                    }
                }
            }
        }
    }
    if (editingLocation && visible && source != null && self?.locationControl != null) {
        FixedLocationDialog(self, model, source, close = { editingLocation = false }) { point ->
            editingLocation = false
            if (point != null && sharing) {
                mapState.show(FamilyGeo.around(point.latitude, point.longitude, 1200.0))
                motion.moveTo(FamilySheetDetent.Peek)
            }
        }
    }

}

/**
 * Over the map, just above the sheet: ask Impo, this phone's place and the map's credit. They go once the sheet is well
 * above half (on iOS the sheet then covers the credit too).
 */
@Composable private fun HomeControls(motion: FamilySheetMotion, ask: (() -> Unit)?, locate: () -> Unit) {
    // Flips once as the sheet passes the line, not on each frame of a drag.
    val shown by remember(motion) { derivedStateOf { motion.layout.controlsShown(motion.visible) } }
    Column(Modifier.fillMaxWidth().graphicsLayer { alpha = if (shown) 1f else 0f }) {
        Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, bottom = 8.dp), verticalAlignment = Alignment.Bottom) {
            if (shown) {
                if (ask != null) {
                    GlassCapsule(ask, Modifier.testTag("familyMap.ask")) {
                        Icon(ImpoIcons.Sparkles, null, Modifier.size(18.dp), tint = Forest)
                        Text(appString(R.string.group_location_ask_impo), style = MaterialTheme.typography.labelLarge, color = Ink)
                    }
                    Spacer(Modifier.weight(1f))
                } else Box(Modifier.weight(1f).padding(end = 12.dp)) {
                    GroupWorkNotice(Modifier.clip(RoundedCornerShape(16.dp)).background(Paper.copy(alpha = .94f)).padding(10.dp))
                }
                GlassCircleButton(ImpoIcons.LocateFixed, appString(R.string.group_location_your_location), locate, Modifier.testTag("familyMap.locate"))
            } else Spacer(Modifier.height(44.dp))
        }
        MapAttribution(Modifier.padding(start = 12.dp, bottom = 2.dp))
    }
}

/**
 * The sheet: paper with rounded top corners and a shadow of its own shape, so moving it never shades its rows again.
 * Its [header] (under the handle) always moves it; [body] is its list.
 */
@Composable private fun HomeSheet(motion: FamilySheetMotion, header: @Composable () -> Unit, body: @Composable () -> Unit) {
    val shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp)
    val colors = LocalImpoColors.current
    val full = motion.detent == FamilySheetDetent.Full
    Column(Modifier.fillMaxSize().shadow(18.dp, shape, clip = false, ambientColor = colors.floatShadow, spotColor = colors.floatShadow).background(colors.paper, shape)
        .semantics {
            customActions = listOf(CustomAccessibilityAction(if (full) appString(R.string.group_location_show_the_map) else appString(R.string.group_location_show_more)) {
                motion.moveTo(if (full) FamilySheetDetent.Peek else FamilySheetDetent.Full); true
            })
        }.testTag("familyMap.sheet")) {
        Column(Modifier.fillMaxWidth().onSizeChanged { motion.measuredHeader(it.height.toFloat()) }.movesSheet(motion)) {
            Box(Modifier.fillMaxWidth().padding(top = 8.dp, bottom = 12.dp), contentAlignment = Alignment.Center) {
                Box(Modifier.size(36.dp, 5.dp).clip(CircleShape).background(colors.borderStrong))
            }
            header()
        }
        // Below full a drag on the list moves the sheet; at full the list scrolls, and pulling it down past its top lowers it.
        Box(Modifier.weight(1f).fillMaxWidth().nestedScroll(motion.nestedScroll)) {
            body()
        }
    }
}

@Composable private fun FamilyHeader(access: FamilyLocationAccess?, error: String?, retry: () -> Unit, count: Int) {
    val context = LocalContext.current
    Column(Modifier.fillMaxWidth().padding(start = 18.dp, end = 18.dp, bottom = 12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(appString(R.string.circle_location), Modifier.weight(1f), color = Ink, style = MaterialTheme.typography.titleMedium)
            if (count > 0) Text(FamilyText.people(count), color = Muted, style = MaterialTheme.typography.bodyMedium)
        }
        if (access != null) AccessNotice(access) { openAppSettings(context, access == FamilyLocationAccess.LocationOff) }
        error?.let {
            Row(Modifier.fillMaxWidth().testTag("familyMap.error"), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.weight(1f)) { StatusLine(it, attention = true) }
                PlacesSecondaryButton(appString(R.string.common_try_again), retry)
            }
        }
    }
}

/** The person's own location access, when the Family sees them only roughly or not at all. */
@Composable private fun AccessNotice(access: FamilyLocationAccess, openSettings: () -> Unit) {
    val text = when (access) {
        FamilyLocationAccess.Approximate -> appString(R.string.group_location_your_group_sees_only_your)
        FamilyLocationAccess.Off -> appString(R.string.group_location_your_group_cant_see_where)
        FamilyLocationAccess.LocationOff -> appString(R.string.group_location_your_group_cant_see_where_you)
        FamilyLocationAccess.Precise, FamilyLocationAccess.NotAsked -> null
    } ?: return
    val colors = LocalImpoColors.current
    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(22.dp)).background(colors.card).border(1.dp, colors.border, RoundedCornerShape(22.dp)).padding(12.dp)
        .testTag("familyMap.access"), horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(44.dp).clip(CircleShape).background(colors.sage), contentAlignment = Alignment.Center) {
            Icon(ImpoIcons.LocateFixed, null, Modifier.size(22.dp), tint = colors.apricot)
        }
        Text(text, style = MaterialTheme.typography.bodySmall, color = colors.ink, modifier = Modifier.weight(1f))
        PlacesSecondaryButton(appString(R.string.common_settings), openSettings)
    }
}

@Composable private fun PeopleCard(loaded: Boolean, members: List<FamilyMemberLocation>, tone: (FamilyMemberLocation) -> Color, placeNames: Map<String, String>,
    since: Map<String, Instant?>, now: Instant, select: (FamilyMemberLocation) -> Unit) {
    FamilyHomeCard {
        if (!loaded) Box(Modifier.fillMaxWidth().padding(16.dp), contentAlignment = Alignment.Center) { ImpoLoadingIndicator(Modifier.size(28.dp)) }
        members.forEachIndexed { index, member ->
            key(member.id) {
                if (index > 0) HorizontalDivider(color = Border, thickness = 0.5.dp)
                MemberRow(member, tone(member), placeNames, since[member.id], now, select = { select(member) })
            }
        }
    }
}

private fun placeOf(member: FamilyMemberLocation, placeNames: Map<String, String>): String? =
    member.location?.let { placeNames[FamilyPlaceNames.key(it.latitude, it.longitude)] }

private fun sinceLine(member: FamilyMemberLocation, since: Instant?, now: Instant): String? =
    since?.takeIf { member.sharing }?.let { FamilyMapText.since(it, now) }

@Composable private fun MemberRow(member: FamilyMemberLocation, tone: Color, placeNames: Map<String, String>, since: Instant?, now: Instant,
    select: () -> Unit) {
    val self = member.person.self
    val name = if (self) appString(R.string.group_location_1_s_you, member.person.displayName) else member.person.displayName
    val place = FamilyMapText.placeLine(member, placeOf(member, placeNames))
    FamilyHomeRow(name, listOfNotNull(place, sinceLine(member, since, now)), lead = { FamilyMemberFace(member.person, tone) },
        modifier = Modifier.clip(RoundedCornerShape(12.dp)).clickable(role = Role.Button, onClick = select).padding(vertical = 4.dp)
            .semantics(mergeDescendants = true) { }.testTag("familyMap.member")) {
        val at = member.location?.instant
        if (!self && at != null) Text(FamilyGeo.ago(at, now), style = MaterialTheme.typography.labelMedium, color = Muted)
    }
}

/** The sheet's header for one member: their face, place and times, and the way back to everyone. */
@Composable private fun MemberHeader(member: FamilyMemberLocation, tone: Color, placeNames: Map<String, String>, since: Instant?, now: Instant, close: () -> Unit) {
    val updated = member.location?.instant?.let { appString(R.string.group_location_updated_1_s, FamilyGeo.ago(it, now).lowercase()) }
    val times = listOfNotNull(sinceLine(member, since, now), updated).joinToString(" · ").takeIf { it.isNotEmpty() }
    Row(Modifier.fillMaxWidth().padding(start = 18.dp, end = 18.dp, bottom = 12.dp).testTag("familyMap.detail"),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
        FamilyMemberFace(member.person, tone)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(if (member.person.self) appString(R.string.group_location_1_s_you, member.person.displayName) else member.person.displayName, style = MaterialTheme.typography.titleLarge, color = Ink,
                modifier = Modifier.semantics { heading() })
            Text(FamilyMapText.placeLine(member, placeOf(member, placeNames)), style = MaterialTheme.typography.bodySmall, color = Muted)
            if (times != null) Text(times, style = MaterialTheme.typography.bodySmall, color = Muted)
        }
        GlassCircleButton(ImpoIcons.X, appString(R.string.group_location_back_to_everyone), close, Modifier.testTag("familyMap.detail.close"))
    }
}

/** A member's day: today's stays, the most recent first, then Ask Impo about them (or, for the person, their own switch). */
@Composable private fun MemberDay(member: FamilyMemberLocation, tone: Color, trail: FamilyTrail?, now: Instant, family: String, sharing: Boolean, location: FamilyLocationControl,
    ask: () -> Unit) {
    val day = now.atZone(ZoneId.systemDefault()).toLocalDate()
    val stops = remember(trail, day) { FamilyDayPlaces.stops(trail, now).reversed() }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 18.dp).padding(bottom = 160.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)) {
        FamilyHomeSectionTitle(appString(R.string.common_today))
        FamilyHomeCard {
            if (stops.isEmpty()) Text(if (member.sharing) appString(R.string.group_location_no_places_reported_today) else appString(R.string.group_location_1_s_doesnt_share_their, member.person.displayName),
                style = MaterialTheme.typography.bodySmall, color = Muted)
            stops.forEachIndexed { index, stop -> FamilyStopRow(stop, tone, first = index == 0, last = index == stops.lastIndex, now = now) }
        }
        if (member.person.self) FamilyHomeCard {
            FamilyShareLocationSwitch(sharing, location.saving, location.change)
            FamilyLocationSharingNotice(location)
        } else if (!location.waiting) SecondaryCapsule(appString(R.string.group_location_ask_impo_about_1_s, FamilyMapText.firstName(member.person)), ask, Modifier.testTag("familyMap.detail.ask"), icon = ImpoIcons.Sparkles)
    }
}

/** The quiet secondary button (iOS SecondaryButtonStyle), one line. */
@Composable internal fun PlacesSecondaryButton(label: String, onClick: () -> Unit) {
    OutlinedButton(onClick, shape = CircleShape, border = androidx.compose.foundation.BorderStroke(1.dp, Border),
        colors = ButtonDefaults.outlinedButtonColors(containerColor = RaisedPaper, contentColor = Ink),
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp)) { Text(label, style = MaterialTheme.typography.labelLarge) }
}

@Composable internal fun FamilyLocationReporting(vm: AppViewModel, state: AppState) {
    val context = LocalContext.current
    val account = state.account; val family = state.family
    val places = rememberFamilyPlaces(vm, state)
    DisposableEffect(places) {
        FamilyPlaces.current.value = places
        onDispose { if (FamilyPlaces.current.value === places) FamilyPlaces.current.value = null }
    }

    val reporter = remember { FamilyLocationReporter(context) }
    DisposableEffect(reporter) { onDispose { reporter.close() } }
    val lifecycle = (context.findActivity() as? ComponentActivity)?.lifecycle ?: LocalLifecycleOwner.current.lifecycle
    val lifecycleState by lifecycle.currentStateFlow.collectAsState()
    val foreground = lifecycleState.isAtLeast(Lifecycle.State.STARTED)
    val familyId = familyLocationTarget(account?.context?.ownerId, family)
        ?.takeUnless { "familyLocationSharing" in state.busy || state.nameRequired == true || state.groupWaits(it) }
    val onHome by vm.familyHomeOnScreen.collectAsState()
    val client = remember(account, familyId) {
        if (account != null && familyId != null)
            runCatching { ApiTransport.client(account.baseUrl, vm.auth.tokenProvider(account), owner = familyId) }.getOrNull()
        else null
    }
    val key = if (account != null && familyId != null) "${account.requestScope}|$familyId" else null
    val sentKey = if (account != null && familyId != null) FamilyCheckIns.key(account.baseUrl, account.id, familyId) else null
    LaunchedEffect(key, client, onHome, foreground, lifecycleState) {
        reporter.use(client?.takeIf { onHome && foreground && familyLocationGranted(context) }, key, sentKey)
    }

    val checkIn = remember { FamilyCheckInRunner(context) }
    val latestHome by rememberUpdatedState(onHome)
    LaunchedEffect(sentKey, client, foreground) {
        if (sentKey == null || client == null || !foreground || latestHome ||
            !familyLocationGranted(context) || !checkIn.checkIns.due(sentKey)) return@LaunchedEffect
        checkIn.checkIn(client, sentKey)
    }
}

@SuppressLint("MissingPermission")
private fun centerPicker(context: Context, map: FamilyMapState, signal: CancellationSignal) {
    if (!familyLocationGranted(context)) return
    val manager = context.getSystemService(LocationManager::class.java) ?: return
    val provider = runCatching {
        val enabled = manager.getProviders(true)
        when {
            Build.VERSION.SDK_INT >= 31 && LocationManager.FUSED_PROVIDER in enabled -> LocationManager.FUSED_PROVIDER
            LocationManager.NETWORK_PROVIDER in enabled -> LocationManager.NETWORK_PROVIDER
            LocationManager.GPS_PROVIDER in enabled -> LocationManager.GPS_PROVIDER
            else -> null
        }
    }.getOrNull() ?: return
    runCatching {
        LocationManagerCompat.getCurrentLocation(manager, provider, signal, context.mainExecutor) { here ->
            if (here != null && !signal.isCanceled && familyLocationGranted(context)) {
                map.show(FamilyGeo.around(here.latitude, here.longitude, maxOf(1200.0, here.accuracy * 4.0)), animate = false)
            }
        }
    }
}

@Composable private fun FixedLocationDialog(member: FamilyMemberLocation, model: FamilyLocationsModel,
    source: FamilyPlacesSource, close: () -> Unit, saved: (GroupCoordinate?) -> Unit) {
    val fixed = member.locationControl?.point
    var input by remember { mutableStateOf(fixed?.text.orEmpty()) }
    val point = GroupCoordinate.parse(input)
    var saving by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    val map = remember { FamilyMapState() }
    val locate = remember { CancellationSignal() }
    fun submit(value: GroupCoordinate) {
        if (saving) return
        locate.cancel()
        saving = true
        error = null
        scope.launch {
            try {
                val result = source.setFixedLocation(value)
                model.refresh()
                saved(result.point)
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                error = familyError(failure, model.hasPersonal())
            } finally { saving = false }
        }
    }
    Dialog(onDismissRequest = { if (!saving) close() }, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        val focus = LocalFocusManager.current
        val context = LocalContext.current
        DisposableEffect(map) {
            val center = fixed ?: member.location?.let { GroupCoordinate(it.latitude, it.longitude) }
            if (center != null) map.show(FamilyGeo.around(center.latitude, center.longitude, 1200.0), animate = false)
            centerPicker(context, map, locate)
            onDispose { locate.cancel() }
        }
        DisposableEffect(map.map, saving) {
            val live = map.map
            val moved = MapLibreMap.OnCameraMoveStartedListener { reason ->
                if (reason == MapLibreMap.OnCameraMoveStartedListener.REASON_API_GESTURE) locate.cancel()
            }
            val listener = MapLibreMap.OnMapClickListener { value ->
                if (!saving) {
                    locate.cancel()
                    focus.clearFocus()
                    input = GroupCoordinate(value.latitude, value.wrap().longitude).text
                }
                true
            }
            live?.addOnCameraMoveStartedListener(moved)
            live?.addOnMapClickListener(listener)
            onDispose {
                live?.removeOnCameraMoveStartedListener(moved)
                live?.removeOnMapClickListener(listener)
            }
        }
        Column(Modifier.fillMaxSize().background(Paper).safeDrawingPadding().imePadding().padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(appString(if (fixed == null) R.string.group_fixed_set else R.string.group_fixed_change),
                    modifier = Modifier.weight(1f), style = MaterialTheme.typography.titleLarge, color = Ink)
                TextButton(onClick = close, enabled = !saving) { Text(appString(R.string.common_cancel)) }
            }
            Text(appString(R.string.group_fixed_hint), style = MaterialTheme.typography.bodyMedium, color = Muted)
            FamilyLiveMap(map, Modifier.fillMaxWidth().weight(1f).clip(RoundedCornerShape(16.dp))) {
                if (point != null) Icon(ImpoIcons.MapPin, appString(R.string.common_you),
                    Modifier.onMap(map, point.latitude, point.longitude).size(36.dp), tint = LocalImpoColors.current.forest)
            }
            Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedTextField(input, { next ->
                    locate.cancel()
                    input = next
                    GroupCoordinate.parse(next)?.let { map.show(FamilyGeo.around(it.latitude, it.longitude, 1200.0)) }
                }, Modifier.fillMaxWidth(), label = { Text(appString(R.string.group_fixed_coordinates)) },
                    enabled = !saving, singleLine = true, isError = input.isNotEmpty() && point == null)
                if (input.isNotEmpty() && point == null) Text(appString(R.string.group_fixed_invalid), color = LocalImpoColors.current.destructive)
                error?.let { Text(it, color = LocalImpoColors.current.destructive) }
                PrimaryCapsule(appString(if (saving) R.string.common_saving else R.string.common_save),
                    { if (point != null) submit(point) }, enabled = !saving && point != null)
            }
        }
    }
}

package ai.impo.ui

import ai.impo.client.FAMILY_DAY_BUSY_HOURS
import ai.impo.client.FAMILY_DAY_HOURS
import ai.impo.client.FAMILY_LIBRARY_RESOURCE
import ai.impo.client.FAMILY_LOCATIONS_RESOURCE
import ai.impo.client.FamilyDayPlace
import ai.impo.client.FamilyDayPlaces
import ai.impo.client.FamilyGeo
import ai.impo.client.FamilyLibraryPhoto
import ai.impo.client.FamilyMapText
import ai.impo.client.FamilyMemberLocation
import ai.impo.client.Marks
import ai.impo.client.FamilyPhotoText
import ai.impo.client.FamilyRules
import ai.impo.client.FamilyText
import ai.impo.client.FamilyTrail
import ai.impo.client.Gadget
import ai.impo.client.LookPerson
import ai.impo.client.ShareSpaces
import ai.impo.client.familyError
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
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.DragInteraction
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
import androidx.compose.material3.Text
import androidx.compose.runtime.*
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
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.layout.positionInParent
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import androidx.core.content.edit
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
    return remember(account?.contextScope, account?.baseUrl, family?.id, FamilyPlaces.fixture) { FamilyPlaces.source(vm.auth, account, family) }
}

/** The Family's latest points (`GET /family/locations`). A read that fails keeps what it had. */
@Stable private class FamilyLocationsModel(val source: FamilyPlacesSource?, val hasPersonal: () -> Boolean) {
    var members by mutableStateOf<List<FamilyMemberLocation>>(emptyList())
    var loaded by mutableStateOf(false)
    var error by mutableStateOf<String?>(null)

    suspend fun refresh() {
        val source = source ?: run { error = "Couldn't load where everyone is."; loaded = true; return }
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

/** The six newest photos the Family shares, for the sheet's Photos card. */
@Stable private class FamilyHomePhotos(val source: FamilyPlacesSource?) {
    var photos by mutableStateOf<List<FamilyLibraryPhoto>>(emptyList())
        private set
    var loaded by mutableStateOf(false)
        private set

    suspend fun refresh() {
        val source = source ?: run { loaded = true; return }
        try { photos = source.library().photos.take(6) }
        catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
        catch (_: Exception) { }
        loaded = true
    }
}

/** The sheet's sections, in order, and the chip that scrolls to each. */
private enum class FamilyHomeSection(val chip: String, val icon: androidx.compose.ui.graphics.vector.ImageVector, val tag: String) {
    People("People", ImpoIcons.Users, "people"), Gadgets("Gadgets", ImpoIcons.Waypoints, "gadgets"),
    Places("Places", ImpoIcons.MapPin, "places"), Photos(ai.impo.client.FeatureNames.photoRecap, ImpoIcons.Image, "photos"),
}

private const val LocationAskedPreference = "familyLocationAsked"
private fun placesPreferences(context: Context) = context.getSharedPreferences("family_places", Context.MODE_PRIVATE)
internal fun Context.findActivity(): Activity? { var context: Context? = this; while (context is ContextWrapper) { if (context is Activity) return context; context = context.baseContext }; return null }

/** This phone's location access, read again each time the screen resumes (the person changes it in Settings). */
@Composable private fun rememberLocationAccess(): FamilyLocationAccess {
    val context = LocalContext.current
    var access by remember { mutableStateOf(familyLocationAccess(context, placesPreferences(context).getBoolean(LocationAskedPreference, false))) }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    DisposableEffect(lifecycle) {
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

/**
 * A Family's Home tab, the raised middle of its dock (contracts/family-everyday.md, Locations; iOS FamilyMapView): the
 * map fills the page, under the status bar, with each member's pin; over it the sidebar, the Family (its page in
 * Settings) and Invite, and above the sheet Ask Impo and Your location. The sheet's chips scroll to People (each
 * member's place and since when), Gadgets, today's places and the newest shared photos. Tapping a member shows their
 * day and draws their route. The shell shows it only while a Family is open. There is no Map type control:
 * OpenFreeMap has no satellite, hybrid or traffic layers.
 */
@Composable internal fun FamilyLocationScreen(vm: AppViewModel, state: AppState, go: (String) -> Unit = {}, openSidebar: () -> Unit = {}, sidebarOpen: Boolean = false) {
    val context = LocalContext.current
    val density = LocalDensity.current
    val colors = LocalImpoColors.current
    val source = rememberFamilyPlaces(vm, state)
    val model = remember(source?.scope) { FamilyLocationsModel(source) { vm.state.value.personalSetUp } }
    val stays = remember(source?.scope) { FamilyStaysModel(source) }
    val photos = remember(source?.scope) { FamilyHomePhotos(source) }
    val scope = rememberCoroutineScope()
    val haptics = rememberHaptics()
    val visible = LocalTabVisible.current
    val names = remember { FamilyPlaceNames(FamilyPlaceNamer(context)) }
    val placeNames by names.names.collectAsState()
    val mapState = remember(source?.scope) { FamilyMapState() }
    val motion = remember(density) { FamilySheetMotion(scope, density.density) }
    val access = rememberLocationAccess()
    // "N min ago" and "Here for" move on while the tab is on screen; a hidden tab does not redraw.
    var now by remember { mutableStateOf(Instant.now()) }
    LaunchedEffect(visible) { if (visible) while (true) { now = Instant.now(); delay(30_000) } }
    var selected by remember(source?.scope) { mutableStateOf<String?>(null) }
    var inviting by remember { mutableStateOf(false) }

    // Notices refresh the points and the photos while the tab is composed (contracts/sync.md).
    DisposableEffect(vm) {
        val locations = vm.show(FAMILY_LOCATIONS_RESOURCE, load = false); val library = vm.show(FAMILY_LIBRARY_RESOURCE, load = false)
        onDispose { locations(); library() }
    }
    // The person's own switch (state.family.sharesLocation, saved by the view model) changes their row and pin too.
    LaunchedEffect(model, visible, state.family?.sharesLocation) { if (visible) model.refresh() }
    LaunchedEffect(photos, visible) { if (visible) photos.refresh() }
    LaunchedEffect(model, photos) {
        vm.familyPlacesChanges.collect { if (it == FAMILY_LOCATIONS_RESOURCE) model.refresh() else if (it == FAMILY_LIBRARY_RESOURCE) photos.refresh() }
    }
    LaunchedEffect(state.account?.contextScope) { if (!state.gadgetsLoaded) vm.refreshGadgets() }
    // A member's trail is read again when their latest point changes.
    LaunchedEffect(stays, model.members) { stays.refresh(model.members) }
    // The phone that reported names most points; this phone names the rest (older points, or a failed lookup).
    LaunchedEffect(model.members) { names.want(model.members.mapNotNull { it.location?.takeIf { point -> point.place == null } }.map { it.latitude to it.longitude }) }

    val members = model.members
    val located = members.filter { it.location != null }
    val gadgetLocations = state.gadgets.filter { it.location?.showsPin == true }
    val gadgetPoints = gadgetLocations.mapNotNull { it.location }.map { it.latitude to it.longitude }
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
    val visits = remember(members, stays.trails, day) { FamilyDayPlaces.today(members.mapNotNull { stays.trails[it.id] }, now) }
    val selectedMember = selected?.let { id -> members.firstOrNull { it.id == id } }
    val route = remember(selectedMember?.id, stays.trails, day) {
        selectedMember?.let { FamilyDayPlaces.route(stays.trails[it.id], now) }.orEmpty()
    }
    val familyName = state.spaceName ?: state.family?.name ?: FamilyText.family
    val canInvite = FamilyRules.canInvite(state.family)
    val self = members.firstOrNull { it.person.self }
    // The same switch as Settings → Family → Share my location.
    val sharing = state.family?.sharesLocation ?: self?.sharing ?: true
    val savingSharing = "familyLocationSharing" in state.busy

    fun ask(question: String) {
        // Main Chat with the question in its composer, not sent, as a shared text arrives (the shell opens Main Chat).
        vm.share.value = SharedInput(question, emptyList(), null, ShareSpaces.key(state.activeFamily?.ownerId))
    }
    fun fitEveryone(animate: Boolean = true) {
        FamilyGeo.fit(located.mapNotNull { it.location }.map { it.latitude to it.longitude } + gadgetPoints, leastMetres = if (gadgetPoints.isEmpty()) 1500.0 else 100_000.0)?.let { mapState.show(it, animate) }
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
    fun focus(place: FamilyDayPlace) {
        mapState.show(FamilyGeo.around(place.latitude, place.longitude, 700.0))
        if (motion.detent != FamilySheetDetent.Peek) motion.moveTo(FamilySheetDetent.Peek)
    }
    fun locate() {
        val here = lastKnownLocation(context)
        val point = here?.let { Triple(it.latitude, it.longitude, it.accuracy.toDouble()) } ?: self?.location?.let { Triple(it.latitude, it.longitude, it.accuracy) } ?: return
        mapState.show(FamilyGeo.around(point.first, point.second, maxOf(800.0, point.third * 4)))
    }

    // Who is on the map changed: show them all, unless one is chosen.
    LaunchedEffect(located.map { it.id }, gadgetPoints, mapState) {
        if (selected != null && located.none { it.id == selected }) selected = null
        if (selected == null) fitEveryone(animate = false)
    }
    BackHandler(enabled = visible && selectedMember != null) { deselect() }

    // The map runs up under the status bar when the page starts right below it (no notice above the page).
    val safeTop = WindowInsets.safeDrawing.getTop(density)
    val under = remember { mutableIntStateOf(0) }
    val topBarHeight = remember { mutableIntStateOf(0) }
    val controlsHeight = remember { mutableIntStateOf(0) }
    // What covers the map: the bar over it and the sheet's peek with the controls above it. The map fits what it shows
    // into the space between, and keeps still while the sheet moves (the peek changes only with the page or header).
    val pinHeight = with(density) { PinHeight.roundToPx() }
    LaunchedEffect(mapState, pinHeight) {
        snapshotFlow { (under.intValue + topBarHeight.intValue + pinHeight) to (motion.layout.peek + controlsHeight.intValue).roundToInt() }
            .collect { (top, bottom) -> mapState.cover(top, bottom) }
    }

    Box(Modifier.fillMaxSize().frostedBackground()
        .onGloballyPositioned { coordinates ->
            val y = coordinates.positionInWindow().y.roundToInt()
            under.intValue = if (y in 1..safeTop + 1) y else 0
        }
        .onSizeChanged { motion.measuredPage(it.height.toFloat()) }
        .testTag("familyMap")) {
        FamilyLiveMap(mapState, Modifier.fillMaxSize().extendUp(under).testTag("familyMap.map"),
            route = route.map { it.latitude to it.longitude }, routeColor = selectedMember?.let(::tone), attribution = false) {
            AccuracyRings(mapState, located.mapNotNull { it.location }.map { Triple(it.latitude, it.longitude, it.accuracy) }, located.map(::tone))
            AccuracyRings(mapState, gadgetLocations.mapNotNull { it.location }.map { Triple(it.latitude, it.longitude, ai.impo.client.GadgetLocation.MapRadius) }, gadgetLocations.map { colors.muted })
            gadgetLocations.forEach { gadget ->
                val point = gadget.location ?: return@forEach
                Box(Modifier.onMap(mapState, point.latitude, point.longitude, anchorY = .5f).size(42.dp)
                    .background(colors.raisedPaper.copy(alpha = .9f), CircleShape)
                    .semantics { contentDescription = "${gadget.name}, ${point.label}" }.testTag("familyMap.gadget.pin"), contentAlignment = Alignment.Center) {
                    Icon(ImpoIcons.Waypoints, null, Modifier.size(22.dp), tint = colors.muted)
                }
            }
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
        if (model.loaded && located.isEmpty() && gadgetLocations.isEmpty() && model.error == null) {
            Box(Modifier.fillMaxSize().padding(bottom = with(density) { mapState.clearBottom.toDp() }), contentAlignment = Alignment.Center) {
                Text("Each member shows here once they open the group's Home on their phone.", style = MaterialTheme.typography.bodySmall, color = Muted, textAlign = TextAlign.Center,
                    modifier = Modifier.padding(20.dp).clip(RoundedCornerShape(14.dp)).background(Paper.copy(alpha = .92f)).padding(16.dp).testTag("familyMap.empty"))
            }
        }
        // At full the sheet covers the bar; it shows again once the sheet rests lower.
        HomeTopBar(members, familyName, canInvite, openSidebar = openSidebar, openFamily = { go("family") }, invite = { inviting = true },
            marks = state.marks, sidebarOpen = sidebarOpen, modifier = Modifier.onSizeChanged { topBarHeight.intValue = it.height }
                .graphicsLayer { alpha = if (motion.detent == FamilySheetDetent.Full) 0f else 1f })

        // The controls ride just above the sheet; they and the map's credit are placed, never composed, as it moves. Below
        // the page's bottom edge the sheet is cut off (the map above runs past its top, under the status bar).
        Box(Modifier.matchParentSize().clipToBounds()) {
            Column(Modifier.fillMaxWidth().layout { measurable, constraints ->
                val placeable = measurable.measure(constraints.copy(minHeight = 0))
                layout(constraints.maxWidth, constraints.maxHeight) { placeable.place(0, (constraints.maxHeight - motion.visible - placeable.height).roundToInt()) }
            }.onSizeChanged { controlsHeight.intValue = it.height }) {
                HomeControls(motion, ask = { ask(FamilyMapText.askEveryone) }, locate = ::locate)
            }
            val list = remember(source?.scope) { HomeList() }
            Box(Modifier.fillMaxWidth().layout { measurable, constraints ->
                val height = motion.layout.full.roundToInt().coerceIn(0, constraints.maxHeight)
                val placeable = measurable.measure(Constraints.fixed(constraints.maxWidth, height))
                layout(constraints.maxWidth, constraints.maxHeight) { placeable.place(0, (constraints.maxHeight - motion.visible).roundToInt()) }
            }) {
                HomeSheet(motion, list, header = {
                    if (selectedMember != null) MemberHeader(selectedMember, tone(selectedMember), placeNames, since[selectedMember.id], now, close = ::deselect)
                    else FamilyHeader(familyName, access, model.error, retry = { scope.launch { model.refresh() } }, list, motion)
                }) {
                    if (selectedMember != null) MemberDay(selectedMember, tone(selectedMember), stays.trails[selectedMember.id], now, sharing, savingSharing,
                        onSharing = vm::setFamilyLocationSharing, ask = { ask(FamilyMapText.askAbout(selectedMember.person.displayName)) })
                    else HomeSections(list) { section ->
                        when (section) {
                            FamilyHomeSection.People -> PeopleCard(model.loaded, members, ::tone, placeNames, since, now, sharing, savingSharing, canInvite,
                                select = ::select, onSharing = vm::setFamilyLocationSharing, invite = { inviting = true })
                            FamilyHomeSection.Gadgets -> GadgetsCard(state.gadgets, familyName, open = { go(GadgetNavigation.fromFamilyHome(it).route) }, add = { go("gadgets") })
                            FamilyHomeSection.Places -> PlacesCard(visits, now, focus = ::focus, ask = { ask(FamilyMapText.askToday) })
                            FamilyHomeSection.Photos -> PhotosCard(source, photos.photos, photos.loaded, familyName) { go("family-photos") }
                        }
                    }
                }
            }
        }
    }
    if (inviting) FamilyInviteSheet(vm, state, familyName) { inviting = false }
}

/** Draws this element [up] pixels higher and that much taller, so the map runs under the status bar. */
private fun Modifier.extendUp(up: IntState): Modifier = layout { measurable, constraints ->
    val extra = up.intValue
    val height = constraints.maxHeight + extra
    val placeable = measurable.measure(constraints.copy(minHeight = height, maxHeight = height))
    layout(constraints.maxWidth, constraints.maxHeight) { placeable.place(0, -extra) }
}

/** The bar over the map: the sidebar, the Family (its page in Settings; not a switch) and inviting someone. */
@Composable private fun HomeTopBar(members: List<FamilyMemberLocation>, familyName: String, canInvite: Boolean, openSidebar: () -> Unit, openFamily: () -> Unit,
    invite: () -> Unit, marks: Marks, sidebarOpen: Boolean, modifier: Modifier = Modifier) {
    Box(modifier.fillMaxWidth().padding(horizontal = 18.dp).padding(top = 8.dp)) {
        SidebarButton(marks, openSidebar, "familyMap.sidebar", Modifier.align(Alignment.CenterStart), sidebarOpen)
        GlassCapsule(openFamily, Modifier.align(Alignment.Center).padding(horizontal = 52.dp).testTag("familyMap.family"), label = "$familyName, Group settings",
            start = if (members.isEmpty()) 16.dp else 9.dp) {
            if (members.isNotEmpty()) FacePile(members.map { LookPerson(it.person.displayName, it.person.imageUrl) }, 26.dp, max = 3)
            Text(familyName, style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold), color = Ink, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        if (canInvite) GlassCircleButton(ImpoIcons.UserPlus, "Invite someone", invite, Modifier.align(Alignment.CenterEnd).testTag("familyMap.invite"))
    }
}

/**
 * Over the map, just above the sheet: ask Impo, this phone's place and the map's credit. They go once the sheet is well
 * above half (on iOS the sheet then covers the credit too).
 */
@Composable private fun HomeControls(motion: FamilySheetMotion, ask: () -> Unit, locate: () -> Unit) {
    // Flips once as the sheet passes the line, not on each frame of a drag.
    val shown by remember(motion) { derivedStateOf { motion.layout.controlsShown(motion.visible) } }
    Column(Modifier.fillMaxWidth().graphicsLayer { alpha = if (shown) 1f else 0f }) {
        Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, bottom = 8.dp), verticalAlignment = Alignment.Bottom) {
            if (shown) {
                GlassCapsule(ask, Modifier.testTag("familyMap.ask")) {
                    Icon(ImpoIcons.Sparkles, null, Modifier.size(18.dp), tint = Forest)
                    Text("Ask Impo", style = MaterialTheme.typography.labelLarge, color = Ink)
                }
                Spacer(Modifier.weight(1f))
                GlassCircleButton(ImpoIcons.LocateFixed, "Your location", locate, Modifier.testTag("familyMap.locate"))
            } else Spacer(Modifier.height(44.dp))
        }
        MapAttribution(Modifier.padding(start = 12.dp, bottom = 2.dp))
    }
}

/**
 * The sheet: paper with rounded top corners and a shadow of its own shape, so moving it never shades its rows again.
 * Its [header] (under the handle) always moves it; [body] is its list.
 */
@Composable private fun HomeSheet(motion: FamilySheetMotion, list: HomeList, header: @Composable () -> Unit, body: @Composable () -> Unit) {
    val shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp)
    val colors = LocalImpoColors.current
    val full = motion.detent == FamilySheetDetent.Full
    Column(Modifier.fillMaxSize().shadow(18.dp, shape, clip = false, ambientColor = colors.floatShadow, spotColor = colors.floatShadow).background(colors.paper, shape)
        .semantics {
            customActions = listOf(CustomAccessibilityAction(if (full) "Show the map" else "Show more") {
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
        Box(Modifier.weight(1f).fillMaxWidth().nestedScroll(motion.nestedScroll).onSizeChanged { list.viewport.floatValue = it.height.toFloat() }) {
            body()
        }
    }
}

/** The sections list's scroll and where each section is, for the chips. */
@Stable private class HomeList {
    val scroll = ScrollState(0)
    val viewport = mutableFloatStateOf(0f)
    val tops = mutableStateMapOf<FamilyHomeSection, Float>()
    val heights = mutableStateMapOf<FamilyHomeSection, Float>()
    /** A tapped chip stays open while its section cannot reach the top (the last ones), until the person scrolls. */
    var tapped by mutableStateOf<FamilyHomeSection?>(null)
    val open by derivedStateOf {
        tapped ?: familyOpenSection(FamilyHomeSection.entries.map { tops[it] ?: 0f }, FamilyHomeSection.entries.map { heights[it] ?: 0f },
            scroll.value.toFloat(), viewport.floatValue)?.let { FamilyHomeSection.entries[it] } ?: FamilyHomeSection.People
    }
}

@Composable private fun HomeSections(list: HomeList, section: @Composable (FamilyHomeSection) -> Unit) {
    LaunchedEffect(list) { list.scroll.interactionSource.interactions.collect { if (it is DragInteraction.Start) list.tapped = null } }
    Column(Modifier.fillMaxSize().verticalScroll(list.scroll).padding(horizontal = 18.dp).padding(bottom = 160.dp)) {
        FamilyHomeSection.entries.forEach { item ->
            Column(Modifier.onPlaced {
                val top = it.positionInParent().y; val height = it.size.height.toFloat()
                if (list.tops[item] != top) list.tops[item] = top
                if (list.heights[item] != height) list.heights[item] = height
            }.padding(bottom = 24.dp).testTag("familyMap.section.${item.tag}"), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                when (item) {
                    FamilyHomeSection.People -> Unit
                    FamilyHomeSection.Gadgets -> FamilyHomeSectionTitle("Gadgets")
                    FamilyHomeSection.Places -> FamilyHomeSectionTitle("Places today")
                    FamilyHomeSection.Photos -> FamilyHomeSectionTitle(ai.impo.client.FeatureNames.photoRecap)
                }
                section(item)
            }
        }
    }
}

/** The sheet's header for the whole Family: the access notice, a failed read, the Family's name and the chips. */
@Composable private fun FamilyHeader(familyName: String, access: FamilyLocationAccess, error: String?, retry: () -> Unit, list: HomeList, motion: FamilySheetMotion) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val haptics = rememberHaptics()
    Column(Modifier.fillMaxWidth().padding(start = 18.dp, end = 18.dp, bottom = 12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        AccessNotice(access) { openAppSettings(context, access == FamilyLocationAccess.LocationOff) }
        error?.let {
            Row(Modifier.fillMaxWidth().testTag("familyMap.error"), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.weight(1f)) { StatusLine(it, attention = true) }
                PlacesSecondaryButton("Try again", retry)
            }
        }
        Text(familyName, style = MaterialTheme.typography.headlineMedium, color = Ink, maxLines = 1, overflow = TextOverflow.Ellipsis,
            modifier = Modifier.semantics { heading() }.testTag("familyMap.title"))
        HomeChips(list.open) { item ->
            haptics.tap()
            list.tapped = item
            scope.launch { list.scroll.animateScrollTo((list.tops[item] ?: 0f).roundToInt()) }
            if (motion.detent == FamilySheetDetent.Peek) motion.moveTo(FamilySheetDetent.Half)
        }
    }
}

/** One chip per section: the open one is wide and dark, the others are icons. */
@Composable private fun HomeChips(open: FamilyHomeSection, choose: (FamilyHomeSection) -> Unit) {
    val colors = LocalImpoColors.current
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val count = FamilyHomeSection.entries.size
        val wide = (maxWidth - 60.dp * (count - 1) - 8.dp * (count - 1)).coerceAtLeast(60.dp)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FamilyHomeSection.entries.forEach { item ->
                val on = item == open
                // iOS: a spring with a response of 0.3 s and damping 0.8.
                val width by animateDpAsState(if (on) wide else 60.dp, spring(dampingRatio = .8f, stiffness = 438f), label = "chip")
                Box(Modifier.width(width).height(44.dp)
                    .then(if (on) Modifier else Modifier.shadow(2.dp, CircleShape, ambientColor = colors.floatShadow, spotColor = colors.floatShadow))
                    .clip(CircleShape).background(if (on) colors.ink else colors.raisedPaper)
                    .then(if (on) Modifier else Modifier.border(1.dp, colors.border, CircleShape))
                    .clickable(role = Role.Button) { choose(item) }
                    .semantics { contentDescription = item.chip; selected = on }.testTag("familyMap.chip.${item.tag}"),
                    contentAlignment = Alignment.Center) {
                    Icon(item.icon, null, Modifier.size(20.dp), tint = if (on) colors.paper else colors.ink)
                }
            }
        }
    }
}

/** The person's own location access, when the Family sees them only roughly or not at all. */
@Composable private fun AccessNotice(access: FamilyLocationAccess, openSettings: () -> Unit) {
    val text = when (access) {
        FamilyLocationAccess.Approximate -> "Your group sees only your approximate location. Turn on Use precise location for Impo in Settings."
        FamilyLocationAccess.Off -> "Your group can't see where you are. Allow location for Impo in Settings."
        FamilyLocationAccess.LocationOff -> "Your group can't see where you are. Turn on location in Settings."
        FamilyLocationAccess.Precise, FamilyLocationAccess.NotAsked -> null
    } ?: return
    val colors = LocalImpoColors.current
    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(22.dp)).background(colors.card).border(1.dp, colors.border, RoundedCornerShape(22.dp)).padding(12.dp)
        .testTag("familyMap.access"), horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(44.dp).clip(CircleShape).background(colors.sage), contentAlignment = Alignment.Center) {
            Icon(ImpoIcons.LocateFixed, null, Modifier.size(22.dp), tint = colors.apricot)
        }
        Text(text, style = MaterialTheme.typography.bodySmall, color = colors.ink, modifier = Modifier.weight(1f))
        PlacesSecondaryButton("Settings", openSettings)
    }
}

@Composable private fun PeopleCard(loaded: Boolean, members: List<FamilyMemberLocation>, tone: (FamilyMemberLocation) -> Color, placeNames: Map<String, String>,
    since: Map<String, Instant?>, now: Instant, sharing: Boolean, saving: Boolean, canInvite: Boolean, select: (FamilyMemberLocation) -> Unit,
    onSharing: (Boolean) -> Unit, invite: () -> Unit) {
    FamilyHomeCard {
        if (!loaded) Box(Modifier.fillMaxWidth().padding(16.dp), contentAlignment = Alignment.Center) { ImpoLoadingIndicator(Modifier.size(28.dp)) }
        members.forEachIndexed { index, member ->
            key(member.id) {
                if (index > 0) HorizontalDivider(color = Border, thickness = 0.5.dp)
                MemberRow(member, tone(member), placeNames, since[member.id], now, sharing, saving, select = { select(member) }, onSharing = onSharing)
            }
        }
        if (canInvite) SecondaryCapsule("Invite someone", invite, Modifier.testTag("familyMap.people.invite"))
    }
}

private fun placeOf(member: FamilyMemberLocation, placeNames: Map<String, String>): String? =
    member.location?.let { placeNames[FamilyPlaceNames.key(it.latitude, it.longitude)] }

private fun sinceLine(member: FamilyMemberLocation, since: Instant?, now: Instant): String? =
    since?.takeIf { member.sharing }?.let { FamilyMapText.since(it, now) }

@Composable private fun MemberRow(member: FamilyMemberLocation, tone: Color, placeNames: Map<String, String>, since: Instant?, now: Instant, sharing: Boolean,
    saving: Boolean, select: () -> Unit, onSharing: (Boolean) -> Unit) {
    val self = member.person.self
    val name = if (self) "${member.person.displayName} (you)" else member.person.displayName
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        FamilyHomeRow(name, listOfNotNull(FamilyMapText.placeLine(member, placeOf(member, placeNames)), sinceLine(member, since, now)),
            lead = { FamilyMemberFace(member.person, tone) },
            modifier = Modifier.weight(1f).clip(RoundedCornerShape(12.dp)).clickable(role = Role.Button, onClick = select).padding(vertical = 4.dp)
                .semantics(mergeDescendants = true) { }.testTag("familyMap.member")) {
            // Your own row has your switch on the right.
            val at = member.location?.instant
            if (!self && at != null) Text(FamilyGeo.ago(at, now), style = MaterialTheme.typography.labelMedium, color = Muted)
        }
        // The person's own switch sits beside their row, not inside its button.
        if (self) FamilyShareLocationSwitch(sharing, saving, onSharing)
    }
}

@Composable private fun GadgetsCard(gadgets: List<Gadget>, familyName: String, open: (String) -> Unit, add: () -> Unit) {
    val colors = LocalImpoColors.current
    FamilyHomeCard {
        if (gadgets.isEmpty()) FamilyHomeEmpty(ImpoIcons.Waypoints, "No gadgets in $familyName yet", "Gadgets you add to the group show here, for everyone in it.")
        gadgets.forEachIndexed { index, gadget ->
            key(gadget.pairingId) {
                if (index > 0) HorizontalDivider(color = Border, thickness = 0.5.dp)
                Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).clickable(role = Role.Button) { open(gadget.pairingId) }.semantics(mergeDescendants = true) { }.testTag("familyMap.gadget"),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                    FamilyHomeTile(ImpoIcons.Waypoints)
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(gadget.name, style = MaterialTheme.typography.titleMedium, color = colors.ink, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        gadget.locationLabel?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = colors.muted, maxLines = 1, overflow = TextOverflow.Ellipsis) }
                        Text(if (gadget.online) "Online" else "Offline", style = MaterialTheme.typography.bodySmall, color = if (gadget.online) colors.success else colors.muted)
                    }
                }
            }
        }
        SecondaryCapsule("Add a gadget", add, Modifier.testTag("familyMap.gadgets.add"))
    }
}

@Composable private fun PlacesCard(visits: List<FamilyDayPlace>, now: Instant, focus: (FamilyDayPlace) -> Unit, ask: () -> Unit) {
    FamilyHomeCard {
        if (visits.isEmpty()) {
            FamilyHomeEmpty(ImpoIcons.MapPin, "Places show here as your group goes about the day", "Each place someone stays today, with who was there and when.")
            SecondaryCapsule("Ask Impo where everyone went", ask, Modifier.testTag("familyMap.places.ask"))
        }
        visits.take(8).forEachIndexed { index, place ->
            key(place.place) {
                if (index > 0) HorizontalDivider(color = Border, thickness = 0.5.dp)
                FamilyHomeRow(place.place, listOf(FamilyMapText.visits(place.visits, now)), lead = { FamilyHomeTile(ImpoIcons.MapPin) }, lineLimit = 2,
                    modifier = Modifier.clip(RoundedCornerShape(12.dp)).clickable(role = Role.Button) { focus(place) }
                        .semantics(mergeDescendants = true) { }.testTag("familyMap.place"))
            }
        }
    }
}

@Composable private fun PhotosCard(source: FamilyPlacesSource?, photos: List<FamilyLibraryPhoto>, loaded: Boolean, familyName: String, open: () -> Unit) {
    FamilyHomeCard {
        if (photos.isEmpty()) {
            FamilyHomeEmpty(ImpoIcons.Image, if (loaded) "No shared photos yet" else "Loading photos…",
                "Everyone in $familyName sees the photos you share. Originals stay on your phone.")
            SecondaryCapsule("Share your photos", open, Modifier.testTag("familyMap.photos.share"))
        } else {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                photos.chunked(3).forEach { row ->
                    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        row.forEach { photo ->
                            FamilyThumbnail(source, photo.thumbnail, 360, Modifier.weight(1f).aspectRatio(1f).clip(RoundedCornerShape(8.dp))
                                .semantics { contentDescription = FamilyPhotoText.caption(photo) })
                        }
                        repeat(3 - row.size) { Spacer(Modifier.weight(1f)) }
                    }
                }
            }
            SecondaryCapsule("See all photos", open, Modifier.testTag("familyMap.photos.all"))
        }
    }
}

/** The sheet's header for one member: their face, place and times, and the way back to everyone. */
@Composable private fun MemberHeader(member: FamilyMemberLocation, tone: Color, placeNames: Map<String, String>, since: Instant?, now: Instant, close: () -> Unit) {
    val updated = member.location?.instant?.let { "Updated ${FamilyGeo.ago(it, now).lowercase()}" }
    val times = listOfNotNull(sinceLine(member, since, now), updated).joinToString(" · ").takeIf { it.isNotEmpty() }
    Row(Modifier.fillMaxWidth().padding(start = 18.dp, end = 18.dp, bottom = 12.dp).testTag("familyMap.detail"),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
        FamilyMemberFace(member.person, tone)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(if (member.person.self) "${member.person.displayName} (you)" else member.person.displayName, style = MaterialTheme.typography.titleLarge, color = Ink,
                maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.semantics { heading() })
            Text(FamilyMapText.placeLine(member, placeOf(member, placeNames)), style = MaterialTheme.typography.bodySmall, color = Muted, maxLines = 2, overflow = TextOverflow.Ellipsis)
            if (times != null) Text(times, style = MaterialTheme.typography.bodySmall, color = Muted, maxLines = 2)
        }
        GlassCircleButton(ImpoIcons.X, "Back to everyone", close, Modifier.testTag("familyMap.detail.close"))
    }
}

/** A member's day: today's stays, the most recent first, then Ask Impo about them (or, for the person, their own switch). */
@Composable private fun MemberDay(member: FamilyMemberLocation, tone: Color, trail: FamilyTrail?, now: Instant, sharing: Boolean, saving: Boolean,
    onSharing: (Boolean) -> Unit, ask: () -> Unit) {
    val day = now.atZone(ZoneId.systemDefault()).toLocalDate()
    val stops = remember(trail, day) { FamilyDayPlaces.stops(trail, now).reversed() }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 18.dp).padding(bottom = 160.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)) {
        FamilyHomeSectionTitle("Today")
        FamilyHomeCard {
            if (stops.isEmpty()) Text(if (member.sharing) "No places reported today." else "${member.person.displayName} doesn't share their location.",
                style = MaterialTheme.typography.bodySmall, color = Muted)
            stops.forEachIndexed { index, stop -> FamilyStopRow(stop, tone, first = index == 0, last = index == stops.lastIndex, now = now) }
        }
        if (member.person.self) FamilyHomeCard {
            Row(Modifier.fillMaxWidth().heightIn(min = 44.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("Share my location", style = MaterialTheme.typography.bodyLarge, color = Ink, modifier = Modifier.weight(1f))
                FamilyShareLocationSwitch(sharing, saving, onSharing)
            }
        } else SecondaryCapsule("Ask Impo about ${FamilyMapText.firstName(member.person)}", ask, Modifier.testTag("familyMap.detail.ask"), icon = ImpoIcons.Sparkles)
    }
}

/** The quiet secondary button (iOS SecondaryButtonStyle), one line. */
@Composable internal fun PlacesSecondaryButton(label: String, onClick: () -> Unit) {
    OutlinedButton(onClick, shape = CircleShape, border = androidx.compose.foundation.BorderStroke(1.dp, Border),
        colors = ButtonDefaults.outlinedButtonColors(containerColor = RaisedPaper, contentColor = Ink),
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp)) { Text(label, style = MaterialTheme.typography.labelLarge, maxLines = 1) }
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
    // Foreground is the activity's, not a tab's or a screen's.
    val lifecycle = (context.findActivity() as? ComponentActivity)?.lifecycle ?: LocalLifecycleOwner.current.lifecycle
    val lifecycleState by lifecycle.currentStateFlow.collectAsState()
    val foreground = lifecycleState.isAtLeast(Lifecycle.State.STARTED)
    var granted by remember { mutableStateOf(familyLocationAccess(context, true).let { it == FamilyLocationAccess.Precise || it == FamilyLocationAccess.Approximate || it == FamilyLocationAccess.LocationOff }) }
    LaunchedEffect(foreground) {
        if (foreground) granted = familyLocationAccess(context, true).let { it == FamilyLocationAccess.Precise || it == FamilyLocationAccess.Approximate || it == FamilyLocationAccess.LocationOff }
    }
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { result -> granted = result.values.any { it } }
    val shares = account != null && state.familyVisible && family != null && family.sharesLocation
    val onHome by vm.familyHomeOnScreen.collectAsState()
    LaunchedEffect(shares, onHome, foreground, granted) {
        val preferences = placesPreferences(context)
        if (shares && onHome && foreground && !granted && !preferences.getBoolean(LocationAskedPreference, false)) {
            preferences.edit { putBoolean(LocationAskedPreference, true) }
            ask.launch(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION))
        }
    }
    // The account's client: Family routes need no context, and without `Impo-Owner` the points go to every Family the
    // person shares with. The queue belongs to the login and Family, so a switch of space keeps it.
    val client = remember(account) { account?.let { runCatching { ApiTransport.client(it.baseUrl, vm.auth.tokenProvider(it)) }.getOrNull() } }
    val key = if (shares) "${account.requestScope}|${family.id}" else null
    val sentKey = if (shares) FamilyCheckIns.key(account.baseUrl, account.id, family.id) else null
    LaunchedEffect(key, client, onHome, foreground, granted) { reporter.use(if (key != null && onHome && foreground && granted) client else null, key, sentKey) }

    val checkIn = remember { FamilyCheckInRunner(context) }
    val active = account?.context
    val opened = if (foreground && account != null && active != null && family != null && state.familyLoaded && family.id.equals(active.ownerId, ignoreCase = true))
        FamilyCheckIns.key(account.baseUrl, account.id, family.id) else null
    val latestShares by rememberUpdatedState(shares)
    val latestHome by rememberUpdatedState(onHome)
    val latestClient by rememberUpdatedState(client)
    LaunchedEffect(opened) {
        val checkInKey = opened ?: return@LaunchedEffect
        val checkInClient = latestClient ?: return@LaunchedEffect
        if (!latestShares || latestHome || !familyLocationGranted(context) || !checkIn.checkIns.due(checkInKey)) return@LaunchedEffect
        checkIn.checkIn(checkInClient, checkInKey)
    }
}

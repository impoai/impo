package ai.impo.ui

import ai.impo.title
import ai.impo.appString
import androidx.compose.ui.res.stringResource
import ai.impo.R
import ai.impo.client.FamilyMapBounds
import ai.impo.client.FamilyMercator
import android.content.Context
import android.graphics.Bitmap
import android.util.LruCache
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlinx.coroutines.suspendCancellableCoroutine
import org.maplibre.android.MapLibre
import org.maplibre.android.camera.CameraPosition
import org.maplibre.android.camera.CameraUpdateFactory
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.geometry.LatLngBounds
import org.maplibre.android.maps.MapLibreMap
import org.maplibre.android.maps.MapLibreMapOptions
import org.maplibre.android.maps.MapView
import org.maplibre.android.maps.Style
import org.maplibre.android.snapshotter.MapSnapshotter
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlin.math.hypot
import kotlin.math.roundToInt

// Maps outside iOS (family-parity decision, 2026-11-18): MapLibre Native with OpenFreeMap vector tiles, no API key, the
// OpenStreetMap attribution always in view. Points are WGS-84 and OSM tiles need no shift (the GCJ-02 shift on iOS is
// for Apple's map in mainland China only).

internal val FamilyMapAttribution get() = appString(R.string.group_map_openfreemap_openmaptiles_data_from_openstreetmap)
private const val AttributionLink = "https://www.openstreetmap.org/copyright"

internal fun familyMapStyle(dark: Boolean) = if (dark) "https://tiles.openfreemap.org/styles/dark" else "https://tiles.openfreemap.org/styles/liberty"

@Composable private fun darkMap(): Boolean = LocalImpoColors.current.paper.luminance() < .5f

private fun mapLibre(context: Context) { MapLibre.getInstance(context.applicationContext) }

/** A live map's state: the map once ready, and a count of camera moves so overlays follow the map. */
@Stable internal class FamilyMapState {
    internal var map by mutableStateOf<MapLibreMap?>(null)
    internal var view: MapView? = null
    internal val moves = mutableIntStateOf(0)
    private var pending: Pair<FamilyMapBounds, Boolean>? = null
    /** What [show] last showed, until the person moves the map: a new [cover] fits it again (iOS: safe-area padding). */
    private var shown: FamilyMapBounds? = null
    /**
     * Pixels at the map's top and bottom that something covers (the Home tab's bar over it and its sheet): what the map
     * shows fits between them.
     */
    var clearTop = 0
        private set
    var clearBottom = 0
        private set

    /** Sets what covers the map's edges; what it last showed fits between them again. */
    fun cover(top: Int, bottom: Int) {
        if (top == clearTop && bottom == clearBottom) return
        clearTop = top; clearBottom = bottom
        shown?.let { show(it, animate = false) }
    }

    /** The person moved the map: a later [cover] leaves it where they put it. */
    internal fun moved() { shown = null }

    /** Where a point is on the map view, in pixels; read in layout or drawing, so a camera move places it again. */
    fun screen(latitude: Double, longitude: Double): Offset? {
        moves.intValue
        val map = map ?: return null
        val point = map.projection.toScreenLocation(LatLng(latitude, longitude))
        return Offset(point.x, point.y)
    }

    /** Shows [bounds]: at once the first time, else moving there. */
    fun show(bounds: FamilyMapBounds, animate: Boolean = true) {
        shown = bounds
        val map = map; val view = view
        if (map == null || view == null || view.width == 0 || view.height == 0) { pending = bounds to animate; return }
        pending = null
        // Covered edges count only while enough of the map is left between them.
        val covered = (clearTop + clearBottom).takeIf { view.height - it >= view.height / 4 } ?: 0
        val top = if (covered > 0) clearTop else 0; val bottom = if (covered > 0) clearBottom else 0
        val padding = (minOf(view.width, view.height - covered) * .12f).roundToInt()
        val update = CameraUpdateFactory.newLatLngBounds(LatLngBounds.from(bounds.north, bounds.east, bounds.south, bounds.west),
            padding, top + padding, padding, bottom + padding)
        if (animate) map.easeCamera(update, 350) else map.moveCamera(update)
    }

    internal fun ready() { pending?.let { (bounds, animate) -> show(bounds, animate) } }
}

/**
 * A map to move and zoom (or, with [interactive] false, a fixed one) with Compose [overlay]s placed on it by
 * [onMap]. [route] is drawn as a line through its points in order, in [routeColor] (forest when null). Without
 * [attribution] the caller shows [MapAttribution] where it stays in view.
 */
@Composable internal fun FamilyLiveMap(state: FamilyMapState, modifier: Modifier = Modifier, interactive: Boolean = true,
    route: List<Pair<Double, Double>> = emptyList(), routeColor: Color? = null, attribution: Boolean = true, overlay: @Composable BoxScope.() -> Unit = {}) {
    val context = LocalContext.current
    val dark = darkMap()
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val view = remember {
        mapLibre(context)
        MapView(context, MapLibreMapOptions.createFromAttributes(context).textureMode(true)
            .attributionEnabled(false).logoEnabled(false).compassEnabled(interactive)).also { it.onCreate(null) }
    }
    // The map once ready; given to whichever state the caller passes now (a screen may make a new state for a new Family).
    var ready by remember { mutableStateOf<MapLibreMap?>(null) }
    val current by rememberUpdatedState(state)
    // Declared first, so it ends after the lifecycle below has paused and stopped the view.
    DisposableEffect(view) { onDispose { view.onDestroy() } }
    DisposableEffect(lifecycle, view) {
        var started = false; var resumed = false
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_START -> if (!started) { view.onStart(); started = true }
                Lifecycle.Event.ON_RESUME -> if (!resumed) { view.onResume(); resumed = true }
                Lifecycle.Event.ON_PAUSE -> if (resumed) { view.onPause(); resumed = false }
                Lifecycle.Event.ON_STOP -> if (started) { view.onStop(); started = false }
                else -> Unit
            }
        }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer); if (resumed) view.onPause(); if (started) view.onStop() }
    }
    LaunchedEffect(view) {
        view.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> current.moves.intValue++; current.ready() }
        view.getMapAsync { map ->
            map.uiSettings.isAttributionEnabled = false
            map.uiSettings.isLogoEnabled = false
            map.uiSettings.isTiltGesturesEnabled = false
            if (!interactive) map.uiSettings.setAllGesturesEnabled(false)
            map.addOnCameraMoveListener { current.moves.intValue++ }
            map.addOnCameraMoveStartedListener { reason -> if (reason == MapLibreMap.OnCameraMoveStartedListener.REASON_API_GESTURE) current.moved() }
            map.addOnCameraIdleListener { current.moves.intValue++ }
            ready = map
        }
    }
    DisposableEffect(state, view, ready) {
        state.view = view; state.map = ready; state.ready()
        onDispose { if (state.view === view) { state.map = null; state.view = null } }
    }
    LaunchedEffect(ready, dark) { ready?.setStyle(Style.Builder().fromUri(familyMapStyle(dark))) }
    val forest = LocalImpoColors.current.forest
    Box(modifier.clipToBounds()) {
        AndroidView({ view }, Modifier.fillMaxSize())
        if (route.size > 1) Canvas(Modifier.fillMaxSize()) {
            val points = route.mapNotNull { (latitude, longitude) -> state.screen(latitude, longitude) }
            if (points.size > 1) drawPath(Path().apply { moveTo(points[0].x, points[0].y); points.drop(1).forEach { lineTo(it.x, it.y) } },
                routeColor ?: forest, style = Stroke((if (routeColor != null) 5 else 4).dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
        }
        overlay()
        if (attribution) MapAttribution(Modifier.align(Alignment.BottomStart))
    }
}

/** Places this element on a live map: its bottom centre (or, with [anchorY] .5, its centre) on the point. */
internal fun Modifier.onMap(state: FamilyMapState, latitude: Double, longitude: Double, anchorY: Float = 1f): Modifier = layout { measurable, _ ->
    val placeable = measurable.measure(Constraints())
    layout(placeable.width, placeable.height) {
        val at = state.screen(latitude, longitude)
        if (at != null) placeable.place((at.x - placeable.width / 2f).roundToInt(), (at.y - placeable.height * anchorY).roundToInt())
    }
}

/** Places this element at [at] (pixels from the map's top left): its bottom centre, or its centre with [anchorY] .5. */
internal fun Modifier.atPoint(at: Offset, anchorY: Float = 1f): Modifier = layout { measurable, _ ->
    val placeable = measurable.measure(Constraints())
    layout(placeable.width, placeable.height) { placeable.place((at.x - placeable.width / 2f).roundToInt(), (at.y - placeable.height * anchorY).roundToInt()) }
}

/**
 * Accuracy rings on a live map: points measured roughly (more than 25 m) show how far off they may be, each in its
 * member's tone from [tones] (same order as [points]) or forest.
 */
@Composable internal fun AccuracyRings(state: FamilyMapState, points: List<Triple<Double, Double, Double>>, tones: List<Color> = emptyList()) {
    val forest = LocalImpoColors.current.forest.copy(alpha = .12f)
    Canvas(Modifier.fillMaxSize()) {
        for ((index, point) in points.withIndex()) {
            val (latitude, longitude, accuracy) = point
            if (accuracy <= 25) continue
            val center = state.screen(latitude, longitude) ?: continue
            val edge = state.screen(latitude + accuracy / 111_195.0, longitude) ?: continue
            drawCircle(tones.getOrNull(index)?.copy(alpha = .14f) ?: forest, hypot(edge.x - center.x, edge.y - center.y), center)
        }
    }
}

/** The tile and data credit, always in view; it opens OpenStreetMap's copyright page. */
@Composable internal fun MapAttribution(modifier: Modifier = Modifier) {
    val uri = LocalUriHandler.current
    val colors = LocalImpoColors.current
    Text(FamilyMapAttribution, fontSize = 9.sp, lineHeight = 11.sp, color = colors.ink.copy(alpha = .8f), maxLines = 1,
        modifier = modifier.padding(4.dp).clip(RoundedCornerShape(4.dp)).background(colors.paper.copy(alpha = .78f))
            .clickable(role = Role.Button, onClickLabel = stringResource(R.string.group_map_openstreetmap_copyright)) { uri.openUri(AttributionLink) }
            .padding(horizontal = 4.dp, vertical = 1.dp))
}

private sealed interface Snapshot {
    data object Loading : Snapshot
    data class Ready(val bitmap: Bitmap) : Snapshot
    data object Failed : Snapshot
}

/** Map pictures made this run, by camera, size and look. */
private val snapshots = object : LruCache<String, Bitmap>(24 * 1024 * 1024) { override fun sizeOf(key: String, value: Bitmap) = value.allocationByteCount }

private suspend fun snapshot(context: Context, camera: ai.impo.client.FamilyMapCamera, width: Int, height: Int, pixelRatio: Float, dark: Boolean): Bitmap {
    val key = "$camera|$width|$height|$pixelRatio|$dark"
    snapshots.get(key)?.let { return it }
    mapLibre(context)
    val bitmap = suspendCancellableCoroutine { done ->
        val options = MapSnapshotter.Options(width, height).withPixelRatio(pixelRatio).withLogo(false).withAttribution(false)
            .withStyleBuilder(Style.Builder().fromUri(familyMapStyle(dark)))
            .withCameraPosition(CameraPosition.Builder().target(LatLng(camera.latitude, camera.longitude)).zoom(camera.zoom).build())
        val snapshotter = MapSnapshotter(context.applicationContext, options)
        snapshotter.start({ shot -> if (done.isActive) done.resume(shot.bitmap) },
            { error -> if (done.isActive) done.resumeWithException(IllegalStateException(error)) })
        done.invokeOnCancellation { snapshotter.cancel() }
    }
    snapshots.put(key, bitmap)
    return bitmap
}

/**
 * A map that does not move (a reply's route, the photos' places): a picture of [bounds] with [overlay]s placed by the
 * `project` it is given (pixels from the top left). [onTap] makes the whole picture one button.
 */
@Composable internal fun FamilyStaticMap(bounds: FamilyMapBounds, modifier: Modifier = Modifier, padding: Dp = 28.dp,
    onTap: (() -> Unit)? = null, tapLabel: String? = null, overlay: @Composable BoxScope.(project: (Double, Double) -> Offset) -> Unit = {}) {
    val context = LocalContext.current
    val dark = darkMap()
    val density = LocalDensity.current
    val colors = LocalImpoColors.current
    BoxWithConstraints(modifier.clipToBounds().background(colors.sage)) {
        val width = maxWidth.value.roundToInt().coerceAtLeast(1); val height = maxHeight.value.roundToInt().coerceAtLeast(1)
        val camera = remember(bounds, width, height) { FamilyMercator.camera(bounds, width.toDouble(), height.toDouble(), padding.value.toDouble(), maxZoom = 16.0) }
        val shot by produceState<Snapshot>(Snapshot.Loading, camera, width, height, dark) {
            value = try { Snapshot.Ready(snapshot(context, camera, width, height, density.density, dark)) }
                catch (error: kotlinx.coroutines.CancellationException) { throw error } catch (_: Exception) { Snapshot.Failed }
        }
        val project = remember(camera, width, height, density) { { latitude: Double, longitude: Double ->
            val (x, y) = FamilyMercator.project(latitude, longitude, camera, width.toDouble(), height.toDouble())
            Offset((x * density.density).toFloat(), (y * density.density).toFloat())
        } }
        when (val current = shot) {
            is Snapshot.Ready -> Image(current.bitmap.asImageBitmap(), null, Modifier.fillMaxSize(), contentScale = ContentScale.FillBounds)
            Snapshot.Loading -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { ImpoLoadingIndicator(Modifier.size(24.dp), stringResource(R.string.group_map_loading_map)) }
            Snapshot.Failed -> Unit
        }
        if (onTap != null) Box(Modifier.fillMaxSize().clickable(role = Role.Button, onClickLabel = tapLabel, onClick = onTap))
        overlay(project)
        MapAttribution(Modifier.align(Alignment.BottomStart))
    }
}

/** A member on a map: their initials in a forest ring with a point under it (iOS MemberPin). */
@Composable internal fun MemberPin(name: String, imageUrl: String?, modifier: Modifier = Modifier, size: Dp = 40.dp) {
    val colors = LocalImpoColors.current
    Column(modifier.clearAndSetSemantics { }, horizontalAlignment = Alignment.CenterHorizontally) {
        Box(Modifier.shadow(3.dp, CircleShape).clip(CircleShape).background(colors.forest).padding(if (size > 32.dp) 3.dp else 2.dp)) { PersonAvatar(name, imageUrl, size) }
        Canvas(Modifier.size(if (size > 32.dp) 12.dp else 10.dp, if (size > 32.dp) 8.dp else 7.dp)) {
            drawPath(Path().apply { moveTo(0f, 0f); lineTo(this@Canvas.size.width, 0f); lineTo(this@Canvas.size.width / 2, this@Canvas.size.height); close() }, colors.forest)
        }
    }
}

/** The start of a route: a white dot in a forest ring. */
@Composable internal fun RouteStart(modifier: Modifier = Modifier) {
    val colors = LocalImpoColors.current
    Box(modifier.size(14.dp).clip(CircleShape).background(Color.White).border(3.dp, colors.forest, CircleShape).clearAndSetSemantics { })
}

/** A title with the space it belongs to under it (iOS TopBar `space`): outside Main Chat the app only names the Family. */
@Composable internal fun PlacesHeader(title: String, space: String?, back: (() -> Unit)? = null) {
    val colors = LocalImpoColors.current
    Box(Modifier.fillMaxWidth().heightIn(min = 60.dp).padding(horizontal = 18.dp), contentAlignment = Alignment.Center) {
        Column(Modifier.padding(horizontal = 56.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Text(title, style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold), color = colors.ink,
                textAlign = TextAlign.Center, modifier = Modifier.semantics { heading() })
            if (!space.isNullOrBlank()) Text(space, style = MaterialTheme.typography.labelMedium, color = colors.muted,
                textAlign = TextAlign.Center, modifier = Modifier.semantics { contentDescription = appString(R.string.group_map_in_1_s, space) })
        }
        if (back != null) GlassCircleButton(ImpoIcons.ArrowLeft, stringResource(R.string.common_back), back, Modifier.align(Alignment.CenterStart))
    }
}

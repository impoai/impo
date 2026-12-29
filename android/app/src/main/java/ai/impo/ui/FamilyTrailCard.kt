package ai.impo.ui

import ai.impo.appString
import ai.impo.displayName
import ai.impo.text
import ai.impo.span
import ai.impo.summary
import ai.impo.label
import androidx.compose.ui.res.stringResource
import ai.impo.R
import ai.impo.client.FamilyGeo
import ai.impo.client.FamilyReplyPiece
import ai.impo.client.FamilyTrail
import ai.impo.client.FamilyTrailLink
import ai.impo.client.FamilyTrailStops
import ai.impo.client.familyReplyPieces
import ai.impo.data.FamilyPlaces
import ai.impo.data.FamilyPlacesSource
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties

/**
 * A reply's Markdown with its Family links (contracts/reply-parts.md, Trail links and Family photo links): a link alone
 * on its line is drawn as a route or as the photos, in reading order; [text] draws each piece of text between them.
 * Copy, share and read aloud keep each label (the message's readable text), so nothing changes there.
 */
@Composable internal fun FamilyReplyText(markdown: String, menu: Pair<String, ResponseMessageActions>? = null, messageId: String? = null, text: @Composable (String) -> Unit) {
    val pieces = remember(markdown) { familyReplyPieces(markdown) }
    pieces.forEachIndexed { index, piece ->
        when (piece) {
            is FamilyReplyPiece.Text -> text(piece.markdown)
            is FamilyReplyPiece.Map -> key("map-$index", messageId, piece.places) {
                ReplyMapCard(piece.places, if (messageId != null) menu?.second?.replyMap else null)
            }
            is FamilyReplyPiece.Trail -> key("trail-$index") { FamilyTrailCard(piece.label, piece.link) }
            is FamilyReplyPiece.Photos -> key("photos-$index") { FamilyPhotosCard(piece.label, piece.link) }
            is FamilyReplyPiece.Sticker -> key("sticker-$index") { StickerReply(piece.label, piece.id, Modifier.testTag("reply.sticker.${piece.id}"), menu) }
            is FamilyReplyPiece.Game -> key("game-$index") { ai.impo.minigames.MiniGameLinkCard(piece.label, piece.id, piece.version, menu) }
        }
    }
}

/** What a reply card read: still reading (also while the app has no Family places yet), the answer, or a failure. */
internal sealed interface PlacesLoad<out T> {
    data object Loading : PlacesLoad<Nothing>
    data class Loaded<T>(val value: T) : PlacesLoad<T>
    data object Failed : PlacesLoad<Nothing>
}

/** Reads [read] with the open Family's places once per source and [key]. */
@Composable internal fun <T> rememberPlacesLoad(key: Any, read: suspend (FamilyPlacesSource) -> T): Pair<PlacesLoad<T>, FamilyPlacesSource?> {
    val source by FamilyPlaces.current.collectAsState()
    val reader by rememberUpdatedState(read)
    val load by produceState<PlacesLoad<T>>(PlacesLoad.Loading, source?.scope, key) {
        val current = source ?: return@produceState
        value = try { PlacesLoad.Loaded(reader(current)) }
            catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled } catch (_: Exception) { PlacesLoad.Failed }
    }
    return load to source
}

@Composable internal fun PlacesNote(text: String, modifier: Modifier = Modifier) {
    Text(text, style = MaterialTheme.typography.bodySmall, color = Muted, modifier = modifier)
}

/**
 * A trail link drawn as a route (contracts/reply-parts.md, Trail links; iOS FamilyTrailCard): the viewer reads the
 * member's points with their own access, and the card draws a line through them with the start and the end, under the
 * link's label. Tapping the map opens it large with the places in order.
 */
@Composable internal fun FamilyTrailCard(label: String, link: FamilyTrailLink) {
    val (load, _) = rememberPlacesLoad(link) { it.trail(link) }
    var expanded by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth().padding(vertical = 8.dp).testTag("reply.trail"), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(label, style = MaterialTheme.typography.titleMedium, color = Ink)
        when (load) {
            PlacesLoad.Loading -> Box(Modifier.fillMaxWidth().height(220.dp).clip(RoundedCornerShape(14.dp)).background(Sage), contentAlignment = Alignment.Center) {
                ImpoLoadingIndicator(Modifier.size(28.dp), stringResource(R.string.group_trail_loading_the_route))
            }
            PlacesLoad.Failed -> PlacesNote(stringResource(R.string.group_trail_couldnt_load_this_route))
            is PlacesLoad.Loaded -> {
                val trail = load.value
                when {
                    !trail.sharing -> PlacesNote(stringResource(R.string.group_trail_1_s_doesnt_share_their, trail.person.displayName))
                    trail.points.isEmpty() -> PlacesNote(stringResource(R.string.group_trail_no_places_were_reported_in))
                    else -> {
                        // The small map does not move (the reply scrolls); tapping it opens it large.
                        TrailStaticMap(trail, Modifier.fillMaxWidth().height(220.dp).clip(RoundedCornerShape(14.dp)).testTag("reply.trail.open")) { expanded = true }
                        Text(FamilyTrailStops.summary(trail), style = MaterialTheme.typography.labelMedium, color = Muted)
                    }
                }
            }
        }
    }
    val trail = (load as? PlacesLoad.Loaded)?.value
    if (expanded && trail != null) FamilyTrailSheet(label, trail) { expanded = false }
}

/** The route as a picture: a line through the points in order, the start as a ring and the end as the member's pin. */
@Composable private fun TrailStaticMap(trail: FamilyTrail, modifier: Modifier, onTap: () -> Unit) {
    val points = trail.points.map { it.latitude to it.longitude }
    val bounds = remember(trail) { FamilyGeo.fit(points) } ?: return
    val forest = Forest
    FamilyStaticMap(bounds, modifier, onTap = onTap, tapLabel = stringResource(R.string.group_trail_open_the_route_on_a)) { project ->
        val screen = points.map { (latitude, longitude) -> project(latitude, longitude) }
        Canvas(Modifier.fillMaxSize()) {
            if (screen.size > 1) drawPath(Path().apply { moveTo(screen[0].x, screen[0].y); screen.drop(1).forEach { lineTo(it.x, it.y) } },
                forest, style = Stroke(4.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
        }
        if (screen.size > 1) RouteStart(Modifier.atPoint(screen.first(), anchorY = .5f))
        MemberPin(trail.person.displayName, trail.person.imageUrl, Modifier.atPoint(screen.last()), 30.dp)
    }
}

/** The route large (iOS FamilyTrailSheet): the map to move and zoom, and the places in order with their times. */
@Composable internal fun FamilyTrailSheet(label: String, trail: FamilyTrail, close: () -> Unit) {
    Dialog(onDismissRequest = close, properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        Surface(Modifier.fillMaxSize().testTag("reply.trail.sheet"), color = Paper) {
            Column(Modifier.fillMaxSize().safeDrawingPadding()) {
                PlacesHeader(stringResource(R.string.group_trail_route), null, back = close)
                val mapState = remember { FamilyMapState() }
                val points = trail.points.map { it.latitude to it.longitude }
                LaunchedEffect(mapState) { FamilyGeo.fit(points)?.let { mapState.show(it, animate = false) } }
                FamilyLiveMap(mapState, Modifier.weight(1f).fillMaxWidth(), route = points) {
                    if (points.size > 1) RouteStart(Modifier.onMap(mapState, points.first().first, points.first().second, anchorY = .5f))
                    points.lastOrNull()?.let { (latitude, longitude) -> MemberPin(trail.person.displayName, trail.person.imageUrl, Modifier.onMap(mapState, latitude, longitude), 30.dp) }
                }
                Column(Modifier.fillMaxWidth().heightIn(max = 280.dp).verticalScroll(rememberScrollState()).padding(20.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(label, style = MaterialTheme.typography.titleLarge, color = Ink)
                    FamilyTrailStops.stops(trail).forEach { stop ->
                        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            Text(FamilyTrailStops.span(stop.start, stop.end), style = MaterialTheme.typography.labelMedium, color = Muted, modifier = Modifier.widthIn(min = 120.dp))
                            Text(stop.place ?: appString(R.string.family_location_text_unknown_place), style = MaterialTheme.typography.bodySmall, color = Ink)
                        }
                    }
                }
            }
        }
    }
}

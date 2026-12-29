package ai.impo.ui

import ai.impo.appString
import ai.impo.displayName
import ai.impo.title
import ai.impo.detail
import ai.impo.text
import ai.impo.span
import ai.impo.label
import ai.impo.R
import ai.impo.client.FamilyDayPlace
import ai.impo.FamilyMapText
import ai.impo.client.FamilyPerson
import ai.impo.FamilyText
import ai.impo.client.personInitials
import ai.impo.data.FaceCache
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.time.Instant

/** A member's face: their picture, or their initials on their colour, in a rounded square (iOS FamilyMemberFace). */
@Composable internal fun FamilyMemberFace(person: FamilyPerson, tone: Color, size: Dp = 56.dp, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val revision by FaceCache.revision.collectAsState()
    LaunchedEffect(person.imageUrl) { person.imageUrl?.let { FaceCache.load(context.applicationContext, it) } }
    val face = revision.let { FaceCache.face(person.imageUrl) }
    val shape = RoundedCornerShape(size * .3f)
    Box(modifier.size(size).clip(shape).background(tone).clearAndSetSemantics { }, contentAlignment = Alignment.Center) {
        if (face != null) Image(face.asImageBitmap(), null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
        else Text(remember(person.displayName) { personInitials(person.displayName) }, color = LocalImpoColors.current.onForest, fontSize = (size.value * .38f).sp,
            lineHeight = (size.value * .38f).sp, fontWeight = FontWeight.SemiBold, maxLines = 1,
            style = androidx.compose.ui.text.TextStyle(platformStyle = androidx.compose.ui.text.PlatformTextStyle(includeFontPadding = false)))
    }
}

/**
 * A member on the map: their face in a bubble of their colour with a point under it (iOS FamilyMemberPin). The chosen
 * one is larger, and [callout] (how long they have been there) stands beside it without moving the pin's point.
 */
@Composable internal fun FamilyMemberPin(person: FamilyPerson, tone: Color, selected: Boolean, callout: String?, onClick: () -> Unit, modifier: Modifier = Modifier) {
    val colors = LocalImpoColors.current
    // iOS: a spring with a response of 0.3 s and damping 0.7.
    val scale by animateFloatAsState(if (selected) 1.12f else 1f, spring(dampingRatio = .7f, stiffness = 438f), label = "pin")
    val bubble = RoundedCornerShape(17.dp)
    Layout(content = {
        Column(Modifier.clickable(role = Role.Button, onClick = onClick)
            .semantics(mergeDescendants = true) { contentDescription = if (person.self) appString(R.string.common_you) else person.displayName }.testTag("familyMap.pin"),
            horizontalAlignment = Alignment.CenterHorizontally) {
            Box(Modifier.shadow(4.dp, bubble, ambientColor = Color.Black.copy(alpha = .25f), spotColor = Color.Black.copy(alpha = .25f))
                .background(tone, bubble).border(2.dp, Color.White.copy(alpha = .95f), bubble).padding(3.dp)) {
                FamilyMemberFace(person, tone, 44.dp)
            }
            Canvas(Modifier.offset(y = (-1).dp).size(14.dp, 9.dp)) {
                drawPath(Path().apply { moveTo(0f, 0f); lineTo(size.width, 0f); lineTo(size.width / 2, size.height); close() }, tone)
            }
        }
        if (callout != null) Row(Modifier.shadow(6.dp, RoundedCornerShape(12.dp), ambientColor = colors.floatShadow, spotColor = colors.floatShadow)
            .background(colors.raisedPaper, RoundedCornerShape(12.dp)).padding(horizontal = 10.dp, vertical = 6.dp).testTag("familyMap.pin.callout"),
            horizontalArrangement = Arrangement.spacedBy(5.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(ImpoIcons.MapPin, null, Modifier.size(14.dp), tint = tone)
            Text(callout, style = MaterialTheme.typography.labelMedium, color = colors.ink, maxLines = 1)
        }
    }, modifier.graphicsLayer { scaleX = scale; scaleY = scale; transformOrigin = TransformOrigin(.5f, 1f) }) { measurables, _ ->
        // The pin's size is the bubble and its point only, so the point stays on the member's place.
        val pin = measurables[0].measure(Constraints())
        val label = measurables.getOrNull(1)?.measure(Constraints())
        layout(pin.width, pin.height) {
            pin.place(0, 0)
            label?.place(46.dp.roundToPx(), (-18).dp.roundToPx())
        }
    }
}

/** A card of the sheet (iOS FamilyMapCard): raised paper with a hairline. */
@Composable internal fun FamilyHomeCard(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    Surface(modifier.fillMaxWidth(), shape = RoundedCornerShape(28.dp), color = LocalImpoColors.current.card,
        border = androidx.compose.foundation.BorderStroke(1.dp, LocalImpoColors.current.glassEdge)) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp), content = content)
    }
}

@Composable internal fun FamilyHomeSectionTitle(text: String) {
    Text(text, style = MaterialTheme.typography.titleLarge, color = Ink, modifier = Modifier.padding(start = 4.dp).semantics { heading() })
}

/** The icon square on the left of a gadget or place row, the size of a member's face. */
@Composable internal fun FamilyHomeTile(icon: ImageVector) {
    val colors = LocalImpoColors.current
    Box(Modifier.size(56.dp).clip(RoundedCornerShape(17.dp)).background(colors.sage).clearAndSetSemantics { }, contentAlignment = Alignment.Center) {
        Icon(icon, null, Modifier.size(22.dp), tint = colors.iconStrong)
    }
}

/** An empty card: a mark, what will show here and how it gets here. */
@Composable internal fun FamilyHomeEmpty(icon: ImageVector, title: String, detail: String) {
    val colors = LocalImpoColors.current
    Column(Modifier.fillMaxWidth().padding(vertical = 8.dp).semantics(mergeDescendants = true) { }, horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Box(Modifier.padding(bottom = 4.dp).size(64.dp).clip(CircleShape).background(colors.accentMuted), contentAlignment = Alignment.Center) {
            Icon(icon, null, Modifier.size(28.dp), tint = colors.forest)
        }
        Text(title, style = MaterialTheme.typography.titleMedium, color = colors.ink, textAlign = TextAlign.Center)
        Text(detail, style = MaterialTheme.typography.bodySmall, color = colors.muted, textAlign = TextAlign.Center)
    }
}

/** A row of the sheet's cards: a face or tile, a title and up to two lines under it, then [end]. */
@Composable internal fun FamilyHomeRow(title: String, lines: List<String>, lead: @Composable () -> Unit, modifier: Modifier = Modifier,
    titleStyle: androidx.compose.ui.text.TextStyle = MaterialTheme.typography.titleMedium, lineLimit: Int = 1, end: @Composable RowScope.() -> Unit = {}) {
    Row(modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
        lead()
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(title, style = titleStyle, color = Ink, maxLines = 1, overflow = TextOverflow.Ellipsis)
            lines.forEach { Text(it, style = MaterialTheme.typography.bodySmall, color = Muted, maxLines = lineLimit, overflow = TextOverflow.Ellipsis) }
        }
        end()
    }
}

@Composable internal fun FamilyShareLocationSwitch(sharing: Boolean, saving: Boolean, onChange: (Boolean) -> Unit) {
    SettingsToggle(FamilyText.shareLocation, FamilyText.locationSharingDetail(sharing), sharing,
        "family.shareLocation", enabled = !saving, change = onChange)
}

/** One stay in a member's day: a dot on a line in their colour, the place and when (iOS FamilyMapStopRow). */
@Composable internal fun FamilyStopRow(stop: FamilyDayPlace.Stop, tone: Color, first: Boolean, last: Boolean, now: Instant) {
    val colors = LocalImpoColors.current
    Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min).semantics(mergeDescendants = true) { }.testTag("familyMap.stop"),
        horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Column(Modifier.width(12.dp).fillMaxHeight(), horizontalAlignment = Alignment.CenterHorizontally) {
            Box(Modifier.size(2.dp, 6.dp).background(if (first) Color.Transparent else tone.copy(alpha = .35f)))
            Canvas(Modifier.size(12.dp)) {
                drawCircle(if (first) tone else colors.raisedPaper)
                drawCircle(tone, radius = size.minDimension / 2 - 1.25.dp.toPx(), style = Stroke(2.5.dp.toPx()))
            }
            Box(Modifier.width(2.dp).weight(1f).background(if (last) Color.Transparent else tone.copy(alpha = .35f)))
        }
        Column(Modifier.weight(1f).padding(bottom = if (last) 0.dp else 12.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(stop.place ?: appString(R.string.family_location_text_unknown_place), style = MaterialTheme.typography.titleMedium, color = colors.ink)
            Text(FamilyMapText.span(stop.start, stop.end, now).replaceFirstChar { it.uppercase() }, style = MaterialTheme.typography.bodySmall, color = colors.muted)
        }
    }
}

/**
 * A glass capsule over the map (iOS instantGlass with a 22 pt radius): the Family pill and Ask Impo. [label] replaces
 * what TalkBack reads from its content.
 */
@Composable internal fun GlassCapsule(onClick: () -> Unit, modifier: Modifier = Modifier, label: String? = null, start: Dp = 16.dp,
    content: @Composable RowScope.() -> Unit) {
    val colors = LocalImpoColors.current
    val shape = RoundedCornerShape(22.dp)
    Row(modifier.heightIn(min = 44.dp).impoGlass(colors, shape).clip(shape).clickable(role = Role.Button, onClick = onClick)
        .then(if (label != null) Modifier.clearAndSetSemantics { contentDescription = label } else Modifier).padding(start = start, end = 16.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp), content = content)
}

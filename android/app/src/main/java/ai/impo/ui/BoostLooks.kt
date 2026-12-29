package ai.impo.ui

import ai.impo.R
import ai.impo.appString
import ai.impo.client.SwitchPicture
import ai.impo.data.AppState
import android.content.Context
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.InlineTextContent
import androidx.compose.foundation.text.appendInlineContent
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathMeasure
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.addOutline
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.Placeholder
import androidx.compose.ui.text.PlaceholderVerticalAlign
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.security.MessageDigest

private val BoostRingGap = 2.dp
private val BoostRingWidth = 2.dp
private const val BOOST_MOMENT_MS = 600

internal fun boostedLabel(name: String, boosted: Boolean?): String = if (boosted == true) appString(R.string.boost_picture_label, name) else name

internal fun groupPictureShape(state: AppState, ownerId: String): Shape =
    when (val picture = state.groupPicture(ownerId)) {
        is SwitchPicture.Sticker -> RoundedCornerShape(25)
        is SwitchPicture.Faces -> if (picture.people.size > 1) RoundedCornerShape(20) else CircleShape
        else -> CircleShape
    }

@Composable internal fun BoostedPicture(boosted: Boolean, size: Dp, shape: Shape, modifier: Modifier = Modifier, background: Color = LocalImpoColors.current.paper,
    moment: Int = 0, picture: @Composable () -> Unit) {
    val colors = LocalImpoColors.current
    val motion = motionEnabled()
    val ring = remember { Animatable(if (boosted) 1f else 0f) }
    val pop = remember { Animatable(if (boosted) 1f else 0f) }
    LaunchedEffect(boosted, moment) {
        if (!boosted) { ring.snapTo(0f); pop.snapTo(0f); return@LaunchedEffect }
        if (moment > 0 && motion) {
            ring.snapTo(0f); pop.snapTo(0f)
            launch { ring.animateTo(1f, tween(BOOST_MOMENT_MS, easing = FastOutSlowInEasing)) }
            delay(BOOST_MOMENT_MS / 3L)
            pop.animateTo(1f, spring(dampingRatio = .45f, stiffness = Spring.StiffnessMediumLow))
        } else { ring.snapTo(1f); pop.snapTo(1f) }
    }
    val badge = if (shape == CircleShape) (size * .34f).coerceIn(14.dp, 22.dp) else (size * .28f).coerceIn(12.dp, 18.dp)
    val corner = if (shape == CircleShape) BoostRingGap + 1.dp else badge / 2 + 1.dp
    Box(modifier.size(size).drawWithContent {
        drawContent()
        val progress = ring.value
        if (progress <= 0f) return@drawWithContent
        val inset = (BoostRingGap + BoostRingWidth / 2).toPx()
        val ringSize = Size(this.size.width + inset * 2, this.size.height + inset * 2)
        val path = Path().apply { addOutline(shape.createOutline(ringSize, layoutDirection, this@drawWithContent)) }
        val drawn = if (progress >= 1f) path else Path().also { part ->
            val measure = PathMeasure().apply { setPath(path, false) }
            measure.getSegment(0f, measure.length * progress, part, true)
        }
        translate(-inset, -inset) { drawPath(drawn, colors.forest, style = Stroke(BoostRingWidth.toPx())) }
    }.testTag(if (boosted) "boost.picture.on" else "boost.picture.off"), contentAlignment = Alignment.Center) {
        picture()
        if (pop.value > 0f) Box(Modifier.align(Alignment.BottomEnd).offset(corner, corner)
            .graphicsLayer { scaleX = pop.value; scaleY = pop.value }
            .size(badge + 3.dp).background(background, CircleShape).padding(1.5.dp).background(colors.forest, CircleShape)
            .clearAndSetSemantics { }.testTag("boost.picture.badge"), contentAlignment = Alignment.Center) {
            Icon(ImpoIcons.ZapFill, null, Modifier.size(badge * .6f), tint = colors.onForest)
        }
    }
}

@Composable internal fun GroupSpacePicture(state: AppState, ownerId: String, size: Dp = 48.dp, modifier: Modifier = Modifier,
    background: Color = LocalImpoColors.current.paper, moment: Int = 0, boosted: Boolean? = state.groupBoostedNow(ownerId)) {
    BoostedPicture(boosted == true, size, groupPictureShape(state, ownerId), modifier, background, moment) { GroupListPicture(state, ownerId, size) }
}

@Composable internal fun BoostStatePill(boosted: Boolean, count: Int?, modifier: Modifier = Modifier, open: (() -> Unit)? = null) {
    val colors = LocalImpoColors.current
    val label = if (boosted) count?.takeIf { it > 0 }?.let { appString(R.string.boost_boosted_count, it) } ?: boostWord(true) else boostWord(false)
    val tap = open?.let { Modifier.clickable(role = Role.Button, onClick = it) } ?: Modifier
    Box(modifier.heightIn(min = 32.dp).then(tap).testTag(if (boosted) "boost.pill.on" else "boost.pill.off"), contentAlignment = Alignment.CenterStart) {
        Row((if (boosted) Modifier.background(colors.forest, CircleShape) else Modifier.border(1.dp, colors.border, CircleShape))
            .padding(horizontal = 10.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            if (boosted) Icon(ImpoIcons.ZapFill, null, Modifier.size(13.dp), tint = colors.onForest)
            Text(label, style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold), color = if (boosted) colors.onForest else Muted, maxLines = 1)
        }
    }
}

private val ZAP_MARK = Char(0xFFFC).toString()
private const val ZAP_INLINE = "zap"

internal fun boostLookText(word: String): AnnotatedString {
    val (before, after) = appString(R.string.boost_line_look, ZAP_MARK).split(ZAP_MARK, limit = 2).let { it[0] to it.getOrElse(1) { "" } }
    return buildAnnotatedString {
        append(before)
        appendInlineContent(ZAP_INLINE, word)
        append(after)
    }
}

@Composable internal fun BoostLines(modifier: Modifier = Modifier) {
    val colors = LocalImpoColors.current
    val style = MaterialTheme.typography.bodyMedium
    val zap = mapOf(ZAP_INLINE to InlineTextContent(Placeholder(1.em, 1.em, PlaceholderVerticalAlign.TextCenter)) {
        Icon(ImpoIcons.ZapFill, null, Modifier.fillMaxSize(), tint = colors.forest)
    })
    val lines = listOf(ImpoIcons.Sparkles to AnnotatedString(appString(R.string.boost_line_pro)),
        ImpoIcons.Users to AnnotatedString(appString(R.string.boost_line_members)), ImpoIcons.Eye to boostLookText(appString(R.string.boost_name)))
    Column(modifier.testTag("boost.lines"), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        lines.forEach { (icon, text) ->
            Row(verticalAlignment = Alignment.Top, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Icon(icon, null, Modifier.padding(top = 2.dp).size(16.dp), tint = Muted)
                Text(text, style = style, color = Ink, inlineContent = zap)
            }
        }
    }
}

internal object BoostIntroPrefs {
    fun seen(context: Context, accountId: String): Boolean = prefs(context).getBoolean(key(accountId), false)
    fun markSeen(context: Context, accountId: String) { prefs(context).edit().putBoolean(key(accountId), true).apply() }
    private fun key(accountId: String) = "introSeen." + MessageDigest.getInstance("SHA-256").digest(accountId.toByteArray()).joinToString("") { "%02x".format(it) }.take(32)
    private fun prefs(context: Context) = context.applicationContext.getSharedPreferences("impo.boost", Context.MODE_PRIVATE)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable internal fun BoostIntro(state: AppState, openBoost: () -> Unit) {
    val context = LocalContext.current
    val accountId = state.account?.id ?: return
    val ownerId = state.activeFamily?.ownerId ?: return
    if (!LocalTabVisible.current) return
    var showing by rememberSaveable(accountId) { mutableStateOf(false) }
    LaunchedEffect(accountId) {
        if (!BoostIntroPrefs.seen(context, accountId)) {
            BoostIntroPrefs.markSeen(context, accountId)
            showing = true
        }
    }
    if (!showing) return
    val sheet = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val scope = rememberCoroutineScope()
    fun close(then: () -> Unit = {}) {
        scope.launch { sheet.hide() }.invokeOnCompletion { showing = false; then() }
    }
    ModalBottomSheet(onDismissRequest = { showing = false }, sheetState = sheet, containerColor = Paper, contentColor = Ink,
        modifier = Modifier.testTag("boost.intro")) {
        Column(Modifier.fillMaxWidth().verticalScroll(androidx.compose.foundation.rememberScrollState()).navigationBarsPadding()
            .padding(start = 24.dp, end = 24.dp, bottom = 20.dp), verticalArrangement = Arrangement.spacedBy(16.dp),
            horizontalAlignment = Alignment.CenterHorizontally) {
            GroupSpacePicture(state, ownerId, 64.dp, Modifier.padding(4.dp).clearAndSetSemantics { }, background = Paper, boosted = true)
            Text(appString(R.string.boost_benefit_title), style = MaterialTheme.typography.headlineSmall, color = Ink, textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                modifier = Modifier.semantics { heading() })
            BoostLines()
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                PrimaryCapsule(appString(R.string.group_agent_intro_got_it), { close() }, Modifier.testTag("boost.intro.gotIt"))
                SecondaryCapsule(appString(R.string.boost_intro_open), { close(openBoost) }, Modifier.testTag("boost.intro.open"))
            }
        }
    }
}

package ai.impo.ui

import ai.impo.OwnerSwitchText
import ai.impo.R
import ai.impo.appString
import ai.impo.client.UnreadMark
import ai.impo.data.AppState
import ai.impo.data.AppViewModel
import ai.impo.nativebridge.EchoRecordingState
import ai.impo.unreadDescription
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.Image
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

internal class RewindNotice(val text: String, val start: (() -> Unit)?, val dismiss: () -> Unit)

internal object RewindNoticeRules {
    fun restarts(notice: String, recording: EchoRecordingState): Boolean =
        !recording.isActive && !recording.isStarting && notice.startsWith(appString(R.string.rewind_session_rewind_stopped_because_android_closed))
}

@Composable internal fun RewindNoticeCard(notice: RewindNotice?, modifier: Modifier = Modifier) {
    var last by remember { mutableStateOf(notice) }
    if (notice != null) last = notice
    AnimatedVisibility(notice != null, modifier.fillMaxWidth(), enter = slideInVertically { it } + fadeIn(), exit = slideOutVertically { it } + fadeOut()) {
        val shown = notice ?: last ?: return@AnimatedVisibility
        val colors = LocalImpoColors.current
        val shape = RoundedCornerShape(22.dp)
        Row(Modifier.fillMaxWidth().shadow(16.dp, shape, ambientColor = Color.Black.copy(alpha = .12f), spotColor = Color.Black.copy(alpha = .12f))
            .background(colors.card, shape).border(1.dp, colors.border, shape)
            .semantics { liveRegion = LiveRegionMode.Polite }.testTag("rewind.notice").padding(start = 12.dp),
            verticalAlignment = Alignment.Top, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Box(Modifier.padding(top = 8.dp)) { RewindMark(30.dp) }
            Column(Modifier.weight(1f).padding(vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(shown.text, style = MaterialTheme.typography.bodyMedium, color = Ink)
                shown.start?.let { start ->
                    Box(Modifier.heightIn(min = 34.dp).clip(CircleShape).background(colors.forest).clickable(role = Role.Button, onClick = start)
                        .padding(horizontal = 12.dp).testTag("rewind.notice.start"), contentAlignment = Alignment.Center) {
                        Text(stringResource(R.string.rewind_start_rewind), style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                            color = colors.onForest)
                    }
                }
            }
            IconButton(shown.dismiss, Modifier.size(44.dp).testTag("rewind.notice.dismiss")) {
                Icon(ImpoIcons.X, stringResource(R.string.rewind_notice_dismiss), Modifier.size(15.dp), tint = Muted)
            }
        }
    }
}

@Composable internal fun GroupListDock(vm: AppViewModel, state: AppState, mark: UnreadMark, message: String?, draft: String?, settings: () -> Unit) {
    val colors = LocalImpoColors.current
    val context = LocalContext.current
    val name = state.profile.agentName
    val open: () -> Unit = { if (state.familyOnly) vm.startPersonalSetup() else vm.openGroup(null) }
    val ask = if (state.familyOnly) null else rememberHomeAsk(vm, state)
    Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
        Column(Modifier.widthIn(max = 560.dp).fillMaxWidth().padding(start = 12.dp, end = 12.dp, top = 4.dp, bottom = 8.dp).testTag("groups.dock"),
            verticalArrangement = Arrangement.spacedBy(12.dp)) {
            if (ask != null) {
                ask.notice?.let { ComposerNoticeCard(it, Modifier.testTag("home.ask.notice"), dismiss = ask.dismissNotice, inset = 0.dp) }
                HomeImpoBubble(message, name, open)
            }
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(if (ask == null) 24.dp else 8.dp, Alignment.CenterHorizontally)) {
                DockButton(unreadDescription(name, mark), "groups.dock.impo", 52.dp, open, state = OwnerSwitchText.setUp.takeIf { ask == null }, glass = false,
                    badge = { SpaceMark(mark, Modifier.align(Alignment.TopEnd).offset(4.dp, (-2).dp).clearAndSetSemantics { }) }) {
                    val asset = if (colors.paper.luminance() < .5f) R.drawable.impo_home_dark else R.drawable.impo_home_light
                    Image(painterResource(asset), null, Modifier.fillMaxSize().clip(CircleShape).border(1.dp, colors.glassEdge, CircleShape))
                }
                if (ask != null) HomeAskBar(ask, draft, type = { ComposerInputMode.set(context, false); vm.openGroup(null, typing = true) }, Modifier.weight(1f))
                DockButton(stringResource(R.string.nav_shell_me_settings), "groups.me", 52.dp, settings) {
                    Icon(ImpoIcons.Settings, null, Modifier.size(22.dp), tint = colors.iconStrong)
                }
            }
        }
    }
}

@Composable private fun DockButton(label: String, tag: String, size: Dp, onClick: () -> Unit, state: String? = null, glass: Boolean = true,
    badge: (@Composable BoxScope.() -> Unit)? = null, content: @Composable () -> Unit) {
    val colors = LocalImpoColors.current
    val haptics = rememberHaptics()
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val motion = motionEnabled()
    val scale by animateFloatAsState(if (pressed && motion) .86f else 1f, spring(dampingRatio = .55f, stiffness = Spring.StiffnessMediumLow), label = "dock.press")
    Box(Modifier.size(size).graphicsLayer {
        scaleX = scale; scaleY = scale
        alpha = if (pressed && !motion) .7f else 1f
    }) {
        Box(Modifier.matchParentSize()
            .then(if (glass) Modifier.impoGlass(colors, CircleShape) else Modifier.shadow(8.dp, CircleShape, clip = false, ambientColor = colors.floatShadow, spotColor = colors.floatShadow))
            .clip(CircleShape)
            .clickable(interaction, LocalIndication.current, role = Role.Button) { haptics.tap(); onClick() }
            .semantics {
                contentDescription = label
                state?.let { stateDescription = it }
            }.testTag(tag), contentAlignment = Alignment.Center) { content() }
        badge?.invoke(this)
    }
}

package ai.impo.ui

import ai.impo.R
import ai.impo.client.GroupTemplate
import ai.impo.data.AppState
import ai.impo.data.AppViewModel
import ai.impo.data.inviteGroup
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.clickable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.SheetValue
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import java.util.UUID

@Composable internal fun CircleWelcome(scene: CircleScene, used: Set<String>, boosted: Boolean, ask: (String, () -> Unit) -> Boolean, change: () -> Unit,
    invite: (() -> Unit)?, retry: (() -> Unit)?) {
    val colors = LocalImpoColors.current
    val haptics = rememberHaptics()
    var sending by remember { mutableStateOf(emptySet<String>()) }
    Column(Modifier.fillMaxWidth().testTag("chat.inviteRequired")) {
        Box(Modifier.padding(end = 19.dp, bottom = 9.dp)) {
            ImpoHomeMark(68.dp)
            Box(Modifier.align(Alignment.BottomEnd).offset(19.dp, 9.dp).background(colors.raisedPaper, RoundedCornerShape(12.dp)).padding(2.5.dp)) { CircleSceneTile(scene, 36.dp) }
        }
        Text(stringResource(R.string.circle_welcome_title), Modifier.padding(top = 12.dp).semantics { heading() }, style = MaterialTheme.typography.headlineMedium, color = colors.ink)
        Text(scene.help, Modifier.padding(top = 8.dp), style = MaterialTheme.typography.bodyLarge, color = colors.ink)
        if (boosted) Box(Modifier.padding(top = 16.dp)) { BoostCreatedNote(stringResource(R.string.boost_created)) }
        Text(stringResource(R.string.circle_welcome_start), Modifier.padding(top = 20.dp, bottom = 8.dp), style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.Medium),
            color = colors.muted)
        Column(verticalArrangement = Arrangement.spacedBy(9.dp)) {
            scene.openers.forEachIndexed { index, opener ->
                CircleOpener(opener, opener in used || opener in sending, Modifier.testTag("chat.circle.opener.$index")) {
                    sending = sending + opener
                    if (ask(opener) { sending = sending - opener }) haptics.action() else sending = sending - opener
                }
            }
        }
        FlowRow(Modifier.padding(top = 4.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            CircleWelcomeAction(stringResource(R.string.circle_scene_change), ImpoIcons.RefreshCw, "chat.circle.template", change)
            if (invite != null) CircleWelcomeAction(stringResource(R.string.group_location_invite_people), ImpoIcons.UserPlus, "chat.invite.share", invite)
            else if (retry != null) CircleWelcomeAction(stringResource(R.string.common_try_again), ImpoIcons.RefreshCw, "chat.invite.retry", retry)
        }
    }
}

@Composable private fun CircleOpener(text: String, done: Boolean, modifier: Modifier, onClick: () -> Unit) {
    val colors = LocalImpoColors.current
    Row(Modifier.fillMaxWidth().setupSurface(18.dp).clickable(enabled = !done, role = Role.Button, onClick = onClick).then(modifier).heightIn(min = 56.dp)
        .padding(start = 16.dp, end = 10.dp, top = 10.dp, bottom = 10.dp), horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(text, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium), color = if (done) colors.muted else colors.ink)
        Box(Modifier.size(34.dp).background(colors.accentMuted, CircleShape), contentAlignment = Alignment.Center) {
            Icon(if (done) ImpoIcons.Check else ImpoIcons.ArrowUp, null, Modifier.size(17.dp), tint = colors.forest)
        }
    }
}

@Composable private fun CircleWelcomeAction(label: String, icon: ImageVector, tag: String, onClick: () -> Unit) {
    TextButton(onClick, Modifier.heightIn(min = 48.dp).testTag(tag), contentPadding = PaddingValues(horizontal = 4.dp)) {
        Icon(icon, null, Modifier.size(17.dp), tint = Forest)
        Spacer(Modifier.width(8.dp))
        Text(label, style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.Medium), color = Forest)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable internal fun CircleSceneSheet(vm: AppViewModel, state: AppState, owner: String, current: CircleScene, templates: List<GroupTemplate>, dismiss: () -> Unit) {
    val colors = LocalImpoColors.current
    var choosing by remember { mutableStateOf<CircleScene?>(null) }
    val busy = "familySetup" in state.busy
    val blocking by rememberUpdatedState(busy)
    LaunchedEffect(busy) { if (!busy) choosing = null }
    DisposableEffect(Unit) { onDispose { vm.dismissError("familySetup") } }
    fun choose(scene: CircleScene) {
        if (blocking) return
        if (scene == current) { dismiss(); return }
        val name = state.inviteGroup?.name ?: state.activeFamily?.name
        choosing = scene
        vm.useCircleScene(owner, scene, current, scene.title.takeIf { name == current.title }, UUID.randomUUID().toString().lowercase(), dismiss)
    }
    val rows = remember(templates) { listOf<Pair<CircleScene.Section?, CircleScene>>(null to CircleScene.Blank) + CircleScene.Section.all(templates).flatMap { section -> section.scenes.map { section to it } } }
    val list = rememberLazyListState(initialFirstVisibleItemIndex = remember { (rows.indexOfFirst { it.second == current } - 2).coerceAtLeast(0) })
    val sheet = rememberModalBottomSheetState(skipPartiallyExpanded = true, confirmValueChange = { it != SheetValue.Hidden || !blocking })
    ModalBottomSheet(onDismissRequest = { if (!blocking) dismiss() }, sheetState = sheet, containerColor = Paper, contentColor = Ink, modifier = Modifier.testTag("chat.circle.templates")) {
        Column(Modifier.fillMaxWidth()) {
            Text(stringResource(R.string.circle_scene_change), Modifier.fillMaxWidth().padding(horizontal = 22.dp).semantics { heading() }, textAlign = TextAlign.Center,
                style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold), color = colors.ink)
            Text(stringResource(R.string.circle_scene_change_text), Modifier.fillMaxWidth().padding(horizontal = 22.dp, vertical = 8.dp), textAlign = TextAlign.Center,
                style = MaterialTheme.typography.bodySmall, color = colors.muted)
            state.errors["familySetup"]?.takeIf { !busy }?.let {
                Text(it, Modifier.fillMaxWidth().padding(horizontal = 22.dp).padding(bottom = 8.dp).semantics { liveRegion = LiveRegionMode.Polite }.testTag("family.setup.error"),
                    textAlign = TextAlign.Center, style = MaterialTheme.typography.labelMedium, color = colors.apricot)
            }
            LazyColumn(Modifier.fillMaxWidth().weight(1f, fill = false).selectableGroup(), state = list, contentPadding = PaddingValues(start = 14.dp, end = 14.dp, bottom = 24.dp)) {
                items(rows.size, key = { rows[it].second.id }) { index ->
                    val (section, scene) = rows[index]
                    Column {
                        if (section != null && section.scenes.first() == scene) Text(section.title, Modifier.padding(start = 8.dp, end = 8.dp, top = 16.dp, bottom = 4.dp).semantics { heading() },
                            style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.SemiBold), color = colors.muted)
                        CircleSceneRow(scene, scene == current, choosing == scene && busy, !busy) { choose(scene) }
                    }
                }
            }
        }
    }
}

@Composable private fun CircleSceneRow(scene: CircleScene, chosen: Boolean, working: Boolean, enabled: Boolean, onClick: () -> Unit) {
    val colors = LocalImpoColors.current
    val shape = RoundedCornerShape(16.dp)
    Row(Modifier.fillMaxWidth().clip(shape).then(if (chosen) Modifier.background(colors.accentMuted) else Modifier)
        .selectable(chosen, enabled = enabled, role = Role.RadioButton, onClick = onClick).testTag("chat.circle.template.${scene.id}").heightIn(min = 62.dp)
        .padding(horizontal = 10.dp, vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
        CircleSceneTile(scene, 44.dp)
        SceneWords(scene, Modifier.weight(1f))
        if (working) ImpoLoadingIndicator(Modifier.size(20.dp))
        else if (chosen) Icon(ImpoIcons.Check, null, Modifier.size(19.dp), tint = colors.forest)
    }
}

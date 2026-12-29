package ai.impo.ui

import ai.impo.ShareSpaceText
import ai.impo.title
import ai.impo.unreadDescription
import ai.impo.client.*
import ai.impo.data.AppState
import ai.impo.data.AppViewModel
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle

private val AgentSize = 28.dp
private val FaceSize = 24.dp

@Composable internal fun SpaceMark(mark: UnreadMark, modifier: Modifier = Modifier, muted: Boolean = false) {
    val red = if (muted) LocalImpoColors.current.muted else LocalImpoColors.current.unreadRed
    when (mark) {
        UnreadMark.None -> Unit
        UnreadMark.Dot -> Box(modifier.size(8.dp).background(red, CircleShape))
        is UnreadMark.Count -> Box(modifier.heightIn(min = 20.dp).widthIn(min = 20.dp).background(red, CircleShape).padding(horizontal = 6.dp),
            contentAlignment = Alignment.Center) {
            Text(mark.text, color = Color.White, fontSize = 12.sp, lineHeight = 14.sp, fontWeight = FontWeight.SemiBold, maxLines = 1,
                style = androidx.compose.ui.text.TextStyle(fontFeatureSettings = "tnum"))
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable internal fun ShareSpaceChoice(vm: AppViewModel, state: AppState) {
    val shared by vm.share.collectAsStateWithLifecycle()
    val current = shared
    val asking = current != null && state.shareStep(current) == ShareStep.Ask
    LaunchedEffect(current, asking) { if (current != null && asking && !current.asking && vm.share.value === current) vm.share.value = current.asked() }
    val chosen = state.shareSpaces.firstOrNull { it.key == current?.space }
    LaunchedEffect(current?.space, chosen?.key) {
        if (chosen != null && chosen.key != ShareSpaces.key(state.activeFamily?.ownerId) && !state.groupWaits(chosen.ownerId)) {
            vm.switchContext(chosen.ownerId?.let { OwnerContext(it, "family", chosen.name) })
        }
    }
    if (current != null && asking) {
        fun choose(space: ShareSpace) {
            if (state.groupWaits(space.ownerId)) return
            vm.chooseSharedInput(current, space)
        }
        ModalBottomSheet(onDismissRequest = { if (vm.share.value?.space == null) vm.takeSharedInput(current) },
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true), containerColor = Paper, contentColor = Ink) {
            Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(start = 12.dp, end = 12.dp, bottom = 24.dp).testTag("share.space.picker")) {
                Row(Modifier.fillMaxWidth().padding(start = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(ShareSpaceText.title, style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold), color = Ink, modifier = Modifier.weight(1f))
                    TextButton(onClick = { vm.takeSharedInput(current) }, modifier = Modifier.heightIn(min = 48.dp).testTag("share.space.cancel")) { Text(ShareSpaceText.cancel) }
                }
                Text(ShareSpaceText.detail, style = MaterialTheme.typography.bodyMedium, color = Muted, modifier = Modifier.padding(start = 12.dp, end = 12.dp, bottom = 8.dp))
                GroupListRules.sort(state.shareSpaces).forEach { space -> ShareSpaceRow(state, space) { choose(space) } }
            }
        }
    }
}

@Composable private fun ShareSpaceRow(state: AppState, space: ShareSpace, onClick: () -> Unit) {
    val picture = space.ownerId?.let { state.groupPicture(it) } ?: switchLabel(null, null, state.kept).picture
    val tag = space.ownerId?.let { "share.space.${it.lowercase()}" } ?: "share.space.personal"
    val waiting = state.groupWaits(space.ownerId)
    val mark = space.ownerId?.let { id -> state.switchMenu.families.firstOrNull { it.ownerId.equals(id, ignoreCase = true) }?.mark ?: UnreadMark.None }
        ?: state.switchMenu.personalMark
    val colors = LocalImpoColors.current
    Row(Modifier.fillMaxWidth().heightIn(min = 64.dp).clip(RoundedCornerShape(12.dp))
        .background(if (space.active) colors.sage else Color.Transparent)
        .clickable(enabled = !waiting, role = Role.Button, onClick = onClick)
        .padding(horizontal = 12.dp).semantics(mergeDescendants = true) {
            contentDescription = unreadDescription(space.title, mark)
            if (waiting) stateDescription = GroupWaitingText.reason
            selected = space.active
        }.testTag(tag),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Box(Modifier.width(FaceSize * 2).clearAndSetSemantics {}, contentAlignment = Alignment.CenterStart) {
            when (picture) {
                SwitchPicture.Agent -> AssistantAvatar(size = AgentSize.value.toInt(), description = null)
                is SwitchPicture.Faces -> GroupFaces(state, picture.people, 40.dp)
                is SwitchPicture.Sticker -> GroupStickerPicture(picture.picture, AgentSize)
                SwitchPicture.Empty -> if (space.ownerId == null) PersonalMark(AgentSize, "share.space.personal.mark") else Spacer(Modifier.size(AgentSize))
            }
        }
        Column(Modifier.weight(1f).clearAndSetSemantics {}, verticalArrangement = Arrangement.spacedBy(1.dp)) {
            Text(space.title, style = MaterialTheme.typography.bodyLarge, color = if (waiting) Muted else Ink, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (waiting) Text(GroupWaitingText.reason, style = MaterialTheme.typography.labelMedium, color = Muted)
        }
        if (mark != UnreadMark.None) Box(Modifier.clearAndSetSemantics {}) { SpaceMark(mark, muted = space.ownerId?.let(state::groupMuted) == true) }
    }
}

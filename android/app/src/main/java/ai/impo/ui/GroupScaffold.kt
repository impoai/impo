package ai.impo.ui

import ai.impo.R
import ai.impo.appString
import ai.impo.client.UnreadMark
import ai.impo.client.otherSpacesMark
import ai.impo.data.AppState
import ai.impo.data.AppViewModel
import ai.impo.data.inviteGroup
import ai.impo.nativebridge.EchoRecordingState
import ai.impo.unreadDescription
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map

@Composable internal fun ImpoHomeMark(size: Dp) {
    val asset = if (LocalImpoColors.current.paper.luminance() < .5f) R.drawable.impo_home_dark else R.drawable.impo_home_light
    Image(painterResource(asset), null, Modifier.size(size).clip(AgentLookShape))
}

@Composable internal fun ToymixMark(size: Dp) {
    Image(painterResource(R.drawable.toymix_mark), null, Modifier.size(size).clip(AgentLookShape))
}

private data class AgentStatus(val label: String, val color: Color, val working: Boolean = false)

@Composable private fun agentStatus(vm: AppViewModel, state: AppState): AgentStatus {
    val colors = LocalImpoColors.current
    val connected by vm.accountConnection.collectAsStateWithLifecycle()
    val session = state.chat
    val activity by remember(session) {
        session?.state?.map { it.busy to ChatHistoryStatus.unreachable(it) }?.distinctUntilChanged() ?: flowOf(false to false)
    }.collectAsStateWithLifecycle(false to false)
    val running = remember(state.tasks, state.gadgets) { runningGroupTasks(state.tasks, state.gadgets) > 0 }
    return when {
        accountOffline(vm, state) || activity.second -> AgentStatus(stringResource(R.string.circle_offline), colors.apricot)
        state.groupWaiting -> AgentStatus(stringResource(R.string.common_unavailable), Muted)
        activity.first || running -> AgentStatus(stringResource(R.string.circle_working), Forest, true)
        connected == true -> AgentStatus(stringResource(R.string.circle_online), colors.success)
        else -> AgentStatus(stringResource(R.string.circle_connecting), Muted)
    }
}

@Composable private fun AgentStatusDot(status: AgentStatus, modifier: Modifier, large: Boolean) {
    val size = if (large) 16.dp else 8.dp
    if (status.working) {
        Box(modifier.size(size + 4.dp).background(LocalImpoColors.current.raisedPaper, CircleShape), contentAlignment = Alignment.Center) {
            ImpoLoadingIndicator(Modifier.size(size), "")
        }
    } else Box(modifier.size(size).background(status.color, CircleShape)
        .then(if (large) Modifier.border(2.dp, LocalImpoColors.current.raisedPaper, CircleShape) else Modifier))
}

private val AppState.circleName: String get() = activeFamily?.name?.trim()?.takeUnless { it.isEmpty() } ?: spaceName ?: profile.agentName

@Composable private fun GroupBack(mark: UnreadMark, invitations: Int, close: Boolean, back: () -> Unit) {
    Box {
        GlassCircleButton(if (close) ImpoIcons.X else ImpoIcons.ChevronLeft, null, back, Modifier.semantics {
            contentDescription = unreadDescription(appString(if (close) R.string.circle_back else R.string.nav_shell_back_to_groups), mark)
            if (invitations > 0) stateDescription = appString(R.string.parity_invitations) + " " + invitations
        }.testTag(if (close) "group.details.close" else "group.back"))
        if (invitations == 0 || mark != UnreadMark.Dot) UnreadIndicator(mark,
            Modifier.align(Alignment.TopEnd).offset(x = if (mark is UnreadMark.Count) 4.dp else 0.dp, y = (-2).dp)
                .clearAndSetSemantics { }.testTag("group.back.unread"))
        if (invitations > 0) GroupInvitationDot(Modifier.align(if (mark is UnreadMark.Count) Alignment.BottomEnd else Alignment.TopEnd)
            .testTag("group.back.invitations"))
    }
}

@Composable internal fun FloatingChatHeader(vm: AppViewModel, state: AppState, back: (() -> Unit)?, settings: () -> Unit,
    modifier: Modifier = Modifier) {
    val colors = LocalImpoColors.current
    val compact = LocalConfiguration.current.screenHeightDp < 500 || WindowInsets.ime.getBottom(LocalDensity.current) > 0 || StickerLayout.panelOpen
    val size = if (compact) 48.dp else 70.dp
    val family = state.activeFamily
    val name = state.circleName
    val status = agentStatus(vm, state)
    val boosted = family?.let { state.groupBoostedNow(it.ownerId) }
    val boostLabel = boosted?.let(::boostWord) ?: stringResource(R.string.boost_name)
    val action = stringResource(R.string.circle_settings)
    val speech = headerSpeech()
    Box(modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp).testTag("group.header")) {
        if (back != null) GroupBack(otherSpacesMark(state.marks), state.familyInvites.size, false, back)
        Column(Modifier.align(Alignment.TopEnd), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            if (family == null) GlassCircleButton(ImpoIcons.Settings, stringResource(R.string.circle_settings), settings, Modifier.testTag("group.header.settings"))
            HeaderStopReading("group.header.stopReading", speech)
        }
        Column(Modifier.align(Alignment.TopCenter).padding(horizontal = 50.dp).widthIn(max = 420.dp),
            horizontalAlignment = Alignment.CenterHorizontally) {
            val target = Modifier.clickable(role = Role.Button, onClick = settings)
                .testTag("group.header.details")
                .clearAndSetSemantics {
                    contentDescription = "$name, $action"
                    stateDescription = listOfNotNull(boostLabel.takeIf { family != null }, status.label).joinToString(", ")
                    role = Role.Button
                }
            val avatar: @Composable () -> Unit = {
                Box(Modifier.size(size).impoGlass(colors, CircleShape)
                    .then(if (boosted == true) Modifier.border(2.dp, Forest, CircleShape).padding(4.dp) else Modifier)) {
                    Box(Modifier.matchParentSize().clip(CircleShape), contentAlignment = Alignment.Center) {
                        ImpoHomeMark(if (boosted == true) size - 8.dp else size)
                    }
                    AgentStatusDot(status, Modifier.align(Alignment.BottomEnd).offset(x = (-2).dp, y = if (compact) 0.dp else (-8).dp), true)
                }
            }
            val title: @Composable () -> Unit = {
                val pill = Modifier.widthIn(min = 80.dp).heightIn(min = 34.dp).impoGlass(colors, CircleShape).padding(horizontal = 12.dp, vertical = 4.dp)
                val label: @Composable (Modifier) -> Unit = { mod ->
                    Text(name, modifier = mod, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold,
                        color = Ink, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                val badge: @Composable () -> Unit = {
                    if (family != null) Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                        BoostBadge(boosted == true, size = 15.dp)
                        Text(boostLabel, style = MaterialTheme.typography.labelMedium, color = if (boosted == true) Forest else Muted,
                            maxLines = 1, overflow = TextOverflow.Ellipsis)
                    } else Icon(ImpoIcons.ChevronDown, null, Modifier.size(14.dp), tint = colors.iconStrong)
                }
                if (family != null && (LocalDensity.current.fontScale > 1.25f || LocalConfiguration.current.screenWidthDp < 355)) {
                    Column(pill, horizontalAlignment = Alignment.CenterHorizontally) { label(Modifier); badge() }
                } else Row(pill, horizontalArrangement = Arrangement.spacedBy(4.dp, Alignment.CenterHorizontally), verticalAlignment = Alignment.CenterVertically) {
                    label(Modifier.weight(1f, fill = false))
                    badge()
                }
            }
            if (compact) Row(target, horizontalArrangement = Arrangement.spacedBy((-4).dp), verticalAlignment = Alignment.CenterVertically) { avatar(); title() }
            else Column(target, verticalArrangement = Arrangement.spacedBy((-7).dp), horizontalAlignment = Alignment.CenterHorizontally) { avatar(); title() }
            GroupHeaderSubtitle(vm, state)
        }
    }
}

@Composable internal fun GroupDetailsHeader(vm: AppViewModel, state: AppState, tabs: List<GroupTab>, selected: GroupTab, mark: UnreadMark,
    recording: EchoRecordingState, back: () -> Unit, go: (String) -> Unit, choose: (GroupTab) -> Unit) {
    var inviting by remember(state.account?.contextScope) { mutableStateOf(false) }
    val invite = state.inviteGroup?.takeIf { selected != GroupTab.Members }
    val status = agentStatus(vm, state)
    val compact = LocalConfiguration.current.screenHeightDp < 500
    val boosted = state.activeFamily?.let { state.groupBoostedNow(it.ownerId) }
    Box(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)) {
        GroupBack(mark, 0, true, back)
        if (invite != null) GlassCircleButton(ImpoIcons.UserPlus, stringResource(R.string.circle_invite), { inviting = true },
            Modifier.align(Alignment.TopEnd).testTag("group.details.invite"))
        else if (state.activeFamily == null && selected != GroupTab.Agent)
            GlassCircleButton(ImpoIcons.Settings, stringResource(R.string.nav_shell_agent_settings), { choose(GroupTab.Agent) },
                Modifier.align(Alignment.TopEnd).testTag("group.details.agent"))
        Column(Modifier.align(Alignment.TopCenter).padding(horizontal = 50.dp), horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(2.dp)) {
            if (!compact) Box(if (boosted == true) Modifier.border(2.dp, Forest, CircleShape).padding(4.dp) else Modifier) { ImpoHomeMark(if (boosted == true) 48.dp else 56.dp) }
            Text(state.circleName, modifier = Modifier.semantics { heading() }.testTag("group.name"),
                style = MaterialTheme.typography.titleMedium, color = Ink, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                AgentStatusDot(status, Modifier, false)
                if (state.activeFamily != null) Text(state.profile.agentName + " ·", Modifier.weight(1f, fill = false),
                    color = Muted, style = MaterialTheme.typography.labelMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(status.label, color = Muted, style = MaterialTheme.typography.labelMedium, maxLines = 1)
            }
        }
    }
    if (inviting && invite != null) FamilyInviteSheet(vm, state, invite) { inviting = false }
    state.activeFamily?.let { family ->
        Box(Modifier.fillMaxWidth().padding(horizontal = 12.dp).padding(bottom = 8.dp), contentAlignment = Alignment.Center) {
            Box(Modifier.widthIn(max = 500.dp)) {
                GroupBoostScreen(vm, state, family.ownerId, back, go, BoostCardLook(selected != GroupTab.Members || compact) { go(GroupRoutes.BOOST) })
            }
        }
    }
    BoxWithConstraints(Modifier.fillMaxWidth().padding(horizontal = 8.dp).padding(bottom = 8.dp), contentAlignment = Alignment.Center) {
        val colors = LocalImpoColors.current
        val height = if (GroupTab.Rewind in tabs) 48.dp else 44.dp
        val size = ((maxWidth.coerceAtMost(500.dp) - 6.dp) / tabs.size).coerceAtLeast(height)
        Row(Modifier.clip(CircleShape).background(colors.ink.copy(alpha = .06f)).border(1.dp, Border, CircleShape)
            .horizontalScroll(rememberScrollState()).selectableGroup().padding(3.dp).testTag("group.tabs")) {
            tabs.forEach { tab ->
                val active = selected == tab
                val title = stringResource(when (tab) {
                    GroupTab.Tasks -> R.string.circle_tasks
                    GroupTab.Files -> R.string.circle_files
                    GroupTab.Members -> R.string.circle_members
                    GroupTab.Home -> R.string.circle_location
                    GroupTab.Rewind -> R.string.circle_rewind
                    GroupTab.Gadgets -> R.string.circle_gadgets
                    GroupTab.Agent -> R.string.circle_agent
                    GroupTab.Toymix -> R.string.circle_toymix
                    GroupTab.Chat -> R.string.circle_back
                })
                val rewindStatus = if (tab == GroupTab.Rewind && !recording.canStart) stringResource(GroupListRewind.title(recording)) else null
                Box(Modifier.size(size, height).clip(CircleShape).background(if (active) colors.raisedPaper else Color.Transparent)
                    .selectable(active, role = Role.Tab) { choose(tab) }.semantics {
                        contentDescription = title
                        if (rewindStatus != null) stateDescription = rewindStatus
                    }.testTag("nav."+tab.route),
                    contentAlignment = Alignment.Center) {
                    val icon = when (tab) {
                        GroupTab.Tasks -> ImpoIcons.SquareCheckBig
                        GroupTab.Files -> ImpoIcons.Folder
                        GroupTab.Members -> ImpoIcons.Users
                        GroupTab.Home -> ImpoIcons.MapPin
                        GroupTab.Gadgets -> ImpoIcons.Waypoints
                        else -> null
                    }
                    when {
                        icon != null -> Icon(icon, null, Modifier.size(22.dp), tint = if (active) Forest else Muted)
                        tab == GroupTab.Agent -> ImpoHomeMark(26.dp)
                        tab == GroupTab.Toymix -> ToymixMark(26.dp)
                        tab == GroupTab.Rewind -> RewindControlMark(recording, 44.dp)
                    }
                    if (tab == GroupTab.Agent && state.connectorsExpired > 0)
                        Box(Modifier.align(Alignment.TopEnd).padding(8.dp).size(6.dp).background(colors.apricot, CircleShape))
                }
            }
        }
    }
}

package ai.impo.ui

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
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlin.math.ceil

private val AgentSize = 28.dp
private val FaceSize = 24.dp

/**
 * The picture, name and chevron in one row (contracts/family-everyday.md, The switch's layout), drawn only from the
 * open space's own kept look. The name is the only part that gives way: it ends with "…" and never wraps or shrinks.
 * It carries no unread mark: a mark on the open space's picture would read as its own (contracts/read-state.md, Spaces).
 */
@Composable private fun SwitchLabelView(label: SwitchLabel, chevron: Boolean) {
    val colors = LocalImpoColors.current
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box {
            when (val picture = label.picture) {
                is SwitchPicture.Agent -> AssistantAvatar(picture.avatar, AgentSize.value.toInt())
                // The bar draws the first three faces, each over the one before by half.
                is SwitchPicture.Faces -> FacePile(picture.people, FaceSize, max = 3, overlap = .5f)
                // No look yet: an empty slot of the same size, never a stand-in.
                SwitchPicture.Empty -> Spacer(Modifier.size(AgentSize))
            }
        }
        val name = label.name.shownName()
        if (name.isNotEmpty()) {
            Spacer(Modifier.width(NameGap))
            val style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold)
            Text(name, style = style, color = Ink, maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f, fill = false).endsAtEllipsis(rememberTextMeasurer(), name, style).testTag("owner.switch.name"))
        }
        if (chevron) {
            Spacer(Modifier.width(if (name.isNotEmpty()) ChevronGap else NameGap))
            Icon(ImpoIcons.ChevronDown, null, Modifier.size(ChevronSize), tint = colors.icon)
        }
    }
}

private val NameGap = 8.dp
private val ChevronGap = 4.dp
private val ChevronSize = 12.dp
private val SettingsGap = 8.dp
/** The tap target's sides, which keep the row 8 dp off the buttons. */
private val TargetSide = 8.dp
private fun String?.shownName() = this?.trim().orEmpty()

/**
 * The width of [label]'s row without its name, tap target sides included: the picture, the gaps and the chevron
 * never give way (contracts/family-everyday.md, The switch's layout).
 */
internal fun switchFixedWidth(label: SwitchLabel, chevron: Boolean, settings: Boolean = false): Dp {
    val picture = when (val shown = label.picture) {
        is SwitchPicture.Faces -> FaceSize + FaceSize / 2 * (minOf(shown.people.size, 3) - 1).coerceAtLeast(0)
        else -> AgentSize
    }
    val named = label.name.shownName().isNotEmpty()
    return TargetSide * 2 + picture + (if (named) NameGap else 0.dp) + (if (chevron) (if (named) ChevronGap else NameGap) + ChevronSize else 0.dp) +
        (if (settings) SettingsGap + GlassCircleSize else 0.dp)
}

/**
 * A cut line's box keeps all the room it was given; this reports only up to where its "…" ends, so what follows stays
 * close. Intrinsic sizes still see the whole line.
 */
private fun Modifier.endsAtEllipsis(measurer: TextMeasurer, text: String, style: TextStyle) = layout { measurable, constraints ->
    val placeable = measurable.measure(constraints)
    val line = measurer.measure(text, style, TextOverflow.Ellipsis, softWrap = false, maxLines = 1, constraints = Constraints(maxWidth = constraints.maxWidth))
    val width = if (line.hasVisualOverflow) ceil(line.getLineRight(0)).toInt().coerceIn(0, placeable.width) else placeable.width
    layout(width, placeable.height) { placeable.place(0, 0) }
}

/** The switch's (or the agent's) tap target: one row at least 48 dp tall; its 8 dp sides keep the row off the buttons. */
@Composable private fun Modifier.switchTarget(onClick: () -> Unit) =
    heightIn(min = 48.dp).impoGlass(LocalImpoColors.current, CircleShape).clip(CircleShape).clickable(role = Role.Button, onClick = onClick).padding(horizontal = TargetSide)

/** Where the switch's row goes: centred on the bar with at most [maxWidth], or else centred between the buttons. */
internal data class CentreSlot(val maxWidth: Int, val onCentre: Boolean)

/**
 * contracts/family-everyday.md, The switch's layout. In a bar [width] wide whose buttons take [leading] and
 * [trailing], a row of [natural] width ([fixed] of it is not the name; both include its 8 dp sides) stays on the
 * bar's centre, its name cut so the row keeps off the buttons on both sides. Only when that would leave the name less
 * than [minName] is it centred in the room between the buttons instead. A short row that fits on the centre stays there.
 */
internal fun centreSlot(width: Int, leading: Int, trailing: Int, natural: Int, fixed: Int, minName: Int): CentreSlot {
    val half = minOf(width / 2f - leading, width - trailing - width / 2f)
    val onCentre = (2 * half).toInt().coerceAtLeast(0)
    return if (natural <= onCentre || onCentre - fixed >= minName) CentreSlot(onCentre, true)
        else CentreSlot((width - leading - trailing).coerceAtLeast(0), false)
}

/**
 * Main Chat's top bar: [leading] (the sidebar) and [trailing] (Auto read) buttons, and in the centre ([centreSlot]) the
 * switch for someone in a Family or with a way into one, else the agent, which opens Agent.
 */
@Composable internal fun MainChatBar(vm: AppViewModel, state: AppState, openFamily: (create: Boolean) -> Unit, openAgent: () -> Unit,
    leading: @Composable () -> Unit, trailing: @Composable () -> Unit, modifier: Modifier = Modifier) {
    val switch = state.switchVisible
    val settings = switch && state.familySettingsShown
    val fixed = switchFixedWidth(if (switch) state.switchLabel else agentLabel(state), chevron = switch, settings = settings)
    Layout(content = {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) { leading() }
        Box(contentAlignment = Alignment.Center) { if (switch) OwnerSwitch(vm, state, openFamily) else AgentButton(state, openAgent) }
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) { trailing() }
    }, modifier) { measurables, constraints ->
        val width = constraints.maxWidth
        val loose = constraints.copy(minWidth = 0, minHeight = 0)
        val lead = measurables[0].measure(loose)
        val trail = measurables[2].measure(loose.copy(maxWidth = (width - lead.width).coerceAtLeast(0)))
        val clear = if (settings) TargetSide.roundToPx() else 0
        val slot = centreSlot(width, lead.width + clear, trail.width + clear, measurables[1].maxIntrinsicWidth(Constraints.Infinity), fixed.roundToPx(), MinNameWidth.roundToPx())
        val mid = measurables[1].measure(loose.copy(maxWidth = slot.maxWidth))
        val height = maxOf(lead.height, mid.height, trail.height, constraints.minHeight)
        val x = if (slot.onCentre) (width - mid.width) / 2 else lead.width + (width - lead.width - trail.width - mid.width) / 2
        layout(width, height) {
            lead.place(0, (height - lead.height) / 2)
            mid.place(x, (height - mid.height) / 2)
            trail.place(width - trail.width, (height - trail.height) / 2)
        }
    }
}

/** Below this the name stays on the centre no longer: the row moves between the buttons. */
private val MinNameWidth = 64.dp

private fun agentLabel(state: AppState) = SwitchLabel(SwitchPicture.Agent(state.profile.avatar), state.profile.assistantName)

/** The agent's picture and name, for someone the switch does not show for; it opens Agent. */
@Composable internal fun AgentButton(state: AppState, open: () -> Unit) {
    val name = state.profile.assistantName
    Box(Modifier.switchTarget(open).semantics { contentDescription = state.spaceName?.let { "Agent, $name, in $it" } ?: "Agent, $name" }
        .testTag("assistant.open"), contentAlignment = Alignment.Center) {
        SwitchLabelView(agentLabel(state), chevron = false)
    }
}

@Composable internal fun OwnerSwitch(vm: AppViewModel, state: AppState, openFamily: (create: Boolean) -> Unit,
    modifier: Modifier = Modifier, onChosen: () -> Unit = {}, otherSpaces: Int = 0) {
    var open by remember { mutableStateOf(false) }
    val label = state.switchLabel
    val menu = state.switchMenu
    val settings = state.familySettingsShown
    val inFamily = state.activeFamily != null
    val people = state.familyMembers.count { !it.isPending && it.person != null }
    val described = if (inFamily) "${label.name ?: FamilyText.family}, ${OwnerSwitchText.people(people)}"
        else "${FamilyText.personal}, only you${label.name?.let { ", with $it" } ?: ""}"
    // A tab the new space lacks is left for Main Chat: the app opens each space at Main Chat (SignedInApp is keyed by it).
    fun pick(target: OwnerContext?) { open = false; vm.switchContext(target); onChosen() }
    Box(modifier) {
        @Composable fun target(placement: Modifier) = Box(placement.switchTarget { open = true }
            .semantics { contentDescription = described; stateDescription = if (menu.families.size > 1) "Switch between Personal and your groups" else "Switch spaces" }
            .testTag("owner.switch"), contentAlignment = Alignment.Center) {
            SwitchLabelView(label, chevron = true)
        }
        if (settings || otherSpaces > 0) Row(verticalAlignment = Alignment.CenterVertically) {
            target(Modifier.weight(1f, fill = false))
            if (settings) {
                Spacer(Modifier.width(SettingsGap))
                GlassCircleButton(ImpoIcons.Settings, OwnerSwitchText.settings, { openFamily(false) }, Modifier.testTag("owner.settings"))
            }
            if (otherSpaces > 0) {
                Spacer(Modifier.width(4.dp))
                OtherSpacesButton(otherSpaces) { open = true }
            }
        } else target(Modifier)
        // At most 320 dp and never wider than the screen less 32 dp; a long name ends with "…", the count and check stay.
        val widest = minOf(320.dp, LocalConfiguration.current.screenWidthDp.dp - 32.dp)
        DropdownMenu(open, { open = false }, Modifier.testTag("owner.menu").widthIn(min = minOf(240.dp, widest), max = widest)) {
            if (menu.personal) SpaceRow(FamilyText.personal, OwnerSwitchText.onlyYou, menu.personalSelected, menu.personalMark, "owner.personal") { pick(null) }
            menu.families.forEach { family ->
                SpaceRow(family.name, family.detail, family.selected, family.mark, if (menu.families.size > 1) "owner.family.${family.ownerId}" else "owner.family") {
                    pick(OwnerContext(family.ownerId, "family", family.name))
                }
            }
            HorizontalDivider(color = LocalImpoColors.current.border)
            if (menu.setUp) ActionRow(OwnerSwitchText.setUp, ImpoIcons.User, "owner.setup") {
                open = false
                vm.startPersonalSetup()
                onChosen()
            }
            menu.familyRow?.let { row -> ActionRow(row, ImpoIcons.Users, "owner.familyPage") { open = false; openFamily(false) } }
            if (menu.createAnother) ActionRow(OwnerSwitchText.create, ImpoIcons.Plus, "owner.createFamily") { open = false; openFamily(true) }
        }
    }
}

/**
 * A space in the menu: its name, who it is for under it, then its unread ([mark]: the chat count on a red badge, or a
 * red dot for new Today posts) and a check on the open one.
 */
@Composable private fun SpaceRow(title: String, detail: String, selected: Boolean, mark: UnreadMark, tag: String, onClick: () -> Unit) {
    val spoken = listOfNotNull(title, detail, spaceUnreadLabel(mark)).joinToString(", ")
    DropdownMenuItem(text = {
        Column(verticalArrangement = Arrangement.spacedBy(1.dp)) {
            Text(title, style = MaterialTheme.typography.bodyLarge, color = Ink, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(detail, style = MaterialTheme.typography.labelMedium, color = Muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }, onClick = onClick, trailingIcon = if (selected || mark != UnreadMark.None) ({
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            SpaceMark(mark, Modifier.testTag("$tag.unread"))
            // The check's slot stays on the other rows, so every count ends in one column.
            if (selected) Icon(ImpoIcons.Check, null, Modifier.size(18.dp), tint = LocalImpoColors.current.iconStrong) else Spacer(Modifier.size(18.dp))
        }
    }) else null, modifier = Modifier.heightIn(min = 56.dp).testTag(tag).semantics { contentDescription = spoken; this.selected = selected })
}

@Composable private fun OtherSpacesButton(count: Int, onClick: () -> Unit) {
    Box(Modifier.heightIn(min = 44.dp).clip(CircleShape).clickable(role = Role.Button, onClick = onClick)
        .semantics { contentDescription = otherSpacesDescription(count) }.testTag("sidebar.otherSpaces").padding(horizontal = 8.dp),
        contentAlignment = Alignment.Center) {
        Row(Modifier.clearAndSetSemantics { }, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Text("Other spaces", style = MaterialTheme.typography.bodySmall, color = Muted, maxLines = 1)
            UnreadIndicator(chatMark(count))
        }
    }
}

/** A space's unread at the end of its menu row: the count in white on red (`99+` above 99), or an 8 dp red dot. */
@Composable private fun SpaceMark(mark: UnreadMark, modifier: Modifier = Modifier) {
    val red = LocalImpoColors.current.unreadRed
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

@Composable private fun ActionRow(title: String, icon: ImageVector, tag: String, onClick: () -> Unit) {
    DropdownMenuItem(text = { Text(title, style = MaterialTheme.typography.bodyLarge, color = Ink) }, onClick = onClick,
        leadingIcon = { Icon(icon, null, Modifier.size(18.dp), tint = LocalImpoColors.current.icon) }, modifier = Modifier.heightIn(min = 48.dp).testTag(tag))
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable internal fun ShareSpaceChoice(vm: AppViewModel, state: AppState) {
    val shared by vm.share.collectAsStateWithLifecycle()
    val current = shared
    val asking = current != null && state.shareStep(current) == ShareStep.Ask
    LaunchedEffect(current, asking) { if (current != null && asking && !current.asking && vm.share.value === current) vm.share.value = current.asked() }
    if (current != null && asking) {
        fun choose(space: ShareSpace) {
            val open = space.key == ShareSpaces.key(state.activeFamily?.ownerId)
            vm.share.value = current.withSpace(space.key)
            if (!open) vm.switchContext(space.ownerId?.let { OwnerContext(it, "family", space.name) })
        }
        ModalBottomSheet(onDismissRequest = { if (vm.share.value?.space == null) vm.share.value = null },
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true), containerColor = Paper, contentColor = Ink) {
            Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(start = 12.dp, end = 12.dp, bottom = 24.dp).testTag("share.space.picker")) {
                Row(Modifier.fillMaxWidth().padding(start = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(ShareSpaceText.title, style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold), color = Ink, modifier = Modifier.weight(1f))
                    TextButton(onClick = { vm.share.value = null }, modifier = Modifier.heightIn(min = 48.dp).testTag("share.space.cancel")) { Text(ShareSpaceText.cancel) }
                }
                Text(ShareSpaceText.detail, style = MaterialTheme.typography.bodyMedium, color = Muted, modifier = Modifier.padding(start = 12.dp, end = 12.dp, bottom = 8.dp))
                state.shareSpaces.forEach { space -> ShareSpaceRow(state, space) { choose(space) } }
            }
        }
    }
}

@Composable private fun ShareSpaceRow(state: AppState, space: ShareSpace, onClick: () -> Unit) {
    val picture = switchLabel(space.ownerId, space.name, state.kept).picture
    val tag = space.ownerId?.let { "share.space.${it.lowercase()}" } ?: "share.space.personal"
    Row(Modifier.fillMaxWidth().heightIn(min = 64.dp).clip(RoundedCornerShape(12.dp)).clickable(role = Role.Button, onClick = onClick)
        .padding(horizontal = 12.dp).semantics(mergeDescendants = true) { contentDescription = "${space.name}, ${space.detail}"; selected = space.active }.testTag(tag),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Box(Modifier.width(FaceSize * 2), contentAlignment = Alignment.CenterStart) {
            when (picture) {
                is SwitchPicture.Agent -> AssistantAvatar(picture.avatar, AgentSize.value.toInt())
                is SwitchPicture.Faces -> FacePile(picture.people, FaceSize, max = 3, overlap = .5f)
                SwitchPicture.Empty -> Spacer(Modifier.size(AgentSize))
            }
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(1.dp)) {
            Text(space.name, style = MaterialTheme.typography.bodyLarge, color = Ink, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(space.detail, style = MaterialTheme.typography.labelMedium, color = Muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        if (space.active) Icon(ImpoIcons.Check, null, Modifier.size(18.dp), tint = LocalImpoColors.current.iconStrong) else Spacer(Modifier.size(18.dp))
    }
}

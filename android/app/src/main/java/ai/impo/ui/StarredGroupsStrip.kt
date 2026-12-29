package ai.impo.ui

import ai.impo.OwnerSwitchText
import ai.impo.R
import ai.impo.appString
import ai.impo.client.ShareSpace
import ai.impo.client.SwitchPicture
import ai.impo.client.UnreadMark
import ai.impo.data.AppState
import ai.impo.data.AppViewModel
import ai.impo.data.RemovedStar
import ai.impo.data.SpaceListKey
import ai.impo.data.StarredGroupRules
import ai.impo.data.StarredGroups
import ai.impo.nativebridge.EchoRecordingState
import ai.impo.unreadDescription
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalAccessibilityManager
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import java.time.Instant

internal class GroupStars(private val owners: List<String>, val removed: RemovedStar?, val toggle: (String) -> Unit, val undo: () -> Unit) {
    fun has(ownerId: String?): Boolean = ownerId != null && ownerId.lowercase() in owners
    fun shown(spaces: List<ShareSpace>): List<ShareSpace> = StarredGroupRules.shown(owners, spaces)
}

internal object StarredGroupText {
    fun action(starred: Boolean): String = appString(if (starred) R.string.starred_remove else R.string.starred_star)
}

@Composable internal fun rememberGroupStars(vm: AppViewModel, state: AppState): GroupStars {
    val account = state.account?.let { SpaceListKey.accountTag(it.baseUrl, it.id) }
    val shown by vm.starredGroups.state.collectAsStateWithLifecycle()
    val accessibility = LocalAccessibilityManager.current
    val haptics = rememberHaptics()
    return remember(vm, account, shown, accessibility, haptics) {
        GroupStars(account?.let(vm.starredGroups::owners).orEmpty(), shown.removed?.takeIf { it.account == account }, toggle = { owner ->
            haptics.tap()
            if (account != null) vm.starredGroups.toggle(account, owner, accessibility?.calculateRecommendedTimeoutMillis(StarredGroups.UNDO_MILLIS,
                containsIcons = true, containsText = true, containsControls = true) ?: StarredGroups.UNDO_MILLIS)
        }, undo = { haptics.tap(); vm.starredGroups.undo() })
    }
}

private sealed interface StripEntry {
    val key: String
    data class Group(val space: ShareSpace) : StripEntry { override val key: String get() = "space:${space.key}" }
    data class Undo(val owner: String) : StripEntry { override val key: String get() = "undo:$owner" }
    data object Add : StripEntry { override val key = "add" }
}

@Composable internal fun StarredGroupsStrip(vm: AppViewModel, state: AppState, marks: Map<String, UnreadMark>, stars: GroupStars, recording: EchoRecordingState?,
    open: (ShareSpace) -> Unit, create: () -> Unit, join: () -> Unit, rewind: () -> Unit) {
    val colors = LocalImpoColors.current
    val groups = state.shareSpaces.filter { it.ownerId != null }
    val starred = stars.shown(groups)
    var choosing by rememberSaveable { mutableStateOf(false) }
    Row(Modifier.fillMaxWidth().padding(start = 8.dp).testTag("groups.strip"), verticalAlignment = Alignment.Top) {
        Box(Modifier.width(55.dp)) {
            var menu by remember { mutableStateOf(false) }
            val label = stringResource(R.string.nav_shell_create_or_join)
            StripCell(stringResource(R.string.starred_new), Modifier.stripButton(label, "groups.add") { menu = true }, dims = true) {
                Box(Modifier.fillMaxSize().impoGlass(colors, CircleShape), contentAlignment = Alignment.Center) {
                    Icon(ImpoIcons.Plus, null, Modifier.size(20.dp), tint = colors.iconStrong)
                }
            }
            GroupAddMenu(menu, { menu = false }, create, join)
        }
        if (recording != null) Box(Modifier.width(55.dp)) { StripRewind(recording, rewind) }
        if (groups.isNotEmpty()) {
            Box(Modifier.padding(start = 5.dp, top = 16.dp).size(1.dp, 30.dp).alpha(.6f).background(colors.borderStrong, CircleShape))
            if (starred.isEmpty() && stars.removed == null) StripEmpty(Modifier.weight(1f)) { choosing = true }
            else StripGroups(vm, state, marks, stars, starred, open, choose = { choosing = true }, Modifier.weight(1f))
        }
    }
    if (choosing && groups.isNotEmpty()) StarredGroupsPicker(state, groups, stars) { choosing = false }
}

@Composable internal fun GroupAddMenu(expanded: Boolean, dismiss: () -> Unit, create: () -> Unit, join: () -> Unit) {
    DropdownMenu(expanded, dismiss, containerColor = Paper) {
        DropdownMenuItem({ Text(OwnerSwitchText.create) }, { dismiss(); create() }, Modifier.testTag("groups.add.create"),
            leadingIcon = { Icon(ImpoIcons.Users, null, Modifier.size(18.dp)) })
        DropdownMenuItem({ Text(stringResource(R.string.nav_shell_join_with_code)) }, { dismiss(); join() }, Modifier.testTag("groups.add.join"),
            leadingIcon = { Icon(ImpoIcons.KeyRound, null, Modifier.size(18.dp)) })
    }
}

@Composable internal fun GroupStarMenuItem(starred: Boolean, toggle: () -> Unit) {
    DropdownMenuItem({ Text(StarredGroupText.action(starred)) }, toggle, Modifier.testTag(if (starred) "group.row.unstar" else "group.row.star"),
        leadingIcon = { Icon(if (starred) ImpoIcons.StarOff else ImpoIcons.Star, null, Modifier.size(18.dp), tint = QuietIcon) })
}

@Composable internal fun rememberRewindCountdown(recording: EchoRecordingState): String? {
    val active = recording.isActive
    var now by remember { mutableStateOf(Instant.now()) }
    LaunchedEffect(active, recording.stopAt) { while (active) { now = Instant.now(); kotlinx.coroutines.delay(1_000) } }
    return recording.stopAt?.takeIf { active }?.let { rewindCountdown(it, now) }
}

private fun Modifier.stripButton(label: String, tag: String, state: String? = null, enabled: Boolean = true, onClick: () -> Unit): Modifier =
    testTag(tag).clip(RoundedCornerShape(16.dp)).clickable(enabled = enabled, role = Role.Button, onClick = onClick).semantics {
        contentDescription = label
        state?.let { stateDescription = it }
    }

@Composable private fun CappedType(content: @Composable () -> Unit) {
    val density = LocalDensity.current
    CompositionLocalProvider(LocalDensity provides Density(density.density, density.fontScale.coerceAtMost(1.2f)), content = content)
}

@Composable private fun StripCell(label: String, modifier: Modifier = Modifier, dims: Boolean = false, strong: Boolean = false, face: @Composable BoxScope.() -> Unit) {
    CappedType {
        Column(modifier.fillMaxWidth().heightIn(min = 84.dp).padding(top = 6.dp), horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Box(Modifier.size(50.dp), contentAlignment = Alignment.Center, content = face)
            Text(label, Modifier.padding(horizontal = 2.dp).clearAndSetSemantics { }, style = MaterialTheme.typography.labelMedium.copy(fontFeatureSettings = "tnum",
                fontWeight = if (strong) FontWeight.SemiBold else FontWeight.Normal), color = if (dims) Muted else Ink, maxLines = 1,
                overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center)
        }
    }
}

@Composable private fun StripRewind(recording: EchoRecordingState, open: () -> Unit) {
    val colors = LocalImpoColors.current
    val timer = rememberRewindCountdown(recording)
    StripCell(timer ?: stringResource(R.string.common_rewind), Modifier.stripButton(stringResource(GroupListRewind.title(recording)), "groups.rewind", timer,
        GroupListRewind.enabled(recording), open), dims = !recording.isActive, strong = timer != null) {
        Box(Modifier.fillMaxSize().impoGlass(colors, CircleShape), contentAlignment = Alignment.Center) {
            if (recording.isStarting && !recording.isActive) ImpoLoadingIndicator(Modifier.size(24.dp), "") else RewindMark(38.dp)
        }
        if (recording.isActive) Box(Modifier.align(Alignment.TopEnd).size(14.dp).background(if (recording.isPaused) Muted else colors.record, CircleShape)
            .border(2.dp, colors.raisedPaper, CircleShape))
    }
}

@Composable private fun StripEmpty(modifier: Modifier, choose: () -> Unit) {
    CappedType {
        Row(modifier.clip(RoundedCornerShape(16.dp)).clickable(role = Role.Button, onClick = choose).semantics(mergeDescendants = true) { }
            .testTag("groups.strip.empty").heightIn(min = 62.dp).padding(start = 6.dp, end = 8.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            StarPlaceholder()
            Column(verticalArrangement = Arrangement.spacedBy(1.dp)) {
                Text(stringResource(R.string.starred_empty_title), style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.SemiBold), color = Ink,
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(stringResource(R.string.starred_empty_detail), style = MaterialTheme.typography.labelMedium, color = Muted,
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

@Composable private fun StripGroups(vm: AppViewModel, state: AppState, marks: Map<String, UnreadMark>, stars: GroupStars, starred: List<ShareSpace>,
    open: (ShareSpace) -> Unit, choose: () -> Unit, modifier: Modifier) {
    val entries = remember(starred, stars.removed) {
        starred.map(StripEntry::Group).toMutableList<StripEntry>().apply {
            stars.removed?.let { add(it.index.coerceIn(0, size), StripEntry.Undo(it.owner)) }
            add(StripEntry.Add)
        }.toList()
    }
    val list = rememberLazyListState()
    BoxWithConstraints(modifier) {
        val cell = StarredGroupRules.cellWidth(maxWidth.value - 6f, entries.size).dp
        val centre = with(LocalDensity.current) { ((maxWidth - cell) / 2).roundToPx() }
        val keys = starred.map { it.key }
        val before = remember { arrayOf(keys) }
        LaunchedEffect(keys) {
            val added = if (keys.size > before[0].size) keys.firstOrNull { it !in before[0] } else null
            before[0] = keys
            if (added != null) list.animateScrollToItem(entries.indexOfFirst { it.key == "space:$added" }.coerceAtLeast(0), -centre)
        }
        LazyRow(Modifier.fillMaxWidth().stripEdges(list), state = list, contentPadding = PaddingValues(horizontal = 3.dp)) {
            items(entries, key = { it.key }, contentType = { it::class }) { entry ->
                Box(Modifier.width(cell).animateItem()) {
                    when (entry) {
                        is StripEntry.Group -> StarredGroupCell(vm, state, entry.space, marks[entry.space.key] ?: UnreadMark.None, stars) { open(entry.space) }
                        is StripEntry.Undo -> StripCell(stringResource(R.string.starred_undo), Modifier.stripButton(stringResource(R.string.starred_undo), "groups.strip.undo",
                            onClick = stars.undo), dims = true, strong = true) { StarPlaceholder() }
                        StripEntry.Add -> StripCell(stringResource(R.string.starred_star), Modifier.stripButton(stringResource(R.string.starred_title), "groups.strip.star",
                            onClick = choose), dims = true) { StarPlaceholder() }
                    }
                }
            }
        }
    }
}

private fun Modifier.stripEdges(list: LazyListState): Modifier =
    graphicsLayer(compositingStrategy = CompositingStrategy.Offscreen).drawWithContent {
        drawContent()
        if (list.canScrollBackward) drawRect(Brush.horizontalGradient(listOf(Color.Transparent, Color.Black), endX = 20.dp.toPx()),
            size = Size(20.dp.toPx(), size.height), blendMode = BlendMode.DstIn)
        if (list.canScrollForward) {
            val from = size.width - 28.dp.toPx()
            drawRect(Brush.horizontalGradient(listOf(Color.Black, Color.Transparent), startX = from, endX = size.width),
                topLeft = Offset(from, 0f), size = Size(size.width - from, size.height), blendMode = BlendMode.DstIn)
        }
    }

@Composable private fun StarPlaceholder() {
    val colors = LocalImpoColors.current
    Box(Modifier.size(50.dp).drawBehind {
        val line = 1.5.dp.toPx()
        drawCircle(colors.borderStrong, (size.minDimension - line) / 2, style = Stroke(line, pathEffect = PathEffect.dashPathEffect(floatArrayOf(4.dp.toPx(), 4.dp.toPx()))))
    }, contentAlignment = Alignment.Center) { Icon(ImpoIcons.Star, null, Modifier.size(20.dp), tint = colors.apricot) }
}

@Composable internal fun RoundGroupPicture(state: AppState, ownerId: String, size: Dp) {
    val colors = LocalImpoColors.current
    val grid = (state.groupPicture(ownerId) as? SwitchPicture.Faces)?.let { it.people.size > 1 } == true
    Box(Modifier.size(size).clip(CircleShape).background(colors.sage).border(.5.dp, colors.border, CircleShape), contentAlignment = Alignment.Center) {
        GroupListPicture(state, ownerId, if (grid) size * .72f else size)
    }
}

@Composable private fun StarredGroupCell(vm: AppViewModel, state: AppState, space: ShareSpace, mark: UnreadMark, stars: GroupStars, open: () -> Unit) {
    val owner = space.ownerId ?: return
    val muted = state.groupMuted(owner)
    val label = listOfNotNull(unreadDescription(space.name, mark), GroupMuteWords.muted.takeIf { muted }).joinToString(", ")
    val removeStar = StarredGroupText.action(true)
    val muteLabel = if (muted) GroupMuteWords.unmute else GroupMuteWords.mute
    var menu by remember(space.key) { mutableStateOf(false) }
    Box {
        StripCell(space.name, Modifier.clip(RoundedCornerShape(16.dp)).groupRowPress(stringResource(R.string.sidebar_more), open) { menu = true }
            .semantics(mergeDescendants = true) {
                contentDescription = label
                customActions = listOf(CustomAccessibilityAction(removeStar) { stars.toggle(owner); true },
                    CustomAccessibilityAction(muteLabel) { vm.setGroupMuted(owner, !muted); true })
            }.testTag("groups.strip.${space.key}"), strong = mark != UnreadMark.None) {
            Box(Modifier.clearAndSetSemantics { }) { RoundGroupPicture(state, owner, 50.dp) }
        }
        if (mark != UnreadMark.None) CappedType {
            Box(Modifier.align(Alignment.TopCenter).padding(top = 6.dp).size(50.dp).clearAndSetSemantics { }) {
                Box(Modifier.align(Alignment.TopEnd).offset(5.dp, (-4).dp).background(Paper, CircleShape).padding(1.5.dp)) { SpaceMark(mark, muted = muted) }
            }
        }
        GroupRowMenu(menu, muted, { menu = false }, starred = true, star = { stars.toggle(owner) }) { vm.setGroupMuted(owner, !muted) }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable private fun StarredGroupsPicker(state: AppState, groups: List<ShareSpace>, stars: GroupStars, dismiss: () -> Unit) {
    val colors = LocalImpoColors.current
    val starredState = stringResource(R.string.starred_on)
    ModalBottomSheet(onDismissRequest = dismiss, containerColor = Paper, contentColor = Ink, modifier = Modifier.testTag("groups.strip.picker")) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(stringResource(R.string.starred_title), Modifier.weight(1f).semantics { heading() }, style = MaterialTheme.typography.titleLarge, color = Ink)
                TextButton(dismiss, Modifier.heightIn(min = 48.dp).testTag("groups.strip.done")) { Text(stringResource(R.string.common_done), color = Forest) }
            }
            Text(stringResource(R.string.starred_detail), style = MaterialTheme.typography.labelMedium, color = Muted)
            LazyColumn(Modifier.fillMaxWidth(), contentPadding = PaddingValues(bottom = 24.dp)) {
                items(groups, key = { it.key }) { space ->
                    val owner = space.ownerId ?: return@items
                    val starred = stars.has(owner)
                    Row(Modifier.fillMaxWidth().heightIn(min = 60.dp).clip(RoundedCornerShape(16.dp))
                        .toggleable(starred, role = Role.Checkbox) { stars.toggle(owner) }
                        .semantics(mergeDescendants = true) { if (starred) stateDescription = starredState }.testTag("groups.strip.pick.${space.key}"),
                        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        Box(Modifier.clearAndSetSemantics { }) { RoundGroupPicture(state, owner, 44.dp) }
                        Text(space.name, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium, color = Ink, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Box(Modifier.size(44.dp), contentAlignment = Alignment.Center) {
                            Icon(if (starred) ImpoIcons.StarFill else ImpoIcons.Star, null, Modifier.size(22.dp), tint = if (starred) colors.apricot else colors.icon)
                        }
                    }
                }
            }
        }
    }
}

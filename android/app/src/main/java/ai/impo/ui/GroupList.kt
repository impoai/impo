package ai.impo.ui

import ai.impo.FamilyText
import ai.impo.OwnerSwitchText
import ai.impo.R
import ai.impo.appString
import ai.impo.localePattern
import ai.impo.client.GroupRead
import ai.impo.client.LookPerson
import ai.impo.client.SwitchPicture
import ai.impo.client.groupLookPicture
import ai.impo.client.lookPeople
import ai.impo.client.ShareSpace
import ai.impo.client.SpaceRowMessage
import ai.impo.client.spaceRowMessage
import ai.impo.client.UnreadMark
import ai.impo.data.AppState
import ai.impo.data.AppViewModel
import ai.impo.nativebridge.EchoRecordingState
import ai.impo.nativebridge.NativeBridge
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.launch
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import kotlin.math.roundToInt

@OptIn(ExperimentalMaterial3Api::class)
@Composable internal fun GroupListScreen(vm: AppViewModel, state: AppState, open: (ShareSpace) -> Unit, go: (String) -> Unit, rewind: () -> Unit, chatShown: Boolean = false,
    dock: Boolean = false, notice: RewindNotice? = null) {
    val focus = LocalFocusManager.current
    val notifications = rememberNotificationAccess()
    val recording by NativeBridge.recording.collectAsStateWithLifecycle()
    val menu = state.switchMenu
    val marks = remember(menu) { (menu.families.associate { ai.impo.client.ShareSpaces.key(it.ownerId) to it.mark }) + (ai.impo.client.ShareSpaces.PERSONAL to menu.personalMark) }
    val setUp = state.familyOnly
    val spaces = if (setUp && state.shareSpaces.none { it.ownerId == null }) listOf(ShareSpace(null, "", null, false)) + state.shareSpaces else state.shareSpaces
    val agent = state.profile.agentName
    val personalName = productName()
    fun name(space: ShareSpace) = if (space.ownerId == null) personalName else space.name
    val shopProducts = rememberGadgetShopProducts()
    val rows = GroupListRules.entries(spaces, { true },
        invitations = state.familyInvites.isNotEmpty() || state.familyOffer != null,
        inviteFirst = GroupListRules.showsInvite(spaces, state.shareSpacesKnown, state.canCreateFamily),
        stranded = state.strandedFamilies.isNotEmpty(),
        buyGadget = !setUp && GroupListRules.showsGadgetShop(spaces, state.shareSpacesKnown, shopProducts.isNotEmpty()))
    val shopPlace = !setUp && GroupListRules.showsGadgetShop(spaces, state.shareSpacesKnown, hasProducts = true)
    GadgetShopRefresh(shopPlace, 600, enabled = shopPlace)
    val running = remember(state.tasks, state.gadgets) { runningGroupTasks(state.tasks, state.gadgets) }
    fun status(space: ShareSpace): String? = when {
        space.ownerId == null && setUp -> OwnerSwitchText.setUp
        space.ownerId == null && !recording.canStart ->
            appString(if (recording.isCapturing) R.string.nav_shell_rewind_recording else GroupListRewind.title(recording))
        space.active && running > 0 -> appString(R.string.nav_shell_agent_working_1, agent)
        else -> null
    }
    val chat = state.chat?.state?.collectAsStateWithLifecycle()?.value
    val kindWord = rememberKindWord()
    val activePreview = GroupPreview.of(chat?.messages?.lastOrNull(), kindWord)
    val drafts = rememberGroupDrafts(state.account, chatShown)
    val settings = { focus.clearFocus(); go("settings") }
    val openRewind = { focus.clearFocus(); rewind() }
    val rewindShown = recording.takeIf { GroupListRewind.shown(state.familyOnly, it) }
    val listState = rememberLazyListState()
    val pinInvitations = !dock && state.familyInvites.isNotEmpty()
    val stars = rememberGroupStars(vm, state)
    val personal = remember { ShareSpace(null, "", null, false) }
    val personalMark = marks[personal.key] ?: UnreadMark.None
    val personalPreview = if (dock && personalMark is UnreadMark.Count) rememberSpacePreview(vm, state, personal.copy(active = state.activeFamily == null),
        activePreview.takeIf { state.activeFamily == null }) else null
    val create = { focus.clearFocus(); go("family-create") }
    val join = { focus.clearFocus(); vm.startFamilyJoin() }
    val invitations: @Composable () -> Unit = {
        val invite = state.familyInvites.singleOrNull()
        GroupListAction(appString(R.string.parity_invitations), ImpoIcons.Mail, "groups.invitations",
            detail = invite?.let(FamilyText::invitedBy), count = state.familyInvites.size) {
            focus.clearFocus(); go(GroupRoutes.INVITES)
        }
    }
    val density = LocalDensity.current
    var bottomSpace by remember { mutableStateOf(0.dp) }
    Column(Modifier.fillMaxSize().testTag("groups.list")) {
        if (dock) {
            StarredGroupsStrip(vm, state, marks, stars, rewindShown, open = { focus.clearFocus(); open(it) }, create = create, join = join, rewind = openRewind)
            if (state.familyInvites.isNotEmpty()) Box(Modifier.padding(horizontal = 12.dp).fillMaxWidth().background(Paper, RoundedCornerShape(18.dp))) { invitations() }
        } else GroupListToolbar(vm, state.account?.requestScope, settings = settings, recording = rewindShown, rewind = openRewind, join = join, create = create)
        val refreshScope = rememberCoroutineScope()
        var awaitingSync by remember { mutableStateOf(false) }
        Box(Modifier.weight(1f)) {
        PullToRefreshBox(isRefreshing = "family" in state.busy || awaitingSync, onRefresh = {
            vm.refreshFamily(); vm.refreshContexts(); vm.refreshFamilyInvites()
            vm.syncMessages()?.let { run -> awaitingSync = true; refreshScope.launch { run.join(); awaitingSync = false } }
        }, modifier = Modifier.fillMaxSize()) {
            LazyColumn(Modifier.fillMaxSize().frostedScrollEdges(top = if (pinInvitations) 0.dp else 24.dp), state = listState,
                contentPadding = PaddingValues(start = 12.dp, end = 12.dp, top = 8.dp, bottom = if (dock || notice != null) bottomSpace else 0.dp)) {
                if (state.account?.development == false && !notifications.enabled) item(key = "notifications.off") {
                    GroupNotificationRow(notifications.turnOn)
                }
                groupRows(rows, pinInvitations, dock = dock, showsPersonal = !dock || setUp, invitationsAbove = dock && state.familyInvites.isNotEmpty(),
                    sync = { GroupListSyncIndicator(vm, state.account?.requestScope, it) }) { row ->
                    when (row) {
                        is GroupListEntry.Space -> row.space.let { space ->
                            GroupListRow(vm, state, space, name(space), status(space), marks[space.key] ?: UnreadMark.None,
                                if (space.active) activePreview else null, drafts(space), stars.takeIf { dock }) {
                                focus.clearFocus()
                                if (space.ownerId == null && setUp) vm.startPersonalSetup() else open(space)
                            }
                        }
                        GroupListEntry.Invitations -> invitations()
                        GroupListEntry.Recovery -> GroupListAction(appString(R.string.parity_unsynced_group_work), ImpoIcons.CircleAlert, "groups.recovery") {
                            focus.clearFocus(); go(GroupRoutes.RECOVERY)
                        }
                        GroupListEntry.InviteFirst -> CircleGuide(create = create, join = join)
                        GroupListEntry.BuyGadget -> GadgetShopOffer(shopProducts, Modifier.padding(top = 16.dp, bottom = 8.dp))
                    }
                }
                state.errors["family"]?.let { error -> item(key = "family.error") {
                    NoteReviewError(error)
                    Column(Modifier.fillMaxWidth().padding(12.dp).testTag("groups.loadError"), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(error, style = MaterialTheme.typography.bodyMedium, color = Muted)
                        SecondaryCapsule(stringResource(R.string.common_try_again), vm::refreshFamily, fill = false)
                    }
                } }
            }
        }
        if (dock || notice != null) Column(Modifier.align(Alignment.BottomCenter).fillMaxWidth()
            .onSizeChanged { bottomSpace = with(density) { it.height.toDp() } }, verticalArrangement = Arrangement.spacedBy(8.dp)) {
            RewindNoticeCard(notice, Modifier.padding(horizontal = 12.dp))
            if (dock) GroupListDock(vm, state, personalMark, personalPreview?.text?.trim()?.takeIf { it.isNotEmpty() }, drafts(personal), settings)
        }
        }
    }
}

private fun LazyListScope.groupRows(rows: List<GroupListEntry>, pinInvitations: Boolean, dock: Boolean, showsPersonal: Boolean, invitationsAbove: Boolean,
    sync: @Composable (Modifier) -> Unit, content: @Composable (GroupListEntry) -> Unit) {
    val personal = rows.firstOrNull { it is GroupListEntry.Space && it.space.ownerId == null }
    if (personal != null && showsPersonal) item(key = personal.key) { content(personal) }
    val circles = rows.filter { it != personal && it != GroupListEntry.BuyGadget && !(invitationsAbove && it == GroupListEntry.Invitations) }
    if (dock) item(key = "groups.circle") {
        Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            CircleHeading(Modifier)
            sync(Modifier.weight(1f))
        }
    } else if (circles.isNotEmpty()) item(key = "groups.circle") { CircleHeading(Modifier.padding(start = 4.dp, top = 16.dp, bottom = 6.dp)) }
    for (row in circles) {
        if (pinInvitations && row == GroupListEntry.Invitations) stickyHeader(key = row.key) {
            Box(Modifier.fillMaxWidth().background(Paper, RoundedCornerShape(18.dp))) { content(row) }
        } else item(key = row.key) { content(row) }
    }
    if (GroupListEntry.BuyGadget in rows) item(key = GroupListEntry.BuyGadget.key) { content(GroupListEntry.BuyGadget) }
}

@Composable private fun CircleHeading(modifier: Modifier) {
    Text(stringResource(R.string.circle_title), modifier.semantics { heading() }.testTag("groups.circle"), color = Muted, style = MaterialTheme.typography.titleSmall)
}

@Composable private fun CircleGuide(create: () -> Unit, join: () -> Unit) {
    Box(Modifier.fillMaxWidth().padding(bottom = 8.dp), contentAlignment = Alignment.TopCenter) {
        Column(Modifier.widthIn(max = 520.dp).fillMaxWidth().impoReadingCard().padding(horizontal = 18.dp).padding(top = 26.dp, bottom = 8.dp)
            .testTag("groups.inviteFirst"), horizontalAlignment = Alignment.CenterHorizontally) {
            Box(Modifier.size(156.dp, 80.dp).clearAndSetSemantics { }) {
                Box(Modifier.align(Alignment.CenterStart).rotate(-12f).size(54.dp).impoGlass(LocalImpoColors.current, AgentLookShape),
                    contentAlignment = Alignment.Center) { Image(painterResource(R.drawable.scene_travel), null, Modifier.size(40.dp)) }
                Box(Modifier.align(Alignment.CenterEnd).rotate(12f)) { ToymixMark(54.dp) }
                Box(Modifier.align(Alignment.TopCenter)) { ImpoHomeMark(68.dp) }
            }
            Text(stringResource(R.string.circle_together), Modifier.padding(top = 10.dp, bottom = 6.dp).semantics { heading() }, color = Ink,
                style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold, textAlign = TextAlign.Center)
            Text(stringResource(R.string.circle_guide), color = Muted, style = MaterialTheme.typography.bodyMedium, textAlign = TextAlign.Center)
            PrimaryCapsule(stringResource(R.string.circle_create), create, Modifier.padding(top = 16.dp).testTag("groups.guide.create"), icon = ImpoIcons.UserPlus)
            TextButton(join, Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("groups.guide.join")) {
                Text(stringResource(R.string.circle_join), color = Forest)
            }
        }
    }
}

@Composable private fun GroupNotificationRow(turnOn: () -> Unit) {
    val shape = RoundedCornerShape(12.dp)
    Row(Modifier.fillMaxWidth().padding(bottom = 6.dp).clip(shape).background(LocalImpoColors.current.card)
        .clickable(role = Role.Button, onClick = turnOn).heightIn(min = 44.dp).padding(horizontal = 12.dp, vertical = 6.dp)
        .testTag("groups.notifications.off"), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Icon(ImpoIcons.BellOff, null, Modifier.size(18.dp), tint = QuietIcon)
        Text(stringResource(R.string.groups_notifications_off), Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium, color = Ink)
        Text(stringResource(R.string.groups_notifications_turn_on), style = MaterialTheme.typography.labelLarge, color = Forest)
    }
}

@Composable private fun GroupListToolbar(vm: AppViewModel, account: String?, settings: () -> Unit,
    recording: EchoRecordingState?, rewind: () -> Unit, join: () -> Unit, create: () -> Unit) {
    var menu by remember { mutableStateOf(false) }
    val density = LocalDensity.current
    var leadingWidth by remember { mutableStateOf(44.dp) }
    var trailingWidth by remember { mutableStateOf(44.dp) }
    BoxWithConstraints(Modifier.fillMaxWidth().padding(horizontal = 12.dp).padding(top = 8.dp)) {
        val timerFits = maxWidth >= 360.dp
        GroupListTitle(vm, account, Modifier.fillMaxWidth().padding(horizontal = maxOf(leadingWidth, trailingWidth) + 8.dp))
        Row(Modifier.align(Alignment.CenterStart).onSizeChanged { leadingWidth = with(density) { it.width.toDp() } }, verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            GlassCircleButton(ImpoIcons.Settings, stringResource(R.string.nav_shell_me_settings), settings, Modifier.testTag("groups.me"))
            recording?.let { GroupListRewindButton(it, timerFits, rewind) }
        }
        Box(Modifier.align(Alignment.CenterEnd).onSizeChanged { trailingWidth = with(density) { it.width.toDp() } }) {
            GlassCircleButton(ImpoIcons.Plus, stringResource(R.string.nav_shell_create_or_join), { menu = true }, Modifier.testTag("groups.add"))
            GroupAddMenu(menu, { menu = false }, create, join)
        }
    }
}

@Composable private fun GroupListRewindButton(recording: EchoRecordingState, timerFits: Boolean, onClick: () -> Unit) {
    val colors = LocalImpoColors.current
    val title = stringResource(GroupListRewind.title(recording))
    val timer = rememberRewindCountdown(recording)
    val enabled = GroupListRewind.enabled(recording)
    Box(Modifier.heightIn(min = 48.dp).widthIn(min = 48.dp, max = 96.dp).impoGlass(colors, CircleShape).clip(CircleShape)
        .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
        .semantics { contentDescription = title; timer?.let { stateDescription = it } }.testTag("groups.rewind"),
        contentAlignment = Alignment.Center) {
        Row(Modifier.clearAndSetSemantics { }.padding(horizontal = if (timerFits && timer != null) 8.dp else 0.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            if (timerFits && timer != null) {
                RewindSignal(recording)
                Text(timer, style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold, fontFeatureSettings = "tnum"),
                    color = Ink, maxLines = 1, overflow = TextOverflow.Ellipsis)
            } else if (timer != null) {
                Column(Modifier.width(62.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    RewindSignal(recording)
                    Text(timer, style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
                        color = Ink, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            } else RewindControlMark(recording, 48.dp)
        }
    }
}

@Composable private fun rememberSpacePreview(vm: AppViewModel, state: AppState, space: ShareSpace, activePreview: GroupPreview?): GroupPreview? {
    val kindWord = rememberKindWord()
    val shown = spaceRowMessage(state.kept.messages[space.key])
    val fromCache = shown == SpaceRowMessage.Cached
    var cached by remember(state.account?.id, space.key) { mutableStateOf<GroupPreview?>(null) }
    LaunchedEffect(state.account?.id, space.key, space.active, fromCache) {
        if (fromCache && !space.active) cached = GroupPreview.of(vm.groupPreview(space.ownerId), kindWord)
    }
    val you = stringResource(R.string.common_you)
    val readerId = state.kept.readerId ?: state.readState.spaces.firstOrNull()?.ownerId
    return when (shown) {
        SpaceRowMessage.Cached -> if (space.active) activePreview ?: cached else cached
        SpaceRowMessage.Empty -> null
        is SpaceRowMessage.Shown -> GroupPreview(shown.line(space.ownerId != null, readerId, you, kindWord) { name, words ->
            appString(R.string.group_list_sender_message, name, words)
        }, shown.at)
    }
}

@Composable private fun GroupListRow(vm: AppViewModel, state: AppState, space: ShareSpace, name: String, status: String?, mark: UnreadMark,
    activePreview: GroupPreview?, draft: String?, stars: GroupStars?, open: () -> Unit) {
    val colors = LocalImpoColors.current
    val personal = space.ownerId == null
    val preview = rememberSpacePreview(vm, state, space, activePreview)
    val time = preview?.at?.let(::groupListTime)
    val unread = space.ownerId?.let { id -> state.readState.spaces.firstOrNull { it.ownerId.equals(id, ignoreCase = true) } }
    val muted = !personal && state.groupMuted(space.ownerId)
    val line = ai.impo.client.GroupRowPreview.of(mentioned = !personal && mark is UnreadMark.Count && unread?.mentioned == true, draft = draft)
    val previewText = preview?.text?.takeIf { it.isNotBlank() }
    val message = groupRowSpoken(line, previewText)
    var rowMenu by remember(space.key) { mutableStateOf(false) }
    val starred = stars?.has(space.ownerId) == true
    val muteAction = if (muted) GroupMuteWords.unmute else GroupMuteWords.mute
    val titleStyle = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold)
    val messageStyle = MaterialTheme.typography.bodyMedium
    val rowHeight = with(LocalDensity.current) {
        val markHeight = maxOf(20.dp, 14.sp.toDp())
        maxOf(48.dp, maxOf(titleStyle.lineHeight.toDp(), markHeight) + 4.dp + maxOf(messageStyle.lineHeight.toDp(), markHeight)) + 24.dp
    }
    val showMarks: @Composable () -> Unit = {
        status?.let { Text(it, Modifier.widthIn(max = 128.dp).background(colors.sage, CircleShape).padding(horizontal = 8.dp, vertical = 2.dp).testTag("groups.status"), style = MaterialTheme.typography.labelMedium,
            color = Muted, maxLines = 1, overflow = TextOverflow.Ellipsis) }
        SpaceMark(mark, muted = muted)
    }
    Box {
    Row(Modifier.fillMaxWidth().heightIn(min = rowHeight).clip(RoundedCornerShape(18.dp))
        .background(when {
            personal -> colors.card
            space.active -> colors.sage
            else -> androidx.compose.ui.graphics.Color.Transparent
        })
        .groupRowPress(space.ownerId?.let { if (stars == null) muteAction else appString(R.string.sidebar_more) }, open) { rowMenu = true }
        .semantics(mergeDescendants = true) {
            contentDescription = listOfNotNull(unreadSpaceDescription(boostedLabel(name, space.boosted), mark), GroupMuteWords.muted.takeIf { muted },
                appString(R.string.starred_on).takeIf { starred }).joinToString(", ")
            if (stars != null) space.ownerId?.let { owner ->
                customActions = listOf(CustomAccessibilityAction(StarredGroupText.action(starred)) { stars.toggle(owner); true },
                    CustomAccessibilityAction(muteAction) { vm.setGroupMuted(owner, !muted); true })
            }
            stateDescription = listOfNotNull(time, groupRowSpoken(line, preview?.text), status).joinToString(", ")
            selected = space.active
        }
        .testTag(if (personal) "owner.personal" else "owner.family.${space.key}")
        .padding(12.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        val owner = space.ownerId
        if (owner == null) {
            val avatar = if (colors.paper.luminance() < .5f) R.drawable.impo_home_dark else R.drawable.impo_home_light
            Image(painterResource(avatar), contentDescription = null,
                modifier = Modifier.size(48.dp).clip(AgentLookShape).border(.5.dp, colors.border, AgentLookShape))
        } else GroupSpacePicture(state, owner, background = if (space.active) colors.sage else colors.paper, boosted = space.boosted)
        Column(Modifier.weight(1f).clearAndSetSemantics { }, verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(name, style = titleStyle, color = Ink, maxLines = 1,
                        overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
                    if (muted) Icon(ImpoIcons.BellOff, null, Modifier.size(13.dp).testTag("group.row.muted"), tint = Muted)
                }
                if (time != null) Text(time, style = MaterialTheme.typography.labelMedium, color = Muted, maxLines = 1)
                if (message == null) showMarks()
            }
            if (message != null) Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                GroupRowLineText(line, previewText, Modifier.weight(1f), messageStyle)
                showMarks()
            }
        }
    }
    space.ownerId?.let { owner ->
        GroupRowMenu(rowMenu, muted, { rowMenu = false }, starred, stars?.let { { it.toggle(owner) } }) { vm.setGroupMuted(owner, !muted) }
    }
    }
}

private fun unreadSpaceDescription(label: String, mark: UnreadMark): String = ai.impo.unreadDescription(label, mark)

private fun groupListTime(at: Instant, now: Instant = Instant.now()): String {
    val zone = ZoneId.systemDefault()
    val local = at.atZone(zone)
    return if (local.toLocalDate() == now.atZone(zone).toLocalDate())
        local.format(DateTimeFormatter.ofLocalizedTime(FormatStyle.SHORT).withLocale(ai.impo.interfaceLocale()))
    else local.format(localePattern("MMMd"))
}

internal val AppState.groupRead: GroupRead?
    get() = family?.takeIf { familyMembersLoaded }?.let { GroupRead(it.id, lookPeople(familyMembers), it.picture) }

internal fun AppState.groupPicture(ownerId: String): SwitchPicture = groupLookPicture(ownerId, groupRead, contexts, kept)

@Composable internal fun GroupListPicture(state: AppState, ownerId: String?, size: Dp = 48.dp) {
    Box(Modifier.size(size).clearAndSetSemantics { }, contentAlignment = Alignment.Center) {
        if (ownerId == null) {
            AssistantAvatar(size = size.value.toInt(), description = null)
        } else when (val picture = state.groupPicture(ownerId)) {
            is SwitchPicture.Sticker -> GroupStickerPicture(picture.picture, size)
            is SwitchPicture.Faces -> GroupFaces(state, picture.people, size)
            else -> FamilyMark(size / 2)
        }
    }
}

@Composable internal fun GroupFaces(state: AppState, people: List<LookPerson>, size: Dp) {
    val single = people.singleOrNull()
    if (single != null) {
        PersonAvatar(single.name, personImageUrl(state, single.imageUrl, single.self), size)
        return
    }
    val columns = if (people.size <= 4) 2 else 3
    val gap = size / 36
    val side = (size - gap * (columns + 1)) / columns
    Column(Modifier.size(size).clip(RoundedCornerShape(20)).background(LocalImpoColors.current.sage),
        verticalArrangement = Arrangement.spacedBy(gap, Alignment.CenterVertically), horizontalAlignment = Alignment.CenterHorizontally) {
        val rows = (people.size + columns - 1) / columns
        repeat(rows) { row ->
            val end = people.size - (rows - row - 1) * columns
            Row(horizontalArrangement = Arrangement.spacedBy(gap)) {
                people.subList(maxOf(0, end - columns), end).forEach { person ->
                    PersonAvatar(person.name, personImageUrl(state, person.imageUrl, person.self), side, tile = true)
                }
            }
        }
    }
}

@Composable private fun GroupListAction(title: String, icon: androidx.compose.ui.graphics.vector.ImageVector, tag: String, detail: String? = null, count: Int = 0, onClick: () -> Unit) {
    val colors = LocalImpoColors.current
    Row(Modifier.fillMaxWidth().heightIn(min = 52.dp).clip(RoundedCornerShape(18.dp))
        .then(if (count > 0) Modifier.background(colors.unreadRed.copy(alpha = .08f)) else Modifier)
        .clickable(role = Role.Button, onClick = onClick)
        .semantics(mergeDescendants = true) { }.testTag(tag).padding(horizontal = 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        if (count > 0) {
            Box(Modifier.size(40.dp).background(colors.unreadRed, CircleShape), contentAlignment = Alignment.Center) {
                Icon(icon, null, Modifier.size(21.dp), tint = androidx.compose.ui.graphics.Color.White)
                GroupInvitationDot(Modifier.align(Alignment.TopEnd).offset(2.dp, (-2).dp))
            }
        } else Icon(icon, null, Modifier.size(21.dp), tint = colors.iconStrong)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(title, style = MaterialTheme.typography.bodyLarge, color = Ink, fontWeight = if (count > 0) FontWeight.SemiBold else null)
            if (detail != null) Text(detail, style = MaterialTheme.typography.labelMedium, color = Muted)
        }
        if (count > 0) UnreadIndicator(UnreadMark.Count(count))
        Icon(ImpoIcons.ChevronRight, null, Modifier.size(15.dp), tint = colors.icon)
    }
}

@Composable internal fun PersonalMark(size: Dp, tag: String) {
    val colors = LocalImpoColors.current
    Box(Modifier.size(size).clip(AgentLookShape).background(colors.sage).border(0.5.dp, colors.border, AgentLookShape)
        .clearAndSetSemantics { testTag = tag }, contentAlignment = Alignment.Center) {
        Icon(ImpoIcons.User, null, Modifier.size((size.value * .46f).roundToInt().dp), tint = colors.icon)
    }
}

@Composable
private fun rememberKindWord(): (String) -> String {
    val words = mapOf("image" to stringResource(R.string.group_list_kind_image), "video" to stringResource(R.string.group_list_kind_video),
        "voice" to stringResource(R.string.group_list_kind_voice), "sticker" to stringResource(R.string.group_list_kind_sticker),
        "file" to stringResource(R.string.group_list_kind_file), "call" to stringResource(R.string.group_list_kind_call),
        "failed" to stringResource(R.string.group_list_kind_failed), "stopped" to stringResource(R.string.group_list_kind_stopped))
    val other = stringResource(R.string.group_list_kind_other)
    return remember(words, other) { { kind: String -> words[kind] ?: other } }
}

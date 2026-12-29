package ai.impo.ui

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel
import com.google.zxing.qrcode.encoder.ByteMatrix
import com.google.zxing.qrcode.encoder.Encoder

import ai.impo.originLabel
import ai.impo.title
import ai.impo.detail
import ai.impo.text
import ai.impo.label
import ai.impo.shareLabel
import ai.impo.appString
import ai.impo.InviteSentNotice
import ai.impo.chineseInterface
import ai.impo.data.GadgetShopStore
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import kotlinx.coroutines.launch
import androidx.compose.ui.res.stringResource
import androidx.compose.foundation.clickable
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.sp
import ai.impo.R
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.SaveableStateHolder
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.withLink
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.unit.dp
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.selected
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import ai.impo.client.Gadget
import ai.impo.client.isValidGadgetName
import ai.impo.leaveGadgetConfirmation
import ai.impo.data.AppState
import ai.impo.data.AppViewModel
import ai.impo.data.GADGET_INVITES_RESOURCE
import ai.impo.data.gadgetMembersResource
import kotlinx.coroutines.delay

/** Connection in words beside a status dot: success green when connected, muted otherwise (iOS GadgetConnectionStatus). */
@Composable internal fun GadgetConnectionStatus(gadget: Gadget, modifier: Modifier = Modifier, stale: Boolean = false) {
    val connected = !stale && gadget.nodeId.isNotEmpty() && gadget.online
    val color = if (connected) LocalImpoColors.current.success else Muted
    Row(modifier.semantics(mergeDescendants = true) {}, horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(6.dp).clip(CircleShape).background(color))
        Text(if (gadget.nodeId.isEmpty()) stringResource(R.string.profile_gadget_setup_incomplete) else if (stale) stringResource(R.string.profile_gadget_connection_unknown) else if (connected) stringResource(R.string.profile_gadget_connected) else stringResource(R.string.profile_gadget_offline),
            color = color, fontSize = 12.sp, fontWeight = FontWeight.Medium)
    }
}

@Composable private fun MovedGadgetNotice(moved: ai.impo.data.MovedGadget, switch: () -> Unit, dismiss: () -> Unit) {
    Column(Modifier.fillMaxWidth().impoReadingCard().padding(16.dp).testTag("gadget.moved"), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(stringResource(R.string.gadgets_moved_title, moved.gadget, moved.group.name), style = MaterialTheme.typography.titleMedium, color = Ink)
        Text(stringResource(R.string.gadgets_moved_detail), style = MaterialTheme.typography.bodyMedium, color = Muted)
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
            SecondaryCapsule(stringResource(R.string.common_not_now), dismiss, Modifier.weight(1f).testTag("gadget.moved.dismiss"))
            PrimaryCapsule(stringResource(R.string.gadgets_moved_switch, moved.group.name), switch, Modifier.weight(1f).testTag("gadget.moved.switch"))
        }
    }
}

/** The gadget's tile: the API has no product imagery, so a neutral glyph stands in. */
@Composable internal fun GadgetTile(size: Int) {
    Box(Modifier.size(size.dp).clip(RoundedCornerShape((size / 14).dp)).background(LocalImpoColors.current.card)
        .border(1.dp, Border, RoundedCornerShape((size / 14).dp)), contentAlignment = Alignment.Center) {
        Icon(ImpoIcons.Waypoints, null, Modifier.size((size * .42f).dp), tint = QuietIcon)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable internal fun GadgetsScreen(vm: AppViewModel, state: AppState, go: (String) -> Unit,
    page: GadgetNavigation? = null, onBack: (() -> Unit)? = null, listBack: (() -> Unit)? = null) {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val context = LocalContext.current
    var setup by rememberSaveable(state.account?.contextScope) { mutableStateOf(false) }
    var selected by rememberSaveable(state.account?.contextScope, page?.pairingId) { mutableStateOf(page?.pairingId) }
    var buildingOwn by rememberSaveable(state.account?.contextScope) { mutableStateOf(false) }
    var management by rememberSaveable(state.account?.contextScope) { mutableStateOf("details") }
    var name by rememberSaveable(state.account?.contextScope) { mutableStateOf("") }
    val managing = "gadgetManagement" in state.busy
    val stale = state.errors["gadgets"] != null
    // Pairing, names and online state arrive as `gadgets` notices (contracts/sync.md).
    ShowsResource(vm, state.account?.contextScope, "gadgets")
    // Invites use the same cached/invalidation-aware lease; reselecting a fresh tab adds no read.
    ShowsResource(vm, state.account?.contextScope, GADGET_INVITES_RESOURCE)
    val gadget = state.gadgets.firstOrNull { it.pairingId == selected }
    val keptConversations = rememberKeptGadgetConversation(gadget?.pairingId, gadget?.conversation?.taskId) { rememberTaskComposerAttachments(vm, state.account?.contextScope, it) }
    val requested by vm.openGadget.collectAsStateWithLifecycle()
    VisibleLaunchedEffect(requested, state.gadgets) {
        if (requested != null && requested == vm.openGadget.value && state.gadgets.any { it.pairingId == requested }) { setup = false; buildingOwn = false; management = "details"; selected = requested; vm.openGadget.value = null }
    }
    DisposableEffect(Unit) { onDispose { vm.openGadget.value = null } }
    val closePage: () -> Unit = { if (onBack != null) onBack() else selected = null }
    if (page != null && gadget == null) {
        BackHandler(onBack = closePage)
        Column(Modifier.fillMaxSize()) {
            PageHeader(stringResource(R.string.profile_gadget_gadget), back = closePage)
            Column(Modifier.padding(22.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                if ((!state.gadgetsLoaded || "gadgets" in state.busy) && !stale) Text(stringResource(R.string.profile_gadget_loading_gadget))
                else if (stale) {
                    ErrorNotice(state.errors["gadgets"], vm::retryGadgets)
                } else Text(stringResource(R.string.profile_gadget_this_gadget_is_no_longer))
            }
        }
        return
    }
    val setupScope = state.account?.contextScope
    if (setup && setupScope != null) {
        GadgetSetupScreen(setupScope, state.activeFamily?.name, vm, back = { setup = false })
        return
    }
    if (gadget != null) {
        val details = { if (!managing) management = "details" }
        if (!gadget.isMember && state.activeFamily == null) {
            // The owner's members and invites; `gadgets` notices read them again.
            ShowsResource(vm, state.account?.contextScope, gadgetMembersResource(gadget.pairingId))
        }
        var leaving by rememberSaveable(gadget.pairingId) { mutableStateOf(false) }
        if (leaving && gadget.isMember && LocalTabVisible.current) {
            val (title, detail) = leaveGadgetConfirmation(gadget.name)
            AlertDialog(onDismissRequest = { leaving = false }, title = { Text(title) }, text = { Text(detail) },
                confirmButton = { TextButton(onClick = { leaving = false; vm.leaveGadget(gadget) { selected = null; management = "details" } },
                    modifier = Modifier.testTag("gadget.leave.confirm")) { Text(stringResource(R.string.profile_gadget_leave), color = LocalImpoColors.current.destructive) } },
                dismissButton = { TextButton(onClick = { leaving = false }) { Text(stringResource(R.string.common_cancel), color = Ink) } })
        }
        // A member never renames or removes the gadget (contracts/gadget-sharing.md).
        when (if (gadget.isMember) "details" else management) {
            "rename" -> {
                BackHandler(onBack = details)
                RenameGadget(gadget, name, { name = it }, managing, state.errors["gadgetManagement"], stale, back = details,
                    save = { vm.renameGadget(gadget, name) { management = "details" } },
                    remove = { vm.dismissError("gadgetManagement"); management = "remove" })
            }
            "remove" -> {
                BackHandler(onBack = details)
                Column(Modifier.fillMaxSize()) {
                    PageHeader(stringResource(R.string.profile_gadget_remove_gadget), back = details)
                    Column(Modifier.frostedScrollEdges().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 56.dp)) {
                        DestructiveConfirmation(ImpoIcons.Trash2, stringResource(R.string.profile_gadget_remove_1_s_question, gadget.name),
                            stringResource(R.string.profile_gadget_remove_1_s_from_your, gadget.name),
                            if (managing) stringResource(R.string.profile_gadget_removing) else stringResource(R.string.profile_gadget_remove_gadget), managing,
                            onConfirm = { vm.removeGadget(gadget) { selected = null; management = "details" } }, onCancel = details,
                            confirmTag = "gadget.remove.confirm", error = state.errors["gadgetManagement"])
                    }
                }
            }
            else -> {
                BackHandler(onBack = closePage)
                val canShare = !gadget.isMember && state.activeFamily == null
                val moveGroups = state.contexts.filter { it.isFamily }.takeIf { canShare && state.familyVisible }.orEmpty()
                val moveArea = "gadgetMove.${gadget.pairingId}"
                val moving = moveArea in state.busy
                val moveLabel = if (moveGroups.isEmpty()) null else stringResource(R.string.parity_move_to_group)
                var sharing by rememberSaveable(state.account?.contextScope, gadget.pairingId) { mutableStateOf(false) }
                var sent by rememberSaveable(state.account?.contextScope, gadget.pairingId) { mutableStateOf(false) }
                val share = { vm.dismissError("gadgetShare"); sent = false; sharing = true }
                var choosingGroup by rememberSaveable(state.account?.contextScope, gadget.pairingId) { mutableStateOf(false) }
                val move = { choosingGroup = true }
                GadgetDetailsDialog(gadget, "gadgetConversation" in state.busy, state.errors["gadgetConversation"],
                    dismiss = closePage,
                    rename = { vm.dismissError("gadgetManagement"); name = gadget.name; management = "rename" },
                    remove = { vm.dismissError("gadgetManagement"); management = "remove" },
                    open = { vm.openGadget(gadget) { vm.refreshGadgets(explicit = true) } }, stale = stale,
                    live = if (state.groupWaiting) null else ({ go("gadget-live/${gadget.pairingId}") }),
                    refresh = { vm.refreshGadgets(explicit = true) },
                    callTarget = ai.impo.client.ConversationCallTarget.page(taskId = gadget.conversation?.taskId, name = gadget.name, family = state.activeFamily != null), callGo = go,
                    conversation = { GadgetConversationTab(vm, state, gadget, stale, back = closePage, openBrowser = { go("browser") }) }, keptConversation = keptConversations,
                    share = share.takeIf { canShare }, moveLabel = moveLabel, move = move, moving = moving,
                    status = {
                        if (sent) Text(InviteSentNotice, style = MaterialTheme.typography.bodyMedium, color = Muted, modifier = Modifier.testTag("gadget.share.sent"))
                        ErrorNotice(state.errors[moveArea])
                    },
                    sharing = if (canShare) ({
                        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                            if (moveLabel != null) SecondaryCapsule(
                                if (moving) stringResource(R.string.group_settings_moving) else moveLabel, move,
                                Modifier.testTag("gadget.moveToFamily"), enabled = !moving, icon = ImpoIcons.Users)
                            GadgetSharingSection(vm, state, gadget, share)
                        }
                    }) else null,
                    leave = if (gadget.isMember && gadget.share?.membershipId != null) ({ vm.dismissError("gadgetManagement"); leaving = true }) else null,
                    leaveError = state.errors["gadgetManagement"].takeIf { gadget.isMember }, leaving = managing)
                if (canShare && sharing) ShareGadgetDialog(vm, state, gadget, close = { sharing = false }, sent = { sharing = false; sent = true })
                if (choosingGroup && moveGroups.isNotEmpty() && LocalTabVisible.current) {
                    MoveGadgetConfirmation(gadget.name, moveGroups, { choosingGroup = false }) { group ->
                        choosingGroup = false
                        vm.moveGadgetToFamily(gadget, group.ownerId, closePage)
                    }
                }
            }
        }
        return
    }
    fun show(value: Gadget) {
        vm.dismissError("gadgetManagement"); vm.dismissError("gadgetConversation")
        management = "details"; selected = value.pairingId
    }
    val moved by vm.movedGadget.collectAsStateWithLifecycle()
    val chinese = chineseInterface()
    val products = rememberGadgetShopProducts()
    val shopReading by GadgetShopStore.refreshing.collectAsStateWithLifecycle()
    val visible = LocalTabVisible.current
    GadgetShopRefresh(visible, 30, enabled = visible)
    if (buildingOwn) {
        BackHandler { buildingOwn = false }
        Column(Modifier.fillMaxSize()) {
            PageHeader(stringResource(R.string.gadget_shop_build_your_own), back = { buildingOwn = false }, space = state.spaceName)
            Column(Modifier.frostedScrollEdges().verticalScroll(rememberScrollState()).padding(horizontal = 24.dp, vertical = 8.dp).testTag("gadgets.buildYourOwn.page")) {
                GadgetsIntroduction(setup = null)
            }
        }
        return
    }
    val heading: @Composable () -> Unit = { PageHeading(stringResource(R.string.profile_gadget_a_space_for_each_gadget), eyebrow = stringResource(R.string.common_gadgets), subtitle = stringResource(R.string.profile_gadget_keep_its_task_connection_and)) }
    val refreshScope = rememberCoroutineScope()
    Column(Modifier.fillMaxSize()) {
        PageHeader(stringResource(R.string.common_gadgets), back = listBack, space = state.spaceName, actions = { GlassCircleButton(ImpoIcons.Plus, stringResource(R.string.profile_gadget_set_up_a_gadget), { setup = true }) })
        ErrorNotice(state.errors["gadgetConversation"])
        PullToRefreshBox(isRefreshing = "gadgets" in state.busy || shopReading, onRefresh = {
            vm.refreshGadgets(explicit = true)
            refreshScope.launch { GadgetShopStore.refresh(context, 0) }
        }, modifier = Modifier.fillMaxSize()) {
        LazyColumn(Modifier.frostedScrollEdges().fillMaxSize().testTag("gadgets.list"), contentPadding = PaddingValues(start = 24.dp, end = 24.dp, top = 8.dp, bottom = 32.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
            if (!chinese) item { heading() }
            moved?.takeIf { it.scope == state.account?.contextScope }?.let { notice -> item(key = "moved") {
                MovedGadgetNotice(notice, switch = { vm.movedGadget.value = null; vm.switchContext(notice.group) }) { vm.movedGadget.value = null }
            } }
            if (state.gadgetInvites.isNotEmpty()) item(key = "invites") { GadgetInvitesSection(vm, state) }
            state.errors["gadgets"]?.let { item { LoadFailureCard(it, vm::retryGadgets) } }
            if (state.gadgetsIncomplete && state.errors["gadgets"] == null) item(key = "incomplete") { LoadFailureCard(stringResource(R.string.gadgets_incomplete), vm::retryGadgets) }
            if (!state.gadgetsLoaded && state.errors["gadgets"] == null) {
                item { Text(stringResource(R.string.profile_gadget_loading_gadgets), color = Muted, style = MaterialTheme.typography.bodyMedium) }
                items(3) { SkeletonCard() }
            }
            if (!chinese && state.gadgetsLoaded && !state.gadgetsIncomplete && state.gadgets.isEmpty()) item {
                GadgetsIntroduction(setup = { setup = true })
            }
            if (chinese) {
                if (products.isNotEmpty()) item(key = "shop") { GadgetShopSection(products) }
                item(key = "setup") {
                    PrimaryCapsule(stringResource(R.string.gadgets_introduction_set_up_a_gadget), { setup = true }, Modifier.testTag("gadgets.setup"), icon = ImpoIcons.Plus)
                }
                if (state.gadgets.isNotEmpty()) item(key = "heading") { heading() }
            }
            items(state.gadgets, key = { it.pairingId }) { value ->
                Row(Modifier.fillMaxWidth().impoReadingCard().heightIn(min = 60.dp).clip(RoundedCornerShape(22.dp)).clickable { show(value) }.testTag("gadget.${value.pairingId}").padding(vertical = 10.dp, horizontal = 12.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(ImpoIcons.Waypoints, null, Modifier.size(20.dp), tint = QuietIcon)
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(value.name, style = MaterialTheme.typography.titleMedium.copy(fontSize = 16.sp))
                        value.locationLabel?.let { Text(it, color = Muted, style = MaterialTheme.typography.labelMedium) }
                        GadgetConnectionStatus(value, Modifier.testTag("gadget.status.list.${value.pairingId}"), stale = stale)
                        Text(stringResource(R.string.profile_gadget_1_s_task_device, value.originLabel), color = Muted, style = MaterialTheme.typography.labelMedium,
                            modifier = Modifier.testTag("gadget.origin.list.${value.pairingId}"))
                        // "Shared by Ana" on a member's gadget; "Shared with 2 people" on the owner's.
                        value.shareLabel?.let { Text(it, color = Muted, style = MaterialTheme.typography.labelMedium,
                            modifier = Modifier.testTag("gadget.share.list.${value.pairingId}")) }
                    }
                    Icon(ImpoIcons.ChevronRight, null, Modifier.size(16.dp), tint = QuietIcon)
                }
            }
            if (chinese) item(key = "buildYourOwn") {
                StudyRow(stringResource(R.string.gadget_shop_build_your_own), icon = ImpoIcons.Wrench,
                    modifier = Modifier.impoReadingCard().testTag("gadgets.buildYourOwn"), onClick = { buildingOwn = true })
            }
        }
        }
    }
}

@Composable internal fun GadgetSetupHandoff(back: () -> Unit) {
    val context = LocalContext.current
    val appStore = "https://apps.apple.com/app/id6816377222"
    val qr = remember { AppDownloadQrCode.render(appStore).asImageBitmap() }
    Column(Modifier.fillMaxSize()) {
        PageHeader(stringResource(R.string.profile_gadget_set_up_a_gadget), back = back)
        Column(Modifier.frostedScrollEdges().verticalScroll(rememberScrollState()).padding(horizontal = 24.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(18.dp)) {
            PageHeading(stringResource(R.string.profile_gadget_start_with_your_iphone), eyebrow = stringResource(R.string.profile_gadget_gadget_setup))
            Image(qr, stringResource(R.string.parity_app_store_qr), Modifier.size(148.dp))
            SecondaryCapsule(stringResource(R.string.parity_open_app_store), { openWeb(context, appStore) })
            TextButton({ shareLink(context, appStore, appString(R.string.parity_open_app_store)) }) { Text(stringResource(R.string.common_share)) }
            Text(stringResource(R.string.profile_gadget_pair_your_gadget_in_the),
                style = MaterialTheme.typography.bodyMedium.copy(lineHeight = 24.sp))
            PrimaryCapsule(stringResource(R.string.gadget_setup_back_to_bluetooth), back)
            GadgetDiscoveryLinks()
        }
    }
}

@Composable private fun RenameGadget(gadget: Gadget, name: String, onName: (String) -> Unit, busy: Boolean, error: String?, stale: Boolean,
    back: () -> Unit, save: () -> Unit, remove: () -> Unit) {
    Column(Modifier.fillMaxSize()) {
        PageHeader(stringResource(R.string.profile_gadget_rename_gadget), back = back)
        Column(Modifier.frostedScrollEdges().verticalScroll(rememberScrollState()).padding(horizontal = 24.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(18.dp)) {
            PageHeading(gadget.name, eyebrow = stringResource(R.string.profile_gadget_rename_gadget))
            Row(horizontalArrangement = Arrangement.spacedBy(16.dp), verticalAlignment = Alignment.CenterVertically) {
                GadgetTile(88); GadgetConnectionStatus(gadget, stale = stale)
            }
            StudyField(stringResource(R.string.profile_gadget_name), name, onName, Modifier.testTag("gadget.name"), enabled = !busy, supporting = stringResource(R.string.profile_gadget_use_up_to_80_characters),
                isError = name.isNotEmpty() && !isValidGadgetName(name))
            ErrorNotice(error)
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                PrimaryCapsule(if (busy) stringResource(R.string.common_saving) else stringResource(R.string.profile_gadget_save_name), save, Modifier.testTag("gadget.rename.save"), enabled = !busy && isValidGadgetName(name))
                TextButton(onClick = back, enabled = !busy, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) { Text(stringResource(R.string.common_cancel), color = Ink, style = MaterialTheme.typography.labelLarge) }
            }
            HorizontalDivider(color = Border)
            StudyRow(stringResource(R.string.profile_gadget_remove_gadget), icon = ImpoIcons.Trash2, onClick = remove)
        }
    }
}

@Composable internal fun rememberKeptGadgetConversation(pairingId: String?, taskId: String?, holdAttachments: @Composable (String) -> Unit): SaveableStateHolder {
    if (pairingId != null && taskId != null) holdAttachments(taskId)
    return key(pairingId) { rememberSaveableStateHolder() }
}

/**
 * One gadget: its conversation, then the device. Every action stays reachable at large text sizes and on short screens.
 * The owner's Device page has [sharing]; a member's has no rename, remove or setup, says who shared it and offers [leave]
 * (contracts/gadget-sharing.md).
 */
@Composable internal fun GadgetDetailsDialog(gadget: Gadget, busy: Boolean, error: String?, dismiss: () -> Unit,
    rename: () -> Unit, remove: () -> Unit, open: () -> Unit, stale: Boolean = false, live: (() -> Unit)? = null,
    conversation: (@Composable ColumnScope.() -> Unit)? = null, sharing: (@Composable ColumnScope.() -> Unit)? = null,
    leave: (() -> Unit)? = null, leaveError: String? = null, leaving: Boolean = false, callTarget: ai.impo.client.ConversationCallTarget? = null, callGo: (String) -> Unit = {},
    keptConversation: SaveableStateHolder = rememberSaveableStateHolder(), refresh: (() -> Unit)? = null,
    share: (() -> Unit)? = null, moveLabel: String? = null, move: () -> Unit = {}, moving: Boolean = false, status: @Composable () -> Unit = {}) {
    val canOpen = gadget.nodeId.isNotEmpty() && !busy
    val commands = gadget.commands.orEmpty()
    // iOS GadgetDetailView's Device tab: status and Go Live, the Conversation/Device picker, Connection details,
    // commands and instructions, with Rename and Remove pinned at the bottom.
    var tab by rememberSaveable(gadget.pairingId) { mutableStateOf(if (conversation != null) "conversation" else "device") }
    var menu by remember(gadget.pairingId) { mutableStateOf(false) }
    Column(Modifier.fillMaxSize()) {
        PageHeader(gadget.name, back = dismiss, actions = {
            HeaderStopReading("gadget.header.stopReading")
            callTarget?.let { ConversationCallButton(it, callGo) }
            Box {
                GlassCircleButton(ImpoIcons.Ellipsis, stringResource(R.string.profile_gadget_options), { menu = true }, Modifier.testTag("gadget.menu"))
                DropdownMenu(menu, { menu = false }) {
                    if (refresh != null) DropdownMenuItem({ Text(stringResource(R.string.profile_gadget_refresh_gadget)) }, { menu = false; refresh() }, Modifier.testTag("gadget.refresh"))
                    if (!gadget.isMember) {
                        if (share != null) DropdownMenuItem({ Text(stringResource(R.string.gadget_sharing_share)) },
                            { menu = false; share() }, Modifier.testTag("gadget.menu.share"))
                        if (moveLabel != null) DropdownMenuItem({ Text(moveLabel) },
                            { menu = false; move() }, Modifier.testTag("gadget.menu.move"), enabled = !moving)
                        DropdownMenuItem({ Text(stringResource(R.string.profile_gadget_rename_gadget)) }, { menu = false; rename() }, enabled = !busy)
                        DropdownMenuItem({ Text(stringResource(R.string.profile_gadget_remove_gadget)) }, { menu = false; remove() }, enabled = !busy)
                    } else if (leave != null) DropdownMenuItem({ Text(stringResource(R.string.profile_gadget_leave)) }, { menu = false; leave() }, enabled = !leaving)
                }
            }
        })
        gadget.locationLabel?.let { Text(it, color = Muted, style = MaterialTheme.typography.labelMedium, modifier = Modifier.padding(horizontal = 22.dp)) }
        Column(Modifier.padding(horizontal = 22.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(Modifier.fillMaxWidth().heightIn(min = 48.dp), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                GadgetConnectionStatus(gadget, Modifier.testTag("gadget.status.details"), stale = stale)
                // Live: talk with the gadget in real time (contracts/client-protocol.md, Gadget Live). Only an online gadget can go live.
                if (live != null && gadget.online && !stale) Button(onClick = live, shape = CircleShape, modifier = Modifier.heightIn(min = 44.dp).testTag("gadget.live.open"),
                    colors = ButtonDefaults.buttonColors(containerColor = Forest, contentColor = LocalImpoColors.current.onForest)) {
                    Icon(ImpoIcons.AudioLines, null, Modifier.size(18.dp)); Spacer(Modifier.width(8.dp))
                    Text(if (gadget.live != null) stringResource(R.string.profile_gadget_join_live) else stringResource(R.string.profile_gadget_go_live), style = MaterialTheme.typography.labelLarge)
                }
            }
            if (gadget.isMember) gadget.shareLabel?.let {
                Text(it, color = Muted, style = MaterialTheme.typography.labelMedium, modifier = Modifier.testTag("gadget.sharedBy"))
            }
            SegmentedControl(listOf("conversation" to if (busy) stringResource(R.string.profile_gadget_opening) else stringResource(R.string.profile_gadget_task), "device" to stringResource(R.string.profile_gadget_device)), tab, Modifier.testTag("gadget.tabs"),
                tag = { if (it == "conversation") "gadget.open" else "gadget.device" }) {
                if (conversation != null) tab = it else if (it == "conversation" && canOpen) open()
            }
            status()
        }
        // As on iOS, the gadget opens on its conversation; Device shows the connection details below.
        if (conversation != null && tab == "conversation") { keptConversation.SaveableStateProvider("${gadget.pairingId}:${gadget.conversation?.taskId}") { conversation() }; return@Column }
        Column(Modifier.weight(1f).frostedScrollEdges().verticalScroll(rememberScrollState()).padding(horizontal = 22.dp, vertical = 16.dp).testTag("gadget.details"), verticalArrangement = Arrangement.spacedBy(24.dp)) {
            ErrorNotice(error)
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Eyebrow(stringResource(R.string.profile_gadget_connection))
                GadgetDetailLine(stringResource(R.string.profile_gadget_status)) { GadgetConnectionStatus(gadget, stale = stale) }
                GadgetDetailLine(stringResource(R.string.profile_gadget_type), Modifier.testTag("gadget.origin.details")) { Text(gadget.originLabel, style = MaterialTheme.typography.bodyMedium) }
                gadget.platform?.let { GadgetDetailLine(stringResource(R.string.profile_gadget_platform)) { Text(it, style = MaterialTheme.typography.bodyMedium) } }
                gadget.version?.let { GadgetDetailLine(stringResource(R.string.common_version)) { Text(it, style = MaterialTheme.typography.bodyMedium) } }
                Text(stringResource(R.string.profile_gadget_device_actions_use_this_gadgets), color = Muted, style = MaterialTheme.typography.bodyMedium)
                // Setting the gadget up is its owner's.
                if (!gadget.isSetUp && !gadget.isMember) Text(buildAnnotatedString {
                    append(stringResource(R.string.profile_gadget_describe_this_gadget_on_the))
                    withLink(LinkAnnotation.Url("https://impo.ai/developers/", TextLinkStyles(SpanStyle(textDecoration = TextDecoration.Underline)))) { append(stringResource(R.string.profile_gadget_impo_developer_platform)) }
                    append(stringResource(R.string.profile_gadget_to_give_the_agent_its))
                }, color = Muted, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.testTag("gadget.setup.hint"))
            }
            sharing?.invoke(this)
            // Every command the gadget accepts: the server's prototype exactly as given, then what it does.
            if (commands.isNotEmpty()) Column(Modifier.testTag("gadget.commands")) {
                Eyebrow(stringResource(R.string.profile_gadget_commands), Modifier.padding(bottom = 4.dp))
                commands.forEach { command ->
                    Column(Modifier.fillMaxWidth().padding(vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        SelectionContainer {
                            Text(command.prototype, fontFamily = FontFamily.Monospace, fontSize = 13.sp, lineHeight = 18.sp,
                                style = MaterialTheme.typography.bodyMedium, softWrap = true, modifier = Modifier.fillMaxWidth())
                        }
                        if (command.description.isNotBlank()) Text(command.description, color = Muted, style = MaterialTheme.typography.labelMedium)
                    }
                    HorizontalDivider(color = Border)
                }
            }
            gadget.events?.takeIf { it.isNotEmpty() }?.let { events ->
                Column(Modifier.testTag("gadget.events")) {
                    Eyebrow(stringResource(R.string.profile_gadget_event_triggers), Modifier.padding(bottom = 4.dp))
                    events.forEach { event ->
                        Column(Modifier.fillMaxWidth().padding(vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text(event.title, style = MaterialTheme.typography.titleMedium, color = Ink)
                            if (event.description.isNotBlank()) Text(event.description, color = Muted, style = MaterialTheme.typography.labelMedium)
                        }
                        HorizontalDivider(color = Border)
                    }
                }
            }
            gadget.instructions?.takeIf { it.isNotBlank() }?.let {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Eyebrow(appString(R.string.profile_gadget_about_this_gadget))
                    Text(it, style = MaterialTheme.typography.bodyLarge, color = Muted)
                }
            }
        }
        Column(Modifier.padding(horizontal = 22.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            if (gadget.isMember) {
                ErrorNotice(leaveError)
                if (leave != null) QuietCapsule(stringResource(R.string.profile_gadget_leave), leave, Modifier.testTag("gadget.leave"), enabled = !leaving, color = LocalImpoColors.current.destructive)
            } else {
                SecondaryCapsule(stringResource(R.string.profile_gadget_rename_gadget), { if (!busy) rename() }, Modifier.testTag("gadget.rename"), enabled = !busy)
                QuietCapsule(stringResource(R.string.profile_gadget_remove_gadget), remove, Modifier.testTag("gadget.remove"), enabled = !busy, color = LocalImpoColors.current.destructive)
            }
        }
    }
}

/** iOS GadgetDetailView's Conversation tab: the gadget's conversation in place, or the step that starts it. */
@Composable private fun ColumnScope.GadgetConversationTab(vm: AppViewModel, state: AppState, gadget: Gadget, stale: Boolean, back: () -> Unit, openBrowser: () -> Unit) {
    if (!gadget.online || stale) Text(if (stale) stringResource(R.string.profile_gadget_connection_status_is_unavailable_device) else stringResource(R.string.profile_gadget_offline_you_can_keep_talking),
        style = MaterialTheme.typography.labelMedium, color = Muted, modifier = Modifier.padding(horizontal = 22.dp).padding(top = 12.dp).testTag("gadget.offline"))
    val taskId = gadget.conversation?.taskId
    if (taskId != null) {
        OpenTaskOnce(taskId, { vm.state.value.account?.contextScope }, { vm.state.value.taskSession?.taskId }) { vm.openTask(taskId) }
        Box(Modifier.weight(1f).fillMaxWidth()) { TaskConversationScreen(vm, state, taskId, back, openBrowser, embedded = true) }
        return
    }
    val opening = "gadgetConversation" in state.busy
    Column(Modifier.weight(1f).fillMaxWidth().padding(22.dp).testTag("gadget.conversation.pending"), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(stringResource(R.string.profile_gadget_a_task_for_this_gadget), style = MaterialTheme.typography.titleLarge, color = Ink)
        Text(if (gadget.nodeId.isNotEmpty()) stringResource(R.string.profile_gadget_start_here_or_speak_to) else stringResource(R.string.profile_gadget_finish_connecting_this_gadget_to),
            style = MaterialTheme.typography.bodyLarge, color = Muted)
        if (gadget.nodeId.isNotEmpty()) PrimaryCapsule(if (opening) stringResource(R.string.profile_gadget_opening) else stringResource(R.string.profile_gadget_open_task), { vm.openGadget(gadget) { vm.refreshGadgets(explicit = true) } },
            Modifier.testTag("gadget.conversation.open"), enabled = !opening)
        state.errors["gadgetConversation"]?.let { Text(appString(R.string.profile_gadget_couldnt_open_this_task_try), style = MaterialTheme.typography.bodyMedium, color = Muted) }
    }
}

/** iOS LabeledContent in the gadget's Connection section: the label leads, the value trails. */
@Composable private fun GadgetDetailLine(label: String, modifier: Modifier = Modifier, value: @Composable () -> Unit) {
    Row(modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
        Text(label, style = MaterialTheme.typography.bodyMedium, color = Ink)
        value()
    }
}

internal val memoryFolders get() = listOf(
    Triple("personal_details", appString(R.string.profile_gadget_about_you), ImpoIcons.User), Triple("user_preferences", appString(R.string.profile_gadget_preferences), ImpoIcons.Star),
    Triple("family", appString(R.string.profile_gadget_family), ImpoIcons.Users), Triple("professional_details", appString(R.string.profile_gadget_work), ImpoIcons.Briefcase),
    Triple("hobbies", appString(R.string.profile_gadget_hobbies), ImpoIcons.Palette), Triple("travel", appString(R.string.profile_gadget_travel), ImpoIcons.Plane),
    Triple("food", appString(R.string.profile_gadget_food), ImpoIcons.Utensils), Triple("sports", appString(R.string.profile_gadget_sports), ImpoIcons.Heart),
    Triple("music", appString(R.string.profile_gadget_music), ImpoIcons.Music), Triple("entertainment", appString(R.string.profile_gadget_entertainment), ImpoIcons.Folder),
    Triple("technology", appString(R.string.profile_gadget_technology), ImpoIcons.Monitor), Triple("fashion", appString(R.string.profile_gadget_fashion), ImpoIcons.Shirt),
    Triple("milestones", appString(R.string.profile_gadget_milestones), ImpoIcons.Flag), Triple("misc", appString(R.string.profile_gadget_other), ImpoIcons.Folder),
)
internal fun memoryCategoryTitle(id: String) = memoryFolders.firstOrNull { it.first == id }?.second ?: humanStatus(id)


private object AppDownloadQrCode {
    const val QUIET_ZONE = 4
    const val MODULE = 12
    const val FOREST = 0xFF264D3D.toInt()

    fun modules(link: String): ByteMatrix = Encoder.encode(link, ErrorCorrectionLevel.H, mapOf(EncodeHintType.CHARACTER_SET to "UTF-8")).matrix

    fun finder(column: Int, row: Int, count: Int): Boolean = (row < 9 && (column < 9 || column >= count - 9)) || (row >= count - 9 && column < 9)

    fun render(link: String): Bitmap {
        val matrix = modules(link)
        val count = matrix.width
        val size = (count + QUIET_ZONE * 2) * MODULE
        val bitmap = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        canvas.drawColor(android.graphics.Color.WHITE)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = FOREST }
        fun cell(column: Int, row: Int) = RectF(((column + QUIET_ZONE) * MODULE).toFloat(), ((row + QUIET_ZONE) * MODULE).toFloat(),
            ((column + QUIET_ZONE + 1) * MODULE).toFloat(), ((row + QUIET_ZONE + 1) * MODULE).toFloat())
        for (row in 0 until count) for (column in 0 until count) {
            if (matrix.get(column, row).toInt() != 1) continue
            if (finder(column, row, count)) canvas.drawRect(cell(column, row), paint) else canvas.drawRoundRect(cell(column, row), 2f, 2f, paint)
        }
        return bitmap
    }
}

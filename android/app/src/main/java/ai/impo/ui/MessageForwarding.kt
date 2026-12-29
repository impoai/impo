package ai.impo.ui

import ai.impo.R
import ai.impo.appString
import ai.impo.client.ConversationAccess
import ai.impo.client.ConversationMessage
import ai.impo.client.ConversationRow
import ai.impo.client.ForwardRules
import ai.impo.client.MiniGameMessage
import ai.impo.client.forwardMiniGameResult
import ai.impo.client.GadgetOrigin
import ai.impo.client.MessageCommand
import ai.impo.client.OwnerContext
import ai.impo.client.UploadedAttachment
import ai.impo.client.VoiceNote
import ai.impo.client.bodyUnavailable
import ai.impo.client.conversationFiles
import ai.impo.client.otherAuthor
import ai.impo.data.AppState
import ai.impo.data.AppViewModel
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import java.util.UUID

internal class MessageForwardMenu(val forward: () -> Unit, val select: () -> Unit)

internal val LocalMessageForward = compositionLocalOf<MessageForwardMenu?> { null }

internal enum class ForwardRowMark { Open, Selected, Unavailable }

internal class ChatForward(val forwarding: MessageForwarding, val scope: String?, val source: String?, val login: String?, val self: String)

internal data class ForwardDestination(val owner: String?, val name: String)

private fun AppState.deletingGroup(owner: String?): Boolean =
    owner != null && "familyDissolve" in busy && owner.equals(family?.id, ignoreCase = true)

internal fun AppState.mayForwardTo(owner: String?): Boolean {
    if (account == null) return false
    if (owner == null) return !familyOnly
    return !deletingGroup(owner) && !groupWaits(owner) && shareSpaces.any { owner.equals(it.ownerId, ignoreCase = true) }
}

internal fun forwardItem(row: ConversationRow, agent: String, self: String, access: ConversationAccess?): ForwardRules.Item {
    val message = row.message
    val origin = message.gadget
    val record = (message.role != "user" && message.role != "assistant") || message.call != null || message.driveFile?.change != null ||
        origin is GadgetOrigin.Event || origin is GadgetOrigin.LiveSession
    val sticker = message.shownSticker
    val kind = when {
        record -> ForwardRules.Kind.Record
        sticker != null -> ForwardRules.Kind.Sticker(sticker)
        MiniGameMessage.of(message)?.canForwardResult == true -> ForwardRules.Kind.GameResult
        else -> ForwardRules.Kind.Message
    }
    val outgoing = row.outgoing
    val accepted = outgoing == null || outgoing.delivery.phase == "accepted"
    val finished = message.role != "assistant" || (message.status == "completed" && !row.open)
    val waitingForWords = message.role == "user" && message.spoken == true && message.text.isBlank()
    val placed = (message.sequence > 0 || (row.sequence ?: 0) > 0) && accepted && finished && !row.placeholder && !message.bodyUnavailable && !waitingForWords
    val files = if (message.role == "user") conversationFiles(message, outgoing) else message.files
    val text = if (message.role == "assistant") message.readableText else messageQuote(if (message.voiceNote != null || outgoing?.voice != null || outgoing?.recording != null) VoiceNote.words(message.text) else message.text).second
    val author = if (message.role == "assistant") agent else message.otherAuthor(access)?.name ?: message.author?.takeUnless { it.self }?.name ?: self
    return ForwardRules.Item(message.id, kind, text, author, files.mapNotNull { ForwardRules.attachmentId(it.fileId) }, files.map { it.name }, placed)
}

internal class MessageForwarding {
    data class Pick(val id: String, val items: List<ForwardRules.Item>, val sourceOwner: String?, val login: String)
    data class Notice(val id: String, val owner: String, val name: String, val login: String)
    data class PersonalDraft(val login: String?, val quote: String, val attachments: List<UploadedAttachment>, val dropped: Int)

    var selection by mutableStateOf(ForwardRules.Selection())
        private set
    private var selectionScope by mutableStateOf<String?>(null)
    var limitReached by mutableStateOf(false)
    var pick by mutableStateOf<Pick?>(null)
    var sending by mutableStateOf<String?>(null)
        private set
    var failed by mutableStateOf<String?>(null)
        private set
    var notice by mutableStateOf<Notice?>(null)
    val personalDraft = MutableStateFlow<PersonalDraft?>(null)
    var items: List<ForwardRules.Item> = emptyList()
    var messages: Map<String, ConversationMessage> = emptyMap()

    fun selecting(scope: String?): Boolean = selection.isActive && selectionScope == scope

    fun forward(chosen: List<ForwardRules.Item>, source: String?, login: String?) {
        val items = chosen.filter { it.isSelectable }
        if (items.isEmpty() || sending != null || login == null) return
        failed = null
        pick = Pick(UUID.randomUUID().toString().lowercase(), items, source, login)
    }

    fun select(item: ForwardRules.Item, scope: String?) {
        selection = ForwardRules.Selection().start(item)
        selectionScope = scope
        limitReached = false
    }

    fun toggle(item: ForwardRules.Item) {
        val (next, change) = selection.toggle(item)
        selection = next
        limitReached = change == ForwardRules.Change.Full
    }

    fun keep(visible: Set<String>) {
        if (selection.isActive) selection = selection.keep(visible)
    }

    fun cancel() {
        if (selection.isActive) selection = selection.end()
        selectionScope = null
        limitReached = false
    }

    fun reset() {
        cancel()
        pick = null
        sending = null
        failed = null
        notice = null
        personalDraft.value = null
        items = emptyList()
        messages = emptyMap()
    }

    fun forwardSelected(source: String?, login: String?) = forward(ForwardRules.ordered(selection.ids, items), source, login)

    fun selectedMessages(): List<ConversationMessage> = items.filter { it.id in selection }.mapNotNull { messages[it.id] }

    fun canDeleteSelected(deletable: (ConversationMessage) -> Boolean): Boolean =
        ForwardRules.canDelete(selection.ids) { id -> messages[id]?.let(deletable) == true }

    fun send(pick: Pick, destination: ForwardDestination, vm: AppViewModel) {
        if (sending != null || this.pick?.id != pick.id) return
        sending = pick.id
        failed = null
        vm.viewModelScope.launch {
            fun checkDestination() {
                val current = vm.state.value
                if (sending != pick.id || current.account?.requestScope != pick.login || vm.auth.state.value.account?.requestScope != pick.login)
                    throw CancellationException()
                check(current.mayForwardTo(destination.owner))
            }
            try {
                checkDestination()
                val owner = destination.owner
                if (owner != null) {
                    val client = vm.forwardClient(owner) ?: throw IllegalStateException()
                    for (message in ForwardRules.outgoing(pick.items, pick.id)) {
                        checkDestination()
                        val resultId = message.gameMessageId
                        if (resultId != null) {
                            client.forwardMiniGameResult(checkNotNull(pick.sourceOwner), resultId, message.clientMessageId)
                            continue
                        }
                        val ids = if (message.attachmentIds.isEmpty()) emptyList()
                            else client.copyAttachments(message.attachmentIds, pick.sourceOwner).map { it.attachment.id }
                        checkDestination()
                        val sticker = message.sticker
                        client.sendGroupMessage(if (sticker != null) MessageCommand(message.clientMessageId, message.text.ifBlank { sticker }, sticker = sticker)
                            else MessageCommand(message.clientMessageId, message.text, attachmentIds = ids))
                    }
                    checkDestination()
                    notice = Notice(pick.id, owner, destination.name, pick.login)
                    if (vm.state.value.activeFamily?.ownerId.equals(owner, ignoreCase = true)) vm.syncMessages()
                } else {
                    val files = ForwardRules.composerFiles(pick.items)
                    val client = vm.forwardClient(null) ?: throw IllegalStateException()
                    val copies = if (files.ids.isEmpty()) emptyList() else client.copyAttachments(files.ids, pick.sourceOwner)
                    checkDestination()
                    val quote = ForwardRules.quote(pick.items) { author, text -> appString(R.string.group_list_sender_message, author, text) }
                    personalDraft.value = PersonalDraft(pick.login, quote, copies.map { it.attachment }, files.dropped)
                    vm.openGroup(null)
                }
                if (this@MessageForwarding.pick?.id == pick.id) this@MessageForwarding.pick = null
                cancel()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                if (sending == pick.id) failed = pick.id
            } finally {
                if (sending == pick.id) sending = null
            }
        }
    }
}

@Composable internal fun ForwardSelectable(mark: ForwardRowMark?, label: String, toggle: () -> Unit, content: @Composable () -> Unit) {
    val latestToggle by rememberUpdatedState(toggle)
    Box {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (mark != null) ForwardCheckMark(mark == ForwardRowMark.Selected, Modifier.alpha(if (mark == ForwardRowMark.Unavailable) 0f else 1f))
            Box(Modifier.weight(1f).then(if (mark == ForwardRowMark.Open || mark == ForwardRowMark.Selected) Modifier.clearAndSetSemantics { } else Modifier)) { content() }
        }
        when (mark) {
            null -> Unit
            ForwardRowMark.Unavailable -> Box(Modifier.matchParentSize().pointerInput(Unit) { detectTapGestures { } }.clearAndSetSemantics { })
            else -> Box(Modifier.matchParentSize().toggleable(mark == ForwardRowMark.Selected, role = Role.Checkbox) { latestToggle() }
                .semantics { contentDescription = label }.testTag("chat.message.select"))
        }
    }
}

@Composable internal fun ForwardCheckMark(selected: Boolean, modifier: Modifier = Modifier) {
    val colors = LocalImpoColors.current
    Box(modifier.width(28.dp).clearAndSetSemantics { }, contentAlignment = Alignment.Center) {
        Box(Modifier.size(22.dp).clip(CircleShape).then(if (selected) Modifier.background(colors.forest) else Modifier.border(1.5.dp, colors.borderStrong, CircleShape)),
            contentAlignment = Alignment.Center) {
            if (selected) Icon(ImpoIcons.Check, null, Modifier.size(13.dp), tint = colors.onForest)
        }
    }
}

@Composable internal fun ForwardSelectionHeader(count: Int, cancel: () -> Unit) {
    Box(Modifier.fillMaxWidth().heightIn(min = 60.dp).padding(horizontal = 8.dp, vertical = 8.dp).testTag("chat.forward.selection")) {
        TextButton(cancel, Modifier.align(Alignment.CenterStart).heightIn(min = 44.dp).testTag("chat.forward.selection.cancel")) {
            Text(stringResource(R.string.common_cancel), color = Ink)
        }
        Text(stringResource(R.string.forward_selected_count, count), Modifier.align(Alignment.Center).semantics { heading() }.testTag("chat.forward.selection.count"),
            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold), color = Ink)
    }
}

@Composable internal fun ForwardSelectionBar(vm: AppViewModel, state: AppState, forwarding: MessageForwarding, modifier: Modifier = Modifier) {
    val colors = LocalImpoColors.current
    val count = forwarding.selection.ids.size
    val canDelete = forwarding.canDeleteSelected(state::canDeleteMessage)
    var confirming by remember { mutableStateOf(false) }
    Column(modifier.fillMaxWidth().background(Paper).pointerInput(Unit) { detectTapGestures { } }.padding(horizontal = 18.dp, vertical = 6.dp)
        .testTag("chat.forward.bar"), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (forwarding.limitReached) Text(stringResource(R.string.forward_limit), Modifier.fillMaxWidth().testTag("chat.forward.limit"),
            style = MaterialTheme.typography.labelMedium, color = Muted, textAlign = TextAlign.Center)
        Row(Modifier.fillMaxWidth().heightIn(min = 56.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            SecondaryCapsule(stringResource(R.string.forward_action), { forwarding.forwardSelected(state.activeFamily?.ownerId, state.account?.requestScope) },
                Modifier.weight(1f).testTag("chat.forward.bar.forward"), enabled = count > 0, icon = ImpoIcons.Send)
            SecondaryCapsule(stringResource(R.string.common_delete), { confirming = true }, Modifier.weight(1f).testTag("chat.forward.bar.delete"),
                enabled = canDelete, icon = ImpoIcons.Trash2)
        }
    }
    if (confirming && LocalTabVisible.current) AlertDialog(onDismissRequest = { confirming = false },
        title = { Text(if (count == 1) stringResource(R.string.forward_delete_one_title) else stringResource(R.string.forward_delete_title, count)) },
        text = { Text(stringResource(if (count == 1) R.string.message_delete_confirm else R.string.forward_delete_body)) },
        confirmButton = { TextButton({
            confirming = false
            vm.deleteMessages(forwarding.selectedMessages().filter(state::canDeleteMessage))
            forwarding.cancel()
        }, Modifier.testTag("chat.forward.delete.confirm")) { Text(stringResource(R.string.common_delete), color = colors.destructive) } },
        dismissButton = { TextButton({ confirming = false }) { Text(stringResource(R.string.common_cancel)) } })
}

@Composable internal fun ForwardNotice(vm: AppViewModel, state: AppState, forwarding: MessageForwarding) {
    val notice = forwarding.notice?.takeIf { it.login == state.account?.requestScope } ?: return
    val colors = LocalImpoColors.current
    LaunchedEffect(notice.id) {
        kotlinx.coroutines.delay(5_000)
        if (forwarding.notice?.id == notice.id) forwarding.notice = null
    }
    Box(Modifier.fillMaxWidth().padding(vertical = 5.dp), contentAlignment = Alignment.Center) {
        Row(Modifier.heightIn(min = 44.dp).clip(RoundedCornerShape(16.dp)).background(colors.raisedPaper).border(1.dp, colors.border, RoundedCornerShape(16.dp))
            .clickable(role = Role.Button) {
                forwarding.notice = null
                val current = vm.state.value
                if (current.account?.requestScope != notice.login || vm.auth.state.value.account?.requestScope != notice.login) return@clickable
                val group = current.shareSpaces.firstOrNull { it.ownerId.equals(notice.owner, ignoreCase = true) } ?: return@clickable
                vm.openGroup(current.contexts.firstOrNull { it.isFamily && it.ownerId.equals(notice.owner, ignoreCase = true) } ?: OwnerContext(notice.owner, "family", group.name))
            }.padding(horizontal = 14.dp, vertical = 8.dp).testTag("chat.forward.notice"),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Icon(ImpoIcons.CircleCheck, null, Modifier.size(16.dp), tint = colors.success)
            Text(stringResource(R.string.forward_sent_to, notice.name), style = MaterialTheme.typography.labelMedium, color = Ink, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Icon(ImpoIcons.ChevronRight, null, Modifier.size(14.dp), tint = colors.icon)
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable internal fun ForwardSheet(vm: AppViewModel, state: AppState, forwarding: MessageForwarding) {
    val pick = forwarding.pick?.takeIf { it.login == state.account?.requestScope } ?: return
    if (!LocalTabVisible.current) return
    var chosen by remember(pick.id) { mutableStateOf<ForwardDestination?>(null) }
    var search by remember(pick.id) { mutableStateOf("") }
    val sending = forwarding.sending == pick.id
    val sheet = rememberModalBottomSheetState(skipPartiallyExpanded = true, confirmValueChange = { it != SheetValue.Hidden || forwarding.sending != pick.id })
    ModalBottomSheet(onDismissRequest = { if (forwarding.sending != pick.id) forwarding.pick = null }, sheetState = sheet, containerColor = Paper, contentColor = Ink) {
        val destination = chosen?.takeIf { sending || state.mayForwardTo(it.owner) }
        LaunchedEffect(destination) { if (destination == null) chosen = null }
        if (destination == null) ForwardDestinations(state, search, { search = it }, { forwarding.pick = null }) { chosen = it }
        else ForwardConfirmation(pick, destination, sending, forwarding.failed == pick.id, back = { chosen = null }) { forwarding.send(pick, destination, vm) }
    }
}

@Composable private fun ForwardDestinations(state: AppState, search: String, change: (String) -> Unit, cancel: () -> Unit, choose: (ForwardDestination) -> Unit) {
    val mine = ForwardDestination(null, stringResource(R.string.forward_my_impo))
    val showsMine = !state.familyOnly && GroupListRules.matches(search, mine.name, emptyList())
    val groups = GroupListRules.sort(state.shareSpaces).filter { it.ownerId != null && GroupListRules.matches(search, it.name, emptyList()) }
    Column(Modifier.fillMaxWidth().padding(start = 12.dp, end = 12.dp, bottom = 24.dp).testTag("chat.forward.sheet")) {
        Row(Modifier.fillMaxWidth().padding(start = 12.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(stringResource(R.string.forward_to), Modifier.weight(1f).semantics { heading() },
                style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold), color = Ink)
            TextButton(cancel, Modifier.heightIn(min = 44.dp).testTag("chat.forward.cancel")) { Text(stringResource(R.string.common_cancel), color = Ink) }
        }
        OutlinedTextField(search, change, Modifier.fillMaxWidth().padding(horizontal = 4.dp).testTag("chat.forward.search"), singleLine = true,
            placeholder = { Text(stringResource(R.string.nav_shell_search_groups)) }, leadingIcon = { Icon(ImpoIcons.Search, null, Modifier.size(18.dp), tint = Muted) },
            trailingIcon = if (search.isEmpty()) null else ({ IconButton({ change("") }) { Icon(ImpoIcons.X, stringResource(R.string.nav_shell_clear_search), Modifier.size(16.dp), tint = Muted) } }),
            shape = RoundedCornerShape(22.dp))
        Spacer(Modifier.height(8.dp))
        LazyColumn(Modifier.fillMaxWidth().heightIn(max = 520.dp)) {
            if (showsMine) item(key = "mine") {
                ForwardDestinationRow(state, mine, stringResource(R.string.nav_shell_just_you_and_1, state.profile.agentName), enabled = true) { choose(mine) }
            }
            items(groups, key = { it.key }) { space ->
                val reason = when {
                    state.deletingGroup(space.ownerId) -> stringResource(R.string.common_deleting)
                    state.groupWaits(space.ownerId) -> GroupWaitingText.reason
                    else -> null
                }
                val destination = ForwardDestination(space.ownerId, space.name)
                ForwardDestinationRow(state, destination, reason, enabled = reason == null) { choose(destination) }
            }
            if (!showsMine && groups.isEmpty()) item(key = "none") {
                Text(stringResource(R.string.nav_shell_no_matching_groups), Modifier.padding(16.dp), style = MaterialTheme.typography.bodyMedium, color = Muted)
            }
        }
    }
}

@Composable private fun ForwardDestinationRow(state: AppState, destination: ForwardDestination, detail: String?, enabled: Boolean, onClick: () -> Unit) {
    val tag = destination.owner?.let { "chat.forward.destination.${it.lowercase()}" } ?: "chat.forward.destination.personal"
    Row(Modifier.fillMaxWidth().heightIn(min = 64.dp).clip(RoundedCornerShape(12.dp)).clickable(enabled = enabled, role = Role.Button, onClick = onClick)
        .semantics(mergeDescendants = true) { if (!enabled && detail != null) stateDescription = detail }.testTag(tag).padding(horizontal = 12.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Box(Modifier.width(48.dp), contentAlignment = Alignment.CenterStart) { GroupListPicture(state, destination.owner, 40.dp) }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(1.dp)) {
            Text(destination.name, style = MaterialTheme.typography.bodyLarge, color = if (enabled) Ink else Muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (detail != null) Text(detail, style = MaterialTheme.typography.labelMedium, color = Muted, maxLines = 2)
        }
    }
}

@Composable private fun ForwardConfirmation(pick: MessageForwarding.Pick, destination: ForwardDestination, sending: Boolean, failed: Boolean, back: () -> Unit, send: () -> Unit) {
    val personal = destination.owner == null
    Column(Modifier.fillMaxWidth().padding(start = 12.dp, end = 12.dp, bottom = 24.dp).testTag("chat.forward.confirm"), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            IconButton(back, Modifier.size(44.dp).testTag("chat.forward.back"), enabled = !sending) {
                Icon(ImpoIcons.ChevronLeft, stringResource(R.string.common_back), Modifier.size(18.dp), tint = Ink)
            }
            Text(destination.name, Modifier.weight(1f).semantics { heading() }, style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                color = Ink, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        ForwardPreview(pick.items)
        if (failed) Text(stringResource(R.string.forward_failed), style = MaterialTheme.typography.labelMedium, color = LocalImpoColors.current.destructive,
            modifier = Modifier.testTag("chat.forward.failed"))
        val label = when {
            sending && personal -> stringResource(R.string.forward_opening)
            sending -> stringResource(R.string.forward_forwarding)
            personal -> stringResource(R.string.forward_continue_my_impo)
            else -> stringResource(R.string.common_send)
        }
        PrimaryCapsule(label, send, Modifier.testTag("chat.forward.send"), enabled = !sending)
    }
}

@Composable private fun ForwardPreview(items: List<ForwardRules.Item>) {
    val colors = LocalImpoColors.current
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(colors.raisedPaper).border(1.dp, colors.border, RoundedCornerShape(16.dp))
        .padding(12.dp).semantics(mergeDescendants = true) { }.testTag("chat.forward.preview"), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        if (items.size > 1) Text(stringResource(R.string.forward_message_count, items.size), style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold), color = Muted)
        items.take(3).forEach { item ->
            val shown = listOf(ForwardRules.oneLine(item.text), item.fileNames.joinToString(", ")).filter { it.isNotEmpty() }.joinToString(" · ")
            Text(if (items.size > 1) stringResource(R.string.group_list_sender_message, item.author, shown) else shown,
                style = MaterialTheme.typography.bodyMedium, color = Ink, maxLines = if (items.size > 1) 1 else 4, overflow = TextOverflow.Ellipsis)
        }
        if (items.size > 3) Text("…", style = MaterialTheme.typography.bodyMedium, color = Muted, textAlign = TextAlign.Start)
    }
}

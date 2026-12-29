package ai.impo.ui

import ai.impo.FamilyText
import ai.impo.R
import ai.impo.appString
import ai.impo.client.AccountChangedException
import ai.impo.client.GroupCode
import ai.impo.client.Family
import ai.impo.client.familyInstant
import ai.impo.client.refusesKeptState
import ai.impo.data.AppState
import ai.impo.data.AppViewModel
import ai.impo.data.mayInvite
import ai.impo.familyError
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.time.Duration
import java.time.Instant

@OptIn(ExperimentalMaterial3Api::class)
@Composable internal fun FamilyInviteSheet(vm: AppViewModel, state: AppState, family: Family, afterCreation: Boolean = false, note: String? = null, dismiss: () -> Unit) {
    key(state.account?.contextScope, family.id, family.name) {
        val context = LocalContext.current
        val scope = rememberCoroutineScope()
        val accountId = state.account?.id.orEmpty()
        val allowed = state.mayInvite(family.id)
        val currentGroup = state.family?.takeIf { it.id == family.id } ?: family
        val full = currentGroup.members > currentGroup.memberLimit
        val canText = remember(context) { PersonInviteInput.canSendText(context) }
        var code by remember { mutableStateOf(vm.keptInviteCodes.shown(accountId, family.id)) }
        var resetting by remember { mutableStateOf(false) }
        var requesting by remember { mutableStateOf(false) }
        var working by remember { mutableStateOf(false) }
        var confirmReset by remember { mutableStateOf(false) }
        var loadError by remember { mutableStateOf<String?>(null) }
        var actionError by remember { mutableStateOf<String?>(null) }
        var feedback by remember { mutableStateOf<String?>(null) }
        var choosing by rememberSaveable { mutableStateOf(false) }
        val busy = working || resetting
        val blocksDismiss by rememberUpdatedState(busy)
        LaunchedEffect(allowed) { if (!allowed) dismiss() }

        suspend fun load(reset: Boolean) {
            if (requesting || !allowed) return
            requesting = true
            resetting = reset
            actionError = null
            feedback = null
            loadError = null
            try {
                val fresh = vm.requestFamilyCode(family.id, reset)
                if (!fresh.isCurrent()) {
                    code = null
                    loadError = appString(R.string.group_invite_couldnt_read_the_invite_expiration)
                    return
                }
                vm.keptInviteCodes.keep(accountId, family.id, fresh)
                code = fresh
            } catch (_: AccountChangedException) { dismiss() }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (failure: Exception) {
                if (refusesKeptState(failure) || reset) {
                    vm.keptInviteCodes.refused(accountId, family.id)
                    code = null
                }
                if (code == null || reset) loadError = familyError(failure, state.personalSetUp)
            } finally { requesting = false; resetting = false }
        }

        fun use(invite: GroupCode, copy: Boolean) {
            if (busy || full || vm.state.value.account?.contextScope != state.account?.contextScope || !vm.state.value.mayInvite(family.id)) return
            if (vm.keptInviteCodes.shown(accountId, family.id) != invite) {
                scope.launch { load(reset = false) }
                return
            }
            actionError = null
            feedback = null
            val message = InviteText.short(family.name, invite)
            if (copy) {
                try {
                    vm.copyFamilyInviteLink(message)
                    feedback = appString(R.string.group_invite_copied)
                } catch (_: Exception) { actionError = appString(R.string.group_invite_couldnt_copy_the_link_please) }
            } else if (!openInviteText(context, null, message)) {
                actionError = appString(R.string.group_invite_couldnt_share_the_invite_please)
            }
        }

        LaunchedEffect(Unit) { load(reset = false) }
        LaunchedEffect(code) {
            val expiry = familyInstant(code?.expiresAt) ?: return@LaunchedEffect
            delay(Duration.between(Instant.now(), expiry).toMillis().coerceAtLeast(0) + 100)
            if (!expiry.isAfter(Instant.now())) scope.launch { code = null; load(reset = false) }
        }
        val sheet = rememberModalBottomSheetState(skipPartiallyExpanded = true, confirmValueChange = { it != SheetValue.Hidden || !blocksDismiss })
        ModalBottomSheet(onDismissRequest = { if (!busy) dismiss() }, sheetState = sheet,
            containerColor = Paper, contentColor = Ink, modifier = Modifier.testTag("family.invite.sheet")) {
            BackHandler(choosing) { if (!busy) choosing = false }
            Column(Modifier.fillMaxWidth().fillMaxHeight().imePadding()) {
                PageHeader(appString(if (choosing) R.string.invite_choose_people else R.string.group_invite_title), back = when {
                    choosing -> ({ if (!busy) choosing = false })
                    afterCreation -> null
                    else -> ({ if (!busy) dismiss() })
                }) {
                    if (afterCreation) TextButton({ if (!busy) dismiss() }, Modifier.heightIn(min = 44.dp).testTag("family.invite.later"), enabled = !busy) {
                        Text(appString(R.string.common_later), color = Forest)
                    }
                }
                if (choosing) {
                    InvitePeoplePicker(vm, state, currentGroup, working, onWorking = { working = it },
                        modifier = Modifier.weight(1f).fillMaxWidth())
                } else Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()).padding(start = 20.dp, end = 20.dp, top = 8.dp, bottom = 28.dp)
                    .testTag("family.invite.codePage"), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    note?.let { BoostCreatedNote(it) }
                    val invite = code?.takeIf { allowed }
                    val date = familyDate(invite?.expiresAt)
                    if (invite != null && date != null) {
                        Column(Modifier.fillMaxWidth().invitePaper().padding(20.dp), horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text(family.name, style = MaterialTheme.typography.titleMedium, color = Ink, textAlign = TextAlign.Center)
                            Text(appString(R.string.group_invite_code_title), style = MaterialTheme.typography.labelMedium, color = Muted)
                            SelectionContainer {
                                Text(invite.value, style = MaterialTheme.typography.headlineSmall.copy(fontFamily = FontFamily.Monospace,
                                    fontWeight = FontWeight.SemiBold, letterSpacing = 2.sp), color = Ink, modifier = Modifier.testTag("family.invite.code"))
                            }
                        }
                        if (full) StatusLine(appString(R.string.invite_group_full), attention = true)
                        PrimaryCapsule(appString(if (canText) R.string.group_invite_person_send_a_text else R.string.group_invite_share_invite),
                            { use(invite, copy = false) }, Modifier.testTag("family.invite.text"), enabled = !busy && !full,
                            icon = if (canText) ImpoIcons.MessageCircle else ImpoIcons.Share)
                        SecondaryCapsule(appString(R.string.group_invite_copy), { use(invite, copy = true) },
                            Modifier.testTag("family.invite.copy"), enabled = !busy && !full, icon = ImpoIcons.Copy)
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            Text(FamilyText.inviteHint(date), style = MaterialTheme.typography.labelMedium, color = Muted, modifier = Modifier.weight(1f))
                            TextButton({ confirmReset = true }, Modifier.testTag("family.invite.reset"), enabled = !busy && !requesting) {
                                Text(appString(R.string.group_invite_new_code), color = Forest)
                            }
                        }
                    } else if (requesting || loadError == null) {
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.testTag("family.invite.loading")) {
                            ImpoLoadingIndicator(Modifier.size(24.dp), appString(R.string.group_invite_loading))
                            Text(appString(R.string.group_invite_loading), style = MaterialTheme.typography.bodyMedium, color = Muted)
                        }
                    } else {
                        PrimaryCapsule(appString(R.string.common_try_again), { scope.launch { load(reset = false) } }, Modifier.testTag("family.invite.retry"))
                    }
                    loadError?.let { StatusLine(it, attention = true) }
                    actionError?.let { StatusLine(it, attention = true) }
                    feedback?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = Muted,
                        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }) }
                    InviteEntryRow(ImpoIcons.Users, appString(R.string.invite_choose_people), appString(R.string.invite_search),
                        Modifier.testTag("invite.choosePeople"), enabled = !busy) { choosing = true }
                }
            }
            if (confirmReset) AlertDialog(onDismissRequest = { confirmReset = false }, title = { Text(appString(R.string.group_invite_make_a_new_code_question)) },
                text = { Text(appString(R.string.group_invite_reset_warning)) },
                confirmButton = { TextButton({ confirmReset = false; scope.launch { load(reset = true) } }, Modifier.testTag("family.invite.reset.confirm")) {
                    Text(appString(R.string.group_invite_new_code), color = LocalImpoColors.current.destructive)
                } },
                dismissButton = { TextButton({ confirmReset = false }, Modifier.testTag("family.invite.reset.cancel")) { Text(appString(R.string.common_cancel)) } })
        }
    }
}

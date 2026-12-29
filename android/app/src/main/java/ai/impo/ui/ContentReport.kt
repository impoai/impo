package ai.impo.ui

import ai.impo.R
import ai.impo.client.AccountChangedException
import ai.impo.client.ContentReportReason
import ai.impo.client.ImageCodeAction
import ai.impo.client.REPORT_NOTE_LIMIT
import ai.impo.data.AppViewModel
import ai.impo.familyError
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

internal class ContentActions(
    val reportMessage: (String) -> Unit,
    val reportGroup: (String) -> Unit,
    val openCode: (ImageCodeAction, () -> Unit) -> Unit,
)

internal val LocalContentActions = staticCompositionLocalOf<ContentActions?> { null }

internal data class ContentReportTarget(val scope: String?, val ownerId: String?, val messageId: String?)

internal class ContentActionsHost(private val vm: AppViewModel) {
    private var reporting by mutableStateOf<ContentReportTarget?>(null)
    private var code by mutableStateOf<ImageCodeAction?>(null)

    val actions = ContentActions(
        reportMessage = { id -> vm.state.value.account?.let { reporting = ContentReportTarget(it.contextScope, it.context?.ownerId, id) } },
        reportGroup = { owner -> vm.state.value.account?.let { reporting = ContentReportTarget(it.contextScope, owner, null) } },
        openCode = { action, closeViewer ->
            if (action is ImageCodeAction.Invite) { closeViewer(); vm.openInvite(action.code) } else code = action
        },
    )

    @Composable fun Dialogs(scope: String?) {
        reporting?.let { target ->
            if (target.scope != scope) SideEffect { reporting = null }
            else key(target) { ContentReportSheet(vm, target) { reporting = null } }
        }
        code?.let { action -> key(action) { ImageCodeSheet(action) { code = null } } }
    }
}

@Composable internal fun rememberContentActionsHost(vm: AppViewModel): ContentActionsHost = remember(vm) { ContentActionsHost(vm) }

internal fun reportReasonText(reason: ContentReportReason): Int = when (reason) {
    ContentReportReason.Harassment -> R.string.report_reason_harassment
    ContentReportReason.Illegal -> R.string.report_reason_illegal
    ContentReportReason.Spam -> R.string.report_reason_spam
    ContentReportReason.Other -> R.string.report_reason_other
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable private fun ContentReportSheet(vm: AppViewModel, target: ContentReportTarget, close: () -> Unit) {
    val colors = LocalImpoColors.current
    val scope = rememberCoroutineScope()
    var reason by remember { mutableStateOf<ContentReportReason?>(null) }
    var note by remember { mutableStateOf("") }
    var sending by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var sent by remember { mutableStateOf(false) }
    fun submit() {
        val chosen = reason ?: return
        if (sending) return
        sending = true
        error = null
        scope.launch {
            try {
                vm.reportContent(target.ownerId, chosen, note, target.messageId)
                sent = true
            } catch (_: AccountChangedException) { close()
            } catch (cancelled: CancellationException) { throw cancelled
            } catch (failure: Exception) { error = familyError(failure, hasPersonal = true)
            } finally { sending = false }
        }
    }
    ModalBottomSheet(onDismissRequest = close, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true), containerColor = Paper, contentColor = Ink,
        modifier = Modifier.testTag("report.sheet")) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).imePadding().padding(horizontal = 22.dp).padding(bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)) {
            Text(stringResource(if (target.messageId == null) R.string.report_this_group else R.string.report_action), style = MaterialTheme.typography.titleLarge)
            if (sent) {
                Text(stringResource(R.string.report_received), style = MaterialTheme.typography.bodyLarge, modifier = Modifier.testTag("report.received"))
                PrimaryCapsule(stringResource(R.string.common_done), close, Modifier.testTag("report.done"))
            } else {
                Text(stringResource(R.string.report_why), style = MaterialTheme.typography.bodyMedium, color = Muted)
                Surface(color = colors.raisedPaper, shape = RoundedCornerShape(16.dp)) {
                    Column(Modifier.padding(horizontal = 14.dp)) {
                        ContentReportReason.entries.forEachIndexed { index, item ->
                            Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).clickable(role = Role.RadioButton) { reason = item }
                                .semantics { selected = reason == item }.testTag("report.reason.${item.value}"),
                                verticalAlignment = Alignment.CenterVertically) {
                                Text(stringResource(reportReasonText(item)), Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
                                if (reason == item) Icon(ImpoIcons.Check, null, Modifier.size(18.dp), tint = Forest)
                            }
                            if (index < ContentReportReason.entries.lastIndex) HorizontalDivider(color = Border)
                        }
                    }
                }
                OutlinedTextField(note, { note = it.take(REPORT_NOTE_LIMIT) }, Modifier.fillMaxWidth().testTag("report.note"), minLines = 3, maxLines = 6,
                    placeholder = { Text(stringResource(R.string.report_note_hint)) }, textStyle = MaterialTheme.typography.bodyLarge, shape = RoundedCornerShape(12.dp),
                    colors = OutlinedTextFieldDefaults.colors(focusedContainerColor = colors.raisedPaper, unfocusedContainerColor = colors.raisedPaper,
                        unfocusedBorderColor = colors.borderStrong, focusedBorderColor = colors.forest))
                error?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = colors.destructive, modifier = Modifier.testTag("report.error")) }
                PrimaryCapsule(stringResource(if (sending) R.string.common_sending else R.string.report_submit), ::submit, Modifier.testTag("report.submit"),
                    enabled = reason != null && !sending)
                Text(stringResource(R.string.report_team_only), style = MaterialTheme.typography.bodySmall, color = Muted)
            }
        }
    }
}

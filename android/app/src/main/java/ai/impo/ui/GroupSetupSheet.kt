package ai.impo.ui

import ai.impo.R
import ai.impo.client.Family
import ai.impo.client.GroupPictureUpdate
import ai.impo.client.GroupSetupResult
import ai.impo.data.AppState
import ai.impo.data.AppViewModel
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.SheetValue
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import java.util.TimeZone
import java.util.UUID

private enum class SetupStep { Scene, Plan, Done }

@OptIn(ExperimentalMaterial3Api::class)
@Composable internal fun GroupSetupSheet(vm: AppViewModel, state: AppState, group: Family, close: () -> Unit) {
    if (!LocalTabVisible.current) return
    key(state.account?.contextScope, group.id) {
        var draft by remember { mutableStateOf(GroupSetupDraft()) }
        var step by remember { mutableStateOf(SetupStep.Scene) }
        var requestId by remember { mutableStateOf(UUID.randomUUID().toString().lowercase()) }
        var result by remember { mutableStateOf<GroupSetupResult?>(null) }
        val busy = "familySetup" in state.busy
        val blocking by rememberUpdatedState(busy)
        DisposableEffect(Unit) { onDispose { vm.dismissError("familySetup") } }
        fun apply() {
            val name = draft.validName
            val picture = if (draft.picture == group.picture) GroupPictureUpdate.Keep else GroupPictureUpdate.To(draft.picture)
            val request = draft.request(requestId, name = name?.takeIf { it != group.name }, picture = picture, timeZone = TimeZone.getDefault().id) ?: return
            vm.setUpGroup(group.id, request) { done ->
                result = done
                step = SetupStep.Done
            }
        }
        val sheet = rememberModalBottomSheetState(skipPartiallyExpanded = true, confirmValueChange = { it != SheetValue.Hidden || !blocking })
        ModalBottomSheet(onDismissRequest = { if (!blocking) close() }, sheetState = sheet, containerColor = Paper, contentColor = Ink,
            modifier = Modifier.testTag("family.setup.sheet")) {
            Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).imePadding().padding(start = 20.dp, end = 20.dp, bottom = 28.dp),
                verticalArrangement = Arrangement.spacedBy(20.dp)) {
                val title = when (step) {
                    SetupStep.Scene -> stringResource(R.string.group_setup_with_scene)
                    SetupStep.Plan -> draft.template?.name ?: stringResource(R.string.group_setup_with_scene)
                    SetupStep.Done -> stringResource(R.string.group_setup_all_set)
                }
                SetupSheetHeader(title, back = if (step == SetupStep.Plan) ({ if (!blocking) step = SetupStep.Scene }) else null,
                    cancel = if (step != SetupStep.Done) ({ if (!blocking) close() }) else null)
                when (step) {
                    SetupStep.Scene -> {
                        Text(stringResource(R.string.group_setup_scene_text), style = MaterialTheme.typography.bodyMedium, color = Muted)
                        GroupSceneGrid(vm, state) { template ->
                            draft = GroupSetupDraft(name = group.name, picture = group.picture).choose(template)
                            requestId = UUID.randomUUID().toString().lowercase()
                            step = SetupStep.Plan
                        }
                    }
                    SetupStep.Plan -> GroupSetupPlan(state, draft, { change -> draft = change(draft) }, busy = busy,
                        error = state.errors["familySetup"], changeScene = { step = SetupStep.Scene }, submit = ::apply)
                    SetupStep.Done -> GroupSetupDone(vm, state, group.id, draft.template, result, stringResource(R.string.common_done), primary = close)
                }
            }
        }
    }
}

@Composable private fun SetupSheetHeader(title: String, back: (() -> Unit)? = null, cancel: (() -> Unit)? = null) {
    Box(Modifier.fillMaxWidth().heightIn(min = 52.dp)) {
        if (back != null) GlassCircleButton(ImpoIcons.ArrowLeft, stringResource(R.string.common_back), back,
            Modifier.align(Alignment.CenterStart).testTag("family.setup.back"))
        Text(title, Modifier.align(Alignment.Center).padding(horizontal = 72.dp).semantics { heading() }, textAlign = TextAlign.Center,
            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold), color = Ink)
        if (cancel != null) TextButton(cancel, Modifier.align(Alignment.CenterEnd).heightIn(min = 44.dp).testTag("family.setup.cancel")) {
            Text(stringResource(R.string.common_cancel), color = Muted)
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable internal fun GroupCreatedFlow(vm: AppViewModel, state: AppState, group: Family, dismiss: () -> Unit) {
    val outcome = remember(group.id) { vm.groupSetupOutcome.value?.takeIf { it.groupId.equals(group.id, ignoreCase = true) } }
    LaunchedEffect(group.id) { vm.groupSetupOutcome.value = null }
    var finished by remember(group.id) { mutableStateOf(false) }
    val boosted = stringResource(R.string.boost_created).takeIf { outcome?.boosted == true }
    if (outcome == null || !outcome.hasNews || finished) FamilyInviteSheet(vm, state, group, afterCreation = true, note = boosted, dismiss = dismiss)
    else if (LocalTabVisible.current) {
        val shownScope = remember(group.id) { state.account?.contextScope }
        LaunchedEffect(state.account?.contextScope) { if (state.account?.contextScope != shownScope) dismiss() }
        ModalBottomSheet(onDismissRequest = dismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true), containerColor = Paper,
            contentColor = Ink, modifier = Modifier.testTag("family.setup.allSet")) {
            Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(start = 20.dp, end = 20.dp, bottom = 28.dp),
                verticalArrangement = Arrangement.spacedBy(20.dp)) {
                SetupSheetHeader(stringResource(R.string.group_setup_all_set))
                boosted?.let { BoostCreatedNote(it) }
                GroupSetupDone(vm, state, group.id, outcome.template, outcome.result,
                    stringResource(if (outcome.invited.isEmpty()) R.string.group_location_invite_people else R.string.invite_more_people),
                    primary = { finished = true }, secondaryTitle = stringResource(R.string.group_setup_open_chat), secondary = dismiss) {
                    if (outcome.invited.isNotEmpty()) InviteOutcomeList(vm, state, group, outcome.invited, Modifier.testTag("family.setup.invited"))
                }
            }
        }
    }
}

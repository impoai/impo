package ai.impo.ui

import ai.impo.chineseInterface
import ai.impo.modelMakerName
import ai.impo.detail
import androidx.compose.ui.res.stringResource
import androidx.compose.foundation.background
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import ai.impo.R
import ai.impo.client.*
import ai.impo.data.AppState
import ai.impo.data.AppViewModel

internal data class ModelControls(val locked: Boolean, val footer: Int)

internal fun AppState.modelControls(): ModelControls {
    val editable = groupPermissions.editsAgent
    val footer = when {
        !editable -> R.string.group_rules_managers_only
        activeFamily != null -> R.string.model_only_for_group
        else -> R.string.model_only_for_personal
    }
    return ModelControls(locked = !editable || "profile" in busy, footer = footer)
}

@Composable internal fun ModelScreen(vm: AppViewModel, state: AppState, go: (String) -> Unit, back: () -> Unit) {
    val catalog by vm.modelCatalog.collectAsStateWithLifecycle()
    val debugMode by vm.debug.enabled.collectAsStateWithLifecycle()
    val inGroup = state.activeFamily != null
    val automatic = chineseInterface()
    LaunchedEffect(state.account?.contextScope, automatic) {
        vm.refreshModels()
        vm.retryProfile()
    }
    val models = visibleModelCatalog(catalog.models)
    val mode = state.profile.mode
    val savedModel = state.profile.model
    val pro = state.profile.planPro
    val controls = state.modelControls()
    val busy = "profile" in state.busy
    val locked = controls.locked || mode == null
    val selected = models?.selectedModel(savedModel)
    val refusedTo by rememberUpdatedState(if (inGroup) GroupRoutes.BOOST else "plan/power")
    LaunchedEffect(vm) { vm.powerRefused.collect { go(refusedTo) } }
    fun save(patch: ProfileUpdate) {
        if (locked || !vm.mayEditAgent(state.account?.contextScope)) return
        if ((patch.mode == "Power" || patch.model != null) && !pro) { go(if (inGroup) GroupRoutes.BOOST else "plan/power"); return }
        val choice = patch.model
        if (choice != null) vm.selectPowerModel(choice.id, adminChoice = patch.mode == "Power")
        else vm.saveProfile(state.profile.copy(mode = patch.mode ?: state.profile.mode))
    }
    fun choose(id: String, adminChoice: Boolean) {
        val choices = models ?: return
        if (adminChoice && (!debugMode || !choices.admin || inGroup)) return
        save(powerModelUpdate(if (adminChoice) id else choices.powerChoice(id), activatePower = adminChoice))
    }
    Column(Modifier.fillMaxSize()) {
        PageHeader(stringResource(R.string.common_model), back = back, space = settingsSpaceTitle(state.spaceName))
        LazyColumn(Modifier.weight(1f).frostedScrollEdges().testTag("model.page"),
            contentPadding = PaddingValues(horizontal = 22.dp, vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            if (mode != null) {
                item { FormSection(header = stringResource(R.string.model_mode)) { Column(Modifier.selectableGroup()) {
                    ModeRow(stringResource(R.string.common_balanced), stringResource(R.string.model_fast_uses_little_allowance), mode == "Balanced", locked, false) {
                        if (mode != "Balanced") save(ProfileUpdate(mode = "Balanced"))
                    }
                    FormDivider()
                    ModeRow(stringResource(if (automatic) R.string.model_pro else R.string.common_power), stringResource(R.string.model_smarter_uses_more_allowance), mode == "Power", locked, true) {
                        if (mode != "Power") save(ProfileUpdate(mode = "Power"))
                    }
                } } }
                if (inGroup && !pro) item {
                    StudyRow(stringResource(R.string.boost_for_power), icon = ImpoIcons.Zap, modifier = Modifier.impoReadingCard().testTag("model.boostForPower")) { go(GroupRoutes.BOOST) }
                }
                if (mode == "Power" && !automatic) {
                    item { Eyebrow(stringResource(R.string.model_power_model)) }
                    if (catalog.busy && models == null) item { Text(stringResource(R.string.model_loading_models), color = Muted) }
                    if (models != null && models.power.isEmpty()) item { Column { Text(stringResource(R.string.model_no_power_models_are_available), color = Muted); TextButton(vm::refreshModels) { Text(stringResource(R.string.model_reload_models)) } } }
                    models?.power?.takeIf { it.isNotEmpty() }?.let { power -> item(key = "power") { FormSection { Column(Modifier.selectableGroup()) {
                        power.forEachIndexed { index, model ->
                            if (index > 0) FormDivider()
                            ModelRow(model, selected == model.id, locked, index == 0, "model.power.${model.id}") { choose(model.id, false) }
                        }
                    } } } }
                }
                item { Text(stringResource(controls.footer), color = Muted, style = MaterialTheme.typography.bodySmall) }
                if (debugMode && models != null && models.admin && models.catalog.isNotEmpty()) {
                    item { Eyebrow(stringResource(R.string.model_all_models)) }
                    item(key = "admin") { FormSection { Column(Modifier.selectableGroup()) {
                        models.catalog.forEachIndexed { index, model ->
                            if (index > 0) FormDivider()
                            ModelRow(model, mode == "Power" && selected == model.id, locked || inGroup,
                                false, "model.admin.${model.id}", adminChoice = true) { choose(model.id, true) }
                        }
                    } } }
                    if (inGroup) item {
                        Text(stringResource(R.string.model_switch_to_personal_to_select), color = Muted, style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
            item { Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (busy && mode != null) Text(stringResource(R.string.common_saving), color = Muted, style = MaterialTheme.typography.labelMedium)
                ErrorNotice(state.errors["profile"], if (busy) null else vm::retryProfile)
                if (!automatic) ErrorNotice(catalog.error, if (!catalog.busy) vm::refreshModels else null)
            } }
        }
    }
}

@Composable private fun ModeRow(name: String, detail: String, selected: Boolean, busy: Boolean, pro: Boolean, choose: () -> Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min = 72.dp).selectable(selected, enabled = !busy, role = Role.RadioButton, onClick = choose)
        .testTag("model.mode.${if (pro) "power" else "balanced"}").padding(vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(name, style = MaterialTheme.typography.titleMedium)
                if (pro && !chineseInterface()) Text(stringResource(R.string.model_pro), style = MaterialTheme.typography.labelMedium, color = Forest, modifier = Modifier.background(Sage, CircleShape).padding(horizontal = 8.dp, vertical = 2.dp))
            }
            Text(detail, color = Muted, style = MaterialTheme.typography.bodySmall)
        }
        RadioMark(selected)
    }
}

@Composable private fun RadioMark(selected: Boolean) {
    Box(Modifier.size(22.dp).border(1.5.dp, if (selected) Forest else Muted, CircleShape).clearAndSetSemantics { }, contentAlignment = Alignment.Center) {
        if (selected) Box(Modifier.size(12.dp).background(Forest, CircleShape))
    }
}

internal fun visibleModelCatalog(catalog: ModelCatalog?): ModelCatalog? = catalog.takeUnless { chineseInterface() }

@Composable private fun ModelRow(model: AgentModelChoice, selected: Boolean, busy: Boolean, default: Boolean, tag: String, adminChoice: Boolean = false, choose: () -> Unit) {
    val detail = listOfNotNull(modelMakerName(model.maker), when {
        adminChoice -> stringResource(R.string.model_tag_admins); default -> stringResource(R.string.model_tag_default); else -> null
    }).joinToString(" · ")
    Row(Modifier.fillMaxWidth().heightIn(min = 64.dp).selectable(selected, enabled = !busy, role = Role.RadioButton, onClick = choose)
        .testTag(tag).padding(vertical = 12.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        ModelMakerMark(model.maker)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Text(model.name, style = MaterialTheme.typography.titleMedium)
            if (detail.isNotEmpty()) Text(detail, color = Muted, style = MaterialTheme.typography.labelMedium)
        }
        RadioMark(selected)
    }
}

@Composable private fun ModelMakerMark(maker: String) {
    val resource = when (maker) {
        "anthropic" -> R.drawable.model_maker_anthropic; "openai" -> R.drawable.model_maker_openai
        "google" -> R.drawable.model_maker_google; "deepseek" -> R.drawable.model_maker_deepseek
        "zhipu" -> R.drawable.model_maker_zhipu; "alibaba" -> R.drawable.model_maker_alibaba
        "moonshot" -> R.drawable.model_maker_moonshot; "rebyte" -> R.drawable.model_maker_rebyte; "xai" -> R.drawable.model_maker_xai
        else -> null
    }
    Box(Modifier.size(28.dp), contentAlignment = Alignment.Center) {
        if (resource != null) Icon(painterResource(resource), null, Modifier.size(24.dp), tint = Ink)
        else Box(Modifier.size(6.dp).background(Muted, CircleShape))
    }
}

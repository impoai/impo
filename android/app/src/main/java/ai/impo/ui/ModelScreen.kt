package ai.impo.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import ai.impo.R
import ai.impo.client.*
import ai.impo.data.AppState
import ai.impo.data.AppViewModel

@Composable internal fun ModelScreen(vm: AppViewModel, state: AppState, go: (String) -> Unit, back: () -> Unit) {
    val catalog by vm.modelCatalog.collectAsStateWithLifecycle()
    val debug by vm.debug.enabled.collectAsStateWithLifecycle()
    LaunchedEffect(state.account?.contextScope) { vm.refreshModels(); vm.retryProfile() }
    val models = catalog.models
    val busy = "profile" in state.busy
    val selected = models?.selectedModel(state.profile.model)
    fun choose(id: String, debugChoice: Boolean) {
        if (!state.profile.planPro) go("plan/power")
        else vm.selectPowerModel(if (debugChoice) id else models?.powerChoice(id), activatePower = debugChoice)
    }
    Column(Modifier.fillMaxSize()) {
        PageHeader("Model", back = back, space = settingsSpaceTitle(state.spaceName))
        LazyColumn(Modifier.weight(1f).frostedScrollEdges().testTag("model.page"),
            contentPadding = PaddingValues(horizontal = 22.dp, vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            item { FormSection(header = "Mode") { Column(Modifier.selectableGroup()) {
                ModeRow("Balanced", "Fast and economical for everyday tasks.", state.profile.mode == "Balanced", busy, false) {
                    vm.saveProfile(state.profile.copy(mode = "Balanced"))
                }
                FormDivider()
                ModeRow("Power", "More capable for reasoning and detailed work.", state.profile.mode == "Power", busy, true) {
                    if (!state.profile.planPro) go("plan/power") else vm.saveProfile(state.profile.copy(mode = "Power"))
                }
            } } }
            if (state.profile.mode == "Power") {
                item { Eyebrow("Power model") }
                if (catalog.busy && models == null) item { Text("Loading models…", color = Muted) }
                if (models != null && models.power.isEmpty()) item { Column { Text("No Power models are available. Try again.", color = Muted); TextButton(vm::refreshModels) { Text("Reload models") } } }
                items(models?.power.orEmpty(), key = { "power:${it.id}" }) { model ->
                    ModelRow(model, selected == model.id, busy, model.id == models?.power?.firstOrNull()?.id, "model.power.${model.id}") { choose(model.id, false) }
                }
                // A saved Debug choice still names what runs when Debug mode is off.
                if (state.profile.model != null && models != null && models.power.none { it.id == selected }) item {
                    Text("Current model: ${modelSummary("Power", state.profile.model, models).removePrefix("Power · ")}", color = Muted, style = MaterialTheme.typography.bodySmall)
                }
            }
            item { Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                val audience = state.spaceName?.let { " for everyone in $it" }.orEmpty()
                Text("Applies to the next reply and Moments post on all your devices$audience. Work already running keeps its model.", color = Muted, style = MaterialTheme.typography.bodySmall)
                if (busy) Text("Saving…", color = Muted, style = MaterialTheme.typography.labelMedium)
                ErrorNotice(state.errors["profile"], if (!busy) vm::retryProfile else null)
                ErrorNotice(catalog.error, if (!catalog.busy) vm::refreshModels else null)
            } }
            if (debug) {
                item { Eyebrow("All models (Debug)") }
                if (catalog.busy && models == null) item { Text("Loading models…", color = Muted) }
                items(models?.catalog.orEmpty(), key = { "debug:${it.id}" }) { model ->
                    ModelRow(model, state.profile.mode == "Power" && selected == model.id, busy, false, "model.debug.${model.id}") { choose(model.id, true) }
                }
            }
        }
    }
}

@Composable private fun ModeRow(name: String, detail: String, selected: Boolean, busy: Boolean, pro: Boolean, choose: () -> Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min = 72.dp).selectable(selected, enabled = !busy, role = Role.RadioButton, onClick = choose)
        .testTag("model.mode.${name.lowercase()}").padding(vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(name, style = MaterialTheme.typography.titleMedium)
                if (pro) Text("Pro", style = MaterialTheme.typography.labelMedium, color = Forest, modifier = Modifier.background(Sage, CircleShape).padding(horizontal = 8.dp, vertical = 2.dp))
            }
            Text(detail, color = Muted, style = MaterialTheme.typography.bodySmall)
        }
        RadioButton(selected, onClick = null, enabled = !busy)
    }
}

@Composable private fun ModelRow(model: AgentModelChoice, selected: Boolean, busy: Boolean, default: Boolean, tag: String, choose: () -> Unit) {
    Row(Modifier.fillMaxWidth().impoReadingCard().clip(RoundedCornerShape(22.dp)).selectable(selected, enabled = !busy, role = Role.RadioButton, onClick = choose)
        .testTag(tag).padding(16.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        ModelMakerMark(model.maker)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Text(model.name, style = MaterialTheme.typography.titleMedium)
            Text(modelMakerName(model.maker) + if (default) " · Default" else "", color = Muted, style = MaterialTheme.typography.labelMedium)
        }
        RadioButton(selected, onClick = null, enabled = !busy)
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

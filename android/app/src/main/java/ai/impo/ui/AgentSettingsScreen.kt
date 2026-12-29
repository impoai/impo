package ai.impo.ui

import ai.impo.R
import ai.impo.appString
import ai.impo.connectionsAttentionLabel
import ai.impo.modelSummary
import ai.impo.client.UnreadMark
import ai.impo.data.AppState
import ai.impo.data.AppViewModel
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle

@Composable fun AssistantProfileScreen(vm: AppViewModel, state: AppState, go: (String) -> Unit, back: () -> Unit, embedded: Boolean = false) {
    val family = state.activeFamily != null
    val sceneGroup = state.family?.takeIf { family && it.id.equals(state.activeFamily?.ownerId, ignoreCase = true) && it.isManager }
    var settingUp by remember(state.account?.contextScope) { mutableStateOf(false) }
    val catalog by vm.modelCatalog.collectAsStateWithLifecycle()
    VisibleLaunchedEffect(state.account?.contextScope) { vm.refreshBrowserStatus() }
    VisibleLaunchedEffect(state.account?.contextScope, state.profile.mode) {
        if (state.profile.mode == "Power" && catalog.models?.power.isNullOrEmpty()) vm.refreshModels()
    }
    Column(Modifier.fillMaxSize()) {
        if (!embedded) PageHeader(appString(if (family) R.string.more_group_agent_settings else R.string.nav_shell_agent_settings), back = back)
        Column(Modifier.frostedScrollEdges().verticalScroll(rememberScrollState()).testTag("assistant.page").padding(horizontal = 22.dp).padding(top = 8.dp, bottom = 32.dp)) {
            if (family) FormNote(appString(R.string.group_rules_managers_only))
            AgentSettingsRows.sections(family, state.browserEnabled, scene = sceneGroup != null).forEach { section ->
                when (section.first()) {
                    AgentSettingsRow.LanguageRegion -> AgentLanguageRegionRow { go(AgentSettingsRows.route(AgentSettingsRow.LanguageRegion)) }
                    AgentSettingsRow.Scene -> FormSection { AgentRow(AgentSettingsRow.Scene, null, 0) { settingUp = true } }
                    else -> FormSection {
                        section.forEachIndexed { index, row ->
                            if (index > 0) FormDivider()
                            val detail = if (row == AgentSettingsRow.Model) modelSummary(state.profile.mode, state.profile.model, catalog.models) else null
                            val attention = if (row == AgentSettingsRow.ExternalServices) state.connectorsExpired else 0
                            AgentRow(row, detail, attention) { go(AgentSettingsRows.route(row)) }
                        }
                    }
                }
            }
        }
    }
    if (settingUp) sceneGroup?.let { group -> GroupSetupSheet(vm, state, group) { settingUp = false } }
}

internal fun agentRowTitle(row: AgentSettingsRow): String = when (row) {
    AgentSettingsRow.Memory -> appString(R.string.common_memory)
    AgentSettingsRow.LanguageRegion -> appString(R.string.agent_language_region)
    AgentSettingsRow.Model -> appString(R.string.common_model)
    AgentSettingsRow.Instructions -> appString(R.string.personality_title)
    AgentSettingsRow.ExternalServices -> appString(R.string.settings_apps)
    AgentSettingsRow.Browser -> appString(R.string.common_browser)
    AgentSettingsRow.SavedLogins -> appString(R.string.common_saved_logins)
    AgentSettingsRow.Usage -> appString(R.string.settings_usage)
    AgentSettingsRow.SharedLinks -> appString(R.string.settings_shared_links)
    AgentSettingsRow.Scene -> appString(R.string.group_setup_with_scene)
}

private fun agentRowIcon(row: AgentSettingsRow): ImageVector = when (row) {
    AgentSettingsRow.Memory -> ImpoIcons.BookOpen
    AgentSettingsRow.LanguageRegion -> ImpoIcons.Globe
    AgentSettingsRow.Model -> ImpoIcons.Gauge
    AgentSettingsRow.Instructions -> ImpoIcons.Smile
    AgentSettingsRow.ExternalServices -> ImpoIcons.Plug
    AgentSettingsRow.Browser -> ImpoIcons.Globe
    AgentSettingsRow.SavedLogins -> ImpoIcons.KeyRound
    AgentSettingsRow.Usage -> ImpoIcons.ChartPie
    AgentSettingsRow.SharedLinks -> ImpoIcons.Link2
    AgentSettingsRow.Scene -> ImpoIcons.Sparkles
}

@Composable private fun AgentRow(row: AgentSettingsRow, detail: String?, attention: Int, open: () -> Unit) {
    val title = agentRowTitle(row)
    val described = listOfNotNull(if (attention > 0) connectionsAttentionLabel(title, attention) else title, detail).joinToString(", ")
    Row(Modifier.fillMaxWidth().heightIn(min = 56.dp).clickable(role = Role.Button, onClick = open).padding(vertical = 12.dp).testTag(row.tag)
        .clearAndSetSemantics { contentDescription = described; role = Role.Button },
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Icon(agentRowIcon(row), null, Modifier.size(20.dp), tint = QuietIcon)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(title, style = MaterialTheme.typography.bodyLarge, color = Ink)
            detail?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = Muted, maxLines = 2, overflow = TextOverflow.Ellipsis) }
        }
        if (attention > 0) UnreadIndicator(UnreadMark.Count(attention))
        Icon(ImpoIcons.ChevronRight, null, Modifier.size(14.dp), tint = Muted)
    }
}

package ai.impo.ui

import ai.impo.AppLocale
import ai.impo.FamilyText
import ai.impo.R
import ai.impo.client.Connector
import ai.impo.client.FAMILY_NAME_LIMIT
import ai.impo.client.GroupSetupResult
import ai.impo.client.GroupTemplate
import ai.impo.data.AppState
import ai.impo.data.AppViewModel
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.browser.customtabs.CustomTabsIntent
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch

private val groupTemplateIcons by lazy { ImpoIcons.all.toMap() }

@Composable internal fun Modifier.setupSurface(radius: Dp = 22.dp): Modifier {
    val colors = LocalImpoColors.current
    val shape = RoundedCornerShape(radius)
    return shadow(1.dp, shape, ambientColor = colors.floatShadow, spotColor = colors.floatShadow)
        .background(colors.card, shape).border(1.dp, colors.glassEdge, shape).clip(shape)
}

@Composable internal fun rememberGroupTemplates(vm: AppViewModel, state: AppState, enabled: Boolean = true): List<GroupTemplate> {
    val baseUrl = state.account?.baseUrl.orEmpty()
    val language = AppLocale.language(LocalContext.current)
    val kept = remember(baseUrl, language, enabled) { if (enabled) vm.keptGroupTemplates(baseUrl, language) else emptyList() }
    var catalog by remember(baseUrl, language) { mutableStateOf<List<GroupTemplate>?>(null) }
    LaunchedEffect(state.account?.requestScope, language, enabled) { if (enabled) vm.refreshGroupTemplates(language)?.let { catalog = it } }
    return catalog ?: kept
}

@Composable internal fun GroupSceneGrid(vm: AppViewModel, state: AppState, choose: (GroupTemplate) -> Unit) {
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        rememberGroupTemplates(vm, state).chunked(2).forEach { pair ->
            Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                pair.forEach { template ->
                    SceneCard(template.name, template.description, GroupSetupText.summary(template), "family.create.template.${template.id}", { choose(template) }) {
                        val picture = template.picture
                        if (picture != null) GroupStickerPicture(picture, 44.dp) else SceneIcon(groupTemplateIcons[template.icon] ?: ImpoIcons.Users)
                    }
                }
                if (pair.size == 1) Spacer(Modifier.weight(1f))
            }
        }
    }
}

@Composable private fun SceneIcon(icon: androidx.compose.ui.graphics.vector.ImageVector) {
    val colors = LocalImpoColors.current
    Box(Modifier.size(44.dp).clip(RoundedCornerShape(11.dp)).background(colors.sage), contentAlignment = Alignment.Center) {
        Icon(icon, null, Modifier.size(22.dp), tint = colors.iconStrong)
    }
}

@Composable private fun RowScope.SceneCard(title: String, detail: String, summary: String?, tag: String, onClick: () -> Unit,
    picture: @Composable () -> Unit) {
    val colors = LocalImpoColors.current
    Column(Modifier.weight(1f).fillMaxHeight().heightIn(min = 150.dp).setupSurface(16.dp)
        .clickable(role = Role.Button, onClick = onClick).semantics(mergeDescendants = true) { }.testTag(tag).padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)) {
        picture()
        Text(title, style = MaterialTheme.typography.titleMedium, color = colors.ink, maxLines = 2, overflow = TextOverflow.Ellipsis)
        Text(detail, style = MaterialTheme.typography.labelMedium, color = colors.muted, minLines = 3, maxLines = 3, overflow = TextOverflow.Ellipsis)
        if (summary != null) Row(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(ImpoIcons.Clock, null, Modifier.size(12.dp), tint = colors.forest)
            Text(summary, style = MaterialTheme.typography.labelMedium, color = colors.forest, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

@Composable internal fun GroupSetupPlan(state: AppState, draft: GroupSetupDraft, update: ((GroupSetupDraft) -> GroupSetupDraft) -> Unit,
    busy: Boolean, error: String?, changeScene: () -> Unit, submit: () -> Unit) {
    val colors = LocalImpoColors.current
    var choosingPicture by remember { mutableStateOf(false) }
    var roleShown by remember(draft.template?.id) { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(20.dp)) {
        PlanHeader(draft, update, busy) { choosingPicture = true }
        draft.template?.let { template ->
            SetupSection(stringResource(R.string.group_setup_role)) {
                CheckRow("family.setup.role", draft.personality, !busy, { update { it.togglePersonality() } }) {
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(template.name, style = MaterialTheme.typography.titleMedium, color = colors.ink)
                        Text(template.instructions, style = MaterialTheme.typography.labelMedium, color = colors.muted,
                            maxLines = if (roleShown) Int.MAX_VALUE else 2, overflow = TextOverflow.Ellipsis)
                        if (!roleShown) Text(stringResource(R.string.group_setup_show_all), style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                            color = colors.forest, modifier = Modifier.clickable(role = Role.Button) { roleShown = true }.testTag("family.setup.role.more"))
                    }
                }
            }
            if (template.schedules.isNotEmpty()) SetupSection(stringResource(R.string.common_triggers)) {
                template.schedules.forEachIndexed { index, schedule ->
                    if (index > 0) SetupDivider()
                    CheckRow("family.setup.schedule.${schedule.id}", schedule.id in draft.schedules, !busy, { update { it.toggleSchedule(schedule.id) } }) {
                        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text(schedule.title, style = MaterialTheme.typography.titleMedium, color = colors.ink)
                            Text(GroupSetupText.whenText(schedule.schedule), style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold), color = colors.forest)
                            Text(schedule.goal, style = MaterialTheme.typography.labelMedium, color = colors.muted, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
            }
            if (template.skills.isNotEmpty()) SetupSection(stringResource(R.string.drive_skills)) {
                template.skills.forEachIndexed { index, skill ->
                    if (index > 0) SetupDivider()
                    CheckRow("family.create.skill.${skill.id}", skill.id in draft.skills, !busy, { update { it.toggleSkill(skill.id) } }) {
                        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text(skill.command, style = MaterialTheme.typography.titleMedium, color = colors.ink)
                            if (skill.description.isNotEmpty()) Text(skill.description, style = MaterialTheme.typography.labelMedium, color = colors.muted,
                                maxLines = 2, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
            }
            if (template.connectors.isNotEmpty()) SetupSection(stringResource(R.string.group_setup_apps)) {
                template.connectors.forEachIndexed { index, toolkit ->
                    if (index > 0) SetupDivider()
                    val name = GroupSetupText.appName(toolkit)
                    Row(Modifier.fillMaxWidth().heightIn(min = 52.dp).semantics(mergeDescendants = true) { }.testTag("family.setup.app.$toolkit")
                        .padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        ConnectorLogo(toolkit, name, null, 28)
                        Text(name, style = MaterialTheme.typography.titleMedium, color = colors.ink, modifier = Modifier.weight(1f))
                        Text(stringResource(R.string.group_setup_after_setup), style = MaterialTheme.typography.labelMedium, color = colors.muted)
                    }
                }
            }
            Text(stringResource(R.string.group_setup_change_later), style = MaterialTheme.typography.labelMedium, color = colors.muted)
        }
        if (busy) Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            val label = stringResource(R.string.group_setup_setting_up)
            ImpoLoadingIndicator(Modifier.size(20.dp), label)
            Text(label, style = MaterialTheme.typography.labelMedium, color = colors.muted)
        }
        if (error != null) Text(error, style = MaterialTheme.typography.labelMedium, color = colors.apricot, modifier = Modifier.testTag("family.setup.error"))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            SecondaryCapsule(stringResource(R.string.group_setup_other_scenes), changeScene, Modifier.weight(1f).testTag("family.setup.scenes"), enabled = !busy)
            PrimaryCapsule(stringResource(R.string.group_setup_apply), submit,
                Modifier.weight(1f).testTag("family.setup.apply"), enabled = !busy && draft.validName != null)
        }
    }
    if (choosingPicture) GroupPictureSheet(state.account?.dataKey, draft.picture, allowsFaces = true,
        choose = { picture -> update { it.copy(picture = picture) } }) { choosingPicture = false }
}

@Composable private fun PlanHeader(draft: GroupSetupDraft, update: ((GroupSetupDraft) -> GroupSetupDraft) -> Unit, busy: Boolean, choosePicture: () -> Unit) {
    val colors = LocalImpoColors.current
    val focus = LocalFocusManager.current
    val changePicture = stringResource(R.string.group_picture_change)
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(16.dp), verticalAlignment = Alignment.Top) {
        Box(Modifier.size(76.dp).clickable(enabled = !busy, role = Role.Button, onClick = choosePicture)
            .semantics { contentDescription = changePicture }.testTag("family.setup.picture")) {
            val picture = draft.picture
            if (picture != null) GroupStickerPicture(picture, 76.dp)
            else Box(Modifier.size(76.dp).clip(RoundedCornerShape(19.dp)).background(colors.sage), contentAlignment = Alignment.Center) { FamilyMark(30.dp) }
            PictureEditBadge()
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(stringResource(R.string.group_settings_group_name), style = MaterialTheme.typography.titleMedium, color = colors.ink)
            OutlinedTextField(draft.name, { name -> update { it.copy(name = name.take(FAMILY_NAME_LIMIT + 10)) } },
                Modifier.fillMaxWidth().heightIn(min = 44.dp).testTag("family.name.field"), enabled = !busy, singleLine = true,
                placeholder = { Text(stringResource(R.string.group_template_name_example)) }, isError = draft.name.isNotEmpty() && draft.validName == null,
                shape = RoundedCornerShape(12.dp), keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                keyboardActions = KeyboardActions(onDone = { focus.clearFocus() }),
                colors = OutlinedTextFieldDefaults.colors(focusedContainerColor = colors.raisedPaper, unfocusedContainerColor = colors.raisedPaper,
                    disabledContainerColor = colors.raisedPaper, unfocusedBorderColor = colors.borderStrong, focusedBorderColor = colors.forest))
            val names = draft.template?.names.orEmpty()
            if (names.isNotEmpty()) Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).testTag("family.setup.names"),
                horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                names.forEach { suggestion ->
                    val selected = draft.name == suggestion
                    Box(Modifier.heightIn(min = 30.dp).clip(CircleShape).background(if (selected) colors.forest else colors.sage)
                        .selectable(selected, enabled = !busy, role = Role.Button) { update { it.copy(name = suggestion) }; focus.clearFocus() }
                        .padding(horizontal = 12.dp), contentAlignment = Alignment.Center) {
                        Text(suggestion, style = MaterialTheme.typography.labelMedium, color = if (selected) colors.onForest else colors.ink, maxLines = 1)
                    }
                }
            }
            if (draft.name.isNotEmpty() && draft.validName == null) Text(FamilyText.invalidName, style = MaterialTheme.typography.labelMedium, color = colors.destructive)
        }
    }
}

@Composable private fun SetupSection(title: String, content: @Composable ColumnScope.() -> Unit) {
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Eyebrow(title)
        Column(Modifier.fillMaxWidth().setupSurface(), content = content)
    }
}

@Composable private fun SetupDivider() { HorizontalDivider(Modifier.padding(start = 52.dp), color = Border, thickness = 0.5.dp) }

@Composable private fun CheckRow(tag: String, kept: Boolean, enabled: Boolean, toggle: () -> Unit, content: @Composable () -> Unit) {
    val colors = LocalImpoColors.current
    Row(Modifier.fillMaxWidth().toggleable(kept, enabled = enabled, role = Role.Checkbox) { toggle() }.testTag(tag)
        .padding(horizontal = 16.dp, vertical = 12.dp), horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.Top) {
        Icon(if (kept) ImpoIcons.SquareCheck else ImpoIcons.Square, null, Modifier.padding(top = 1.dp).size(20.dp), tint = if (kept) colors.forest else colors.icon)
        Box(Modifier.weight(1f)) { content() }
    }
}

@Composable internal fun GroupSetupDone(vm: AppViewModel, state: AppState, owner: String, template: GroupTemplate?, result: GroupSetupResult?,
    primaryTitle: String, primary: () -> Unit, secondaryTitle: String? = null, secondary: (() -> Unit)? = null, invited: @Composable () -> Unit = {}) {
    val colors = LocalImpoColors.current
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(20.dp)) {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(stringResource(if (result == null) R.string.group_setup_ready else R.string.group_setup_done_title), style = MaterialTheme.typography.titleLarge,
                color = colors.ink, modifier = Modifier.semantics { heading() })
            if (result != null) Text(stringResource(R.string.group_setup_done_detail), style = MaterialTheme.typography.bodyMedium, color = colors.muted)
        }
        if (result != null) Column(Modifier.fillMaxWidth().setupSurface().testTag("family.setup.done")) {
            if (result.personality) OutcomeRow(true, stringResource(R.string.group_setup_role), template?.name)
            result.schedules.forEach { outcome ->
                val schedule = template?.schedules?.firstOrNull { it.id == outcome.id }
                val title = schedule?.title ?: outcome.id
                if (outcome.error == null) OutcomeRow(true, title, schedule?.let { GroupSetupText.whenText(it.schedule) })
                else OutcomeRow(false, title, stringResource(if (outcome.error == "schedule_limit") R.string.group_setup_schedule_limit else R.string.group_setup_schedule_failed))
            }
            result.skills.forEach { skill ->
                val command = template?.skills?.firstOrNull { it.id == skill.id }?.command ?: skill.file
                OutcomeRow(true, command, stringResource(if (skill.added) R.string.group_setup_skill_added else R.string.group_setup_skill_kept))
            }
        }
        invited()
        val toolkits = result?.connectors.orEmpty()
        if (toolkits.isNotEmpty()) ConnectApps(vm, state, owner, toolkits)
        PrimaryCapsule(primaryTitle, primary, Modifier.testTag("family.setup.next"))
        if (secondaryTitle != null && secondary != null) SecondaryCapsule(secondaryTitle, secondary, Modifier.testTag("family.setup.open"))
    }
}

@Composable private fun OutcomeRow(done: Boolean, title: String, detail: String?) {
    val colors = LocalImpoColors.current
    Row(Modifier.fillMaxWidth().semantics(mergeDescendants = true) { }.padding(horizontal = 16.dp, vertical = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.Top) {
        Icon(if (done) ImpoIcons.CircleCheck else ImpoIcons.CircleAlert, null, Modifier.padding(top = 1.dp).size(20.dp),
            tint = if (done) colors.success else colors.destructive)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium, color = colors.ink)
            if (detail != null) Text(detail, style = MaterialTheme.typography.labelMedium, color = colors.muted)
        }
    }
}

@Composable private fun ConnectApps(vm: AppViewModel, state: AppState, owner: String, toolkits: List<String>) {
    val colors = LocalImpoColors.current
    val scope = rememberCoroutineScope()
    var shelf by remember(owner) { mutableStateOf<List<Connector>?>(null) }
    var started by remember(owner) { mutableStateOf<String?>(null) }
    var refreshing by remember(owner) { mutableStateOf<String?>(null) }
    val saving = "connectorsSave" in state.busy
    val busyToolkit = refreshing ?: started.takeIf { saving }
    LaunchedEffect(owner, state.account?.requestScope) { vm.dismissError("connectorsSave"); vm.groupConnectors(owner)?.let { shelf = it } }
    val authorization = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        val toolkit = started ?: return@rememberLauncherForActivityResult
        refreshing = toolkit
        scope.launch {
            try { vm.refreshGroupConnector(owner, toolkit)?.let { shelf = it } } finally { refreshing = null }
        }
    }
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Eyebrow(stringResource(R.string.group_setup_connect_apps))
        Column(Modifier.fillMaxWidth().setupSurface()) {
            toolkits.forEach { toolkit ->
                val summary = shelf?.firstOrNull { it.toolkit == toolkit }
                val name = summary?.name ?: GroupSetupText.appName(toolkit)
                Row(Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    ConnectorLogo(toolkit, name, summary?.logoURL, 32)
                    Text(name, style = MaterialTheme.typography.titleMedium, color = colors.ink, modifier = Modifier.weight(1f))
                    when {
                        summary?.status == "connected" -> Row(Modifier.semantics(mergeDescendants = true) { }.testTag("family.setup.connected.$toolkit"),
                            horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
                            Icon(ImpoIcons.Check, null, Modifier.size(14.dp), tint = colors.success)
                            Text(stringResource(R.string.settings_connected), style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold), color = colors.success)
                        }
                        busyToolkit == toolkit -> ImpoLoadingIndicator(Modifier.size(20.dp))
                        else -> {
                            val enabled = busyToolkit == null && !saving
                            Box(Modifier.heightIn(min = 32.dp).clip(CircleShape).background(if (enabled) colors.forest else colors.forest.copy(alpha = .45f))
                                .clickable(enabled = enabled, role = Role.Button) {
                                    started = toolkit
                                    vm.connect(toolkit, ownerId = owner) { url ->
                                        val uri = android.net.Uri.parse(url)
                                        require(uri.scheme in setOf("https", "http"))
                                        authorization.launch(CustomTabsIntent.Builder().setShowTitle(true).build().intent.setData(uri))
                                    }
                                }.testTag("family.setup.connect.$toolkit").padding(horizontal = 12.dp), contentAlignment = Alignment.Center) {
                                Text(stringResource(R.string.settings_connect), style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                                    color = colors.onForest)
                            }
                        }
                    }
                }
            }
        }
        state.errors["connectorsSave"]?.let {
            Text(it, style = MaterialTheme.typography.labelMedium, color = colors.apricot, modifier = Modifier.testTag("family.setup.connect.error"))
        }
        Text(stringResource(R.string.group_setup_connect_footer), style = MaterialTheme.typography.labelMedium, color = colors.muted)
    }
}

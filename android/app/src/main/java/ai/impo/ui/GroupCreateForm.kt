package ai.impo.ui

import ai.impo.FamilyText
import ai.impo.R
import ai.impo.client.GroupTemplate
import ai.impo.client.KnownPerson
import ai.impo.client.ProtocolJson
import ai.impo.data.AppState
import ai.impo.data.AppViewModel
import ai.impo.data.PhoneNumbers
import ai.impo.interfaceLocale
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.Saver
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.serialization.encodeToString

internal val GroupCreateSaver = Saver<GroupCreateDraft, String>(
    save = { ProtocolJson.encodeToString(it) },
    restore = { runCatching { ProtocolJson.decodeFromString<GroupCreateDraft>(it) }.getOrNull() },
)

internal val GroupCreateBusy = setOf("familyCreate", "familySetup", "familyPicture", "familyInvitePeople")

private val CreateWidth = 680.dp

private val largeText: Boolean @Composable get() = LocalDensity.current.fontScale >= 1.5f

@Composable internal fun CircleCreatePage(vm: AppViewModel, state: AppState, draft: GroupCreateDraft, busy: Boolean, modifier: Modifier = Modifier,
    update: ((GroupCreateDraft) -> GroupCreateDraft) -> Unit) {
    val focus = LocalFocusManager.current
    val density = LocalDensity.current
    val known = draft.inviteChoices(rememberKnownPeople(vm, state)).filterNot {
        it.person.self || it.id.isBlank() || it.id.equals(state.account?.id, ignoreCase = true)
    }
    val phone by vm.auth.phone.collectAsStateWithLifecycle()
    val region = draft.region ?: PersonInviteInput.region(LocalConfiguration.current.locales[0]?.country, interfaceLocale())
    val contact = InvitePicking.typed(draft.contact, region)
    val self = when (val method = contact?.method) {
        is InviteMethod.Email -> method.value.equals(state.account?.email, ignoreCase = true)
        is InviteMethod.Phone -> method.value == phone?.number
        null -> false
    }
    val invitees = chosenInvitees(known, draft.people) + listOfNotNull(contact?.takeUnless { self })
    val canCreate = draft.invited != null || (!self && (draft.contact.isBlank() || contact != null) && invitees.isNotEmpty())
    val templates = rememberGroupTemplates(vm, state)
    var dockHeight by remember { mutableStateOf(72.dp) }
    val created = draft.created
    val error = if (busy) null else GroupCreateBusy.firstNotNullOfOrNull { state.errors[it] }
        ?: stringResource(R.string.group_setup_unfinished).takeIf { draft.invited != null }
    Box(modifier.fillMaxWidth().imePadding(), contentAlignment = Alignment.TopCenter) {
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).testTag("family.list"), horizontalAlignment = Alignment.CenterHorizontally) {
            CircleCreateForm(draft, known, templates, region, self, busy, update, Modifier.widthIn(max = CreateWidth).fillMaxWidth()
                .padding(start = 22.dp, end = 22.dp, top = 4.dp, bottom = dockHeight + 24.dp))
        }
        Column(Modifier.align(Alignment.BottomCenter).widthIn(max = CreateWidth).fillMaxWidth()
            .onSizeChanged { dockHeight = with(density) { it.height.toDp() } }.padding(start = 12.dp, end = 12.dp, bottom = 8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (error != null) CircleCreateProblem(error, if (created == null || draft.invited == null) null else ({ vm.finishCircle(draft, created, invitees) }))
            CircleCreateDock(draft, busy, canCreate) {
                focus.clearFocus()
                vm.createCircle(draft, invitees)
            }
        }
    }
}

@Composable private fun CircleCreateForm(draft: GroupCreateDraft, known: List<KnownPerson>, templates: List<GroupTemplate>, region: String, self: Boolean,
    busy: Boolean, update: ((GroupCreateDraft) -> GroupCreateDraft) -> Unit,
    modifier: Modifier = Modifier) {
    val colors = LocalImpoColors.current
    val focus = LocalFocusManager.current
    val columns = if (largeText) 1 else 2
    val sections = remember(templates) { CircleScene.Section.all(templates) }
    val choose: (CircleScene) -> Unit = { scene -> focus.clearFocus(); update { it.copy(scene = scene) } }
    Column(modifier.testTag("family.create.form")) {
        Text(stringResource(R.string.group_setup_scene_question), Modifier.semantics { heading() }, style = MaterialTheme.typography.headlineMedium, color = colors.ink)
        Text(stringResource(R.string.circle_scene_subtitle), Modifier.padding(top = 8.dp), style = MaterialTheme.typography.bodyMedium, color = colors.muted)
        val editable = !busy && draft.invited == null
        var choosingRegion by remember { mutableStateOf(false) }
        OutlinedTextField(value = draft.contact, onValueChange = { value -> update { it.copy(contact = value.take(254)) } },
            modifier = Modifier.fillMaxWidth().padding(top = 12.dp).testTag("family.create.contact"), enabled = editable, singleLine = true,
            label = { Text(stringResource(R.string.gadget_sharing_text_email_or_phone_number)) }, isError = self,
            supportingText = if (self) ({ Text(stringResource(R.string.circle_invite_self)) }) else null,
            leadingIcon = if (draft.contact.isNotBlank() && PersonInviteInput.showsCountry(draft.contact)) ({
                val country = remember(region) { PhoneNumbers.country(region) }
                TextButton(enabled = editable, onClick = { choosingRegion = true }) { Text("${country.flag} +${country.dialCode}") }
            }) else null)
        if (choosingRegion) CountryPicker(region, { value -> update { it.copy(region = value) }; choosingRegion = false }) { choosingRegion = false }
        KnownPeoplePicker(known, draft.people, { people -> update { it.copy(people = people) } }, Modifier.padding(top = 16.dp), enabled = editable)
        CircleNameCard(draft, busy, update, Modifier.padding(top = 16.dp))
        Column(Modifier.selectableGroup().padding(top = 20.dp)) {
            SceneChoice(CircleScene.Blank, draft.scene == CircleScene.Blank, !busy, choose, Modifier.fillMaxWidth()) {
                Row(Modifier.padding(12.dp), horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                    CircleSceneTile(CircleScene.Blank, 46.dp)
                    SceneWords(CircleScene.Blank, Modifier.weight(1f))
                    Box(Modifier.size(24.dp)) { if (draft.scene == CircleScene.Blank) ChosenMark() }
                }
            }
            sections.forEach { section ->
                Text(section.title, Modifier.padding(start = 4.dp, end = 4.dp, top = 24.dp, bottom = 8.dp).semantics { heading() },
                    style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.SemiBold), color = colors.muted)
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    section.scenes.chunked(columns).forEach { row ->
                        Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            row.forEach { scene ->
                                val chosen = draft.scene == scene
                                SceneChoice(scene, chosen, !busy, choose, Modifier.weight(1f).fillMaxHeight()) {
                                    Column(Modifier.fillMaxWidth().heightIn(min = 138.dp).padding(12.dp), verticalArrangement = Arrangement.spacedBy(9.dp)) {
                                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                            CircleSceneTile(scene, 46.dp)
                                            if (chosen) ChosenMark()
                                        }
                                        SceneWords(scene)
                                    }
                                }
                            }
                            if (row.size < columns) Spacer(Modifier.weight(1f))
                        }
                    }
                }
            }
        }
    }
}

@Composable private fun CircleNameCard(draft: GroupCreateDraft, busy: Boolean, update: ((GroupCreateDraft) -> GroupCreateDraft) -> Unit, modifier: Modifier = Modifier) {
    val colors = LocalImpoColors.current
    val focus = LocalFocusManager.current
    val field = remember { FocusRequester() }
    val invalid = draft.name == null
    Row(modifier.fillMaxWidth().setupSurface().padding(14.dp), horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.Top) {
        CircleSceneTile(draft.scene, 64.dp)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text(stringResource(R.string.group_settings_group_name), style = MaterialTheme.typography.titleMedium, color = colors.ink)
                if (draft.usesSceneName) Text(stringResource(R.string.circle_scene_auto_name),
                    Modifier.background(colors.accentMuted, CircleShape).padding(horizontal = 8.dp, vertical = 1.dp),
                    style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Medium), color = colors.forest)
            }
            OutlinedTextField(draft.typedName, { name -> update { it.typing(name) } }, Modifier.fillMaxWidth().focusRequester(field).testTag("family.name.field"),
                enabled = !busy, singleLine = true, placeholder = { Text(draft.scene.title, color = colors.muted, maxLines = 1, overflow = TextOverflow.Ellipsis) }, isError = invalid,
                shape = RoundedCornerShape(12.dp), keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done), keyboardActions = KeyboardActions(onDone = { focus.clearFocus() }),
                trailingIcon = if (draft.typedName.isEmpty()) null else ({
                    val clear = stringResource(R.string.circle_scene_clear_name)
                    IconButton({ update { it.typing("") }; field.requestFocus() }, Modifier.testTag("family.name.clear"), enabled = !busy) {
                        Icon(ImpoIcons.X, clear, Modifier.size(18.dp), tint = colors.icon)
                    }
                }),
                colors = OutlinedTextFieldDefaults.colors(focusedContainerColor = colors.raisedPaper, unfocusedContainerColor = colors.raisedPaper,
                    disabledContainerColor = colors.raisedPaper, errorContainerColor = colors.raisedPaper, unfocusedBorderColor = colors.borderStrong, focusedBorderColor = colors.forest))
            Text(when {
                draft.usesSceneName -> stringResource(R.string.circle_scene_empty_name, draft.scene.title)
                invalid -> FamilyText.invalidName
                else -> stringResource(R.string.circle_scene_own_name)
            }, style = MaterialTheme.typography.labelMedium, color = if (invalid) colors.destructive else colors.muted)
        }
    }
}

@Composable private fun SceneChoice(scene: CircleScene, chosen: Boolean, enabled: Boolean, choose: (CircleScene) -> Unit, modifier: Modifier, content: @Composable () -> Unit) {
    val colors = LocalImpoColors.current
    val haptics = rememberHaptics()
    val shape = RoundedCornerShape(18.dp)
    Box(modifier.setupSurface(18.dp)
        .then(if (chosen) Modifier.background(colors.accentMuted, shape).border(1.5.dp, colors.forest, shape) else Modifier)
        .selectable(chosen, enabled = enabled, role = Role.RadioButton) { haptics.tap(); choose(scene) }
        .testTag(if (scene == CircleScene.Blank) "family.create.blank" else "family.create.template.${scene.id}")) { content() }
}

@Composable private fun ChosenMark() {
    val colors = LocalImpoColors.current
    Box(Modifier.size(24.dp).background(colors.forest, CircleShape), contentAlignment = Alignment.Center) {
        Icon(ImpoIcons.Check, null, Modifier.size(14.dp), tint = colors.onForest)
    }
}

@Composable internal fun SceneWords(scene: CircleScene, modifier: Modifier = Modifier) {
    Column(modifier, verticalArrangement = Arrangement.spacedBy(3.dp)) {
        Text(scene.title, style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold), color = Ink)
        Text(scene.detail, style = MaterialTheme.typography.labelMedium, color = Muted)
    }
}

@Composable private fun CircleCreateProblem(error: String, skip: (() -> Unit)?) {
    val colors = LocalImpoColors.current
    val shape = RoundedCornerShape(16.dp)
    Column(Modifier.fillMaxWidth().background(colors.raisedPaper, shape).border(1.dp, colors.borderStrong, shape).padding(12.dp)) {
        Text(error, Modifier.semantics { liveRegion = LiveRegionMode.Polite }.testTag("family.setup.error"), style = MaterialTheme.typography.bodySmall, color = colors.ink)
        if (skip != null) QuietCapsule(stringResource(R.string.group_setup_skip), skip, Modifier.testTag("family.setup.skip"), color = colors.forest)
    }
}

@Composable private fun CircleCreateDock(draft: GroupCreateDraft, busy: Boolean, canCreate: Boolean, create: () -> Unit) {
    val colors = LocalImpoColors.current
    val large = largeText
    Row(Modifier.fillMaxWidth().impoGlass(colors, RoundedCornerShape(30.dp)).padding(start = if (large) 8.dp else 10.dp, end = 8.dp, top = 8.dp, bottom = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
        if (!large) {
            CircleSceneTile(draft.scene, 40.dp)
            Text(draft.name ?: draft.typedName, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold), color = colors.ink,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        Button(create, Modifier.then(if (large) Modifier.weight(1f) else Modifier).heightIn(min = 48.dp).testTag("family.create"), enabled = !busy && canCreate && draft.name != null,
            shape = CircleShape, colors = ButtonDefaults.buttonColors(containerColor = colors.forest, contentColor = colors.onForest,
                disabledContainerColor = colors.forest.copy(alpha = .45f), disabledContentColor = colors.onForest)) {
            Text(stringResource(if (busy) R.string.common_creating else R.string.circle_create), style = MaterialTheme.typography.labelLarge)
        }
    }
}

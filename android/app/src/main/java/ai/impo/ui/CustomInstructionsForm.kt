package ai.impo.ui

import ai.impo.appString
import androidx.compose.ui.res.stringResource
import ai.impo.R
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import ai.impo.data.AppState
import ai.impo.data.AppViewModel

internal fun togglePersonalityChoice(text: String, sentence: String): String {
    if (sentence !in text) return text + (if (text.isEmpty() || text.endsWith('\n')) "" else "\n") + sentence
    return text.split('\n').mapNotNull { line ->
        if (sentence !in line) line else line.replace(sentence, "").takeUnless { it.isBlank() }
    }.joinToString("\n")
}

@OptIn(ExperimentalLayoutApi::class)
@Composable private fun CustomInstructionsForm(vm: AppViewModel, state: AppState) {
    val colors = LocalImpoColors.current
    val account = state.account?.contextScope
    val current = state.profile.customInstructions
    val busy = "profile" in state.busy
    val editable = state.groupPermissions.editsAgent
    var draft by rememberSaveable(account) { mutableStateOf(current.orEmpty()) }
    var dirty by rememberSaveable(account) { mutableStateOf(false) }
    var saved by remember(account) { mutableStateOf(false) }
    var tried by remember(account) { mutableStateOf(false) }
    val clean = draft.trim()
    val valid = clean.length <= 4000 && '\u0000' !in clean
    LaunchedEffect(current) { if (!dirty) draft = current.orEmpty() }
    fun edit(value: String) {
        if (value == draft) return
        draft = value; dirty = true; saved = false
        if (tried) vm.dismissError("profile")
        tried = false
    }
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(if (editable) stringResource(R.string.personality_question, state.profile.agentName)
            else stringResource(R.string.group_rules_managers_only), color = Muted, style = MaterialTheme.typography.bodyMedium)
        if (current == null) {
            if (busy || !state.profileLoaded) Box(Modifier.padding(vertical = 12.dp)) { CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp, color = Forest) }
            else Text(stringResource(R.string.personality_unavailable), color = Muted, style = MaterialTheme.typography.bodyMedium)
            ErrorNotice(state.errors["profile"], if (!busy) vm::retryProfile else null)
            return@Column
        }
        val choices = listOf(
            R.string.personality_warm to R.string.personality_warm_sentence,
            R.string.personality_funny to R.string.personality_funny_sentence,
            R.string.personality_direct to R.string.personality_direct_sentence,
            R.string.personality_professional to R.string.personality_professional_sentence,
        )
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            for ((label, text) in choices) {
                val sentence = stringResource(text)
                ChoiceChip(stringResource(label), sentence in (if (editable) draft else current), enabled = editable && !busy,
                    role = Role.Checkbox) { edit(togglePersonalityChoice(draft, sentence)) }
            }
        }
        if (!editable) {
            Text(current.ifBlank { stringResource(R.string.personality_empty) }, style = MaterialTheme.typography.bodyLarge, color = Ink,
                modifier = Modifier.testTag("custom-instructions.readonly"))
            return@Column
        }
        val style = MaterialTheme.typography.bodyLarge.copy(lineHeight = 22.sp, color = Ink)
        val shape = RoundedCornerShape(16.dp)
        BasicTextField(draft, ::edit, Modifier.fillMaxWidth().heightIn(min = 160.dp).clip(shape).background(colors.raisedPaper, shape)
            .border(1.dp, colors.borderStrong, shape).padding(12.dp)
            .semantics { contentDescription = appString(R.string.personality_title) }.testTag("custom-instructions.text"),
            enabled = !busy, textStyle = style, cursorBrush = SolidColor(Forest),
            decorationBox = { inner -> Box { if (draft.isEmpty()) Text(stringResource(R.string.personality_placeholder), style = style, color = ChatTertiary); inner() } })
        if (!valid) Text(stringResource(if (clean.length > 4000) R.string.personality_limit else R.string.personality_null_characters),
            color = colors.destructive, style = MaterialTheme.typography.labelMedium)
        PrimaryCapsule(if (busy) stringResource(R.string.common_saving) else stringResource(R.string.common_save),
            { saved = false; tried = true; vm.dismissError("profile"); vm.saveCustomInstructions(account, clean) { draft = clean; dirty = false; saved = true } },
            Modifier.testTag("custom-instructions.save"), enabled = !busy && valid && clean != current)
        SavedCheck(saved, { saved = false }, tag = "custom-instructions.saved")
        ErrorNotice(state.errors["profile"]?.takeIf { tried })
    }
}

@Composable fun CustomInstructionsScreen(vm: AppViewModel, state: AppState, back: () -> Unit) {
    LaunchedEffect(state.account?.contextScope) { vm.retryProfile() }
    Column(Modifier.fillMaxSize()) {
        PageHeader(stringResource(R.string.personality_title), back = back, space = settingsSpaceTitle(state.spaceName))
        Column(Modifier.weight(1f).frostedScrollEdges().verticalScroll(rememberScrollState()).imePadding().testTag("custom-instructions.page")
            .padding(horizontal = 22.dp).padding(top = 8.dp, bottom = 32.dp)) {
            CustomInstructionsForm(vm, state)
        }
    }
}

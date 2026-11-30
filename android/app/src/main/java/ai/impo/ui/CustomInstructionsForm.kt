package ai.impo.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import ai.impo.data.AppState
import ai.impo.data.AppViewModel

/**
 * Account response preferences (contracts/custom-instructions.md), in Settings → Agent.
 * One grouped Form section, as iOS CustomInstructionsSection: note, editor, counts, then Save and Clear rows.
 */
@Composable fun CustomInstructionsForm(vm: AppViewModel, state: AppState, title: String = "Custom instructions") {
    val account = state.account?.contextScope
    val current = state.profile.customInstructions
    val busy = "profile" in state.busy
    var draft by rememberSaveable(account) { mutableStateOf(current.orEmpty()) }
    var dirty by rememberSaveable(account) { mutableStateOf(false) }
    var saved by rememberSaveable(account) { mutableStateOf(false) }
    val clean = draft.trim()
    val valid = clean.length <= 4000 && '\u0000' !in clean
    LaunchedEffect(current) { if (!dirty) draft = current.orEmpty() }
    FormSection(title) {
        FormNote("Tell your agent how you like responses to be written. These preferences sync across your devices and apply to new replies, Moments and Rewind summaries.")
        FormDivider()
        if (current == null) {
            if (busy || !state.profileLoaded) Box(Modifier.padding(vertical = 12.dp)) { CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp, color = Forest) }
            else FormNote("Custom instructions are not available on this server yet.")
            return@FormSection
        }
        val style = MaterialTheme.typography.bodyLarge.copy(lineHeight = 22.sp, color = Ink)
        BasicTextField(draft, { draft = it; dirty = true; saved = false }, Modifier.fillMaxWidth().heightIn(min = 160.dp).padding(vertical = 12.dp)
            .semantics { contentDescription = "Custom instructions" }.testTag("custom-instructions.text"), enabled = !busy, textStyle = style, cursorBrush = SolidColor(Forest),
            decorationBox = { inner -> Box { if (draft.isEmpty()) Text("Lead with the conclusion. Distinguish facts from assumptions. State uncertainty clearly.", style = style, color = Muted.copy(alpha = .6f)); inner() } })
        FormDivider()
        Column(Modifier.padding(vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text("${clean.length} / 4,000 characters", color = Muted, style = MaterialTheme.typography.labelMedium)
            if (!valid) Text("Use at most 4,000 characters and remove null characters.", color = Apricot, style = MaterialTheme.typography.labelMedium)
            Text("Your current request takes priority. Changes apply when the next reply starts. Clear the text and save to use the default style.", color = Muted, style = MaterialTheme.typography.labelMedium)
        }
        FormDivider()
        FormButton(if (busy) "Saving…" else "Save", { vm.saveCustomInstructions(clean) { draft = clean; dirty = false; saved = true } },
            Modifier.testTag("custom-instructions.save"), enabled = !busy && valid && dirty)
        FormDivider()
        FormButton("Clear", { draft = ""; dirty = true; saved = false }, enabled = !busy && draft.isNotEmpty())
        if (saved) { FormDivider(); FormNote("Saved", Modifier.testTag("custom-instructions.saved")) }
    }
}

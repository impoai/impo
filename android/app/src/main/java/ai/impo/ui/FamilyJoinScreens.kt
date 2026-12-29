package ai.impo.ui

import ai.impo.data.*
import ai.impo.FamilyText
import ai.impo.displayName
import ai.impo.title
import ai.impo.text
import ai.impo.summary
import ai.impo.label
import androidx.compose.ui.res.stringResource
import ai.impo.appString
import ai.impo.R
import ai.impo.client.*
import android.content.ClipboardManager
import android.content.Context
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.OffsetMapping
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.input.TransformedText
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle

// Joining a Family with a code (contracts/family-everyday.md, Invite codes): the code, who invited you, then the
// app's own sign-in, any way. A new person gets no personal setup and no permission prompts. The same steps as iOS
// FamilyJoinView.

internal object FamilyConsentText {
    val title get() = appString(R.string.group_join_impo_uses_ai)
    fun summary(family: String) = appString(R.string.group_join_when_you_allow_ai_what, family)
    val recipients get() = appString(if (ai.impo.chineseInterface()) R.string.group_join_services_chinese else R.string.group_join_services_other)
    val withdraw get() = appString(R.string.group_join_this_applies_to_your_impo)
}

/** Draws `XXXX-XXXX` over the letters the field holds. */
internal val CodeDash = VisualTransformation { text ->
    val length = text.length
    val drawn = if (length > 4) text.text.take(4) + "-" + text.text.drop(4) else text.text
    TransformedText(AnnotatedString(drawn), object : OffsetMapping {
        override fun originalToTransformed(offset: Int) = FamilyEverydayRules.codeDrawnOffset(offset, length)
        override fun transformedToOriginal(offset: Int) = FamilyEverydayRules.codeLetterOffset(offset, length)
    })
}

/** The join, over whatever is on screen. [close] ends it; a finished join closes it too. */
@Composable internal fun FamilyJoinScreen(vm: AppViewModel, state: AppState, flow: FamilyJoinFlow, close: () -> Unit) {
    val join by flow.state.collectAsStateWithLifecycle()
    if (join.step == FamilyJoinFlow.Step.Name && vm.joinSignedIn && join.nameFor == state.account?.requestScope) {
        key(join.nameFor) { RequiredNameScreen(vm, state, busy = join.joining, onSaved = flow::continueAfterName) }
        return
    }
    BackHandler { if (!join.joining) close() }
    Surface(Modifier.fillMaxSize().frostedBackground(), color = androidx.compose.ui.graphics.Color.Transparent, contentColor = Ink) {
        Column(Modifier.fillMaxSize().safeDrawingPadding()) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp)) {
                TextButton(close, Modifier.heightIn(min = 44.dp).testTag("join.close"), enabled = !join.joining, colors = ButtonDefaults.textButtonColors(contentColor = Ink)) { Text(stringResource(R.string.common_not_now)) }
            }
            Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).imePadding().padding(horizontal = 22.dp, vertical = 12.dp).widthIn(max = 560.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp)) {
                when (join.step) {
                    FamilyJoinFlow.Step.Code -> CodeStep(flow, join)
                    FamilyJoinFlow.Step.Found, FamilyJoinFlow.Step.Name -> FoundStep(vm, state, flow, join)
                    FamilyJoinFlow.Step.AlreadyInFamily -> AlreadyStep(join, close)
                    FamilyJoinFlow.Step.Joined -> Unit
                }
            }
        }
    }
}

@Composable private fun Heading(text: String) {
    Text(text, style = MaterialTheme.typography.headlineLarge, color = Ink, modifier = Modifier.semantics { heading() })
}

@Composable private fun CodeStep(flow: FamilyJoinFlow, join: FamilyJoinFlow.State) {
    val context = LocalContext.current
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { if (join.codeText.isEmpty()) runCatching { focus.requestFocus() } }
    Heading(stringResource(R.string.group_join_join_a_group))
    Text(stringResource(R.string.group_join_got_an_invite_paste_the), style = MaterialTheme.typography.bodyLarge, color = Muted)
    // The field holds the letters only; the dash is drawn, so the cursor never lands on the wrong side of it.
    var field by remember { mutableStateOf(TextFieldValue(join.codeText, TextRange(join.codeText.length))) }
    LaunchedEffect(join.codeText) { if (join.codeText != field.text) field = TextFieldValue(join.codeText, TextRange(join.codeText.length)) }
    Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
        OutlinedTextField(field, { edited ->
            val edit = FamilyEverydayRules.codeEdit(field.text, edited.text, edited.selection.start, edited.selection.end)
            field = TextFieldValue(edit.letters, TextRange(edit.start, edit.end), edited.composition?.takeIf { edit.letters == edited.text })
            if (edit.letters != join.codeText) flow.setCode(edit.letters)
        }, Modifier.weight(1f).focusRequester(focus).testTag("join.code"), singleLine = true, visualTransformation = CodeDash,
            textStyle = MaterialTheme.typography.titleLarge.copy(fontFamily = FontFamily.Monospace), placeholder = { Text("ABCD-EF23", fontFamily = FontFamily.Monospace) },
            label = { Text(stringResource(R.string.common_invite_code)) }, shape = RoundedCornerShape(14.dp),
            keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Characters, autoCorrectEnabled = false, keyboardType = KeyboardType.Ascii, imeAction = ImeAction.Go),
            keyboardActions = KeyboardActions(onGo = { if (join.canCheck) flow.check() }))
        // Reads the clipboard only when tapped.
        SecondaryCapsule(stringResource(R.string.common_paste), {
            val clip = (context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).primaryClip
            val text = clip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(context)?.toString().orEmpty()
            flow.paste(text)
        }, Modifier.testTag("join.paste"), fill = false)
    }
    join.codeError?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = LocalImpoColors.current.destructive, modifier = Modifier.testTag("join.code.error")) }
    PrimaryCapsule(if (join.checking) stringResource(R.string.group_join_checking) else stringResource(R.string.common_join), flow::check, Modifier.testTag("join.check"), enabled = join.canCheck)
    Text(stringResource(R.string.group_join_the_code_shows_who_invited), style = MaterialTheme.typography.labelMedium, color = Muted)
}

@Composable private fun FoundStep(vm: AppViewModel, state: AppState, flow: FamilyJoinFlow, join: FamilyJoinFlow.State) {
    val invite = join.invite ?: return
    val signedIn = vm.joinSignedIn
    val family = invite.family.name
    var disclosure by remember { mutableStateOf(false) }
    val keyboard = LocalSoftwareKeyboardController.current
    LaunchedEffect(Unit) { keyboard?.hide() }
    Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
        PersonAvatar(invite.from.displayName, invite.from.imageUrl, 52.dp)
        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(stringResource(R.string.group_join_1_s_invited_you_to, invite.from.displayName, family), style = MaterialTheme.typography.titleLarge, color = Ink,
                modifier = Modifier.semantics { heading() })
            familyDate(invite.expiresAt)?.let { Text(FamilyText.goodUntil(it), style = MaterialTheme.typography.labelMedium, color = Muted) }
        }
    }
    if (invite.family.people.isNotEmpty()) Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
        FacePile(invite.family.people.map { LookPerson(it.name, it.imageUrl) }, 34.dp)
        Text(familyInLine(invite.family.people.map { it.name }, family), style = MaterialTheme.typography.bodyMedium, color = Muted)
    }
    GroupRulesList(FamilyText.joinRules, Modifier.testTag("join.rules"))
    val consented = state.profile.aiConsent == true
    if (signedIn) {
        if (consented) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Icon(ImpoIcons.ShieldCheck, null, Modifier.size(20.dp), tint = LocalImpoColors.current.iconStrong)
                Text(stringResource(R.string.group_join_you_allowed_ai_processing_in, family), style = MaterialTheme.typography.bodyMedium, color = Muted)
            }
            QuietCapsule(if (disclosure) stringResource(R.string.group_join_hide_what_is_sent) else stringResource(R.string.group_join_what_is_sent_and_who), { disclosure = !disclosure })
            if (disclosure) PaperCard { AiDisclosureText() }
        } else FamilyConsent(invite, disclosure) { disclosure = !disclosure }
    }
    join.joinError?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = LocalImpoColors.current.destructive, modifier = Modifier.testTag("join.error")) }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (signedIn) PrimaryCapsule(when {
            join.joining -> stringResource(R.string.common_joining)
            join.joinError != null -> stringResource(R.string.common_try_again)
            consented -> stringResource(R.string.common_join)
            else -> stringResource(R.string.group_join_allow_and_join)
        }, { flow.join(allowAI = !consented) }, Modifier.testTag("join.accept"), enabled = !join.joining)
        else PrimaryCapsule(stringResource(R.string.group_join_sign_in_to_join), flow::signInFirst, Modifier.testTag("join.sign-in"))
        QuietCapsule(stringResource(R.string.group_join_use_another_code), flow::backToCode, enabled = !join.joining)
    }
}

/** The AI consent for someone joining a Family: what it is for, in a few lines, the full disclosure one tap away.
 *  "Allow and join" is the consent; nothing is sent before it. */
@Composable private fun FamilyConsent(invite: CodeInvite, disclosure: Boolean, toggle: () -> Unit) {
    PaperCard(Modifier.testTag("join.consent")) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(ImpoIcons.ShieldCheck, null, Modifier.size(20.dp), tint = LocalImpoColors.current.iconStrong)
            Text(FamilyConsentText.title, style = MaterialTheme.typography.titleMedium, color = Ink, modifier = Modifier.semantics { heading() })
        }
        Text(FamilyConsentText.summary(invite.family.name), style = MaterialTheme.typography.bodyMedium, color = Ink)
        Text(FamilyConsentText.recipients, style = MaterialTheme.typography.bodyMedium, color = Muted)
        Text(FamilyConsentText.withdraw, style = MaterialTheme.typography.bodyMedium, color = Muted)
        QuietCapsule(if (disclosure) stringResource(R.string.group_join_hide_the_full_details) else stringResource(R.string.group_join_everything_that_is_sent_and), toggle, Modifier.testTag("join.consent.details"))
        if (disclosure) AiDisclosureText()
    }
}

@Composable private fun AlreadyStep(join: FamilyJoinFlow.State, close: () -> Unit) {
    val mine = join.invite?.family?.name ?: stringResource(R.string.group_join_this_group)
    Icon(ImpoIcons.CircleAlert, null, Modifier.size(26.dp), tint = Apricot)
    Text(stringResource(R.string.group_join_youre_already_in_1_s, mine), style = MaterialTheme.typography.headlineMedium, color = Ink)
    PrimaryCapsule(stringResource(R.string.group_join_stay_in_1_s, mine), close)
}

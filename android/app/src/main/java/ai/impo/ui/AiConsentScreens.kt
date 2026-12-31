package ai.impo.ui

import ai.impo.appString
import androidx.activity.compose.BackHandler
import ai.impo.chineseInterface
import androidx.annotation.StringRes
import androidx.compose.ui.res.stringResource
import ai.impo.R
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import ai.impo.data.AppState
import ai.impo.data.AppViewModel

/**
 * The AI data disclosure (contracts/client-protocol.md, AI data consent; the App Store's Guidelines
 * 5.1.1(i) and 5.1.2(i), shared by every client). The copy is the contract's `aiDisclosure`, word for word.
 */
internal object AiDisclosure {
    val TITLE get() = appString(R.string.ai_consent_allow_ai_processing_question)
    val INTRO get() = appString(R.string.ai_consent_impo_is_an_ai_agent)
    val sent get() = listOf(
        appString(R.string.ai_consent_your_messages_voice_messages_photos),
        appString(R.string.ai_consent_rewind_recordings_their_transcripts_and),
        appString(R.string.ai_consent_your_location_when_a_question),
        appString(R.string.ai_consent_data_you_ask_about_from),
        appString(R.string.ai_consent_for_moments_about_every_four),
        appString(R.string.ai_consent_your_profile_name_languages_city),
        appString(R.string.ai_consent_if_you_turn_on_photo),
        appString(R.string.ai_consent_in_a_group_your_shared),
    )
    val recipients get() = AiRecipient.shown().map { appString(it.provider) to appString(it.role) }
    val CLOSING get() = appString(R.string.ai_consent_impo_shares_your_data_with)
    const val PRIVACY_URL = "https://impo.ai/privacy/#ai"
}

internal enum class AiRecipient(@StringRes val provider: Int, @StringRes val role: Int) {
    Rebyte(R.string.ai_consent_provider_rebyte, R.string.ai_consent_runs_impos_agent_and_passes),
    DeepSeek(R.string.ai_consent_provider_deepseek, R.string.ai_consent_answers_and_writes_your_moments),
    Muse(R.string.ai_consent_provider_muse, R.string.ai_consent_muse_video),
    ClaudePower(R.string.ai_consent_provider_anthropic, R.string.ai_consent_claude_power),
    OpenAIPro(R.string.ai_consent_provider_openai, R.string.ai_consent_pro_openai),
    Seedream(R.string.ai_consent_provider_seedream, R.string.ai_consent_makes_images_on_the_free),
    Doubao(R.string.ai_consent_provider_doubao, R.string.ai_consent_turns_voice_into_text_when),
    DoubaoJobs(R.string.ai_consent_provider_doubao, R.string.ai_consent_chinese_doubao),
    OtherModels(R.string.ai_consent_other_models, R.string.ai_consent_other_models_gpt_gemini_grok),
    GeminiJobs(R.string.ai_consent_provider_google, R.string.ai_consent_chinese_google),
    GeminiOther(R.string.ai_consent_provider_google, R.string.ai_consent_other_google),
    OpenAIJobs(R.string.ai_consent_provider_openai, R.string.ai_consent_chinese_openai),
    ClaudeCalls(R.string.ai_consent_provider_anthropic, R.string.ai_consent_chinese_anthropic);

    companion object {
        private val chinese = listOf(Rebyte, DeepSeek, Muse, GeminiJobs, Seedream, DoubaoJobs, OpenAIPro, ClaudeCalls)
        private val other = listOf(Rebyte, DeepSeek, Muse, ClaudePower, GeminiOther, Seedream, Doubao, OpenAIJobs, OtherModels)

        fun shown(): List<AiRecipient> = if (chineseInterface()) chinese else other
    }
}

@Composable internal fun AiDisclosureText() {
    val context = LocalContext.current
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Icon(ImpoIcons.ShieldCheck, null, Modifier.size(24.dp), tint = LocalImpoColors.current.iconStrong)
        Text(AiDisclosure.TITLE, style = MaterialTheme.typography.headlineMedium, modifier = Modifier.semantics { heading() })
        Text(AiDisclosure.INTRO, style = MaterialTheme.typography.bodyLarge)
        Text(stringResource(R.string.ai_consent_what_is_sent), style = MaterialTheme.typography.titleMedium, modifier = Modifier.semantics { heading() })
        AiDisclosure.sent.forEach { Bullet(buildAnnotatedString { append(it) }) }
        Text(stringResource(R.string.ai_consent_who_receives_it), style = MaterialTheme.typography.titleMedium, modifier = Modifier.semantics { heading() })
        AiDisclosure.recipients.forEach { (name, role) ->
            Bullet(buildAnnotatedString { withStyle(SpanStyle(fontWeight = FontWeight.SemiBold)) { append(name) }; append(" "); append(role) })
        }
        Text(AiDisclosure.CLOSING, color = Muted, style = MaterialTheme.typography.bodyMedium)
        TextButton(onClick = { openWeb(context, AiDisclosure.PRIVACY_URL) }, colors = ButtonDefaults.textButtonColors(contentColor = Ink),
            contentPadding = PaddingValues(0.dp), modifier = Modifier.testTag("aiConsent.privacy")) { Text(stringResource(R.string.ai_consent_read_the_privacy_policy)) }
    }
}

@Composable private fun Bullet(text: androidx.compose.ui.text.AnnotatedString) {
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("•", color = Muted, style = MaterialTheme.typography.bodyMedium)
        Text(text, style = MaterialTheme.typography.bodyMedium)
    }
}

/** The disclosure with Allow and Not now: onboarding's first step and the gate for an account that has not agreed. */
@Composable internal fun AiDisclosurePrompt(saving: Boolean, error: String?, allow: () -> Unit, notNow: () -> Unit) {
    Column(Modifier.fillMaxSize().safeDrawingPadding().padding(horizontal = 22.dp).padding(top = 20.dp, bottom = 12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(vertical = 4.dp)) { PaperCard { AiDisclosureText() } }
        if (error != null) Text(error, color = LocalImpoColors.current.destructive, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.testTag("aiConsent.error"))
        PrimaryCapsule(if (saving) stringResource(R.string.common_saving) else stringResource(R.string.common_allow), allow, Modifier.testTag("onboarding.agree"), enabled = !saving)
        QuietCapsule(stringResource(R.string.common_not_now), notNow, Modifier.testTag("aiConsent.notNow"), enabled = !saving)
    }
}

/** In place of the app while the account has not agreed: the disclosure first, then what is off and why. */
@Composable internal fun AiConsentGate(vm: AppViewModel, state: AppState, startReviewing: Boolean = true) {
    var reviewing by rememberSaveable { mutableStateOf(startReviewing) }
    var page by rememberSaveable { mutableStateOf<String?>(null) }
    val settingsPage = "settings"
    val back: () -> Unit = { page = if (page == settingsPage) null else settingsPage }
    val showGroup: (ai.impo.client.OwnerContext) -> Unit = { target ->
        vm.switchContext(target)
        page = "family/${target.ownerId}"
    }
    if (page == "local-rewind" && state.activeFamily == null && !state.familyOnly) {
        PhoneOnly(vm, state) { page = null }
        return
    }
    BackHandler(enabled = page != null, onBack = back)
    if (page != null) {
        Box(Modifier.fillMaxSize().safeDrawingPadding()) {
            when (page) {
                "plan" -> PlanScreen(vm, state, back)
                "plan/power" -> PlanScreen(vm, state, back, "power")
                "notifications" -> SettingsScreen(vm, state, { }, back, section = "notifications", aiOff = true)
                "settings" -> SettingsScreen(vm, state, { target -> page = target }, back, aiOff = true, openDeletionGroup = showGroup)
                else -> if (page == "family/${state.activeFamily?.ownerId}") {
                    GroupInfoScreen(vm, state, back, {})
                } else {
                    Column {
                        PageHeader(stringResource(R.string.group_info_title), back = back)
                        ContextNotice(vm)
                        ImpoLoadingIndicator()
                    }
                }
            }
        }
        return
    }
    var deletion by remember { mutableStateOf(false) }
    var saving by remember { mutableStateOf(false) }
    val error = state.errors["profile"]?.takeIf { !saving }
    if (reviewing) AiDisclosurePrompt(saving, error, allow = { saving = true; vm.setAiConsent(true) { saving = false } }, notNow = { reviewing = false })
    else Column(Modifier.fillMaxSize().safeDrawingPadding().verticalScroll(rememberScrollState()).padding(horizontal = 22.dp, vertical = 24.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
        Spacer(Modifier.weight(1f))
        ImpoBrandMark(Modifier.size(40.dp))
        Text(stringResource(R.string.ai_consent_ai_is_off), style = MaterialTheme.typography.headlineLarge.copy(fontSize = 29.sp), modifier = Modifier.semantics { heading() })
        Text(stringResource(R.string.ai_consent_impos_chat_rewind_moments_and),
            color = Muted, style = MaterialTheme.typography.bodyLarge.copy(lineHeight = 24.sp))
        Spacer(Modifier.weight(1f))
        if (state.activeFamily == null && !state.familyOnly)
            SecondaryCapsule(appString(R.string.phone_only), { page = "local-rewind" })
        PrimaryCapsule(stringResource(R.string.ai_consent_review), { reviewing = true }, Modifier.testTag("aiConsent.review"))
        SecondaryCapsule(stringResource(R.string.common_settings), { page = settingsPage }, Modifier.testTag("aiConsent.settings"))
        QuietCapsule(stringResource(R.string.common_sign_out), vm::signOut, Modifier.testTag("aiConsent.signOut"))
        QuietCapsule(stringResource(R.string.ai_consent_delete_account), { deletion = true }, Modifier.testTag("aiConsent.deleteAccount"), color = LocalImpoColors.current.destructive)
    }
    if (deletion) DeleteAccountDialog(vm, openFamily = showGroup) { deletion = false }
}

/** Settings > Privacy & AI data: the account's choice, the disclosure, and Allow or Withdraw. */
@Composable internal fun AiDataSharingPanel(vm: AppViewModel, state: AppState) {
    var confirmWithdraw by remember { mutableStateOf(false) }
    val saving = "profile" in state.busy
    Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
        BusyLine(saving)
        Text(if (state.profile.aiConsent == true) stringResource(R.string.ai_consent_allowed_impo_sends_your_data)
            else stringResource(R.string.ai_consent_not_allowed_impo_sends_nothing),
            style = MaterialTheme.typography.bodyLarge, modifier = Modifier.testTag("aiConsent.state"))
        PaperCard { AiDisclosureText() }
        val context = androidx.compose.ui.platform.LocalContext.current
        SettingsLink(stringResource(R.string.settings_privacy_policy), null, ImpoIcons.ShieldCheck, external = true) { openWeb(context, "https://impo.ai/privacy/") }
        if (state.profile.aiConsent == true) SecondaryCapsule(stringResource(R.string.ai_consent_withdraw), { confirmWithdraw = true }, Modifier.testTag("aiConsent.withdraw"), enabled = !saving)
        else PrimaryCapsule(if (saving) stringResource(R.string.common_saving) else stringResource(R.string.common_allow), { vm.setAiConsent(true) }, Modifier.testTag("aiConsent.allow"), enabled = !saving)
        ErrorNotice(state.errors["profile"])
    }
    if (confirmWithdraw) AlertDialog(onDismissRequest = { confirmWithdraw = false }, title = { Text(stringResource(R.string.ai_consent_withdraw_ai_processing_question)) },
        text = { Text(stringResource(R.string.ai_consent_impo_stops_sending_your_data)) },
        confirmButton = { TextButton(onClick = { confirmWithdraw = false; vm.setAiConsent(false) }, Modifier.testTag("aiConsent.withdraw.confirm")) { Text(stringResource(R.string.ai_consent_withdraw), color = LocalImpoColors.current.destructive) } },
        dismissButton = { TextButton(onClick = { confirmWithdraw = false }) { Text(stringResource(R.string.common_cancel)) } })
}

package ai.impo.ui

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
    const val TITLE = "Allow AI processing?"
    const val INTRO = "Impo is an AI agent. To answer you and to write your Moments posts, Rewind notes and memories, Impo sends your data to the AI services below. Nothing is sent until you allow it."
    val sent = listOf(
        "Your messages, voice messages, photos and files",
        "Rewind recordings, their transcripts and places",
        "Your location, when a question depends on where you are",
        "Data you ask about from your connections, such as calendar events, Health records, reminders, contacts and email",
        "For Moments, about every four hours during the day: new email, events and other changes in the online apps you connect, such as Gmail and Google Calendar",
        "Your profile: name, languages, city, time zone, links and memories",
        "If you turn on Photo Recap: a text summary of what your photos show (counts, dates, cities, kinds of place, labels), never the photos",
        "In a group: your shared location and trail, and copies of the photos you share there, when someone in the group asks the group's agent",
    )
    val recipients = listOf(
        "Rebyte" to "runs Impo's agent and passes each request to the model that answers it.",
        "DeepSeek" to "answers and writes your Moments posts and memories in Balanced mode.",
        "Anthropic (Claude)" to "does the same in Power mode.",
        "Google (Gemini)" to "turns voice and Rewinds into text, talks with you in Calls and Gadget Live, writes Rewind notes, makes images on Impo Pro, reads replies aloud and indexes memories for search.",
        "ByteDance (Seedream)" to "makes images on the Free plan, through Rebyte.",
        "ByteDance (Doubao)" to "turns voice into text when it is your voice input service (the default for Chinese).",
        "Other models" to "only when an Impo Pro owner picks one in Power mode: OpenAI (GPT), Google (Gemini), xAI (Grok), Zhipu (GLM), Alibaba (Qwen) or Moonshot (Kimi), through Rebyte.",
    )
    const val CLOSING = "Impo shares your data with them only to provide these features. You can withdraw in Settings > Privacy & AI data at any time; Impo then stops sending data."
    const val PRIVACY_URL = "https://impo.ai/privacy/#ai"
}

@Composable internal fun AiDisclosureText() {
    val context = LocalContext.current
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Icon(ImpoIcons.ShieldCheck, null, Modifier.size(24.dp), tint = LocalImpoColors.current.iconStrong)
        Text(AiDisclosure.TITLE, style = MaterialTheme.typography.headlineMedium, modifier = Modifier.semantics { heading() })
        Text(AiDisclosure.INTRO, style = MaterialTheme.typography.bodyLarge)
        Text("What is sent", style = MaterialTheme.typography.titleMedium, modifier = Modifier.semantics { heading() })
        AiDisclosure.sent.forEach { Bullet(buildAnnotatedString { append(it) }) }
        Text("Who receives it", style = MaterialTheme.typography.titleMedium, modifier = Modifier.semantics { heading() })
        AiDisclosure.recipients.forEach { (name, role) ->
            Bullet(buildAnnotatedString { withStyle(SpanStyle(fontWeight = FontWeight.SemiBold)) { append(name) }; append(" "); append(role) })
        }
        Text(AiDisclosure.CLOSING, color = Muted, style = MaterialTheme.typography.bodyMedium)
        TextButton(onClick = { openWeb(context, AiDisclosure.PRIVACY_URL) }, colors = ButtonDefaults.textButtonColors(contentColor = Ink),
            contentPadding = PaddingValues(0.dp), modifier = Modifier.testTag("aiConsent.privacy")) { Text("Read the privacy policy") }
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
        PrimaryCapsule(if (saving) "Saving…" else "Allow", allow, Modifier.testTag("onboarding.agree"), enabled = !saving)
        QuietCapsule("Not now", notNow, Modifier.testTag("aiConsent.notNow"), enabled = !saving)
    }
}

/** In place of the app while the account has not agreed: the disclosure first, then what is off and why. */
@Composable internal fun AiConsentGate(vm: AppViewModel, state: AppState) {
    var reviewing by rememberSaveable { mutableStateOf(true) }
    var deletion by remember { mutableStateOf(false) }
    var saving by remember { mutableStateOf(false) }
    val error = state.errors["profile"]?.takeIf { !saving }
    if (reviewing) AiDisclosurePrompt(saving, error, allow = { saving = true; vm.setAiConsent(true) { saving = false } }, notNow = { reviewing = false })
    else Column(Modifier.fillMaxSize().safeDrawingPadding().padding(horizontal = 22.dp, vertical = 24.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
        Spacer(Modifier.weight(1f))
        ImpoBrandMark(Modifier.size(40.dp))
        Text("AI is off", style = MaterialTheme.typography.headlineLarge.copy(fontSize = 29.sp), modifier = Modifier.semantics { heading() })
        Text("Impo's chat, Rewind, Moments and memories need AI services to work, so they stay off until you allow AI processing. Your account and data are kept. You can also sign out or delete your account.",
            color = Muted, style = MaterialTheme.typography.bodyLarge.copy(lineHeight = 24.sp))
        Spacer(Modifier.weight(1f))
        PrimaryCapsule("Review", { reviewing = true }, Modifier.testTag("aiConsent.review"))
        SecondaryCapsule("Sign out", vm::signOut, Modifier.testTag("aiConsent.signOut"))
        QuietCapsule("Delete account", { deletion = true }, Modifier.testTag("aiConsent.deleteAccount"), color = LocalImpoColors.current.destructive)
    }
    if (deletion) DeleteAccountDialog(vm) { deletion = false }
}

/** Settings > Privacy & AI data: the account's choice, the disclosure, and Allow or Withdraw. */
@Composable internal fun AiDataSharingPanel(vm: AppViewModel, state: AppState) {
    var confirmWithdraw by remember { mutableStateOf(false) }
    val saving = "profile" in state.busy
    Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
        BusyLine(saving)
        Text(if (state.profile.aiConsent == true) "Allowed. Impo sends your data to the AI services below to provide its features."
            else "Not allowed. Impo sends nothing to AI services, and its AI features are off.",
            style = MaterialTheme.typography.bodyLarge, modifier = Modifier.testTag("aiConsent.state"))
        PaperCard { AiDisclosureText() }
        if (state.profile.aiConsent == true) SecondaryCapsule("Withdraw", { confirmWithdraw = true }, Modifier.testTag("aiConsent.withdraw"), enabled = !saving)
        else PrimaryCapsule(if (saving) "Saving…" else "Allow", { vm.setAiConsent(true) }, Modifier.testTag("aiConsent.allow"), enabled = !saving)
        ErrorNotice(state.errors["profile"])
    }
    if (confirmWithdraw) AlertDialog(onDismissRequest = { confirmWithdraw = false }, title = { Text("Withdraw AI processing?") },
        text = { Text("Impo stops sending your data to AI services. Chat, Rewind, Moments and memories turn off, and an active Rewind stops. Your account and data are kept.") },
        confirmButton = { TextButton(onClick = { confirmWithdraw = false; vm.setAiConsent(false) }, Modifier.testTag("aiConsent.withdraw.confirm")) { Text("Withdraw", color = LocalImpoColors.current.destructive) } },
        dismissButton = { TextButton(onClick = { confirmWithdraw = false }) { Text("Cancel") } })
}

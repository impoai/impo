package ai.impo.ui

import ai.impo.client.*
import ai.impo.data.*
import android.content.ClipboardManager
import android.content.Context
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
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
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.OffsetMapping
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.input.TransformedText
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle

// Joining a Family with a code (contracts/family-everyday.md, Invite codes): the code, who invited you, then the
// app's own sign-in, any way. A new person gets no personal setup and no permission prompts. The same steps as iOS
// FamilyJoinView.

internal object FamilyConsentText {
    const val title = "Impo uses AI"
    fun summary(family: String) = "When you allow AI, what you write, record and set up in $family, your shared location and the photos you share there are sent to AI services, so the group's agent can answer and help."
    const val recipients = "They go to the services that run Impo's agent: Rebyte, with DeepSeek, Anthropic (Claude) and Google (Gemini)."
    const val withdraw = "This applies to your Impo account. You can withdraw in Settings at any time; Impo then stops sending data."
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
    BackHandler(!join.joining) { close() }
    Surface(Modifier.fillMaxSize().frostedBackground(), color = androidx.compose.ui.graphics.Color.Transparent, contentColor = Ink) {
        Column(Modifier.fillMaxSize().safeDrawingPadding()) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp)) {
                TextButton(close, Modifier.heightIn(min = 44.dp).testTag("join.close"), enabled = !join.joining, colors = ButtonDefaults.textButtonColors(contentColor = Ink)) { Text("Not now") }
            }
            Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).imePadding().padding(horizontal = 22.dp, vertical = 12.dp).widthIn(max = 560.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp)) {
                when (val step = join.step) {
                    FamilyJoinFlow.Step.Code -> CodeStep(flow, join)
                    FamilyJoinFlow.Step.Found -> FoundStep(vm, state, flow, join)
                    is FamilyJoinFlow.Step.AlreadyInFamily -> AlreadyStep(state, join, step.reason, close)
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
    Heading("Join a group")
    Text("Got an invite? Paste the code from it, or type it.", style = MaterialTheme.typography.bodyLarge, color = Muted)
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
            label = { Text("Invite code") }, shape = RoundedCornerShape(14.dp),
            keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Characters, autoCorrectEnabled = false, keyboardType = KeyboardType.Ascii, imeAction = ImeAction.Go),
            keyboardActions = KeyboardActions(onGo = { if (join.canCheck) flow.check() }))
        // Reads the clipboard only when tapped.
        SecondaryCapsule("Paste", {
            val clip = (context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).primaryClip
            val text = clip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(context)?.toString().orEmpty()
            flow.paste(text)
        }, Modifier.testTag("join.paste"), fill = false)
    }
    join.codeError?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = LocalImpoColors.current.destructive, modifier = Modifier.testTag("join.code.error")) }
    PrimaryCapsule(if (join.checking) "Checking…" else "Join", flow::check, Modifier.testTag("join.check"), enabled = join.canCheck)
    Text("Each person can be in one group. The code shows who invited you; next you sign in, with your phone number or any other way.", style = MaterialTheme.typography.labelMedium, color = Muted)
}

private fun expiry(invite: CodeInvite): String =
    familyInstant(invite.expiresAt)?.atZone(java.time.ZoneId.systemDefault())?.format(java.time.format.DateTimeFormatter.ofPattern("MMM d, yyyy"))?.let(FamilyText::expires).orEmpty()

@Composable private fun FoundStep(vm: AppViewModel, state: AppState, flow: FamilyJoinFlow, join: FamilyJoinFlow.State) {
    val invite = join.invite ?: return
    val signedIn = vm.joinSignedIn
    val family = invite.family.name
    var disclosure by remember { mutableStateOf(false) }
    Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
        PersonAvatar(invite.from.displayName, invite.from.imageUrl, 52.dp)
        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text("${invite.from.displayName} invited you to $family", style = MaterialTheme.typography.titleLarge, color = Ink)
            Text(expiry(invite), style = MaterialTheme.typography.labelMedium, color = Muted)
        }
    }
    if (invite.family.people.isNotEmpty()) Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
        FacePile(invite.family.people.map { LookPerson(it.name, it.imageUrl) }, 34.dp)
        Text(familyInLine(invite.family.people.map { it.name }, family), style = MaterialTheme.typography.bodyMedium, color = Muted)
    }
    val consented = state.profile.aiConsent == true
    if (signedIn) {
        ChangeRow(ImpoIcons.Plus, "Added:", " $family, with its own chat, Moments and gadgets. Switch to it at the top of the app.")
        ChangeRow(ImpoIcons.User, "Still just yours:", " your recordings, the photos on this phone and your chats with your agent. Nothing is moved, shared or deleted.")
        ChangeRow(ImpoIcons.Users, "Seen by everyone in $family:", " what is said, recorded and set up there.")
        LocationRow(family)
        if (consented) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Icon(ImpoIcons.ShieldCheck, null, Modifier.size(20.dp), tint = LocalImpoColors.current.iconStrong)
                Text("You allowed AI processing. In $family, the group's agent uses only what's shared in the group.", style = MaterialTheme.typography.bodyMedium, color = Muted)
            }
            QuietCapsule(if (disclosure) "Hide what is sent" else "What is sent and who receives it", { disclosure = !disclosure })
            if (disclosure) PaperCard { AiDisclosureText() }
        } else FamilyConsent(invite, disclosure) { disclosure = !disclosure }
    } else {
        // Not signed in yet: what joining means, and that any way of signing in works. The AI choice is asked after
        // sign-in, when the app knows whether this person already made it.
        ChangeRow(ImpoIcons.Users, "Shared with everyone in $family:", " one chat, Moments and gadgets. Each message shows who sent it. Rewind stays only yours.")
        LocationRow(family)
        ChangeRow(ImpoIcons.User, "Next, sign in.", " Your phone number is enough; Google or email work too. If you already use Impo, sign in the way you always do.")
    }
    join.joinError?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = LocalImpoColors.current.destructive, modifier = Modifier.testTag("join.error")) }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (signedIn) PrimaryCapsule(when {
            join.joining -> "Joining…"
            join.joinError != null -> "Try again"
            consented -> "Join $family"
            else -> "Allow and join"
        }, { if (!consented) flow.setAllowAI(true); flow.join() }, Modifier.testTag("join.accept"), enabled = !join.joining)
        else PrimaryCapsule("Sign in to join", flow::signInFirst, Modifier.testTag("join.sign-in"))
        QuietCapsule("Use another code", flow::backToCode, enabled = !join.joining)
    }
}

/** Joining turns location sharing on, and the reporter asks for location permission right after it. */
@Composable private fun LocationRow(family: String) =
    ChangeRow(ImpoIcons.MapPin, FamilyText.locationTitle, " " + FamilyText.locationDetail(family), Modifier.testTag("join.location"))

@Composable private fun ChangeRow(icon: androidx.compose.ui.graphics.vector.ImageVector, bold: String, rest: String, modifier: Modifier = Modifier) {
    Row(modifier, horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.Top) {
        Box(Modifier.size(32.dp).clip(CircleShape).background(Sage), contentAlignment = Alignment.Center) {
            Icon(icon, null, Modifier.size(18.dp), tint = LocalImpoColors.current.iconStrong)
        }
        Text(buildAnnotatedString { withStyle(SpanStyle(fontWeight = FontWeight.SemiBold)) { append(bold) }; append(rest) },
            style = MaterialTheme.typography.bodyMedium, color = Ink, modifier = Modifier.weight(1f))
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
        QuietCapsule(if (disclosure) "Hide the full details" else "Everything that is sent and who receives it", toggle, Modifier.testTag("join.consent.details"))
        if (disclosure) AiDisclosureText()
    }
}

@Composable private fun AlreadyStep(state: AppState, join: FamilyJoinFlow.State, reason: String, close: () -> Unit) {
    // A super admin may be in several Families: "this Family" is the one the code is for.
    val mine = (if (reason == "already_in_this_family") join.invite?.family?.name else null) ?: state.family?.name ?: "a group"
    Icon(ImpoIcons.CircleAlert, null, Modifier.size(26.dp), tint = Apricot)
    Text("You're already in $mine.", style = MaterialTheme.typography.headlineMedium, color = Ink)
    Text(if (reason == "already_in_this_family") "This code is for $mine, so there's nothing more to do."
        else "${join.invite?.from?.displayName ?: "Someone"} invited you to ${join.invite?.family?.name ?: "another group"}. Each person can be in one group, so to join it you would first leave $mine in Group settings. Leaving doesn't move or delete your own photos, recordings or chats.",
        style = MaterialTheme.typography.bodyLarge, color = Ink)
    PrimaryCapsule("Stay in $mine", close)
}

package ai.impo.ui

import ai.impo.data.*
import ai.impo.interfaceLocale
import ai.impo.appString
import androidx.compose.ui.res.stringResource
import ai.impo.R
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.autofill.ContentType
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentType
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.OffsetMapping
import androidx.compose.ui.text.input.TransformedText
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.launch

/** Phone first: country + number, then one SMS code for sign-in, sign-up and adding a number. */
@Composable internal fun PhoneSignInSection(flow: PhoneCodeFlow, enabled: Boolean) {
    val state by flow.state.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    val deviceRegion = LocalConfiguration.current.locales[0]?.country
    var region by rememberSaveable { mutableStateOf(PhoneNumbers.defaultRegion(deviceRegion)) }
    var digits by rememberSaveable { mutableStateOf("") }
    var code by remember { mutableStateOf("") }
    val idle = enabled && !state.busy
    val e164 = PhoneNumbers.e164(region, digits)
    fun verify(entered: String) { code = ""; scope.launch { flow.verify(entered) } }
    when (state.step) {
        PhoneStep.Number -> {
            PhoneNumberField(region, digits, { region = it }, { digits = it }, idle)
            PrimaryCapsule(if (state.busy) stringResource(R.string.phone_sign_in_section_sending_code) else stringResource(R.string.common_continue), { e164?.let { scope.launch { flow.sendCode(it) } } },
                Modifier.testTag("auth.phoneContinue"), enabled = idle && e164 != null)
        }
        PhoneStep.Code -> {
            Text(stringResource(R.string.phone_sign_in_section_enter_the_code_sent_to, PhoneNumbers.display(state.phone)), color = Muted, style = MaterialTheme.typography.bodySmall)
            CodeField(code, { entered ->
                code = entered
                if (entered.length == 6 && idle && state.codeSent) verify(entered)
            }, idle)
            PrimaryCapsule(if (state.busy) stringResource(R.string.phone_sign_in_section_verifying) else stringResource(R.string.phone_sign_in_section_verify), { verify(code) },
                Modifier.testTag("auth.phoneVerify"), enabled = idle && code.length == 6 && state.codeSent)
            // iOS: Resend and Change number share one row of small forest text actions.
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                TextButton({ scope.launch { flow.resend() } }, Modifier.heightIn(min = 44.dp).testTag("auth.phoneResend"), enabled = idle,
                    contentPadding = PaddingValues(0.dp), colors = ButtonDefaults.textButtonColors(contentColor = Forest)) { Text(stringResource(R.string.phone_sign_in_section_resend_code), style = MaterialTheme.typography.bodySmall) }
                TextButton({ code = ""; flow.startOver() }, Modifier.heightIn(min = 44.dp), enabled = idle,
                    contentPadding = PaddingValues(0.dp), colors = ButtonDefaults.textButtonColors(contentColor = Forest)) { Text(stringResource(R.string.phone_sign_in_section_change_number), style = MaterialTheme.typography.bodySmall) }
            }
        }
        PhoneStep.Complete -> ImpoLoadingIndicator()
    }
    ErrorNotice(state.error)
}

/** One field: the country button (flag, calling code, chevron), a divider, then the number grouped as it is typed. */
@Composable private fun PhoneNumberField(region: String, digits: String, onRegion: (String) -> Unit, onDigits: (String) -> Unit,
    enabled: Boolean) {
    val colors = LocalImpoColors.current
    val country = remember(region) { PhoneNumbers.country(region) }
    var field by remember { mutableStateOf(TextFieldValue(digits, TextRange(digits.length))) }
    // A pasted "+…" number or a new country changes the digits from outside the field.
    LaunchedEffect(digits) { if (field.text != digits && !field.text.startsWith("+")) field = TextFieldValue(digits, TextRange(digits.length)) }
    val grouping = remember(region) { PhoneGrouping(region) }
    var picking by remember { mutableStateOf(false) }
    val interaction = remember { MutableInteractionSource() }
    val focused by interaction.collectIsFocusedAsState()
    // iOS: one 48dp field surface with no label above; the edge turns forest while focused.
    Column(Modifier.fillMaxWidth()) {
        Surface(shape = RoundedCornerShape(12.dp), color = colors.raisedPaper,
            border = BorderStroke(1.dp, if (focused) colors.forest.copy(alpha = .6f) else colors.borderStrong)) {
            Row(Modifier.fillMaxWidth().heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
                Row(Modifier.fillMaxHeight().clickable(enabled = enabled) { picking = true }.padding(start = 16.dp, end = 12.dp)
                    .heightIn(min = 48.dp).testTag("auth.phoneCountry"), verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(country.flag, fontSize = 20.sp)
                    Text("+${country.dialCode}", style = MaterialTheme.typography.bodyLarge.copy(fontFeatureSettings = "tnum"), color = Ink)
                    Icon(ImpoIcons.ChevronDown, contentDescription = stringResource(R.string.phone_sign_in_section_choose_country_1_s, country.name), tint = QuietIcon, modifier = Modifier.size(14.dp))
                }
                VerticalDivider(Modifier.height(24.dp), color = colors.borderStrong)
                Box(Modifier.weight(1f).padding(horizontal = 12.dp), contentAlignment = Alignment.CenterStart) {
                    if (field.text.isEmpty()) Text(PhoneNumbers.example(region), style = MaterialTheme.typography.bodyLarge, color = Muted.copy(alpha = 0.7f))
                    BasicTextField(field, { next ->
                        if ('+' in next.text) {
                            // "+" starts an international number; once its calling code is known the country switches
                            // and the field keeps the national part.
                            val typed = "+" + next.text.substringAfter('+').filter { it.isDigit() }.take(17)
                            val split = PhoneNumbers.splitInternational(typed, region)
                            if (split == null) { field = TextFieldValue(typed, TextRange(typed.length)); onDigits("") }
                            else { field = TextFieldValue(split.second, TextRange(split.second.length)); onRegion(split.first); onDigits(split.second) }
                        } else {
                            val kept = next.text.filter { it.isDigit() }.take(17)
                            field = if (kept == next.text) next else TextFieldValue(kept, TextRange(kept.length))
                            onDigits(kept)
                        }
                    }, Modifier.fillMaxWidth().semantics { contentType = ContentType.PhoneNumber; contentDescription = appString(R.string.phone_sign_in_section_phone_number) }.testTag("auth.phone"),
                        enabled = enabled, singleLine = true, interactionSource = interaction, visualTransformation = grouping,
                        textStyle = MaterialTheme.typography.bodyLarge.copy(color = Ink), cursorBrush = SolidColor(colors.forest),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Phone, autoCorrectEnabled = false))
                }
            }
        }
    }
    if (picking) CountryPicker(region, { onRegion(it); picking = false }) { picking = false }
}

/**
 * Shows the typed digits grouped for the country, e.g. "(415) 555-0100", while the field keeps only digits,
 * so fast typing and the keyboard's own edits never fight the formatting.
 */
internal class PhoneGrouping(private val region: String) : VisualTransformation {
    override fun filter(text: AnnotatedString): TransformedText {
        if (!text.text.all { it.isDigit() }) return TransformedText(text, OffsetMapping.Identity)
        val shown = PhoneNumbers.formatNational(region, text.text)
        if (shown.count { it.isDigit() } != text.length) return TransformedText(text, OffsetMapping.Identity)
        return TransformedText(AnnotatedString(shown), object : OffsetMapping {
            override fun originalToTransformed(offset: Int) = positionAfterDigits(shown, offset)
            override fun transformedToOriginal(offset: Int) = shown.take(offset).count { it.isDigit() }
        })
    }
}

internal fun positionAfterDigits(text: String, count: Int): Int {
    if (count <= 0) return 0
    var seen = 0
    text.forEachIndexed { index, char -> if (char.isDigit() && ++seen == count) return index + 1 }
    return text.length
}

/** Search by name, ISO code or calling code; US and Canada first, then every country A–Z. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable internal fun CountryPicker(selected: String, choose: (String) -> Unit, dismiss: () -> Unit) {
    val countries = remember { PhoneNumbers.countries(interfaceLocale()) }
    val pinned = remember(countries) { PhoneNumbers.pinned.mapNotNull { region -> countries.find { it.region == region } } }
    var query by remember { mutableStateOf("") }
    val matches = remember(query, countries) { PhoneNumbers.search(countries, query) }
    ModalBottomSheet(onDismissRequest = dismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = Paper, contentColor = Ink, modifier = Modifier.testTag("auth.countryPicker")) {
        Column(Modifier.padding(horizontal = 20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(stringResource(R.string.phone_sign_in_section_country_or_region), style = MaterialTheme.typography.titleMedium, color = Ink)
            val colors = LocalImpoColors.current
            OutlinedTextField(query, { query = it }, Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("auth.countrySearch"), singleLine = true,
                placeholder = { Text(stringResource(R.string.phone_sign_in_section_search_countries), color = Muted) },
                leadingIcon = { Icon(ImpoIcons.Search, null, tint = Muted, modifier = Modifier.size(18.dp)) },
                textStyle = MaterialTheme.typography.bodyLarge, shape = RoundedCornerShape(12.dp),
                keyboardOptions = KeyboardOptions(autoCorrectEnabled = false),
                colors = OutlinedTextFieldDefaults.colors(focusedContainerColor = colors.raisedPaper, unfocusedContainerColor = colors.raisedPaper,
                    unfocusedBorderColor = colors.borderStrong, focusedBorderColor = colors.forest))
        }
        LazyColumn(Modifier.fillMaxWidth().padding(top = 8.dp), contentPadding = PaddingValues(bottom = 24.dp)) {
            if (query.isBlank()) {
                items(pinned, key = { "pinned:${it.region}" }) { CountryRow(it, it.region == selected) { choose(it.region) } }
                item(key = "divider") { HorizontalDivider(Modifier.padding(horizontal = 20.dp, vertical = 6.dp), color = LocalImpoColors.current.borderStrong) }
            }
            items(matches, key = { it.region }) { CountryRow(it, it.region == selected) { choose(it.region) } }
            if (matches.isEmpty()) item(key = "empty") {
                Text(stringResource(R.string.phone_sign_in_section_no_matches), color = Muted, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(20.dp))
            }
        }
    }
}

@Composable private fun CountryRow(country: PhoneCountry, selected: Boolean, choose: () -> Unit) {
    Row(Modifier.fillMaxWidth().clickable(onClick = choose).heightIn(min = 52.dp).padding(horizontal = 20.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(country.flag, fontSize = 22.sp)
        Text(country.name, style = MaterialTheme.typography.bodyLarge, color = Ink, modifier = Modifier.weight(1f))
        Text("+${country.dialCode}", style = MaterialTheme.typography.bodyMedium, color = Muted)
        Box(Modifier.size(20.dp)) { if (selected) Icon(ImpoIcons.Check, stringResource(R.string.phone_sign_in_section_selected), tint = LocalImpoColors.current.forest) }
    }
}

/** Six digits, spaced wide; the keyboard offers the code from the SMS. */
@Composable private fun CodeField(code: String, onCode: (String) -> Unit, enabled: Boolean) {
    val colors = LocalImpoColors.current
    OutlinedTextField(code, { onCode(it.filter { char -> char.isDigit() }.take(6)) },
        Modifier.fillMaxWidth().heightIn(min = 56.dp).semantics { contentType = ContentType.SmsOtpCode }.testTag("auth.phoneCode"),
        enabled = enabled, singleLine = true, placeholder = { Text(stringResource(R.string.sign_in_verification_placeholder), Modifier.fillMaxWidth(), color = Muted.copy(alpha = 0.5f),
            textAlign = TextAlign.Center, letterSpacing = 8.sp, style = MaterialTheme.typography.titleLarge) },
        textStyle = MaterialTheme.typography.titleLarge.copy(textAlign = TextAlign.Center, letterSpacing = 8.sp, color = Ink),
        shape = RoundedCornerShape(12.dp),
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword, autoCorrectEnabled = false),
        colors = OutlinedTextFieldDefaults.colors(focusedContainerColor = colors.raisedPaper, unfocusedContainerColor = colors.raisedPaper,
            disabledContainerColor = colors.raisedPaper, unfocusedBorderColor = colors.borderStrong, focusedBorderColor = colors.forest))
}

/** Add a phone number to the signed-in account. Prompted once after sign-in (close = Not now) and opened from Settings. */
@Composable internal fun AddPhoneScreen(flow: AddPhoneFlow, prompt: Boolean, close: () -> Unit) {
    val state by flow.state.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    fun dismiss() {
        if (state.busy) return
        // A skip that can't be saved still closes for now; the prompt returns on a later launch.
        if (prompt) scope.launch { flow.skip(); close() } else close()
    }
    LaunchedEffect(state.step) { if (state.step == PhoneStep.Complete) close() }
    BackHandler { dismiss() }
    Column(Modifier.fillMaxSize().safeDrawingPadding().imePadding().verticalScroll(rememberScrollState()).padding(horizontal = 22.dp).padding(bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)) {
        if (!prompt) TextButton(onClick = ::dismiss, enabled = !state.busy, modifier = Modifier.padding(top = 8.dp).heightIn(min = 48.dp).testTag("phone.notNow"),
            colors = ButtonDefaults.textButtonColors(contentColor = Ink)) { Text(stringResource(R.string.common_cancel)) }
        else Spacer(Modifier.height(8.dp))
        BrandTile(64.dp)
        PageHeading(stringResource(R.string.phone_sign_in_section_add_your_phone_number))
        Text(stringResource(R.string.phone_sign_in_section_sign_in_with_it_next), color = Muted, style = MaterialTheme.typography.bodyLarge.copy(lineHeight = 24.sp))
        PhoneSignInSection(flow, enabled = true)
        // The prompt's way out sits under the main button, where a skip is expected.
        if (prompt) TextButton(onClick = ::dismiss, enabled = !state.busy, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("phone.notNow"),
            colors = ButtonDefaults.textButtonColors(contentColor = Muted)) { Text(stringResource(R.string.common_not_now), style = MaterialTheme.typography.bodyLarge) }
    }
}

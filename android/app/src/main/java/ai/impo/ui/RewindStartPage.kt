package ai.impo.ui

import ai.impo.appString
import ai.impo.R
import android.content.Context
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import ai.impo.data.AppState
import ai.impo.data.AppViewModel
import ai.impo.nativebridge.PhoneSpeech
import ai.impo.nativebridge.SpeechModel
import android.Manifest
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.*
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import java.util.Locale
import kotlinx.coroutines.delay
import ai.impo.nativebridge.NativeBridge

internal fun rewindStartShown(open: Boolean, route: String): Boolean = open && !route.startsWith("plan/")

@Composable internal fun rememberPhoneStart(vm: AppViewModel, state: AppState, denied: () -> Unit): (Long, String) -> Unit {
    val context = LocalContext.current
    val login = state.account
    var request by remember(login?.requestScope) { mutableStateOf<Pair<Long, String>?>(null) }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { grants ->
        val choice = request ?: return@rememberLauncherForActivityResult
        request = null
        if (login == null || state.familyOnly || login.requestScope != vm.auth.state.value.account?.requestScope)
            return@rememberLauncherForActivityResult
        if (Manifest.permission.RECORD_AUDIO in grants) context.noteDevicePermission(Manifest.permission.RECORD_AUDIO)
        if (grants[Manifest.permission.RECORD_AUDIO] == true)
            NativeBridge.startEcho(context, login.id, choice.first, choice.second)
        else denied()
    }
    return { seconds, language ->
        request = seconds to language
        launcher.launch(buildList {
            add(Manifest.permission.RECORD_AUDIO)
            if (context.canRequestNotificationPermission()) {
                context.noteNotificationRequest()
                add(Manifest.permission.POST_NOTIFICATIONS)
            }
        }.toTypedArray())
    }
}

internal fun phoneLanguageTitle(tag: String, display: Locale): String {
    val locale = Locale.forLanguageTag(tag.replace("cmn-", "zh-"))
    return locale.getDisplayName(display).replaceFirstChar { it.titlecase(display) }
}

@Composable internal fun PhoneLanguagePicker(language: String, choose: (String) -> Unit) {
    val context = LocalContext.current
    val locale = context.resources.configuration.locales[0]
    var expanded by remember { mutableStateOf(false) }
    var model by remember(language) { mutableStateOf(SpeechModel.CHECKING) }
    var request by remember(language) { mutableIntStateOf(0) }
    LaunchedEffect(language, request) {
        model = if (request > 0) SpeechModel.INSTALLING else SpeechModel.CHECKING
        model = if (request > 0) PhoneSpeech.install(language) else PhoneSpeech.model(language)
        while (model == SpeechModel.INSTALLING) {
            delay(4000)
            model = PhoneSpeech.model(language)
        }
    }
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(appString(R.string.phone_language), color = Ink, style = MaterialTheme.typography.labelLarge)
        TextButton(onClick = { expanded = true }, modifier = Modifier.testTag("rewind.language")) {
            Text(phoneLanguageTitle(language, locale), color = Forest)
            Icon(ImpoIcons.ChevronDown, null, Modifier.size(18.dp), tint = Forest)
        }
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            PhoneSpeech.languages.forEach { code ->
                DropdownMenuItem(text = { Text(phoneLanguageTitle(code, locale)) }, onClick = {
                    expanded = false
                    choose(code)
                })
            }
        }
        Text(appString(when (model) {
            SpeechModel.READY -> R.string.phone_available
            SpeechModel.CHECKING -> R.string.phone_checking
            SpeechModel.DOWNLOAD -> R.string.phone_model
            SpeechModel.INSTALLING -> R.string.phone_installing
            SpeechModel.UNSUPPORTED -> R.string.phone_unsupported
            SpeechModel.ERROR -> R.string.phone_model_error
        }), color = Muted, style = MaterialTheme.typography.bodyMedium)
        if (model == SpeechModel.DOWNLOAD || model == SpeechModel.ERROR)
            TextButton(onClick = { request++ }) { Text(appString(R.string.phone_install)) }
        Text(appString(R.string.phone_metrics), color = Muted, style = MaterialTheme.typography.labelMedium)
    }
}

@Composable internal fun PhoneRewindSettings(state: AppState) {
    val id = state.account?.id ?: return
    if (state.activeFamily != null || state.familyOnly) return
    val context = LocalContext.current
    var language by remember(id) { mutableStateOf(NativeBridge.phoneLanguage(context, id)) }
    FormSection(header = appString(R.string.rewind_on_this_device), footer = appString(R.string.phone_privacy)) {
        PhoneLanguagePicker(language) {
            language = it
            NativeBridge.setPhoneLanguage(context, id, it)
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable internal fun RewindStartPage(state: AppState, dismiss: () -> Unit, seeAll: (() -> Unit)? = null, start: (Long, String) -> Unit) {
    val context = LocalContext.current
    val id = state.account?.id ?: return
    val preferences = remember { context.getSharedPreferences("rewind_introduction", Context.MODE_PRIVATE) }
    val key = "local_consent_$id"
    val firstTime = remember(key) { !preferences.getBoolean(key, false) }
    var length by remember(id) { mutableLongStateOf(NativeBridge.sessionLengthSeconds(context, id)) }
    var language by remember(id) { mutableStateOf(NativeBridge.phoneLanguage(context, id)) }
    RewindPageDialog(appString(R.string.rewind_start_page_start_rewind), dismiss, tag = "rewind.start") {
        if (seeAll != null) Column(Modifier.fillMaxWidth().impoReadingCard()) {
            StudyRow(appString(R.string.rewind_start_page_see_all_rewinds), icon = ImpoIcons.List, modifier = Modifier.testTag("rewind.start.seeAll"),
                onClick = { dismiss(); seeAll() })
        }
        PaperCard {
            Icon(ImpoIcons.ShieldCheck, null, Modifier.size(24.dp), tint = LocalImpoColors.current.iconStrong)
            Text(appString(R.string.phone_privacy), style = MaterialTheme.typography.bodyLarge.copy(lineHeight = 26.sp))
        }
        PhoneLanguagePicker(language) { language = it }
        Column(Modifier.testTag("listening.length"), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(appString(R.string.rewind_start_page_rewind_for), style = MaterialTheme.typography.labelLarge, color = Ink)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                NativeBridge.sessionLengthSeconds.forEach { seconds ->
                    RewindChoiceChip(NativeBridge.lengthLabel(seconds), length == seconds, { length = seconds },
                        Modifier.testTag("echo.length.${seconds / 3600}h"))
                }
            }
            Text(appString(R.string.phone_limit), color = Muted, style = MaterialTheme.typography.labelMedium)
        }
        if (firstTime) Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(appString(R.string.rewind_start_page_before_you_start_a_rewind), color = Muted, style = MaterialTheme.typography.labelMedium)
            TextButton(onClick = { openWeb(context, "https://impo.ai/privacy/") }, contentPadding = PaddingValues(0.dp)) { Text(appString(R.string.common_privacy_policy)) }
        }
        Button(onClick = {
            preferences.edit().putBoolean(key, true).apply()
            start(length, language)
        }, shape = CircleShape, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("echo.confirm")) {
            RewindMark(26.dp); Spacer(Modifier.width(8.dp))
            Text(appString(if (firstTime) R.string.rewind_start_page_agree_and_start_rewind else R.string.rewind_start_page_start_rewind))
        }
    }
}

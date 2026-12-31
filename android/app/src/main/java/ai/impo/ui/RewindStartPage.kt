package ai.impo.ui

import ai.impo.appString
import ai.impo.R
import android.content.Context
import android.content.pm.PackageManager
import androidx.core.content.ContextCompat
import androidx.compose.runtime.saveable.rememberSaveable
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
import ai.impo.nativebridge.PhoneRewindStore
import ai.impo.nativebridge.PhoneRewindWorker
import ai.impo.nativebridge.SpeechModel
import android.Manifest
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.*
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import java.util.Locale
import kotlinx.coroutines.delay
import ai.impo.nativebridge.NativeBridge

internal fun rewindStartShown(open: Boolean, route: String, listAlongside: Boolean = false): Boolean =
    open && (listAlongside || !route.startsWith("plan/"))

private class PhoneStart(val pending: Boolean, val launch: (Long, String, String?) -> Unit)

@Composable private fun rememberPhoneStart(vm: AppViewModel, state: AppState, dismiss: () -> Unit, denied: () -> Unit): PhoneStart {
    val context = LocalContext.current
    val login = state.account
    var request by rememberSaveable(login?.requestScope) { mutableStateOf<Triple<String, Long, String>?>(null) }
    var grant by rememberSaveable(login?.contextScope) { mutableStateOf<String?>(null) }
    fun permitted() = ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
    fun finish() {
        val choice = request ?: return
        request = null
        dismiss()
        if (login == null || state.activeFamily != null || state.familyOnly || login.contextScope != vm.auth.state.value.account?.contextScope) return
        if (NativeBridge.accountFor(login.id)?.captureSession?.token != choice.first) {
            NativeBridge.startUnavailable()
            return
        }
        if (permitted()) NativeBridge.startEcho(context, login.id, choice.second, choice.third,
            grant.takeIf { state.profile.aiConsent == true }) else denied()
    }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { grants ->
        if (Manifest.permission.RECORD_AUDIO in grants) context.noteDevicePermission(Manifest.permission.RECORD_AUDIO)
        finish()
    }
    return PhoneStart(request != null) launch@{ seconds, language, shownGrant ->
        if (request != null || login == null || state.familyOnly || state.activeFamily != null) return@launch
        if (!NativeBridge.recording.value.canStart) { dismiss(); return@launch }
        val account = NativeBridge.accountFor(login.id)
        if (account == null) {
            dismiss()
            NativeBridge.startUnavailable()
            return@launch
        }
        grant = shownGrant
        request = Triple(account.captureSession.token, seconds, language)
        val needed = buildList {
            if (!permitted()) add(Manifest.permission.RECORD_AUDIO)
            if (context.canRequestNotificationPermission()) {
                context.noteNotificationRequest()
                add(Manifest.permission.POST_NOTIFICATIONS)
            }
        }
        if (needed.isEmpty()) finish() else try {
            launcher.launch(needed.toTypedArray())
        } catch (_: IllegalStateException) {
            request = null
            dismiss()
            NativeBridge.startUnavailable()
        }
    }
}

internal fun phoneLanguageTitle(tag: String, display: Locale): String {
    val locale = Locale.forLanguageTag(tag.replace("cmn-", "zh-"))
    return locale.getDisplayName(display).replaceFirstChar { it.titlecase(display) }
}

@Composable internal fun PhoneLanguagePicker(language: String, locked: Boolean = false, choose: (String) -> Unit) {
    val context = LocalContext.current
    val locale = context.resources.configuration.locales[0]
    var expanded by remember { mutableStateOf(false) }
    var model by remember(language) { mutableStateOf(SpeechModel.CHECKING) }
    var request by remember(language) { mutableIntStateOf(0) }
    LaunchedEffect(language, request) {
        val account = NativeBridge.account()
        model = if (request > 0) SpeechModel.INSTALLING else SpeechModel.CHECKING
        model = if (request > 0) PhoneSpeech.install(language) else PhoneSpeech.model(language)
        while (model == SpeechModel.INSTALLING) {
            delay(4000)
            model = PhoneSpeech.model(language)
        }
        if (account != null && model == SpeechModel.READY && PhoneRewindStore.shelf.value.items.any {
                it.incremental && it.language == language && it.processed < it.count
            }) PhoneRewindWorker.languageReady(context, account, language)
    }
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(appString(R.string.phone_language), color = Ink, style = MaterialTheme.typography.labelLarge)
        TextButton(onClick = { expanded = true }, enabled = !locked, modifier = Modifier.testTag("rewind.language")) {
            Text(phoneLanguageTitle(language, locale), color = Forest)
            if (!locked) Icon(ImpoIcons.ChevronDown, null, Modifier.size(18.dp), tint = Forest)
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

@Composable internal fun PhoneRewindSettings(vm: AppViewModel, state: AppState) {
    val id = state.account?.id ?: return
    if (state.activeFamily != null || state.familyOnly) return
    val context = LocalContext.current
    var language by remember(id) { mutableStateOf(NativeBridge.phoneLanguage(context, id)) }
    FormSection(header = appString(R.string.rewind_on_this_device), footer = appString(R.string.phone_privacy)) {
        NotesChoice(vm, state)
        FormDivider()
        PhoneLanguagePicker(language) {
            language = it
            NativeBridge.setPhoneLanguage(context, id, it)
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable internal fun RewindStartPage(vm: AppViewModel, state: AppState, dismiss: () -> Unit,
    denied: () -> Unit, seeAll: (() -> Unit)? = null) {
    val context = LocalContext.current
    val id = state.account?.id ?: return
    val start = rememberPhoneStart(vm, state, dismiss, denied)
    val shelf by PhoneRewindStore.shelf.collectAsStateWithLifecycle()
    val grant = shelf.takeIf { it.owner == id && state.profile.aiConsent == true }?.notes?.grant
    val preferences = remember { context.getSharedPreferences("rewind_introduction", Context.MODE_PRIVATE) }
    val key = "local_consent_$id"
    val firstTime = remember(key) { !preferences.getBoolean(key, false) }
    var length by remember(id) { mutableLongStateOf(NativeBridge.sessionLengthSeconds(context, id)) }
    var language by remember(id) { mutableStateOf(NativeBridge.phoneLanguage(context, id)) }
    RewindPageDialog(appString(R.string.rewind_start_page_start_rewind), dismiss, tag = "rewind.start") {
        if (start.pending) {
            ImpoLoading(appString(R.string.rewind_starting))
            return@RewindPageDialog
        }
        if (seeAll != null) Column(Modifier.fillMaxWidth().impoReadingCard()) {
            StudyRow(appString(R.string.rewind_start_page_see_all_rewinds), icon = ImpoIcons.List, modifier = Modifier.testTag("rewind.start.seeAll"),
                onClick = { dismiss(); seeAll() })
        }
        PaperCard {
            Icon(ImpoIcons.ShieldCheck, null, Modifier.size(24.dp), tint = LocalImpoColors.current.iconStrong)
            Text(appString(R.string.phone_privacy), style = MaterialTheme.typography.bodyLarge.copy(lineHeight = 26.sp))
            NotesChoice(vm, state)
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
            start.launch(length, language, grant)
        }, shape = CircleShape, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("echo.confirm")) {
            RewindMark(26.dp); Spacer(Modifier.width(8.dp))
            Text(appString(if (grant != null) R.string.phone_start_notes else R.string.phone_start_local))
        }
    }
}

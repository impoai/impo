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
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import ai.impo.client.RewindAudio
import ai.impo.data.AppState
import ai.impo.data.PersonalRewindAudio
import ai.impo.nativebridge.NativeBridge

internal data class RewindStartChoice(val lengthSeconds: Long, val audio: String)

internal data class RewindStartPicks(val lengthSeconds: Long? = null, val audio: String? = null)

internal fun rewindStartShown(open: Boolean, route: String): Boolean = open && !route.startsWith("plan/")

internal fun rewindStartDefaults(savedLength: Long?, profileAudio: String?, pro: Boolean): RewindStartChoice {
    val length = savedLength?.takeIf { it in NativeBridge.sessionLengthSeconds } ?: 3600L
    return RewindStartChoice(if (pro) length else minOf(length, NativeBridge.freeMaxLengthSeconds),
        profileAudio?.takeIf { it in RewindAudio.all } ?: RewindAudio.KEEP)
}

internal fun rewindAudioNeedsSave(chosen: String, profileAudio: String?) = chosen != profileAudio

internal fun rewindAudioToSave(chosen: String, profileAudio: String?, confirmed: Boolean = true): String? =
    chosen.takeIf { !confirmed || rewindAudioNeedsSave(it, profileAudio) }

@OptIn(ExperimentalLayoutApi::class)
@Composable internal fun RewindStartPage(state: AppState, savedLength: Long, planPro: Boolean, savedAudio: PersonalRewindAudio,
    picks: RewindStartPicks, pick: (RewindStartPicks) -> Unit, dismiss: () -> Unit, pro: () -> Unit, seeAll: (() -> Unit)? = null, start: (Long, String?) -> Unit) {
    val context = LocalContext.current
    val preferences = remember { context.getSharedPreferences("rewind_introduction", Context.MODE_PRIVATE) }
    val key = "consent_${state.account?.id}"
    val firstTime = remember(key) { !preferences.getBoolean(key, false) }
    val defaults = rewindStartDefaults(savedLength, savedAudio.audio, planPro)
    val length = picks.lengthSeconds?.takeIf { planPro || it <= NativeBridge.freeMaxLengthSeconds } ?: defaults.lengthSeconds
    val audio = picks.audio ?: defaults.audio
    val label = MaterialTheme.typography.labelMedium.copy(fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
    RewindPageDialog(appString(R.string.rewind_start_page_start_rewind), dismiss, tag = "rewind.start") {
        if (firstTime) {
            RewindMark(52.dp)
            Text(appString(R.string.rewind_start_page_keep_the_words_that_matter), style = MaterialTheme.typography.headlineLarge, color = Ink)
            Text(appString(R.string.rewind_start_page_tap_rewind_to_start_and), style = MaterialTheme.typography.bodyLarge.copy(lineHeight = 26.sp))
            PaperCard {
                Icon(ImpoIcons.ShieldCheck, null, Modifier.size(24.dp), tint = LocalImpoColors.current.iconStrong)
                Text(appString(R.string.rewind_start_page_audio_is_saved_on_your), style = MaterialTheme.typography.bodyLarge.copy(lineHeight = 26.sp))
            }
        } else if (seeAll != null) Column(Modifier.fillMaxWidth().impoReadingCard()) {
            StudyRow(appString(R.string.rewind_start_page_see_all_rewinds), icon = ImpoIcons.List, modifier = Modifier.testTag("rewind.start.seeAll"),
                onClick = { dismiss(); seeAll() })
        }
        Column(Modifier.testTag("listening.length"), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(appString(R.string.rewind_start_page_rewind_for), style = label, color = Ink)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                NativeBridge.sessionLengthSeconds.forEach { seconds ->
                    val allowed = planPro || seconds <= NativeBridge.freeMaxLengthSeconds
                    RewindChoiceChip(NativeBridge.lengthLabel(seconds) + if (allowed) "" else appString(R.string.rewind_start_page_pro), length == seconds, { if (allowed) pick(picks.copy(lengthSeconds = seconds)) else pro() },
                        Modifier.testTag("echo.length.${seconds / 3600}h"), enabled = allowed)
                }
            }
            Text(if (planPro) appString(R.string.rewind_start_page_rewind_stops_by_itself_after) else appString(R.string.rewind_start_page_rewind_stops_by_itself_after_an), color = Muted, style = MaterialTheme.typography.labelMedium)
        }
        Column(Modifier.testTag("echo.audio-choice"), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(appString(R.string.common_audio), style = label, color = Ink)
            FormSection { RewindAudioOptions(audio, null, enabled = true, tag = "echo.audio") { pick(picks.copy(audio = it)) } }
            Text(REWIND_AUDIO_EXPLANATION, color = Muted, style = MaterialTheme.typography.labelMedium)
        }
        if (firstTime) Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(appString(R.string.rewind_start_page_before_you_start_a_rewind), color = Muted, style = MaterialTheme.typography.labelMedium)
            TextButton(onClick = { openWeb(context, "https://impo.ai/privacy/") }, contentPadding = PaddingValues(0.dp)) { Text(appString(R.string.common_privacy_policy)) }
        }
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = {
                preferences.edit().putBoolean(key, true).apply()
                start(length, rewindAudioToSave(audio, savedAudio.audio, savedAudio.confirmed))
            }, shape = CircleShape, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("echo.confirm")) {
                RewindMark(26.dp); Spacer(Modifier.width(8.dp))
                Text(if (firstTime) appString(R.string.rewind_start_page_agree_and_start_rewind) else appString(R.string.rewind_start_page_start_rewind), style = MaterialTheme.typography.labelLarge)
            }
            TextButton(onClick = dismiss, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) { Text(appString(R.string.common_not_now), color = Ink, style = MaterialTheme.typography.labelLarge) }
        }
    }
}

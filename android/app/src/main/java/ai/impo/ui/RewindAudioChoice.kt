package ai.impo.ui

import androidx.compose.ui.res.stringResource
import ai.impo.appString
import ai.impo.R
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectable
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import ai.impo.client.RewindAudio
import ai.impo.data.AppState
import ai.impo.data.AppViewModel

internal val REWIND_AUDIO_EXPLANATION get() = appString(R.string.rewind_audio_choice_each_rewind_becomes_a_transcript)
internal val REWIND_AUDIO_FOOTNOTE get() = appString(R.string.rewind_audio_choice_applies_to_new_rewinds_rewinds)
internal val REWIND_AUDIO_NOT_KEPT get() = appString(R.string.rewind_audio_choice_audio_not_kept_for_this)

internal fun rewindAudioTitle(value: String) = if (value == RewindAudio.KEEP) appString(R.string.rewind_audio_choice_keep_audio) else appString(R.string.rewind_audio_choice_transcript_only)
internal fun rewindAudioDetail(value: String) = if (value == RewindAudio.KEEP) appString(R.string.rewind_audio_choice_play_it_back_with_the) else appString(R.string.rewind_audio_choice_audio_is_deleted_once_the)

@Composable internal fun RewindAudioOptions(selected: String?, saving: String?, enabled: Boolean, tag: String, select: (String) -> Unit) {
    RewindAudio.all.forEachIndexed { index, value ->
        if (index > 0) FormDivider()
        val chosen = value == selected
        Row(Modifier.fillMaxWidth().heightIn(min = 60.dp)
            .selectable(chosen, enabled = enabled, role = Role.RadioButton) { select(value) }
            .testTag("$tag.$value").padding(vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(rewindAudioTitle(value), style = MaterialTheme.typography.bodyLarge.copy(lineHeight = 22.sp), color = Ink)
                Text(rewindAudioDetail(value), style = MaterialTheme.typography.labelMedium, color = Muted)
            }
            when {
                value == saving -> CircularProgressIndicator(Modifier.size(16.dp), color = Forest, strokeWidth = 2.dp)
                chosen -> Icon(ImpoIcons.Check, null, Modifier.size(18.dp), tint = Forest)
            }
        }
    }
}

@Composable internal fun RewindAudioSetting(vm: AppViewModel, state: AppState) {
    val current = state.profile.rewindAudio
    var saving by remember(state.account?.contextScope) { mutableStateOf<String?>(null) }
    var failure by remember(state.account?.contextScope) { mutableStateOf<String?>(null) }
    FormSection(header = stringResource(R.string.rewind_audio_choice_rewind_audio), footer = REWIND_AUDIO_FOOTNOTE, modifier = Modifier.testTag("settings.rewindAudio")) {
        RewindAudioOptions(current, saving, enabled = saving == null, tag = "settings.rewindAudio") { value ->
            if (value != current) { saving = value; failure = null; vm.setRewindAudio(value) { saving = null; failure = it } }
        }
        failure?.let {
            FormDivider()
            Text(it, color = LocalImpoColors.current.destructive, style = MaterialTheme.typography.labelMedium,
                modifier = Modifier.fillMaxWidth().padding(vertical = 12.dp).testTag("settings.rewindAudio.error"))
        }
    }
}

package ai.impo.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import ai.impo.client.EchoRecord
import ai.impo.client.EchoSpeakerReview
import ai.impo.data.AppState
import ai.impo.data.AppViewModel

@Composable internal fun EchoSpeakerTranscript(vm: AppViewModel, state: AppState, record: EchoRecord) {
    var editing by remember(record.id) { mutableStateOf(false) }
    val review = record.speakerReview ?: EchoSpeakerReview()
    val saving = "speakers" in state.busy
    if (record.speakerIds.isNotEmpty() && record.speakerReview != null) {
        PaperCard(Modifier.fillMaxWidth()) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(when (review.status) {
                    "confirmed" -> "Your voice is selected"
                    "not_present" -> "You are not in this Rewind"
                    else -> "Which voice is yours?"
                }, style = MaterialTheme.typography.titleLarge, color = Ink, modifier = Modifier.weight(1f))
                Button(onClick = { editing = true }, enabled = !saving, shape = CircleShape, modifier = Modifier.heightIn(min = 48.dp).testTag("echo.speakers.edit")) {
                    Text(if (review.status == "unconfirmed") "Choose" else "Change", style = MaterialTheme.typography.labelLarge)
                }
            }
            Text(if (review.status == "confirmed") "Only your selected speech can be used in memories and Moments. You can exclude individual passages below."
                 else "This Rewind is not used in memories or Moments until you confirm your voice.", color = Muted, style = MaterialTheme.typography.bodyMedium)
            Text("Speaker labels apply only to this Rewind. The full transcript stays in Rewind.", color = Muted, style = MaterialTheme.typography.labelMedium)
        }
    }
    ErrorNotice(state.errors["speakers"])
    if (record.utterances.isNotEmpty()) {
        record.utterances.forEach { turn ->
            val isSelf = review.status == "confirmed" && turn.speaker in review.selfSpeakerIds
            val included = review.includes(turn)
            Column(Modifier.fillMaxWidth().testTag("echo.utterance.${turn.id}"), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    SpeakerBadge(record.speakerLabel(turn.speaker) + if (isSelf) " · You" else "")
                    Spacer(Modifier.weight(1f))
                    if (isSelf) TextButton(onClick = {
                        val excluded = if (included) review.excludedUtteranceIds + turn.id else review.excludedUtteranceIds - turn.id
                        vm.reviewSpeakers(record, review.copy(excludedUtteranceIds = excluded))
                    }, enabled = !saving, modifier = Modifier.testTag("echo.speakers.${turn.id}.toggle")) { Text(if (included) "Exclude" else "Include", style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Medium)) }
                }
                SelectionContainer { Text(turn.text, style = MaterialTheme.typography.bodyLarge.copy(lineHeight = 26.sp), color = Ink) }
                if (isSelf && !included) Text("Excluded from memories and Moments", color = Muted, style = MaterialTheme.typography.labelMedium)
            }
        }
    } else if (record.transcript.isNotBlank()) {
        SelectionContainer { Text(record.transcript, style = MaterialTheme.typography.bodyLarge.copy(lineHeight = 26.sp), color = Ink, modifier = Modifier.testTag("echo.transcript")) }
        Text(if (record.speakerReview == null) "Speaker labels are not available for this Rewind."
             else "Speaker labels are not available. This Rewind is not used in memories or Moments.", color = Muted, style = MaterialTheme.typography.labelMedium)
    }
    if (editing) EchoSpeakerEditor(vm, state, record) { editing = false }
}

@Composable private fun EchoSpeakerEditor(vm: AppViewModel, state: AppState, record: EchoRecord, dismiss: () -> Unit) {
    var review by remember(record.id, record.speakerReview?.revision) { mutableStateOf(record.speakerReview ?: EchoSpeakerReview()) }
    val saving = "speakers" in state.busy
    RewindPageDialog("Your voice", dismiss, dismissEnabled = !saving) {
        Text("Speaker labels can be wrong. Check the passages before choosing your voice. If your voice was split into more than one speaker, select each one.",
            color = Muted, style = MaterialTheme.typography.bodyLarge.copy(lineHeight = 24.sp))
        record.speakerIds.forEachIndexed { index, speaker ->
            val selected = review.status == "confirmed" && speaker in review.selfSpeakerIds
            Surface(onClick = {
                val selectedIds = if (selected) review.selfSpeakerIds - speaker else review.selfSpeakerIds + speaker
                review = review.copy(status = if (selectedIds.isEmpty()) "unconfirmed" else "confirmed", selfSpeakerIds = selectedIds,
                    excludedUtteranceIds = if (selectedIds.isEmpty()) emptyList() else review.excludedUtteranceIds)
            }, enabled = !saving, shape = RoundedCornerShape(22.dp), color = RaisedPaper, shadowElevation = 1.dp,
                border = BorderStroke(if (selected) 1.5.dp else 1.dp, if (selected) Forest.copy(alpha = .7f) else Border),
                modifier = Modifier.fillMaxWidth().semantics { this.selected = selected }.testTag("echo.speakers.option.$index")) {
                Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        Icon(if (selected) ImpoIcons.SquareCheck else ImpoIcons.Square, null, Modifier.size(22.dp), tint = if (selected) Forest else QuietIcon)
                        Text(record.speakerLabel(speaker), style = MaterialTheme.typography.titleLarge, color = Ink, modifier = Modifier.weight(1f))
                        Text(if (selected) "This is me" else "Select", color = if (selected) Forest else Muted, style = MaterialTheme.typography.bodyMedium)
                    }
                    record.utterances.filter { it.speaker == speaker }.take(2).forEach { Text("“${it.text}”", maxLines = 4, color = Ink, style = MaterialTheme.typography.bodyLarge.copy(lineHeight = 26.sp)) }
                }
            }
        }
        Column {
            listOf(Triple("Not sure", "unconfirmed", "unknown"), Triple("None of these is me", "not_present", "none")).forEach { (label, status, tag) ->
                Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).clip(RoundedCornerShape(12.dp))
                    .clickable(enabled = !saving) { review = review.copy(status = status, selfSpeakerIds = emptyList(), excludedUtteranceIds = emptyList()) }
                    .semantics { selected = review.status == status }.padding(horizontal = 12.dp).testTag("echo.speakers.$tag"),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Icon(if (review.status == status) ImpoIcons.CircleCheck else ImpoIcons.Circle, null, Modifier.size(20.dp), tint = if (review.status == status) Forest else QuietIcon)
                    Text(label, style = MaterialTheme.typography.titleMedium, color = Ink)
                }
            }
        }
        ErrorNotice(state.errors["speakers"])
        PrimaryCapsule(if (saving) "Saving…" else "Save", { vm.reviewSpeakers(record, review, dismiss) }, Modifier.testTag("echo.speakers.save"), enabled = !saving)
        Text("Only confirmed speech is eligible for personal memories and Moments. Changing your choice withdraws memories and Moments posts that relied on the previous choice. The full transcript remains in Rewind.",
            color = Muted, style = MaterialTheme.typography.labelMedium)
    }
}

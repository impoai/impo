package ai.impo.ui

import ai.impo.client.CallRecord
import ai.impo.client.GadgetOrigin
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

// The gadget conversation reads as the person and the gadget (contracts/gadget-conversation.md). Copy follows iOS.

/** The gadget's name inside a sentence; `your gadget` when this conversation has no known gadget. */
internal fun gadgetDisplayName(name: String?) = name?.trim()?.takeIf { it.isNotEmpty() } ?: "your gadget"
private fun String.sentenceStart() = replaceFirstChar { it.uppercaseChar() }

internal fun saidToCaption(gadget: String?) = "Said to ${gadgetDisplayName(gadget)}"
internal const val SpokenCaption = "Spoken aloud"
/** The gadget speaker name in transcripts and accessible event descriptions. */
internal fun gadgetReplyLabel(gadget: String?) = gadgetDisplayName(gadget).sentenceStart()
internal fun liveRowLabel(live: GadgetOrigin.LiveSession) = "Live · ${live.minutes} min"
internal fun liveSheetTitle(gadget: String?) = "Live with ${gadgetDisplayName(gadget)}"
internal fun liveLineText(line: GadgetOrigin.LiveLine, gadget: String?) =
    "${if (line.fromPerson) "You" else gadgetReplyLabel(gadget)}: ${line.text}"

private val eventTimeFormat = DateTimeFormatter.ofPattern("HH:mm")
/** `HH:mm` in [zone], or null without a readable timestamp. */
internal fun gadgetEventTime(createdAt: String?, zone: ZoneId = ZoneId.systemDefault()): String? =
    createdAt?.let { runCatching { eventTimeFormat.format(Instant.parse(it).atZone(zone)) }.getOrNull() }
internal fun eventRowLabel(time: String?, label: String) = if (time == null) label else "$time · $label"
internal fun eventContentDescription(gadget: String?, label: String, time: String?) =
    "${gadgetReplyLabel(gadget)}: $label" + (time?.let { ", $it" } ?: "")

/** A gadget event: a centered muted line between hairlines, styled like the New messages separator; not a bubble. */
@Composable internal fun GadgetEventRow(event: GadgetOrigin.Event, createdAt: String?, gadget: String?, modifier: Modifier = Modifier) {
    val time = gadgetEventTime(createdAt)
    // iOS: 12sp muted text centred between hairlines, 12dp apart, 4dp above and below.
    Row(modifier.fillMaxWidth().padding(vertical = 4.dp).clearAndSetSemantics { contentDescription = eventContentDescription(gadget, event.label, time) },
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        HorizontalDivider(Modifier.weight(1f), thickness = 0.5.dp, color = Border)
        Text(eventRowLabel(time, event.label), color = Muted, fontSize = 12.sp, lineHeight = 18.sp, textAlign = androidx.compose.ui.text.style.TextAlign.Center,
            modifier = Modifier.widthIn(max = 280.dp))
        HorizontalDivider(Modifier.weight(1f), thickness = 0.5.dp, color = Border)
    }
}

/** A finished Live session or Call: `Live · n min` or `Call · n min` with a chevron; tapping opens the transcript. */
@Composable internal fun SessionRow(label: String, open: () -> Unit, modifier: Modifier = Modifier) {
    Row(modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Center) {
        Row(Modifier.heightIn(min = 44.dp).clickable(onClick = open).semantics { role = Role.Button }.padding(horizontal = 12.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(label, color = Muted, fontSize = 12.sp, lineHeight = 18.sp, fontWeight = FontWeight.Medium)
            Icon(ImpoIcons.ChevronRight, null, Modifier.size(13.dp), tint = Muted)
        }
    }
}

/** The transcript of one Live session. */
@Composable internal fun GadgetLiveSheet(live: GadgetOrigin.LiveSession, gadget: String?, dismiss: () -> Unit) =
    TranscriptSheet(liveSheetTitle(gadget), live.transcript.map { liveLineText(it, gadget) to it.fromPerson }, dismiss)

internal fun callRowLabel(call: CallRecord) = "Call · ${call.minutes} min"
internal fun callSheetTitle(assistant: String) = "Call with $assistant"
internal fun callLineText(line: CallRecord.Line, assistant: String) = "${if (line.fromPerson) "You" else assistant}: ${line.text}"

/** The transcript of one Call. */
@Composable internal fun CallSheet(call: CallRecord, assistant: String, dismiss: () -> Unit) =
    TranscriptSheet(callSheetTitle(assistant), call.transcript.map { callLineText(it, assistant) to it.fromPerson }, dismiss)

/** Lines of a finished Live or Call; the person's lines in ink, the other side muted. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable private fun TranscriptSheet(title: String, lines: List<Pair<String, Boolean>>, dismiss: () -> Unit) {
    ModalBottomSheet(onDismissRequest = dismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true), containerColor = Paper, contentColor = Ink) {
        // iOS transcript sheet: a centred 15sp semibold title with Done, then every line in ink.
        Box(Modifier.fillMaxWidth().padding(horizontal = 12.dp), contentAlignment = Alignment.Center) {
            Text(title, style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold), color = Ink, maxLines = 1,
                modifier = Modifier.padding(horizontal = 72.dp))
            TextButton(onClick = dismiss, modifier = Modifier.align(Alignment.CenterEnd).heightIn(min = 44.dp), colors = ButtonDefaults.textButtonColors(contentColor = Ink)) { Text("Done") }
        }
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 22.dp).padding(top = 12.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)) {
            lines.forEach { (text, _) ->
                Text(text, style = MaterialTheme.typography.bodySmall, color = Ink)
            }
        }
    }
}

/** The small muted line under a voice message or a spoken reply. */
@Composable internal fun GadgetCaption(icon: ImageVector, text: String, end: Boolean, modifier: Modifier = Modifier) {
    Row(modifier.fillMaxWidth().offset(y = (-4).dp).semantics(mergeDescendants = true) { },
        horizontalArrangement = if (end) Arrangement.End else Arrangement.Start, verticalAlignment = Alignment.CenterVertically) {
        Icon(icon, null, Modifier.size(12.dp), tint = Muted)
        Spacer(Modifier.width(4.dp))
        Text(text, color = Muted, fontSize = 11.sp, lineHeight = 16.sp)
    }
}

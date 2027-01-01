package ai.impo.ui

import ai.impo.R
import androidx.compose.foundation.background
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp

@Composable
internal fun StoryHeadphones(room: StoryRoom, player: StoryReader) {
    val colors = LocalImpoColors.current
    val on = player.continuous
    Box(Modifier.size(GlassCircleSize)) {
        Box(Modifier.fillMaxSize().impoGlass(colors, CircleShape).clip(CircleShape)
            .then(if (on) Modifier.background(colors.proMark.copy(alpha = .18f)) else Modifier)
            .toggleable(value = on, role = Role.Switch) { player.toggle(room) }, contentAlignment = Alignment.Center) {
            Icon(ImpoIcons.Headphones, stringResource(R.string.story_voice_continuous), Modifier.size(21.dp),
                tint = if (on) colors.proMark else colors.icon)
        }
        if (player.hintEntry != null) {
            Text(stringResource(R.string.story_voice_hint), Modifier.matchParentSize()
                .wrapContentSize(Alignment.CenterEnd, unbounded = true).offset(x = (-52).dp).widthIn(max = 192.dp)
                .background(Ink, RoundedCornerShape(12.dp)).padding(horizontal = 12.dp, vertical = 6.dp),
                style = MaterialTheme.typography.labelMedium, color = Paper)
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun StoryVoices(room: StoryRoom, player: StoryReader, close: () -> Unit) {
    val prefs = player.settings
    ModalBottomSheet(onDismissRequest = close, containerColor = Paper, contentColor = Ink) {
        Column(Modifier.fillMaxWidth().navigationBarsPadding().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(stringResource(R.string.story_voice_settings) + " · " + stringResource(R.string.story_voice_language),
                style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
            if (!player.quiet && room.entries.any { player.canReadFrom(room, it) }) {
                TextButton(onClick = { player.beginning(room); close() }) { Text(stringResource(R.string.story_voice_beginning)) }
            }
            StoryToggle(R.string.story_narrator, prefs.narrate, enabled = prefs.talk) { player.update(room, prefs.copy(narrate = it)) }
            StoryToggle(R.string.story_voice_dialogue, prefs.talk, enabled = prefs.narrate) { player.update(room, prefs.copy(talk = it)) }
            Text(stringResource(R.string.story_voice_cast), fontWeight = FontWeight.SemiBold)
            StoryBar {
                listOf("night","clear").forEach { id ->
                    FilterChip(selected = prefs.narrator == id, onClick = { player.audition(room,id) },
                        label = { Text(stringResource(if (id == "night") R.string.story_voice_male else R.string.story_voice_female)) })
                }
            }
            for (v in room.voices) {
                val c = room.book.actor(v.id) ?: continue
                TextButton(onClick = { player.audition(room,v.id) }) { Text(c.name + " · " + v.label) }
            }
            Text(stringResource(R.string.story_voice_speed), fontWeight = FontWeight.SemiBold)
            StoryBar {
                for (rate in storyRates) FilterChip(selected = prefs.speed == rate,
                    onClick = { player.update(room, prefs.copy(speed = rate)) }, label = { Text(rate.toString() + "×") })
            }
            Text(stringResource(R.string.story_voice_limits), color = Muted, style = MaterialTheme.typography.bodySmall)
            if (player.failed) Text(stringResource(R.string.story_voice_error), color = MaterialTheme.colorScheme.error)
        }
    }
}

@Composable
internal fun StoryToggle(label: Int, value: Boolean, enabled: Boolean = true, change: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(stringResource(label), Modifier.weight(1f))
        Switch(checked = value, onCheckedChange = change, enabled = enabled)
    }
}

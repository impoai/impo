package ai.impo.ui

import ai.impo.R
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch

@Composable
internal fun StoryHostControl(game: StorySession, room: StoryRoom) {
    val scope = rememberCoroutineScope()
    var open by remember { mutableStateOf(false) }
    var target by remember { mutableStateOf<String?>(null) }
    TextButton(onClick = { target = null; open = true }) { Text(stringResource(R.string.story_control_host)) }
    if (open) AlertDialog(
        onDismissRequest = { open = false },
        title = { Text(stringResource(R.string.story_control_host)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                StoryToggle(R.string.story_control_late, room.allowLate) { allow ->
                    if (!game.locked) scope.launch { game.submit("admission", admit = allow) }
                }
                if (room.players.size > 1) {
                    Text(stringResource(R.string.story_control_transfer))
                    for (id in room.players.filter { it != room.me }) {
                        val name = listOfNotNull(room.names[id], room.book.actor(id)?.name).joinToString(" · ")
                        FilterChip(selected = target == id, onClick = { target = id }, label = { Text(name) })
                    }
                    Text(stringResource(R.string.story_control_roles))
                }
            }
        },
        confirmButton = {
            target?.let { person ->
                Button(onClick = { open = false; scope.launch { game.submit("handoff", to = person) } }, enabled = !game.locked) {
                    Text(stringResource(R.string.story_control_confirm))
                }
            }
        },
        dismissButton = { TextButton(onClick = { open = false }) { Text(stringResource(R.string.story_close)) } }
    )
}

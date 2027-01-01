package ai.impo.ui

import ai.impo.R
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch

@Composable
internal fun StoryRoom.person(id: String) = book.actor(id)?.name ?: stringResource(if (id == "director") R.string.story_director else R.string.story_narrator)

@Composable
internal fun StoryBar(content: @Composable RowScope.() -> Unit) {
    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp), content = content)
}

@Composable
internal fun StoryPlay(game: StorySession, room: StoryRoom, reader: StoryReader) {
    val scope = rememberCoroutineScope()
    val scroll = rememberLazyListState()
    var notebook by remember { mutableStateOf("all") }
    var choosing by remember { mutableStateOf(false) }
    var moving by remember { mutableStateOf(false) }
    var ending by remember { mutableStateOf(false) }
    val lines = room.entries.filter { notebook == "all" || (notebook == "personal" && it.confidential) || (notebook == "scene" && it.shared) }
    var voices by remember { mutableStateOf(false) }
    LaunchedEffect(notebook, game.channel) {
        reader.quiet = notebook == "personal" || game.channel !in setOf("act","address")
        if (reader.quiet) reader.stop()
    }
    val canAct = room.playing && !game.locked
    val follow = reader.current?.entryId.takeIf { reader.continuous }
    val animate = motionEnabled()
    LaunchedEffect(lines.lastOrNull()?.id, notebook) {
        if (lines.isNotEmpty() && notebook == "all" && follow == null) scroll.scrollToItem(lines.size)
    }
    LaunchedEffect(follow, notebook) {
        if (follow == null) return@LaunchedEffect
        val index = lines.indexOfFirst { it.id == follow } + 1
        if (index == 0) return@LaunchedEffect
        val viewport = scroll.layoutInfo
        val item = viewport.visibleItemsInfo.firstOrNull { it.index == index }
        if (item != null && item.offset >= viewport.viewportStartOffset &&
            item.offset + item.size <= viewport.viewportEndOffset) return@LaunchedEffect
        if (animate && kotlin.math.abs(index - scroll.firstVisibleItemIndex) < 8) scroll.animateScrollToItem(index)
        else scroll.scrollToItem(index)
    }
    Column(Modifier.widthIn(max = 720.dp).fillMaxSize().padding(horizontal = 14.dp)) {
        StoryBar {
            Text(listOf(room.book.places.getOrNull(room.scene ?: 0).orEmpty(), room.book.time, room.person(room.me.orEmpty())).filter { it.isNotBlank() }.joinToString(" · "), fontWeight = FontWeight.SemiBold)
            TextButton(onClick = { moving = true }, enabled = canAct) { Text(stringResource(R.string.story_move)) }
            TextButton(onClick = { choosing = true }) { Text(stringResource(R.string.story_people)) }
            TextButton(onClick = { notebook = if (notebook == "all") "personal" else "all" }) { Text(stringResource(R.string.story_notes)) }
            TextButton(onClick = { voices = true }) { Text(stringResource(R.string.story_voice_settings)) }
            if (room.host && !room.ended) {
                StoryHostControl(game, room)
                TextButton(onClick = { scope.launch { game.invite() } }, enabled = !game.busy) { Text(stringResource(R.string.story_invite)) }
                TextButton(onClick = { scope.launch { game.submit(if (room.playing) "pause" else "resume") } }, enabled = !game.locked) {
                    Text(stringResource(if (room.playing) R.string.story_pause else R.string.story_resume_all))
                }
                TextButton(onClick = { ending = true }, enabled = !game.locked) { Text(stringResource(R.string.story_end)) }
            }
        }
        if (voices) StoryVoices(room, reader) { voices = false }
        if (room.phase == "paused") Text(stringResource(R.string.story_paused_detail), color = Muted)
        if (notebook != "all") StoryBar {
            TextButton(onClick = { notebook = "personal" }) { Text(stringResource(R.string.story_only)) }
            TextButton(onClick = { notebook = "scene" }) { Text(stringResource(R.string.story_scenes)) }
            TextButton(onClick = { notebook = "all" }) { Text(stringResource(R.string.story_back_story)) }
        }
        LazyColumn(state = scroll, modifier = Modifier.fillMaxWidth().weight(1f), verticalArrangement = Arrangement.spacedBy(14.dp),
            contentPadding = PaddingValues(vertical = 12.dp)) {
            item {
                room.brief?.let { Text(stringResource(R.string.story_only) + " · " + it, color = Forest, style = MaterialTheme.typography.bodySmall) }
            }
            items(lines, key = { it.id }) { line ->
                val mine = room.me == line.speaker
                val caption = when (line.channel) {
                    "private" -> stringResource(R.string.story_private)
                    "lounge" -> stringResource(R.string.story_players)
                    "personal", "hint" -> stringResource(R.string.story_only)
                    else -> room.book.places[line.at]
                }
                val who = room.person(line.speaker)
                val to = line.target
                val title = if (to != null) who + " → " + room.person(to) else who
                val reading = reader.current?.entryId == line.id && !reader.failed
                Column(Modifier.fillMaxWidth(), horizontalAlignment = if (mine) Alignment.End else Alignment.Start) {
                    Text(title + " · " + caption, style = MaterialTheme.typography.labelMedium, color = if (reading) Forest else Muted)
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = if (mine) Arrangement.End else Arrangement.Start) {
                        val jump = if (reader.continuous && room.audible(line)) {
                            Modifier.clickable(onClickLabel = stringResource(R.string.story_voice_from_here)) { reader.line(room, line) }
                        } else Modifier
                        Surface(Modifier.weight(1f, fill = false).then(jump),
                            color = when { reading -> AccentMuted; mine -> OwnBubble; line.shared && line.speaker == "story" -> Paper; else -> RaisedPaper },
                            contentColor = if (mine && !reading) OnOwnBubble else Ink, shape = RoundedCornerShape(16.dp)) {
                            SelectionContainer {
                                Text(line.text, Modifier.padding(12.dp), fontFamily = if (line.speaker == "story") FontFamily.Serif else FontFamily.Default)
                            }
                        }
                        if (room.audible(line)) IconButton(onClick = { reader.line(room, line) }) {
                            val stop = reading && reader.single
                            val label = when {
                                stop -> R.string.story_stop
                                reader.continuous -> R.string.story_voice_from_here
                                else -> R.string.story_read
                            }
                            Icon(if (stop) ImpoIcons.Square else ImpoIcons.Volume2, stringResource(label),
                                Modifier.size(16.dp), tint = if (reading) Forest else Muted.copy(alpha = .6f))
                        }
                    }
                }
            }
        }
        if (game.locked) Text(stringResource(if (game.retryable) R.string.story_offline_wait else R.string.story_writing), color = Muted)
        if (room.ended) {
            Text(stringResource(R.string.story_archived), color = Muted)
            if (room.host && game.pilot) {
                Text(stringResource(R.string.story_replay))
                StoryBar { for (book in game.library) TextButton(onClick = { game.choose(book) }) { Text(book.title) } }
            }
        } else StoryComposer(game, room, open = { choosing = true }, returnToScene = { notebook = "all" })
    }
    if (choosing) StoryPeople(game, room, close = { choosing = false; notebook = "all" })
    if (moving) AlertDialog(onDismissRequest = { moving = false }, title = { Text(stringResource(R.string.story_move_question)) },
        text = {
            Column {
                Text(stringResource(R.string.story_move_detail))
                room.book.places.forEachIndexed { index, place ->
                    if (index != room.scene) TextButton(enabled = canAct, onClick = { moving = false; scope.launch { game.submit("move", place = index) } }) { Text(place) }
                }
            }
        }, confirmButton = { TextButton(onClick = { moving = false }) { Text(stringResource(R.string.story_cancel)) } })
    if (ending) AlertDialog(onDismissRequest = { ending = false }, title = { Text(stringResource(R.string.story_end_question)) },
        text = { Text(stringResource(R.string.story_end_detail)) },
        confirmButton = { Button(onClick = { ending = false; scope.launch { game.submit("end") } }) { Text(stringResource(R.string.story_end_keep)) } },
        dismissButton = { TextButton(onClick = { ending = false }) { Text(stringResource(R.string.story_cancel)) } })
}

@Composable
private fun StoryPeople(game: StorySession, room: StoryRoom, close: () -> Unit) {
    var privatePerson by remember { mutableStateOf<String?>(null) }
    AlertDialog(onDismissRequest = close, title = { Text(stringResource(R.string.story_people)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(stringResource(R.string.story_public_rule))
                if (room.present.isEmpty()) Text(stringResource(R.string.story_alone), color = Muted)
                for (person in room.present) {
                    Text(person.name + " · " + person.role + " · " + if (person.id in room.players) stringResource(R.string.story_player) else "AI")
                    StoryBar {
                        OutlinedButton(onClick = { game.mode("address", person.id); close() }, enabled = room.playing) { Text("@ " + stringResource(R.string.story_public)) }
                        TextButton(onClick = { privatePerson = person.id }, enabled = room.playing) { Text(stringResource(R.string.story_private)) }
                    }
                    if (privatePerson == person.id) {
                        Text(stringResource(R.string.story_private_detail), color = Muted)
                        Button(onClick = { game.mode("private", person.id); close() }, enabled = room.playing) { Text(stringResource(R.string.story_talk_private)) }
                    }
                }
                val away = room.book.roles.filter { it.id !in room.here && (it.mode != "seat" || it.id in room.players) }
                if (away.isNotEmpty()) Text(stringResource(R.string.story_away) + " · " + away.joinToString { it.name }, color = Muted)
            }
        },
        confirmButton = { TextButton(onClick = close) { Text(stringResource(R.string.story_done)) } })
}
@Composable
private fun StoryComposer(game: StorySession, room: StoryRoom, open: () -> Unit, returnToScene: () -> Unit) {
    val mode = game.channel
    val target = game.target
    val draft = game.draft
    val trimmed = draft.trim()
    val missing = target != null && !room.near(target)
    val ready = !game.locked && !missing && (room.playing || mode == "lounge")
    val director = stringResource(R.string.story_director)
    val scope = rememberCoroutineScope()
    var reveal by remember(mode, target, room.scene) { mutableStateOf<String?>(null) }
    val caption = when (mode) {
        "hint" -> stringResource(R.string.story_only_director)
        "private" -> stringResource(R.string.story_private) + " · " + room.person(target.orEmpty())
        "address" -> "@" + room.person(target.orEmpty()) + " · " + stringResource(R.string.story_present)
        "lounge" -> stringResource(R.string.story_lounge)
        "reveal" -> stringResource(R.string.story_retell_title)
        else -> stringResource(R.string.story_present)
    }
    fun choose(channel: String) { game.mode(channel); returnToScene() }
    fun send() {
        if (mode == "act" && trimmed.startsWith("@")) {
            val input = trimmed.drop(1)
            val actor = room.present.firstOrNull { input.startsWith(it.name) }
            val tag = listOf(director, "Director", "导演").firstOrNull { input.startsWith(it) }
            val prefix = tag ?: actor?.name
            if (prefix == null) { open(); return }
            val content = input.drop(prefix.length).trimStart { it.isWhitespace() || it in "，,:：" }
            game.draft = ""
            game.mode(if (tag == null) "address" else "hint", if (tag == null) actor?.id else null)
            if (content.isNotEmpty()) game.draft = content
            return
        }
        if (mode == "reveal") { reveal = trimmed; return }
        returnToScene()
        scope.launch { game.submit(mode, target, trimmed) }
    }
    if (mode == "act" && room.playing && draft.isEmpty() && room.choices.isNotEmpty()) StoryBar {
        for (suggestion in room.choices) TextButton(onClick = { game.draft = suggestion }, enabled = ready) { Text(suggestion) }
    }
    StoryBar {
        TextButton(onClick = { choose("act") }) { Text(stringResource(R.string.story_story)) }
        TextButton(onClick = open) { Text("@ " + stringResource(R.string.story_talk_person)) }
        TextButton(onClick = { choose("hint") }) { Text(stringResource(R.string.story_ask_director)) }
        TextButton(onClick = { choose("lounge") }) { Text(stringResource(R.string.story_outside)) }
        TextButton(onClick = { choose("reveal") }) { Text(stringResource(R.string.story_retell)) }
    }
    if (missing) Text(stringResource(R.string.story_absent), color = Muted)
    Row(Modifier.fillMaxWidth().padding(bottom = 8.dp), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        OutlinedTextField(value = draft, onValueChange = { if (it == "@" && mode == "act") open() else game.draft = it },
            label = { Text(caption) },
            placeholder = { Text(stringResource(if (mode == "act") R.string.story_action_prompt else R.string.story_say)) },
            maxLines = 4, modifier = Modifier.weight(1f))
        if (mode == "act" && trimmed.isEmpty()) {
            Button(onClick = { returnToScene(); scope.launch { game.submit("continue") } }, enabled = ready) { Text(stringResource(R.string.story_continue)) }
        } else {
            Button(onClick = ::send, enabled = ready && trimmed.isNotEmpty() && trimmed.codePointCount(0, trimmed.length) <= 800) { Text(stringResource(R.string.story_send)) }
        }
    }
    reveal?.let { msg ->
        AlertDialog(onDismissRequest = { reveal = null },
            title = { Text(stringResource(R.string.story_reveal_question)) }, text = { Text(msg) },
            confirmButton = { Button(onClick = {
                reveal = null
                returnToScene()
                scope.launch { game.submit("reveal", text = msg) }
            }, enabled = ready) { Text(stringResource(R.string.story_reveal)) } },
            dismissButton = { TextButton(onClick = { reveal = null }) { Text(stringResource(R.string.story_cancel)) } })
    }
}

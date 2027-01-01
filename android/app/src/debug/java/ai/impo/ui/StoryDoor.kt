package ai.impo.ui

import ai.impo.BuildConfig
import ai.impo.R
import ai.impo.data.AppState
import ai.impo.data.AppViewModel
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.graphics.BitmapFactory
import android.util.Base64
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.launch

@Composable
internal fun StoryDoor(vm: AppViewModel, state: AppState) {
    if (!BuildConfig.STORY_PREVIEW) return
    val account = state.account ?: return
    if (account.baseUrl.trimEnd('/') != "https://api.impo.ai") return
    val circle = state.activeFamily?.ownerId ?: return
    key(account.requestScope, circle) {
        var open by remember { mutableStateOf(false) }
        TextButton(onClick = { open = true }, modifier = Modifier.fillMaxWidth()) {
            Text(stringResource(R.string.story_play), color = Forest, fontWeight = FontWeight.SemiBold)
        }
        if (open) {
            val client = remember { vm.forwardClient(null) }
            if (client != null) {
                val story = remember { StorySession(client, circle) }
                StoryDialog(story, account.id, close = { open = false })
            } else LaunchedEffect(Unit) { open = false }
        }
    }
}

@Composable
private fun StoryDialog(game: StorySession, accountId: String, close: () -> Unit) {
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val voice = remember(game, accountId) { StoryReader(context.applicationContext, game, scope, accountId) }
    DisposableEffect(voice, lifecycle) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP || event == Lifecycle.Event.ON_DESTROY) voice.stop()
        }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer); voice.stop() }
    }
    val room = game.room
    val book = game.book
    val back: () -> Unit = {
        if (!game.busy) {
            voice.stop()
            if (room != null || book == null) close()
            else { game.reset(); scope.launch { game.load() } }
        }
    }
    LaunchedEffect(game) { game.load() }
    LaunchedEffect(room?.id, game.revision, lifecycle) {
        if (room != null) lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            game.follow { state, lines -> voice.arrive(state, lines) }
        }
    }
    LaunchedEffect(room?.phase, room?.id, room?.me) {
        if (room?.me == null || room.phase == "lobby" || room.id != voice.instance) voice.stop()
    }
    Dialog(onDismissRequest = back, properties = DialogProperties(usePlatformDefaultWidth = false, dismissOnClickOutside = false)) {
        Surface(color = Paper, contentColor = Ink, modifier = Modifier.fillMaxSize()) {
            Column(Modifier.fillMaxSize().safeDrawingPadding().imePadding(), horizontalAlignment = Alignment.CenterHorizontally) {
                val title = room?.book?.title ?: book?.title ?: stringResource(R.string.story_play)
                if (room?.me != null && room.phase != "lobby" && !voice.quiet) {
                    PageHeader(title, back = back) { StoryHeadphones(room, voice) }
                } else PageHeader(title, back = back)
                val problem = game.issue ?: R.string.story_reconnect.takeIf { game.offline }
                    ?: R.string.story_voice_error.takeIf { voice.failed }
                if (problem != null) Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(stringResource(problem), Modifier.weight(1f))
                    TextButton(onClick = {
                        if (problem == R.string.story_voice_error && room != null) voice.retry(room)
                        else scope.launch { game.retry() }
                    }, enabled = !game.busy) { Text(stringResource(R.string.story_retry)) }
                }
                if (game.busy) LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                when {
                    game.loading -> CircularProgressIndicator(Modifier.padding(32.dp))
                    room == null && book == null -> StoryShelf(game)
                    room == null && book != null -> StoryCast(game, book, null)
                    room != null && (room.me == null || room.phase == "lobby") -> StoryCast(game, room.book, room, voice)
                    room != null -> StoryPlay(game, room, voice)
                }
            }
            game.code?.let { code ->
                val share = stringResource(R.string.story_share)
                val title = stringResource(R.string.story_join_title)
                val group = room?.book?.title.orEmpty()
                var copied by remember(code) { mutableStateOf(false) }
                AlertDialog(onDismissRequest = { game.code = null }, title = { Text(stringResource(R.string.story_invite)) },
                    text = {
                        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                            Text(group)
                            SelectionContainer { Text(code.value, style = MaterialTheme.typography.headlineMedium) }
                            Text(stringResource(R.string.story_invite_detail))
                            TextButton(onClick = {
                                context.getSystemService(ClipboardManager::class.java)?.setPrimaryClip(ClipData.newPlainText(title, code.value))
                                copied = true
                            }) { Text(stringResource(if (copied) R.string.story_copied else R.string.story_copy)) }
                        }
                    },
                    confirmButton = { Button(onClick = {
                        val body = listOf(title, group, code.value, code.link).joinToString("\n")
                        val send = Intent(Intent.ACTION_SEND).apply { type = "text/plain"; putExtra(Intent.EXTRA_TEXT, body) }
                        context.startActivity(Intent.createChooser(send, share))
                    }) { Text(share) } },
                    dismissButton = { TextButton(onClick = { game.code = null }) { Text(stringResource(R.string.story_close)) } })
            }
        }
    }
}

@Composable
private fun StoryShelf(game: StorySession) {
    val scope = rememberCoroutineScope()
    Column(Modifier.widthIn(max = 700.dp).fillMaxWidth().verticalScroll(rememberScrollState()).padding(18.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)) {
        if (game.plays.isNotEmpty()) Text(stringResource(R.string.story_library), style = MaterialTheme.typography.titleLarge)
        for (play in game.plays) {
            val book = game.library.firstOrNull { it.id == play.bookId }
            val status = when {
                play.phase == "ended" -> R.string.story_archive
                play.role == null -> R.string.story_choose_role
                play.phase == "lobby" -> R.string.story_lobby
                play.phase == "paused" -> R.string.story_paused
                else -> R.string.story_resume
            }
            OutlinedButton(onClick = { scope.launch { game.open(play) } }, enabled = !game.busy) {
                Text(listOfNotNull(play.title, book?.actor(play.role)?.name, play.count.toString(), stringResource(status)).joinToString(" · "))
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            TextButton(onClick = { scope.launch { game.load() } }, enabled = !game.busy) { Text(stringResource(R.string.story_retry)) }
        }
        if (game.pilot) {
            Text(stringResource(R.string.story_choose_book), style = MaterialTheme.typography.headlineSmall)
            Text(stringResource(R.string.story_intro), color = Muted)
            for (pair in game.library.chunked(2)) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                    for (book in pair) {
                        Column(Modifier.weight(1f).clickable(enabled = !game.busy) { game.choose(book) }, verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            val image = remember(book.id) {
                                book.cover?.let { raw ->
                                    val bytes = Base64.decode(raw, Base64.DEFAULT)
                                    BitmapFactory.decodeByteArray(bytes, 0, bytes.size)?.asImageBitmap()
                                }
                            }
                            if (image != null) Image(image, null, Modifier.fillMaxWidth().aspectRatio(0.8f).clip(RoundedCornerShape(16.dp)), contentScale = ContentScale.Crop)
                            Text(book.title, style = MaterialTheme.typography.titleMedium)
                            Text(book.summary, color = Muted, style = MaterialTheme.typography.bodySmall)
                            Text(book.tags.joinToString(" · ") + " · 1–" + book.seats.size, color = Forest, style = MaterialTheme.typography.labelSmall)
                        }
                    }
                    if (pair.size == 1) Spacer(Modifier.weight(1f))
                }
            }
        } else if (game.plays.isEmpty()) Text(stringResource(R.string.story_circle_empty), color = Muted)
    }
}

@Composable
private fun StoryCast(game: StorySession, book: StoryBook, room: StoryRoom?, reader: StoryReader? = null) {
    var voices by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val choices = room?.available ?: book.seats
    val picking = room?.me == null
    Column(Modifier.widthIn(max = 700.dp).fillMaxWidth().verticalScroll(rememberScrollState()).padding(18.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(stringResource(if (picking) R.string.story_your_role else R.string.story_lobby), style = MaterialTheme.typography.headlineSmall)
        Text(if (room != null && picking) book.summary else book.opening)
        if (room == null) StoryToggle(R.string.story_control_late, game.allowLate) { game.allowLate = it }
        else if (!picking && reader != null) {
            StoryBar {
                if (room.host) StoryHostControl(game, room)
                TextButton(onClick = { voices = true }) { Text(stringResource(R.string.story_voice_settings)) }
            }
            if (voices) StoryVoices(room, reader) { voices = false }
        }
        room?.brief?.let { Text(stringResource(R.string.story_only) + " · " + it, color = Forest) }
        Text(stringResource(when {
            room == null -> R.string.story_role_detail
            picking -> R.string.story_role_lock
            room.host && !room.allowLate -> R.string.story_control_invited
            room.host -> R.string.story_start_detail
            else -> R.string.story_start_wait
        }), color = Muted)
        for (person in book.roles) {
            val selected = person.id == (room?.me ?: game.role)
            val free = if (picking) person.id in choices else person.id in book.seats && person.id !in room.players
            Surface(color = if (selected) Sage else RaisedPaper, shape = RoundedCornerShape(14.dp),
                modifier = Modifier.fillMaxWidth().clickable(enabled = free && picking && !game.locked) { game.role = person.id }) {
                Row(Modifier.padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(person.name, fontWeight = FontWeight.SemiBold)
                        Text(person.role, color = Muted, style = MaterialTheme.typography.bodySmall)
                    }
                    when {
                        picking && free -> RadioButton(selected = selected, onClick = { game.role = person.id }, enabled = !game.locked)
                        selected -> Text(stringResource(R.string.story_you))
                        person.id in room?.players.orEmpty() -> Text(room?.names?.get(person.id) ?: stringResource(R.string.story_player))
                        free -> Text(stringResource(R.string.story_open))
                        else -> Text("AI")
                    }
                }
            }
            if (person.mode == "either" && free) Text(stringResource(R.string.story_ai_if_open), color = Muted)
        }
        if (room == null) {
            Button(onClick = { scope.launch { game.create() } },
                enabled = !game.locked && game.role in choices, modifier = Modifier.fillMaxWidth()) {
                Text(stringResource(R.string.story_new_play))
            }
        } else if (room.host) {
            OutlinedButton(onClick = { scope.launch { game.invite() } }, enabled = !game.locked, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.story_invite)) }
            Button(onClick = { scope.launch { game.submit("begin") } }, enabled = !game.locked, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.story_begin)) }
        } else if (picking) {
            Button(onClick = { scope.launch { game.submit("join", game.role) } }, enabled = !game.locked && game.role in choices, modifier = Modifier.fillMaxWidth()) {
                Text(stringResource(if (choices.isEmpty()) R.string.story_full else R.string.story_join))
            }
        }
    }
}

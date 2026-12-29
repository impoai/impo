package ai.impo.minigames

import ai.impo.R
import ai.impo.client.ImpoClient
import ai.impo.client.MiniGame
import ai.impo.client.MiniGameStore
import ai.impo.client.PlayableMiniGame
import ai.impo.client.StaticTokenProvider
import ai.impo.client.miniGameDiagnostic
import ai.impo.client.miniGameSource
import ai.impo.ui.ImpoTheme
import android.content.Intent
import android.os.Bundle
import android.util.Log
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import java.io.File
import java.util.Locale

class MiniGameLabActivity : ComponentActivity() {
    private val requested = MutableStateFlow<String?>(null)
    private val probe = MutableStateFlow<String?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        requested.value = intent?.getStringExtra("game")
        probe.value = intent?.getStringExtra("eval")
        val language = intent?.getStringExtra("language") ?: MiniGame.language(Locale.getDefault())
        val api = intent?.getStringExtra("impo.test.api") ?: "http://10.0.2.2:3043"
        val user = intent?.getStringExtra("impo.test.user") ?: "alice"
        val source = ImpoClient(api, StaticTokenProvider("instant-dev-$user", user), allowInsecureLocalhost = true).miniGameSource()
        val store = MiniGameStore(File(cacheDir, "mini-game-lab"), source)
        setContent { ImpoTheme { Lab(store, language, requested, probe) } }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        probe.value = intent.getStringExtra("eval")
        requested.value = intent.getStringExtra("game")
    }
}

@Composable private fun Lab(store: MiniGameStore, language: String, requested: MutableStateFlow<String?>, probe: MutableStateFlow<String?>) {
    var status by remember { mutableStateOf("--es game <id>") }
    var playing by remember { mutableStateOf<PlayableMiniGame?>(null) }
    var round by remember { mutableIntStateOf(0) }
    val ask by requested.collectAsState()
    LaunchedEffect(ask) {
        val id = ask?.takeIf(MiniGame::validId) ?: return@LaunchedEffect
        playing = null
        status = "Loading $id"
        try {
            playing = store.open(id)
            round++
            status = "Playing $id"
            Log.i(MiniGameEngine.TAG, "lab open $id")
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            status = "$id: ${miniGameDiagnostic(error)} ${error.message.orEmpty()}"
            Log.w(MiniGameEngine.TAG, "lab load $id ${miniGameDiagnostic(error)}", error)
        }
        requested.value = null
    }
    val current = playing
    if (current == null) Column(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background).windowInsetsPadding(WindowInsets.safeDrawing)) {
        Text(stringResource(R.string.mini_games_title), style = MaterialTheme.typography.titleLarge, modifier = Modifier.padding(16.dp, 12.dp, 16.dp, 0.dp))
        Text(status, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp))
    } else key(round) { LabStage(current, language, probe) { playing = null } }
}

@Composable private fun LabStage(playable: PlayableMiniGame, language: String, probe: MutableStateFlow<String?>, close: () -> Unit) {
    var finished by remember { mutableStateOf<List<Int>>(emptyList()) }
    var failure by remember { mutableStateOf<String?>(null) }
    var engine by remember { mutableStateOf<MiniGameEngine?>(null) }
    val room = playable.game.multiplayer
    HideSystemBars()
    BackHandler(onBack = close)
    LaunchedEffect(engine) {
        val view = engine?.view ?: return@LaunchedEffect
        delay(2500)
        probe.value?.let { script ->
            probe.value = null
            view.evaluateJavascript("(() => { try { return String((() => { $script })()); } catch (e) { return 'threw ' + e; } })()") {
                Log.i(MiniGameEngine.TAG, "probe ${playable.game.id} $it")
            }
        }
        while (true) {
            delay(1000)
            view.evaluateJavascript("JSON.stringify(window.__igMetrics ? __igMetrics() : null)") {
                Log.i(MiniGameEngine.TAG, "metrics ${playable.game.id} $it")
            }
        }
    }
    Box(Modifier.fillMaxSize().background(if (room) MiniGameRoomBackground else Color.Black)) {
        MiniGameStage(playable, language, MiniGameSaveScope("lab"), finish = { score ->
            finished = finished + score
            Log.i(MiniGameEngine.TAG, "finish ${playable.game.id} score=$score count=${finished.size}")
        }, exit = close, fail = { code ->
            failure = code
            Log.w(MiniGameEngine.TAG, "fail ${playable.game.id} $code")
        }, modifier = if (room) Modifier.padding(top = 48.dp) else Modifier, engineReady = { engine = it })
        MiniGameCloseButton(stringResource(R.string.common_close), close, Modifier.align(Alignment.TopEnd))
        if (finished.isNotEmpty() || failure != null) {
            Column(Modifier.align(Alignment.Center).padding(24.dp).background(Color.White, RoundedCornerShape(16.dp)).padding(20.dp),
                horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (failure != null) Text(stringResource(R.string.mini_game_open_failed) + " ($failure)", color = Color.Black)
                if (finished.isNotEmpty()) Text(stringResource(R.string.mini_game_score) + " ${finished.last()} · ${finished.size}×", color = Color.Black)
                TextButton(onClick = close) { Text(stringResource(R.string.common_done)) }
            }
        }
    }
}

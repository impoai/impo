package ai.impo.minigames

import ai.impo.R
import ai.impo.appString
import ai.impo.client.MiniGameVerifier
import ai.impo.client.PlayableMiniGame
import ai.impo.data.Account
import java.io.File
import ai.impo.ui.ImpoIcons
import android.app.Activity
import android.content.ComponentCallbacks2
import android.content.Context
import android.content.res.Configuration
import android.content.ContextWrapper
import android.widget.FrameLayout
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.sp
import androidx.compose.ui.semantics.clearAndSetSemantics
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsIgnoringVisibility
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.DialogWindowProvider
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

internal val LocalGameCamera = staticCompositionLocalOf<CameraAccess?> { null }

internal val MiniGameRoomBackground = Color(0xFFF6F8F1)

internal fun miniGameOptions(playable: PlayableMiniGame, language: String): JsonObject {
    val game = playable.game
    val (title, hint) = game.label(language)
    return buildJsonObject {
        put("query", buildJsonObject { put("game", game.id) })
        put("language", language)
        put("extConfig", buildJsonObject {
            put("language", language); put("title", title); put("hint", hint)
            game.runtime.sdkVersion?.let { put("sdkVersion", it) }
            put("minPlayers", game.minPlayers); put("maxPlayers", game.maxPlayers)
        })
        put("envVersion", "release")
    }
}

internal fun miniGameAppId(gameId: String, scope: String): String =
    "games.$gameId." + MiniGameVerifier.sha256Hex(scope.encodeToByteArray()).take(32)

internal class MiniGameSaveScope(private val stable: String, private val previous: String? = null) {
    constructor(account: Account) : this("${account.baseUrl}|${account.dataKey}", account.contextScope)

    fun open(root: File, game: String) = MiniGameStorage(root, miniGameAppId(game, stable), previous?.let { miniGameAppId(game, it) })
}

@OptIn(ExperimentalLayoutApi::class)
@Composable internal fun MiniGameStage(playable: PlayableMiniGame, language: String, scope: MiniGameSaveScope, finish: (Int) -> Unit, exit: () -> Unit,
    fail: (String) -> Unit, modifier: Modifier = Modifier, turns: ((JsonObject, (JsonElement) -> Unit) -> Unit)? = null,
    agent: (suspend (String) -> JsonElement)? = null, gameAI: GameAI? = null, engineReady: (MiniGameEngine?) -> Unit = {}) {
    val context = LocalContext.current
    val currentFinish by rememberUpdatedState(finish)
    val currentExit by rememberUpdatedState(exit)
    val currentFail by rememberUpdatedState(fail)
    val currentTurns by rememberUpdatedState(turns)
    val currentAI by rememberUpdatedState(gameAI)
    val currentAgent by rememberUpdatedState(agent)
    val room = playable.game.multiplayer
    val requests = rememberCoroutineScope()
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val access = LocalGameCamera.current
    val camera = remember(playable) { CameraRequest(access) { lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED) } }
    val engine = remember(playable) {
        val bridge = MiniGameBridge(playable.game, requests, object : MiniGameBridgeHost {
            override val groupTurn get() = currentTurns
            override val gameAI get() = if (playable.faceMotion == null) currentAI else null
            override val agentSession get() = currentAgent
            override fun finished(score: Int) = currentFinish(score)
            override fun exit() = currentExit()
            override fun failed(code: String, detail: String) = currentFail(code)
        })
        val storage = scope.open(MiniGameStorage.root(context.noBackupFilesDir), playable.game.id)
        val host = object : MiniGameEngineHost by bridge {
            override val offersCamera get() = camera.offered
            override val facePreviewLabel = if (playable.faceMotion != null && !room && turns == null)
                appString(R.string.mini_game_face_preview_move) else null
            override fun camera(answer: (Boolean) -> Unit) = camera.ask(answer)
            override fun cameraCancelled() = camera.cancel()
            override fun cameraGranted() = camera.granted(playable.faceMotion != null)
            override fun facePreviewClosed() = camera.previewClosed()
        }
        MiniGameEngine(context, playable, miniGameOptions(playable, language), storage, host,
            if (room) MiniGameRoomBackground.toArgb() else android.graphics.Color.BLACK).also { bridge.engine = it }
    }
    DisposableEffect(engine) {
        engineReady(engine)
        onDispose {
            engineReady(null)
            engine.stop()
            camera.close()
        }
    }
    DisposableEffect(engine) {
        val memory = object : ComponentCallbacks2 {
            override fun onTrimMemory(level: Int) {
                if (level == ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW || level == ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL) engine.memoryWarning()
            }
            override fun onConfigurationChanged(configuration: Configuration) = Unit
            @Deprecated("Deprecated in Java") override fun onLowMemory() = engine.memoryWarning()
        }
        context.applicationContext.registerComponentCallbacks(memory)
        onDispose { context.applicationContext.unregisterComponentCallbacks(memory) }
    }
    DisposableEffect(lifecycle, engine) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_STOP -> engine.pause(background = true)
                Lifecycle.Event.ON_START -> engine.resume(background = true)
                else -> Unit
            }
        }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }
    val density = LocalDensity.current
    val direction = LocalLayoutDirection.current
    val area = WindowInsets.systemBarsIgnoringVisibility.union(WindowInsets.displayCutout)
    val insets = if (room) MiniGameInsets() else with(density) {
        MiniGameInsets(area.getTop(this) / density.density, area.getLeft(this, direction) / density.density,
            area.getRight(this, direction) / density.density, area.getBottom(this) / density.density)
    }
    val currentInsets by rememberUpdatedState(insets)
    LaunchedEffect(engine, insets) { engine.setInsets(insets) }
    camera.question?.let { MiniGameCameraDialog(it, playable.game.label(language).first, playable.faceMotion, camera::answer) }
    key(engine) {
        Box(modifier.fillMaxSize()) {
            AndroidView(factory = { context ->
                if (playable.faceMotion == null) engine.view else FrameLayout(context).apply {
                    addView(engine.view, FrameLayout.LayoutParams(-1, -1))
                }
            }, modifier = Modifier.fillMaxSize().onSizeChanged { size ->
                if (size.width > 0 && size.height > 0) engine.start(currentInsets)
            })
            MiniGameFrameRate(engine)
        }
    }
}

@Composable private fun MiniGameCameraDialog(question: CameraQuestion, game: String, face: String?, answer: (Boolean) -> Unit) {
    val blocked = question == CameraQuestion.Blocked
    val body = when (face) {
        "jaw" -> R.string.mini_game_face_jaw
        "tilt" -> R.string.mini_game_face_tilt
        else -> R.string.mini_game_camera_body
    }
    AlertDialog(onDismissRequest = { answer(false) }, modifier = Modifier.testTag("miniGame.camera"),
        title = { Text(if (blocked) appString(R.string.mini_game_camera_off) else appString(R.string.mini_game_camera_title, game)) },
        text = {
            when {
                blocked -> Text(appString(R.string.mini_game_camera_off_body, game))
                face == null -> Text(appString(body))
                else -> Text(appString(body) + "\n\n" + appString(R.string.mini_game_face_guide),
                    Modifier.verticalScroll(rememberScrollState()))
            }
        },
        confirmButton = { TextButton(onClick = { answer(true) }) {
            Text(appString(if (blocked) R.string.gadget_setup_open_settings else R.string.mini_game_camera_use))
        } },
        dismissButton = { TextButton(onClick = { answer(false) }) {
            Text(appString(if (!blocked && face != null) R.string.mini_game_face_touch else R.string.common_not_now))
        } })
}

@Composable private fun MiniGameFrameRate(engine: MiniGameEngine) {
    val app = LocalContext.current.applicationContext as? ai.impo.ImpoApplication ?: return
    val debug by app.debug.enabled.collectAsState()
    val overlay by app.debug.overlay.collectAsState()
    if (!debug || !overlay) return
    var rate by remember(engine) { mutableStateOf<Int?>(null) }
    LaunchedEffect(engine) {
        while (isActive) {
            engine.view.evaluateJavascript("typeof __igMetrics === 'function' ? __igMetrics().fps : null") { value ->
                rate = value?.toDoubleOrNull()?.toInt()
            }
            delay(1000)
        }
    }
    Box(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing), contentAlignment = Alignment.CenterStart) {
        Text(" " + appString(R.string.mini_game_webview_fps, rate ?: 0) + " ", color = Color.White, fontFamily = FontFamily.Monospace, fontSize = 10.sp,
            modifier = Modifier.padding(start = 4.dp, top = 116.dp).background(Color.Black.copy(alpha = 0.55f), RoundedCornerShape(8.dp))
                .padding(horizontal = 4.dp, vertical = 2.dp).clearAndSetSemantics {})
    }
}

@Composable internal fun MiniGameCloseButton(label: String, close: () -> Unit, modifier: Modifier = Modifier) {
    Box(modifier.windowInsetsPadding(WindowInsets.safeDrawing).padding(end = 8.dp).size(48.dp)
        .semantics { contentDescription = label }
        .clickable(role = Role.Button, onClick = close), contentAlignment = Alignment.Center) {
        Box(Modifier.size(36.dp).background(Color.Black.copy(alpha = 0.61f), CircleShape), contentAlignment = Alignment.Center) {
            Icon(ImpoIcons.X, null, Modifier.size(19.dp), tint = Color.White)
        }
    }
}

@Composable internal fun HideSystemBars() {
    val view = LocalView.current
    DisposableEffect(view) {
        val window = (view.parent as? DialogWindowProvider)?.window ?: view.context.activity()?.window
        val controller = window?.let { WindowCompat.getInsetsController(it, view) }
        controller?.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        controller?.hide(WindowInsetsCompat.Type.systemBars())
        onDispose { controller?.show(WindowInsetsCompat.Type.systemBars()) }
    }
}

private tailrec fun Context.activity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.activity()
    else -> null
}


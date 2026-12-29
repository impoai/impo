package ai.impo.minigames

import ai.impo.ImpoApplication
import ai.impo.client.MiniGame
import ai.impo.client.MiniGameLink
import ai.impo.client.MiniGameMoment
import ai.impo.client.MiniGameVerifier
import ai.impo.client.ToymixCard
import ai.impo.client.miniGameAI
import ai.impo.client.miniGameModel
import ai.impo.client.miniGameAgent
import ai.impo.data.Account
import ai.impo.data.ApiTransport
import ai.impo.ui.ImpoTheme
import android.content.Context
import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.currentStateAsState
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonElement

internal class MiniGameLaunch(val messageId: String, val link: MiniGameLink)

internal class MiniGameRequest(val owner: String, val scope: String, val group: String, val launch: MiniGameLaunch) {
    fun matches(account: Account?): Boolean =
        account != null && account.context?.ownerId?.equals(owner, ignoreCase = true) == true && fingerprint(account) == scope

    companion object {
        private const val OWNER = "ai.impo.miniGames.owner"
        private const val SCOPE = "ai.impo.miniGames.scope"
        private const val GROUP = "ai.impo.miniGames.group"
        private const val MESSAGE = "ai.impo.miniGames.message"
        private const val GAME = "ai.impo.miniGames.game"
        private const val KIND = "ai.impo.miniGames.kind"

        fun fingerprint(account: Account): String = MiniGameVerifier.sha256Hex(account.contextScope.encodeToByteArray())

        fun message(context: Context, account: Account, group: String, link: MiniGameLink, messageId: String): Intent? {
            val owner = account.context?.ownerId ?: return null
            return Intent(context, MiniGameActivity::class.java).putExtra(OWNER, owner).putExtra(SCOPE, fingerprint(account)).putExtra(GROUP, group)
                .putExtra(MESSAGE, messageId).putExtra(GAME, link.game).putExtra(KIND, link.kind.value).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP)
        }

        fun of(intent: Intent): MiniGameRequest? {
            val owner = intent.getStringExtra(OWNER) ?: return null
            val scope = intent.getStringExtra(SCOPE) ?: return null
            val group = intent.getStringExtra(GROUP) ?: return null
            val message = intent.getStringExtra(MESSAGE)?.takeIf(miniGameMessageId::matches) ?: return null
            val game = intent.getStringExtra(GAME)?.takeIf(MiniGameLink::validId) ?: return null
            val kind = MiniGameLink.Kind.entries.firstOrNull { it.value == intent.getStringExtra(KIND) } ?: return null
            return MiniGameRequest(owner, scope, group, MiniGameLaunch(message, MiniGameLink(1, game, kind)))
        }
    }
}

internal class MiniGameLinkRequest(val scope: String, val id: String, val version: Int?, val page: String? = null) {
    fun matches(account: Account?): Boolean = account != null && MiniGameRequest.fingerprint(account) == scope

    companion object {
        private const val SCOPE = "ai.impo.miniGames.link.scope"
        private const val GAME = "ai.impo.miniGames.link.game"
        private const val VERSION = "ai.impo.miniGames.link.version"
        private const val PAGE = "ai.impo.miniGames.link.page"

        fun intent(context: Context, account: Account, id: String, version: Int): Intent =
            Intent(context, MiniGameActivity::class.java).putExtra(SCOPE, MiniGameRequest.fingerprint(account)).putExtra(GAME, id).putExtra(VERSION, version)
                .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP)

        fun toymix(context: Context, account: Account, card: ToymixCard): Intent =
            Intent(context, MiniGameActivity::class.java).putExtra(SCOPE, MiniGameRequest.fingerprint(account)).putExtra(GAME, card.game).putExtra(PAGE, card.url)
                .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP)

        fun of(intent: Intent): MiniGameLinkRequest? {
            val scope = intent.getStringExtra(SCOPE) ?: return null
            val id = intent.getStringExtra(GAME)?.takeIf(MiniGame::validId) ?: return null
            intent.getStringExtra(PAGE)?.let { page -> return MiniGameLinkRequest(scope, id, null, page) }
            val version = intent.getIntExtra(VERSION, 0).takeIf { it in 1..MiniGame.MAX_VERSION } ?: return null
            return MiniGameLinkRequest(scope, id, version)
        }
    }
}

internal class MiniGameMomentRequest(val scope: String, val game: String, val moment: MiniGameMoment, val groups: List<MiniGameShareGroup>) {
    fun matches(account: Account?): Boolean = account != null && account.context == null && MiniGameRequest.fingerprint(account) == scope

    companion object {
        private const val SCOPE = "ai.impo.miniGames.moment.scope"
        private const val GAME = "ai.impo.miniGames.moment.game"
        private const val POST = "ai.impo.miniGames.moment.post"
        private const val CARD = "ai.impo.miniGames.moment.card"
        private const val OWNERS = "ai.impo.miniGames.moment.owners"
        private const val NAMES = "ai.impo.miniGames.moment.names"

        fun intent(context: Context, account: Account, game: String, moment: MiniGameMoment, groups: List<MiniGameShareGroup>): Intent? {
            if (account.context != null || !MiniGame.validId(game) || game.startsWith("u-") || game in MiniGameVerifier.ROOM_GAMES || !moment.valid) return null
            return Intent(context, MiniGameActivity::class.java).putExtra(SCOPE, MiniGameRequest.fingerprint(account)).putExtra(GAME, game)
                .putExtra(POST, moment.post).putExtra(CARD, moment.card)
                .putExtra(OWNERS, groups.map { it.owner }.toTypedArray()).putExtra(NAMES, groups.map { it.name }.toTypedArray())
                .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP)
        }

        fun of(intent: Intent): MiniGameMomentRequest? {
            val scope = intent.getStringExtra(SCOPE) ?: return null
            val game = intent.getStringExtra(GAME)?.takeIf { MiniGame.validId(it) && !it.startsWith("u-") && it !in MiniGameVerifier.ROOM_GAMES } ?: return null
            val moment = MiniGameMoment(intent.getStringExtra(POST) ?: return null, intent.getStringExtra(CARD) ?: return null).takeIf { it.valid } ?: return null
            val owners = intent.getStringArrayExtra(OWNERS).orEmpty()
            val names = intent.getStringArrayExtra(NAMES).orEmpty()
            if (owners.size != names.size) return null
            return MiniGameMomentRequest(scope, game, moment, owners.indices.map { MiniGameShareGroup(owners[it], names[it]) })
        }
    }
}

class MiniGameActivity : ComponentActivity() {
    private val camera = CameraAccess(this, "impo.camera")

    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(newBase)
        applyOverrideConfiguration(ai.impo.data.TextSizeStore.override(newBase))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val app = application as ImpoApplication
        val moment = MiniGameMomentRequest.of(intent)
        val link = if (moment == null) MiniGameLinkRequest.of(intent) else null
        val request = if (link == null && moment == null) MiniGameRequest.of(intent) else null
        val account = app.auth.state.value.account
        val matches = { current: Account? -> moment?.matches(current) ?: link?.matches(current) ?: (request?.matches(current) == true) }
        if (account == null || !matches(account)) {
            finish()
            return
        }
        val store = MiniGameHub.store(this, account)
        val saves = MiniGameSaveScope(account)
        val client = request?.let { ApiTransport.client(account.baseUrl, app.auth.tokenProvider(account), owner = it.owner) }
        val opened by lazy { ApiTransport.client(account.baseUrl, app.auth.tokenProvider(account), owner = if (link != null) account.context?.ownerId else null) }
        val agent: suspend (String) -> JsonElement = { game -> opened.miniGameAgent(game) }
        lifecycleScope.launch {
            app.auth.state.first { !matches(it.account) }
            finish()
        }
        setContent {
            val appearance by app.appearance.appearance.collectAsState()
            val lifecycle by LocalLifecycleOwner.current.lifecycle.currentStateAsState()
            LaunchedEffect(lifecycle, camera.result) { if (lifecycle == Lifecycle.State.RESUMED) camera.settle() }
            CompositionLocalProvider(LocalGameCamera provides camera) { ImpoTheme(appearance = appearance) {
                if (moment != null) MiniGameMomentStage(moment, store, saves, close = ::finish, gameAI = GameAI(opened::miniGameAI, opened::miniGameModel), agent = agent) { owner ->
                    ApiTransport.client(account.baseUrl, app.auth.tokenProvider(account), owner = owner)
                }
                else if (link != null) MiniGameLinkStage(link, store, saves, close = ::finish, gameAI = GameAI(opened::miniGameAI, opened::miniGameModel), agent = agent)
                else if (request != null && client != null) MiniGameMessageStage(request, client, MiniGameHub.cards(this, account), saves, app.scope, close = ::finish)
            } }
        }
    }
}

package ai.impo.minigames

import ai.impo.client.MiniGame
import ai.impo.client.MiniGameRound
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.intOrNull

internal data class GameCreditQuote(val id: String, val limit: Int)

/** The two model routes of an account, each with the ID and the digest of the running pack. */
internal class GameAI(
    /** The fixed route of `tarot-reading` and `fingertip-sky` for their older packs. */
    val read: suspend (game: String, sha256: String, input: String) -> JsonElement,
    /** One question of `wx.experimental.llm`, or a look at its answer. The app signs the player in first when nobody is. */
    val llm: suspend (game: String, sha256: String, request: JsonObject) -> JsonElement,
)

internal interface MiniGameBridgeHost {
    val gameAI: GameAI? get() = null
    val groupTurn: ((JsonObject, (JsonElement) -> Unit) -> Unit)?
    val agentSession: (suspend (game: String) -> JsonElement)?
    fun finished(score: Int)
    fun exit()
    fun failed(code: String, detail: String)
    val playerActions: Set<String> get() = emptySet()
    fun playerAction(action: String, reply: (JsonElement) -> Unit) { reply(buildJsonObject { put("status", "unavailable") }) }
    fun playerAction(action: String, quote: GameCreditQuote, reply: (JsonElement) -> Unit) {
        reply(buildJsonObject { put("status", "unavailable") })
    }
}

internal class MiniGameBridge(private val game: MiniGame, private val scope: CoroutineScope, private val host: MiniGameBridgeHost) : MiniGameEngineHost {
    var engine: MiniGameEngine? = null
    private val round = MiniGameRound()
    private val waiting = AtomicInteger()

    override fun service(name: String, params: JsonObject, reply: (value: JsonElement?, error: String?) -> Unit) {
        val answer = { value: JsonElement -> reply(value, null) }
        val room = game.multiplayer
        val turn = host.groupTurn
        when {
            name == "plugin:playerActions" -> answer(buildJsonObject {
                put("actions", JsonArray((if (game.user) emptySet() else host.playerActions.intersect(setOf("shareGame", "sendGame", "creditShop", "creditRequest")))
                    .sorted().map { JsonPrimitive(it) }))
            })
            name == "plugin:playerAction" -> {
                val action = (params["action"] as? JsonPrimitive)?.takeIf { it.isString }?.content
                if (game.user || action == null || action !in host.playerActions) answer(status("unavailable"))
                else if (action == "creditRequest") {
                    val id = (params["id"] as? JsonPrimitive)?.takeIf { it.isString }?.content
                    val limit = (params["limit"] as? JsonPrimitive)?.takeUnless { it.isString }?.intOrNull
                    if (game.runtime.value == 1 && !room && params.size == 3 && id != null && id.matches(Regex("[A-Za-z0-9_-]{43}")) &&
                        limit != null && limit in 1..100_000) host.playerAction(action, GameCreditQuote(id, limit), answer)
                    else answer(status("unavailable"))
                } else if (action in setOf("shareGame", "sendGame", "creditShop")) host.playerAction(action, answer)
                else answer(status("unavailable"))
            }
            name == "plugin:groupTurn" && game.runtime.value == 1 && room && turn != null -> turn(params, answer)
            name == "plugin:finish" && !room -> finish(params, answer)
            name == "plugin:agentSession" && game.runtime.value == 1 && !room && !game.user -> request(answer, host.agentSession?.let { call -> { call(game.id) } })
            name == "plugin:gameAI" && !room && game.readingLimit != null -> {
                val input = (params["input"] as? JsonPrimitive)?.takeIf { it.isString }?.content
                val call = host.gameAI
                if (input == null || input.encodeToByteArray().size > (game.readingLimit ?: 0) || params.size != 1 || call == null) answer(status("unavailable"))
                else request(answer) { call.read(game.id, game.sha256, input) }
            }
            // The server checks `llm` on the listing.
            name == "plugin:llm" && !room && !game.user -> request(answer, host.gameAI?.let { call -> { call.llm(game.id, game.sha256, params) } })
            else -> reply(null, UNAVAILABLE)
        }
    }

    override fun exit() = host.exit()

    override fun failed(code: String, detail: String) = host.failed(code, detail)

    private fun finish(params: JsonObject, reply: (JsonElement) -> Unit) {
        val score = round.finish(params) ?: return reply(status("rejected"))
        reply(status("ok"))
        engine?.pause()
        host.finished(score)
    }

    private fun request(reply: (JsonElement) -> Unit, request: (suspend () -> JsonElement)?) {
        if (request == null || waiting.incrementAndGet() > WAITING) {
            if (request != null) waiting.decrementAndGet()
            return reply(status("unavailable"))
        }
        scope.launch {
            val answer = try {
                request() as? JsonObject
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                null
            } finally {
                waiting.decrementAndGet()
            }
            reply(answer ?: status("unavailable"))
        }
    }

    private companion object {
        const val UNAVAILABLE = "Service unavailable for this game"
        const val WAITING = 4
        fun status(value: String): JsonObject = buildJsonObject { put("status", value) }
    }
}

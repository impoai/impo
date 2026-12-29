package ai.impo.client

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import okhttp3.OkHttpClient
import java.util.UUID

val IMPO_GAME_HOST: MiniGameRuntime get() = MiniGameRuntime.current

/** A playable `data-impo-mini-game` part of a group message (contracts/mini-games.md, Play from a message). */
data class MiniGameLink(val version: Int, val game: String, val kind: Kind) {
    enum class Kind(val value: String) { Score("score"), Invite("invite"), Replay("replay") }

    companion object {
        /** A game ID: a lowercase letter, then up to 39 lowercase letters, digits and hyphens. */
        fun validId(id: String): Boolean = MiniGame.validId(id)
    }
}

/** What a group message's game part asks of this host: play it, show the update notice, or stay plain text. */
sealed interface MiniGameMessage {
    data class Play(val game: MiniGameLink) : MiniGameMessage
    data object NeedsUpdate : MiniGameMessage
    data object Text : MiniGameMessage
    data object Result : MiniGameMessage

    val canForwardResult: Boolean get() = this == Result || link?.kind == MiniGameLink.Kind.Score || link?.kind == MiniGameLink.Kind.Replay

    val link: MiniGameLink? get() = (this as? Play)?.game

    companion object {
        /** Reads the parts of an ordinary member message; null when it has no game part. The same rules as iOS. */
        fun of(parts: List<JsonElement>): MiniGameMessage? {
            val matches = parts.filter { ((it as? JsonObject)?.get("type") as? JsonPrimitive)?.takeIf { type -> type.isString }?.content == PART }
            if (matches.isEmpty()) return null
            val fields = (matches.singleOrNull() as? JsonObject)?.get("data") as? JsonObject ?: return Text
            val version = fields.whole("version")?.takeIf { it > 0 } ?: return Text
            val game = fields.text("game")?.takeIf(MiniGameLink::validId) ?: return Text
            val raw = fields.text("kind")?.takeIf { it.isNotBlank() } ?: return Text
            if (raw == "replay" && version > 1) return NeedsUpdate
            if (raw == "result" || raw == "replay") {
                if (version != 1L || game !in MiniGameVerifier.ROOM_GAMES) return Text
                val scores = fields["scores"] as? JsonArray ?: return Text
                if (scores.size != 2) return Text
                val points = scores.map { score ->
                    (score as? JsonPrimitive)?.takeUnless { it.isString }?.let(::wholeOf)?.takeIf { it in 0..1 } ?: return Text
                }
                if (if (game == "sketch") points[0] != points[1] else points.sum() > 1) return Text
                if (raw == "result") return if (fields.size == 5 && uuid(fields.text("round"))) Result else Text
                return if (fields.size == 4) Play(MiniGameLink(1, game, MiniGameLink.Kind.Replay)) else Text
            }
            val kind = MiniGameLink.Kind.entries.firstOrNull { it.value == raw }
            if (version != 1L || kind == null) return NeedsUpdate
            val room = game in MiniGameVerifier.ROOM_GAMES
            when (kind) {
                MiniGameLink.Kind.Replay -> return Text
                MiniGameLink.Kind.Score -> {
                    val title = fields.text("title")
                    val score = fields.whole("score")
                    if (room || game.startsWith("u-") || fields.size != 5 || title.isNullOrEmpty() || title.length > 60 || score == null || score !in 0..999_999_999) return Text
                }
                MiniGameLink.Kind.Invite -> {
                    if (fields.size != 4 || !uuid(fields.text("round"))) return Text
                    if (!room) return NeedsUpdate
                }
            }
            return Play(MiniGameLink(1, game, kind))
        }

        /** The game part of [message] when it is a completed, readable member message with no other content. */
        fun of(message: ConversationMessage): MiniGameMessage? {
            if (message.role != "user" || message.status != "completed" || message.text.isEmpty() || message.bodyUnavailable ||
                !uuid(message.id) || message.gadget != null || message.call != null || message.shownSticker != null ||
                message.driveFile != null || message.addressedTo != null || message.files.isNotEmpty()) return null
            return of(message.parts)
        }

        const val PART = "data-impo-mini-game"
    }
}

/** The room actions a game may send through `groupTurn`, checked before any request (contracts/mini-games.md, Shared rooms). */
data class MiniGameRoomCommand(val action: String, val revision: Int, val cursor: Int, val data: List<Int>) {
    companion object {
        val ACTIONS = setOf("join", "watch", "place", "stroke", "undo", "finish", "guess", "restart")

        /** A command from the game's `groupTurn` input, or null for one the host answers `retry` without a request. */
        fun of(input: JsonObject): MiniGameRoomCommand? {
            val action = input.text("action")?.takeIf { it in ACTIONS } ?: return null
            val revision = input.whole("revision")?.takeIf { it in 0..Int.MAX_VALUE } ?: return null
            val cursor = input.whole("cursor")?.takeIf { it in 0..Int.MAX_VALUE } ?: return null
            val values = input["data"] as? JsonArray ?: return null
            if (values.size > 256) return null
            val data = values.map { value -> (value as? JsonPrimitive)?.takeUnless { it.isString }?.let(::wholeOf)?.takeIf { it in 0..4095 }?.toInt() ?: return null }
            return MiniGameRoomCommand(action, revision.toInt(), cursor.toInt(), data)
        }
    }
}

/** How a room presentation ends after the API refused a command; null keeps playing and answers the game `retry`. */
enum class MiniGameRoomEnd {
    /** Show the server's message; the invitation or link has ended (410). */
    Ended,
    /** Show the server's message (a full room, or any refusal of an invited play). */
    Failed,
    /** The shelf grant is gone: close the shelf. */
    Revoked;

    companion object {
        fun of(status: Int, invited: Boolean): MiniGameRoomEnd? = when {
            status !in setOf(401, 403, 404, 409, 410) -> null
            status == 410 && invited -> Ended
            invited || status == 409 -> Failed
            else -> Revoked
        }
    }
}

/**
 * The room requests of one presentation (contracts/mini-games.md, Shared rooms), as the iOS stage makes them. At most
 * four run at once; a command the game sends beyond that, or one [MiniGameRoomCommand.of] refuses, is answered `retry`
 * without a request, and any command after [stop] is answered `closed`. A refusal that [MiniGameRoomEnd] maps stops the session and calls [end] once with the server's
 * message. After a `join`, [stop] sends one `leave` on [background], which outlives the presentation.
 */
class MiniGameRoomSession(
    private val requests: CoroutineScope,
    private val background: CoroutineScope,
    private val invited: Boolean,
    private val send: suspend (MiniGameRoomCommand) -> JsonElement,
    private val end: (MiniGameRoomEnd, String) -> Unit,
) {
    private val running = java.util.Collections.synchronizedSet(mutableSetOf<Job>())
    @Volatile private var joined = false
    @Volatile var stopped = false
        private set

    /** Answers one `groupTurn` call of the game through [reply], at most once. */
    fun turn(input: JsonObject, reply: (JsonElement) -> Unit) {
        if (stopped) return reply(CLOSED)
        val command = MiniGameRoomCommand.of(input)
        if (command == null || running.size >= MAX_REQUESTS) return reply(RETRY)
        if (command.action == "join") joined = true
        val job = requests.launch(start = CoroutineStart.LAZY) {
            val answer = try {
                send(command)
            } catch (error: CancellationException) {
                throw error
            } catch (error: ApiException) {
                if (stopped) return@launch
                val ending = MiniGameRoomEnd.of(error.statusCode, invited) ?: return@launch reply(RETRY)
                stop()
                end(ending, error.message)
                return@launch
            } catch (_: Exception) {
                if (!stopped) reply(RETRY)
                return@launch
            }
            if (!stopped) reply(answer)
        }
        running += job
        job.invokeOnCompletion { running -= job }
        job.start()
    }

    /** Cancels the open requests and gives up the seat; later turns are answered `closed`. */
    fun stop() {
        if (stopped) return
        stopped = true
        running.toList().forEach { it.cancel() }
        if (joined) background.launch { runCatching { send(MiniGameRoomCommand("leave", 0, 0, emptyList())) } }
    }

    companion object {
        const val MAX_REQUESTS = 4
        val RETRY: JsonObject = buildJsonObject { put("status", "retry") }
        val CLOSED: JsonObject = buildJsonObject { put("status", "closed") }
    }
}

/**
 * A game link in a reply (contracts/reply-parts.md, Game links): `[label](ai.impo://game/<id>/<version>)`. It names
 * one game and one of its saved versions; the app shows it as a card that asks the play route when tapped.
 */
data class MiniGameReplyLink(val label: String, val id: String, val version: Int)

private val gameLinkPattern = Regex("""!?\[([^\[\]\n]+)]\(ai\.impo://game/([a-z][a-z0-9-]{0,39})/([1-9][0-9]{0,5})\)""")
internal const val GAME_MARKER = "](ai.impo://game/"

/**
 * The game links in one reply line, or null when it has none. [text] is the line with each link replaced by its
 * label when anything else meaningful is on it (a sentence), and null when the line is only the links (alone, a
 * bullet, emphasis). The same rule as [stickerLinks].
 */
fun gameLinks(line: String): Pair<String?, List<MiniGameReplyLink>>? {
    if (!line.contains(GAME_MARKER)) return null
    val matches = gameLinkPattern.findAll(line).toList()
    if (matches.isEmpty()) return null
    val links = matches.map { MiniGameReplyLink(it.groupValues[1], it.groupValues[2], it.groupValues[3].toInt()) }
    val text = gameLinkPattern.replace(line) { it.groupValues[1] }
    var rest = text
    for (link in links) rest = rest.replace(link.label, "")
    return (if (rest.codePoints().anyMatch { !isQuietCodePoint(it) }) text else null) to links
}

/**
 * Asks what one trusted Toymix link shows and where it opens (`POST /mini-games/resolve`). Only the ID leaves the
 * device, without `Impo-Owner`. An answer without a card means the account cannot see the game. Every exception,
 * a 404 from an older server included, means "not known".
 */
suspend fun ImpoClient.resolveToymix(id: String, runtime: MiniGameRuntime = IMPO_GAME_HOST): ToymixAnswer {
    require(ToymixCard.validId(id)) { "Invalid game" }
    val answer = personal().miniGamesRequest("POST", listOf("resolve"), buildJsonObject {
        put("version", 1)
        put("id", id)
    }, runtime = runtime) as? JsonObject ?: throw ProtocolException("Malformed application response")
    return ToymixAnswer.of(answer, id)
}

/**
 * Asks to play a game (`POST /mini-games/games/<id>/play`): its current version, or [version]. The ticket names the
 * game with the size and SHA-256 its pack must have, and an address of the pack that works for 10 minutes. A game
 * that is unknown, someone else's or turned off answers [ApiException] 404 `mini_game_unavailable`; a ticket for
 * another game or version, or one this host cannot run, is refused with MG-C2.
 */
suspend fun ImpoClient.playMiniGame(id: String, version: Int? = null, runtime: MiniGameRuntime = MiniGameRuntime.Legacy): MiniGameTicket {
    require(MiniGame.validId(id) && (version == null || version in 1..MiniGame.MAX_VERSION)) { "Invalid game" }
    val body = buildJsonObject { if (version != null) put("version", version) }
    val answer = personal().miniGamesRequest("POST", listOf("games", id, "play"), body, runtime = runtime) as? JsonObject ?: throw ProtocolException("Malformed application response")
    return MiniGameVerifier.ticket(answer, id, version, runtime)
}

/**
 * This account's games for a [MiniGameStore]: the play route through the API, and each pack from its
 * ticket's address with no credentials and no cookies. A pack address must be HTTPS, unless this client's API base is
 * itself plain HTTP (a local fixture).
 */
fun ImpoClient.miniGameSource(http: OkHttpClient = OkHttpClient(), runtime: MiniGameRuntime = MiniGameRuntime.Legacy): MiniGameSource {
    val fetch = MiniGameStore.packFetch(allowHttp = plainHttp, base = http)
    return object : MiniGameSource {
        override val runtime = runtime
        override suspend fun play(id: String, version: Int?): MiniGameTicket = playMiniGame(id, version, runtime)
        override suspend fun pack(url: String, limit: Int): ByteArray = fetch(url, limit)
    }
}

suspend fun ImpoClient.forwardMiniGameResult(sourceOwnerId: String, messageId: String, clientMessageId: String) {
    require(owner != null && uuid(sourceOwnerId) && uuid(messageId)) { "Invalid game source" }
    val receipt = miniGamesRequest("POST", listOf("forward"), buildJsonObject {
        put("version", 1)
        put("clientMessageId", clientMessageId)
        put("sourceOwnerId", sourceOwnerId)
        put("sourceMessageId", messageId)
    }) as? JsonObject
    if (!uuid(receipt?.text("messageId"))) throw ProtocolException("Unexpected game receipt")
}

/** Resolves a message's game again on the server (`POST /mini-games/open`); fails unless it still matches [link]. */
suspend fun ImpoClient.openMiniGame(link: MiniGameLink, messageId: String) {
    require(owner != null && link.version == 1 && uuid(messageId)) { "Invalid game link" }
    val answer = miniGamesRequest("POST", listOf("open"), buildJsonObject { put("version", 1); put("messageId", messageId) }) as? JsonObject
    val kind = answer?.text("kind")?.let { raw -> MiniGameLink.Kind.entries.firstOrNull { it.value == raw } }
    if (answer?.whole("version") != 1L || answer.text("game") != link.game || kind != link.kind) throw ProtocolException("Unexpected game link")
}

/** Reads the one game of a Group message; the message is the permission. */
suspend fun ImpoClient.miniGameMessagePack(link: MiniGameLink, messageId: String, runtime: MiniGameRuntime = MiniGameRuntime.Legacy): PlayableMiniGame? {
    require(owner != null && link.version == 1 && uuid(messageId)) { "Invalid game link" }
    val answer = miniGamesRequest("POST", listOf("message-pack"), buildJsonObject {
        put("version", 1)
        put("messageId", messageId)
    }, runtime = runtime) as? JsonObject ?: throw ProtocolException("Unexpected game response")
    val verified = answer["link"] as? JsonObject ?: throw ProtocolException("Missing game link")
    if (verified.whole("version") != 1L || verified.text("game") != link.game || verified.text("kind") != link.kind.value)
        throw ProtocolException("Unexpected game link")
    return withContext(Dispatchers.Default) {
        MiniGameVerifier.messagePack(answer, link.game, link.kind != MiniGameLink.Kind.Score, runtime)
    }
}

/**
 * A game card in the person's own Moments (contracts/mini-games.md, Games in Moments): its post and card IDs. It lets
 * the person share a score of the card's game to one of their groups.
 */
data class MiniGameMoment(val post: String, val card: String) {
    /** Whether the IDs have the server's shape: a post UUID and a 24-character hex card ID. */
    val valid: Boolean get() = uuid(post) && CARD.matches(card)

    private companion object {
        val CARD = Regex("[a-f0-9]{24}")
    }
}

/**
 * Sends one score to the current group (`POST /mini-games/share`); the same [clientMessageId] on a retry keeps one
 * message. From a message, [source] names it and the server takes the title from it. From a Moments card, [moment]
 * names the card and the server takes the title from the game.
 */
suspend fun ImpoClient.shareMiniGame(game: String, title: String, score: Int, clientMessageId: String, source: String? = null,
    moment: MiniGameMoment? = null): String? {
    require(owner != null && MiniGameLink.validId(game) && game !in MiniGameVerifier.ROOM_GAMES && score in 0..999_999_999 && uuid(clientMessageId)) { "Invalid score" }
    val body = buildJsonObject {
        put("version", 1)
        put("game", game)
        put("score", score)
        put("clientMessageId", clientMessageId)
        if (moment != null) {
            require(source == null && moment.valid && !game.startsWith("u-")) { "Invalid card" }
            put("moment", buildJsonObject { put("post", moment.post); put("card", moment.card) })
        } else if (source != null) {
            require(uuid(source)) { "Invalid source" }
            put("source", source)
        } else {
            require(title.isNotEmpty() && title.length <= 60) { "Invalid title" }
            put("title", title)
        }
    }
    return (miniGamesRequest("POST", listOf("share"), body) as? JsonObject)?.text("messageId")
}

suspend fun ImpoClient.miniGameAI(game: String, sha256: String, input: String): JsonElement =
    miniGamesRequest("POST", listOf("ai"), buildJsonObject {
        put("version", 1)
        put("game", game)
        put("sha256", sha256)
        put("input", input)
    }, runtime = IMPO_GAME_HOST)

/**
 * Sends one model question of a first-party toy, or asks again for its answer with only the question's `id`. It always
 * goes with the person's own account, without `Impo-Owner`. [request] is the object that the toy's page sent.
 */
suspend fun ImpoClient.miniGameModel(game: String, sha256: String, request: JsonObject): JsonElement =
    personal().miniGamesRequest("POST", listOf("llm"), JsonObject(request + mapOf(
        "version" to JsonPrimitive(1), "game" to JsonPrimitive(game), "sha256" to JsonPrimitive(sha256))))

suspend fun ImpoClient.miniGameAgent(game: String, source: String? = null): JsonElement {
    require(MiniGame.validId(game) && (source == null || (owner != null && uuid(source)))) { "Invalid game agent request" }
    return miniGamesRequest("POST", listOf("agent"), buildJsonObject {
        put("version", 1)
        put("game", game)
        if (source != null) put("source", source)
    }, runtime = IMPO_GAME_HOST)
}

/**
 * One room command (`POST /mini-games/room`). [device] is this installation, [session] this presentation; [share]
 * or a [source] invitation opts into the chat announcements with `chatVersion: 1`. Answers the room view as JSON.
 */
suspend fun ImpoClient.miniGameRoom(game: String, device: UUID, session: UUID, command: MiniGameRoomCommand, share: Boolean = false,
    source: String? = null): JsonElement {
    require(owner != null && game in MiniGameVerifier.ROOM_GAMES && command.revision >= 0 && command.cursor >= 0 && command.data.size <= 256 &&
        command.data.all { it in 0..4095 }) { "Invalid room command" }
    val body = buildJsonObject {
        put("game", game)
        put("device", device.toString())
        put("session", session.toString())
        put("action", command.action)
        put("revision", command.revision)
        put("cursor", command.cursor)
        put("data", JsonArray(command.data.map { JsonPrimitive(it) }))
        if (share || source != null) put("chatVersion", 1)
        if (source != null) {
            require(uuid(source)) { "Invalid source" }
            put("source", source)
        }
    }
    return miniGamesRequest("POST", listOf("room"), body)
}

private val uuidPattern = Regex("""[0-9a-fA-F]{8}-(?:[0-9a-fA-F]{4}-){3}[0-9a-fA-F]{12}""")
private fun uuid(value: String?): Boolean = value != null && uuidPattern.matches(value)
private fun JsonObject.text(key: String): String? = (get(key) as? JsonPrimitive)?.takeIf { it.isString }?.content
private fun JsonObject.whole(key: String): Long? = (get(key) as? JsonPrimitive)?.takeUnless { it.isString }?.let(::wholeOf)
private fun wholeOf(value: JsonPrimitive): Long? = value.longOrNull ?: value.doubleOrNull?.takeIf { it == Math.floor(it) && Math.abs(it) < 1e15 }?.toLong()

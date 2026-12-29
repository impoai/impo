package ai.impo.client

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.job
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okhttp3.mockwebserver.SocketPolicy
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import java.io.IOException
import java.util.Collections
import java.util.UUID

class MiniGamesTest {
    private val source = "0039a200-2222-4333-8444-555555555555"
    private val round = UUID.randomUUID().toString()
    private val score = buildJsonObject { put("version", 1); put("kind", "score"); put("game", "orbit"); put("title", "Orbit"); put("score", 0) }
    private val invite = buildJsonObject { put("version", 1); put("kind", "invite"); put("game", "five"); put("round", round) }
    private val orbit = MiniGameMessage.Play(MiniGameLink(1, "orbit", MiniGameLink.Kind.Score))
    private val five = MiniGameMessage.Play(MiniGameLink(1, "five", MiniGameLink.Kind.Invite))
    private val view = buildJsonObject { put("status", "ok"); put("revision", 2) }
    private val retry = listOf<JsonElement>(MiniGameRoomSession.RETRY)
    private val failures = Collections.synchronizedList(mutableListOf<Throwable>())

    @After fun noRoomCoroutineFailed() {
        assertEquals(emptyList<Throwable>(), failures.toList())
    }

    private fun json(value: Any?): JsonElement = when (value) {
        null -> JsonNull
        is JsonElement -> value
        is String -> JsonPrimitive(value)
        is Number -> JsonPrimitive(value)
        is Boolean -> JsonPrimitive(value)
        is List<*> -> JsonArray(value.map { json(it) })
        else -> throw IllegalArgumentException("$value")
    }
    private fun JsonObject.edited(vararg changes: Pair<String, Any?>) = JsonObject(this + changes.map { (key, value) -> key to json(value) })
    private fun JsonObject.without(key: String) = JsonObject(this - key)
    private fun gamePart(data: JsonElement) = buildJsonObject { put("type", MiniGameMessage.PART); put("data", data) }
    private fun row(games: List<JsonObject>, vararg changes: Pair<String, Any?>) = buildJsonObject {
        put("id", source); put("role", "user"); put("text", "Game night"); put("sequence", 4); put("status", "completed")
        put("parts", JsonArray(games.map { gamePart(it) }))
    }.edited(*changes)
    private fun read(row: JsonObject) = ProtocolJson.decodeFromString<ConversationMessage>(row.toString())
    private fun game(row: JsonObject) = MiniGameMessage.of(read(row))

    private fun scope() = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined + CoroutineExceptionHandler { _, error -> failures += error })
    private fun input(action: Any?, revision: Any? = 1, cursor: Any? = 0, data: Any? = emptyList<Int>()) =
        JsonObject(mapOf("action" to json(action), "revision" to json(revision), "cursor" to json(cursor), "data" to json(data)))
    private fun MiniGameRoomSession.ask(input: JsonObject): List<JsonElement> = mutableListOf<JsonElement>().also { answers -> turn(input) { answers += it } }

    private fun groupClient(server: MockWebServer) = ImpoClient(server.url("/").toString(), StaticTokenProvider("token", "alice"), true, owner = "group-1")
    private fun personalClient(server: MockWebServer) = ImpoClient(server.url("/").toString(), StaticTokenProvider("token", "alice"), true)
    private fun RecordedRequest.fromGroup(method: String, path: String): RecordedRequest {
        assertEquals(method, this.method)
        assertEquals(path, this.path)
        assertEquals("group-1", getHeader(OWNER_HEADER))
        assertEquals("1", getHeader("Impo-Group-Chat"))
        return this
    }
    private fun RecordedRequest.fields(): JsonObject = ProtocolJson.parseToJsonElement(body.readUtf8()).jsonObject

    @Test fun syncChangesAndStoredRowsCarryTheSameGame() {
        val change = buildJsonObject {
            put("ownerId", "group-1"); put("conversationId", "chat")
            put("messages", JsonArray(listOf(row(listOf(score)), row(listOf(invite), "id" to UUID.randomUUID().toString()))))
            put("activeSubmissions", JsonArray(emptyList())); put("deleted", JsonArray(emptyList()))
        }
        val sync = ProtocolJson.decodeFromString<SpaceChanges>(change.toString())
        val games = sync.messages.map { MiniGameMessage.of(read(it)) }
        assertEquals(listOf(orbit, five), games)
        for ((raw, expected) in sync.messages.zip(games)) {
            val stored = ProtocolJson.decodeFromString<ConversationMessage>(ProtocolJson.encodeToString(read(raw)))
            assertEquals(expected, MiniGameMessage.of(stored))
            assertNull(MiniGameMessage.of(stored.copy(body = "unavailable")))
        }
    }

    @Test fun forwardingScoresAndFinalResultsKeepsTheMessageIdWithoutTheRoom() {
        val result = invite.edited("kind" to "result", "scores" to listOf(1, 0))
        val replay = result.edited("kind" to "replay").without("round")
        assertEquals(MiniGameMessage.NeedsUpdate, game(row(listOf(replay.edited("version" to 2)))))
        assertEquals(MiniGameMessage.Result, game(row(listOf(result))))
        assertEquals(MiniGameLink.Kind.Replay, game(row(listOf(replay)))?.link?.kind)
        for (valid in listOf(score, result, replay)) assertEquals(true, game(row(listOf(valid)))?.canForwardResult)
        for (invalid in listOf(invite, result.edited("scores" to listOf(1, 1)), replay.edited("round" to round))) {
            assertEquals(false, game(row(listOf(invalid)))?.canForwardResult)
        }
        val ordinary = ForwardRules.Item("a", ForwardRules.Kind.Message, "Before", "Bob", placed = true)
        val forwarded = ForwardRules.Item(source, ForwardRules.Kind.GameResult, "A score", "Bob", placed = true)
        val sent = ForwardRules.outgoing(listOf(ordinary, forwarded), "Batch")
        assertEquals("forward-batch-1", sent.last().clientMessageId)
        assertEquals(source, sent.last().gameMessageId)
        assertEquals("", sent.last().text)
        assertEquals("A score", ForwardRules.quote(listOf(forwarded)) { _, words -> words })
    }

    @Test fun futureGamesShowTheUpdateNoticeAndKeepTheirSentence() {
        val future = score.edited("version" to 2)
        val notice = read(row(listOf(future)))
        assertEquals(MiniGameMessage.NeedsUpdate, MiniGameMessage.of(notice))
        assertNull(MiniGameMessage.of(notice)?.link)
        assertEquals("Game night", notice.text)
        assertEquals(orbit, game(row(listOf(score))))
        assertNull(game(row(emptyList())))
        for (edit in listOf(arrayOf("kind" to "challenge"), arrayOf("game" to "squares", "kind" to "invite"))) {
            assertEquals(edit.toList().toString(), MiniGameMessage.NeedsUpdate, game(row(listOf(invite.edited(*edit)))))
        }
        for (edit in listOf("kind" to "result", "score" to -1, "game" to "../bad", "version" to 1.5, "kind" to "")) {
            assertEquals("$edit", MiniGameMessage.Text, game(row(listOf(score.edited(edit)))))
        }
        assertEquals(MiniGameMessage.Text, game(row(listOf(score, future))))
        for (edit in listOf("body" to "unavailable", "role" to "assistant", "id" to "local", "addressedTo" to "agent")) {
            assertNull("$edit", game(row(listOf(future), edit)))
        }
    }

    @Test fun unrecognizedGamePartsStayReadableWithoutAnAction() {
        val invalid = listOf("version" to 2, "kind" to "result", "kind" to "invite", "game" to "five", "game" to "bad/path",
            "score" to -1, "score" to true, "score" to 1.5, "score" to 1_000_000_000, "url" to "https://example.org")
        for (edit in invalid) {
            val message = read(row(listOf(score.edited(edit))))
            assertNull("$edit", MiniGameMessage.of(message)?.link)
            assertEquals("$edit", if (edit.first == "version") MiniGameMessage.NeedsUpdate else MiniGameMessage.Text, MiniGameMessage.of(message))
            assertEquals("Game night", message.text)
        }
        val rows = listOf(row(emptyList()), row(listOf(score, invite)), row(listOf(score), "role" to "assistant"),
            row(listOf(score), "id" to "local-1"), row(listOf(score), "status" to "streaming"),
            row(listOf(score), "addressedTo" to "agent"), row(listOf(score), "body" to "unavailable"),
            row(listOf(invite.edited("round" to "no"))))
        for (message in rows) assertNull("$message", game(message)?.link)
        assertEquals(MiniGameMessage.Text, game(row(listOf(score, invite))))
        assertEquals(MiniGameMessage.Text, game(row(listOf(invite.edited("round" to "no")))))
    }

    @Test fun gamePartsFollowTheIosReader() {
        val sketch = MiniGameMessage.Play(MiniGameLink(1, "sketch", MiniGameLink.Kind.Invite))
        assertNull(MiniGameMessage.of(emptyList()))
        assertNull(MiniGameMessage.of(listOf(buildJsonObject { put("type", "text"); put("text", "Game night") })))
        assertNull(MiniGameMessage.of(listOf(buildJsonObject { put("type", 1); put("data", score) })))
        assertEquals(orbit, MiniGameMessage.of(listOf(gamePart(score), buildJsonObject { put("type", "text") })))
        assertEquals(MiniGameMessage.Text, MiniGameMessage.of(listOf(gamePart(JsonPrimitive("orbit")))))
        assertEquals(MiniGameMessage.Text, MiniGameMessage.of(listOf(buildJsonObject { put("type", MiniGameMessage.PART) })))
        assertEquals(MiniGameMessage.Text, MiniGameMessage.of(listOf(gamePart(score), gamePart(score))))
        val icon = "🎮"
        val cases = listOf(
            score.edited("score" to 5.0) to orbit,
            score.edited("score" to 999_999_999) to orbit,
            score.edited("title" to "a".repeat(60)) to orbit,
            score.edited("title" to icon.repeat(30)) to orbit,
            score.edited("title" to "a".repeat(61)) to MiniGameMessage.Text,
            score.edited("title" to icon.repeat(30) + "a") to MiniGameMessage.Text,
            score.edited("title" to "") to MiniGameMessage.Text,
            score.edited("title" to 1) to MiniGameMessage.Text,
            score.without("title") to MiniGameMessage.Text,
            score.edited("version" to 1.0) to orbit,
            score.edited("version" to 0) to MiniGameMessage.Text,
            score.edited("version" to -1) to MiniGameMessage.Text,
            score.edited("version" to "1") to MiniGameMessage.Text,
            score.without("version") to MiniGameMessage.Text,
            score.edited("version" to 2, "game" to "Bad") to MiniGameMessage.Text,
            score.edited("version" to 2, "kind" to "result") to MiniGameMessage.Text,
            score.edited("version" to 2, "kind" to "challenge") to MiniGameMessage.NeedsUpdate,
            score.edited("kind" to " ") to MiniGameMessage.Text,
            score.edited("kind" to "Score") to MiniGameMessage.NeedsUpdate,
            score.edited("game" to "sketch") to MiniGameMessage.Text,
            invite to five,
            invite.edited("game" to "sketch") to sketch,
            invite.edited("round" to round.uppercase()) to five,
            invite.edited("round" to "no") to MiniGameMessage.Text,
            invite.without("round") to MiniGameMessage.Text,
            invite.edited("title" to "Five") to MiniGameMessage.Text,
            invite.edited("game" to "orbit") to MiniGameMessage.NeedsUpdate,
            invite.edited("version" to 2) to MiniGameMessage.NeedsUpdate,
        )
        for ((data, expected) in cases) assertEquals("$data", expected, MiniGameMessage.of(listOf(gamePart(data))))
    }

    @Test fun onlyAPlainCompletedMemberMessageOffersAGame() {
        assertEquals(five, game(row(listOf(invite))))
        assertEquals(five, game(row(listOf(invite), "id" to source.uppercase())))
        val gadget = buildJsonObject { put("type", "data-impo-gadget"); put("data", buildJsonObject { put("origin", "voice") }) }
        val file = buildJsonObject {
            put("type", "data-instant-file")
            put("data", buildJsonObject { put("schemaVersion", 1); put("fileId", "f1"); put("name", "board.png"); put("mediaType", "image/png"); put("sizeBytes", 10) })
        }
        for (extra in listOf(gadget, file)) {
            assertNull("$extra", game(row(listOf(invite), "parts" to JsonArray(listOf(gamePart(invite), extra)))))
        }
        for (edit in listOf("text" to "", "sticker" to "wave", "status" to "failed", "role" to "system")) {
            assertNull("$edit", game(row(listOf(invite), edit)))
        }
    }

    @Test fun gameIdsAreCatalogIds() {
        for (id in listOf("orbit", "a", "five", "a-1", "game-2048", "a" + "b".repeat(39))) assertTrue(id, MiniGameLink.validId(id))
        for (id in listOf("", "1orbit", "-orbit", "Orbit", "orbit_2", "bad/path", "../bad", "orbit ", "örbit", "a".repeat(41))) {
            assertFalse(id, MiniGameLink.validId(id))
        }
        val link = MiniGameLink(1, "five", MiniGameLink.Kind.Invite)
        assertEquals(link, MiniGameMessage.Play(link).link)
        assertNull(MiniGameMessage.NeedsUpdate.link)
        assertNull(MiniGameMessage.Text.link)
    }

    @Test fun roomCommandsAreCheckedBeforeAnyRequest() {
        val actions = listOf("join", "watch", "place", "stroke", "undo", "finish", "guess", "restart")
        assertEquals(actions.toSet(), MiniGameRoomCommand.ACTIONS)
        for (action in actions) {
            assertEquals(MiniGameRoomCommand(action, 3, 7, listOf(0, 4095)), MiniGameRoomCommand.of(input(action, 3, 7, listOf(0, 4095))))
        }
        assertEquals(MiniGameRoomCommand("place", 0, 0, emptyList()), MiniGameRoomCommand.of(input("place", 0, 0)))
        assertEquals(MiniGameRoomCommand("place", Int.MAX_VALUE, 2, listOf(9)), MiniGameRoomCommand.of(input("place", Int.MAX_VALUE, 2.0, listOf(9.0))))
        assertEquals(256, MiniGameRoomCommand.of(input("stroke", data = List(256) { it }))?.data?.size)
        val refused = listOf(
            input("leave"), input("Place"), input(""), input(1), input(null), input("place").without("action"),
            input("place", revision = -1), input("place", revision = 1.5), input("place", revision = "1"), input("place", revision = null),
            input("place").without("revision"),
            input("place", cursor = -1), input("place", cursor = 1.5), input("place", cursor = "0"), input("place", cursor = null),
            input("place").without("cursor"),
            input("place", data = listOf(4096)), input("place", data = listOf(-1)), input("place", data = listOf("1")),
            input("place", data = listOf(1.5)), input("place", data = listOf(null)), input("place", data = listOf(listOf(1))),
            input("place", data = "[]"), input("place", data = null), input("place", data = buildJsonObject {}),
            input("place").without("data"), input("stroke", data = List(257) { 0 }),
        )
        for (command in refused) assertNull("$command", MiniGameRoomCommand.of(command))
    }

    @Test fun refusedRoomCommandsEndAsTheIosStageDoes() {
        val endings = mapOf(
            (401 to true) to MiniGameRoomEnd.Failed, (403 to true) to MiniGameRoomEnd.Failed, (404 to true) to MiniGameRoomEnd.Failed,
            (409 to true) to MiniGameRoomEnd.Failed, (410 to true) to MiniGameRoomEnd.Ended,
            (401 to false) to MiniGameRoomEnd.Revoked, (403 to false) to MiniGameRoomEnd.Revoked, (404 to false) to MiniGameRoomEnd.Revoked,
            (409 to false) to MiniGameRoomEnd.Failed, (410 to false) to MiniGameRoomEnd.Revoked,
        )
        for ((case, ending) in endings) assertEquals("$case", ending, MiniGameRoomEnd.of(case.first, case.second))
        for (status in listOf(200, 400, 408, 422, 429, 500, 503)) {
            for (invited in listOf(true, false)) assertNull("$status $invited", MiniGameRoomEnd.of(status, invited))
        }
    }

    @Test fun roomSessionAnswersEachTurnOnceAndRetriesWhatItCannotSend() {
        val room = FakeRoom()
        val ends = mutableListOf<Pair<MiniGameRoomEnd, String>>()
        val session = MiniGameRoomSession(scope(), scope(), false, { room.send(it) }) { ending, message -> ends += ending to message }
        assertEquals(retry, session.ask(input("leave")))
        assertEquals(retry, session.ask(input("place", data = listOf(4096))))
        assertEquals(retry, session.ask(input("place", revision = -1)))
        assertTrue(room.sent.isEmpty())
        val placed = session.ask(input("place", 3, 1, listOf(12)))
        assertEquals(listOf(MiniGameRoomCommand("place", 3, 1, listOf(12))), room.sent)
        assertTrue(placed.isEmpty())
        room.answers[0].complete(view)
        assertEquals(listOf<JsonElement>(view), placed)
        val offline = session.ask(input("watch"))
        room.answers[1].completeExceptionally(IOException("offline"))
        assertEquals(retry, offline)
        for (status in listOf(400, 429, 500)) {
            val busy = session.ask(input("watch"))
            room.answers.last().completeExceptionally(ApiException(status, "busy", "Busy"))
            assertEquals("$status", retry, busy)
        }
        assertFalse(session.stopped)
        assertTrue(ends.isEmpty())
        assertEquals(buildJsonObject { put("status", "retry") }, MiniGameRoomSession.RETRY)
    }

    @Test fun atMostFourRoomRequestsRunAtOnce() {
        val room = FakeRoom()
        val session = MiniGameRoomSession(scope(), scope(), false, { room.send(it) }) { _, _ -> }
        assertEquals(4, MiniGameRoomSession.MAX_REQUESTS)
        val waiting = List(4) { session.ask(input("place", revision = it)) }
        assertEquals(listOf(0, 1, 2, 3), room.sent.map { it.revision })
        assertEquals(retry, session.ask(input("place", revision = 4)))
        assertEquals(4, room.sent.size)
        room.answers[2].complete(view)
        assertEquals(listOf<JsonElement>(view), waiting[2])
        val next = session.ask(input("place", revision = 5))
        assertEquals(listOf(0, 1, 2, 3, 5), room.sent.map { it.revision })
        assertEquals(retry, session.ask(input("place", revision = 6)))
        assertEquals(5, room.sent.size)
        assertTrue(next.isEmpty())
        assertTrue(waiting.filterIndexed { index, _ -> index != 2 }.all { it.isEmpty() })
    }

    @Test fun aRefusalStopsTheSessionAndEndsItOnce() {
        val cases = listOf(Triple(410, true, MiniGameRoomEnd.Ended), Triple(409, false, MiniGameRoomEnd.Failed), Triple(403, false, MiniGameRoomEnd.Revoked))
        for ((status, invited, ending) in cases) {
            val room = FakeRoom()
            val ends = mutableListOf<Pair<MiniGameRoomEnd, String>>()
            val session = MiniGameRoomSession(scope(), scope(), invited, { room.send(it) }) { e, message -> ends += e to message }
            val watching = session.ask(input("watch"))
            val placing = session.ask(input("place"))
            room.answers[1].completeExceptionally(ApiException(status, "refused", "Not now"))
            assertEquals("$status $invited", listOf(ending to "Not now"), ends)
            assertTrue(session.stopped)
            room.answers[0].complete(view)
            assertTrue(watching.isEmpty())
            assertTrue(placing.isEmpty())
            assertEquals(listOf("watch", "place"), room.actions)
        }
        val room = FakeRoom(holds = true)
        val ends = mutableListOf<Pair<MiniGameRoomEnd, String>>()
        val session = MiniGameRoomSession(scope(), scope(), true, { room.send(it) }) { e, message -> ends += e to message }
        val joining = session.ask(input("join"))
        val placing = session.ask(input("place"))
        room.answers[0].completeExceptionally(ApiException(409, "room_full", "The room is full."))
        room.answers[1].completeExceptionally(ApiException(410, "invitation_ended", "The game has ended."))
        assertEquals(listOf(MiniGameRoomEnd.Failed to "The room is full."), ends)
        assertTrue(joining.isEmpty())
        assertTrue(placing.isEmpty())
        assertEquals(listOf("join", "place", "leave"), room.actions)
    }

    @Test fun stopAfterAJoinGivesUpTheSeatOnceOnTheBackgroundScope() {
        val room = FakeRoom()
        val background = scope()
        val session = MiniGameRoomSession(scope(), background, false, { room.send(it) }) { _, _ -> }
        val joined = session.ask(input("join"))
        room.answers[0].complete(view)
        assertEquals(listOf<JsonElement>(view), joined)
        val placing = session.ask(input("place"))
        session.stop()
        session.stop()
        assertTrue(session.stopped)
        assertTrue(placing.isEmpty())
        assertEquals(listOf("join", "place", "leave"), room.actions)
        assertEquals(MiniGameRoomCommand("leave", 0, 0, emptyList()), room.sent.last())
        val leaving = background.coroutineContext.job.children.single()
        assertEquals(listOf<JsonElement>(MiniGameRoomSession.CLOSED), session.ask(input("place")))
        assertEquals(3, room.sent.size)
        room.answers[2].completeExceptionally(IOException("offline"))
        assertTrue(leaving.isCompleted)
        assertFalse(leaving.isCancelled)

        val closed = FakeRoom()
        val presentation = scope()
        val invited = MiniGameRoomSession(presentation, scope(), true, { closed.send(it) }) { _, _ -> }
        val waiting = invited.ask(input("join"))
        presentation.cancel()
        invited.stop()
        assertTrue(waiting.isEmpty())
        assertEquals(listOf("join", "leave"), closed.actions)
    }

    @Test fun withoutAJoinStopSendsNoLeave() {
        val room = FakeRoom()
        val background = scope()
        val session = MiniGameRoomSession(scope(), background, false, { room.send(it) }) { _, _ -> }
        val watching = session.ask(input("watch"))
        session.stop()
        assertTrue(watching.isEmpty())
        assertEquals(1, session.ask(input("join")).size)
        session.stop()
        assertEquals(listOf("watch"), room.actions)
        assertEquals(0, background.coroutineContext.job.children.count())
    }

    @Test fun aStoppedSessionNeverReplies() {
        val room = FakeRoom(holds = true)
        val ends = mutableListOf<Pair<MiniGameRoomEnd, String>>()
        val session = MiniGameRoomSession(scope(), scope(), true, { room.send(it) }) { e, message -> ends += e to message }
        val turns = listOf(session.ask(input("place")), session.ask(input("watch")), session.ask(input("guess")))
        session.stop()
        room.answers[0].complete(view)
        room.answers[1].completeExceptionally(IOException("offline"))
        room.answers[2].completeExceptionally(ApiException(410, "invitation_ended", "The game has ended."))
        assertTrue(turns.all { it.isEmpty() })
        assertTrue(ends.isEmpty())
        assertEquals(listOf("place", "watch", "guess"), room.actions)
    }

    @Test fun gameLinksBecomeCardsWhereverTheModelPutsThem() {
        val mine = "u-000000000000000000a1"
        val link = "[Star Hop](ai.impo://game/$mine/1)"
        val card = FamilyReplyPiece.Game("Star Hop", mine, 1)
        assertEquals(listOf(FamilyReplyPiece.Text("Here is Star Hop:"), card, FamilyReplyPiece.Text("Have fun.")), familyReplyPieces("Here is Star Hop:\n\n$link\n\nHave fun."))
        assertEquals("a bullet and emphasis are only the card; the same link shows one card", listOf(card), familyReplyPieces("- $link\n\n**$link** 🎮\n* _${link}_"))
        assertEquals("a link in a sentence keeps its label and the card follows the line",
            listOf(FamilyReplyPiece.Text("做好了：Star Hop，试试看？"), card), familyReplyPieces("做好了：$link，试试看？"))
        val second = "[Star Hop 2](ai.impo://game/$mine/2)"
        assertEquals("another version is another card",
            listOf(FamilyReplyPiece.Text("Try Star Hop or Star Hop 2."), card, FamilyReplyPiece.Game("Star Hop 2", mine, 2)), familyReplyPieces("Try $link or $second."))
        assertEquals("a system game link is a card too", listOf(FamilyReplyPiece.Game("Orbit", "orbit", 12)), familyReplyPieces("[Orbit](ai.impo://game/orbit/12)"))
        assertEquals("a code block stays text", listOf(FamilyReplyPiece.Text("```\n$link\n```")), familyReplyPieces("```\n$link\n```"))
        val made = "made/0123456789abcdef01234567"
        assertEquals("a sticker and a game in one sentence both follow it",
            listOf(FamilyReplyPiece.Text("Boba cat cheers for Star Hop!"), FamilyReplyPiece.Sticker("Boba cat", made), card),
            familyReplyPieces("[Boba cat](ai.impo://sticker/$made) cheers for $link!"))
        for (address in listOf("ai.impo://game/$mine", "ai.impo://game/$mine/0", "ai.impo://game/$mine/01", "ai.impo://game/$mine/1000000", "ai.impo://game/Orbit/1",
            "ai.impo://game/${"a".repeat(41)}/1", "ai.impo://game/$mine/1/extra", "ai.impo://game/$mine/1?x=1", "ai.impo://games/$mine/1", "https://impo.ai/game/$mine/1")) {
            val text = "[Star Hop]($address)"
            assertEquals(address, listOf(FamilyReplyPiece.Text(text)), familyReplyPieces(text))
        }
        assertNull(gameLinks("No link here."))
        assertEquals(null to listOf(MiniGameReplyLink("Star Hop", mine, 999_999)), gameLinks("> [Star Hop](ai.impo://game/$mine/999999)"))
    }

    @Test fun toymixNegotiatesPlayerForPlayAndSharedMessages(): Unit = runBlocking {
        MockWebServer().use { server ->
            val client = groupClient(server)
            val library = client.miniGameSource(runtime = IMPO_GAME_HOST)
            val entry = """{"id":"orbit","creator":"system","version":2,"latestVersion":2,"genre":"aim","minPlayers":1,"maxPlayers":1,
                "minRuntime":7,"packRuntime":1,"copy":{"en":["Orbit","Tap."]},"icon":null,"sha256":"${"a".repeat(64)}","bytes":43897}"""
            server.enqueue(MockResponse().setBody("""{"game":$entry,"url":"https://packs.example/game.pack"}"""))
            assertEquals(MiniGameRuntime.Legacy, library.play("orbit", 2).game.runtime)
            assertEquals("2.4", server.takeRequest().getHeader("X-Toymix-SDK"))
            val future = entry.replace("\"minRuntime\":7", "\"minRuntime\":12")
            server.enqueue(MockResponse().setBody("""{"link":{"game":"orbit","kind":"score","version":1},"game":$future,"updateRequired":true}"""))
            assertNull(client.miniGameMessagePack(MiniGameLink(1, "orbit", MiniGameLink.Kind.Score), source, IMPO_GAME_HOST))
            server.takeRequest().let {
                assertEquals("2.4", it.getHeader("X-Toymix-SDK"))
                assertEquals("group-1", it.getHeader(OWNER_HEADER))
            }
        }
    }

    @Test fun playAsksTheAccountsApiWithoutAnOwner(): Unit = runBlocking {
        MockWebServer().use { server ->
            val mine = "u-000000000000000000a1"
            val entry = """{"id":"$mine","creator":"user","version":2,"latestVersion":2,"genre":"aim","minPlayers":1,"maxPlayers":1,"minRuntime":1,
                "copy":{"en":["Star Hop","Tap the star before it moves."]},"icon":null,"sha256":"${"a".repeat(64)}","bytes":43897,"updatedAt":"2026-12-15T08:00:00.000Z"}"""
            for (client in listOf(groupClient(server), personalClient(server))) {
                for (version in listOf(null, 2)) {
                    server.enqueue(MockResponse().setBody("""{"game":$entry,"url":"https://packs.example/a.pack","expiresAt":"2026-12-15T08:10:00.000Z"}"""))
                    val ticket = client.playMiniGame(mine, version)
                    assertEquals("https://packs.example/a.pack" to 43897, ticket.url to ticket.game.bytes)
                    val request = server.takeRequest()
                    assertEquals("POST" to "/api/v1/mini-games/games/$mine/play", request.method to request.path)
                    assertNull(request.getHeader(OWNER_HEADER))
                    assertEquals(buildJsonObject { if (version != null) put("version", version) }, request.fields())
                }
                server.enqueue(MockResponse().setBody("""{"game":$entry,"url":"https://packs.example/a.pack","expiresAt":"2026-12-15T08:10:00.000Z"}"""))
                try { client.playMiniGame(mine, 1); fail("a ticket for another version is refused") } catch (error: MiniGameCatalogException) { assertEquals(MiniGameFailure.InvalidCatalog, error.failure) }
                server.takeRequest()
                server.enqueue(MockResponse().setResponseCode(404).setBody("""{"error":{"code":"mini_game_unavailable","message":"This game is unavailable.","retryable":false}}"""))
                try { client.playMiniGame(mine); fail("a game that was turned off is unavailable") } catch (error: ApiException) { assertEquals(404 to "mini_game_unavailable", error.statusCode to error.code) }
                server.takeRequest()
                server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.DISCONNECT_AFTER_REQUEST))
                server.enqueue(MockResponse().setBody("""{"game":$entry,"url":"https://packs.example/a.pack","expiresAt":"2026-12-15T08:10:00.000Z"}"""))
                assertEquals("a ticket is a read: it recovers a kept connection the server closed", 2, client.playMiniGame(mine).game.version)
                repeat(2) { assertEquals("/api/v1/mini-games/games/$mine/play", server.takeRequest().path) }
            }
            val before = server.requestCount
            for (call in listOf<suspend () -> Any>({ personalClient(server).playMiniGame("Bad id") },
                { personalClient(server).playMiniGame(mine, 0) }, { personalClient(server).playMiniGame(mine, 1_000_000) })) {
                try { call(); fail("refused before any request") } catch (_: IllegalArgumentException) {}
            }
            assertEquals(before, server.requestCount)
        }
    }

    @Test fun groupGamePackageAndTableUseTheSelectedMessage(): Unit = runBlocking {
        MockWebServer().use { server ->
            val client = groupClient(server)
            val link = MiniGameLink(1, "xiangqi", MiniGameLink.Kind.Score)
            server.enqueue(MockResponse().setBody("""{"link":{"game":"chess","kind":"score","version":1}}"""))
            assertTrue(runCatching { client.miniGameMessagePack(link, source) }.exceptionOrNull() is ProtocolException)
            assertEquals(buildJsonObject { put("version", 1); put("messageId", source) },
                server.takeRequest().fromGroup("POST", "/api/v1/mini-games/message-pack").fields())
            server.enqueue(MockResponse().setBody("""{"status":"ok"}"""))
            client.miniGameAgent(link.game, source)
            assertEquals(buildJsonObject { put("version", 1); put("game", link.game); put("source", source) },
                server.takeRequest().fromGroup("POST", "/api/v1/mini-games/agent").also {
                    assertEquals("2.4", it.getHeader("X-Toymix-SDK"))
                }.fields())
            assertTrue(runCatching { personalClient(server).miniGameAgent(link.game, source) }.exceptionOrNull() is IllegalArgumentException)
            assertTrue(runCatching { personalClient(server).miniGameMessagePack(link, source) }.exceptionOrNull() is IllegalArgumentException)
        }
    }

    @Test fun groupRequestsCarryOnlyTheExpectedReference(): Unit = runBlocking {
        MockWebServer().use { server ->
            val client = groupClient(server)
            val link = requireNotNull(game(row(listOf(score)))?.link)
            server.enqueue(MockResponse().setBody("""{"game":"orbit","kind":"score","version":1}"""))
            client.openMiniGame(link, source)
            assertEquals(buildJsonObject { put("version", 1); put("messageId", source) },
                server.takeRequest().fromGroup("POST", "/api/v1/mini-games/open").fields())
            for (origin in listOf(null, source)) {
                server.enqueue(MockResponse().setBody("""{"messageId":"receipt","text":"Shared","sequence":1}"""))
                val clientMessageId = UUID.randomUUID().toString()
                assertEquals("receipt", client.shareMiniGame("orbit", "Orbit", 5, clientMessageId, origin))
                val expected = buildJsonObject {
                    put("version", 1); put("game", "orbit"); put("score", 5); put("clientMessageId", clientMessageId)
                    if (origin != null) put("source", origin) else put("title", "Orbit")
                }
                assertEquals(expected, server.takeRequest().fromGroup("POST", "/api/v1/mini-games/share").fields())
            }
            for (action in listOf("join", "watch", "place", "leave")) {
                server.enqueue(MockResponse().setBody("""{"status":"ok"}"""))
                val device = UUID.randomUUID()
                val presentation = UUID.randomUUID()
                val answer = client.miniGameRoom("five", device, presentation, MiniGameRoomCommand(action, 1, 2, emptyList()), source = source)
                assertEquals(buildJsonObject { put("status", "ok") }, answer)
                val expected = buildJsonObject {
                    put("game", "five"); put("device", device.toString()); put("session", presentation.toString()); put("action", action)
                    put("revision", 1); put("cursor", 2); put("data", JsonArray(emptyList())); put("chatVersion", 1); put("source", source)
                }
                assertEquals(action, expected, server.takeRequest().fromGroup("POST", "/api/v1/mini-games/room").fields())
            }
            val device = UUID.randomUUID()
            val presentation = UUID.randomUUID()
            server.enqueue(MockResponse().setBody("""{"status":"ok"}"""))
            client.miniGameRoom("sketch", device, presentation, MiniGameRoomCommand("join", 0, 0, emptyList()), share = true)
            val joined = server.takeRequest().fromGroup("POST", "/api/v1/mini-games/room").fields()
            assertEquals(JsonPrimitive(1), joined["chatVersion"])
            assertNull(joined["source"])
            server.enqueue(MockResponse().setBody("""{"status":"ok"}"""))
            client.miniGameRoom("sketch", device, presentation, MiniGameRoomCommand("watch", 0, 0, listOf(0, 4095)))
            assertEquals(buildJsonObject {
                put("game", "sketch"); put("device", device.toString()); put("session", presentation.toString()); put("action", "watch")
                put("revision", 0); put("cursor", 0); put("data", JsonArray(listOf(JsonPrimitive(0), JsonPrimitive(4095))))
            }, server.takeRequest().fromGroup("POST", "/api/v1/mini-games/room").fields())

            server.enqueue(MockResponse().setBody("""{"game":"orbit","kind":"score","version":1}"""))
            val wrong = requireNotNull(game(row(listOf(invite)))?.link)
            assertTrue(runCatching { client.openMiniGame(wrong, source) }.exceptionOrNull() is ProtocolException)
            server.takeRequest()
            val count = server.requestCount
            assertTrue(runCatching { personalClient(server).openMiniGame(link, source) }.exceptionOrNull() is IllegalArgumentException)
            assertEquals(count, server.requestCount)
        }
    }

    @Test fun openAcceptsOnlyTheSameGameFromTheServer(): Unit = runBlocking {
        MockWebServer().use { server ->
            val client = groupClient(server)
            val link = MiniGameLink(1, "orbit", MiniGameLink.Kind.Score)
            val answers = listOf("""{"game":"orbit","kind":"score","version":2}""", """{"game":"orbit","kind":"invite","version":1}""",
                """{"game":"comet","kind":"score","version":1}""", """{"game":"orbit","version":1}""", """{"game":"orbit","kind":"score"}""", "[]")
            for (answer in answers) {
                server.enqueue(MockResponse().setBody(answer))
                assertTrue(answer, runCatching { client.openMiniGame(link, source) }.exceptionOrNull() is ProtocolException)
                server.takeRequest()
            }
            server.enqueue(MockResponse().setBody("""{"version":1,"kind":"invite","game":"sketch","round":"$round"}"""))
            client.openMiniGame(MiniGameLink(1, "sketch", MiniGameLink.Kind.Invite), source.uppercase())
            assertEquals(buildJsonObject { put("version", 1); put("messageId", source.uppercase()) },
                server.takeRequest().fromGroup("POST", "/api/v1/mini-games/open").fields())
        }
    }

    @Test fun toymixLinkAsksForOneCardWithOnlyItsId(): Unit = runBlocking {
        MockWebServer().use { server ->
            val mine = "u-000000000000000000a1"
            fun answer(id: String, app: String = "impo", url: String = "https://toymix.app/play/$id", title: String = "Orbit") =
                """{"version":1,"id":"$id","status":"available","card":{"revision":"r1","creator":"system","title":"$title","hint":"Tap.","icon":null},
                    "open":{"app":"$app","url":"$url"},"cache":{"fresh":300,"keep":86400}}"""
            val client = groupClient(server)
            server.enqueue(MockResponse().setBody(answer("orbit")))
            val official = client.resolveToymix("orbit")
            assertEquals(ToymixCard("orbit", "Orbit", null, true, "https://toymix.app/play/orbit"), official.card)
            assertEquals(300L to 86_400L, official.fresh to official.keep)
            server.takeRequest().let { request ->
                assertEquals("POST" to "/api/v1/mini-games/resolve", request.method to request.path)
                assertNull(request.getHeader(OWNER_HEADER))
                assertEquals("2.4", request.getHeader("X-Toymix-SDK"))
                assertEquals(buildJsonObject { put("version", 1); put("id", "orbit") }, request.fields())
            }
            server.enqueue(MockResponse().setBody(answer(mine)))
            assertFalse("a person's work opens in Toymix", client.resolveToymix(mine).card!!.opensInImpo)
            server.enqueue(MockResponse().setBody(answer("orbit", app = "later")))
            assertFalse(client.resolveToymix("orbit").card!!.opensInImpo)
            server.enqueue(MockResponse().setBody("""{"version":1,"id":"orbit","status":"unavailable","cache":{"fresh":60,"keep":0}}"""))
            assertEquals(ToymixAnswer(null, 60, 0), client.resolveToymix("orbit"))
            for (body in listOf(answer("snake"), answer("orbit", url = "https://toymix.app/play/snake"), answer("orbit", url = "https://example.org/play/orbit"),
                answer("orbit", title = ""), "{}", "[]")) {
                server.enqueue(MockResponse().setBody(body))
                assertTrue(body, runCatching { client.resolveToymix("orbit") }.exceptionOrNull() is ProtocolException)
            }
            val before = server.requestCount
            for (id in listOf("u-other", "Orbit", "../orbit")) assertTrue(runCatching { client.resolveToymix(id) }.exceptionOrNull() is IllegalArgumentException)
            assertEquals(before, server.requestCount)
        }
    }

    @Test fun invalidGameRequestsFailBeforeAnyRequest(): Unit = runBlocking {
        MockWebServer().use { server ->
            val client = groupClient(server)
            val personal = personalClient(server)
            val link = MiniGameLink(1, "orbit", MiniGameLink.Kind.Score)
            val id = UUID.randomUUID().toString()
            val device = UUID.randomUUID()
            val presentation = UUID.randomUUID()
            val place = MiniGameRoomCommand("place", 1, 0, listOf(0, 4095))
            val icon = "🎮"
            val refused = listOf<suspend () -> Unit>(
                { personal.openMiniGame(link, source) },
                { client.openMiniGame(link, "local") },
                { client.openMiniGame(link.copy(version = 2), source) },
                { personal.shareMiniGame("orbit", "Orbit", 5, id) },
                { client.shareMiniGame("five", "Five", 5, id) },
                { client.shareMiniGame("sketch", "Sketch", 5, id) },
                { client.shareMiniGame("Orbit", "Orbit", 5, id) },
                { client.shareMiniGame("orbit", "Orbit", -1, id) },
                { client.shareMiniGame("orbit", "Orbit", 1_000_000_000, id) },
                { client.shareMiniGame("orbit", "Orbit", 5, "local") },
                { client.shareMiniGame("orbit", "", 5, id) },
                { client.shareMiniGame("orbit", "a".repeat(61), 5, id) },
                { client.shareMiniGame("orbit", icon.repeat(30) + "a", 5, id) },
                { client.shareMiniGame("orbit", "Orbit", 5, id, "local") },
                { personal.miniGameRoom("five", device, presentation, place) },
                { client.miniGameRoom("orbit", device, presentation, place) },
                { client.miniGameRoom("five", device, presentation, place.copy(revision = -1)) },
                { client.miniGameRoom("five", device, presentation, place.copy(cursor = -1)) },
                { client.miniGameRoom("five", device, presentation, place.copy(data = List(257) { 0 })) },
                { client.miniGameRoom("five", device, presentation, place.copy(data = listOf(4096))) },
                { client.miniGameRoom("five", device, presentation, place.copy(data = listOf(-1))) },
                { client.miniGameRoom("five", device, presentation, place, source = "local") },
            )
            refused.forEachIndexed { index, request -> assertTrue("$index", runCatching { request() }.exceptionOrNull() is IllegalArgumentException) }
            assertEquals(0, server.requestCount)

            for (title in listOf("a".repeat(60), icon.repeat(30))) {
                server.enqueue(MockResponse().setBody("""{"messageId":"receipt","text":"Shared","sequence":1}"""))
                assertEquals("receipt", client.shareMiniGame("orbit", title, 999_999_999, id))
                assertEquals(JsonPrimitive(title), server.takeRequest().fromGroup("POST", "/api/v1/mini-games/share").fields()["title"])
            }
            server.enqueue(MockResponse().setBody("""{"messageId":"receipt","text":"Shared","sequence":1}"""))
            assertEquals("receipt", client.shareMiniGame("orbit", "", 0, id, source))
            val shared = server.takeRequest().fromGroup("POST", "/api/v1/mini-games/share").fields()
            assertEquals(JsonPrimitive(source), shared["source"])
            assertNull(shared["title"])
            server.enqueue(MockResponse().setBody("""{"status":"ok"}"""))
            client.miniGameRoom("sketch", device, presentation, MiniGameRoomCommand("stroke", Int.MAX_VALUE, 0, List(256) { 4095 }))
            assertEquals(256, (server.takeRequest().fromGroup("POST", "/api/v1/mini-games/room").fields()["data"] as JsonArray).size)
        }
    }

    @Test fun aMomentsCardSharesItsGameWithoutATitle(): Unit = runBlocking {
        MockWebServer().use { server ->
            val client = groupClient(server)
            val moment = MiniGameMoment(source, "0123456789abcdef01234567")
            val id = UUID.randomUUID().toString()
            server.enqueue(MockResponse().setBody("""{"messageId":"receipt","text":"Shared","sequence":1}"""))
            assertEquals("receipt", client.shareMiniGame("orbit", "Orbit", 12, id, moment = moment))
            val expected = buildJsonObject {
                put("version", 1); put("game", "orbit"); put("score", 12); put("clientMessageId", id)
                put("moment", buildJsonObject { put("post", source); put("card", "0123456789abcdef01234567") })
            }
            assertEquals(expected, server.takeRequest().fromGroup("POST", "/api/v1/mini-games/share").fields())
            val refused = listOf<suspend () -> Unit>(
                { personalClient(server).shareMiniGame("orbit", "Orbit", 12, id, moment = moment) },
                { client.shareMiniGame("orbit", "Orbit", 12, id, source, moment) },
                { client.shareMiniGame("orbit", "Orbit", 12, id, moment = moment.copy(post = "local")) },
                { client.shareMiniGame("orbit", "Orbit", 12, id, moment = moment.copy(card = "CARD")) },
                { client.shareMiniGame("five", "Five", 1, id, moment = moment) },
            )
            refused.forEachIndexed { index, request -> assertTrue("$index", runCatching { request() }.exceptionOrNull() is IllegalArgumentException) }
            assertEquals(1, server.requestCount)
        }
    }

    @Test fun roomRefusalsKeepTheStatusAndMessageForTheEnding(): Unit = runBlocking {
        MockWebServer().use { server ->
            val client = groupClient(server)
            for ((status, ending) in listOf(410 to MiniGameRoomEnd.Ended, 409 to MiniGameRoomEnd.Failed)) {
                server.enqueue(MockResponse().setResponseCode(status).setBody("""{"error":{"code":"room_closed","message":"This game has ended."}}"""))
                val join = MiniGameRoomCommand("join", 0, 0, emptyList())
                val error = runCatching { client.miniGameRoom("five", UUID.randomUUID(), UUID.randomUUID(), join, source = source) }.exceptionOrNull()
                assertTrue("$status", error is ApiException)
                error as ApiException
                assertEquals(status, error.statusCode)
                assertEquals("This game has ended.", error.message)
                assertEquals(ending, MiniGameRoomEnd.of(error.statusCode, invited = true))
                server.takeRequest().fromGroup("POST", "/api/v1/mini-games/room")
            }
        }
    }
}

private class FakeRoom(private val holds: Boolean = false) {
    val sent = mutableListOf<MiniGameRoomCommand>()
    val answers = mutableListOf<CompletableDeferred<JsonElement>>()
    val actions: List<String> get() = sent.map { it.action }

    suspend fun send(command: MiniGameRoomCommand): JsonElement {
        val answer = CompletableDeferred<JsonElement>()
        sent += command
        answers += answer
        return if (holds) withContext(NonCancellable) { answer.await() } else answer.await()
    }
}

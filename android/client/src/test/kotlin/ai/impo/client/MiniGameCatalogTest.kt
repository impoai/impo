package ai.impo.client

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okio.Buffer
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import java.util.Base64
import java.util.Locale

class MiniGameCatalogTest {
    @get:Rule val temporary = TemporaryFolder()

    private val mine = "u-000000000000000000a1"

    @Test fun listKeepsSystemAndOwnGamesAndHidesNewerTitles() {
        val answer = list("1".repeat(32), item("coast"), item("five", genre = "room", players = 2), item("later", minRuntime = 2),
            item(mine, creator = "user", version = 2, latest = 3, icon = null))
        val index = MiniGameVerifier.index(answer)
        assertEquals("1".repeat(32), index.etag)
        assertEquals(listOf("coast", "five", mine), index.games.map { it.id })
        assertEquals(setOf("later"), index.newerGameIds)
        assertFalse(index.offline)
        assertTrue(index.games[1].multiplayer)
        assertEquals("Coast title" to "Coast hint", index.games[0].label("ja"))
        assertEquals("海岸" to "点一下", index.games[0].label("zh-Hans"))
        assertEquals("a person's game is not on the shelf", listOf("coast"), index.visible(listOf("solo")).map { it.id })
        assertEquals(listOf("five"), index.visible(listOf("five")).map { it.id })
        val own = index.games[2]
        assertTrue(own.user)
        assertEquals(2 to 3, own.version to own.latestVersion)
        assertNull(own.iconBytes())
        assertFalse(index.games[0].user)
        assertTrue(MiniGameVerifier.index(answer, offline = true).offline)

        assertEquals("1".repeat(32), MiniGameVerifier.unchanged(buildJsonObject { put("etag", "1".repeat(32)); put("unchanged", true) }))
        assertNull(MiniGameVerifier.unchanged(answer))
        assertNull(MiniGameVerifier.unchanged(buildJsonObject { put("etag", "short"); put("unchanged", true) }))
        assertNull(MiniGameVerifier.unchanged(buildJsonObject { put("etag", "1".repeat(32)); put("unchanged", "true") }))
    }

    @Test fun listRejectsEveryMalformedGame() {
        val bad = listOf(
            list(item("Coast")), list(item("coast"), item("coast")), list(item("coast", minRuntime = 0)),
            list(item("coast", genre = "room")), list(item("sketch", genre = "arcade")),
            list(item("five", genre = "room", players = 1)), list(item("coast", players = 2)),
            list(item("coast", genre = "board")), list(item("coast", sha = "AB".repeat(32))),
            list(item("coast", bytes = 0)), list(item("coast", bytes = MiniGameVerifier.PACK_LIMIT + 1)),
            list(item("coast", icon = "")), list(item("coast", icon = "not base64!")),
            list(item("coast", copy = mapOf("ja" to listOf("a", "b")))),
            list(item("coast", copy = mapOf("en" to listOf("a")))),
            list(item("coast", copy = mapOf("en" to listOf("x".repeat(61), "b")))),
            list(item("coast", copy = mapOf("en" to listOf("a", "h".repeat(141))))),
            list(item("coast", copy = mapOf("en" to listOf("", "b")))),
            list(item("coast", copy = mapOf("en" to listOf("a\u0007", "b")))),
            list(item("coast", copy = mapOf("en" to listOf("a‍", "b")))),
            list(item("coast", creator = "user")), list(item(mine)), list(item("u-coast")), list(item("coast", creator = "admin")),
            list(item("u-00000000000000000A1", creator = "user")), list(item(mine, creator = "user", genre = "room", players = 2)),
            list(item("coast", version = 0)), list(item("coast", version = 3, latest = 2)), list(item("coast", version = 1_000_000, latest = 1_000_000)),
            list("short", item("coast")), JsonObject(emptyMap()), buildJsonObject { put("etag", "1".repeat(32)) },
            list(*Array(MiniGameVerifier.LIST_LIMIT + 1) { item("g$it") }),
        )
        for (value in bad) assertFailure(MiniGameFailure.InvalidCatalog) { MiniGameVerifier.index(value) }
        assertEquals(1, MiniGameVerifier.index(list(item("later", minRuntime = 10, genre = "future"))).newerGameIds.size)
    }

    @Test fun ticketNamesTheAskedGameAndVersion() {
        val entry = item(mine, creator = "user", version = 2, latest = 3, icon = null)
        val answer = buildJsonObject { put("game", entry); put("url", "https://packs.example/a.pack"); put("expiresAt", "2026-12-15T08:10:00.000Z") }
        val ticket = MiniGameVerifier.ticket(answer, mine, 2)
        assertEquals("https://packs.example/a.pack", ticket.url)
        assertEquals(2, ticket.game.version)
        assertEquals(mine, MiniGameVerifier.ticket(answer, mine, null).game.id)
        assertFailure(MiniGameFailure.InvalidCatalog) { MiniGameVerifier.ticket(answer, mine, 1) }
        assertFailure(MiniGameFailure.InvalidCatalog) { MiniGameVerifier.ticket(answer, "coast", null) }
        assertFailure(MiniGameFailure.InvalidCatalog) { MiniGameVerifier.ticket(JsonObject(answer - "url"), mine, null) }
        assertFailure(MiniGameFailure.InvalidCatalog) { MiniGameVerifier.ticket(JsonObject(answer + ("url" to JsonPrimitive(""))), mine, null) }
        val newer = buildJsonObject { put("game", item("coast", minRuntime = 2)); put("url", "https://packs.example/a.pack") }
        assertFailure(MiniGameFailure.InvalidCatalog) { MiniGameVerifier.ticket(newer, "coast", null) }
    }

    @Test fun messageGameOpensWithoutListingItAndVerifiesThePack() {
        val data = pack("xiangqi", mapOf("game.js" to "{}", "game.json" to "{}"))
        val listing = item("xiangqi", sha = MiniGameVerifier.sha256Hex(data), bytes = data.size)
        fun answer(game: JsonObject = listing, bytes: ByteArray = data) = buildJsonObject {
            put("game", JsonObject(game + ("agent" to JsonPrimitive(true))))
            put("pack", Base64.getEncoder().encodeToString(bytes))
        }
        assertTrue(MiniGameVerifier.messagePack(answer(), "xiangqi", false)?.game?.agent == true)
        assertFailure(MiniGameFailure.InvalidCatalog) { MiniGameVerifier.messagePack(answer(), "chess", false) }
        assertFailure(MiniGameFailure.InvalidCatalog) { MiniGameVerifier.messagePack(answer(), "xiangqi", true) }
        assertFailure(MiniGameFailure.InvalidCatalog) { MiniGameVerifier.messagePack(answer(item(mine, creator = "user", icon = null)), mine, false) }
        assertFailure(MiniGameFailure.Integrity) { MiniGameVerifier.messagePack(answer(bytes = ByteArray(data.size)), "xiangqi", false) }
        assertNull(MiniGameVerifier.messagePack(answer(item("xiangqi", minRuntime = 2)), "xiangqi", false))
    }

    @Test fun packsSplitIntoVerifiedFilesOnly() {
        val files = mapOf("game.js" to "require('./play')", "game.json" to "{\"title\":\"Arcade\"}", "play.js" to "exports.time = 20;", "art/sun.png" to "png")
        val data = pack("coast", files)
        val game = game("coast", data)
        val loaded = MiniGameVerifier.unpack(data, game)
        assertEquals(files.keys, loaded.files.keys)
        assertArrayEquals("exports.time = 20;".encodeToByteArray(), loaded.files["play.js"])

        assertFailure(MiniGameFailure.Size) { MiniGameVerifier.unpack(data, game.copy(bytes = data.size + 1)) }
        assertFailure(MiniGameFailure.Integrity) { MiniGameVerifier.unpack(data.copyOf().also { it[it.size - 1] = 0 }, game) }
        val broken = listOf(
            pack("other", files), pack("coast", files, format = 2), pack("coast", files - "game.js"), pack("coast", files - "game.json"),
            pack("coast", files + ("game.json" to "[]")), pack("coast", files + ("../up.js" to "x")), pack("coast", files + ("run.sh" to "x")),
            pack("coast", files + ("Play.js" to "x")), pack("coast", files, trailing = "x"), pack("coast", files, short = true),
            pack("coast", files + ("empty.js" to "")), "{\"format\":1,\"id\":\"coast\",\"files\":[]}".encodeToByteArray(),
            pack("coast", (0..256).associate { "f$it.js" to "x" } + files),
            ("{\"format\":1,\"id\":\"coast\",\"pad\":\"" + "x".repeat(65536) + "\",\"files\":[]}\n").encodeToByteArray(),
        )
        for (value in broken) assertFailure(MiniGameFailure.Package) { MiniGameVerifier.unpack(value, game("coast", value)) }
    }

    private inner class Api : MiniGameSource {
        val packs = HashMap<String, ByteArray>()
        var games = listOf<JsonObject>()
        var offline = false
        var status: Int? = null
        var off = setOf<String>()
        var plays = 0
        var downloads = 0
        val versions = HashMap<Pair<String, Int>, JsonObject>()

        fun add(id: String, data: ByteArray, creator: String = "system", version: Int = 1, latest: Int = version, listed: Boolean = true): JsonObject {
            val entry = item(id, creator = creator, version = version, latest = latest, sha = MiniGameVerifier.sha256Hex(data), bytes = data.size,
                icon = if (creator == "user") null else png)
            packs[MiniGameVerifier.sha256Hex(data)] = data
            versions[id to version] = entry
            if (listed) games = games.filter { (it["id"] as JsonPrimitive).content != id } + entry
            return entry
        }

        private fun reach() {
            if (offline) throw IOException("offline")
            status?.let { throw ApiException(it, "refused", "Refused") }
        }

        override suspend fun play(id: String, version: Int?): MiniGameTicket {
            reach()
            plays++
            val entry = (if (version == null) games.firstOrNull { (it["id"] as JsonPrimitive).content == id } else versions[id to version])
                ?.takeIf { id !in off } ?: throw ApiException(404, "mini_game_unavailable", "This game is unavailable.")
            return MiniGameVerifier.ticket(buildJsonObject { put("game", entry); put("url", "https://packs.example/" + (entry["sha256"] as JsonPrimitive).content) }, id, version)
        }

        override suspend fun pack(url: String, limit: Int): ByteArray {
            reach()
            downloads++
            return packs[url.substringAfterLast('/')]?.also { assertEquals(it.size, limit) } ?: throw MiniGameCatalogException(MiniGameFailure.Missing)
        }
    }

    @Test fun everyOpeningAsksThePlayRouteAndReusesMatchingBytes() = runBlocking {
        val root = temporary.newFolder()
        val api = Api()
        api.add("coast", pack("coast", mapOf("game.js" to "1", "game.json" to "{}")))
        assertEquals("1", MiniGameStore(root, api).open("coast").files["game.js"]!!.decodeToString())
        val restarted = MiniGameStore(root, api)
        assertEquals("1", restarted.open("coast").files["game.js"]!!.decodeToString())
        assertEquals("kept bytes that match the ticket are not read again", 2 to 1, api.plays to api.downloads)
        api.off = setOf("coast")
        assertFailure(MiniGameFailure.Missing) { runBlocking { restarted.open("coast") } }
        api.off = emptySet()
        api.status = 503
        assertFailure(MiniGameFailure.Unavailable) { runBlocking { restarted.open("coast") } }
        api.status = 403
        try { restarted.open("coast"); fail("a refusal is not offline") } catch (error: ApiException) { assertEquals(403, error.statusCode) }
        api.status = null
        api.offline = true
        try { restarted.open("coast"); fail("the server decides every opening") } catch (_: IOException) {}
    }

    @Test fun aPersonsGameAsksThePlayRouteBeforeEveryLaunch() = runBlocking {
        val root = temporary.newFolder()
        val api = Api()
        val first = pack(mine, mapOf("game.js" to "1", "game.json" to "{}"))
        val second = pack(mine, mapOf("game.js" to "2", "game.json" to "{}"))
        api.add(mine, first, creator = "user", version = 1, latest = 2, listed = false)
        api.add(mine, second, creator = "user", version = 2)
        val store = MiniGameStore(root, api)

        assertEquals("1", store.open(mine, 1).files["game.js"]!!.decodeToString())
        assertEquals("2", store.open(mine, 2).files["game.js"]!!.decodeToString())
        assertEquals("2", store.open(mine).files["game.js"]!!.decodeToString())
        assertEquals("every launch asks; matching bytes are reused", 3 to 2, api.plays to api.downloads)

        api.off = setOf(mine)
        assertFailure(MiniGameFailure.Missing) { runBlocking { store.open(mine, 2) } }
        api.off = emptySet()
        api.offline = true
        try { store.open(mine, 2); fail("no offline play for a person's game") } catch (_: IOException) {}
    }

    @Test fun downloadedBytesMustMatchTheTicket() = runBlocking {
        val api = Api()
        val data = pack("coast", mapOf("game.js" to "1", "game.json" to "{}"))
        val entry = api.add("coast", data)
        val sha = MiniGameVerifier.sha256Hex(data)
        val root = temporary.newFolder()
        val store = MiniGameStore(root, api)

        api.packs[sha] = data.copyOf().also { it[it.size - 1] = 0 }
        assertFailure(MiniGameFailure.Integrity) { runBlocking { store.open("coast") } }
        val other = pack("other", mapOf("game.js" to "1", "game.json" to "{}"))
        api.games = listOf(JsonObject(entry + mapOf("sha256" to JsonPrimitive(MiniGameVerifier.sha256Hex(other)), "bytes" to JsonPrimitive(other.size))))
        api.packs[MiniGameVerifier.sha256Hex(other)] = other
        assertFailure(MiniGameFailure.Package) { runBlocking { store.open("coast") } }
        assertFalse("nothing refused is kept", root.list()!!.any { it.endsWith(".pack") })
    }

    @Test fun savedListsOfEarlierVersionsAreRemovedAndPacksStay() {
        val root = temporary.newFolder()
        val pack = File(root, "a".repeat(64) + ".pack").apply { writeText("x") }
        for (name in listOf("catalog.json", "list-" + "b".repeat(64) + ".json", "list-" + "b".repeat(64) + ".json.tmp")) File(root, name).writeText("{}")
        MiniGameStore.removeSavedLists(root)
        assertEquals(listOf(pack.name), root.list()!!.toList())
    }

    @Test fun packsComeFromHttpsWithoutCredentials() = runBlocking {
        val secure = MiniGameStore.packFetch(allowHttp = false)
        MockWebServer().use { server ->
            val address = server.url("/packs/a.pack").toString()
            assertFailure(MiniGameFailure.Missing) { runBlocking { secure(address, 10) } }
            assertFailure(MiniGameFailure.Missing) { runBlocking { secure("https://user:secret@packs.example/a.pack", 10) } }
            assertFailure(MiniGameFailure.Missing) { runBlocking { secure("file:///data/a.pack", 10) } }
            assertEquals("nothing is requested from an address that is refused", 0, server.requestCount)

            val local = MiniGameStore.packFetch(allowHttp = true)
            server.enqueue(MockResponse().setBody(Buffer().write(byteArrayOf(1, 2, 3))))
            assertArrayEquals(byteArrayOf(1, 2, 3), local(address, 3))
            val request = server.takeRequest()
            assertNull(request.getHeader("Authorization"))
            assertNull(request.getHeader("Cookie"))
            server.enqueue(MockResponse().setBody(Buffer().write(ByteArray(11))))
            assertFailure(MiniGameFailure.Size) { runBlocking { local(address, 10) } }
            server.enqueue(MockResponse().setResponseCode(302).setHeader("Location", "https://example.org/"))
            assertFailure(MiniGameFailure.Missing) { runBlocking { local(address, 10) } }
            server.enqueue(MockResponse().setResponseCode(503))
            assertFailure(MiniGameFailure.Unavailable) { runBlocking { local(address, 10) } }
        }
    }

    @Test fun diagnosticsAndLanguages() {
        assertEquals("MG-C3", miniGameDiagnostic(MiniGameCatalogException(MiniGameFailure.Stale)))
        assertEquals("MG-N1", miniGameDiagnostic(java.net.UnknownHostException()))
        assertEquals("MG-N0", miniGameDiagnostic(IOException()))
        assertEquals("the signature code is gone", (2..8).map { "MG-C$it" }, MiniGameFailure.entries.map { it.code })
        assertEquals("zh-Hant", MiniGame.language(Locale.forLanguageTag("zh-TW")))
        assertEquals("zh-Hant", MiniGame.language(Locale.forLanguageTag("zh-Hant-CN")))
        assertEquals("zh-Hans", MiniGame.language(Locale.forLanguageTag("zh-CN")))
        assertEquals("ja", MiniGame.language(Locale.JAPAN))
        assertEquals("es", MiniGame.language(Locale.forLanguageTag("es-MX")))
        assertEquals("en", MiniGame.language(Locale.FRANCE))
        assertTrue(MiniGame.userId(mine))
        assertFalse(MiniGame.userId("u-000000000000000000A1") || MiniGame.userId("u-00000000000000000a1") || MiniGame.userId("orbit"))
    }

    private fun list(vararg games: JsonObject): JsonObject = list("a".repeat(32), *games)

    private fun list(etag: String, vararg games: JsonObject) = buildJsonObject {
        put("etag", etag)
        put("games", JsonArray(games.toList()))
    }

    private val defaultCopy = mapOf("en" to listOf("Coast title", "Coast hint"), "zh-Hans" to listOf("海岸", "点一下"))
    private val png = Base64.getEncoder().encodeToString(byteArrayOf(-119, 80, 78, 71))

    private fun item(id: String, genre: String = "arcade", players: Int = 1, minRuntime: Int = 1, sha: String = "a".repeat(64), bytes: Int = 100,
        icon: String? = png, copy: Map<String, List<String>> = defaultCopy, creator: String = "system", version: Int = 1, latest: Int = version) = buildJsonObject {
        put("id", id); put("creator", creator); put("version", version); put("latestVersion", latest); put("genre", genre)
        put("icon", icon?.let(::JsonPrimitive) ?: JsonNull); put("sha256", sha); put("bytes", bytes); put("minRuntime", minRuntime)
        put("minPlayers", players); put("maxPlayers", players); put("updatedAt", "2026-12-15T08:00:00.000Z")
        putJsonObject("copy") { copy.forEach { (language, words) -> put(language, buildJsonArray { words.forEach { add(JsonPrimitive(it)) } }) } }
    }

    private fun game(id: String, data: ByteArray) =
        MiniGame(id, MiniGame.Creator.System, 1, 1, MiniGame.Genre.Arcade, png, 1, 1, data.size, MiniGameVerifier.sha256Hex(data), defaultCopy)

    private fun pack(id: String, files: Map<String, String>, format: Int = 1, trailing: String = "", short: Boolean = false): ByteArray {
        val paths = files.keys.sorted()
        val header = buildJsonObject {
            put("format", format); put("id", id)
            putJsonArray("files") {
                paths.forEach { path -> add(buildJsonObject { put("path", path); put("bytes", files.getValue(path).encodeToByteArray().size + if (short && path == paths.last()) 1 else 0) }) }
            }
        }
        return (header.toString() + "\n" + paths.joinToString("") { files.getValue(it) } + trailing).encodeToByteArray()
    }

    private fun assertFailure(expected: MiniGameFailure, block: () -> Unit) {
        try {
            block()
            fail("expected ${expected.code}")
        } catch (error: MiniGameCatalogException) {
            assertEquals(expected, error.failure)
        }
    }
}

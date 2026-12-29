package ai.impo.minigames

import ai.impo.client.MiniGame
import ai.impo.client.MiniGameMoment
import ai.impo.client.PlayableMiniGame
import ai.impo.data.Account
import ai.impo.data.ActiveContext
import kotlinx.serialization.json.JsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

class MiniGamePageTest {
    @Test fun localSavesSurviveLoginAndRespectGameAccountAndOwnerBoundaries() {
        val root = Files.createTempDirectory("mini-game-saves").toFile()
        try {
            val account = Account("user", "Ada", null, "https://api.example.invalid", false, "session")
            val game = "cat-bay"
            val legacy = miniGameAppId(game, account.contextScope)
            MiniGameStorage(root, legacy).apply {
                assertTrue(apply("set", "turn", "7"))
                flush()
            }
            val migrated = MiniGameSaveScope(account).open(root, game)
            assertEquals("7", migrated.snapshot()["turn"])
            assertTrue(MiniGameStorage(root, legacy).snapshot().isEmpty())
            assertTrue(migrated.apply("set", "turn", "8"))
            migrated.flush()
            val signedInAgain = account.copy(sessionId = "new-session")
            assertEquals("8", MiniGameSaveScope(signedInAgain).open(root, game).snapshot()["turn"])
            assertTrue(MiniGameSaveScope(account).open(root, "lantern").snapshot().isEmpty())
            for (other in listOf(account.copy(id = "other"), account.copy(baseUrl = "https://dev.example.invalid"),
                account.copy(context = ActiveContext("family", "Friends", "member")))) {
                assertTrue(MiniGameSaveScope(other).open(root, game).snapshot().isEmpty())
            }
            MiniGameStorage(root, legacy).apply {
                assertTrue(apply("set", "turn", "3"))
                flush()
            }
            assertEquals("8", MiniGameSaveScope(account).open(root, game).snapshot()["turn"])
        } finally {
            root.deleteRecursively()
        }
    }

    @Test fun aMomentGameOnlyOpensInTheOriginalPersonalLogin() {
        val personal = Account("user", "Ada", null, "https://api.example.invalid", false, "session")
        val group = personal.copy(context = ActiveContext("group", "Friends", "member"))
        val source = MiniGameMoment("2830a732-7980-42e9-9e09-c9c44a87aaa3", "0123456789abcdef01234567")
        fun request(account: Account) = MiniGameMomentRequest(MiniGameRequest.fingerprint(account), "tofu", source, emptyList())
        val opened = request(personal)
        assertTrue(opened.matches(personal))
        assertFalse(opened.matches(null))
        assertFalse(opened.matches(personal.copy(sessionId = "new-session")))
        assertFalse(opened.matches(group))
        assertFalse(request(group).matches(group))
    }

    private val origin = "https://g0123456789abcdef0123456789abcdef.invalid"
    private val game = MiniGame("tofu", MiniGame.Creator.System, 1, 1, MiniGame.Genre.Arcade, null, 1, 1, 1, "00", mapOf("en" to listOf("Wobbly Tofu", "Tap to stack the tofu.")))
    private val files = mapOf(
        "game.js" to "require('./play');".encodeToByteArray(),
        "play.js" to "﻿module.exports = '</script>';".encodeToByteArray(),
        "game.json" to "{\"title\":\"Tofu\"}".encodeToByteArray(),
        "art/tofu.png" to byteArrayOf(1, 2, 3),
        "sound.mp3" to byteArrayOf(4),
    )
    private val page = MiniGamePage(origin, PlayableMiniGame(game, files), { "runtime".encodeToByteArray() }) { "{\"options\":{}}" }

    private fun body(path: String, method: String = "GET") = requireNotNull(page.intercept(origin + path, method, mainFrame = path == "/"))

    @Test fun bootPageLoadsEveryModuleBeforeBootAndCarriesThePolicy() {
        val served = body("/")
        assertEquals(200, served.status)
        assertEquals("text/html", served.mime)
        val html = served.body.decodeToString()
        val scripts = Regex("<script src=\"([^\"]+)\"></script>").findAll(html).map { it.groupValues[1] }.toList()
        assertEquals(listOf("/host.js", "/launch.js", "/runtime.js", "/m/game.js", "/m/game.json", "/m/play.js", "/boot.js"), scripts)
        val policy = served.headers.getValue("Content-Security-Policy")
        for (rule in listOf("default-src 'none'", "script-src 'self'", "style-src 'none'", "connect-src https: wss:",
            "img-src 'self' data: blob: https:", "media-src 'self' data: blob: https:", "font-src 'self' https:",
            "frame-src 'none'", "child-src 'none'", "worker-src 'none'", "object-src 'none'", "form-action 'none'",
            "base-uri 'none'", "require-trusted-types-for 'script'", "trusted-types 'none'")) assertTrue(rule, policy.split("; ").contains(rule))
        assertFalse(policy.contains("unsafe"))
        assertEquals("no-referrer", served.headers["Referrer-Policy"])
        assertEquals("no-store", served.headers["Cache-Control"])
    }

    @Test fun thePageHasNoElementAGameCouldPointAtAnotherHost() {
        val html = body("/").body.decodeToString()
        for (element in listOf("<link", "<base", "<style", "<a ", "<img", "<iframe", "<form", " style=", "http-equiv", "href=")) assertFalse(element, html.contains(element, ignoreCase = true))
        val urls = Regex("""(?:src|href|action|poster|data|srcset)\s*=\s*"([^"]*)"""", RegexOption.IGNORE_CASE).findAll(html).map { it.groupValues[1] }.toList()
        assertTrue(urls.isNotEmpty() && urls.all { it.startsWith("/") && !it.startsWith("//") })
        assertEquals(setOf("html", "head", "meta", "body", "canvas", "script"), Regex("<([a-z][a-z0-9]*)").findAll(html).map { it.groupValues[1] }.toSet())
        assertEquals(404, body("/host.css").status)

        val host = body("/host.js")
        assertEquals(200 to "text/javascript", host.status to host.mime)
        val script = host.body.decodeToString()
        for (rule in listOf("document.documentElement.style.setProperty(\"overflow\",\"hidden\")", "document.body.style.setProperty(\"touch-action\",\"none\")",
            "document.getElementById('screen').style.setProperty(\"position\",\"fixed\")")) assertTrue(rule, script.contains(rule))
        for (sink in listOf("innerHTML", "createElement", "cssText", "setAttribute", "insertRule", "CSSStyleSheet", "url(", "http")) assertFalse(sink, script.contains(sink))
    }

    @Test fun modulesAreWrappedAndJsonStaysData() {
        val play = body("/m/play.js").body.decodeToString()
        assertTrue(play.startsWith("__igDefine(\"play.js\", function (require, module, exports, __filename, __dirname) {\nmodule.exports"))
        assertTrue(play.endsWith("\n});\n"))
        assertEquals("__igDefineJson(\"game.json\", \"{\\\"title\\\":\\\"Tofu\\\"}\");\n", body("/m/game.json").body.decodeToString())
        assertEquals("window.__igLaunch = {\"options\":{}};\n", body("/launch.js").body.decodeToString())
        assertEquals("runtime", body("/runtime.js").body.decodeToString())
        assertEquals("nosniff", body("/m/play.js").headers["X-Content-Type-Options"])
    }

    @Test fun packAssetsAreServedOnlyAsAssets() {
        assertEquals("image/png", body("/pack/art/tofu.png").mime)
        assertEquals(listOf<Byte>(1, 2, 3), body("/pack/art/tofu.png").body.toList())
        assertEquals("audio/mpeg", body("/pack/sound.mp3").mime)
        assertEquals(404, body("/pack/game.js").status)
        assertEquals(404, body("/pack/game.json").status)
        assertEquals(404, body("/m/art/tofu.png").status)
    }

    @Test fun secureSubresourcesUseTheWebViewNetworkStackButNeverForNavigation() {
        for (url in listOf("https://example.com/data?q=1", "https://cdn.example.com:8443/image.png",
            "https://example.com/music.mp3", "https://example.com/font.woff2", "wss://example.com/room")) {
            assertNull(url, page.intercept(url, "GET", mainFrame = false))
            assertEquals(url, 403, page.intercept(url, "GET", mainFrame = true)?.status)
        }
        for (method in listOf("POST", "OPTIONS")) {
            assertNull(page.intercept("https://example.com/api", method, mainFrame = false))
            assertEquals(403, page.intercept("https://example.com/api", method, mainFrame = true)?.status)
            assertEquals(403, body("/launch.js", method).status)
        }
        assertEquals(403, page.intercept("$origin/runtime.js", "GET", mainFrame = true)?.status)
    }

    @Test fun invalidPackRequestsAndUnsafeSchemesNeverFallThroughToTheNetwork() {
        for (path in listOf("/m/../game.js", "/m/game%2Ejs", "/pack/../game.js", "/m/missing.js", "/favicon.ico", "/m/", "/pack/"))
            assertEquals(path, 404, body(path).status)
        assertEquals(403, body("/?x=1").status)
        assertEquals(403, body("/launch.js#fragment").status)
        assertEquals(403, body("/", "POST").status)
        for (url in listOf("http://example.com/", "ws://example.com/room", "$origin:8443/", "$origin@example.com/",
            "https://other.invalid/launch.js", "https://other.INVALID./", "https:///missing-host",
            "file:///android_asset/minigames/runtime.js", "content://provider/file", "not a url")) {
            assertEquals(url, 403, page.intercept(url, "GET", mainFrame = false)?.status)
        }
    }

    @Test fun storageKeepsScopedValuesWithinTheIosLimits() {
        val root = Files.createTempDirectory("mini-game-storage").toFile()
        try {
            val first = MiniGameStorage(root, "games.tofu.a")
            assertTrue(first.apply("set", "best", "12"))
            assertFalse(first.apply("set", "", "1"))
            assertFalse(first.apply("set", "k".repeat(1025), "1"))
            assertFalse(first.apply("set", "big", "x".repeat(1024 * 1024 + 1)))
            assertFalse(first.apply("remove", "absent", null))
            assertFalse(first.apply("drop", "best", null))
            val chunk = "x".repeat(1024 * 1024 - 8)
            var stored = 0
            while (first.apply("set", "k$stored", chunk)) stored++
            assertEquals(9, stored)
            assertEquals("12", first.snapshot()["best"])
            first.flush()
            assertEquals("12", MiniGameStorage(root, "games.tofu.a").snapshot()["best"])
            assertEquals(emptyMap<String, String>(), MiniGameStorage(root, "games.tofu.b").snapshot())
            assertTrue(first.apply("clear", null, null))
            first.flush()
            assertEquals(emptyMap<String, String>(), MiniGameStorage(root, "games.tofu.a").snapshot())
            File(root, root.list()!!.first()).writeText("not json")
            assertEquals(emptyMap<String, String>(), MiniGameStorage(root, "games.tofu.a").snapshot())
        } finally {
            root.deleteRecursively()
        }
    }

    @Test fun launchOptionsMatchIos() {
        val options = miniGameOptions(PlayableMiniGame(game, files), "en")
        assertEquals("tofu", (options["query"] as JsonObject)["game"].toString().trim('"'))
        assertEquals(setOf("query", "language", "extConfig", "envVersion"), options.keys)
        assertEquals(setOf("language", "title", "hint", "minPlayers", "maxPlayers"), (options["extConfig"] as JsonObject).keys)
        assertTrue(miniGameAppId("tofu", "acct").startsWith("games.tofu."))
        assertFalse(miniGameAppId("tofu", "a") == miniGameAppId("tofu", "b"))
        assertFalse(miniGameAppId("u-000000000000000000a1", "a") == miniGameAppId("u-000000000000000000a2", "a"))
        assertTrue(miniGameAppId("u-000000000000000000a1", "a").startsWith("games.u-000000000000000000a1."))
    }
    @Test fun nextRuntimeBinaryRoutesOnlyPermitTheCurrentPresentation() {
        val next = game.copy(runtime = ai.impo.client.MiniGameRuntime.SDK13)
        val local = MiniGamePage(origin, PlayableMiniGame(next, files + ("assets/model.bin" to byteArrayOf(1, 2, 3))), { byteArrayOf() }) { "{}" }
        val policy = requireNotNull(local.intercept("$origin/", "GET", true)).headers.getValue("Content-Security-Policy")
        assertTrue(policy.contains("connect-src $origin https: wss:"))
        assertEquals(200, local.intercept("$origin/pack/assets/model.bin", "GET", false)?.status)
        assertEquals(403, local.intercept("$origin/pack/assets/model.bin?path=../game.js", "GET", false)?.status)
        assertEquals(404, local.intercept("$origin/pack/assets%2fmodel.bin", "GET", false)?.status)
        assertEquals(403, local.intercept("https://other.invalid/pack/assets/model.bin", "GET", false)?.status)
    }

    @Test fun sdkGamesCannotRequestAgentSeatsButCanFinishAtZero() {
        var agentCalls = 0
        val scores = mutableListOf<Int>()
        val host = object : MiniGameBridgeHost {
            override val groupTurn: ((JsonObject, (kotlinx.serialization.json.JsonElement) -> Unit) -> Unit)? = null
            override val agentSession: (suspend (String) -> kotlinx.serialization.json.JsonElement)? = {
                agentCalls++
                JsonObject(emptyMap())
            }
            override fun finished(score: Int) { scores += score }
            override fun exit() = Unit
            override fun failed(code: String, detail: String) = Unit
        }
        val scope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Unconfined)
        for (runtime in ai.impo.client.MiniGameRuntime.entries.filter { it.value > 1 }) {
            val bridge = MiniGameBridge(game.copy(runtime = runtime), scope, host)
            var refused: String? = null
            bridge.service("plugin:agentSession", JsonObject(emptyMap())) { _, error -> refused = error }
            assertEquals("Service unavailable for this game", refused)
            bridge.service("plugin:finish", JsonObject(mapOf("score" to kotlinx.serialization.json.JsonPrimitive(0)))) { _, error -> assertNull(error) }
        }
        assertEquals(0, agentCalls)
        assertEquals(List(ai.impo.client.MiniGameRuntime.entries.count { it.value > 1 }) { 0 }, scores)
    }

}

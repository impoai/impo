package ai.impo.client

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.util.Base64

class MiniGameRuntimeTest {
    @Test fun minimumIsIndependentOfThePackageAndBlocksCachedBytes() {
        val data = pack(files(MiniGameRuntime.SDK13))
        fun row(min: Int) = JsonObject(item(data, min) + ("packRuntime" to JsonPrimitive(4)))
        fun list(min: Int) = buildJsonObject {
            put("etag", "a".repeat(32))
            put("games", JsonArray(listOf(row(min))))
        }
        val current = IMPO_GAME_HOST
        val earlier = MiniGameVerifier.index(listing(data, 4), runtime = current).games.single()
        val supported = MiniGameVerifier.index(list(7), runtime = current).games.single()
        assertEquals(earlier, supported)
        assertEquals(7, supported.minRuntime)
        assertEquals(MiniGameRuntime.SDK13, MiniGameVerifier.unpack(data, supported).game.runtime)
        val upgraded = MiniGameVerifier.index(list(8), runtime = current).games.single()
        assertEquals(MiniGameRuntime.SDK13, MiniGameVerifier.unpack(data, upgraded).game.runtime)
        assertEquals(8, (runCatching { upgraded.requireRuntime(MiniGameRuntime.SDK20) }.exceptionOrNull() as GameRuntimeUpdate).minimum)
        assertEquals("2.4", current.sdkVersion)
        assertEquals(9, MiniGameVerifier.index(list(9), runtime = current).games.single().minRuntime)
        assertTrue(MiniGameVerifier.index(list(9), runtime = MiniGameRuntime.Host21).games.isEmpty())
        assertFalse(current.supports(9, 9))
        val blocked = MiniGameVerifier.index(list(12), runtime = current)
        assertTrue(blocked.games.isEmpty())
        assertEquals(setOf("sample"), blocked.newerGameIds)
        assertTrue(MiniGameVerifier.index(list(8), runtime = MiniGameRuntime.SDK20).games.isEmpty())
        assertTrue(MiniGameVerifier.index(listing(byteArrayOf(1), 8), runtime = current).games.isEmpty())
        val future = upgraded.copy(minRuntime = 12)
        assertTrue((runCatching { future.requireRuntime(current) }.exceptionOrNull() as GameRuntimeUpdate).minimum == 12)
        val ticket = buildJsonObject { put("game", row(12)) }
        assertEquals(12, (runCatching { MiniGameVerifier.ticket(ticket, "sample", 1, current) }.exceptionOrNull() as GameRuntimeUpdate).minimum)
    }

    private fun files(runtime: MiniGameRuntime, size: Int = 3): Map<String, ByteArray> = linkedMapOf(
        "game.js" to "{}".encodeToByteArray(), "godot.js" to "{}".encodeToByteArray(),
        "toyNext/math.js" to "{}".encodeToByteArray(), "toyNext/resources.js" to "{}".encodeToByteArray(),
        "assets/model.bin" to ByteArray(size),
        "game.json" to """{"requiresSDK":"${runtime.sdkVersion}","sdkModules":["math","resources"],"assets":[{"path":"assets/model.bin","bytes":$size,"type":"application/octet-stream"}]}""".encodeToByteArray(),
    )

    private fun pack(files: Map<String, ByteArray>): ByteArray {
        val header = buildJsonObject {
            put("format", 1); put("id", "sample")
            put("files", JsonArray(files.map { (path, data) -> buildJsonObject { put("path", path); put("bytes", data.size) } }))
        }
        return java.io.ByteArrayOutputStream().apply {
            write((header.toString() + "\n").encodeToByteArray())
            for (bytes in files.values) write(bytes)
        }.toByteArray()
    }

    private fun item(data: ByteArray, runtime: Int): JsonObject = buildJsonObject {
        put("id", "sample"); put("creator", "system"); put("version", 1); put("latestVersion", 1)
        put("genre", "arcade"); put("minRuntime", runtime); put("minPlayers", 1); put("maxPlayers", 1)
        put("bytes", data.size); put("sha256", MiniGameVerifier.sha256Hex(data))
        put("copy", JsonObject(mapOf("en" to JsonArray(listOf(JsonPrimitive("Sample"), JsonPrimitive("Tap to play."))))))
    }

    private fun listing(data: ByteArray, runtime: Int) = buildJsonObject { put("etag", "a".repeat(32)); put("games", JsonArray(listOf(item(data, runtime)))) }
    private fun rejected(action: () -> Unit) {
        try { action(); fail("Expected a rejected package") } catch (_: MiniGameCatalogException) { }
    }

    @Test fun versionsAreExplicitAndNeverChangeAnOlderGame() {
        for (runtime in MiniGameRuntime.entries.filter { it.value in 4..MiniGameRuntime.SDK20.value }) {
            val data = pack(files(runtime))
            assertTrue(MiniGameVerifier.index(listing(data, runtime.value)).games.isEmpty())
            val game = MiniGameVerifier.index(listing(data, runtime.value), runtime = MiniGameRuntime.SDK20).games.single()
            assertEquals(runtime, game.runtime)
            assertEquals(3, MiniGameVerifier.unpack(data, game).assets.getValue("assets/model.bin").bytes)
        }
        for (host in listOf(MiniGameRuntime.SDK20, MiniGameRuntime.Host21)) {
            val unknown = MiniGameVerifier.index(listing(byteArrayOf(1), 8), runtime = host)
            assertTrue(unknown.games.isEmpty())
            assertEquals(setOf("sample"), unknown.newerGameIds)
        }
        for ((runtime, config, extra) in listOf(
            Triple(MiniGameRuntime.SDK11, """{"requiresSDK":"1.1"}""", emptyMap()),
            Triple(MiniGameRuntime.SDK12, """{"requiresSDK":"1.2","sdkModules":["math"]}""", mapOf("toy12/math.js" to "{}".encodeToByteArray())),
        )) {
            val data = pack(mapOf("game.js" to "{}".encodeToByteArray(), "godot.js" to "{}".encodeToByteArray(), "game.json" to config.encodeToByteArray()) + extra)
            val game = MiniGameVerifier.index(listing(data, runtime.value), runtime = runtime).games.single()
            assertEquals(runtime, MiniGameVerifier.unpack(data, game).game.runtime)
        }
    }

    @Test fun largeBinaryRequiresRuntimeFourAndEveryManifestEntryMustAgree() {
        val bytes = pack(files(MiniGameRuntime.SDK13, 9 * 1024 * 1024))
        val game = MiniGameVerifier.index(listing(bytes, 4), runtime = MiniGameRuntime.SDK13).games.single()
        assertEquals(9 * 1024 * 1024, MiniGameVerifier.unpack(bytes, game).assets.getValue("assets/model.bin").bytes)
        for (runtime in 1..3) rejected { MiniGameVerifier.index(listing(bytes, runtime), runtime = MiniGameRuntime.SDK20) }
        for (path in listOf("toy12/math.js", "toyNext/extra.js", "lobby.js", "table-client.js", "assets/undeclared.bin")) {
            val data = pack(files(MiniGameRuntime.SDK13) + (path to byteArrayOf(1)))
            val selected = MiniGameVerifier.index(listing(data, 4), runtime = MiniGameRuntime.SDK13).games.single()
            rejected { MiniGameVerifier.unpack(data, selected) }
        }
        val original = files(MiniGameRuntime.SDK13)
        for (change in listOf(
            "game.js" to ByteArray(1024 * 1024 + 1),
            "game.json" to original.getValue("game.json").decodeToString().replace("\"bytes\":3", "\"bytes\":true").encodeToByteArray(),
            "game.json" to original.getValue("game.json").decodeToString().replace("1.3", "1.4").encodeToByteArray(),
        )) {
            val data = pack(original + change)
            val selected = MiniGameVerifier.index(listing(data, 4), runtime = MiniGameRuntime.SDK13).games.single()
            rejected { MiniGameVerifier.unpack(data, selected) }
        }
    }

    @Test fun resourceHeadersAreCheckedAndTicketsCannotGrantAnotherRuntime() {
        val png = Base64.getDecoder().decode("iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mNk+A8AAQUBAScY42YAAAAASUVORK5CYII=")
        assertTrue(validPackAsset("assets/a.png", png))
        assertFalse(validPackAsset("assets/a.png", png.copyOf(png.size - 1)))
        val bomb = png.copyOf().also { it[16] = 0x7f }
        assertFalse(validPackAsset("assets/a.png", bomb))
        for (extension in listOf("png", "jpg", "webp", "mp3", "wav")) assertFalse(validPackAsset("assets/a.$extension", byteArrayOf(1)))
        assertFalse(validPackAsset("assets/a.bin", "glTFbad".encodeToByteArray()))
        val data = pack(files(MiniGameRuntime.SDK13))
        val ticket = buildJsonObject { put("game", item(data, 4)); put("url", "https://packs.example/a.pack") }
        rejected { MiniGameVerifier.ticket(ticket, "sample", 1) }
        assertEquals(MiniGameRuntime.SDK13, MiniGameVerifier.ticket(ticket, "sample", 1, MiniGameRuntime.SDK13).game.runtime)
        for (url in listOf("file:///private/a.pack", "https://user:pass@packs.example/a.pack", "https://packs.example/a.pack#x")) {
            rejected { MiniGameVerifier.ticket(JsonObject(ticket + ("url" to JsonPrimitive(url))), "sample", 1, MiniGameRuntime.SDK13) }
        }
    }
    private fun linkedBudgetFiles(bytes: Int = 8 * 1024 * 1024, entries: Int = 256): Map<String, ByteArray> {
        val result = files(MiniGameRuntime.SDK13).toMutableMap()
        val padding = mutableListOf<String>()
        while (result.size < entries) {
            val path = "support/f${padding.size}." + if (padding.size % 2 == 0) "json" else "js"
            result[path] = "{}".encodeToByteArray()
            padding += path
        }
        var remaining = bytes - result.filterKeys { it.endsWith(".js") || it.endsWith(".json") }.values.sumOf { it.size }
        for (path in padding) {
            if (remaining <= 0) break
            val original = result.getValue(path)
            val count = minOf(1024 * 1024 - original.size, remaining)
            result[path] = ByteArray(original.size + count) { if (it < original.size) original[it] else 32.toByte() }
            remaining -= count
        }
        assertEquals(0, remaining)
        return result
    }

    @Test fun linkedCodeUsesEightMiBAndTheFullFileTable() {
        val files = linkedBudgetFiles()
        val code = files.filterKeys { it.endsWith(".js") || it.endsWith(".json") }
        assertEquals(256, files.size)
        assertTrue(code.size > 96)
        assertEquals(8 * 1024 * 1024, code.values.sumOf { it.size })
        val data = pack(files)
        val game = MiniGameVerifier.index(listing(data, 4), runtime = MiniGameRuntime.SDK13).games.single()
        assertEquals(256, MiniGameVerifier.unpack(data, game).files.size)
        val manifest = ProtocolJson.parseToJsonElement(files.getValue("game.json").decodeToString()) as JsonObject
        assertTrue(MiniGameRuntime.SDK13.accepts(manifest, files))
        for (invalid in listOf(linkedBudgetFiles(bytes = 8 * 1024 * 1024 + 1), linkedBudgetFiles(entries = 257))) {
            val bytes = pack(invalid)
            val selected = MiniGameVerifier.index(listing(bytes, 4), runtime = MiniGameRuntime.SDK13).games.single()
            rejected { MiniGameVerifier.unpack(bytes, selected) }
        }
        assertFalse(MiniGameRuntime.SDK13.accepts(manifest, linkedBudgetFiles(bytes = 8 * 1024 * 1024 + 1)))
    }

}

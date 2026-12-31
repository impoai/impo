package ai.impo.client

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.longOrNull
import java.security.MessageDigest
import java.net.URI
import java.util.Base64
import java.util.Locale

/**
 * Why a game list or pack was refused (docs/mini-games.md, Files and failure behavior): MG-C2 to MG-C8 are list
 * structure, a game that left the list, size, missing object, content hash, invalid package and service availability.
 * MG-C1 was the signature of the retired signed catalog and no longer occurs.
 */
enum class MiniGameFailure(val number: Int) {
    InvalidCatalog(2), Stale(3), Size(4), Missing(5), Integrity(6), Package(7), Unavailable(8);

    val code: String get() = "MG-C$number"
}

class MiniGameCatalogException(val failure: MiniGameFailure) : Exception(failure.code)

/** One version of a game as the API lists it (contracts/mini-games.md, Games from the API). */
data class MiniGame(
    val id: String,
    val creator: Creator,
    /** The version these [bytes] and [sha256] belong to; [latestVersion] is the newest one saved. */
    val version: Int,
    val latestVersion: Int,
    val genre: Genre,
    /** The 160 × 160 PNG cover, base64; null for a game without one (every game a person made). */
    val icon: String?,
    val minPlayers: Int,
    val maxPlayers: Int,
    val bytes: Int,
    val sha256: String,
    val copy: Map<String, List<String>>,
    val agent: Boolean = false,
    val runtime: MiniGameRuntime = MiniGameRuntime.Legacy,
    val minRuntime: Int = runtime.value,
    val phoneTilt: Boolean = false,
    val faceMotion: String? = null,
) {
    val needsUpdate: Boolean get() = !MiniGameRuntime.current.acceptsMinimum(minRuntime) || runtime == MiniGameRuntime.Unsupported

    fun requireRuntime(host: MiniGameRuntime = MiniGameRuntime.current) {
        if (!host.acceptsMinimum(minRuntime) || runtime == MiniGameRuntime.Unsupported || runtime.value > host.value)
            throw GameRuntimeUpdate(maxOf(minRuntime, runtime.value), host)
    }

    enum class Creator(val value: String) { System("system"), User("user") }
    enum class Genre(val value: String) { Room("room"), Arcade("arcade"), Aim("aim"), Puzzle("puzzle") }

    val multiplayer: Boolean get() = genre == Genre.Room

    /** A game a person made: opened only from its link, asked from the play route before every launch, never shared. */
    val user: Boolean get() = creator == Creator.User

    /** Only a first-party solo game that needs host 2.4 can ask for the camera. Its pack must say so too. */
    internal val mayUseCamera: Boolean get() = !user && !multiplayer && !agent && !needsUpdate &&
        runtime == MiniGameRuntime.SDK20 && minRuntime == MiniGameRuntime.Host24.value || mayTrack

    /** Host 2.6 follows a body or hands for the pack. The player still agrees each time. */
    internal val mayTrack: Boolean get() = !multiplayer && !agent && !needsUpdate &&
        runtime == MiniGameRuntime.SDK20 && minRuntime == MiniGameRuntime.Host26.value

    /** Only a first-party solo Godot toy can add tilt to its touch controls. Its pack must say so too. */
    internal val mayTiltGodot: Boolean get() = !user && !multiplayer && !agent && !needsUpdate &&
        runtime == MiniGameRuntime.Godot && minRuntime == MiniGameRuntime.Godot.value

    /** The longest input of the two games that have a first-party model route, or null for every other game. */
    val readingLimit: Int? get() = when {
        user || multiplayer || needsUpdate || faceMotion != null -> null
        id == "tarot-reading" && minRuntime == 8 && runtime == MiniGameRuntime.Legacy -> 40
        id == "fingertip-sky" && mayUseCamera -> 1024
        else -> null
    }

    /** The cover's PNG bytes; null without a cover. */
    fun iconBytes(): ByteArray? = icon?.let { Base64.getDecoder().decode(it) }

    /** The localized title and touch instruction; a language the game lacks reads English. */
    fun label(language: String): Pair<String, String> {
        val words = copy[language] ?: copy.getValue("en")
        return words[0] to words[1]
    }

    companion object {
        /** The game language for an interface [locale]: zh-Hans, zh-Hant, ja, ko, es, else en (as iOS). */
        fun language(locale: Locale): String = when (locale.language) {
            "zh" -> if (locale.script == "Hant" || (locale.script.isEmpty() && locale.country in setOf("TW", "HK", "MO"))) "zh-Hant" else "zh-Hans"
            "ja" -> "ja"
            "ko" -> "ko"
            "es" -> "es"
            else -> "en"
        }

        /** A game ID: a lowercase letter, then up to 39 lowercase letters, digits and hyphens. */
        fun validId(id: String): Boolean = id.length in 1..40 && id[0] in 'a'..'z' && id.all { it in 'a'..'z' || it in '0'..'9' || it == '-' }

        /** The ID of a game a person made: `u-` and 20 hexadecimal digits. No system game starts with `u-`. */
        fun userId(id: String): Boolean = id.length == 22 && id.startsWith("u-") && id.drop(2).all { it in '0'..'9' || it in 'a'..'f' }

        /** A version number of a game: 1 through 999999. */
        const val MAX_VERSION = 999_999
    }
}

/**
 * The account's game list as the API gave it. [etag] names this answer; [newerGameIds] are titles that need a newer
 * runtime; [offline] is the copy kept on this device.
 */
data class MiniGameIndex(val etag: String, val games: List<MiniGame>, val newerGameIds: Set<String>, val offline: Boolean) {
    /** The titles a `GET /mini-games` grant shows: a room game by its own ID, every solo system game by `solo`. */
    fun visible(grants: List<String>): List<MiniGame> = games.filter { !it.user && grants.contains(if (it.multiplayer) it.id else "solo") }
}

/** A play ticket: the game at the version to run and the address of its pack, valid for 10 minutes. */
data class MiniGameTicket(val game: MiniGame, val url: String)

/** A game with its verified, immutable files, ready for one presentation. */
class PlayableMiniGame(val game: MiniGame, val files: Map<String, ByteArray>, val assets: Map<String, MiniGameAsset> = emptyMap(),
    /** The verified pack declares the camera. The app and the player still decide each time. */
    val camera: Boolean = false,
    /** `body` or `hand`: the pack follows it with the engine and the models of the host. */
    val tracking: String? = null,
    val faceMotion: String? = null,
    /** The verified Godot pack can use tilt. Without a motion sensor it plays with touch, as on an older host. */
    val godotTilt: Boolean = false)

/**
 * Checks what the API says about games and every pack against it (contracts/mini-games.md, Games from the API). The
 * list and tickets carry no signature: they come from the authenticated API over HTTPS, and a pack is accepted only
 * when its length, SHA-256 and header ID are the ones the API gave.
 */
object MiniGameVerifier {
    const val PACK_LIMIT = 8 * 1024 * 1024
    /** The most games one list may hold: the system titles and one person's own. A longer answer is a fault, not a catalog. */
    const val LIST_LIMIT = 4096
    /** The Mini Games runtime this host implements; a title with a higher `minRuntime` needs an update. */
    val RUNTIME: Int get() = MiniGameRuntime.current.value
    val ROOM_GAMES = setOf("sketch", "five")
    private val SHA256 = Regex("[a-f0-9]{64}")
    private val ETAG = Regex("[0-9a-f]{32}")
    private val PATH = Regex("""(?:[a-zA-Z0-9_-]+/)*[a-zA-Z0-9_-]+(?:\.[a-zA-Z0-9_-]+)*\.(?:js|json|png|jpg|jpeg|webp|mp3|wav|bin)""")

    /** Whether [value] is a list ETag: 32 lowercase hexadecimal digits. */
    fun validEtag(value: String): Boolean = ETAG.matches(value)

    /** The ETag of a `{ etag, unchanged: true }` answer of `GET /mini-games/games`; null for any other answer. */
    fun unchanged(answer: JsonObject): String? =
        answer.text("etag")?.takeIf { validEtag(it) && (answer["unchanged"] as? JsonPrimitive)?.takeUnless { flag -> flag.isString }?.booleanOrNull == true }

    /** Checks and decodes a `{ etag, games }` answer of `GET /mini-games/games`; [offline] marks the copy kept on this device. */
    fun index(answer: JsonObject, offline: Boolean = false, runtime: MiniGameRuntime = MiniGameRuntime.Legacy): MiniGameIndex {
        val etag = answer.text("etag")
        val items = answer["games"] as? JsonArray
        if (etag == null || !validEtag(etag) || items == null || items.size > LIST_LIMIT) fail(MiniGameFailure.InvalidCatalog)
        val ids = LinkedHashSet<String>()
        val games = ArrayList<MiniGame>()
        for (element in items) {
            val (id, game) = entry(element as? JsonObject ?: fail(MiniGameFailure.InvalidCatalog), runtime, listing = true)
            if (!ids.add(id)) fail(MiniGameFailure.InvalidCatalog)
            if (game != null) games += game
        }
        return MiniGameIndex(etag, games, ids - games.map { it.id }.toSet(), offline)
    }

    /**
     * Checks a `{ game, url, expiresAt }` answer of the play route for [id]: the game it names is [id], at [version]
     * when one was asked for, and this host can run it. The address is checked when the pack is read.
     */
    fun ticket(answer: JsonObject, id: String, version: Int?, runtime: MiniGameRuntime = MiniGameRuntime.Legacy): MiniGameTicket {
        val url = answer.text("url")
        val item = answer["game"] as? JsonObject ?: fail(MiniGameFailure.InvalidCatalog)
        val (named, game) = entry(item, runtime)
        if (named != id || game == null || (version != null && game.version != version)) fail(MiniGameFailure.InvalidCatalog)
        game.requireRuntime(runtime)
        if (url.isNullOrEmpty() || url.length > 4096) fail(MiniGameFailure.InvalidCatalog)
        val address = runCatching { URI(url) }.getOrNull()
        if (address == null || address.scheme?.lowercase(Locale.ROOT) !in setOf("https", "http") || address.host.isNullOrEmpty() ||
            address.rawUserInfo != null || address.rawFragment != null) fail(MiniGameFailure.InvalidCatalog)
        return MiniGameTicket(game, url)
    }

    /** Verifies this one Group message without adding the game to the account's list or offline cache.
     * Returns null when the game requires a newer runtime. */
    fun messagePack(answer: JsonObject, id: String, room: Boolean, runtime: MiniGameRuntime = MiniGameRuntime.Legacy): PlayableMiniGame? {
        val item = answer["game"] as? JsonObject ?: fail(MiniGameFailure.InvalidCatalog)
        val (named, game) = entry(item, runtime, listing = true)
        if (named != id || item.text("creator") != "system") fail(MiniGameFailure.InvalidCatalog)
        if (game == null || game.needsUpdate) return null
        if (game.user || game.multiplayer != room) fail(MiniGameFailure.InvalidCatalog)
        val encoded = answer.text("pack") ?: fail(MiniGameFailure.InvalidCatalog)
        if (encoded.length != (game.bytes + 2) / 3 * 4) fail(MiniGameFailure.Size)
        val data = try { Base64.getDecoder().decode(encoded) } catch (_: IllegalArgumentException) { fail(MiniGameFailure.Package) }
        return unpack(data, game)
    }

    private fun entry(item: JsonObject, runtime: MiniGameRuntime, listing: Boolean = false): Pair<String, MiniGame?> {
        val id = item.text("id")
        val creator = item.text("creator")?.let { raw -> MiniGame.Creator.entries.firstOrNull { it.value == raw } }
        val genre = item.text("genre")
        val sha256 = item.text("sha256")
        val bytes = item.integer("bytes")
        val version = item.integer("version")
        val latest = item.integer("latestVersion")
        val minRuntime = item.integer("minRuntime")
        val minPlayers = item.integer("minPlayers")
        val maxPlayers = item.integer("maxPlayers")
        val copy = (item["copy"] as? JsonObject)?.let(::copyOf)
        val icon = when (val cover = item["icon"]) {
            null, JsonNull -> null
            else -> (cover as? JsonPrimitive)?.takeIf { it.isString }?.content ?: fail(MiniGameFailure.InvalidCatalog)
        }
        if (id == null || creator == null || genre == null || sha256 == null || bytes == null || version == null || latest == null || minRuntime == null ||
            minPlayers == null || maxPlayers == null || copy == null) fail(MiniGameFailure.InvalidCatalog)
        val user = creator == MiniGame.Creator.User
        if (!MiniGame.validId(id) || user != MiniGame.userId(id) || (!user && id.startsWith("u-")) || minRuntime < 1 ||
            version !in 1..MiniGame.MAX_VERSION || latest !in version..MiniGame.MAX_VERSION) fail(MiniGameFailure.InvalidCatalog)
        val profile = if ("packRuntime" in item) item.integer("packRuntime") else minRuntime
        if (minRuntime > Int.MAX_VALUE || profile == null || profile !in 1L..minRuntime ||
            ("packRuntime" in item && minRuntime < MiniGameRuntime.baseline.value)) fail(MiniGameFailure.InvalidCatalog)
        val modern = runtime.value >= MiniGameRuntime.baseline.value
        if (!modern && minRuntime > runtime.value) return id to null
        if (listing && !runtime.supports(minRuntime.toInt(), if ("packRuntime" in item) profile.toInt() else null)) return id to null
        val minimum = if (modern) maxOf(MiniGameRuntime.baseline.value, minRuntime.toInt()) else minRuntime.toInt()
        val required = MiniGameRuntime.pack(profile) ?: MiniGameRuntime.Unsupported
        val phoneTilt = item["phoneTilt"] == JsonPrimitive(true)
        if (minimum == MiniGameRuntime.Tilt.value) {
            if (!phoneTilt || user || required != MiniGameRuntime.SDK20 || genre == "room" || minPlayers != 1L ||
                maxPlayers != 1L || "agent" in item || "visibility" in item || "faceMotion" in item || "camera" in item) return id to null
        } else if ("phoneTilt" in item) return id to null
        val faceMotion = item.text("faceMotion")
        if (minimum == 12 || minimum == 14) {
            if ((faceMotion != "jaw" && faceMotion != "tilt") || user || required != MiniGameRuntime.SDK20 ||
                genre == "room" || minPlayers != 1L || maxPlayers != 1L || "agent" in item || "visibility" in item ||
                "camera" in item || "tracking" in item || listOf("draft", "unfinished", "agents").any {
                    it in item && item[it] != JsonPrimitive(false)
                }) return id to null
        } else if ("faceMotion" in item) return id to null
        val sizeLimit = if (required == MiniGameRuntime.Unsupported) MiniGameRuntime.current.packLimit else required.packLimit
        val kind = MiniGame.Genre.entries.firstOrNull { it.value == genre } ?: fail(MiniGameFailure.InvalidCatalog)
        val room = kind == MiniGame.Genre.Room
        val players = if (room) 2L else 1L
        val cover = icon?.let { runCatching { Base64.getDecoder().decode(it) }.getOrNull() ?: fail(MiniGameFailure.InvalidCatalog) }
        if (room != (id in ROOM_GAMES) || (room && user) || minPlayers != players || maxPlayers != minPlayers || !SHA256.matches(sha256) ||
            bytes !in 1..sizeLimit.toLong() || (cover != null && cover.size !in 1..65536) || copy["en"] == null ||
            !copy.values.all { pair -> pair.size == 2 && pair[0].codePoints().count() <= 60 && pair[1].codePoints().count() <= 140 && pair.all(::plainLine) })
            fail(MiniGameFailure.InvalidCatalog)
        val agent = (item["agent"] as? JsonPrimitive)?.booleanOrNull == true && !user && !room
        if (required != MiniGameRuntime.Legacy && (room || (item["agent"] as? JsonPrimitive)?.booleanOrNull == true)) fail(MiniGameFailure.InvalidCatalog)
        return id to MiniGame(id, creator, version.toInt(), latest.toInt(), kind, icon, players.toInt(), players.toInt(), bytes.toInt(), sha256, copy, agent, required, minimum, phoneTilt, faceMotion)
    }

    /**
     * Checks a downloaded or cached pack against its [game] and splits it into files: one JSON header line, then
     * the bytes in order, with no extraction (docs/mini-games.md, Files). The length is `bytes`, the SHA-256 is
     * `sha256` and the header names `id`.
     */
    fun unpack(data: ByteArray, game: MiniGame): PlayableMiniGame {
        game.requireRuntime()
        if (data.size != game.bytes || data.size > game.runtime.packLimit) fail(MiniGameFailure.Size)
        if (sha256Hex(data) != game.sha256) fail(MiniGameFailure.Integrity)
        val start = (0 until minOf(data.size, 65536)).firstOrNull { data[it] == 10.toByte() } ?: fail(MiniGameFailure.Package)
        val header = runCatching { ProtocolJson.parseToJsonElement(data.decodeToString(0, start)) as JsonObject }.getOrNull()
        val entries = header?.get("files") as? JsonArray
        if (header == null || header.integer("format") != 1L || header.text("id") != game.id || entries == null || entries.size > 256)
            fail(MiniGameFailure.Package)
        var offset = start + 1
        val seen = HashSet<String>()
        val files = LinkedHashMap<String, ByteArray>()
        var sourceBytes = 0L; var assetBytes = 0L; var assetCount = 0
        for (element in entries) {
            val entry = element as? JsonObject ?: fail(MiniGameFailure.Package)
            val path = entry.text("path")
            val bytes = entry.integer("bytes")
            if (path == null || bytes == null || path.encodeToByteArray().size > 160 || !PATH.matches(path) ||
                !seen.add(path.lowercase(Locale.ROOT)) || bytes <= 0 || bytes > data.size - offset) fail(MiniGameFailure.Package)
            if (game.runtime.value >= 4) {
                val code = path.endsWith(".js") || path.endsWith(".json")
                if (bytes > (if (code) 1 else 16) * 1024 * 1024) fail(MiniGameFailure.Package)
                if (code) { sourceBytes += bytes } else { assetBytes += bytes; assetCount++ }
                if (sourceBytes > 8 * 1024 * 1024 || assetBytes > 48 * 1024 * 1024 || assetCount > 96) fail(MiniGameFailure.Package)
            }
            files[path] = data.copyOfRange(offset, offset + bytes.toInt())
            offset += bytes.toInt()
        }
        val config = files["game.json"]?.let { runCatching { ProtocolJson.parseToJsonElement(it.decodeToString()) }.getOrNull() }
        if (offset != data.size || files["game.js"] == null || config !is JsonObject || !game.runtime.accepts(config, files)) fail(MiniGameFailure.Package)
        if (game.minRuntime == 12 || game.minRuntime == 14) {
            if (game.user || game.id.startsWith("u-") || game.agent || game.multiplayer || game.phoneTilt ||
                game.runtime != MiniGameRuntime.SDK20 || (game.faceMotion != "jaw" && game.faceMotion != "tilt") ||
                config.text("faceMotion") != game.faceMotion || "camera" in config || "tracking" in config ||
                "agent" in config || "visibility" in config) fail(MiniGameFailure.Package)
        } else if (game.faceMotion != null || "faceMotion" in config) fail(MiniGameFailure.Package)
        if (game.phoneTilt) {
            if (config["phoneTilt"] != JsonPrimitive(true) || "camera" in config) fail(MiniGameFailure.Package)
        } else if ("phoneTilt" in config) fail(MiniGameFailure.Package)
        val camera = game.mayUseCamera && (config["camera"] as? JsonPrimitive)?.takeUnless { it.isString }?.booleanOrNull == true
        val tracking = if (game.mayTrack) config.text("tracking")?.takeIf { it == "body" || it == "hand" } else null
        if (game.mayTrack && (!camera || tracking == null)) fail(MiniGameFailure.Package)
        // Older hosts ignore this flag, so a wrong one grants nothing and never refuses the pack.
        val godotTilt = game.mayTiltGodot && "camera" !in config && "tracking" !in config && config["godotTilt"] == JsonPrimitive(true)
        return PlayableMiniGame(game, files, game.runtime.assets(config, files) ?: fail(MiniGameFailure.Package), camera, tracking, game.faceMotion, godotTilt)
    }

    fun sha256Hex(data: ByteArray): String = MessageDigest.getInstance("SHA-256").digest(data).joinToString("") { "%02x".format(it) }

    private fun copyOf(value: JsonObject): Map<String, List<String>>? {
        val copy = LinkedHashMap<String, List<String>>()
        for ((language, words) in value) {
            val list = (words as? JsonArray)?.map { (it as? JsonPrimitive)?.takeIf { primitive -> primitive.isString }?.content ?: return null } ?: return null
            copy[language] = list
        }
        return copy
    }

    private fun plainLine(text: String): Boolean = text.isNotEmpty() && text.codePoints().noneMatch {
        val type = Character.getType(it)
        type == Character.CONTROL.toInt() || type == Character.FORMAT.toInt()
    }

    private fun fail(failure: MiniGameFailure): Nothing = throw MiniGameCatalogException(failure)
}

/** The one result of a solo presentation (contracts/mini-games.md, Play). */
class MiniGameRound {
    var score: Int? = null
        private set

    /** Accepts `{ score }` once: one integer from 0 through 999999999, no boolean, no other field. Null refuses. */
    fun finish(details: JsonObject): Int? {
        if (score != null || details.size != 1) return null
        val value = details["score"] as? JsonPrimitive ?: return null
        if (value.isString || value.booleanOrNull != null) return null
        val number = value.doubleOrNull ?: return null
        if (number != Math.floor(number) || number < 0 || number > 999_999_999) return null
        return number.toInt().also { score = it }
    }
}

private fun JsonObject.text(key: String): String? = (get(key) as? JsonPrimitive)?.takeIf { it.isString }?.content

private fun JsonObject.integer(key: String): Long? = (get(key) as? JsonPrimitive)?.takeUnless { it.isString }?.longOrNull

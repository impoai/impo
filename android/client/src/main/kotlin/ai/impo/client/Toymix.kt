package ai.impo.client

import java.net.URI
import java.util.Base64
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.longOrNull

/** One trusted Toymix address in a message (contracts/mini-games.md, Play from a Toymix link). [url] is the address as sent. */
data class ToymixLink(val game: String, val url: String, val carriesScore: Boolean) {
    companion object {
        /** Reads [value] without opening it; null for any other address. */
        fun of(value: String): ToymixLink? {
            val url = runCatching { URI(value) }.getOrNull() ?: return null
            if (!url.scheme.equals("https", true) || url.rawUserInfo != null || url.port !in listOf(-1, 443)) return null
            val prefix = when (url.host?.lowercase()) {
                "games.toymix.app" -> "/"
                "toymix.app" -> if (url.rawPath?.startsWith("/agents/") == true) "/agents/" else "/play/"
                "impo.ai" -> "/fiddle/g/"
                else -> return null
            }
            val path = url.rawPath?.takeIf { it.startsWith(prefix) } ?: return null
            val game = path.removePrefix(prefix).removeSuffix("/").takeIf(ToymixCard::validId) ?: return null
            return ToymixLink(game, value, url.rawQuery?.split('&')?.any { it.startsWith("s=") && it.length > 2 } == true)
        }
    }
}

/** How one link looks to this account and where it opens. */
data class ToymixCard(
    val game: String,
    val title: String,
    /** A base64 PNG of at most 64 KiB; null for the plain cover. */
    val icon: String?,
    /** The server chose Impo. A person's work and a room always open in Toymix. */
    val opensInImpo: Boolean,
    /** The game's own page on toymix.app, checked against [game]. */
    val url: String,
) {
    /** The cover's PNG bytes; null without a cover. */
    fun iconBytes(): ByteArray? = icon?.let { Base64.getDecoder().decode(it) }

    companion object {
        /** An official name such as `orbit`, or `u-` and 20 hexadecimal digits for a person's work. */
        fun validId(id: String): Boolean = MiniGame.validId(id) && (!id.startsWith("u-") || MiniGame.userId(id))
    }
}

/** The server's answer for one link; no [card] means the account cannot see the game. [fresh] and [keep] are seconds. */
data class ToymixAnswer(val card: ToymixCard?, val fresh: Long, val keep: Long) {
    companion object {
        /** Checks the answer of `POST /mini-games/resolve` against the requested [id]. */
        fun of(answer: JsonObject, id: String): ToymixAnswer {
            fun JsonObject.text(key: String) = (get(key) as? JsonPrimitive)?.takeIf { it.isString }?.content
            fun JsonObject.seconds(key: String, limit: Long) = (get(key) as? JsonPrimitive)?.takeUnless { it.isString }?.longOrNull?.takeIf { it in 0..limit }
            val cache = answer["cache"] as? JsonObject
            val fresh = cache?.seconds("fresh", 86_400)
            val keep = cache?.seconds("keep", 2_592_000)
            if ((answer["version"] as? JsonPrimitive)?.longOrNull != 1L || answer.text("id") != id || fresh == null || keep == null)
                throw ProtocolException("Unexpected Toymix answer")
            if (answer.text("status") == "unavailable") return ToymixAnswer(null, fresh, 0)
            val card = answer["card"] as? JsonObject
            val open = answer["open"] as? JsonObject
            val title = card?.text("title")
            val url = open?.text("url")
            if (answer.text("status") != "available" || title.isNullOrBlank() || title.codePointCount(0, title.length) > 60 || title.any(Char::isISOControl) ||
                (url != "https://toymix.app/play/$id" && url != "https://toymix.app/agents/$id")) throw ProtocolException("Unexpected Toymix answer")
            val icon = card.text("icon")?.takeIf { it.length <= 88_000 && it.startsWith("iVBORw0KGgo") }
                ?.takeIf { value -> runCatching { Base64.getDecoder().decode(value).size <= 65_536 }.getOrDefault(false) }
            val here = open.text("app") == "impo" && !id.startsWith("u-") && id !in MiniGameVerifier.ROOM_GAMES
            return ToymixAnswer(ToymixCard(id, title, icon, here, url), fresh, keep)
        }
    }
}

data class ToymixShare(val id: String, val sequence: Int, val messageId: String, val link: MiniGameLink?, val title: String? = null,
    val page: ToymixLink? = null) {
    companion object {
        private val links = Regex("""(?i)(?<![a-z0-9_@/])https://[^\s<>"'“”‘’【】（）。，！？、；]+""")

        fun read(message: ConversationMessage): List<ToymixShare> {
            if (message.sequence <= 0 || message.status != "completed" || message.role != "user" || message.bodyUnavailable ||
                message.author?.kind == "gadget" || message.gadget != null || message.call != null ||
                message.sticker != null || message.driveFile != null) return emptyList()
            val part = message.parts.filterIsInstance<JsonObject>().firstOrNull { it["type"] == JsonPrimitive(MiniGameMessage.PART) }
            if (part != null) {
                val link = MiniGameMessage.of(message)?.link ?: return emptyList()
                val title = ((part["data"] as? JsonObject)?.get("title") as? JsonPrimitive)?.content
                return listOf(ToymixShare(link.game, message.sequence, message.id, link, title))
            }
            if (!message.text.contains("toymix.app", true) && !message.text.contains("impo.ai", true)) return emptyList()
            return links.findAll(message.text).mapNotNull { match ->
                val page = ToymixLink.of(match.value.trimEnd('.', ',', ')', '!', ';', ':', ']', '}')) ?: return@mapNotNull null
                ToymixShare(page.game, message.sequence, message.id, null, page = page)
            }.toList()
        }
    }
}

data class ToymixHistory(val games: List<ToymixShare> = emptyList(), val gap: SyncGap? = null) {
    companion object {
        fun from(messages: List<ConversationMessage>, hidden: Set<String> = emptySet(), gap: SyncGap? = null): ToymixHistory {
            val latest = mutableMapOf<String, ToymixShare>()
            for (message in messages) {
                if (message.id in hidden) continue
                for (game in ToymixShare.read(message)) if (game.sequence > (latest[game.id]?.sequence ?: 0)) latest[game.id] = game
            }
            return ToymixHistory(latest.values.sortedWith(compareByDescending<ToymixShare> { it.sequence }.thenBy { it.id }), gap)
        }
    }
}

fun SyncSpace.sameCircle(other: SyncSpace?): Boolean = kind == "family" && other?.kind == kind &&
    ownerId.equals(other.ownerId, ignoreCase = true) && membershipId == other.membershipId && conversationId == other.conversationId

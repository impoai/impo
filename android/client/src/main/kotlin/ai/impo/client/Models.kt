package ai.impo.client

import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonDecoder
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatterBuilder
import java.util.UUID

private val timestampFormatter = DateTimeFormatterBuilder().appendInstant(3).toFormatter()
/** The shared API accepts ISO instants at millisecond precision. */
fun wireTimestamp(instant: Instant): String = timestampFormatter.format(instant)

/** The account's plan (contracts/subscriptions.md); the server is the only judge of it. */
@Serializable data class AccountPlan(
    val tier: String,
    val since: String? = null,
    val expiresAt: String? = null,
    val willRenew: Boolean? = null,
    val store: String? = null,
    val environment: String? = null,
    val duplicate: Boolean? = null,
    val duplicateStores: List<String>? = null,
) {
    val isPro: Boolean get() = tier == "pro"
    /** The stores of the other subscriptions that charge now, empty when the server names none; null while the account pays once. */
    val otherStores: List<String>? get() = if (isPro && duplicate == true) duplicateStores.orEmpty() else null
}

@Serializable data class GoogleBillingStatus(val available: Boolean, val accountId: String, val plan: AccountPlan)
@Serializable data class SubscriptionReceipt(val plan: AccountPlan)
@Serializable data class BillingPrice(val amount: Long, val currency: String, val interval: String)
@Serializable data class WebBillingStatus(
    val available: Boolean, val canManage: Boolean = false, val hasSubscription: Boolean = false,
    val price: BillingPrice? = null, val plan: AccountPlan? = null,
)
@Serializable data class BillingLink(val url: String)

@Serializable data class AccountProfile(
    val onboarded: Boolean,
    val displayName: String? = null,
    val assistantName: String? = null,
    val avatarIndex: Int? = null,
    /** The effective mode: Power only while the plan allows it. */
    val mode: String? = null,
    val plan: AccountPlan? = null,
    val accountId: String? = null,
    val familyChat: Boolean = false,
    /** Spoken languages, primary first; empty until set (contracts/client-protocol.md, Language and region). */
    val languages: List<String> = emptyList(),
    val locale: String? = null,
    val localeAuto: Boolean = true,
    val timeZone: String? = null,
    val timeZoneAuto: Boolean = true,
    /** Public identifiers shared for profile research; null from an older server, empty when none is set. */
    val links: ProfileLinks? = null,
    /** False until the account saved links or chose Not now once, on any device; null from an older server. */
    val linksPrompted: Boolean? = null,
    val customInstructions: String? = null,
    /** The city the agent uses for local context; null when none is kept. */
    val location: BriefLocation? = null,
    /** The account agreed to the AI data disclosure (contracts/client-protocol.md, AI data consent); null from an older server. */
    val aiConsent: Boolean? = null,
    /** The person agreed to Photo Recap's on-device analysis (contracts/client-protocol.md, Photo Recap consent); null from an older server. */
    val photoConsent: Boolean? = null,
    /** True when the account may see Family (contracts/family.md, Feature gate); absent otherwise. */
    val family: Boolean? = null,
    /** The server hands out the on-device photo models (contracts/photo-intelligence.md, Turning search on); absent otherwise. */
    val photoModels: Boolean? = null,
    /** The active owner's saved Power choice; null selects the catalog's default. */
    val model: String? = null,
    val speechInput: String? = null,
    /** What happens to a new Rewind's audio once its transcript and Note are done ([RewindAudio]); null until the person chose, or from an older server. */
    val rewindAudio: String? = null,
    val deviceTranscription: Boolean = false,
    val deviceNotes: Boolean = false,
)

fun displayNameRequired(profile: AccountProfile?): Boolean? = profile?.let { it.displayName.isNullOrBlank() }

fun requiredDisplayName(input: String): String? =
    input.trim().takeIf { it.length in 1..100 && '\u0000' !in it }

object SpeechInput {
    const val DOUBAO = "doubao"
    const val GEMINI = "gemini"
    val all = listOf(DOUBAO, GEMINI)
}
/** The person's choice for the audio of new Rewinds (`rewindAudio` on the profile, `audioRetention` on a session). */
object RewindAudio {
    const val KEEP = "keep"
    const val DELETE = "delete"
    val all = listOf(KEEP, DELETE)
}
/**
 * The public identifiers a user shares so Impo can look them up (contracts/client-protocol.md, Profile
 * links and research). `PATCH /profile` takes the whole set; an empty field clears that link.
 */
@Serializable data class ProfileLinks(
    val github: String? = null, val x: String? = null, val linkedin: String? = null,
    val instagram: String? = null, val website: String? = null, val phone: String? = null,
) {
    enum class Kind(val key: String, val title: String, val placeholder: String) {
        GITHUB("github", "GitHub", "username"), X("x", "X", "@username"), LINKEDIN("linkedin", "LinkedIn", "linkedin.com/in/name"),
        INSTAGRAM("instagram", "Instagram", "@username"), WEBSITE("website", "Website", "yourname.com"), PHONE("phone", "Phone", "+1 415 555 2671"),
    }
    operator fun get(kind: Kind): String? = when (kind) {
        Kind.GITHUB -> github; Kind.X -> x; Kind.LINKEDIN -> linkedin; Kind.INSTAGRAM -> instagram; Kind.WEBSITE -> website; Kind.PHONE -> phone
    }
    /** This set with one kind replaced; blank clears it. */
    fun with(kind: Kind, value: String?): ProfileLinks {
        val clean = value?.trim()?.takeIf { it.isNotEmpty() }
        return when (kind) {
            Kind.GITHUB -> copy(github = clean); Kind.X -> copy(x = clean); Kind.LINKEDIN -> copy(linkedin = clean)
            Kind.INSTAGRAM -> copy(instagram = clean); Kind.WEBSITE -> copy(website = clean); Kind.PHONE -> copy(phone = clean)
        }
    }
    val isEmpty: Boolean get() = Kind.entries.all { this[it].isNullOrBlank() }
    /** The kinds that have a value, in display order. */
    val filled: List<Kind> get() = Kind.entries.filter { !this[it].isNullOrBlank() }
    /** The public page a link points to; phone numbers have none. */
    fun url(kind: Kind): String? {
        val value = this[kind]?.takeIf { it.isNotBlank() } ?: return null
        return when (kind) {
            Kind.GITHUB -> "https://github.com/$value"
            Kind.X -> "https://x.com/$value"
            Kind.INSTAGRAM -> "https://www.instagram.com/$value/"
            Kind.LINKEDIN -> "https://www.linkedin.com/in/${java.net.URLEncoder.encode(value, "UTF-8")}/"
            Kind.WEBSITE -> value
            Kind.PHONE -> null
        }
    }
    /** The request body: every kind is sent so a cleared field clears it on the server. */
    val json: JsonObject get() = JsonObject(Kind.entries.associate { kind -> kind.key to (this[kind]?.takeIf { it.isNotBlank() }?.let(::JsonPrimitive) ?: kotlinx.serialization.json.JsonNull) })
}
/** Account fields only. Display name comes from Brief settings; device permissions stay local. */
@Serializable data class ProfileUpdate(
    val onboarded: Boolean? = null,
    val mode: String? = null,
    val languages: List<String>? = null,
    val locale: String? = null,
    val localeAuto: Boolean? = null,
    val timeZone: String? = null,
    val timeZoneAuto: Boolean? = null,
    /** The whole set; sent with every kind so cleared ones clear (ImpoClient.updateProfile). */
    val links: ProfileLinks? = null,
    /** Only true: the account answered the links prompt (saved links or Not now). */
    val linksPrompted: Boolean? = null,
    val customInstructions: String? = null,
    /** The user's own name (at most 100 characters; empty clears it). */
    val displayName: String? = null,
    /** Absent leaves it unchanged; a choice with no id clears it. The wrapper survives local persistence. */
    val model: ProfileModelChoice? = null,
    val aiConsent: Boolean? = null,
    /** One of [RewindAudio.all]; applies to Rewinds started after it. */
    val rewindAudio: String? = null,
) {
    init {
        require(displayName == null || (displayName.length <= 100 && '\u0000' !in displayName))
        require(onboarded == null || onboarded)
        require(mode == null || mode in setOf("Balanced", "Power"))
        require(languages == null || (languages.size in 1..3 && languages.distinct().size == languages.size && languages.all { it in SpokenLanguages.tags }))
        require(locale == null || (locale.isNotBlank() && locale.length <= 35))
        require(timeZone == null || timeZone.isNotBlank())
        require(linksPrompted == null || linksPrompted)
        require(customInstructions == null || (customInstructions.trim().length <= 4000 && '\u0000' !in customInstructions))
        require(rewindAudio == null || rewindAudio in RewindAudio.all)
    }
    val isEmpty: Boolean get() = this == ProfileUpdate()
    /** Later non-null fields win; used to fold edits into one pending PATCH. */
    operator fun plus(next: ProfileUpdate) = ProfileUpdate(
        next.onboarded ?: onboarded, next.mode ?: mode,
        next.languages ?: languages, next.locale ?: locale, next.localeAuto ?: localeAuto, next.timeZone ?: timeZone, next.timeZoneAuto ?: timeZoneAuto,
        next.links ?: links, next.linksPrompted ?: linksPrompted, next.customInstructions ?: customInstructions,
        next.displayName ?: displayName, next.model ?: model, next.aiConsent ?: aiConsent, next.rewindAudio ?: rewindAudio,
    )
    /** The same edit for a server without profile links (it rejects the whole patch otherwise). */
    val withoutLinks: ProfileUpdate get() = copy(links = null, linksPrompted = null)
}

@Serializable data class ProfileModelChoice(val id: String? = null) { init { require(id == null || (id.isNotBlank() && id.length <= 256 && '\u0000' !in id)) } }

/** `GET /profile/research`: what Impo found from the user's links (contracts/client-protocol.md). */
@Serializable data class ProfileResearch(
    val status: String = "none",
    val found: Boolean? = null,
    val headline: String? = null,
    val summary: String? = null,
    val facts: List<ProfileResearchFact> = emptyList(),
    val suggestions: List<ProfileResearchSuggestion> = emptyList(),
    val sources: List<ProfileResearchSource> = emptyList(),
    val feedPostId: String? = null,
    val requestedAt: String? = null,
    val completedAt: String? = null,
) {
    enum class Status { NONE, PENDING, RUNNING, COMPLETED, FAILED }
    /** An unknown status from a newer server is treated as none, never as an error. */
    val kind: Status get() = when (status) { "pending" -> Status.PENDING; "running" -> Status.RUNNING; "completed" -> Status.COMPLETED; "failed" -> Status.FAILED; else -> Status.NONE }
    /** Research is still working; clients may poll. */
    val inProgress: Boolean get() = kind == Status.PENDING || kind == Status.RUNNING
}
@Serializable data class ProfileResearchFact(val text: String, val source: String? = null)
@Serializable data class ProfileResearchSuggestion(val title: String, val body: String = "", val prompt: String)
@Serializable data class ProfileResearchSource(val title: String = "", val url: String)

/** The short Power list and full Debug catalog (contracts/model-modes.md). */
@Serializable data class ModelCatalog(
    val power: List<AgentModelChoice> = emptyList(),
    val catalog: List<AgentModelChoice> = emptyList(),
    val admin: Boolean = false,
)
@Serializable data class AgentModelChoice(val id: String, val name: String, val maker: String = "")

/** Freeze this command before the first send and retain it until acceptance is known. */
@Serializable data class MessageCommand(
    val clientMessageId: String,
    val text: String,
    val clientContext: ClientContext? = null,
    @OptIn(kotlinx.serialization.ExperimentalSerializationApi::class)
    @kotlinx.serialization.EncodeDefault(kotlinx.serialization.EncodeDefault.Mode.NEVER)
    val attachmentIds: List<String> = emptyList(),
    @OptIn(kotlinx.serialization.ExperimentalSerializationApi::class)
    @kotlinx.serialization.EncodeDefault(kotlinx.serialization.EncodeDefault.Mode.NEVER)
    val steer: Boolean = false,
    /** A Group member's sticker (contracts/stickers.md): sent on its own, [text] being its emoji for this device. */
    @OptIn(kotlinx.serialization.ExperimentalSerializationApi::class)
    @kotlinx.serialization.EncodeDefault(kotlinx.serialization.EncodeDefault.Mode.NEVER)
    val sticker: String? = null,
    @OptIn(kotlinx.serialization.ExperimentalSerializationApi::class)
    @kotlinx.serialization.EncodeDefault(kotlinx.serialization.EncodeDefault.Mode.NEVER)
    val mentions: List<String> = emptyList(),
) {
    init {
        require(sticker == null || (sticker.isNotBlank() && sticker.length <= 256 && attachmentIds.isEmpty()))
        require(sticker == null || mentions.isEmpty())
        require(clientMessageId.isNotBlank() && clientMessageId.length <= 256 && '\u0000' !in clientMessageId)
        require((text.isNotBlank() || attachmentIds.isNotEmpty()) && text.length <= 32_768 && '\u0000' !in text)
    }
    companion object {
        fun create(text: String, timeZone: String = ZoneId.systemDefault().id, now: Instant = Instant.now(), attachmentIds: List<String> = emptyList()) =
            MessageCommand(UUID.randomUUID().toString(), text, ClientContext(timeZone, wireTimestamp(now)), attachmentIds.toList())
    }
}
@Serializable data class ClientContext(val timeZone: String, val currentDate: String, val file: DriveFileReference? = null)
@Serializable data class MessageReceipt(val messageId: String, val submissionId: String,
    @Serializable(with = SpentUsageOrNull::class) val spentUsage: SpentUsage? = null)
@Serializable data class TaskReceipt(val taskId: String, val conversationId: String, val messageId: String, val submissionId: String)
@Serializable data class ErrorDetail(val code: String, val message: String, val retryable: Boolean = false)
@Serializable data class Submission(
    val submissionId: String, val messageId: String, val status: String,
    val resultCount: Int = 0, val subscriberCount: Int = 0, val version: Int = 0,
    val cancelRequested: Boolean = false, val error: ErrorDetail? = null,
) { val isTerminal get() = status in setOf("completed", "failed", "cancelled") }
data class TaskResultLink(val taskId: String, val title: String, val scheduled: Boolean, val followUp: Boolean = false) {
    val countsAsUnread get() = scheduled && !followUp

    companion object {
        const val PartType = "data-impo-task-result"
        private val uuid = Regex("[0-9a-fA-F]{8}-(?:[0-9a-fA-F]{4}-){3}[0-9a-fA-F]{12}")

        fun fromPart(part: JsonElement): TaskResultLink? {
            val value = part as? JsonObject ?: return null
            if ((value["type"] as? JsonPrimitive)?.contentOrNull != PartType) return null
            val data = value["data"] as? JsonObject ?: return null
            fun field(name: String) = (data[name] as? JsonPrimitive)?.takeIf { it.isString }?.content
            val id = field("taskId")?.takeIf(uuid::matches) ?: return null
            val title = field("title")?.trim()?.takeIf { it.isNotEmpty() } ?: return null
            return TaskResultLink(id, title, field("scheduleId")?.matches(uuid) == true, data["followUp"] == JsonPrimitive(true))
        }
    }
}

@Serializable data class ConversationMessage(
    val id: String, val role: String, val sequence: Int, val text: String,
    val status: String, val createdAt: String? = null, val parts: List<JsonElement> = emptyList(),
    /** Present only when an admin reads the conversation. */
    val usage: MessageUsage? = null,
    /** The run that wrote an assistant message; present only on reads with `usage=true`. */
    val trace: MessageTrace? = null,
    /** Who typed it, on a typed user message of a shared gadget's conversation (contracts/gadget-sharing.md). */
    val author: MessageAuthor? = null,
    val replyError: String? = null,
    val clientMessageId: String? = null,
    /** The sticker id of a Group member's sticker message (contracts/stickers.md); [text] is then its emoji. */
    val sticker: String? = null,
    /** "agent" on a user message sent with Ask Impo (contracts/family-main-chat.md); every member sees its tag. */
    val addressedTo: String? = null,
    /** "unavailable" when the provider could not give this row's body (contracts/message-sync.md, Unavailable bodies). */
    val body: String? = null,
    /** With [body] "unavailable": whether a later read may still find it. */
    val retryable: Boolean? = null,
    /** A voice message: its text is what the person said (history read with `Impo-Message-Sync: 1`). */
    val spoken: Boolean? = null,
    val mentions: List<MessageMention> = emptyList(),
) {
    /** The sticker this user message shows instead of its text; null for an assistant message. */
    val shownSticker: String? get() = sticker?.takeIf { role == "user" && it.isNotBlank() }
    // The parts are decoded once per message value, on first use. A message is immutable and the UI reads these on
    // every list pass, so a getter that decoded each time re-parsed generated UI documents (up to 192 KB) per delta.
    // Delegated properties are not serialized and are not part of equals.
    /** The answer in reading order: its text, with each widget where it was written (contracts/reply-parts.md, Widgets). */
    val answer: List<AnswerSegment> by decoded { if (role == "assistant") answerSegments(text) else emptyList() }
    /** The answer as plain text for copy, share and quoting: a widget is its summary. */
    val readableText: String by decoded { if (role == "assistant" && text.contains("impo-widget", ignoreCase = true)) readableAnswer(answer) else text }
    val browserCards: List<BrowserCard> by decoded { if (role == "assistant") BrowserCard.unique(parts.mapNotNull(BrowserCard::fromPart)) else emptyList() }
    val actions: List<ClientAction> by decoded { if (role == "assistant") parts.mapNotNull(ClientAction::fromPart).distinctBy { it.id } else emptyList() }
    /** Files delivered with an assistant reply, from its `data-instant-file` parts. */
    val files: List<DeliveredFile> by decoded { parts.mapNotNull { part ->
        val value = part as? JsonObject ?: return@mapNotNull null
        if ((value["type"] as? JsonPrimitive)?.contentOrNull != "data-instant-file") null else DeliveredFile.from(value["data"])
    }.distinctBy { it.fileId } }
    val driveFile: DriveFileReference? by decoded { if (role == "user") parts.firstNotNullOfOrNull(DriveFileReference::fromPart) else null }
    val voiceNote: VoiceNote? by decoded { if (role == "user") parts.firstNotNullOfOrNull(VoiceNote::fromPart) else null }
    val taskResult: TaskResultLink? by decoded {
        if (role == "assistant" && status == "completed" && body != "unavailable") parts.firstNotNullOfOrNull(TaskResultLink::fromPart) else null
    }
    /** Where a gadget conversation message came from (contracts/gadget-conversation.md); null for an ordinary message or an unknown origin. */
    val gadget: GadgetOrigin? by decoded { parts.firstNotNullOfOrNull(GadgetOrigin::fromPart) }
    /** A Call that ended, on a Main Chat user message (contracts/client-protocol.md, Call). */
    val call: CallRecord? by decoded { parts.firstNotNullOfOrNull(CallRecord::fromPart) }
    /**
     * A reply with nothing to show has no row (contracts/outgoing-delivery.md): one still running before its first
     * content, which Thinking… stands for, or one that finished empty because the gadget stayed quiet. A failed or
     * stopped reply, and one whose body the server could not read, always keeps its row for its notice.
     */
    val isEmptyReply: Boolean get() = role == "assistant" && status != "failed" && status != "cancelled" && body != "unavailable" && text.isBlank() &&
        files.isEmpty() && actions.isEmpty() && browserCards.isEmpty() && taskResult == null
    /**
     * The run this message starts may end with nothing to show: the agent may stay quiet after a gadget
     * event or a Live session (contracts/gadget-conversation.md, Agent behaviour).
     */
    val startsQuietRun: Boolean get() = role == "user" && gadget.let { it is GadgetOrigin.Event || it is GadgetOrigin.LiveSession }
}
private fun <T> decoded(decode: () -> T): Lazy<T> = lazy(LazyThreadSafetyMode.PUBLICATION, decode)
/** The `data-impo-gadget` part of a gadget conversation message. */
sealed interface GadgetOrigin {
    /** A user message the person said to the gadget; its text is the transcript. */
    data object Voice : GadgetOrigin
    /** A user message for a gadget event; its text is [label]. */
    data class Event(val name: String, val label: String) : GadgetOrigin
    /** A Live session that ended; the user message has no text. */
    data class LiveSession(val startedAt: Instant, val endedAt: Instant, val transcript: List<LiveLine>) : GadgetOrigin {
        /** Whole minutes, at least one. */
        val minutes: Long get() = maxOf(1L, Math.round(java.time.Duration.between(startedAt, endedAt).toMillis() / 60_000.0))
    }
    /** An assistant reply the gadget spoke. */
    data object Spoken : GadgetOrigin
    /** One line of a Live transcript; [fromPerson] is false for the gadget. */
    data class LiveLine(val fromPerson: Boolean, val text: String)
    companion object {
        const val PartType = "data-impo-gadget"
        fun fromPart(value: JsonElement): GadgetOrigin? {
            val part = value as? JsonObject ?: return null
            if ((part["type"] as? JsonPrimitive)?.contentOrNull != PartType) return null
            val data = part["data"] as? JsonObject ?: return null
            fun JsonObject.text(key: String) = (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.content
            fun instant(key: String) = data.text(key)?.let { runCatching { Instant.parse(it) }.getOrNull() }
            return when (data.text("origin")) {
                "voice" -> Voice
                "spoken" -> Spoken
                "event" -> Event(data.text("name") ?: return null, data.text("label") ?: return null)
                "live_session" -> LiveSession(instant("startedAt") ?: return null, instant("endedAt") ?: return null,
                    (data["transcript"] as? kotlinx.serialization.json.JsonArray).orEmpty().mapNotNull { line ->
                        val item = line as? JsonObject ?: return@mapNotNull null
                        val text = item.text("text") ?: return@mapNotNull null
                        when (item.text("who")) { "person" -> LiveLine(true, text); "gadget" -> LiveLine(false, text); else -> null }
                    })
                else -> null
            }
        }
    }
}
/**
 * The small JPEG an uploading client made of an image (contracts/attachments.md, Images): at most
 * [MAX_PIXELS] per side. Thumbnails load it instead of the original.
 */
@Serializable data class ImagePreview(val fileId: String, val width: Int, val height: Int) {
    companion object {
        /** A preview's longer side at most. */
        const val MAX_PIXELS = 640
        private val fileIdPattern = Regex("[A-Za-z0-9_-]{1,256}")
        /** A `DeliveredFile.preview` value, or null when it is missing or malformed, so the original is loaded. */
        fun from(value: JsonElement?): ImagePreview? {
            val data = value as? JsonObject ?: return null
            val fileId = (data["fileId"] as? JsonPrimitive)?.takeIf { it.isString }?.content?.takeIf { fileIdPattern.matches(it) } ?: return null
            fun side(key: String) = (data[key] as? JsonPrimitive)?.takeIf { !it.isString }?.intOrNull?.takeIf { it in 1..MAX_PIXELS }
            return ImagePreview(fileId, side("width") ?: return null, side("height") ?: return null)
        }
    }
}

/** A file an assistant reply delivered; download it with [ImpoClient.downloadFile]. */
@Serializable data class DeliveredFile(val fileId: String, val name: String, val mediaType: String, val sizeBytes: Long, val preview: ImagePreview? = null,
    val video: AttachmentVideo? = null) {
    /** One safe path component: the server name without separators or a leading dot. */
    val localName: String get() = name.filterNot { it.isISOControl() }.replace('/', '_').replace('\\', '_').replace(':', '_').trim { it == '.' || it.isWhitespace() }.ifEmpty { "file" }
    /** The preview as a file to download or cache, or null when this image has none. */
    val previewFile: DeliveredFile? get() = preview?.let { DeliveredFile(it.fileId, PREVIEW_NAME, "image/jpeg", UNKNOWN_SIZE) }
    fun part(): JsonObject = buildJsonObject {
        put("type", "data-instant-file"); put("id", fileId)
        put("data", buildJsonObject {
            put("schemaVersion", 1); put("fileId", fileId); put("name", name); put("mediaType", mediaType); put("sizeBytes", sizeBytes)
            preview?.let { put("preview", buildJsonObject { put("fileId", it.fileId); put("width", it.width); put("height", it.height) }) }
            video?.let { put("video", buildJsonObject { put("durationMs", it.durationMs); put("width", it.width); put("height", it.height) }) }
        })
    }
    companion object {
        /** The size of a file whose length is known only once it arrives, such as a card picture ([CardMedia.file]). */
        const val UNKNOWN_SIZE = -1L
        /** The local name of every preview, so a cached copy and a download land in the same place. */
        const val PREVIEW_NAME = "preview.jpg"
        /** Schema version 1 data, or null for anything that is not a usable file. */
        fun from(data: JsonElement?): DeliveredFile? {
            val value = data as? JsonObject ?: return null
            fun text(key: String) = (value[key] as? JsonPrimitive)?.takeIf { it.isString }?.content
            if ((value["schemaVersion"] as? JsonPrimitive)?.intOrNull != 1) return null
            val fileId = text("fileId")?.takeIf { it.isNotEmpty() } ?: return null
            val name = text("name")?.takeIf { it.isNotEmpty() } ?: return null
            val size = (value["sizeBytes"] as? JsonPrimitive)?.takeIf { !it.isString }?.longOrNull?.takeIf { it >= 0 } ?: return null
            return DeliveredFile(fileId, name, text("mediaType") ?: return null, size, ImagePreview.from(value["preview"]), AttachmentVideo.from(value["video"]))
        }
    }
}
@Serializable data class ActiveSubmission(val submissionId: String, val messageId: String, val status: String)
@Serializable data class ConversationPage(
    val conversationId: String, val messages: List<ConversationMessage>,
    val activeSubmissions: List<ActiveSubmission> = emptyList(), val hasMore: Boolean = false,
    // A page read backward from NEWEST_SEQUENCE through an empty conversation continues near 2^53, beyond Int.
    val nextAfterSequence: Long = 0, val nextBeforeSequence: Long = 0,
)
@Serializable data class TaskConversationPage(
    val taskId: String, val title: String, val conversationId: String,
    val messages: List<ConversationMessage>, val activeSubmissions: List<ActiveSubmission> = emptyList(),
    val hasMore: Boolean = false, val nextAfterSequence: Long = 0, val nextBeforeSequence: Long = 0,
    /** Present only when the conversation was branched from a Main Chat reply (`contracts/branches.md`). */
    val branch: ConversationBranch? = null,
    /** Present only for a gadget conversation shared with at least one member (contracts/gadget-sharing.md). */
    val access: ConversationAccess? = null,
)
/** Where a branch started and its summary; [status] is `summarizing`, `ready` or `failed`. */
@Serializable data class ConversationBranch(
    val sourceMessageId: String = "", val status: String = "summarizing",
    val summary: String? = null, val excerpt: String = "",
)
@Serializable internal data class BranchReceipt(val taskId: String)
/** A public link to one reply, Rewind Note or Today post (`contracts/shares.md`); [kind] is `reply`, `rewind` or `post`. */
@Serializable data class ShareLink(val id: String, val url: String, val title: String, val createdAt: String, val kind: String = "reply",
    /** How many files of a shared reply are not in the link; null when the server does not say. */
    val omittedFiles: Int? = null)
@Serializable internal data class ShareLinkResponse(val share: ShareLink)
@Serializable internal data class ShareLinksResponse(val shares: List<ShareLink> = emptyList())
@Serializable data class TaskSummary(
    val taskId: String, val conversationId: String, val title: String, val status: String,
    val createdAt: String, val updatedAt: String? = null,
    val lastRunStartedAt: String? = null, val lastRunCompletedAt: String? = null,
    /** The Trigger whose run created this conversation; null for an ordinary conversation. */
    val scheduleId: String? = null,
    /** Who started it, in a Family context only (contracts/family.md). */
    val author: MessageAuthor? = null,
)
@Serializable data class BriefLocation(val city: String, val country: String, val capturedAt: String, val source: String? = null)
/** Today settings: one Feed switch. `enabled` turns Scheduling's posts on or off; a missing value means on. */
@Serializable data class BriefSettings(val enabled: Boolean = true)
@Serializable data class FeedTaskSource(val briefId: String, val cardId: String)
@Serializable data class BriefAction(val id: String, val kind: String, val target: String, val label: String, val prompt: String? = null, val feedSource: FeedTaskSource? = null)
@Serializable internal data class BriefActionResponse(val action: BriefAction)
@Serializable data class BriefLink(val title: String, val url: String)
/**
 * A picture on a card (contracts/moments.md, The post): a delivered image, loaded as chat loads one with
 * [ImpoClient.downloadFile]. [width] and [height] are its pixel size when the server knows it.
 */
@Serializable data class CardMedia(val fileId: String, val mediaType: String, val alt: String = "", val width: Int? = null, val height: Int? = null) {
    /** The picture as a delivered file, named like a generated image (`image-<8 hex>.<ext>`); its size is unknown. */
    val file: DeliveredFile get() = DeliveredFile(fileId, "image-${fileId.takeLast(8)}.${extension(mediaType)}", mediaType, DeliveredFile.UNKNOWN_SIZE)
    /** Width over height from the given size, or null when the size is not given. */
    val aspectRatio: Float? get() = if (width != null && height != null && width > 0 && height > 0) width.toFloat() / height else null
    companion object {
        const val MAX_ITEMS = 9
        private val fileIdPattern = Regex("[A-Za-z0-9_-]{1,256}")
        /** A card's `media`: its image items with a usable file ID, each file once, at most [MAX_ITEMS]; anything else is empty. */
        fun list(value: JsonElement?): List<CardMedia> =
            (value as? JsonArray).orEmpty().mapNotNull(::from).distinctBy { it.fileId }.take(MAX_ITEMS)
        /** One media item, or null when it is not an image with a usable file ID. A missing or odd `alt`, width or height is left out. */
        fun from(value: JsonElement): CardMedia? {
            val item = value as? JsonObject ?: return null
            fun text(key: String) = (item[key] as? JsonPrimitive)?.takeIf { it.isString }?.content
            fun size(key: String) = (item[key] as? JsonPrimitive)?.takeIf { !it.isString }?.intOrNull?.takeIf { it > 0 }
            val fileId = text("fileId")?.takeIf { fileIdPattern.matches(it) } ?: return null
            val mediaType = text("mediaType")?.trim()?.takeIf { it.substringBefore(';').trim().lowercase().startsWith("image/") } ?: return null
            return CardMedia(fileId, mediaType, text("alt")?.trim().orEmpty(), size("width"), size("height"))
        }
        private fun extension(mediaType: String): String =
            when (val subtype = mediaType.substringBefore(';').substringAfter('/').substringBefore('+').trim().lowercase()) {
                "jpeg" -> "jpg"
                else -> subtype.filter { it in 'a'..'z' || it in '0'..'9' }.take(8).ifEmpty { "img" }
            }
    }
}
/** Decodes `media` with [CardMedia.list], so a malformed item never fails the card or its page. */
object CardMediaListSerializer : KSerializer<List<CardMedia>> {
    private val list = ListSerializer(CardMedia.serializer())
    override val descriptor: SerialDescriptor = list.descriptor
    override fun serialize(encoder: Encoder, value: List<CardMedia>) = list.serialize(encoder, value)
    override fun deserialize(decoder: Decoder): List<CardMedia> =
        (decoder as? JsonDecoder)?.let { CardMedia.list(it.decodeJsonElement()) } ?: list.deserialize(decoder)
}
@Serializable data class BriefCard(
    val style: String, val eyebrow: String, val title: String, val body: String,
    val bullets: List<String> = emptyList(), val sourceIds: List<String> = emptyList(),
    val links: List<BriefLink> = emptyList(),
    val id: String? = null, val type: String? = null, val expiresAt: String? = null, val action: BriefAction? = null,
    /** One card is one thing (contracts/brief.md). A card with an [intent] is an app item with its own check mark. */
    val kind: String? = null, val intent: String? = null,
    val completed: Boolean = false, val revision: Int = 0,
    /** A card the user starred (contracts/brief.md, Discuss and Star). */
    val starred: Boolean = false,
    /** Pictures shown above the card's text (contracts/moments.md, Card version 5); empty when absent. */
    @Serializable(with = CardMediaListSerializer::class) val media: List<CardMedia> = emptyList(),
)
@Serializable data class BriefStarState(val status: String, val starred: Boolean)
@Serializable data class BriefItemState(val id: String, val completed: Boolean, val revision: Int)
/** A Feed post is its cards only, with no headline or summary of its own. */
@Serializable data class BriefContent(val cards: List<BriefCard>)
@Serializable data class BriefSource(
    val id: String, val kind: String, val recordId: String, val title: String,
    val occurredAt: String, val version: String, val occurredLocalDate: String? = null,
    val text: String? = null, val location: EchoLocationContext? = null,
)
@Serializable data class Brief(
    val id: String, val localDate: String, val timeZone: String, val kind: String,
    val label: String, val scheduledAt: String, val createdAt: String, val status: String,
    /** Who posted it: impo, rewind, trigger, profile or connection (contracts/brief.md, Origin). */
    val origin: String = "impo",
    val completedAt: String? = null, val content: BriefContent? = null, val errorCode: String? = null,
    val inputCutoff: String? = null, val inputTruncated: Boolean = false,
    val sources: List<BriefSource> = emptyList(),
) { val visibleContent get() = content.takeIf { status == "completed" } }
@Serializable data class BriefPage(val briefs: List<Brief>, val nextCursor: String? = null)
@Serializable data class Memory(
    val id: String, val content: String, val categories: List<String>, val sourceIds: List<String>,
    val createdAt: String, val updatedAt: String, val expiresAt: String? = null,
)
@Serializable data class MemorySummary(val total: Int, val categories: Map<String, Int>)
@Serializable data class MemoryPage(val memories: List<Memory>, val nextCursor: String? = null)
@Serializable data class ConnectorStatus(val status: String, val email: String? = null, val expiresAt: String? = null)
/** A tool of a custom MCP server that Impo cannot use (contracts/custom-connectors.md). */
@Serializable data class SkippedTool(val name: String, val reason: String = "")
@Serializable data class Connector(
    val toolkit: String, val name: String, val status: String, val featured: Boolean = false,
    val description: String? = null, val logoURL: String? = null, val email: String? = null,
    val expiresAt: String? = null,
    val id: String? = null, val kind: String? = null, val revision: Int? = null,
    val url: String? = null, val authType: String? = null, val headerNames: List<String> = emptyList(),
    val toolCount: Int? = null, val testedAt: String? = null, val pendingEdit: Boolean = false, val error: String? = null,
    val author: MessageAuthor? = null,
    val skippedTools: List<SkippedTool> = emptyList(),
) {
    val isCustom get() = kind == "custom_mcp"
    /** A connection that worked and now needs reconnecting (contracts/client-protocol.md, Needs attention). */
    val needsReconnect get() = status == "expired"
}

/**
 * `GET /connectors`: the server lists connections that need reconnecting first and counts them in
 * [expired]; the app shows that number and never counts on its own (contracts/client-protocol.md, Needs attention).
 */
@Serializable data class ConnectorShelf(val connectors: List<Connector>, val expired: Int, val customAvailable: Boolean = false, val catalogUnavailable: Boolean = false)


/** Memory-only input. Never persist or log credentials. */
@Serializable data class CustomConnectorDraft(
    val requestId: String, val name: String, val authType: String, val expectedRevision: Int? = null,
    val url: String? = null, val bearer: String? = null, val headers: Map<String, String>? = null,
)
@Serializable data class CustomConnectorControl(val connector: Connector, val redirectURL: String? = null)
@Serializable data class ConnectorAuthorization(val redirectURL: String, val expiresAt: String)
@Serializable data class EchoLocationSpan(
    val from: String, val to: String, val capturedAt: String, val accuracyMeters: Double,
    val source: String = "device", val granularity: String, val city: String, val country: String,
    val district: String? = null,
)
@Serializable data class EchoLocationContext(
    val spans: List<EchoLocationSpan> = emptyList(), val label: String? = null,
    val source: String? = null, val truncated: Boolean = false,
)
@Serializable data class EchoRecord(
    val id: String, val clientSegmentId: String, val sessionId: String? = null, val startedAt: String, val endedAt: String,
    val status: String, val transcript: String = "", val model: String? = null,
    val error: ErrorDetail? = null, val batchId: String? = null, val segmentCount: Int? = null,
    val audioMilliseconds: Int? = null, val cursor: String? = null, val location: EchoLocationContext? = null,
    val utterances: List<EchoUtterance> = emptyList(), val speakerReview: EchoSpeakerReview? = null,
) {
    val readableTranscript: String get() {
        val hidden = speakerReview?.excludedUtteranceIds.orEmpty().toSet()
        if (utterances.isEmpty()) return if (hidden.isEmpty()) transcript else ""
        return utterances.filterNot { it.id in hidden }.map { it.text }.filter(String::isNotBlank).joinToString("\n\n")
    }
}
@Serializable data class EchoUtterance(val id: String, val speaker: String? = null, val startMs: Int, val endMs: Int, val text: String)
@Serializable data class EchoSpeakerReview(
    val revision: Int = 0, val status: String = "unconfirmed", val selfSpeakerIds: List<String> = emptyList(),
    val excludedUtteranceIds: List<String> = emptyList(),
) {
    fun includes(turn: EchoUtterance): Boolean = status == "confirmed" && turn.speaker in selfSpeakerIds && turn.id !in excludedUtteranceIds
}
@Serializable data class EchoPage(val segments: List<EchoRecord>, val nextCursor: String? = null, val previousCursor: String? = null)
@Serializable data class EchoTimelineDay(val date: String, val ids: List<String>)
@Serializable data class EchoTimeline(val timeZone: String, val days: List<EchoTimelineDay>)
@Serializable data class EchoCalendarDay(val date: String, val count: Int)
@Serializable data class EchoCalendar(val timeZone: String, val days: List<EchoCalendarDay>)
@Serializable data class AudioItem(
    val segmentId: String, val startedAt: String, val endedAt: String, val mimeType: String,
    val audio: String, val locations: List<EchoLocationSpan>? = null,
)
@Serializable data class SealedBatch(val batchId: String, val streamId: String, val sequence: Int, val sessionId: String, val items: List<AudioItem>)
@Serializable data class ManifestItem(
    val segmentId: String, val startedAt: String, val endedAt: String, val mimeType: String,
    val audioBytes: Int, val locations: List<EchoLocationSpan>? = null,
)
@Serializable data class ManifestBatch(val batchId: String, val streamId: String, val sequence: Int, val sessionId: String, val items: List<ManifestItem>)
@Serializable data class UploadManifest(val batch: ManifestBatch, val sha256: String, val byteLength: Int)
@Serializable data class BatchReceipt(val batchId: String, val streamId: String, val sequence: Int, val status: String)
@Serializable data class UploadTicket(
    val status: String, val url: String? = null, val headers: Map<String, String> = emptyMap(),
    val expiresAt: String? = null, val receipt: BatchReceipt? = null,
)
@Serializable data class BatchStatus(
    val batchId: String, val sequence: Int, val status: String,
    val error: ErrorDetail? = null, val updatedAt: String? = null,
)
@Serializable data class RegisteredDevice(val deviceId: String)
@Serializable data class DeviceInvocation(
    val invocationId: String, val toolCallId: String, val deviceId: String,
    val expiresAt: String, val toolName: String, val input: JsonElement,
    /** The owner whose turn asked (contracts/family.md, Devices); a file for its result is uploaded for that owner. */
    val ownerId: String? = null,
)
@Serializable data class ToolClaim(val executionId: String, val expiresAt: String)
@Serializable data class DeviceResult(
    val deviceId: String, val executionId: String, val success: Boolean,
    val output: JsonElement? = null, val error: String? = null,
) {
    init { require(if (success) output != null && error == null else output == null && !error.isNullOrBlank() && error.length <= 4096) }
}
@Serializable data class ToolResultReceipt(val accepted: Boolean, val duplicate: Boolean)
@Serializable internal data class TasksResponse(val tasks: List<TaskSummary>)
@Serializable internal data class SettingsResponse(val settings: BriefSettings? = null)
@Serializable internal data class InvocationsResponse(val invocations: List<DeviceInvocation>)
@Serializable internal data class SegmentResponse(val segment: EchoRecord)
@Serializable internal data class StatusResponse(val status: String)
@Serializable data class AccountDeletionChallenge(val challengeId: String, val token: String, val expiresAt: String)
@Serializable data class AccountDeletionReceipt(val requestId: String, val status: String, val requestedAt: String, val receiptToken: String? = null, val appleManualRevocationRequired: Boolean = false)

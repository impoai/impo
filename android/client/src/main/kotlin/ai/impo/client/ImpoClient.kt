package ai.impo.client

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.launch
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.job
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.*
import okhttp3.Call
import okhttp3.Callback
import okhttp3.ConnectionPool
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.ResponseBody.Companion.toResponseBody
import okhttp3.Response
import java.io.File
import java.io.IOException
import java.util.UUID
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resumeWithException

val ProtocolJson = Json { ignoreUnknownKeys = true; explicitNulls = false; encodeDefaults = true }
/** The server's upper bound for `beforeSequence` (JavaScript's largest safe integer): the newest page. */
const val NEWEST_SEQUENCE = 9007199254740991L
internal const val SYNC_READ_TIMEOUT_SECONDS = 75L
private const val STORY_SERVICE = "https://impo-story-internal-26.cctools.workers.dev/v1"
/**
 * The Feed card shape this client reads: flat cards (version 4) with `media` (version 5, contracts/moments.md) and
 * game cards whose action is `open_game` (version 6, contracts/mini-games.md).
 */
const val CARD_VERSION = "6"
/** The largest delivered file this client downloads. */
const val MAX_DOWNLOAD_BYTES = 104_857_600L

data class SessionToken(val accountId: String, val value: String) {
    init { require(accountId.isNotBlank()); require(value.isNotBlank() && value.none { it == '\r' || it == '\n' }) }
    override fun toString() = "SessionToken(accountId=$accountId, value=<redacted>)"
}
interface TokenProvider {
    suspend fun token(): SessionToken
    suspend fun refresh(rejected: SessionToken): SessionToken
    /**
     * The account these tokens are for, from the login this device keeps, so no token and no network are needed; it
     * throws [AccountChangedException] once that login is no longer the shown one. Null: only [token] can say.
     */
    fun keptAccountId(): String? = null
}
class StaticTokenProvider(private val value: String, private val accountId: String = "local-development") : TokenProvider {
    override suspend fun token() = SessionToken(accountId, value)
    override suspend fun refresh(rejected: SessionToken) = token()
}
class AccountChangedException : CancellationException("The signed-in account changed")
class ApiException(
    val statusCode: Int, val code: String, override val message: String, val retryable: Boolean = false,
    val requestId: String? = null, val retryAfter: String? = null,
    val serverMessage: String? = message,
    val currentDriveVersion: DriveVersion? = null,
) : IOException(message)
class ProtocolException(message: String) : IOException(message)

/** Application transport only. A stream subscription never owns or cancels server execution. */
class ImpoClient(
    baseUrl: String,
    private val tokenProvider: TokenProvider,
    allowInsecureLocalhost: Boolean = false,
    httpClient: OkHttpClient = OkHttpClient.Builder().connectTimeout(20, TimeUnit.SECONDS).readTimeout(60, TimeUnit.SECONDS).build(),
    /**
     * The active owner, sent as `Impo-Owner` on every request (contracts/family.md, Active context); null is the
     * person's Personal context and sends no header. A client acts for one owner: a switch makes a new client.
     */
    val owner: String? = null,
    private val language: () -> String = { "en-US" },
    /**
     * True while this app shows Main Chat and its previews from its message sync store (contracts/message-sync.md,
     * Local store and screen reads): `GET /contexts`, `/read-state` and `/conversation` then send `Impo-Message-Sync: 1`,
     * so the lists leave out `lastMessage` and history marks a body it could not read. Asked at each request.
     */
    val localMainChat: () -> Boolean = { false },
) {
    private val tokens = tokenProvider
    private val insecureLocalhost = allowInsecureLocalhost
    private val transport = httpClient
    /**
     * The same login acting for another owner, e.g. a device upload for a turn of [ownerId] (contracts/family.md,
     * Devices). It has no 403 hook: a refusal there never moves this client's own context.
     */
    fun forOwner(ownerId: String?): ImpoClient = if (ownerId == null || ownerId == owner) this
        else ImpoClient(base.toString(), tokens, insecureLocalhost, transport, ownerId, language, localMainChat).also { it.askUsage = askUsage }
    /**
     * The same account without `Impo-Owner`: for what belongs to the person in any space (creating a Family,
     * invites, joining by code, the context list; contracts/family.md, Several Families).
     */
    fun personal(): ImpoClient = if (owner == null) this
        else ImpoClient(base.toString(), tokens, insecureLocalhost, transport, null, language, localMainChat).also { it.askUsage = askUsage }
    private val base = baseUrl.toHttpUrl().also { validateBaseUrl(it, allowInsecureLocalhost) }
    init { owner?.let { require(it.isNotBlank() && it.length <= 64 && it.none { c -> c == '\r' || c == '\n' }) { "Invalid owner" } } }
    /** Debug mode: conversation reads ask for each reply's usage (contracts/message-actions.md). */
    @Volatile var askUsage = false
    /** Called with the resource a first-page read answers and its `Impo-Data-Version` (contracts/sync.md, Stale answers). */
    @Volatile var onDataVersion: ((String, Long) -> Unit)? = null
    /** Called when a request is refused for want of AI consent (contracts/client-protocol.md, AI data consent). */
    @Volatile var onAiConsentRequired: (() -> Unit)? = null
    /** Called when the server refuses [owner] with 403 `owner_unavailable` (contracts/family.md): fall back to Personal. */
    @Volatile var onOwnerUnavailable: (() -> Unit)? = null
    private val http = NetworkTraffic.shared.install(httpClient.newBuilder()).followRedirects(false).followSslRedirects(false).retryOnConnectionFailure(false).build()
    // Browsers/background pauses can outlive server keep-alive. Only reads may
    // transparently recover a stale pooled connection; commands keep their explicit retry policy.
    private val queryHttp = http.newBuilder().retryOnConnectionFailure(true).build()
    /**
     * `PUT /read-state/…` and `PUT /presence/…` say where this device stands: forward only or latest wins, so the same
     * report sent twice changes nothing. Like a read, each recovers a pooled connection the server has closed.
     */
    private val repeatableReports = setOf("read-state", "presence")
    /**
     * `POST /mini-games/games/<id>/play` answers a ticket and changes nothing. Like a read, it recovers a pooled
     * connection the server has closed, so a game still opens after the app waited on its list.
     */
    private fun ticketRead(method: String, path: List<String>): Boolean =
        method == "POST" && path.size == 4 && path[0] == "mini-games" && path[1] == "games" && path[3] == "play"
    // `GET /events` sends a keepalive every 25 s; a read that waits longer than three of them is a broken stream.
    private val completionHttp by lazy { http.newBuilder().readTimeout(610, TimeUnit.SECONDS).build() }
    private val customConnectorHttp = http.newBuilder().readTimeout(160, TimeUnit.SECONDS).build()
    private val eventsHttp = http.newBuilder().readTimeout(SYNC_READ_TIMEOUT_SECONDS, TimeUnit.SECONDS).build()
    private val freshConnectionHttp by lazy { http.newBuilder().connectionPool(ConnectionPool(0, 1, TimeUnit.SECONDS)).build() }
    // Deliberately independent: no application interceptors, cookies, authenticator or credentials.
    private val uploadHttp = NetworkTraffic.shared.install(OkHttpClient.Builder()).followRedirects(false).followSslRedirects(false)
        .connectTimeout(20, TimeUnit.SECONDS).readTimeout(120, TimeUnit.SECONDS).writeTimeout(120, TimeUnit.SECONDS).build()
    private val insecureLocalUploads = allowInsecureLocalhost
    private val refreshMutex = Mutex()
    private val boundAccount = java.util.concurrent.atomic.AtomicReference<String?>(null)

    /**
     * The account this client acts for. Asks the kept login first ([TokenProvider.keptAccountId]), so kept state
     * shows offline and while sign-in is still starting; a token is read only when the provider cannot say.
     */
    suspend fun currentAccountId(): String {
        val kept = tokenProvider.keptAccountId() ?: return checkedSession().accountId
        boundAccount.compareAndSet(null, kept)
        if (boundAccount.get() != kept) throw AccountChangedException()
        return kept
    }
    suspend fun deviceRecoveries(): List<DeviceRecovery> = get<DeviceRecoveriesResponse>(listOf("device-recoveries")).recoveries
    suspend fun continueDeviceRecovery(id: String, deviceId: String, clientMessageId: String): DeviceRecoveryContinuation =
        send("POST", listOf("device-recoveries", identifier(id), "continue"), buildJsonObject {
            put("deviceId", identifier(deviceId)); put("clientMessageId", identifier(clientMessageId))
        }, expected = 202)
    suspend fun cancelDeviceRecovery(id: String): DeviceRecovery =
        send<DeviceRecoveryResponse>("POST", listOf("device-recoveries", identifier(id), "cancel"), buildJsonObject {}).recovery
    /** A new conversation from a finished Main Chat reply (`contracts/branches.md`); a retry with the same [clientRequestId] gets the same one. */
    suspend fun branchMessage(messageId: String, clientRequestId: String): String =
        send<BranchReceipt>("POST", listOf("conversation", "messages", identifier(messageId), "branch"), buildJsonObject {
            put("clientRequestId", identifier(clientRequestId))
        }).taskId
    /** A public link to a finished reply (`contracts/shares.md`); sharing it again returns the same link. */
    suspend fun shareReply(messageId: String): ShareLink =
        send<ShareLinkResponse>("POST", listOf("messages", identifier(messageId), "share"), buildJsonObject {}).share
    /** A public link to a Rewind Note; the Note id is its session id. */
    suspend fun shareRewind(noteId: String): ShareLink =
        send<ShareLinkResponse>("POST", listOf("echo", "notes", identifier(noteId), "share"), buildJsonObject {}).share
    /** A public link to a Today post. */
    suspend fun sharePost(briefId: String): ShareLink =
        send<ShareLinkResponse>("POST", listOf("today", "briefs", identifier(briefId), "share"), buildJsonObject {}).share
    /** The account's links, newest first. */
    suspend fun shares(): List<ShareLink> = get<ShareLinksResponse>(listOf("shares")).shares
    /** Stops a link: it answers 404 from then on. */
    suspend fun stopSharing(id: String) = sendNoContent("DELETE", listOf("shares", identifier(id)))
    suspend fun messageFeedback(messageId: String): MessageFeedbackResponse = get(listOf("messages", identifier(messageId), "feedback"))
    suspend fun submitMessageFeedback(messageId: String, rating: String, clientRequestId: String): MessageFeedbackResponse =
        send("POST", listOf("messages", identifier(messageId), "feedback"), buildJsonObject {
            put("rating", rating); put("clientRequestId", clientRequestId)
        })
    suspend fun replyMap(messageId: String, places: List<String>, dark: Boolean = false): ByteArray = withContext(Dispatchers.IO) {
        val session = checkedSession()
        val body = buildJsonObject { put("places", JsonArray(places.map(::JsonPrimitive))) }
        val call = request("POST", listOf("messages", identifier(messageId), "map"), body, emptyMap())
            .newBuilder().header("Impo-Map-Appearance", if (dark) "dark" else "light").build()
        val bytes = authorizedResponse(call, session).response.use { response ->
            if (response.code != 200) throw decodeError(response)
            val source = response.body ?: throw ProtocolException("Missing map")
            val limit = 2L * 1024 * 1024
            if (source.contentType()?.let { it.type == "image" && it.subtype == "png" } != true ||
                source.contentLength() > limit || source.source().request(limit + 1)) throw ProtocolException("Invalid map")
            source.bytes()
        }
        assertAccount(session)
        bytes
    }

    suspend fun messageSpeech(messageId: String): MessageSpeech = send("POST", listOf("messages", identifier(messageId), "speech"), buildJsonObject {})
    /** The absolute address of a [MessageSpeech.url]; only this API's own speech links are accepted. */
    fun speechUrl(speech: MessageSpeech): String {
        val path = speech.url.takeIf { it.startsWith("/api/v1/speech/") && !it.contains("..") && !it.contains('?') && !it.contains('#') }
            ?: throw ProtocolException("Unexpected speech link")
        return base.newBuilder().apply {
            if (base.encodedPath.endsWith('/')) removePathSegment(base.pathSegments.lastIndex)
            addEncodedPathSegments(path.removePrefix("/"))
        }.build().toString()
    }
    suspend fun prepareAccountDeletion(): AccountDeletionChallenge = send("POST", listOf("account", "deletion-challenge"), buildJsonObject {})
    suspend fun deleteAccount(challenge: AccountDeletionChallenge, confirmation: String): AccountDeletionReceipt =
        send("DELETE", listOf("account"), buildJsonObject {
            put("challengeId", challenge.challengeId); put("token", challenge.token); put("confirmation", confirmation)
        }, expected = 202)
    suspend fun accountDeletionStatus(requestId: String): AccountDeletionReceipt = get(listOf("account", "deletions", identifier(requestId)))
    suspend fun notificationPreferences(): NotificationPreferences = get(listOf("notifications", "settings"))
    private fun scheduleBody(value: ScheduledTaskInput): MutableMap<String, JsonElement> {
        val body = ProtocolJson.encodeToJsonElement(value).jsonObject.toMutableMap()
        val schedule = ProtocolJson.encodeToJsonElement(value.schedule).jsonObject.toMutableMap()
        schedule["runAt"] = value.schedule.runAt?.let(::JsonPrimitive) ?: JsonNull
        schedule["time"] = value.schedule.time?.let(::JsonPrimitive) ?: JsonNull
        body["schedule"] = JsonObject(schedule)
        return body
    }
    suspend fun scheduledTasks(): List<ScheduledTask> = get<ScheduledTasksResponse>(listOf("scheduled-tasks")).schedules
    suspend fun scheduledTask(id: String): ScheduledTask = get(listOf("scheduled-tasks", identifier(id)))
    suspend fun createScheduledTask(value: ScheduledTaskInput, clientRequestId: String): ScheduledTask {
        val body = scheduleBody(value)
        body["clientRequestId"] = JsonPrimitive(clientRequestId)
        return send("POST", listOf("scheduled-tasks"), JsonObject(body), expected = 201)
    }
    suspend fun updateScheduledTask(id: String, revision: String, value: ScheduledTaskInput): ScheduledTask {
        val body = scheduleBody(value)
        body["revision"] = JsonPrimitive(revision)
        return send("PUT", listOf("scheduled-tasks", identifier(id)), JsonObject(body))
    }
    suspend fun deleteScheduledTask(id: String, revision: String) {
        send<ScheduleDeletionReceipt>("DELETE", listOf("scheduled-tasks", identifier(id)), buildJsonObject { put("revision", revision) })
    }
    suspend fun scheduledTaskRuns(id: String, before: String? = null): ScheduledTaskRunPage = get(listOf("scheduled-tasks", identifier(id), "runs"), query("before" to before))
    suspend fun updateNotificationPreference(category: String, enabled: Boolean): NotificationPreferences {
        require(category in NotificationPreferences.categories)
        return send("PATCH", listOf("notifications", "settings"), buildJsonObject { put(category, enabled) })
    }
    suspend fun registerPush(installationId: String, installationSecret: String, revision: Long, registrationId: String, token: String?, enabled: Boolean, language: String = this.language()): PushRegistrationReceipt =
        send("PUT", listOf("notifications", "installations", identifier(installationId)), buildJsonObject {
            put("installationSecret", installationSecret); put("revision", revision); put("registrationId", registrationId); put("platform", "android")
            put("token", token?.let(::JsonPrimitive) ?: JsonNull); put("enabled", enabled); put("language", interfaceLanguageTag(language))
        })
    suspend fun revokePush(installationId: String, installationSecret: String, revision: Long, registrationId: String): PushRevocationReceipt =
        send("DELETE", listOf("notifications", "installations", identifier(installationId)), buildJsonObject {
            put("installationSecret", installationSecret); put("revision", revision); put("registrationId", registrationId)
        })
    fun cancelInFlight() { http.dispatcher.cancelAll(); uploadHttp.dispatcher.cancelAll() }

    suspend fun googleBillingStatus(): GoogleBillingStatus = get(listOf("subscription", "google"))
    suspend fun submitGooglePurchase(token: String): AccountPlan =
        send<SubscriptionReceipt>("POST", listOf("subscription", "google"), buildJsonObject { put("purchaseToken", token) }).plan
    /** Hosted billing outside the app stores (contracts/subscriptions.md); [provider] names the server's route. */
    suspend fun webBillingStatus(provider: String): WebBillingStatus = get(listOf("subscription", identifier(provider)))
    /** A short-lived hosted page of [kind] (`checkout` or `portal`) for the signed-in account; never stored. */
    suspend fun webBillingLink(provider: String, kind: String, body: JsonObject): String =
        send<BillingLink>("POST", listOf("subscription", identifier(provider), identifier(kind)), body).url

    // Family (contracts/family.md). These routes always act for the person; the header is checked but changes nothing.
    /** The contexts the person can switch to: Personal first, then the Family if any. */
    suspend fun contexts(): List<OwnerContext> = get<ContextsResponse>(listOf("contexts")).contexts
    suspend fun family(): FamilyStatus = get<FamilyResponse>(listOf("family")).let { FamilyStatus(it.family, it.canCreate, it.creationRequiresPro) }
    suspend fun createFamily(name: String): Family = createFamily(GroupCreateRequest(name))
    suspend fun createFamily(request: GroupCreateRequest): Family = createGroup(request).family
    suspend fun createGroup(request: GroupCreateRequest): CreatedGroup =
        personal().send<CreatedGroup>("POST", listOf("family"), ProtocolJson.encodeToJsonElement(request.copy(name = request.name.trim())), expected = 201)
    suspend fun groupTemplates(): List<GroupTemplate> = personal().get<GroupTemplateCatalog>(listOf("group-templates")).templates
    suspend fun renameFamily(name: String): Family =
        send<FamilyResponse>("PATCH", listOf("family"), buildJsonObject { put("name", name.trim()) }).family ?: throw ProtocolException("No Group in the answer")
    /** The Group's own picture (contracts/group-templates.md, Group picture); null draws its members' faces again. */
    suspend fun setGroupPicture(picture: GroupPicture?): Family =
        send<FamilyResponse>("PATCH", listOf("family"), buildJsonObject {
            put("picture", picture?.let { ProtocolJson.encodeToJsonElement(GroupPicture.serializer(), it) } ?: JsonNull)
        }).family ?: throw ProtocolException("No Group in the answer")
    /** Applies a template's role, Triggers, skills, picture and name to the active Group (contracts/group-templates.md). */
    suspend fun setUpGroup(request: GroupSetupRequest): GroupSetupResult = send("POST", listOf("family", "setup"), request.json())
    /**
     * Copies uploads of the space [from] (a Group id; null is the person's own space) into this client's space, without
     * downloading them (contracts/attachments.md, Copying into another space). The copies answer in the order asked.
     */
    suspend fun copyAttachments(ids: List<String>, from: String?): List<CopiedAttachment> {
        require(ids.isNotEmpty() && ids.size <= ForwardRules.MAX_COMPOSER_FILES && ids.distinct().size == ids.size)
        val body = buildJsonObject {
            from?.let { put("from", it) }
            put("attachmentIds", JsonArray(ids.map(::JsonPrimitive)))
        }
        val copies = send<CopiedAttachmentsResponse>("POST", listOf("attachments", "copies"), body).copies
        if (copies.map { it.sourceId.lowercase() } != ids.map { it.lowercase() } || copies.any { it.attachment.status != "ready" })
            throw ProtocolException("The copies do not match the request")
        return copies
    }
    /**
     * Deletes the Family and all its data for every member; only after the person confirmed. A repeated request
     * answers 202 while the dissolve is unfinished and 404 `not_found` once it is complete: both mean it is done.
     */
    suspend fun dissolveFamily() {
        val result = try { send<StatusResponse>("DELETE", listOf("family"), buildJsonObject { put("confirm", true) }, expected = 202) }
            catch (error: ApiException) { if (error.statusCode == 404 && error.code == "not_found") return else throw error }
        if (result.status != "dissolving") throw ProtocolException("Unknown dissolve acknowledgment")
    }
    suspend fun deleteMessage(id: String) = sendNoContent("DELETE", listOf("messages", identifier(id)))
    suspend fun report(reason: ContentReportReason, note: String, messageId: String?): ContentReportReceipt =
        send("POST", listOf("reports"), contentReportBody(reason, note, messageId), expected = 201)
    suspend fun transferFamily(memberId: String): Family? =
        send<FamilyResponse>("POST", listOf("family", "transfer"), buildJsonObject { put("memberId", memberId) }).family
    suspend fun leaveFamily() {
        val result = send<StatusResponse>("POST", listOf("family", "leave"), buildJsonObject {})
        if (result.status != "left") throw ProtocolException("Unknown leave acknowledgment")
    }
    /** The Boosts on the Family the header names and the reader's own (contracts/family.md, Boost). */
    suspend fun familyBoosts(): FamilyBoosts = get(listOf("family", "boosts"))
    /**
     * Puts one free Boost on the Family the header names; only after the person confirmed it. With [seen] the server
     * refuses with `boost_changed` when the Group no longer has these numbers; an older server takes no such field.
     */
    suspend fun boostFamily(seen: ExpectedBoosts? = null): FamilyBoosts = send("POST", listOf("family", "boosts"),
        buildJsonObject { seen?.let { put("expected", ProtocolJson.encodeToJsonElement(it)) } }, expected = 201)
    suspend fun moveBoost(boostId: String): FamilyBoosts = send("POST", listOf("family", "boosts", "move"),
        buildJsonObject { put("boostId", boostId) }, expected = 200)
    /** The person's own Boosts, whichever space is open. */
    suspend fun myBoosts(): MyBoosts = personal().get<MyBoostsResponse>(listOf("boosts")).mine
    /** Stop: the Boost keeps counting until its Group's next weekly reset, then it is free again. */
    suspend fun stopBoost(boostId: String): MyBoosts = personal().send<MyBoostsResponse>("DELETE", listOf("boosts", identifier(boostId)), null).mine
    suspend fun familyMembers(): List<FamilyMember> = familyRoster().filterNot { it.isPending }
    suspend fun groupPresence(): List<MemberPresence> {
        require(!owner.isNullOrBlank())
        return get<GroupPresence>(listOf("family", "presence")).people
    }
    /** Members and, for the Group owner, the invites still waiting, from one read (contracts/family.md, Members). */
    suspend fun familyRoster(): List<FamilyMember> = get<FamilyMembersResponse>(listOf("family", "members")).members
    /** The Group owner invites a person by email or by an E.164 phone number (contracts/family.md, Inviting). */
    suspend fun inviteFamilyMember(contact: InviteContact, awaitAccount: Boolean = false): FamilyMember =
        send<FamilyMemberResponse>("POST", listOf("family", "members"), buildJsonObject {
            when (contact) {
                is InviteContact.Email -> put("email", contact.value)
                is InviteContact.Phone -> { put("phone", contact.value); if (awaitAccount) put("awaitAccount", true) }
            }
        }, expected = 201).member
    suspend fun inviteKnownPerson(userId: String): FamilyMember =
        send<FamilyMemberResponse>("POST", listOf("family", "members"), buildJsonObject { put("userId", userId) }, expected = 201).member
    suspend fun knownPeople(): List<KnownPerson> = get<KnownPeopleResponse>(listOf("family", "people")).people
    suspend fun storyPreview(input: String, speech: Boolean = false): String = withContext(Dispatchers.IO) {
        require(base.scheme == "https" && base.host == "api.impo.ai" && base.port == 443)
        val session = checkedSession()
        val outgoing = Request.Builder().url("$STORY_SERVICE/story")
            .header("Cache-Control", "no-store")
            .post(input.toRequestBody("application/json; charset=utf-8".toMediaType())).build()
        val transport = if (speech) http.newBuilder().readTimeout(82, TimeUnit.SECONDS).build() else http
        val exchange = authorizedResponse(outgoing, session, transport)
        val body = exchange.response.use { response ->
            val content = response.body?.string().orEmpty()
            if (!response.isSuccessful && !content.startsWith("{")) throw IOException("Story service unavailable")
            content
        }
        assertAccount(session)
        body
    }

    suspend fun storyVoice(url: String, audioId: String): ByteArray = withContext(Dispatchers.IO) {
        require(base.scheme == "https" && base.host == "api.impo.ai" && base.port == 443)
        require(audioId.matches(Regex("[0-9a-f]{64}")) && url.startsWith("$STORY_SERVICE/voice/$audioId?"))
        val endpoint = url.toHttpUrl()
        require(!endpoint.encodedQuery.isNullOrBlank() && endpoint.fragment == null)
        val outgoing = Request.Builder().url(endpoint).get().header("Cache-Control", "no-store").build()
        val session = checkedSession()
        val bytes = authorizedResponse(outgoing, session).response.use { response ->
            if (response.code != 200 || response.request.url != endpoint) throw ProtocolException("Story audio unavailable")
            val body = response.body ?: throw ProtocolException("Missing story audio")
            val limit = 12_000_000L
            if (body.contentType()?.let { it.type == "application" && it.subtype == "octet-stream" } != true ||
                body.contentLength() > limit || body.source().request(limit + 1)) throw ProtocolException("Invalid story audio")
            body.bytes().also {
                if (it.isEmpty() || it.size % 2 != 0) throw ProtocolException("Incomplete story audio")
            }
        }
        assertAccount(session)
        bytes
    }

    suspend fun familyCode(): GroupCode? = get<ActiveGroupCodeResponse>(listOf("family", "code")).code
    suspend fun ensureFamilyCode(): GroupCode = send<GroupCodeResponse>("POST", listOf("family", "code")).code
    suspend fun resetFamilyCode(): GroupCode = send<GroupCodeResponse>("POST", listOf("family", "code", "reset")).code
    suspend fun removeFamilyMember(memberId: String) = delete(listOf("family", "members", identifier(memberId)), "removed")
    /**
     * A Group manager makes another active member an admin ([role] "admin") or a member again ("member"), and gets the
     * changed member back (contracts/family.md, Roles and rules).
     */
    suspend fun setMemberRole(memberId: String, role: String): FamilyMember {
        require(role == FAMILY_ADMIN_ROLE || role == FAMILY_MEMBER_ROLE)
        return send<FamilyMemberResponse>("PATCH", listOf("family", "members", identifier(memberId)), buildJsonObject { put("role", role) }).member
    }
    suspend fun familyInvites(): List<FamilyInvite> = get<FamilyInvitesResponse>(listOf("family", "invites")).invites
    suspend fun acceptFamilyInvite(inviteId: String): Family =
        send<FamilyResponse>("POST", listOf("family", "invites", identifier(inviteId), "accept"), buildJsonObject {}).family ?: throw ProtocolException("No Group in the answer")
    suspend fun declineFamilyInvite(inviteId: String) {
        val result = send<StatusResponse>("POST", listOf("family", "invites", identifier(inviteId), "decline"), buildJsonObject {})
        if (result.status != "declined") throw ProtocolException("Unknown decline acknowledgment")
    }
    /** Moves a Personal gadget into the Family without pairing it again; answers the gadget as the Family lists it. */
    suspend fun moveGadgetToFamily(pairingId: String, familyId: String): Gadget =
        send<GadgetResponse>("POST", listOf("gadgets", "pairings", identifier(pairingId), "move"), buildJsonObject { put("ownerId", identifier(familyId)) }).gadget

    /** The reader's own location sharing with the Family the header names (contracts/family-everyday.md, Map). */
    suspend fun setFamilyLocationSharing(sharing: Boolean): Boolean =
        send<FamilySharingResponse>("PUT", listOf("family", "locations", "sharing"), buildJsonObject { put("sharing", sharing) }).sharing
    suspend fun setGroupMuted(muted: Boolean): Boolean =
        send<GroupMuteResponse>("PUT", listOf("family", "mute"), buildJsonObject { put("muted", muted) }).muted
    suspend fun redeemInviteCode(code: String): Family = send<JoinedFamilyResponse>("POST", listOf("family", "codes", "redeem"), buildJsonObject { put("code", code) }).family
    /** The bytes of a Family file such as a shared photo's thumbnail (`upload_<id>`); this client must be pinned to the Family. */
    suspend fun familyFile(fileId: String): ByteArray = withContext(Dispatchers.IO) {
        require(fileId.matches(Regex("[A-Za-z0-9_-]{1,256}"))) { "Invalid file identifier" }
        val session = checkedSession()
        val exchange = authorizedResponse(request("GET", listOf("files", fileId), null, emptyMap()), session)
        exchange.response.use {
            if (it.code !in 200..299) throw decodeError(it)
            val bytes = it.body?.bytes() ?: throw ProtocolException("Response has no body")
            assertAccount(session)
            bytes
        }
    }

    suspend fun profile(): AccountProfile = get(listOf("profile"))
    suspend fun updateProfile(value: ProfileUpdate): AccountProfile {
        val body = ProtocolJson.encodeToJsonElement(value).jsonObject.toMutableMap()
        // Every link kind travels, null for a cleared one, so the server clears it (contracts/client-protocol.md).
        value.links?.let { body["links"] = it.json }
        value.model?.let { body["model"] = it.id?.let(::JsonPrimitive) ?: JsonNull }
        return send("PATCH", listOf("profile"), JsonObject(body))
    }
    /**
     * The city the agent uses for local context, on the account (`PATCH /profile {location}`); null removes it.
     * Sent on its own so a removal travels as an explicit null.
     */
    suspend fun updateProfileLocation(location: BriefLocation?): AccountProfile =
        send("PATCH", listOf("profile"), buildJsonObject { put("location", location?.let { ProtocolJson.encodeToJsonElement(it) } ?: JsonNull) })
    /** Agrees to (true) or withdraws (false) the AI data disclosure (contracts/client-protocol.md, AI data consent). */
    suspend fun setAiConsent(allow: Boolean): AccountProfile =
        send("PATCH", listOf("profile"), buildJsonObject { put("aiConsent", allow) })
    /** Agrees to (true) or withdraws (false) Photo Recap's on-device analysis (contracts/client-protocol.md, Photo Recap consent). */
    suspend fun setPhotoConsent(allow: Boolean): AccountProfile =
        send("PATCH", listOf("profile"), buildJsonObject { put("photoConsent", allow) })
    suspend fun setSpeechInput(value: String): AccountProfile {
        require(value in SpeechInput.all)
        return send("PATCH", listOf("profile"), buildJsonObject { put("speechInput", value) })
    }
    /** Keeps ([RewindAudio.KEEP]) or deletes ([RewindAudio.DELETE]) the audio of Rewinds started from now on. */
    suspend fun setRewindAudio(value: String): AccountProfile {
        require(value in RewindAudio.all)
        return send("PATCH", listOf("profile"), buildJsonObject { put("rewindAudio", value) })
    }
    /** The user model (contracts/user-model.md). Reading never creates anything. */
    suspend fun userModel(): UserModel = get(listOf("user-model"))
    /** `GET /photo-life`: the person's photo evidence sources and the profile written from them (contracts/photo-life.md). Always Personal. */
    suspend fun photoLife(): PhotoLife = get(listOf("photo-life"))
    /** Delete profile: withdraws each source that is still open in the epoch [view] shows; answers the view after it. */
    suspend fun erasePhotoLife(view: PhotoLife): PhotoLife = send("POST", listOf("photo-life", "erase"), buildJsonObject { putJsonObject("epochs") { view.sources.filter { it.isOpen }.forEach { put(it.id, it.epoch) } } })
    /**
     * Delete profile with the epochs the person saw, kept by a phone until the server took it: each named source still open
     * in its epoch is withdrawn. Sent again as it is, it changes nothing, also after a source was turned on again.
     */
    suspend fun erasePhotoLife(epochs: Map<String, Int>): PhotoLife =
        send("POST", listOf("photo-life", "erase"), buildJsonObject { putJsonObject("epochs") { epochs.forEach { (id, epoch) -> put(id, epoch) } } })
    /** The person turned the profile on, on this phone: a new epoch by compare-and-set on [expectedEpoch]. */
    suspend fun openPhotoLifeSource(deviceId: String, expectedEpoch: Int, commandId: String): PhotoLifeSourceResult =
        photoLifeCommand("POST", listOf("photo-life", "sources", identifier(deviceId), "open"), buildJsonObject { put("expectedEpoch", expectedEpoch); put("commandId", commandId) })
    /** The phone's evidence for its open epoch. */
    suspend fun putPhotoLifeEvidence(deviceId: String, evidence: PhotoLifeEvidence): PhotoLifeSourceResult =
        photoLifeCommand("PUT", listOf("photo-life", "sources", identifier(deviceId)), ProtocolJson.encodeToJsonElement(PhotoLifeEvidence.serializer(), evidence))
    /** Withdraws the device's evidence of [epoch] and erases the profile. A source in another epoch is left as it is. */
    suspend fun withdrawPhotoLifeSource(deviceId: String, epoch: Int): PhotoLife =
        send("DELETE", listOf("photo-life", "sources", identifier(deviceId)), null, query("epoch" to epoch.toString()))
    /** Update, Try again: a run on the evidence of now. */
    suspend fun requestPhotoLifeProfile(): PhotoLife = send("POST", listOf("photo-life", "profile"))
    /** A source command: 200 and 409 both answer `{outcome | error, source}`. */
    private suspend fun photoLifeCommand(method: String, path: List<String>, body: JsonElement): PhotoLifeSourceResult = withContext(Dispatchers.IO) {
        val session = checkedSession()
        authorizedResponse(request(method, path, body, emptyMap()), session).response.use {
            val raw = it.body?.string().orEmpty()
            assertAccount(session)
            if (it.code == 409) {
                val refused = runCatching { ProtocolJson.parseToJsonElement(raw).jsonObject }.getOrNull()
                val code = ((refused?.get("error") as? JsonObject)?.get("code") as? JsonPrimitive)?.contentOrNull
                if (code != null) return@withContext PhotoLifeSourceResult(code, refused["source"]?.takeIf { s -> s is JsonObject }?.let { s -> ProtocolJson.decodeFromJsonElement(PhotoLifeSource.serializer(), s) })
            }
            if (it.code != 200) throw decodeError(it.newBuilder().body(raw.toResponseBody(it.body?.contentType())).build())
            try { ProtocolJson.decodeFromString(PhotoLifeSourceResult.serializer(), raw) } catch (_: kotlinx.serialization.SerializationException) { throw ProtocolException("Malformed application response") }
        }
    }
    /** Closes an open commitment; answers the whole model again, or 404 when it is not open. */
    suspend fun closeCommitment(id: String, closing: CommitmentClosing): UserModel =
        send("PATCH", listOf("user-model", "commitments", identifier(id)), buildJsonObject { put("status", closing.wire) })
    /** Checks a goal (thread) off; answers the whole model again. */
    suspend fun finishGoal(id: String): UserModel =
        send("PATCH", listOf("user-model", "threads", identifier(id)), buildJsonObject { put("status", "done") })
    /** Removes one row from the model; the agent no longer sees it. */
    suspend fun forgetUserModel(entity: UserModelEntity, id: String) { delete(listOf("user-model", entity.path, identifier(id)), "deleted") }
    /** What Impo found from the account's links (contracts/client-protocol.md, Profile links and research). */
    suspend fun profileResearch(): ProfileResearch = get(listOf("profile", "research"))
    /** Looks the user up again with the links they have now; 409 `profile_links_required` without any link. */
    suspend fun requestProfileResearch(): ProfileResearch = send("POST", listOf("profile", "research"), null, expected = 202)

    /** Signed-in sessions read names and makers; profile PATCH is the single write path. */
    suspend fun models(): ModelCatalog = get(listOf("models"))

    /** Reads forward: messages after `afterSequence`, oldest first. `hasMore` points forward. */
    suspend fun conversation(afterSequence: Int = 0, limit: Int = CONVERSATION_PAGE_SIZE): ConversationPage =
        get(listOf("conversation"), historyQuery(afterSequence, limit))
    /**
     * One page of the account's message sync (contracts/message-sync.md, Versions and paging): the Personal connection
     * only. Pass the same [since] with each [cursor] of one batch.
     */
    suspend fun messageSync(since: Long, cursor: String? = null, usage: Boolean = false): MessageSyncPage {
        require(owner == null && since >= 0)
        return get(listOf("sync"), query("since" to since.toString(), "cursor" to cursor, "usage" to if (usage) "true" else null))
    }
    /** A gap's history below [beforeSequence] for message sync, each message's JSON kept whole. `hasMore` points backward. */
    suspend fun syncedHistoryBefore(beforeSequence: Long, limit: Int = 50, usage: Boolean = false): SyncedHistoryPage {
        require(beforeSequence in 1..NEWEST_SEQUENCE && limit in 1..100)
        return syncedGet(listOf("conversation"), query("beforeSequence" to beforeSequence.toString(), "limit" to limit.toString(), "usage" to if (usage) "true" else null))
    }
    /** Messages after [afterSequence] for message sync (a body read again), each message's JSON kept whole. */
    suspend fun syncedHistoryAfter(afterSequence: Int, limit: Int = 1): SyncedHistoryPage {
        require(afterSequence >= 0 && limit in 1..100)
        return syncedGet(listOf("conversation"), query("afterSequence" to afterSequence.toString(), "limit" to limit.toString()))
    }
    /** The current author of each member message at [sequences] (at most 100) in the open Group's Main Chat. */
    suspend fun mainChatAuthors(sequences: List<Int>): MainChatAuthorsPage {
        require(sequences.isNotEmpty() && sequences.size <= 100 && sequences.all { it > 0 })
        return get(listOf("conversation"), mapOf("authorSequences" to sequences.joinToString(",")))
    }
    private suspend fun syncedGet(path: List<String>, query: Map<String, String>): SyncedHistoryPage =
        ImpoClient(base.toString(), tokens, insecureLocalhost, transport, owner, language, { true }).get(path, query)
    /** Reads the newest page below `beforeSequence` (the newest page of all by default). `hasMore` points backward. */
    suspend fun conversationBefore(beforeSequence: Long = NEWEST_SEQUENCE, limit: Int = CONVERSATION_PAGE_SIZE): ConversationPage =
        get(listOf("conversation"), historyBeforeQuery(beforeSequence, limit))
    suspend fun sendMessage(command: MessageCommand, deviceId: String? = null, route: MainChatRoute = MainChatRoute.Agent,
        target: GadgetMentionTarget? = null): MessageReceipt {
        require(route != MainChatRoute.Members)
        val body = ProtocolJson.encodeToJsonElement(command).jsonObject.toMutableMap()
        body.includeDriveFile(command.clientContext?.file)
        deviceId?.let { body["deviceId"] = JsonPrimitive(identifier(it)) }
        target?.let { body["gadgetTarget"] = ProtocolJson.encodeToJsonElement(it) }
        route.addressedTo?.let { body["addressedTo"] = JsonPrimitive(it) }
        if (!route.isGroupAgent) body.remove("mentions")
        val path = if (route.isGroupAgent) listOf("family", "main-chat", "agent") else listOf("conversation", "messages")
        return send("POST", path, JsonObject(body), expected = 202)
    }
    suspend fun sendVoiceMessage(command: VoiceMessageCommand, deviceId: String? = null,
        route: MainChatRoute = MainChatRoute.Agent): VoiceMessageReceipt {
        require(route != MainChatRoute.Members)
        require(!command.keepAudio) { "Speech to the agent is sent without its recording" }
        val body = ProtocolJson.encodeToJsonElement(command).jsonObject.toMutableMap()
        body.includeDriveFile(command.clientContext?.file)
        deviceId?.let { body["deviceId"] = JsonPrimitive(identifier(it)) }
        route.addressedTo?.let { body["addressedTo"] = JsonPrimitive(it) }
        val path = if (route.isGroupAgent) listOf("family", "main-chat", "agent", "voice-messages") else listOf("conversation", "voice-messages")
        return send<VoiceMessageReceipt>("POST", path, JsonObject(body), expected = 202).also {
            if (it.messageId.isBlank() || it.submissionId.isBlank()) throw ProtocolException("Voice response is missing its receipt")
            validateVoiceText(it.text)
        }
    }
    suspend fun sendGroupMessage(command: MessageCommand): GroupMessageReceipt = sendGroupMessage(
        ProtocolJson.encodeToJsonElement(command).jsonObject, "messages", command.clientContext?.file, "text",
    )

    suspend fun sendGroupVoiceMessage(command: VoiceMessageCommand): GroupMessageReceipt = sendGroupMessage(
        ProtocolJson.encodeToJsonElement(command).jsonObject, "voice-messages", command.clientContext?.file, "audio", "mimeType", "keepAudio", "durationMs", "text",
    ).also { validateVoiceText(it.text) }

    private fun MutableMap<String, JsonElement>.includeDriveFile(file: DriveFileReference?) {
        if (file == null) return
        val context = this["clientContext"] as? JsonObject ?: return
        this["clientContext"] = JsonObject(context + ("file" to file.request()))
    }

    private suspend fun sendGroupMessage(body: JsonObject, endpoint: String, file: DriveFileReference?, vararg content: String): GroupMessageReceipt {
        val allowed = if (body["sticker"] != null && endpoint == "messages") setOf("clientMessageId", "sticker") else setOf("clientMessageId", "attachmentIds", "mentions", *content)
        val request = body.filterKeys { it in allowed }.toMutableMap()
        if (file != null && "sticker" !in request) request["driveFile"] = file.request()
        return send<GroupMessageReceipt>("POST", listOf("family", "main-chat", endpoint), JsonObject(request), expected = 201).also {
            if (it.messageId.isBlank() || it.sequence < 1) throw ProtocolException("Group response is missing its receipt")
        }
    }
    suspend fun savedStickers(): SavedStickerList = get(listOf("stickers", "saved"))
    suspend fun saveSticker(id: String) {
        val result = send<StatusResponse>("PUT", listOf("stickers", "saved") + id.split('/'))
        if (result.status != "saved") throw ProtocolException("Unknown sticker acknowledgment")
    }
    suspend fun removeSavedSticker(id: String) = delete(listOf("stickers", "saved") + id.split('/'), "removed")
    /** A made sticker's TGS file, checked against the SHA-256 the server names for it in its `ETag`. */
    suspend fun madeStickerFile(id: String): ByteArray = withContext(Dispatchers.IO) {
        require(StickerRules.isMade(id)) { "Invalid sticker identifier" }
        val session = checkedSession()
        val exchange = authorizedResponse(request("GET", listOf("stickers", "made", id.removePrefix("made/"), "file"), null, emptyMap()), session)
        val bytes = exchange.response.use {
            if (it.code != 200) throw decodeError(it)
            val tag = it.header("ETag").orEmpty().removePrefix("W/").trim('"').lowercase()
            val source = it.body ?: throw ProtocolException("Response has no body")
            if (source.contentLength() > StickerRules.MADE_FILE_LIMIT) throw ProtocolException("Sticker file is too large")
            val data = source.byteStream().use { input ->
                val output = java.io.ByteArrayOutputStream(); val buffer = ByteArray(8192)
                while (output.size() <= StickerRules.MADE_FILE_LIMIT) { val read = input.read(buffer); if (read < 0) break; output.write(buffer, 0, read) }
                output.toByteArray()
            }
            if (data.size > StickerRules.MADE_FILE_LIMIT || StickerRules.sha256(data) != tag) throw ProtocolException("Sticker file does not match its tag")
            data
        }
        assertAccount(session)
        bytes
    }
    suspend fun tasks(echoNoteId: String? = null): List<TaskSummary> = get<TasksResponse>(listOf("tasks"), query("echoNoteId" to echoNoteId?.let(::identifier))).tasks
    suspend fun createTask(command: MessageCommand, echoNoteId: String? = null, feedSource: FeedTaskSource? = null): TaskReceipt {
        require(echoNoteId == null || feedSource == null)
        val body = ProtocolJson.encodeToJsonElement(command).jsonObject.toMutableMap()
        echoNoteId?.let { body["echoNoteId"] = JsonPrimitive(identifier(it)) }
        feedSource?.let { body["feedSource"] = ProtocolJson.encodeToJsonElement(it) }
        return send("POST", listOf("tasks"), JsonObject(body), expected = 202)
    }
    suspend fun taskConversation(taskId: String, afterSequence: Int = 0, limit: Int = CONVERSATION_PAGE_SIZE): TaskConversationPage =
        get(listOf("tasks", identifier(taskId), "conversation"), historyQuery(afterSequence, limit))
    suspend fun taskConversationBefore(taskId: String, beforeSequence: Long = NEWEST_SEQUENCE, limit: Int = CONVERSATION_PAGE_SIZE): TaskConversationPage =
        get(listOf("tasks", identifier(taskId), "conversation"), historyBeforeQuery(beforeSequence, limit))
    suspend fun sendTaskMessage(taskId: String, command: MessageCommand): MessageReceipt =
        send("POST", listOf("tasks", identifier(taskId), "messages"), ProtocolJson.encodeToJsonElement(command), expected = 202)
    suspend fun submission(submissionId: String): Submission = get(listOf("submissions", identifier(submissionId)))
    suspend fun cancelSubmission(submissionId: String): Submission = send("POST", listOf("submissions", identifier(submissionId), "cancel"))

    /** A fresh reducer per collection replaces replayed text, rather than appending it. */
    fun streamSubmission(submissionId: String): Flow<StreamState> = flow {
        val session = checkedSession()
        val request = request("GET", listOf("submissions", identifier(submissionId), "stream"), null, emptyMap())
            .newBuilder().header("Accept", "text/event-stream").build()
        val exchange = authorizedResponse(request, session)
        val response = exchange.response
        response.use {
            if (it.code != 200) throw decodeError(it)
            if (it.header("Content-Type")?.substringBefore(';')?.trim()?.lowercase() != "text/event-stream" ||
                it.header("x-vercel-ai-ui-message-stream") != "v1") throw ProtocolException("Unsupported message stream")
            val source = it.body?.source() ?: throw ProtocolException("Stream response has no body")
            val parser = SseParser()
            val reducer = UIMessageReducer()
            val buffer = ByteArray(8192)
            // Call.cancel() safely interrupts a blocking read; the reader alone closes the body.
            coroutineScope {
            val readingJob = currentCoroutineContext().job
            val cancellation = launch(start = CoroutineStart.UNDISPATCHED) {
                try { awaitCancellation() } finally { if (readingJob.isCancelled) exchange.call.cancel() }
            }
            try {
                while (true) {
                    currentCoroutineContext().ensureActive()
                    assertAccount(session)
                    val count = try { source.read(buffer) } catch (error: IOException) {
                        currentCoroutineContext().ensureActive()
                        throw error
                    }
                    if (count == -1) break
                    for (event in parser.feed(buffer, count)) emit(reducer.consume(event))
                    if (reducer.state.done) break
                }
                parser.validateEOF()
                reducer.validateEOF()
            } finally { cancellation.cancel() }
            }
        }
    }.flowOn(Dispatchers.IO)

    /**
     * The account's change notices (contracts/sync.md). [device] is this phone's device id, its push installation ID:
     * with it the stream also carries the person's own events and keeps the presence this device reports
     * ([reportPresence]) alive. With [messageSync] it also carries [SyncEvent.MessageSync] (contracts/message-sync.md).
     * Ends when the server closes the stream.
     */
    fun events(device: String? = null, messageSync: Boolean = false): Flow<SyncEvent> = flow {
        val session = checkedSession()
        val request = request("GET", listOf("events"), null, query("device" to device, "client" to device?.let { "android" }))
            .newBuilder().header("Accept", "text/event-stream").apply { if (messageSync) header(MESSAGE_SYNC_HEADER, "1").header(SYSTEM_MESSAGES_HEADER, "1") }.build()
        val exchange = authorizedResponse(request, session, eventsHttp)
        exchange.response.use {
            if (it.code != 200) throw decodeError(it)
            if (it.header("Content-Type")?.substringBefore(';')?.trim()?.lowercase() != "text/event-stream") throw ProtocolException("Unsupported event stream")
            val source = it.body?.source() ?: throw ProtocolException("Stream response has no body")
            val parser = SseMessageParser()
            val buffer = ByteArray(4096)
            coroutineScope {
                val readingJob = currentCoroutineContext().job
                val cancellation = launch(start = CoroutineStart.UNDISPATCHED) {
                    try { awaitCancellation() } finally { if (readingJob.isCancelled) exchange.call.cancel() }
                }
                try {
                    var first = true
                    while (true) {
                        currentCoroutineContext().ensureActive()
                        assertAccount(session)
                        val count = try { source.read(buffer) } catch (error: IOException) { currentCoroutineContext().ensureActive(); throw error }
                        if (count == -1) break
                        for (message in parser.feed(buffer, count)) {
                            val event = decodeSyncEvent(message) ?: continue
                            if (first && event !is SyncEvent.Version) throw ProtocolException("Event stream did not start with its version")
                            first = false
                            emit(event)
                        }
                    }
                } finally { cancellation.cancel() }
            }
        }
    }.flowOn(Dispatchers.IO)

    /**
     * Downloads a delivered file once into `directory/<fileId>/<name>`. The caller owns the
     * directory and clears it when the account changes. A file of [DeliveredFile.UNKNOWN_SIZE],
     * such as a card picture, may be up to 100 MB and must not be empty. A video may be as large as one that can be sent.
     */
    suspend fun downloadFile(file: DeliveredFile, directory: File): File = withContext(Dispatchers.IO) {
        require(file.fileId.matches(Regex("[A-Za-z0-9_-]{1,256}"))) { "Invalid file identifier" }
        val known = file.sizeBytes != DeliveredFile.UNKNOWN_SIZE
        require(!known || file.sizeBytes in 0..(if (file.isVideo || file.fileId.startsWith("upload_")) VideoSendRules.MAX_FILE_BYTES else MAX_DOWNLOAD_BYTES)) { "File is too large to download" }
        val limit = if (known) file.sizeBytes else MAX_DOWNLOAD_BYTES
        val session = checkedSession()
        val destination = deliveredCacheFile(directory, file)
        val folder = destination.parentFile ?: throw IOException("Cannot prepare the file directory")
        if (destination.isFile && (if (known) destination.length() == file.sizeBytes else destination.length() > 0)) { assertAccount(session); return@withContext destination }
        if (destination.exists() && !destination.delete()) throw IOException("Cannot replace an incomplete file")
        val exchange = authorizedResponse(request("GET", listOf("files", identifier(file.fileId)), null, emptyMap()), session)
        check(folder.isDirectory || folder.mkdirs()) { "Cannot prepare the file directory" }
        val staged = File(folder, ".${UUID.randomUUID()}.part")
        try {
            exchange.response.use {
                if (it.code != 200) throw decodeError(it)
                val body = it.body ?: throw ProtocolException("Response has no body")
                coroutineScope {
                    val readingJob = currentCoroutineContext().job
                    val closeOnCancel = launch(start = CoroutineStart.UNDISPATCHED) {
                        try { awaitCancellation() } finally { if (readingJob.isCancelled) exchange.call.cancel() }
                    }
                    try { staged.outputStream().use { output ->
                        val input = body.byteStream(); val buffer = ByteArray(8192); var size = 0L
                        while (true) {
                            currentCoroutineContext().ensureActive()
                            val read = input.read(buffer); if (read < 0) break
                            size += read
                            if (size > limit) throw ProtocolException(if (known) "File size exceeded its metadata" else "File is too large to download")
                            output.write(buffer, 0, read)
                        }
                        if (if (known) size != file.sizeBytes else size == 0L) throw ProtocolException("File download was incomplete")
                    } }
                    catch (error: IOException) { currentCoroutineContext().ensureActive(); throw error }
                    finally { closeOnCancel.cancel() }
                }
            }
            assertAccount(session)
            if (!destination.isFile && !staged.renameTo(destination)) throw IOException("Cannot store the downloaded file")
            destination
        } finally { staged.delete() }
    }

    suspend fun briefSettings(): BriefSettings? = get<SettingsResponse>(listOf("today", "settings")).settings
    suspend fun registerBriefClient() { send<JsonObject>("POST", listOf("today", "client"), buildJsonObject { put("version", 3) }) }
    /**
     * Whether Today's generated posts are on. The body carries only `enabled` and `briefClientVersion`;
     * the name and city belong to `PATCH /profile`.
     */
    suspend fun updateBriefSettings(settings: BriefSettings): BriefSettings {
        val body = ProtocolJson.encodeToJsonElement(settings).jsonObject.toMutableMap()
        body["briefClientVersion"] = JsonPrimitive(3)
        return send<SettingsResponse>("PUT", listOf("today", "settings"), JsonObject(body)).settings
            ?: throw ProtocolException("Settings response is missing settings")
    }
    suspend fun readState(): ReadState = get(listOf("read-state"))
    /** Moves the person's cursor in a session to [seq], forward only; the first write makes them follow it (contracts/read-state.md). */
    suspend fun markSessionRead(sessionId: String, seq: Int): SessionReadAnswer {
        require(seq >= 0)
        return send("PUT", listOf("read-state", "sessions", identifier(sessionId)), buildJsonObject { put("seq", seq) })
    }
    /** Reports whether this device is active and which session it has on screen (contracts/sync.md, Presence). */
    suspend fun reportPresence(deviceId: String, presence: Presence) {
        send<JsonObject>("PUT", listOf("presence", identifier(deviceId)), buildJsonObject {
            put("active", presence.active)
            put("viewing", presence.viewing?.let { buildJsonObject { put("sessionId", it) } } ?: JsonNull)
        })
    }
    suspend fun markTodayRead(briefId: String): TodayReadAnswer =
        send("PUT", listOf("read-state", "today"), buildJsonObject { put("briefId", briefId) })
    suspend fun briefs(limit: Int = 10, cursor: String? = null, date: String? = null): BriefPage {
        require(limit in 1..30)
        return get(listOf("today", "briefs"), query("limit" to limit.toString(), "cursor" to cursor, "date" to date, "cardVersion" to CARD_VERSION))
    }
    suspend fun brief(briefId: String): Brief = get(listOf("today", "briefs", identifier(briefId)), query("cardVersion" to CARD_VERSION))
    suspend fun briefSource(briefId: String, recordId: String): BriefSource =
        get(listOf("today", "briefs", identifier(briefId), "sources", identifier(recordId)))
    suspend fun deleteBrief(briefId: String) { delete(listOf("today", "briefs", identifier(briefId)), "deleted") }
    suspend fun briefAction(briefId: String, cardId: String): BriefAction =
        send<BriefActionResponse>("POST", listOf("today", "briefs", identifier(briefId), "cards", identifier(cardId), "action"), JsonObject(emptyMap())).action
    /** A new conversation draft that quotes the card: always a `task_draft` action; nothing is written. */
    suspend fun discussBriefCard(briefId: String, cardId: String): BriefAction =
        send<BriefActionResponse>("POST", listOf("today", "briefs", identifier(briefId), "cards", identifier(cardId), "discuss"), JsonObject(emptyMap())).action
    /** Stars or unstars a top-level card; returns the saved state. */
    suspend fun starBriefCard(briefId: String, cardId: String, starred: Boolean): Boolean =
        send<BriefStarState>("POST", listOf("today", "briefs", identifier(briefId), "cards", identifier(cardId), "feedback"),
            buildJsonObject { put("action", if (starred) "star" else "unstar") }).starred
    suspend fun completeBriefItem(briefId: String, cardId: String, completed: Boolean, revision: Int): BriefItemState =
        send("PATCH", listOf("today", "briefs", identifier(briefId), "cards", identifier(cardId), "state"),
            buildJsonObject { put("completed", completed); put("revision", revision) })
    suspend fun briefFeedback(briefId: String, cardId: String, action: String) {
        require(action in setOf("dismiss", "snooze"))
        send<JsonObject>("POST", listOf("today", "briefs", identifier(briefId), "cards", identifier(cardId), "feedback"), buildJsonObject { put("action", action) })
    }
    suspend fun resetBriefTopics() { send<JsonObject>("POST", listOf("today", "topics", "reset"), JsonObject(emptyMap())) }
    suspend fun memorySummary(): MemorySummary = get(listOf("memories", "summary"))
    suspend fun usage(): Usage = get(listOf("usage"))
    suspend fun memories(category: String? = null, cursor: String? = null, limit: Int = 30): MemoryPage {
        require(limit in 1..100)
        return get(listOf("memories"), query("category" to category, "cursor" to cursor, "limit" to limit.toString()))
    }
    suspend fun deleteMemory(memoryId: String) { delete(listOf("memories", identifier(memoryId)), "deleted") }
    suspend fun connectors(): ConnectorShelf = try { get(listOf("connectors"), query("include" to "custom_mcp")) }
    catch (error: ApiException) {
        // Older APIs reject shelf queries; their response leaves customAvailable false.
        if (error.statusCode == 400 && error.code == "invalid_request") get(listOf("connectors")) else throw error
    }
    suspend fun customConnector(id: String): Connector = get(listOf("connectors", "custom", identifier(id)))
    suspend fun saveCustomConnector(id: String, draft: CustomConnectorDraft): Connector =
        send("PUT", listOf("connectors", "custom", identifier(id)), ProtocolJson.encodeToJsonElement(draft).jsonObject)
    suspend fun controlCustomConnector(id: String, authorize: Boolean, revision: Int): CustomConnectorControl =
        send("POST", listOf("connectors", "custom", identifier(id), if (authorize) "authorize" else "test"), buildJsonObject { put("expectedRevision", revision) })
    suspend fun deleteCustomConnector(id: String, revision: Int) {
        val result = send<VaultDeletion>("DELETE", listOf("connectors", "custom", identifier(id)), buildJsonObject { put("expectedRevision", revision) })
        if (!result.deleted) throw ProtocolException("Unknown deletion acknowledgment")
    }
    suspend fun connectorStatus(toolkit: String): ConnectorStatus = get(listOf("connectors", toolkit(toolkit)))
    suspend fun connectConnector(toolkit: String): ConnectorAuthorization = send("POST", listOf("connectors", toolkit(toolkit), "connect"))
    suspend fun refreshConnector(toolkit: String): ConnectorStatus = send("POST", listOf("connectors", toolkit(toolkit), "refresh"))
    suspend fun disconnectConnector(toolkit: String) { delete(listOf("connectors", toolkit(toolkit)), "disconnected") }
    suspend fun echoTimeline(timeZone: String): EchoTimeline = get(listOf("listening", "timeline"), query("timeZone" to timeZone))
    suspend fun echoNotes(cursor: String? = null): EchoNotePage = get(listOf("echo", "notes"), query("cursor" to cursor))
    suspend fun echoNote(id: String): EchoNote = get<EchoNoteResponse>(listOf("echo", "notes", identifier(id))).note
    internal suspend fun echoSessionPost(path: List<String>, body: JsonObject): EchoSession = send<EchoSessionResponse>("POST", path.map { identifier(it) }, body).session
    /** One request on a `/drive/items` route (Drive.kt). With [created] a new item or version answers 201, and a retry of it 200. */
    internal suspend fun driveRequest(method: String, path: List<String>, body: JsonElement? = null, query: Map<String, String> = emptyMap(), created: Boolean = false): JsonElement =
        send(method, listOf("drive", "items") + path.map { identifier(it) }, body, query, expected = if (created) 201 else 200, alsoAccepted = if (created) 200 else null)
    /** One request on a `/family/...` route for Family places (FamilyPlaces.kt), answered 200 with JSON. */
    internal suspend fun familyPlacesRequest(method: String, path: List<String>, body: JsonElement? = null, query: Map<String, String> = emptyMap()): JsonElement =
        send(method, listOf("family") + path.map { identifier(it) }, body, query)
    /** One request on a `/mini-games` route (MiniGames.kt), answered 200 with JSON. */
    internal suspend fun miniGamesRequest(method: String, path: List<String>, body: JsonElement?, query: Map<String, String> = emptyMap(),
        runtime: MiniGameRuntime = MiniGameRuntime.Legacy): JsonElement =
        send(method, listOf("mini-games") + path.map { identifier(it) }, body, query, gameSDK = runtime.sdkVersion)
    /** Whether the API base is plain HTTP, which only local development allows (MiniGames.kt: a pack address may then be HTTP too). */
    internal val plainHttp: Boolean get() = !base.isHttps
    suspend fun driveSkills(): DriveSkills = get(listOf("drive", "skills"))
    suspend fun echoSession(id: String): EchoSession = get<EchoSessionResponse>(listOf("listening", "sessions", identifier(id)), query("usage" to usageFlag())).session
    suspend fun echoSessions(cursor: String? = null): EchoSessionPage = get(listOf("listening", "sessions"), query("cursor" to cursor, "usage" to usageFlag()))
    /**
     * The audio of one Rewind with every segment address made absolute. A Rewind with nothing to play
     * answers [ApiException] 404 `audio_unavailable`. Only this API's own audio links are accepted.
     */
    suspend fun echoSessionAudio(id: String): RewindAudioPlaylist {
        val playlist = get<RewindAudioPlaylist>(listOf("listening", "sessions", identifier(id), "audio"))
        return playlist.copy(segments = playlist.segments.map { it.copy(url = rewindAudioUrl(it.url)) })
    }
    private fun rewindAudioUrl(link: String): String {
        val path = link.takeIf { it.startsWith("/api/v1/listening/audio/") && !it.contains("..") && !it.contains('?') && !it.contains('#') }
            ?: throw ProtocolException("Unexpected audio link")
        return base.newBuilder().apply {
            if (base.encodedPath.endsWith('/')) removePathSegment(base.pathSegments.lastIndex)
            addEncodedPathSegments(path.removePrefix("/"))
        }.build().toString()
    }
    suspend fun vault(): VaultOverview = get(listOf("vault"))
    suspend fun vaultLogin(id: String): VaultLoginDetail = get(listOf("vault", "logins", identifier(id)))
    suspend fun createVaultLogin(id: String, draft: VaultLoginDraft): VaultLogin {
        require(draft.valid)
        return send("POST", listOf("vault", "logins"), draft.body(id = id), expected = 201)
    }
    suspend fun updateVaultLogin(id: String, draft: VaultLoginDraft, savedPassword: String): VaultLogin {
        require(draft.valid)
        return send("PUT", listOf("vault", "logins", identifier(id)), draft.body(savedPassword = savedPassword))
    }
    /** A sign-in form's save: updates the login covering [website] with the entered username and password, or creates one for it. */
    suspend fun saveSignIn(website: String, username: String, password: String, newId: String = UUID.randomUUID().toString(), own: (VaultLogin) -> Boolean = { true }): VaultLogin {
        val existing = vaultLoginFor(vault().logins.filter(own), website)
        return if (existing != null) updateVaultLogin(existing.id, VaultLoginDraft(existing.name, username, password, existing.websites), "")
        else createVaultLogin(newId, VaultLoginDraft(website, username, password, listOf(website)))
    }
    suspend fun deleteVaultLogin(id: String) {
        if (!send<VaultDeletion>("DELETE", listOf("vault", "logins", identifier(id)), null).deleted) throw ProtocolException("Unknown deletion acknowledgment")
    }
    suspend fun browserStatus(): PersonalBrowserStatus = get(listOf("browser"))
    suspend fun browserPreview(): BrowserPreview = get(listOf("browser", "preview"))
    /** `resume` alone carries a `clientMessageId`; reuse it when retrying the same resume. */
    suspend fun browserControl(action: String, controllerId: String, clientMessageId: String? = null): PersonalBrowserStatus {
        require(action in BROWSER_CONTROLS && (clientMessageId != null) == (action == "resume"))
        return send("POST", listOf("browser", action), buildJsonObject {
            put("controllerId", identifier(controllerId)); clientMessageId?.let { put("clientMessageId", identifier(it)) }
        }, expected = if (action == "open") 202 else 200)
    }
    suspend fun browserViewer(controllerId: String, generation: String, pageId: String? = null): BrowserViewer =
        send("POST", listOf("browser", "viewer"), buildJsonObject {
            put("controllerId", identifier(controllerId)); put("generation", identifier(generation)); pageId?.let { put("pageId", identifier(it)) }
        })
    /** Never retried automatically: an uncertain input may already have reached the page. */
    suspend fun browserInput(controllerId: String, generation: String, pageId: String, command: BrowserCommand) {
        val receipt = send<BrowserInputReceipt>("POST", listOf("browser", "input"), buildJsonObject {
            put("controllerId", identifier(controllerId)); put("generation", identifier(generation)); put("pageId", identifier(pageId)); put("command", command.json())
        })
        if (!receipt.ok) throw ProtocolException("Browser input was not acknowledged")
    }
    suspend fun gadgetList(): GadgetsResponse = get(listOf("gadgets"))
    suspend fun gadgets(): List<Gadget> = gadgetList().gadgets
    suspend fun createGadgetPairing(name: String): GadgetPairingRecord =
        send("POST", listOf("gadgets", "pairings"), buildJsonObject {
            val label = name.take(64).trim()
            if (label.isNotEmpty()) put("name", label)
        }, expected = 201)
    suspend fun gadgetConversation(pairingId: String): GadgetConversation = send("POST", listOf("gadgets", "pairings", identifier(pairingId), "conversation"))
    suspend fun renameGadget(pairingId: String, name: String): Gadget {
        require(isValidGadgetName(name)) { "Use a name with 1–80 characters and no control characters." }
        return send("PATCH", listOf("gadgets", "pairings", identifier(pairingId)), buildJsonObject { put("name", name.trim()) })
    }
    suspend fun removeGadget(pairingId: String) { delete(listOf("gadgets", "pairings", identifier(pairingId)), "unpaired") }
    // Shared gadgets (contracts/gadget-sharing.md).
    /** The owner's members of a gadget: active first, then pending invites. */
    suspend fun gadgetMembers(pairingId: String): List<GadgetMember> =
        get<GadgetMembersResponse>(listOf("gadgets", "pairings", identifier(pairingId), "members")).members
    /** Invites someone to use the owner's gadget by email or phone number. */
    suspend fun inviteGadgetMember(pairingId: String, contact: InviteContact): GadgetMember =
        send<GadgetMemberResponse>("POST", listOf("gadgets", "pairings", identifier(pairingId), "members"), buildJsonObject {
            when (contact) { is InviteContact.Email -> put("email", contact.value); is InviteContact.Phone -> put("phone", contact.value) }
        }, expected = 201).member
    /** The owner removes a member or cancels an invite; a member passes their own membership to leave. */
    suspend fun removeGadgetMember(pairingId: String, memberId: String) {
        delete(listOf("gadgets", "pairings", identifier(pairingId), "members", identifier(memberId)), "removed")
    }
    /** Invites to this account that are still pending, newest first. */
    suspend fun gadgetInvites(): List<GadgetInvite> = get<GadgetInvitesResponse>(listOf("gadgets", "invites")).invites
    suspend fun acceptGadgetInvite(inviteId: String) = answerGadgetInvite(inviteId, "accept", "accepted")
    suspend fun declineGadgetInvite(inviteId: String) = answerGadgetInvite(inviteId, "decline", "declined")
    private suspend fun answerGadgetInvite(inviteId: String, action: String, expectedStatus: String) {
        val result = send<StatusResponse>("POST", listOf("gadgets", "invites", identifier(inviteId), action), buildJsonObject {})
        if (result.status != expectedStatus) throw ProtocolException("Unknown invite acknowledgment")
    }
    /** A ticket for this gadget's Live: issued only while the gadget is online (contracts/client-protocol.md, Gadget Live). */
    suspend fun gadgetLiveTicket(pairingId: String): GadgetLiveTicket = send("POST", listOf("gadgets", "pairings", identifier(pairingId), "live"), buildJsonObject {}, expected = 201)
    /** A ticket for the account's Call: starts one or joins the running one (contracts/client-protocol.md, Call). */
    suspend fun callTicket(taskId: String? = null): CallTicket = send("POST", listOf("calls"), buildJsonObject { taskId?.let { put("taskId", identifier(it)) } }, expected = 201)
    suspend fun echoCalendar(timeZone: String): EchoCalendar = get(listOf("listening", "calendar"), query("timeZone" to timeZone))
    suspend fun echoRecords(ids: List<String>): List<EchoRecord> {
        require(ids.size <= 180)
        if (ids.isEmpty()) return emptyList()
        return get<EchoPage>(listOf("listening", "segments"), query("ids" to ids.map(::identifier).joinToString(","))).segments
    }
    suspend fun echoHistory(cursor: String? = null, limit: Int = 30, before: String? = null, newer: Boolean = false): EchoPage {
        require(limit in 1..100 && (cursor == null || before == null) && (!newer || cursor != null))
        return get(listOf("listening", "segments"), query("limit" to limit.toString(), "cursor" to cursor, "before" to before, "direction" to if (newer) "newer" else null))
    }
    suspend fun echoRecordsBetween(from: String, to: String): List<EchoRecord> =
        get<EchoPage>(listOf("listening", "segments"), query("from" to from, "to" to to)).segments
    suspend fun updateEchoLabel(recordId: String, label: String?): EchoRecord {
        require(label == null || (label.length <= 80 && label.none { it.isISOControl() }))
        return send<SegmentResponse>("PATCH", listOf("listening", "segments", identifier(recordId), "location"), buildJsonObject { put("label", label?.let(::JsonPrimitive) ?: JsonNull) }).segment
    }
    suspend fun deleteEchoRecord(recordId: String) { delete(listOf("listening", "segments", identifier(recordId)), "deleted") }
    /**
     * Uploads an image with the [preview] the client made of it (contracts/attachments.md, Images): the preview first, as its own
     * `purpose: "preview"` upload, then the image, whose `complete` names it. A durably staged upload supplies a stable preview ID.
     */
    suspend fun uploadImageAttachment(id: String, name: String, mediaType: String, bytes: ByteArray, preview: EncodedImage, purpose: String? = null,
        previewId: String = UUID.randomUUID().toString()): UploadedAttachment {
        uploadAttachment(previewId, DeliveredFile.PREVIEW_NAME, "image/jpeg", preview.bytes, purpose = "preview")
        return uploadAttachment(id, name, mediaType, bytes, purpose = purpose, preview = PreviewReference(previewId, preview.width, preview.height))
    }

    suspend fun uploadAttachment(id: String, name: String, mediaType: String, bytes: ByteArray, purpose: String? = null, preview: PreviewReference? = null): UploadedAttachment {
        val limit = when (purpose) {
            null, DRIVE_UPLOAD_PURPOSE -> VideoSendRules.MAX_FILE_BYTES
            "preview" -> ImageUploadRules.PREVIEW_BYTES.toLong()
            "familyPhoto" -> if (mediaType.startsWith("image/", ignoreCase = true)) VideoSendRules.MAX_FILE_BYTES else ImageUploadRules.SEND_BYTES.toLong()
            else -> ImageUploadRules.SEND_BYTES.toLong()
        }
        require(bytes.size.toLong() in 1..limit)
        val owner = currentAccountId()
        val hash = java.security.MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
        val ticket: AttachmentUploadTicket = send("POST", listOf("attachments", "prepare"), ProtocolJson.encodeToJsonElement(AttachmentManifest(id, name, mediaType, bytes.size.toLong(), hash, purpose)))
        if (currentAccountId() != owner) throw AccountChangedException()
        when (ticket.status) {
            "upload" -> uploadAudio(UploadTicket("upload", ticket.url, ticket.headers), bytes)
            "uploaded", "ready" -> Unit
            else -> throw ProtocolException("Invalid file upload status")
        }
        if (currentAccountId() != owner) throw AccountChangedException()
        val completion = preview?.let { buildJsonObject { put("preview", ProtocolJson.encodeToJsonElement(it)) } } ?: JsonObject(emptyMap())
        val file: UploadedAttachment = send("POST", listOf("attachments", identifier(id), "complete"), completion)
        if (currentAccountId() != owner) throw AccountChangedException()
        if (file.id != id || file.status != "ready" || file.sizeBytes != bytes.size.toLong()
            || file.preview != preview?.let { ImagePreview("upload_${it.id}", it.width, it.height) }) throw ProtocolException("File acknowledgment does not match this upload")
        return file
    }

    /**
     * Uploads a prepared video straight from [source], never holding it in memory (contracts/attachments.md, Videos): the
     * [poster] first as its own `purpose: "preview"` upload, then the video, whose `complete` names the poster and carries
     * [video]. [progress] hears the share of the video's bytes sent so far.
     */
    suspend fun uploadVideoAttachment(id: String, name: String, source: File, video: AttachmentVideo, poster: EncodedImage?,
        mediaType: String = VideoSendRules.MEDIA_TYPE, previewId: String = UUID.randomUUID().toString(), progress: (Float) -> Unit = {}): UploadedAttachment {
        require(VideoSendRules.isVideo(mediaType))
        return uploadFileAttachment(id, name, mediaType, source, poster, previewId, video = video, progress = progress)
    }

    suspend fun uploadFileAttachment(id: String, name: String, mediaType: String, source: File, poster: EncodedImage?, previewId: String,
        purpose: String? = null, video: AttachmentVideo? = null, progress: (Float) -> Unit = {}): UploadedAttachment {
        require(purpose == null || purpose == DRIVE_UPLOAD_PURPOSE ||
            (purpose == "familyPhoto" && mediaType.startsWith("image/", ignoreCase = true) && poster == null && video == null))
        require(video == null || VideoSendRules.isVideo(mediaType))
        val owner = currentAccountId()
        val size = withContext(Dispatchers.IO) { source.length() }
        require(size in 1..VideoSendRules.MAX_FILE_BYTES)
        if (poster != null) uploadAttachment(previewId, DeliveredFile.PREVIEW_NAME, "image/jpeg", poster.bytes, purpose = "preview")
        val reference = poster?.let { PreviewReference(previewId, it.width, it.height) }
        val hash = withContext(Dispatchers.IO) { fileSha256(source) }
        if (currentAccountId() != owner) throw AccountChangedException()
        val ticket: AttachmentUploadTicket = send("POST", listOf("attachments", "prepare"), ProtocolJson.encodeToJsonElement(AttachmentManifest(id, name, mediaType, size, hash, purpose)))
        if (currentAccountId() != owner) throw AccountChangedException()
        when (ticket.status) {
            "upload" -> putUpload(UploadTicket("upload", ticket.url, ticket.headers), FileUploadBody(source, size, progress))
            "uploaded", "ready" -> Unit
            else -> throw ProtocolException("Invalid file upload status")
        }
        progress(1f)
        if (currentAccountId() != owner) throw AccountChangedException()
        val completion = buildJsonObject {
            reference?.let { put("preview", ProtocolJson.encodeToJsonElement(it)) }
            video?.let { put("video", ProtocolJson.encodeToJsonElement(it)) }
        }
        val file: UploadedAttachment = send("POST", listOf("attachments", identifier(id), "complete"), completion)
        if (currentAccountId() != owner) throw AccountChangedException()
        if (file.id != id || file.status != "ready" || file.sizeBytes != size || file.video != video
            || file.preview != reference?.let { ImagePreview("upload_${it.id}", it.width, it.height) }) throw ProtocolException("File acknowledgment does not match this upload")
        return file
    }

    /** A signed link that plays a ready video of this space for an hour, without this client's credentials. */
    suspend fun videoStream(fileId: String): VideoStreamLink {
        val link: VideoStreamLink = get(listOf("files", identifier(fileId), "stream"))
        if (!link.url.startsWith("https://")) throw ProtocolException("Video link is not secure")
        return link
    }

    private val notesPath = listOf("listening", "device-notes")

    suspend fun notesConsent(): DeviceNotesConsent = get(notesPath + "consent")

    suspend fun enableNotes(grantId: String): DeviceNotesConsent =
        send("POST", notesPath + "consent", buildJsonObject { put("grantId", identifier(grantId)) })

    suspend fun disableNotes(grantId: String) = sendNoContent("DELETE", notesPath + "consent" + identifier(grantId))

    suspend fun registerNote(id: String, grantId: String, start: String, zone: String) {
        val receipt = send<DeviceNoteReceipt>("POST", notesPath, buildJsonObject {
            put("sessionId", identifier(id))
            put("grantId", identifier(grantId))
            put("source", "phone")
            put("startedAt", start)
            put("timeZone", zone)
        })
        if (receipt.sessionId != id) throw ProtocolException("Invalid note registration")
    }

    suspend fun sendNoteParts(id: String, grantId: String, parts: List<DeviceNotePart>) {
        require(parts.size in 1..64)
        val receipt = send<DeviceNoteReceipt>("POST", notesPath + identifier(id) + "parts", buildJsonObject {
            put("grantId", identifier(grantId))
            put("parts", ProtocolJson.encodeToJsonElement(parts))
        })
        if (receipt.sessionId != id || receipt.accepted != parts.map { it.partId })
            throw ProtocolException("Invalid note part acknowledgment")
    }

    suspend fun endNote(id: String, grantId: String, end: String, count: Int) {
        val receipt = send<DeviceNoteReceipt>("POST", notesPath + identifier(id) + "end", buildJsonObject {
            put("grantId", identifier(grantId))
            put("endedAt", end)
            put("lastSequence", count)
        })
        if (receipt.sessionId != id) throw ProtocolException("Invalid note completion")
    }

    suspend fun notesPage(cursor: String? = null): DeviceNotesPage = get(notesPath, query("cursor" to cursor))

    suspend fun deviceNote(id: String): DeviceNote =
        get<DeviceNoteResponse>(notesPath + identifier(id)).session.also {
            if (it.sessionId != id) throw ProtocolException("Invalid note identity")
        }

    suspend fun noteParts(id: String, cursor: String? = null): DeviceNotePartsPage =
        get(notesPath + identifier(id) + "parts", query("cursor" to cursor))

    suspend fun removeNote(id: String) = sendNoContent("DELETE", notesPath + identifier(id))

    suspend fun registerPhoneRewind(sessionId: String, start: String, end: String, zone: String, summary: Boolean): EchoSession =
        echoSessionPost(listOf("listening", "sessions"), buildJsonObject {
            put("sessionId", identifier(sessionId))
            put("startedAt", start)
            put("plannedEndAt", end)
            put("timeZone", zone)
            put("source", "phone")
            put("transcriptionRoute", "device")
            put("deviceSummary", summary)
            put("deviceAudio", !summary)
        })

    suspend fun endPhoneRewind(sessionId: String, end: String, parts: List<DeviceRewindPart>, timed: Boolean): EchoSession =
        echoSessionPost(listOf("listening", "sessions", identifier(sessionId), "end"), buildJsonObject {
            put("endedAt", end)
            put("reason", if (timed) "duration" else "manual")
            put("parts", ProtocolJson.encodeToJsonElement(parts))
        })

    suspend fun submitPhoneTranscript(sessionId: String, part: DeviceRewindPart, segmentId: String, locale: String, text: String) {
        val sent = part.transcript(segmentId, locale, text)
        val receipt = send<DeviceTranscriptReceipt>("POST", listOf("listening", "sessions", identifier(sessionId), "transcripts"), sent)
        if (receipt.partId != part.partId || receipt.sequence != part.sequence || receipt.status != "transcribed")
            throw ProtocolException("Invalid device transcript acknowledgment")
    }

    suspend fun syncedRewindAudio(cursor: String? = null): SyncedRewindPage =
        get(listOf("listening", "device-audio"), query("cursor" to cursor))

    suspend fun preparePhoneAudio(manifest: UploadManifest): UploadTicket {
        require(manifest.batch.items.all { it.locations == null } && manifest.batch.streamId == manifest.batch.sessionId)
        return send("POST", listOf("listening", "device-audio"), ProtocolJson.encodeToJsonElement(manifest))
    }

    suspend fun completePhoneAudio(partId: String): BatchReceipt =
        send("POST", listOf("listening", "device-audio", identifier(partId), "complete"))

    suspend fun revokePhoneRewind(sessionId: String, summary: Boolean) =
        sendNoContent("DELETE", listOf("listening", "sessions", identifier(sessionId), if (summary) "device-summary" else "device-audio"))

    suspend fun prepareAudioUpload(manifest: UploadManifest): UploadTicket = send("POST", listOf("listening", "uploads"), ProtocolJson.encodeToJsonElement(manifest))
    suspend fun completeAudioUpload(batchId: String): BatchReceipt = send("POST", listOf("listening", "uploads", identifier(batchId), "complete"), expected = 202)
    suspend fun batchStatus(batchId: String): BatchStatus = get(listOf("listening", "batches", identifier(batchId)))
    suspend fun registerDevice(installationId: String, tools: List<String> = emptyList()): RegisteredDevice =
        send("POST", listOf("devices", "register"), buildJsonObject { put("installationId", identifier(installationId)); put("tools", JsonArray(tools.map(::JsonPrimitive))) })
    suspend fun pendingDeviceInvocations(deviceId: String): List<DeviceInvocation> =
        get<InvocationsResponse>(listOf("devices", identifier(deviceId), "tool-invocations"), query("status" to "pending")).invocations
    suspend fun claimDeviceInvocation(invocationId: String, deviceId: String): ToolClaim = send("POST", listOf("device-tool-invocations", identifier(invocationId), "claim"), buildJsonObject { put("deviceId", identifier(deviceId)) })
    suspend fun submitDeviceResult(invocationId: String, result: DeviceResult): ToolResultReceipt = send("POST", listOf("device-tool-invocations", identifier(invocationId), "result"), ProtocolJson.encodeToJsonElement(result))

    suspend fun uploadAudio(ticket: UploadTicket, exactBytes: ByteArray) = putUpload(ticket, exactBytes.toRequestBody())

    private suspend fun putUpload(ticket: UploadTicket, body: okhttp3.RequestBody) = withContext(Dispatchers.IO) {
        require(ticket.status == "upload")
        val url = ticket.url?.toHttpUrl() ?: throw ProtocolException("Upload ticket is missing a URL")
        validateBaseUrl(url, insecureLocalUploads, allowQuery = true)
        val builder = Request.Builder().url(url).put(body)
        ticket.headers.forEach { (name, value) ->
            if (name.equals("authorization", true) || name.equals("cookie", true) || name.equals("proxy-authorization", true) || name.equals("host", true))
                throw ProtocolException("Upload ticket attempted to set a credential or routing header")
            if (name.equals("content-length", true) && value.toLongOrNull() != body.contentLength())
                throw ProtocolException("Upload ticket size does not match the file")
            builder.header(name, value)
        }
        uploadHttp.newCall(builder.build()).awaitResponse().use { if (!it.isSuccessful) throw ApiException(it.code, "upload_http_error", "File upload failed (HTTP ${it.code})", it.code == 429 || it.code >= 500) }
    }

    private suspend inline fun <reified T> get(path: List<String>, query: Map<String, String> = emptyMap()): T = send("GET", path, null, query)
    private suspend inline fun <reified T> send(method: String, path: List<String>, body: JsonElement? = JsonObject(emptyMap()), query: Map<String, String> = emptyMap(), expected: Int = 200,
        alsoAccepted: Int? = null, gameSDK: String? = null): T = withContext(Dispatchers.IO) {
        val session = checkedSession()
        val outgoing = request(method, path, body, query).let {
            if (gameSDK == null) it else it.newBuilder().header("X-Toymix-SDK", gameSDK).build()
        }
        val exchange = when {
            path.firstOrNull() == "attachments" && path.last() == "complete" -> authorizedResponse(outgoing, session, completionHttp)
            path.take(2) == listOf("connectors", "custom") -> authorizedResponse(outgoing, session, customConnectorHttp)
            method == "PUT" && path.firstOrNull() in repeatableReports -> authorizedResponse(outgoing, session, queryHttp)
            method == "POST" && path == listOf("family", "code") -> authorizedResponse(outgoing, session, queryHttp)
            ticketRead(method, path) -> authorizedResponse(outgoing, session, queryHttp)
            method == "POST" && path == listOf("family") -> authorizedResponse(outgoing, session, freshConnectionHttp)
            else -> authorizedResponse(outgoing, session)
        }
        exchange.response.use {
            if (it.code != expected && it.code != alsoAccepted) throw decodeError(it)
            val source = it.body ?: throw ProtocolException("Response has no body")
            val raw = coroutineScope {
                val readingJob = currentCoroutineContext().job
                val closeOnCancel = launch(start = CoroutineStart.UNDISPATCHED) {
                    try { awaitCancellation() } finally { if (readingJob.isCancelled) exchange.call.cancel() }
                }
                try { source.string() }
                catch (error: IOException) { currentCoroutineContext().ensureActive(); throw error }
                finally { closeOnCancel.cancel() }
            }
            assertAccount(session)
            val decoded = try { ProtocolJson.decodeFromString<T>(raw) } catch (error: kotlinx.serialization.SerializationException) { throw ProtocolException("Malformed application response") }
            if (method == "GET") it.header("Impo-Data-Version")?.toLongOrNull()?.let { version ->
                syncResourceForRead(path, query)?.let { resource -> onDataVersion?.invoke(resource, version) }
            }
            decoded
        }
    }
    /** A request answered `204 No Content`. */
    private suspend fun sendNoContent(method: String, path: List<String>): Unit = withContext(Dispatchers.IO) {
        val session = checkedSession()
        val exchange = authorizedResponse(request(method, path, null, emptyMap()), session)
        exchange.response.use { if (it.code != 204) throw decodeError(it) }
        assertAccount(session)
    }
    private suspend fun delete(path: List<String>, expectedStatus: String) {
        val result = send<StatusResponse>("DELETE", path, null)
        if (result.status != expectedStatus) throw ProtocolException("Unknown deletion acknowledgment")
    }
    private fun request(method: String, path: List<String>, body: JsonElement?, query: Map<String, String>): Request {
        val url = base.newBuilder().apply {
            if (base.encodedPath.endsWith('/')) removePathSegment(base.pathSegments.lastIndex)
            addPathSegment("api"); addPathSegment("v1")
            path.forEach { addPathSegment(it) }
            query.forEach { (key, value) -> addQueryParameter(key, value) }
        }.build()
        return Request.Builder().url(url).header("Impo-Group-Chat", "1").header("Impo-AI-Disclosure", "2").interfaceLanguage(language()).apply { owner?.takeIf { ownerHeaderApplies(path) }?.let { header(OWNER_HEADER, it) } }
            .apply { if (messageSyncRead(method, path, query)) header(MESSAGE_SYNC_HEADER, "1").header(SYSTEM_MESSAGES_HEADER, "1") }.method(method, if (method == "GET" || (method == "DELETE" && body == null)) null else (body ?: JsonObject(emptyMap())).toString().toRequestBody("application/json; charset=utf-8".toMediaType())).build()
    }
    private data class AuthorizedResponse(val call: Call, val response: Response)
    private suspend fun authorizedResponse(request: Request, session: SessionToken, transport: OkHttpClient = if (request.method == "GET") queryHttp else http): AuthorizedResponse {
        assertAccount(session)
        val call = transport.newCall(request.newBuilder().header("Authorization", "Bearer ${session.value}").build())
        val response = call.awaitResponse()
        if (response.code != 401) return AuthorizedResponse(call, response)
        response.close()
        val refreshed = refreshMutex.withLock {
            val latest = tokenProvider.token()
            if (latest.accountId != session.accountId) throw AccountChangedException()
            if (latest.value != session.value) latest else tokenProvider.refresh(session)
        }
        if (refreshed.accountId != session.accountId) throw AccountChangedException()
        assertAccount(session)
        val refreshedCall = transport.newCall(request.newBuilder().header("Authorization", "Bearer ${refreshed.value}").build())
        return AuthorizedResponse(refreshedCall, refreshedCall.awaitResponse())
    }
    private suspend fun checkedSession(): SessionToken {
        val session = tokenProvider.token()
        boundAccount.compareAndSet(null, session.accountId)
        if (boundAccount.get() != session.accountId) throw AccountChangedException()
        return session
    }
    private suspend fun assertAccount(session: SessionToken) {
        currentCoroutineContext().ensureActive()
        if (tokenProvider.token().accountId != session.accountId) throw AccountChangedException()
    }
    private fun decodeError(response: Response): ApiException {
        val envelope = runCatching { ProtocolJson.parseToJsonElement(response.body?.string().orEmpty()).jsonObject }.getOrNull()
        val error = envelope?.get("error") as? JsonObject
        val code = (error?.get("code") as? JsonPrimitive)?.contentOrNull
        if (code == "ai_consent_required") onAiConsentRequired?.invoke()
        if (response.code == 403 && code == "owner_unavailable" && owner != null) onOwnerUnavailable?.invoke()
        val message = (error?.get("message") as? JsonPrimitive)?.contentOrNull
        val currentVersion = if (code == "drive_version_conflict") envelope?.get("currentVersion")?.let {
            runCatching { ProtocolJson.decodeFromJsonElement<DriveVersion>(it) }.getOrNull()
        } else null
        return ApiException(response.code, code ?: "http_error",
            message ?: "HTTP ${response.code}",
            (error?.get("retryable") as? JsonPrimitive)?.booleanOrNull ?: (response.code == 429 || response.code >= 500),
            (envelope?.get("requestId") as? JsonPrimitive)?.contentOrNull ?: response.header("X-Request-Id"), response.header("Retry-After"),
            serverMessage = message, currentDriveVersion = currentVersion)
    }
    private fun historyQuery(after: Int, limit: Int): Map<String, String> { require(after >= 0 && limit in 1..100); return query("afterSequence" to after.toString(), "limit" to limit.toString(), "usage" to usageFlag()) }
    private fun historyBeforeQuery(before: Long, limit: Int): Map<String, String> { require(before in 1..NEWEST_SEQUENCE && limit in 1..100); return query("beforeSequence" to before.toString(), "limit" to limit.toString(), "usage" to usageFlag()) }
    private fun usageFlag(): String? = if (askUsage) "true" else null
    private fun messageSyncRead(method: String, path: List<String>, query: Map<String, String>) = method == "GET" &&
        (path == listOf("sync") || (path == listOf("conversation") && "authorSequences" in query) || (path in localMainChatReads && localMainChat()))
    private val localMainChatReads = listOf(listOf("contexts"), listOf("read-state"), listOf("conversation"))
    private fun toolkit(value: String): String { require(Regex("[a-z0-9_]{1,64}").matches(value)); return value }
    private fun identifier(value: String): String { require(value.isNotBlank() && value.length <= 256 && '\u0000' !in value && value != "." && value != ".."); return value }
    private fun query(vararg entries: Pair<String, String?>): Map<String, String> = entries.mapNotNull { (key, value) -> value?.let { key to it } }.toMap()
}

/**
 * Whether [ImpoClient] accepts [url] as its base URL: no credentials, query or fragment; HTTPS, or, with [allowLocalHttp],
 * cleartext HTTP to a local host (loopback, the emulator host 10.0.2.2, private addresses). The same check the constructor
 * makes, so an app can refuse a URL with a message instead of a thrown exception.
 */
fun apiBaseUrlAllowed(url: String, allowLocalHttp: Boolean): Boolean =
    runCatching { validateBaseUrl(url.toHttpUrl(), allowLocalHttp) }.isSuccess

private fun validateBaseUrl(url: HttpUrl, allowLocal: Boolean, allowQuery: Boolean = false) {
    require(url.username.isEmpty() && url.password.isEmpty() && url.fragment == null && (allowQuery || url.query == null)) { "URL must not contain credentials, query or fragment" }
    val local = url.host in setOf("localhost", "127.0.0.1", "::1", "10.0.2.2") || url.host.startsWith("192.168.") || url.host.startsWith("10.") || Regex("172\\.(1[6-9]|2[0-9]|3[01])\\..+").matches(url.host)
    require(url.isHttps || (allowLocal && local)) { "HTTPS is required outside explicitly enabled local development" }
}
internal suspend fun Call.awaitResponse(): Response = suspendCancellableCoroutine { continuation ->
    continuation.invokeOnCancellation { cancel() }
    enqueue(object : Callback {
        override fun onFailure(call: Call, e: IOException) { if (!continuation.isCancelled) continuation.resumeWithException(e) }
        override fun onResponse(call: Call, response: Response) { continuation.resume(response) { _, value, _ -> value.close() } }
    })
}

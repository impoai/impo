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
/** The Feed card shape this client reads: flat cards (version 4) with `media` (version 5, contracts/moments.md). */
const val CARD_VERSION = "5"
/** The largest delivered file this client downloads. */
const val MAX_DOWNLOAD_BYTES = 104_857_600L

data class SessionToken(val accountId: String, val value: String) {
    init { require(accountId.isNotBlank()); require(value.isNotBlank() && value.none { it == '\r' || it == '\n' }) }
    override fun toString() = "SessionToken(accountId=$accountId, value=<redacted>)"
}
interface TokenProvider {
    suspend fun token(): SessionToken
    suspend fun refresh(rejected: SessionToken): SessionToken
}
class StaticTokenProvider(private val value: String, private val accountId: String = "local-development") : TokenProvider {
    override suspend fun token() = SessionToken(accountId, value)
    override suspend fun refresh(rejected: SessionToken) = token()
}
class AccountChangedException : CancellationException("The signed-in account changed")
class ApiException(
    val statusCode: Int, val code: String, override val message: String, val retryable: Boolean = false,
    val requestId: String? = null, val retryAfter: String? = null,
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
) {
    private val tokens = tokenProvider
    private val insecureLocalhost = allowInsecureLocalhost
    private val transport = httpClient
    /**
     * The same login acting for another owner, e.g. a device upload for a turn of [ownerId] (contracts/family.md,
     * Devices). It has no 403 hook: a refusal there never moves this client's own context.
     */
    fun forOwner(ownerId: String?): ImpoClient = if (ownerId == null || ownerId == owner) this
        else ImpoClient(base.toString(), tokens, insecureLocalhost, transport, ownerId).also { it.askUsage = askUsage }
    /**
     * The same account without `Impo-Owner`: for what belongs to the person in any space (creating a Family,
     * invites, joining by code, the context list; contracts/family.md, Several Families).
     */
    fun personal(): ImpoClient = if (owner == null) this
        else ImpoClient(base.toString(), tokens, insecureLocalhost, transport, null).also { it.askUsage = askUsage }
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
    private val http = httpClient.newBuilder().followRedirects(false).followSslRedirects(false).retryOnConnectionFailure(false).build()
    // Browsers/background pauses can outlive server keep-alive. Only reads may
    // transparently recover a stale pooled connection; commands keep their explicit retry policy.
    private val queryHttp = http.newBuilder().retryOnConnectionFailure(true).build()
    /**
     * `PUT /read-state/…` and `PUT /presence/…` say where this device stands: forward only or latest wins, so the same
     * report sent twice changes nothing. Like a read, each recovers a pooled connection the server has closed.
     */
    private val repeatableReports = setOf("read-state", "presence")
    // `GET /events` sends a keepalive every 25 s; a read that waits longer than three of them is a broken stream.
    private val customConnectorHttp = http.newBuilder().readTimeout(160, TimeUnit.SECONDS).build()
    private val eventsHttp = http.newBuilder().readTimeout(SYNC_READ_TIMEOUT_SECONDS, TimeUnit.SECONDS).build()
    // Deliberately independent: no application interceptors, cookies, authenticator or credentials.
    private val uploadHttp = OkHttpClient.Builder().followRedirects(false).followSslRedirects(false)
        .connectTimeout(20, TimeUnit.SECONDS).readTimeout(120, TimeUnit.SECONDS).writeTimeout(120, TimeUnit.SECONDS).build()
    private val insecureLocalUploads = allowInsecureLocalhost
    private val refreshMutex = Mutex()
    private val boundAccount = java.util.concurrent.atomic.AtomicReference<String?>(null)

    suspend fun currentAccountId(): String = checkedSession().accountId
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
    suspend fun registerPush(installationId: String, installationSecret: String, revision: Long, registrationId: String, token: String?, enabled: Boolean): PushRegistrationReceipt =
        send("PUT", listOf("notifications", "installations", identifier(installationId)), buildJsonObject {
            put("installationSecret", installationSecret); put("revision", revision); put("registrationId", registrationId); put("platform", "android")
            put("token", token?.let(::JsonPrimitive) ?: JsonNull); put("enabled", enabled)
        })
    suspend fun revokePush(installationId: String, installationSecret: String, revision: Long, registrationId: String): PushRevocationReceipt =
        send("DELETE", listOf("notifications", "installations", identifier(installationId)), buildJsonObject {
            put("installationSecret", installationSecret); put("revision", revision); put("registrationId", registrationId)
        })
    fun cancelInFlight() { http.dispatcher.cancelAll(); uploadHttp.dispatcher.cancelAll() }

    suspend fun googleBillingStatus(): GoogleBillingStatus = get(listOf("subscription", "google"))
    suspend fun submitGooglePurchase(token: String): AccountPlan =
        send<SubscriptionReceipt>("POST", listOf("subscription", "google"), buildJsonObject { put("purchaseToken", token) }).plan

    // Family (contracts/family.md). These routes always act for the person; the header is checked but changes nothing.
    /** The contexts the person can switch to: Personal first, then the Family if any. */
    suspend fun contexts(): List<OwnerContext> = get<ContextsResponse>(listOf("contexts")).contexts
    suspend fun family(): FamilyStatus = get<FamilyResponse>(listOf("family")).let { FamilyStatus(it.family, it.canCreate, it.creationRequiresPro) }
    suspend fun createFamily(name: String): Family =
        requireNotNull(send<FamilyResponse>("POST", listOf("family"), buildJsonObject { put("name", name.trim()) }, expected = 201).family) { "No Group in the answer" }
    suspend fun renameFamily(name: String): Family =
        requireNotNull(send<FamilyResponse>("PATCH", listOf("family"), buildJsonObject { put("name", name.trim()) }).family) { "No Group in the answer" }
    /**
     * Deletes the Family and all its data for every member; only after the person confirmed. A repeated request
     * answers 202 while the dissolve is unfinished and 404 `not_found` once it is complete: both mean it is done.
     */
    suspend fun dissolveFamily() {
        val result = try { send<StatusResponse>("DELETE", listOf("family"), buildJsonObject { put("confirm", true) }, expected = 202) }
            catch (error: ApiException) { if (error.statusCode == 404 && error.code == "not_found") return else throw error }
        if (result.status != "dissolving") throw ProtocolException("Unknown dissolve acknowledgment")
    }
    suspend fun leaveFamily() {
        val result = send<StatusResponse>("POST", listOf("family", "leave"), buildJsonObject {})
        if (result.status != "left") throw ProtocolException("Unknown leave acknowledgment")
    }
    suspend fun familyMembers(): List<FamilyMember> = get<FamilyMembersResponse>(listOf("family", "members")).members
    /** Makes an invite that is only a code, for one person; whoever enters it joins, signed in any way. */
    suspend fun createFamilyInvite(): FamilyMemberWithCode = send("POST", listOf("family", "members"), buildJsonObject {}, expected = 201)
    /** Removes a member or cancels an invite. */
    suspend fun removeFamilyMember(memberId: String) = delete(listOf("family", "members", identifier(memberId)), "removed")
    suspend fun familyInvites(): List<FamilyInvite> = get<FamilyInvitesResponse>(listOf("family", "invites")).invites
    suspend fun acceptFamilyInvite(inviteId: String): Family =
        requireNotNull(send<FamilyResponse>("POST", listOf("family", "invites", identifier(inviteId), "accept"), buildJsonObject {}).family) { "No Group in the answer" }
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
    /** A new code for a pending invite; the old one stops working. */
    suspend fun newInviteCode(memberId: String): InviteCode = send<InviteCodeResponse>("POST", listOf("family", "members", identifier(memberId), "code")).code
    /** Joins with a code as the signed-in account. A retry after a lost answer returns the same Family. */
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
    /** The user model (contracts/user-model.md). Reading never creates anything. */
    suspend fun userModel(): UserModel = get(listOf("user-model"))
    /** `GET /photo-life`: the person's photo evidence sources and the profile written from them (contracts/photo-life.md). Always Personal. */
    suspend fun photoLife(): PhotoLife = get(listOf("photo-life"))
    /** Delete profile: withdraws each source that is still open in the epoch [view] shows; answers the view after it. */
    suspend fun erasePhotoLife(view: PhotoLife): PhotoLife = send("POST", listOf("photo-life", "erase"), PhotoLifeText.eraseBody(view))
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
    /** Reads the newest page below `beforeSequence` (the newest page of all by default). `hasMore` points backward. */
    suspend fun conversationBefore(beforeSequence: Long = NEWEST_SEQUENCE, limit: Int = CONVERSATION_PAGE_SIZE): ConversationPage =
        get(listOf("conversation"), historyBeforeQuery(beforeSequence, limit))
    suspend fun sendMessage(command: MessageCommand, deviceId: String? = null, route: MainChatRoute = MainChatRoute.Agent,
        target: GadgetMentionTarget? = null): MessageReceipt {
        require(route != MainChatRoute.Members)
        val body = ProtocolJson.encodeToJsonElement(command).jsonObject.toMutableMap()
        deviceId?.let { body["deviceId"] = JsonPrimitive(identifier(it)) }
        target?.let { body["gadgetTarget"] = ProtocolJson.encodeToJsonElement(it) }
        val path = if (route == MainChatRoute.GroupAgent) listOf("family", "main-chat", "agent") else listOf("conversation", "messages")
        return send("POST", path, JsonObject(body), expected = 202)
    }
    suspend fun sendVoiceMessage(command: VoiceMessageCommand, deviceId: String? = null,
        route: MainChatRoute = MainChatRoute.Agent): VoiceMessageReceipt {
        require(route != MainChatRoute.Members)
        val body = ProtocolJson.encodeToJsonElement(command).jsonObject.toMutableMap()
        deviceId?.let { body["deviceId"] = JsonPrimitive(identifier(it)) }
        val path = if (route == MainChatRoute.GroupAgent) listOf("family", "main-chat", "agent", "voice-messages") else listOf("conversation", "voice-messages")
        return send<VoiceMessageReceipt>("POST", path, JsonObject(body), expected = 202).also {
            if (it.messageId.isBlank() || it.submissionId.isBlank()) throw ProtocolException("Voice response is missing its receipt")
            validateVoiceText(it.text)
        }
    }
    suspend fun sendGroupMessage(command: MessageCommand): GroupMessageReceipt = sendGroupMessage(
        ProtocolJson.encodeToJsonElement(command).jsonObject, "messages", "text",
    )

    suspend fun sendGroupVoiceMessage(command: VoiceMessageCommand): GroupMessageReceipt = sendGroupMessage(
        ProtocolJson.encodeToJsonElement(command).jsonObject, "voice-messages", "audio", "mimeType",
    ).also { validateVoiceText(it.text) }

    private suspend fun sendGroupMessage(body: JsonObject, endpoint: String, vararg content: String): GroupMessageReceipt {
        val allowed = setOf("clientMessageId", "attachmentIds", *content)
        return send<GroupMessageReceipt>("POST", listOf("family", "main-chat", endpoint), JsonObject(body.filterKeys { it in allowed }), expected = 201).also {
            if (it.messageId.isBlank() || it.sequence < 1) throw ProtocolException("Group response is missing its receipt")
        }
    }
    suspend fun tasks(echoNoteId: String? = null): List<TaskSummary> = get<TasksResponse>(listOf("tasks"), query("echoNoteId" to echoNoteId?.let(::identifier))).tasks
    suspend fun createTask(command: MessageCommand, echoNoteId: String? = null, feedSource: FeedTaskSource? = null): TaskReceipt {
        require(command.text.length <= 4000)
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
     * ([reportPresence]) alive. Ends when the server closes the stream.
     */
    fun events(device: String? = null): Flow<SyncEvent> = flow {
        val session = checkedSession()
        val request = request("GET", listOf("events"), null, query("device" to device, "client" to device?.let { "android" }))
            .newBuilder().header("Accept", "text/event-stream").build()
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
     * such as a card picture, may be up to 100 MB and must not be empty.
     */
    suspend fun downloadFile(file: DeliveredFile, directory: File): File = withContext(Dispatchers.IO) {
        require(file.fileId.matches(Regex("[A-Za-z0-9_-]{1,256}"))) { "Invalid file identifier" }
        val known = file.sizeBytes != DeliveredFile.UNKNOWN_SIZE
        require(!known || file.sizeBytes in 0..MAX_DOWNLOAD_BYTES) { "File is too large to download" }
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
    /** One request on a `/family/...` route for Family places (FamilyPlaces.kt), answered 200 with JSON. */
    internal suspend fun familyPlacesRequest(method: String, path: List<String>, body: JsonElement? = null, query: Map<String, String> = emptyMap()): JsonElement =
        send(method, listOf("family") + path.map { identifier(it) }, body, query)
    suspend fun echoSession(id: String): EchoSession = get<EchoSessionResponse>(listOf("listening", "sessions", identifier(id)), query("usage" to usageFlag())).session
    suspend fun echoSessions(cursor: String? = null): EchoSessionPage = get(listOf("listening", "sessions"), query("cursor" to cursor, "usage" to usageFlag()))
    suspend fun echoSpeakerNames(search: String = ""): List<EchoSpeakerName> = get<EchoSpeakerNamesResponse>(listOf("listening", "speaker-names"), query("q" to search)).names
    /** `reject` answers "no" to the label's suggestion instead of naming it. */
    suspend fun nameEchoSpeaker(id: String, speaker: String, name: String?, revision: Int, passRevision: Int, reject: Boolean = false): EchoSession =
        send<EchoSessionResponse>("PATCH", listOf("listening", "sessions", identifier(id), "speaker-names"), buildJsonObject {
            put("speaker", speaker); if (reject) put("reject", true) else put("name", name?.let(::JsonPrimitive) ?: JsonNull)
            put("revision", revision); put("passRevision", passRevision)
        }).session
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
    suspend fun saveSignIn(website: String, username: String, password: String, newId: String = UUID.randomUUID().toString()): VaultLogin {
        val existing = vaultLoginFor(vault().logins, website)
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
    suspend fun gadgets(): List<Gadget> = get<GadgetsResponse>(listOf("gadgets")).gadgets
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
    suspend fun reviewEchoSpeakers(recordId: String, review: EchoSpeakerReview): EchoRecord =
        send<SegmentResponse>("PATCH", listOf("listening", "segments", identifier(recordId), "speakers"), ProtocolJson.encodeToJsonElement(review)).segment
    /**
     * Uploads an image with the [preview] the client made of it (contracts/attachments.md, Images): the preview first, as its own
     * `purpose: "preview"` upload with a new ID on every attempt, then the image, whose `complete` names it.
     */
    suspend fun uploadImageAttachment(id: String, name: String, mediaType: String, bytes: ByteArray, preview: EncodedImage): UploadedAttachment {
        val previewId = UUID.randomUUID().toString()
        uploadAttachment(previewId, DeliveredFile.PREVIEW_NAME, "image/jpeg", preview.bytes, purpose = "preview")
        return uploadAttachment(id, name, mediaType, bytes, preview = PreviewReference(previewId, preview.width, preview.height))
    }

    suspend fun uploadAttachment(id: String, name: String, mediaType: String, bytes: ByteArray, purpose: String? = null, preview: PreviewReference? = null): UploadedAttachment {
        require(bytes.isNotEmpty() && bytes.size <= 10 * 1024 * 1024)
        val owner = currentAccountId()
        val hash = java.security.MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
        val ticket: AttachmentUploadTicket = send("POST", listOf("attachments", "prepare"), ProtocolJson.encodeToJsonElement(AttachmentManifest(id, name, mediaType, bytes.size, hash, purpose)))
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

    suspend fun prepareAudioUpload(manifest: UploadManifest): UploadTicket = send("POST", listOf("listening", "uploads"), ProtocolJson.encodeToJsonElement(manifest))
    suspend fun completeAudioUpload(batchId: String): BatchReceipt = send("POST", listOf("listening", "uploads", identifier(batchId), "complete"), expected = 202)
    suspend fun batchStatus(batchId: String): BatchStatus = get(listOf("listening", "batches", identifier(batchId)))
    suspend fun retryBatch(batchId: String) {
        val status = send<StatusResponse>("POST", listOf("listening", "batches", identifier(batchId), "retry"), expected = 202)
        if (status.status != "retry_requested") throw ProtocolException("Unknown batch retry acknowledgment")
    }
    suspend fun registerDevice(installationId: String, tools: List<String> = emptyList()): RegisteredDevice =
        send("POST", listOf("devices", "register"), buildJsonObject { put("installationId", identifier(installationId)); put("tools", JsonArray(tools.map(::JsonPrimitive))) })
    suspend fun pendingDeviceInvocations(deviceId: String): List<DeviceInvocation> =
        get<InvocationsResponse>(listOf("devices", identifier(deviceId), "tool-invocations"), query("status" to "pending")).invocations
    suspend fun claimDeviceInvocation(invocationId: String, deviceId: String): ToolClaim = send("POST", listOf("device-tool-invocations", identifier(invocationId), "claim"), buildJsonObject { put("deviceId", identifier(deviceId)) })
    suspend fun submitDeviceResult(invocationId: String, result: DeviceResult): ToolResultReceipt = send("POST", listOf("device-tool-invocations", identifier(invocationId), "result"), ProtocolJson.encodeToJsonElement(result))

    suspend fun uploadAudio(ticket: UploadTicket, exactBytes: ByteArray) = withContext(Dispatchers.IO) {
        require(ticket.status == "upload")
        val url = ticket.url?.toHttpUrl() ?: throw ProtocolException("Upload ticket is missing a URL")
        validateBaseUrl(url, insecureLocalUploads, allowQuery = true)
        val builder = Request.Builder().url(url).put(exactBytes.toRequestBody())
        ticket.headers.forEach { (name, value) ->
            if (name.equals("authorization", true) || name.equals("cookie", true) || name.equals("proxy-authorization", true) || name.equals("host", true))
                throw ProtocolException("Upload ticket attempted to set a credential or routing header")
            builder.header(name, value)
        }
        uploadHttp.newCall(builder.build()).awaitResponse().use { if (!it.isSuccessful) throw ApiException(it.code, "upload_http_error", "File upload failed (HTTP ${it.code})", it.code == 429 || it.code >= 500) }
    }

    private suspend inline fun <reified T> get(path: List<String>, query: Map<String, String> = emptyMap()): T = send("GET", path, null, query)
    private suspend inline fun <reified T> send(method: String, path: List<String>, body: JsonElement? = JsonObject(emptyMap()), query: Map<String, String> = emptyMap(), expected: Int = 200): T = withContext(Dispatchers.IO) {
        val session = checkedSession()
        val exchange = when {
            path.take(2) == listOf("connectors", "custom") -> authorizedResponse(request(method, path, body, query), session, customConnectorHttp)
            method == "PUT" && path.firstOrNull() in repeatableReports -> authorizedResponse(request(method, path, body, query), session, queryHttp)
            else -> authorizedResponse(request(method, path, body, query), session)
        }
        exchange.response.use {
            if (it.code != expected) throw decodeError(it)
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
        return Request.Builder().url(url).header("Impo-Group-Chat", "1").apply { owner?.takeIf { ownerHeaderApplies(path) }?.let { header(OWNER_HEADER, it) } }.method(method, if (method == "GET" || (method == "DELETE" && body == null)) null else (body ?: JsonObject(emptyMap())).toString().toRequestBody("application/json; charset=utf-8".toMediaType())).build()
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
        return ApiException(response.code, code ?: "http_error",
            (error?.get("message") as? JsonPrimitive)?.contentOrNull ?: "Request failed (HTTP ${response.code})",
            (error?.get("retryable") as? JsonPrimitive)?.booleanOrNull ?: (response.code == 429 || response.code >= 500),
            (envelope?.get("requestId") as? JsonPrimitive)?.contentOrNull ?: response.header("X-Request-Id"), response.header("Retry-After"))
    }
    private fun historyQuery(after: Int, limit: Int): Map<String, String> { require(after >= 0 && limit in 1..100); return query("afterSequence" to after.toString(), "limit" to limit.toString(), "usage" to usageFlag()) }
    private fun historyBeforeQuery(before: Long, limit: Int): Map<String, String> { require(before in 1..NEWEST_SEQUENCE && limit in 1..100); return query("beforeSequence" to before.toString(), "limit" to limit.toString(), "usage" to usageFlag()) }
    private fun usageFlag(): String? = if (askUsage) "true" else null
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

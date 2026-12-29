package ai.impo.data

import ai.impo.userText
import ai.impo.billing.*
import ai.impo.FamilyText
import ai.impo.familyError
import ai.impo.TransferLimit
import ai.impo.displayName
import ai.impo.lostFamilyNotice
import ai.impo.detail
import ai.impo.text
import ai.impo.summary
import ai.impo.gadgetInviteError
import ai.impo.label
import ai.impo.appString
import ai.impo.R
import android.app.Application
import android.app.Activity
import com.nomoat.voiceinput.VoiceStandby
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import ai.impo.ImpoApplication
import ai.impo.photoScope
import ai.impo.photoAccount
import ai.impo.client.*
import ai.impo.ui.ComposerSendFiles
import ai.impo.ui.MediaVoiceNoteSound
import ai.impo.ui.PreferenceHeardVoices
import ai.impo.ui.RecordedVoice
import ai.impo.ui.VoiceNotePlayer
import ai.impo.ui.groupPicture
import ai.impo.ui.groupAllowsSend
import ai.impo.ui.groupWorkAccess
import ai.impo.nativebridge.AacSpeechEncoder
import ai.impo.nativebridge.NativeBridge
import ai.impo.nativebridge.DeviceCoordinator
import ai.impo.nativebridge.DeviceDataAdapter
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.encodeToString
import java.io.File
import java.time.Instant
import java.time.ZoneId

internal data class PersonalRewindAudio(val scope: String? = null, val audio: String? = null, val confirmed: Boolean = false)

internal data class MovedGadget(val scope: String, val gadget: String, val group: OwnerContext)

data class AppState(
    val billing: ProBillingState = ProBillingState(),
    val webBilling: WebBillingState = WebBillingState(),
    val account: Account? = null, val profile: UserSettings = UserSettings(), val profileLoaded: Boolean = false,
    val chat: ConversationSession? = null, val taskSession: ConversationSession? = null,
    val deviceRecoveries: DeviceRecoveryState = DeviceRecoveryState(),
    val tasks: List<TaskSummary> = emptyList(), val briefs: List<Brief> = emptyList(), val briefCursor: String? = null,
    /** The day the Today list on screen is filtered to; null shows every day. */
    val briefDate: String? = null,
    val tasksLoaded: Boolean = false, val schedulesLoaded: Boolean = false, val briefsLoaded: Boolean = false,
    val briefSettings: BriefSettings? = null, val memories: List<Memory> = emptyList(),
    val memorySummary: MemorySummary = MemorySummary(0, emptyMap()), val memoryCursor: String? = null,
    val memoryCategory: String? = null, val memoriesLoaded: Boolean = false, val memoryPages: Map<String, MemoryPage> = emptyMap(),
    val drivePages: Map<String, DriveListing> = emptyMap(),
    val driveSkills: DriveSkills? = null,
    val newSkillDraft: String? = null,
    val connectors: List<Connector> = emptyList(),
    val connectorsLoaded: Boolean = false,
    /** How many connections need reconnecting, as the server counts them. */
    val connectorsExpired: Int = 0,
    val customConnectorsAvailable: Boolean = false,
    val connectorCatalogUnavailable: Boolean = false,
    val timeline: EchoTimeline? = null, val records: Map<String, EchoRecord> = emptyMap(),
    val recordErrors: Set<String> = emptySet(), val selectedRecord: EchoRecord? = null,
    val selectedEchoNote: EchoNote? = null,
    val echoSessions: List<EchoSession> = emptyList(), val echoSessionCursor: String? = null, val echoSessionsLoaded: Boolean = false,
    val selectedEchoSession: EchoSession? = null, val echoQuestions: List<TaskSummary> = emptyList(),
    val pendingEchoQuestion: MessageCommand? = null, val echoSpeakerNames: List<EchoSpeakerName> = emptyList(),
    val gadgets: List<Gadget> = emptyList(), val gadgetsLoaded: Boolean = false, val gadgetsIncomplete: Boolean = false,
    /** Invites to use someone else's gadget (contracts/gadget-sharing.md); read when Gadgets opens. */
    val gadgetInvites: List<GadgetInvite> = emptyList(),
    /** Members and pending invites of the owner's gadgets, by pairing; read when a gadget's page opens. */
    val gadgetMembers: Map<String, List<GadgetMember>> = emptyMap(),
    val browserEnabled: Boolean = false,
    /** Saved logins (contracts/vault.md); never holds a password. */
    val vaultEnabled: Boolean = false, val vaultLogins: List<VaultLogin> = emptyList(), val vaultLoaded: Boolean = false,
    val source: BriefSource? = null, val busy: Set<String> = emptySet(), val errors: Map<String, String> = emptyMap(),
    val pendingTask: String? = null,
    val taskOutgoing: List<OutboxEntry> = emptyList(),
    val echoOutgoing: List<OutboxEntry> = emptyList(),
    val pendingBriefDraft: BriefDraft? = null,
    val pendingTaskDraft: NewTaskDraft? = null,
    /** What Impo found from the profile links; null until read (or on a server without research). */
    val profileResearch: ProfileResearch? = null,
    val schedules: List<ScheduledTask> = emptyList(), val selectedSchedule: ScheduledTask? = null,
    /** How far the account has read Main Chat and Today (contracts/read-state.md); [readStateLoaded] once the server answered. */
    val readState: ReadState = ReadState(), val readStateLoaded: Boolean = false, val readStateRound: Int = 0,
    val sessions: SessionReads = SessionReads(), val viewingSession: String? = null,
    val scheduleRuns: List<ScheduledTaskRun> = emptyList(), val scheduleCursor: String? = null,
    /** What the agent understands about the user (contracts/user-model.md); null until read. */
    val userModel: UserModel? = null,
    val goals: List<ai.impo.client.UserModelThread>? = null,
    val leavingGoals: Set<String> = emptySet(),
    /** The person's photo life as the server holds it (contracts/photo-life.md); null until it was read. Indexing is on iPhone only. */
    val photoLife: PhotoLife? = null,
    /** The contexts this person can switch to (contracts/family.md); only Personal until read. */
    val contexts: List<OwnerContext> = emptyList(),
    val contextsRead: Boolean = false,
    internal val groupRoleRead: Long = 0,
    val profileRead: Boolean = false,
    val nameRequired: Boolean? = null,
    val profileRefused: Boolean = false, val profileOffline: Boolean = false,
    /** The person's Family, null when they have none; [familyLoaded] once the server answered. */
    val family: Family? = null, val familyLoaded: Boolean = false, val canCreateFamily: Boolean = true,
    val familyMembers: List<FamilyMember> = emptyList(), val familyMembersLoaded: Boolean = false,
    val familyPendingInvites: List<FamilyMember> = emptyList(),
    /** Invites to join a Family, for the invitee. */
    val familyInvites: List<FamilyInvite> = emptyList(),
    /** Families whose unsynced items wait on this phone for Retry or Delete. */
    val strandedFamilies: List<StrandedFamily> = emptyList(),
    /**
     * What this device kept of each space of the account (contracts/family-everyday.md, The switch's look). It is
     * carried over every rebuild, so a switch and a cold start draw the open space's own look before any answer.
     */
    val kept: KeptSpaces = KeptSpaces(),
    /** [profile] came from this device or the server, not the defaults before either. */
    val profileLocalLoaded: Boolean = false,
    /** The Family just created or joined, offered once on the Family page ("Open {name}"). */
    val familyOffer: Family? = null,
    val syncConnected: Boolean? = null,
    val hiddenMessages: Set<String> = emptySet(),
    val groupMutes: Map<String, Boolean> = emptyMap(),
) {
    /** The active Family, or null in Personal. */
    val activeFamily: ActiveContext? get() = account?.context
    val groupChat: Boolean get() = activeFamily != null && profile.familyChat == true
    val marks: Marks get() = sessions.marks(readState.spaces, account?.context?.ownerId)
    val badge: Int? get() = readState.badge(sessions, account?.context?.ownerId)
    val canSendMainChat: Boolean get() = chat != null && (activeFamily == null || profile.familyChat != null)
    val profileWorking: Boolean get() = "profile" in busy || "profileRead" in busy
    val agentMentionName: String get() = MainChatMentions.name
    val groupPermissions: ai.impo.client.GroupPermissions get() = ai.impo.client.GroupPermissions.of(activeFamily?.ownerId, family, contexts, kept)
    internal fun mayEditAgent(scope: String?): Boolean = scope != null && account?.contextScope == scope && groupPermissions.editsAgent
    fun canDeleteMessage(message: ConversationMessage): Boolean {
        if (chat == null || message.sequence <= 0 || runCatching { java.util.UUID.fromString(message.id) }.isFailure) return false
        val permissions = groupPermissions
        return !permissions.inGroup || permissions.editsAgent || message.role == "user" && message.author?.let { it.isFamily && it.self } == true
    }
    fun groupMuted(ownerId: String?): Boolean = ai.impo.client.groupMuted(ownerId, groupMutes, readState.spaces, family)
    val groupOwnerName: String? get() = family?.takeIf { it.id.equals(activeFamily?.ownerId, ignoreCase = true) }?.owner?.name?.trim()?.takeIf { it.isNotEmpty() }
    /**
     * Family shows only for an account the server allows (contracts/family.md, Feature gate). Until this device read
     * the profile, the switch kept from the last launch decides; this launch's reads can only take it away.
     */
    val familyVisible: Boolean get() = account?.context != null || (if (profileLocalLoaded) profile.family else kept.switchShown)
    /**
     * Their own Impo is set up (`onboarded`), so a lost Family sends them back to Personal (iOS personalSetUp). Before
     * this device read the profile it counts as set up, the case of nearly everyone.
     */
    val personalSetUp: Boolean get() = !profileLocalLoaded || profile.onboarded
    /** Joined a Family and never set up their own Impo (`onboarded` false): the whole app is the Family's. */
    val familyOnly: Boolean get() = profileLocalLoaded && profile.family && !profile.onboarded
    /** The profile is known well enough to show the app: read, or for someone with only a Family, kept on this device. */
    val profileReady: Boolean get() = profileLoaded || (familyOnly && account?.context != null)
    val accountReady: Boolean get() = profileReady && nameRequired != null && !profileRefused
    /** The switch in Main Chat's top bar shows (contracts/family-everyday.md): live once read, else as at the last launch. */
    val switchVisible: Boolean get() = familyVisible
    /** What the switch draws: only the open space's own kept look. */
    val switchLabel: SwitchLabel get() = switchLabel(activeFamily?.ownerId, activeFamily?.name, kept).let { label ->
        if (activeFamily == null && label.name != null) label.copy(name = profile.agentName) else label
    }
    val switchMenu: SwitchMenu get() = switchMenu(familyOnly, activeFamily?.ownerId, activeFamily?.name, contexts, family, familyMembers, familyInvites,
        readState.menuSpaces(sessions, account?.context?.ownerId), kept)
    val familySettingsShown: Boolean get() = familySettingsShown(activeFamily?.ownerId, contexts.ifEmpty { kept.contexts }, family)
    /** The Family's name for the line under page titles (contracts/family-everyday.md); null in Personal. */
    val spaceName: String? get() = activeFamily?.let { it.name.trim().ifEmpty { family?.name ?: FamilyText.family } }
    val shareSpaces: List<ShareSpace> get() = ShareSpaces.list(switchMenu, familyVisible)
    val shareSpacesKnown: Boolean get() = profileRead && ShareSpaces.known(contextsRead || errors[FAMILY_RESOURCE + "Contexts"] != null,
        kept.contexts.any { it.isFamily }, !profile.family)
    fun shareStep(share: SharedInput?): ShareStep? =
        share?.let { ShareSpaces.step(it.usable, it.space, shareSpaces, shareSpacesKnown, activeFamily?.ownerId, it.asking) }
}
internal data class NewCircle(val creation: ai.impo.ui.CircleCreation, val arrived: Boolean = false)
data class GroupRequest(val account: String, val owner: String, val route: String, val invite: Boolean = false, val typing: Boolean = false)
internal data class HomeWords(val login: String, val text: String)
/** A Today item waiting for its first Send; it has no task ID yet. */
data class NewTaskDraft(val text: String, val feedSource: FeedTaskSource)
/** A legacy Today prompt for Main Chat or an existing task. Never sent by itself. */
data class BriefDraft(val text: String, val taskId: String? = null)

data class DriveReveal(val scope: String, val itemId: String, val folder: Boolean, val detail: DriveItemDetail? = null)
internal fun currentDriveItemForFile(pages: Collection<DriveListing>, fileId: String): DriveItem? =
    pages.asSequence().flatMap { it.items.asSequence() }
        .firstOrNull { !it.isFolder && (it.fileId == fileId || it.currentVersion?.fileId == fileId) }
internal data class DriveChatDraft(val scope: String, val file: DriveFileReference, val quote: String?, val toAgent: Boolean)
/** The draft [composer] (`chat` or `task`) shows; a task composer only takes the draft of the task its session opened. */
internal fun briefDraftFor(draft: BriefDraft?, composer: String, sessionTaskId: String?): String? = draft?.takeIf {
    if (it.taskId == null) composer == "chat" else composer == "task" && sessionTaskId == it.taskId
}?.text
internal data class DriveUploadJob(
    val id: String,
    val account: String,
    val owner: String,
    val parentId: String?,
    val skill: Boolean,
    val file: DriveUploadFile,
    val uploadedId: String? = null,
    val busy: Boolean = true,
)

private const val SIGN_OUT_SERVER_WAIT_MILLIS = 3_000L
internal const val FAMILY_ROLE_AREA = "familyRole"
class AppViewModel(application: Application) : AndroidViewModel(application) {
    internal val recentAttachmentPhotos = MutableStateFlow<Pair<String, List<android.net.Uri>>?>(null)
    val app = application as ImpoApplication
    private val agentPhotos = PersonalAgentPhotos(File(app.noBackupFilesDir, "personal_agent_photos"))
    /** Debug builds only (MainActivity `impo.test.onboarding`): let a development account go through onboarding and the links prompt. */
    var debugOnboarding = false
    var debugTab: String? = null
    var debugAskShortIdle = false
    private val groupRequestFlow = MutableStateFlow<GroupRequest?>(null)
    val groupRequest = groupRequestFlow.asStateFlow()
    private val reviewGroupJoinFlow = MutableStateFlow<Pair<String, java.util.UUID>?>(null)
    internal val reviewGroupJoin = reviewGroupJoinFlow.asStateFlow()
    val groupOpens = MutableStateFlow(0)
    fun openGroup(target: OwnerContext?, route: String = "chat", invite: Boolean = false, typing: Boolean = false) {
        val account = mutable.value.account ?: return
        groupOpens.update { it + 1 }
        newCircleFlow.value = null
        groupRequestFlow.value = GroupRequest(account.id, ShareSpaces.key(target?.ownerId), route, invite, typing)
        switchContext(target)
    }
    internal val circleCreation = MutableStateFlow<ai.impo.ui.CircleCreation?>(null)
    private val newCircleFlow = MutableStateFlow<NewCircle?>(null)
    internal val newCircle = newCircleFlow.asStateFlow()
    internal fun arriveInNewCircle(ownerId: String): Boolean {
        val circle = newCircleFlow.value?.takeIf { !it.arrived && it.creation.group.id.equals(ownerId, ignoreCase = true) } ?: return false
        return newCircleFlow.compareAndSet(circle, circle.copy(arrived = true))
    }
    internal fun openNewCircle(creation: ai.impo.ui.CircleCreation) {
        if (!circleCreation.compareAndSet(creation, null)) return
        groupSetupOutcome.value = creation.invited.takeIf { it.isNotEmpty() }
            ?.let { ai.impo.ui.GroupSetupOutcome(creation.group.id, null, null, it, boosted = creation.group.boosted) }
        openFamilyOffer(creation.group, invite = creation.invited.isNotEmpty())
        newCircleFlow.value = NewCircle(creation)
    }
    internal val starredGroups = StarredGroups(application, viewModelScope)
    private val homeWordsFlow = MutableStateFlow<HomeWords?>(null)
    internal val homeWords = homeWordsFlow.asStateFlow()
    private val homeWordsRestored = mutableSetOf<String>()
    internal fun takeHomeWords(words: HomeWords): Boolean {
        val account = mutable.value.account?.takeIf { it.requestScope == words.login } ?: return false
        if (!homeWordsFlow.compareAndSet(words, null)) return false
        ChatDrafts(app).saveHomeWords(account, "")
        return true
    }
    internal fun askImpo(words: String, sends: Boolean = true): Boolean {
        val account = mutable.value.account ?: return false
        if (mutable.value.familyOnly) return false
        val drafts = ChatDrafts(app)
        val keep: () -> Unit = {
            homeWordsFlow.update { kept ->
                HomeWords(account.requestScope, kept?.takeIf { it.login == account.requestScope }?.let { ai.impo.nativebridge.ComposerVoice.draft(it.text, words) } ?: words)
            }
        }
        drafts.saveHomeWords(account, words)
        openGroup(null)
        viewModelScope.launch {
            val opened = state.first { it.account?.requestScope != account.requestScope || it.account?.context == null && it.chat != null }
            when {
                opened.account?.requestScope != account.requestScope -> Unit
                sends -> send(words, toAgent = true, captured = { drafts.saveHomeWords(account, "") }, captureFailed = keep)
                else -> keep()
            }
        }
        return true
    }
    fun consumeGroupRequest(request: GroupRequest) { groupRequestFlow.compareAndSet(request, null) }
    suspend fun groupPreview(ownerId: String?): ConversationMessage? {
        val account = mutable.value.account ?: return null
        return withContext(Dispatchers.IO) {
            runCatching { conversationCache.open(familyDataKey(account.id, ownerId), null).latest(1).lastOrNull() }.getOrNull()
        }
    }
    val familyHomeOnScreen = MutableStateFlow(false)
    val groupListOnScreen = MutableStateFlow(false)
    private val personalRewindAudioFlow = MutableStateFlow(PersonalRewindAudio())
    internal val personalRewindAudio: StateFlow<PersonalRewindAudio> = personalRewindAudioFlow.asStateFlow()
    fun refreshPersonalRewindAudio() {
        val account = mutable.value.account ?: return
        val client = api?.personal() ?: return
        val scope = account.requestScope
        accountScope.launch {
            val kept = if (account.context == null) mutable.value.profile.rewindAudio else app.settings.read(account.id).settings.rewindAudio
            if (mutable.value.account?.requestScope != scope) return@launch
            personalRewindAudioFlow.value = PersonalRewindAudio(scope, kept, confirmed = false)
            val remote = try { client.profile() } catch (cancelled: CancellationException) { throw cancelled } catch (_: Exception) { return@launch }
            if (mutable.value.account?.requestScope == scope)
                personalRewindAudioFlow.value = PersonalRewindAudio(scope, remote.rewindAudio?.takeIf { it in ai.impo.client.RewindAudio.all }, confirmed = true)
        }
    }
    /**
     * Debug builds only (MainActivity `impo.test.codeApi`, a local server): where a signed-out invite code is checked,
     * so a hand check never sends a code to production. Signed in, the account's own server is used.
     */
    var debugCodeApi: String? = null
    /** Where an invite code is checked: the signed-in account's server, else Impo's. */
    internal val codeCheckBaseUrl: String get() = state.value.account?.baseUrl ?: debugCodeApi?.takeIf { ai.impo.BuildConfig.DEBUG } ?: ai.impo.BuildConfig.API_BASE_URL
    val auth = app.auth
    private val mutable = MutableStateFlow(AppState())
    val state = mutable.asStateFlow()
    private val deletionNotices = AccountDeletionNotices()
    private val deletionCleanupLock = Mutex()
    val deletionReceipt = deletionNotices.visible
    fun dismissDeletionReceipt(requestId: String) = deletionNotices.dismiss(requestId)
    val deletionCleanupError = MutableStateFlow<String?>(null)
    private var api: ImpoClient? = null
    val debug = app.debug
    private val modelCatalogFlow = MutableStateFlow(ModelCatalogState())
    val modelCatalog = modelCatalogFlow.asStateFlow()
    private var accountJob = SupervisorJob()
    private var accountScope = CoroutineScope(viewModelScope.coroutineContext + accountJob)
    private val outbox = FileConversationOutboxStore(File(app.filesDir, "conversation_outbox"))
    private val attachmentStorage = ChatAttachmentStorage(File(app.filesDir, "chat_attachment_staging"))
    private val shareInbox = SharedInputInbox(File(app.filesDir, "shared_input_inbox"))
    private val shareLock = Mutex()
    private var shownShareOrigin: String? = null
    val share = MutableStateFlow<SharedInput?>(null)
    val receivingShare = MutableStateFlow(false)
    private var shareReader: Job? = null
    private val recoveryCommands = FileDeviceRecoveryCommandStore(File(app.filesDir, "device_recovery_commands"))
    private var recoverySession: DeviceRecoverySession? = null
    private var foreground = false
    private var foregroundRound = 0
    private var syncJob: Job? = null
    private var syncTracker = SyncTracker { null }
    private var spaceSync: SpaceSync? = null
    private var accountStreamJob: Job? = null
    private var accountStreamConnected = false
    private var accountStreamLogin: String? = null
    private var accountStreamClient: ImpoClient? = null
    private var accountStream = AccountStream { null }
    private var memberPresence = MemberPresenceUpdates()
    internal val forwarding = ai.impo.ui.MessageForwarding()
    private val usedReplies = MutableStateFlow(emptyMap<String, Set<String>>())
    internal val usedReplyLinks: StateFlow<Map<String, Set<String>>> = usedReplies
    private val voiceRecordings = VoiceRecordingFiles(attachmentStorage) { pcm ->
        withContext(Dispatchers.IO) { AacSpeechEncoder.encode(pcm, File(app.cacheDir, "voice-${java.util.UUID.randomUUID()}.m4a")) }
    }
    private val unsavedVoices = UnsavedVoices()
    internal val voiceNotes by lazy {
        VoiceNotePlayer(viewModelScope, MediaVoiceNoteSound(app), PreferenceHeardVoices(app),
            recorded = { unsavedVoices.audio(it) ?: voiceRecordings.read(it) }, place = { auth.state.value.account?.contextScope })
    }
    /** The `Impo-Data-Version` of the newest answer read per resource; a notice no newer is already on screen. */
    private val answered = java.util.concurrent.ConcurrentHashMap<String, Long>()
    /** Screens on view that show a resource the app does not always hold ([show]). */
    private val leases = mutableMapOf<String, Int>()
    /** Changed while not shown: read when next shown. */
    private val staleResources = mutableSetOf<String>()
    private val loadedResources = mutableSetOf<String>()
    private val browserNotices = MutableSharedFlow<Unit>(extraBufferCapacity = 1, onBufferOverflow = kotlinx.coroutines.channels.BufferOverflow.DROP_OLDEST)
    /** `browser` notices, for the browser screen and the browser cards in a conversation. */
    val browserChanges: Flow<Unit> = browserNotices
    private val familyPlacesNotices = MutableSharedFlow<String>(extraBufferCapacity = 4, onBufferOverflow = kotlinx.coroutines.channels.BufferOverflow.DROP_OLDEST)
    /** `familyLocations` and `familyLibrary` notices, for the screens that lease them (ui/FamilyLocationScreen.kt, ui/FamilySharedPhotosScreen.kt). */
    val familyPlacesChanges: Flow<String> = familyPlacesNotices
    private val driveNotices = MutableSharedFlow<Unit>(extraBufferCapacity = 1, onBufferOverflow = kotlinx.coroutines.channels.BufferOverflow.DROP_OLDEST)
    val driveChanges: Flow<Unit> = driveNotices
    private val familyNotices = MutableSharedFlow<Unit>(extraBufferCapacity = 1, onBufferOverflow = kotlinx.coroutines.channels.BufferOverflow.DROP_OLDEST)
    val familyChanges: Flow<Unit> = familyNotices
    internal val openGroupUsage = GroupUsageModel()
    private var groupChatShown = false
    private var groupUsageReading: String? = null
    private val purchaseEndings = MutableSharedFlow<Unit>(extraBufferCapacity = 1, onBufferOverflow = kotlinx.coroutines.channels.BufferOverflow.DROP_OLDEST)
    internal val purchaseEnded: Flow<Unit> = purchaseEndings
    private val driveSkillsRefresh = Mutex()
    private val driveUploadsFlow = MutableStateFlow<List<DriveUploadJob>>(emptyList())
    internal val driveUploads = driveUploadsFlow.asStateFlow()
    internal val driveWriting = DriveWritingStore(File(app.noBackupFilesDir, "drive_writing"))
    internal val driveChatDraft = MutableStateFlow<DriveChatDraft?>(null)
    /**
     * The directory name carries the stored part format; raise it when message parts change form. v2: generated UI cards became
     * widgets (contracts/generated-ui.md). Older directories are dropped, not migrated: the server has the current form.
     */
    private val conversationCache = FileConversationCacheStore(File(app.filesDir, LocalStorage.CHAT_CACHE))
    internal val downloads = DownloadedFiles(File(app.cacheDir, LocalStorage.DOWNLOADS))
    private val fileWork by lazy { SharedFileWork(viewModelScope) }
    private val messageSyncFiles = MessageSyncFiles(File(app.noBackupFilesDir, LocalStorage.MESSAGE_SYNC))
    private var messageSync: MessageSyncEngine? = null
    private var messageSyncJob: Job? = null
    private val messageSyncFlow = MutableStateFlow(MessageSyncState())
    internal val messageSyncState: StateFlow<MessageSyncState> = messageSyncFlow.asStateFlow()
    private val accountConnectionFlow = MutableStateFlow<Boolean?>(null)
    internal val accountConnection: StateFlow<Boolean?> = accountConnectionFlow.asStateFlow()
    private val copiedInvites = app.getSharedPreferences("family.firstOpenInvite", android.content.Context.MODE_PRIVATE)
    private var inviteFocused = false
    private var inviteEntry = 0L
    private var copiedInviteJob: Job? = null
    private val clipboard = app.getSystemService(android.content.Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
    private val network = NetworkReturns(app)
    internal val networkAvailable: StateFlow<Boolean?> = network.available
    private val foregroundReturns = MutableSharedFlow<Unit>(extraBufferCapacity = 1, onBufferOverflow = kotlinx.coroutines.channels.BufferOverflow.DROP_OLDEST)
    private val attachmentWake = MutableSharedFlow<Unit>(extraBufferCapacity = 1, onBufferOverflow = kotlinx.coroutines.channels.BufferOverflow.DROP_OLDEST)
    private val ownCopy = android.content.ClipboardManager.OnPrimaryClipChangedListener { if (inviteFocused) markClipSeen() }
    init { clipboard.addPrimaryClipChangedListener(ownCopy) }
    init { StickerStore.attach(app) { StickerContext(api, auth.state.value.account?.dataKey, state.value.account?.context?.ownerId) } }

    private fun clipStamp(): Long? = runCatching { clipboard.primaryClipDescription?.takeIf { it.hasMimeType("text/*") }?.timestamp }.getOrNull()
    private fun seenClip(): Long? = if (copiedInvites.contains("seenClip")) copiedInvites.getLong("seenClip", 0) else null
    private fun markClipSeen() {
        val stamp = runCatching { clipboard.primaryClipDescription?.timestamp }.getOrNull() ?: return
        copiedInvites.edit().putLong("seenClip", stamp).apply()
    }

    internal fun copyFamilyInviteLink(link: String) {
        clipboard.setPrimaryClip(android.content.ClipData.newPlainText(appString(R.string.app_state_invite_link), link))
        markClipSeen()
    }

    /** Window focus matters: Android does not let a background window read the clipboard. */
    fun copiedInviteFocus(focused: Boolean) {
        inviteFocused = focused
        if (!focused || copiedInviteJob?.isActive == true) return
        copiedInviteJob = viewModelScope.launch {
            fun next() = copiedInviteAction(inviteFocused, copiedInvites.getBoolean("referrerChecked", false),
                copiedInvites.getString("referrerCode", null).takeUnless { copiedInvites.getBoolean("consumed", false) }, clipStamp(), seenClip())
            var action = next()
            if (action == CopiedInviteAction.Referrer) {
                // Mark the attempt before connecting, including Play unavailable / APK installs.
                copiedInvites.edit().putBoolean("referrerChecked", true).apply()
                val code = readInstallReferrer(app)?.let(FamilyEverydayRules::installReferrerCode)
                copiedInvites.edit().putString("referrerCode", code).apply()
                action = next()
            }
            when (val ready = action) {
                is CopiedInviteAction.Open -> openInvite(ready.code)
                is CopiedInviteAction.Clipboard -> {
                    copiedInvites.edit().putLong("seenClip", ready.stamp).apply()
                    val code = runCatching { clipboard.primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.text?.toString() }.getOrNull()
                        ?.let(FamilyEverydayRules::copiedInvite) ?: return@launch
                    offerCopiedInvite(code, ready.stamp)
                }
                else -> Unit
            }
        }
    }

    private suspend fun offerCopiedInvite(code: String, stamp: Long) {
        if (networkAvailable.value == false) return
        val entry = inviteEntry
        val login = auth.state.first { !it.loading }
        if (login.refused || entry != inviteEntry || !inviteFocused || familyJoin.value != null || clipStamp() != stamp) return
        val account = login.account
        val baseUrl = account?.baseUrl ?: codeCheckBaseUrl
        val contexts: (suspend () -> List<OwnerContext>)? = if (account == null) null else {
            { ApiTransport.client(account.baseUrl, auth.personalRewindTokens(account)).contexts() }
        }
        val invite = checkedCopiedInvite(
            check = { checkInviteCode(baseUrl, code, language = ai.impo.AppLocale.language()) },
            contexts = contexts,
        ) ?: return
        if (auth.state.value.account?.requestScope != account?.requestScope || auth.state.value.refused ||
            entry != inviteEntry || !inviteFocused || familyJoin.value != null || clipStamp() != stamp) return
        inviteHandled()
        familyJoin.value = FamilyJoinFlow(this, code, invite)
    }

    private fun inviteHandled() {
        inviteEntry++
        copiedInvites.edit().putBoolean("consumed", true).remove("referrerCode").apply()
        if (inviteFocused) markClipSeen()
    }

    /** Joining with an invite code, over whatever the app shows; it outlives the sign-in it may need. */
    val familyJoin = MutableStateFlow<FamilyJoinFlow?>(null)
    fun startFamilyJoin(code: String? = null) { inviteHandled(); if (familyJoin.value == null) familyJoin.value = FamilyJoinFlow(this, code) }
    fun endFamilyJoin(flow: FamilyJoinFlow) { if (familyJoin.value === flow) { familyJoin.value = null; flow.close() } }
    /**
     * Opens the join screen for the code of an invite link and checks it at once, so a signed-in person sees who
     * invited them and joins with one tap (contracts/family-everyday.md, Invite links). A join already on screen
     * or waiting for sign-in keeps its own code.
     */
    fun openInvite(code: String) {
        inviteHandled()
        // A newer link replaces a join on screen, unless that one is joining now.
        familyJoin.value?.let { if (it.state.value.joining) return }
        val flow = FamilyJoinFlow(this, code)
        familyJoin.value = flow
        flow.check()
    }
    internal val joinSignedIn: Boolean
        get() = state.value.account?.contextScope?.let { it == auth.state.value.account?.contextScope } == true &&
            api != null && state.value.accountReady

    internal suspend fun prepareFamilyJoin(allowAI: Boolean): Boolean {
        val profile = profileSession ?: throw AccountChangedException()
        if (!joinSignedIn) throw AccountChangedException()
        if (allowAI && profile.state.value.settings.aiConsent != true) {
            if (!profile.setAiConsent(true)) throw IllegalStateException(appString(R.string.app_state_couldnt_record_your_choice_check))
        }
        return (profile.state.value.nameRequired ?: state.value.nameRequired) != false
    }

    internal suspend fun saveRequiredName(name: String) {
        val profile = profileSession ?: throw AccountChangedException()
        profile.saveRequiredName(name)
    }

    internal suspend fun redeemFamilyCode(code: String): Family {
        val client = api?.personal() ?: throw AccountChangedException()
        val account = state.value.account ?: throw AccountChangedException()
        check((profileSession?.state?.value?.nameRequired ?: state.value.nameRequired) == false) { appString(R.string.app_state_enter_your_name_before_joining) }
        val family = client.redeemInviteCode(code)
        if (state.value.account?.contextScope != account.contextScope) throw AccountChangedException()
        updateKept { it.withFamily(family.id, family.name, count = family.members) }
        mutable.update { it.copy(family = family, familyLoaded = true) }
        retryProfile(); refreshContexts(); refreshFamily()
        openGroup(OwnerContext(family.id, "family", family.name, family.role))
        return family
    }

    // Someone who joined only for the Family (contracts/family-everyday.md)

    private val personalSetupFlow = MutableStateFlow(false)
    /** Setting up an own agent, offered by the switch to someone with only a Family. Setup runs in Personal. */
    val personalSetup = personalSetupFlow.asStateFlow()
    fun startPersonalSetup() {
        if (!state.value.familyOnly) return
        personalSetupFlow.value = true
        openSpace(null)
    }
    /** Setup closed before it finished: back to the Family. */
    fun closePersonalSetup() { personalSetupFlow.value = false; enterFamilyIfOnly() }
    /**
     * Families that refused during this launch (it went: 403 `owner_unavailable`, gate closed, not listed), by owner id.
     * Someone with only a Family is not put back into one of them on their own: a Family still listed but refusing
     * every read would else be left and entered again without end. A switch, an alert, a join or an offer still opens it.
     */
    private val refusedFamiliesFlow = MutableStateFlow<Set<String>>(emptySet())
    val refusedFamilies = refusedFamiliesFlow.asStateFlow()
    /** Someone with only a Family is always in it, also when the space saved on this phone was Personal. */
    private fun enterFamilyIfOnly() {
        val shown = state.value
        if (!shown.familyOnly || personalSetupFlow.value || shown.account?.context != null) return
        familyOnlyOwner(shown.contexts, shown.family, refusedFamiliesFlow.value)?.let(::openSpace)
    }
    /** An explicit way into a space takes its refusal away: it is tried again, and a new refusal records it again. */
    private fun clearRefusal(target: OwnerContext?) {
        target?.let { space -> refusedFamiliesFlow.update { refused -> refused.filterNot { it.equals(space.ownerId, ignoreCase = true) }.toSet() } }
    }
    init {
        viewModelScope.launch {
            state.map { listOf(it.familyOnly, it.account?.context?.ownerId, it.contexts.filter { c -> c.isFamily }.map { c -> c.ownerId }, it.family?.id, it.profile.onboarded) }
                .distinctUntilChanged().collect {
                    // Setup finished: the person now has their own space and stays in it.
                    if (state.value.profile.onboarded && state.value.profileLocalLoaded) personalSetupFlow.value = false
                    enterFamilyIfOnly()
                }
        }
    }

    // The switch's look (contracts/family-everyday.md)

    /** The looks per account, in memory; the device copy is read once per process and written on every change. */
    private val keptSpaces = mutableMapOf<String, KeptSpaces>()
    /** The profile last shown per data key, so a switch back draws the space's own profile before the session reads it. */
    private val shownProfiles = mutableMapOf<String, UserSettings>()
    private val spaceLists = SpaceListMemory(File(app.filesDir, "space_lists_v1"))
    private fun updateKept(change: (KeptSpaces) -> KeptSpaces) {
        val account = mutable.value.account ?: return
        val old = keptSpaces[account.id] ?: mutable.value.kept
        val next = change(old)
        if (next == old) return
        keptSpaces[account.id] = next
        mutable.update { if (it.account?.id == account.id) it.copy(kept = next) else it }
        FaceCache.preload(app, next.families.values.flatMap { look -> look.people.mapNotNull { it.imageUrl } })
        viewModelScope.launch { runCatching { app.settings.saveKeptSpaces(account.id, next) } }
    }
    /** Keeps whether the switch showed, for the next cold start. */
    private fun keepSwitchShown() {
        val shown = mutable.value
        if (!shown.profileLoaded || !shown.familyLoaded) return
        updateKept { it.withSwitchShown(shown.profile.family) }
    }
    private var cachedAccountId: String? = null
    private val bodyCache = LinkedHashMap<String, EchoRecord>(180, .75f, true)
    private val hydrating = mutableSetOf<String>()
    private var memoryRequest = 0
    private var gadgetMutation = 0
    /** Read-state GETs in start order: an answer older than the last one applied is dropped. */
    private var readOrder = AnswerOrder()
    /** One `GET /read-state` at a time per account and space (contracts/read-state.md, Refresh). */
    private var readOne = OneReadAtATime()
    /** The furthest positions a server answer has shown; a failed write that a server read already shows committed. */
    private var serverToday: TodayReadState? = null
    private val pendingReadPrefs by lazy { app.getSharedPreferences("impo.pendingReads", android.content.Context.MODE_PRIVATE) }
    private val readsInFlight = mutableMapOf<String, Job>()
    private var savedReads: Map<String, Int>? = null
    private val presence = PresenceReporter(viewModelScope, settleMillis = PRESENCE_SETTLE_MILLIS) { report ->
        val client = accountStreamClient ?: api ?: return@PresenceReporter
        val device = app.push.installationId() ?: return@PresenceReporter
        client.reportPresence(device, report)
    }
    /** The Today date filter the screen applied last; internal refreshes keep it. */
    private var briefFilter: String? = null
    private var briefRequests = 0L
    /** A post opened from a notification, with the list request number it came after: older lists keep it. */
    private var openedBrief: Pair<Long, Brief>? = null
    private var accountGeneration = 0
    private var operationSequence = 0L
    private var groupReadSequence = 0L
    private val busyOperations = mutableMapOf<String, MutableSet<Long>>()
    private val latestOperations = mutableMapOf<String, Long>()
    private val refreshJobs = mutableMapOf<String, Job>()
    private var refreshGate = RefreshGate()
    private val regionFills = RegionFills()
    private val accountReads = FreshReads()
    private val gadgetBackoff = ReadBackoff()
    val devices = DeviceCoordinator(app)
    /** Photo Recap's index, in builds that have one (ai.impo.photos.PhotoFeature); null shows the stored profile as text. */
    val photos: ai.impo.photos.MyPhotosIndex? get() = app.photos
    /** Shares the person's photos with their Family from this phone (contracts/family-everyday.md, Shared photos); null in builds without the photo library. */
    internal val familyLibrary: FamilyLibrarySharer? = if (FamilyLibrarySharer.available) FamilyLibrarySharer(application) else null
    private var photoTransport: Pair<ImpoClient, ai.impo.photos.LivePhotoLifeTransport>? = null
    /**
     * The person's photo life on this phone (contracts/photo-life.md), with the index: always their own, whatever context
     * is open. Null in builds without a photo index.
     */
    val photoLife: ai.impo.photos.PhotoLifeModel? = app.photos?.let { index ->
        ai.impo.photos.PhotoLifeModel(index, ai.impo.photos.PhotoLifeServices(
            transport = { api?.let { client -> photoTransport?.takeIf { it.first === client }?.second ?: ai.impo.photos.LivePhotoLifeTransport(client).also { photoTransport = client to it } } },
            // A device belongs to its person: the ID the open context registered is this phone's in every context.
            deviceId = { auth.state.value.account?.let { devices.deviceIdFor(it.dataKey) } },
            aiConsent = { mutable.value.profile.aiConsent },
            // After a launch without a connection the account's profile was never read: read it again when a question or
            // the profile needs it. Opening Photo Recap registers this phone for the person's own agent.
            prepare = { myPhotosShown(); if (mutable.value.profile.aiConsent == null) { retryProfile(); refreshJobs["profile"]?.join() } },
        ))
    }
    /** The same personal Main Chat, opened from Photo Recap without switching a Family-only account into setup. */
    private val photoChatFlow = MutableStateFlow<ConversationSession?>(null)
    val photoChat = photoChatFlow.asStateFlow()
    private var photoChatClient: ImpoClient? = null
    fun openPhotoMainChat() {
        val signedIn = mutable.value.account ?: return
        val account = signedIn.copy(context = null)
        val session = if (mutable.value.activeFamily == null) mutable.value.chat else photoChatFlow.value ?: run {
            val client = ApiTransport.client(account.baseUrl, auth.tokenProvider(signedIn, account.dataKey))
            photoChatClient = client
            ConversationSession(client, account.dataKey, store = outbox, scope = accountScope,
                deviceId = { devices.deviceIdFor(signedIn.dataKey) }, cacheStore = conversationCache, messageSync = { messageSync })
        }
        photoChatFlow.value = session
        session?.setForeground(foreground)
        accountScope.launch { session?.refresh() }
    }
    fun sendPhotoChatCaptured(text: String, captured: () -> Unit) {
        val chat = photoChatFlow.value ?: return
        launch("photoChat") { chat.send(text) { app.appReview.sent(); captured() } }
    }
    fun sendPhotoChat(text: String) { sendPhotoChatCaptured(text) {} }
    fun retryPhotoChat(clientId: String? = null) { val chat = photoChatFlow.value ?: return; launch("photoChat") { if (clientId == null) chat.retryPending() else chat.retry(clientId) } }
    fun dismissPhotoChatFailure(clientId: String) {
        val chat = photoChatFlow.value ?: return
        launch("photoChat") { chat.dismissFailed(clientId) }
    }
    fun reloadPhotoChat() { val chat = photoChatFlow.value ?: return; launch("photoChat") { chat.refresh() } }
    fun cancelPhotoChat() { val chat = photoChatFlow.value ?: return; launch("photoChat") { chat.cancel() } }
    fun olderPhotoChat() { val chat = photoChatFlow.value ?: return; launch("photoChat") { chat.loadOlder() } }
    suspend fun downloadPhotoChatFile(file: DeliveredFile): File {
        val session = photoChatFlow.value ?: throw AccountChangedException()
        val account = mutable.value.account ?: throw AccountChangedException()
        val stored = (photoChatClient ?: api?.personal() ?: throw AccountChangedException()).downloadFile(file, downloads.folder(account, null))
        if (photoChatFlow.value !== session) { stored.delete(); throw AccountChangedException() }
        DownloadedFiles.markUsed(stored)
        return stored
    }

    /** Photo Recap was shown in this sign-in: photo questions and the profile need this phone registered for the person's agent. */
    private var myPhotosOpened = false
    fun myPhotosShown() {
        myPhotosOpened = true
        photos?.observeLibrary(app)
        accountScope.launch { runCatching { devices.refreshTools() } }
    }
    /**
     * Whether this server hands out the photo models is in the profile, which may have been read before it did. While My
     * photos says "not available" it reads the profile again: when it opens, when the app comes back, and on Check again.
     */
    suspend fun recheckPhotoModels() {
        if (!myPhotosOpened || mutable.value.profile.photoModels) return
        retryProfile(); refreshJobs["profile"]?.join()
    }
    init {
        val index = app.photos
        val life = photoLife
        if (index != null && life != null) {
            devices.photos = ai.impo.photos.MyPhotosToolHost(index, account = { auth.state.value.account?.let(::photoAccount) },
                personalId = { profileSession?.serverAccountId?.value }, consent = { mutable.value.profile.aiConsent })
            // Search turned on or off, or the index changed account: the connection registers the tools anew.
            viewModelScope.launch {
                index.state.map { it.isEnabled to it.account?.scope }.distinctUntilChanged().drop(1).collect { runCatching { devices.refreshTools() } }
            }
            // The profile follows the index wherever the person is in the app (contracts/photo-life.md, Incremental rules):
            // evidence goes out when a run ends and each time the indexed count doubled; without the index or the access to
            // the photos, what this phone contributed is withdrawn.
            viewModelScope.launch { index.state.map { it.batchCount }.distinctUntilChanged().drop(1).collect { life.indexChanged(ai.impo.photos.PhotoLifeModel.Change.Batch) } }
            viewModelScope.launch { index.state.map { it.libraryVersion }.distinctUntilChanged().drop(1).collect { life.indexChanged(ai.impo.photos.PhotoLifeModel.Change.Library) } }
            viewModelScope.launch {
                index.state.map { ai.impo.photos.PhotoProgress.of(it.state) }.distinctUntilChanged().drop(1).collect { progress ->
                    when (progress) {
                        is ai.impo.photos.PhotoProgress.Paused, is ai.impo.photos.PhotoProgress.Unfinished, is ai.impo.photos.PhotoProgress.UpToDate ->
                            life.indexChanged(ai.impo.photos.PhotoLifeModel.Change.RunEnded)
                        ai.impo.photos.PhotoProgress.NeedsAccess -> life.indexUnavailable()
                        else -> {}
                    }
                }
            }
            // Photo Recap follows the signed-in person, whatever the context.
            viewModelScope.launch { auth.state.map { it.account?.let(::photoAccount) }.distinctUntilChanged().collect { life.use(it) } }
        }
    }
    val deviceAdapter = DeviceDataAdapter(app)
    private var taskCreator: DurableTaskCreator? = null
    private var echoPresentation = 0L
    private var activeEchoSessionId: String? = null
    private val echoSessionViewers = mutableMapOf<String, Int>()
    private var echoTimelineLeases = 0
    private val echoTimelineOpen get() = echoTimelineLeases > 0
    private val questionCreators = mutableMapOf<String, DurableTaskCreator>()
    private var profileSession: AccountProfileSession? = null
    private var playStore: GooglePlayStore? = null
    private var proSession: ProBillingSession? = null
    private var webPlan: WebBilling? = null
    init {
        // Earlier caches hold widget tool parts and card forms that no longer render.
        viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) {
            LocalStorage.olderChatCaches.forEach { File(app.filesDir, it).deleteRecursively() }
            runCatching { conversationCache.removeDiscarded() }
        }
        viewModelScope.launch {
            // Usage applies from the next conversation read; the model catalog is available in every mode.
            debug.enabled.collect { on ->
                api?.askUsage = on
                if (mutable.value.echoSessionsLoaded) refreshEchoSessions()
                activeEchoSessionId?.let(::openEchoSession)
                // Model choices are available outside Debug mode.
            }
        }
        viewModelScope.launch {
            app.settings.deletionReceipt()?.let { finishLocalDeletion(it) }
            app.settings.pendingDeletion()?.let { intent ->
                val receipt = runCatching { ApiTransport.client(intent.baseUrl, StaticTokenProvider(intent.challenge.token)).accountDeletionStatus(intent.challenge.challengeId) }.getOrNull()
                if (receipt != null && app.settings.pendingDeletion()?.challenge?.challengeId == intent.challenge.challengeId) {
                    val saved = SavedAccountDeletion(intent.accountId, intent.baseUrl, intent.development, receipt)
                    app.settings.saveDeletion(saved)
                    deletionCleanupError.value = null
                    deletionNotices.confirmed(saved, auth.state.value.account?.id)
                    finishLocalDeletion(saved)
                }
            }
        }
        // A rename keeps the context scope, so the collector below never sees it. refreshContexts() writes the name
        // GET /contexts gives into the active context; the banner, account control and Settings show it from here.
        viewModelScope.launch {
            auth.state.collect { next ->
                next.account?.let { deletionNotices.signedIn(it.id) }
                mutable.update { shown -> sameContextUpdate(shown.account, next.account)?.let { shown.copy(account = it) } ?: shown }
            }
        }
        viewModelScope.launch { network.returns.collect { auth.retryNow(); deliverQueuedChat(); resumeDriveWriting() } }
        viewModelScope.launch {
            val loginReady = auth.state.map { Triple(it.account?.contextScope, it.restoring, it.refused) }.distinctUntilChanged().map { }
            val shownSpace = mutable.map { it.account?.contextScope to it.groupWorkAccess.allowsWork }.distinctUntilChanged().map { }
            merge(loginReady, shownSpace, network.returns, foregroundReturns, attachmentWake).collect { resumeAttachmentSends() }
        }
        viewModelScope.launch {
            merge(auth.state.map { it.account?.attachmentOrigin() }.distinctUntilChanged().map { }, foregroundReturns)
                .collect { shareLock.withLock { showNextShare() } }
        }
        viewModelScope.launch { networkAvailable.collect { if (it == false) messageSync?.wentOffline() } }
        viewModelScope.launch {
            var previous: QueuedChatGate? = null
            combine(auth.state, mutable) { signIn, shown -> QueuedChatGate(shown.chat, chatWaitsForAccount(signIn.restoring, shown.profileOffline), shown.syncConnected == true) }
                .distinctUntilChanged().collect { next -> if (next.opensAfter(previous)) deliverQueuedChat(); previous = next }
        }
        viewModelScope.launch {
            var waiting: String? = null
            auth.state.collect { next ->
                val login = next.account?.requestScope
                if (waiting != null && waiting == login && !next.restoring) signInRestored()
                waiting = login?.takeIf { next.restoring }
            }
        }
        viewModelScope.launch {
            mutable.map { it.account to SpaceLists.of(it) }.distinctUntilChanged().collect { (account, lists) ->
                if (account != null && account.contextScope == auth.state.value.account?.contextScope) {
                    val key = SpaceListKey.of(account)
                    spaceLists.keep(key, lists)
                    launch { runCatching { spaceLists.persist(key) } }
                }
            }
        }
        viewModelScope.launch {
            auth.state.distinctUntilChangedBy { it.account?.contextScope }.collect { accountState ->
                playStore?.close(); playStore = null; proSession = null; webPlan = null
                accountGeneration++
                voiceNotes.stop()
                openGroupUsage.close(); groupUsageReading = null
                recentAttachmentPhotos.value = null
                driveChatDraft.value = null
                busyOperations.clear(); latestOperations.clear(); refreshJobs.clear(); refreshGate = RefreshGate()
                photoChatFlow.value?.takeIf { it !== mutable.value.chat }?.close(); photoChatFlow.value = null
                photoChatClient?.cancelInFlight(); photoChatClient = null
                mutable.value.chat?.close(); mutable.value.taskSession?.close(); api?.cancelInFlight()
                accountJob.cancel(); accountJob = SupervisorJob(viewModelScope.coroutineContext[Job])
                accountScope = CoroutineScope(viewModelScope.coroutineContext + accountJob)
                driveUploadsFlow.update { jobs -> jobs.filter { it.account == accountState.account?.requestScope }.map { it.copy(busy = false) } }
                recoverySession = null; syncJob = null; spaceSync = null
                answered.clear(); leases.clear(); staleResources.clear(); loadedResources.clear()
                bodyCache.clear(); hydrating.clear(); questionCreators.clear(); activeEchoSessionId = null; taskCreator = null; profileSession = null; memoryRequest++
                readOrder = AnswerOrder(); readOne = OneReadAtATime(); serverToday = null
                readsInFlight.clear()
                if (accountState.account?.requestScope != accountStreamLogin) prepareAccountStream(accountState.account)
                briefFilter = null; openedBrief = null
                accountState.account?.let { runCatching { downloads.keepOnlyAccount(SpaceListKey.accountTag(it.baseUrl, it.id)) } }
                val account = accountState.account
                // The space chosen last on this device opens at once, before any network answer (contracts/family-everyday.md,
                // The switch's look); this launch's /profile and /contexts can only take it away.
                if (account != null && account.context == null && contextChecked.add(account.requestScope)) {
                    val saved = runCatching { app.settings.activeContext(account.id) }.getOrNull()
                    if (saved != null && auth.switchContext(account, saved)) return@collect
                }
                // Stored conversations belong to the account that left this device; a cold start keeps them.
                if (cachedAccountId != null && cachedAccountId != account?.id) runCatching { conversationCache.removeAll() }
                cachedAccountId = account?.id
                api = account?.let { ApiTransport.client(it.baseUrl, auth.tokenProvider(it), owner = it.context?.ownerId, localMainChat = ::storeShowsPreviews) }
                api?.askUsage = debug.enabled.value
                api?.let { client -> client.onDataVersion = { resource, version -> if (api === client) answered.merge(resource, version, ::maxOf) } }
                syncTracker = SyncTracker { account?.let { devices.deviceIdFor(it.id) } }
                if (accountReadNeeded(account?.requestScope, modelsRead(), ReadNeed.OncePerLogin)) { modelCatalogFlow.value = ModelCatalogState(); refreshModels() }
                else modelCatalogFlow.update { it.copy(busy = false) }
                val chat = account?.let { ConversationSession(api!!, it.dataKey, store = outbox, scope = accountScope, deviceId = { devices.deviceIdFor(it.id) }, cacheStore = conversationCache,
                    accountRecovering = { chatWaitsForAccount(auth.state.value.restoring, mutable.value.profileOffline) },
                    messageSync = { messageSync }, spaceOwner = it.context?.ownerId,
                    attachmentUploader = attachmentUploader(api!!, it), releaseUploads = attachmentStorage::release,
                    voices = voiceRecordings, unsavedVoices = unsavedVoices, online = { networkAvailable.value != false }) }
                chat?.setForeground(foreground)
                // The open space's own look and profile draw in the first frame: from memory after a switch, from this
                // device after a cold start, never the defaults or the previous space's.
                val kept = account?.let { keptSpaces.getOrPut(it.id) { runCatching { app.settings.keptSpaces(it.id) }.getOrDefault(KeptSpaces()) } } ?: KeptSpaces()
                val shownProfile = account?.let { shownProfiles[it.dataKey] ?: runCatching { ContextProfilePreferences(app.settings, it.id).read(it.dataKey).settings }.getOrNull() }
                val tools = account?.let { runCatching { app.settings.keptTools(it.id) }.getOrNull() } ?: KeptAccountTools()
                (switchLabel(account?.context?.ownerId, account?.context?.name, kept).picture as? SwitchPicture.Faces)?.let { faces ->
                    FaceCache.loadKept(app, faces.people.mapNotNull { it.imageUrl })
                }
                // After a switch the last spaces and badge stay until the new space's read answers (contracts/read-state.md,
                // Spaces); another account, or none, starts without them.
                val samePerson = mutable.value.takeIf { account != null && it.account?.id == account.id && it.account?.baseUrl == account.baseUrl }
                val sameLogin = samePerson?.takeIf { it.account?.requestScope == account?.requestScope }
                val sameSpace = samePerson?.takeIf { it.account?.context?.ownerId == account?.context?.ownerId }
                val shown = samePerson?.readState
                if (sameSpace == null) presence.update(foreground, null)
                if (account != null && homeWordsRestored.add(account.requestScope)) ChatDrafts(app).restoreHomeWords(account)
                val listKey = account?.let { SpaceListKey.of(it) }
                listKey?.let { runCatching { spaceLists.load(it) } }
                mutable.value = spaceLists.restore(listKey, AppState(account = account, chat = chat, kept = kept, contexts = kept.contexts,
                    profile = shownProfile ?: UserSettings(), profileLocalLoaded = shownProfile != null,
                    profileLoaded = shownProfile != null && (shownProfile.onboarded || account.development),
                    nameRequired = sameLogin?.nameRequired,
                    contextsRead = sameLogin?.contextsRead == true, familyInvites = sameLogin?.familyInvites.orEmpty(),
                    readState = shown?.acrossSwitch() ?: ReadState(), sessions = samePerson?.sessions ?: SessionReads(sent = account?.let(::loadPendingReads).orEmpty()),
                    viewingSession = sameSpace?.viewingSession).let { KeptToolRules.state(it, tools.space(account?.dataKey.orEmpty())) })
                if (account != null) {
                    if (account.requestScope == accountStreamLogin) useMainChatInventory(messageSyncFlow.value)
                    sendPendingReads()
                    // Items of a lost Family wait for Retry or Delete. Entering that Family again resumes them, so its record ends.
                    accountScope.launch {
                        val stranded = runCatching { app.settings.updateStrandedFamilies(account.id) { list -> list.filter { it.ownerId != account.context?.ownerId } } }.getOrNull()
                        if (stranded != null && auth.state.value.account?.contextScope == account.contextScope) mutable.update { it.copy(strandedFamilies = stranded) }
                    }
                    val generation = accountGeneration
                    val profile = AccountProfileSession(account.dataKey, ContextProfilePreferences(app.settings, account.id), HttpProfileApi(api!!),
                        isCurrent = { generation == accountGeneration && auth.state.value.account?.contextScope == account.contextScope },
                        fallbackName = account.name, development = account.development,
                        device = { DeviceRegion.current(ai.impo.AppLocale.systemLocale()) }, fills = regionFills)
                    profileSession = profile
                    accountScope.launch { keepRestoring(profile) }
                    val client = api!!
                    // The Family is gone for this person (left, removed, dissolved): back to Personal (contracts/family.md).
                    client.onOwnerUnavailable = { accountScope.launch { if (generation == accountGeneration) fallBackToPersonal(account, unavailable = true) } }
                    // Another device withdrew AI consent: show the disclosure in place of the app (contracts/client-protocol.md).
                    client.onAiConsentRequired = { accountScope.launch { runCatching { if (profileSession === profile) profile.aiConsentRequired() } } }
                    val current = { generation == accountGeneration && auth.state.value.account?.contextScope == account.contextScope }
                    val recoveries = DeviceRecoverySession(HttpDeviceRecoveryApi(client), account.dataKey, recoveryCommands, current,
                        prepareDevice = devices::prepareRecovery, accepted = { id ->
                            if (!current()) throw AccountChangedException()
                            chat?.followSubmission(id)
                        }, reloadHistory = {
                            if (!current()) throw AccountChangedException()
                            chat?.refresh()
                        })
                    recoverySession = recoveries
                    accountScope.launch { recoveries.state.collect { value -> if (current()) mutable.update { it.copy(deviceRecoveries = value) } } }
                    chat?.let { session ->
                        val space = ShareSpaces.key(account.context?.ownerId)
                        accountScope.launch {
                            session.state.map(::ownSpaceMessages).distinctUntilChanged().collect { own -> if (current()) updateKept { it.withOwnMessages(space, own) } }
                        }
                        accountScope.launch {
                            session.state.map { it.question }.distinctUntilChanged().collect { question -> if (question != null && current()) questionAccepted(account, question) }
                        }
                    }
                    val store = GooglePlayStore(app, received = { purchases ->
                        if (current()) accountScope.launch { proSession?.received(purchases) }
                    }, result = { cancelled, owned ->
                        purchaseEndings.tryEmit(Unit)
                        if (current()) { proSession?.storeResult(cancelled, owned); if (owned) accountScope.launch { proSession?.refresh(explicit = true) } }
                    })
                    playStore = store
                    // The purchase is the person's; a Family's profile shows the Family owner's plan, so only Personal applies it.
                    val applyPlan: suspend (AccountPlan) -> Unit = { plan ->
                        if (current()) keepTools(account.id) { it.withPlan(plan) }
                        if (current() && account.context == null) profile.applyPlan(plan)
                    }
                    val billing = ProBillingSession(store, object : ProAccount {
                        override suspend fun status() = client.googleBillingStatus()
                        override suspend fun submit(token: String) = client.submitGooglePurchase(token)
                        override suspend fun apply(plan: AccountPlan) = applyPlan(plan)
                    }, KeptToolRules.seedPlan(tools.plan, runCatching { ContextProfilePreferences(app.settings, account.id).read(account.id) }.getOrNull()), current)
                    proSession = billing
                    accountScope.launch { billing.state.collect { value -> if (current()) mutable.update { it.copy(billing = value) } } }
                    val web = webBilling(client, { plan -> billing.accept(plan); applyPlan(plan) }, current)
                    webPlan = web
                    accountScope.launch { web.state.collect { value -> if (current()) mutable.update { it.copy(webBilling = value) } } }
                    if (accountReadNeeded(account.requestScope, "billing", ReadNeed.OncePerLogin)) {
                        accountReadDone(account.requestScope, "billing"); accountScope.launch { billing.refresh() }
                    }
                    val creator = DurableTaskCreator(api!!, account.dataKey, outbox,
                        attachmentUploader = attachmentUploader(api!!, account, task = true), releaseUploads = attachmentStorage::release)
                    taskCreator = creator
                    accountScope.launch { creator.rows.collect { rows ->
                        if (current()) mutable.update { it.copy(taskOutgoing = rows) }
                    } }
                    launch("createTask") {
                        val pending = creator.pendingCommand()?.text
                        ensureCurrentAccount()
                        mutable.update { it.copy(pendingTask = pending) }
                    }
                    accountScope.launch { profile.powerRefused.collect { if (generation == accountGeneration) powerRefused.tryEmit(Unit) } }
                    accountScope.launch { profile.state.collect { saved ->
                        currentCoroutineContext().ensureActive()
                        if (generation != accountGeneration || auth.state.value.account?.contextScope != account.contextScope) return@collect
                        // Before the session read this device, its state holds defaults: the profile shown stays.
                        mutable.update { it.copy(profile = if (saved.localLoaded) saved.settings else it.profile,
                            profileLoaded = if (saved.localLoaded) saved.loaded else it.profileLoaded,
                            profileLocalLoaded = it.profileLocalLoaded || saved.localLoaded,
                            profileRead = it.profileRead || saved.answered,
                            nameRequired = saved.nameRequired ?: it.nameRequired,
                            profileRefused = saved.refused, profileOffline = saved.offline,
                            busy = it.busy - "profile" - "profileRead" + listOfNotNull("profile".takeIf { saved.busy }, "profileRead".takeIf { saved.reading }),
                            errors = if (saved.error == null) it.errors - "profile" else it.errors + ("profile" to saved.error)) }
                        if (!saved.localLoaded) { return@collect }
                        shownProfiles[account.dataKey] = saved.settings
                        // This launch's answer can take the Family away: outside the gate there is no Family context.
                        if (profileClosesFamily(account.context, saved))
                            fallBackToPersonal(account, unavailable = true)
                        else keepSwitchShown()
                    } }
                    // What Impo found from the links, once the account's links are known; `profileResearch` notices follow a run.
                    // Links and research are Personal only (contracts/family.md, Profile).
                    if (account.context == null) accountScope.launch { profile.state.filter { it.loaded }.map { it.settings.links }.distinctUntilChanged().collect { links ->
                        if (generation == accountGeneration && auth.state.value.account?.contextScope == account.contextScope && !links.isEmpty) refreshProfileResearch()
                    } }
                    // Family appears once the server allows it: the contexts to switch to and invites to answer.
                    accountScope.launch { profile.state.filter { it.loaded }.map { it.settings.family || account.context != null }.distinctUntilChanged().filter { it }.collect {
                        if (!current()) return@collect
                        refreshContexts(ReadNeed.OncePerLogin, changed = false); refreshFamily(changed = false); refreshFamilyInvites(ReadNeed.OncePerLogin, changed = false)
                    } }
                    accountScope.launch { profile.state.filter { it.localLoaded }.map { it.settings.recordingLocation }.distinctUntilChanged().collect { location ->
                        if (generation == accountGeneration && auth.state.value.account?.contextScope == account.contextScope && NativeBridge.rewindBelongsTo(account.id)) {
                            NativeBridge.setRecordingLocation(app, location)
                        }
                    } }
                    accountScope.launch { profile.state.filter { it.localLoaded }.map { Triple(it.settings.calendarEnabled, it.settings.healthEnabled, it.settings.contactsEnabled) }.distinctUntilChanged().collectLatest { settings ->
                        if (generation != accountGeneration || auth.state.value.account?.contextScope != account.contextScope) return@collectLatest
                        try { devices.configure(settings.first, settings.second, settings.third) }
                        catch (cancelled: CancellationException) { throw cancelled }
                        catch (_: Exception) { /* Capability registration is retried on resume. */ }
                    } }
                    // A finished reply the device sees past the read position is unread at once; the server read confirms it later.
                    if (chat != null) accountScope.launch { chat.state.map { it.conversationId to it.messages }.distinctUntilChanged().collect { (conversationId, messages) ->
                        if (!current() || conversationId == null) return@collect
                        val badge = mutable.value.badge
                        mutable.update { value ->
                            if (!value.readStateLoaded) value
                            else value.reads(value.sessions.noticing(conversationId, account.context?.ownerId, null, messages))
                        }
                        if (mutable.value.badge != badge) publishBadge()
                    } }
                    // In the foreground Personal's event stream announces the same change, also a Family's; in the background a
                    // push keeps the badge right. A Family's stream does not carry the other spaces, so there every push reads.
                    accountScope.launch { app.push.received.collect { category ->
                        if (!current()) return@collect
                        syncMessages()
                        if (!foreground || account.context != null) refreshReadState()
                        if (category == "family" && mutable.value.familyVisible) { refreshContexts(); refreshFamilyInvites() }
                    } }
                    // The stored profile and conversation show at once, also offline; the stream's first `version` event reads the rest.
                    retryProfile()
                    chat?.let { session -> launch("chat", shared = true, changed = false) { session.refresh() } }
                    launch("briefClient") { client -> client.registerBriefClient() }
                    startSync()
                    resumeDriveWriting()
                }
            }
        }
    }
    /** Each login's saved Family is checked once per process, at its first appearance. */
    private val contextChecked = mutableSetOf<String>()
    private val contextNoticeFlow = MutableStateFlow<String?>(null)
    /** A one-line notice about the active context ("You're now in The Smiths."); the screen dismisses it. */
    val contextNotice = contextNoticeFlow.asStateFlow()
    fun dismissContextNotice() { contextNoticeFlow.value = null }

    fun switchContext(target: OwnerContext?) {
        clearRefusal(target)
        openSpace(target)
    }
    private fun openSpace(target: OwnerContext?) {
        val account = auth.state.value.account?.takeIf { it.requestScope == mutable.value.account?.requestScope } ?: return
        val next = target?.toActive()
        if (account.context?.ownerId.equals(next?.ownerId, ignoreCase = true)) return
        if (auth.switchContext(account, next)) viewModelScope.launch { runCatching { app.settings.saveActiveContext(account.id, next) } }
    }
    /** Back to Personal after the Family ended for this person; its cached copies are removed, unsynced items kept. */
    /** [unavailable]: the Family went (owner_unavailable, gate closed, not listed); false: the person left or deleted it. */
    private suspend fun fallBackToPersonal(account: Account, unavailable: Boolean) = withContext(NonCancellable) {
        // The switch cancels the work that called this; the cleanup still finishes.
        val family = account.context ?: return@withContext
        // Read in the lost Family's state, before the switch rebuilds it for the next space.
        val hasPersonal = mutable.value.personalSetUp
        // Recorded before the switch, so the Family-only auto-enter that the switch wakes skips it.
        if (unavailable) refusedFamiliesFlow.update { it + family.ownerId }
        val switched = auth.switchContext(account, null)
        forgetSpaceLists(SpaceListKey.of(account))
        runCatching { downloads.forget(SpaceListKey.of(account)) }
        messageSync?.revoke(family.ownerId)
        if (!switched) return@withContext
        runCatching { app.settings.saveActiveContext(account.id, null) }
        val stranded = forgetFamilyData(account.id, family.ownerId, family.name)
        contextNoticeFlow.value = lostFamilyNotice(unavailable, hasPersonal, waitingWork = stranded)
    }
    private fun forgetSpaceLists(key: SpaceListKey) {
        spaceLists.forget(key)
        viewModelScope.launch(NonCancellable) { runCatching { spaceLists.persist(key) } }
    }
    /**
     * After losing a Family: removes this phone's cached copies of what is already on the server (conversations,
     * profile). Unsynced items (Rewind audio, unsent messages, device requests) stay under that Family's key; they
     * are pinned to it, never sent to Personal and not uploaded automatically while it is not active. They are
     * recorded for an explicit Retry or Delete (Desktop does the same). Returns whether anything was left waiting.
     */
    private suspend fun forgetFamilyData(accountId: String, ownerId: String, name: String): Boolean {
        val key = familyDataKey(accountId, ownerId)
        return withContext(NonCancellable + Dispatchers.IO) {
            val rewinds = 0
            val messages = runCatching { outbox.count(key) }.getOrDefault(0)
            runCatching { conversationCache.deleteAccount(key) }
            runCatching { app.settings.update(key) { ProfileCache() } }
            val lost = StrandedFamily(ownerId, name, rewinds, messages)
            val saved = runCatching { app.settings.updateStrandedFamilies(accountId) { strandedAfterLoss(it, lost) } }.getOrNull()
            if (saved != null && mutable.value.account?.id == accountId) mutable.update { it.copy(strandedFamilies = saved) }
            !lost.isEmpty
        }
    }
    /**
     * Retry for a Family whose items wait on this phone: only that Family, and only when the server lists it again;
     * switching to it lets its own client send them with its `Impo-Owner`.
     */
    fun retryStrandedFamily(stranded: StrandedFamily) { launch("stranded.${stranded.ownerId}") { client ->
        val listed = try { client.personal().contexts() } catch (error: ApiException) { throw error } catch (error: java.io.IOException) { null }
        ensureCurrentAccount()
        when (val decision = strandedRetry(stranded, listed)) {
            StrandedRetry.Offline -> throw IllegalStateException(appString(R.string.app_state_couldnt_reach_impo_check_your))
            StrandedRetry.StillUnavailable -> throw IllegalStateException(appString(R.string.app_state_1_s_is_still_not, stranded.name.trim().ifEmpty { appString(R.string.group_join_this_group) }))
            is StrandedRetry.Switch -> {
                val account = mutable.value.account ?: return@launch
                if (auth.switchContext(account, decision.context)) {
                    runCatching { app.settings.saveActiveContext(account.id, decision.context) }
                    contextNoticeFlow.value = appString(R.string.app_state_youre_back_in_1_s, decision.context.name)
                }
            }
        }
    } }
    /** Deletes a lost Family's unsynced items from this phone, after the person confirmed. */
    fun deleteStrandedFamily(stranded: StrandedFamily) { launch("stranded.${stranded.ownerId}") {
        val account = mutable.value.account ?: return@launch
        val key = familyDataKey(account.id, stranded.ownerId)
        withContext(NonCancellable + Dispatchers.IO) {
            NativeBridge.deleteAccountData(app, key)
            outbox.deleteAccount(key)
            unsavedVoices.clear { it == key }
            attachmentStorage.clearSpace(account.attachmentOrigin(), stranded.ownerId)
            recoveryCommands.deleteAccount(key)
            val saved = app.settings.updateStrandedFamilies(account.id) { list -> list.filter { it.ownerId != stranded.ownerId } }
            mutable.update { it.copy(strandedFamilies = saved) }
        }
    } }
    private suspend fun keepActiveGroup(account: Account, group: ActiveContext) {
        val current = auth.state.value.account ?: return
        if (current.contextScope != account.contextScope || current.context == group) return
        if (auth.switchContext(account, group)) runCatching { app.settings.saveActiveContext(account.id, group) }
    }
    fun refreshContexts(need: ReadNeed = ReadNeed.Always, changed: Boolean = true) { if (accountListNeeded("contexts", need)) launch(FAMILY_RESOURCE + "Contexts", shared = true, changed = changed) { client ->
        val snapshot = groupSnapshot()
        val answer = client.personal().contexts(); ensureCurrentAccount()
        accountListRead("contexts")
        val contexts = mutable.updateAndGet { snapshot.contexts(it, answer) }.contexts
        val listedGroups = contexts.filter { it.isFamily }.map { ShareSpaces.key(it.ownerId) }.toSet()
        mutable.value.account?.let { account -> mutable.value.kept.families.keys.filter { it !in listedGroups }.forEach { forgetSpaceLists(SpaceListKey.of(account, it)) } }
        updateKept { it.withContexts(contexts).withServerMessages(if (storeShowsPreviews()) emptyMap() else serverLastMessages(contexts, mutable.value.readState.spaces)) }
        // A Family renamed on another device keeps its new name in the switch.
        val account = mutable.value.account ?: return@launch
        val active = account.context ?: return@launch keepSwitchShown()
        val listed = restoredContext(active.ownerId, contexts)?.toActive()
        if (listed == null) fallBackToPersonal(account, unavailable = true)
        else keepActiveGroup(account, listed.copy(ownerId = active.ownerId))
    } }
    /** The open Family (in Personal: the person's first Family), and its members, which also draw the switch's faces. */
    fun refreshFamily(changed: Boolean = true) { launch(FAMILY_RESOURCE, shared = true, changed = changed) { client ->
        val snapshot = groupSnapshot()
        val status = try { client.family() } catch (error: ApiException) { if (error.statusCode == 404) { familyGateMayHaveClosed(); FamilyStatus(null, false) } else throw error }
        ensureCurrentAccount()
        val shown = mutable.updateAndGet { snapshot.family(it, status) }
        val family = shown.family
        if (!family?.id.equals(status.family?.id, ignoreCase = true)) return@launch
        family?.let { found -> updateKept { kept ->
            val look = kept.withFamily(found.id, found.name).withPicture(found.id, found.picture)
            if (shown.activeFamily == null) look else look.copy(contexts = look.contexts.withGroupRole(found.id, found.role))
        } }
        keepSwitchShown()
        if (family != null) {
            refreshFamilyMembers()
            val account = shown.account ?: return@launch
            account.context?.let { keepActiveGroup(account, it) }
        }
    } }
    /**
     * 404 from a Family route means the gate may have closed (a leave, a removal, a declined invite): the profile is read
     * again, so the Family entry point, the switch and the invites go away without a reload (contracts/family.md, Sync).
     */
    private fun familyGateMayHaveClosed() = retryProfile()
    fun refreshFamilyMembers() { launch("familyMembers", shared = true) { client ->
        val owner = mutable.value.family?.id ?: return@launch
        val snapshot = groupSnapshot()
        val roster = client.forOwner(owner).familyRoster(); ensureCurrentAccount()
        val before = mutable.value
        val family = before.family?.takeIf { it.id.equals(owner, ignoreCase = true) } ?: return@launch
        val members = mutable.updateAndGet { snapshot.roster(it, owner, roster) }.familyMembers
        val previousIds = before.familyMembers.mapTo(mutableSetOf(), FamilyMember::id)
        if (family.isFamilyOwner && before.familyMembersLoaded && members.any { !it.isFamilyOwner && it.id !in previousIds }) {
            reviewGroupJoinFlow.value = family.id to java.util.UUID.randomUUID()
        }
        updateKept { it.withFamily(family.id, family.name, lookPeople(members), lookCount(members)) }
    } }
    fun refreshFamilyInvites(need: ReadNeed = ReadNeed.Always, changed: Boolean = true) { if (accountListNeeded("invites", need)) launch(FAMILY_INVITES_RESOURCE, shared = true, changed = changed) { client ->
        val invites = try { client.personal().familyInvites() } catch (error: ApiException) { if (error.statusCode == 404) { familyGateMayHaveClosed(); emptyList() } else throw error }
        ensureCurrentAccount()
        accountListRead("invites")
        mutable.update { it.copy(familyInvites = invites) }
        keepSwitchShown()
    } }
    private fun familyAction(area: String, work: suspend AccountOperation.(ImpoClient) -> Unit) = launch(area) { client ->
        try { work(client) } catch (error: CancellationException) { throw error } catch (error: Exception) { throw IllegalStateException(familyError(error, mutable.value.personalSetUp), error) }
    }
    private fun familyWrite(area: String, work: suspend AccountOperation.(ImpoClient, Family) -> Unit) = familyAction(area) { client ->
        val family = mutable.value.family ?: throw IllegalStateException(appString(R.string.app_state_youre_not_in_a_group))
        work(client.forOwner(family.id), family)
    }
    private val templatePreferences by lazy { app.getSharedPreferences("impo.groupTemplates", android.content.Context.MODE_PRIVATE) }

    internal fun keptGroupTemplates(baseUrl: String, language: String): List<GroupTemplate> =
        runCatching { templatePreferences.getString("$baseUrl|$language", null)?.let { ProtocolJson.decodeFromString<List<GroupTemplate>>(it) } }
            .getOrNull().orEmpty()

    internal suspend fun refreshGroupTemplates(language: String): List<GroupTemplate>? {
        val account = mutable.value.account ?: return null
        val client = api ?: return null
        val templates = try { client.groupTemplates() }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { return null }
        if (auth.state.value.account?.requestScope != account.requestScope || ai.impo.AppLocale.language(app) != language) return null
        templatePreferences.edit().putString("${account.baseUrl}|$language", ProtocolJson.encodeToString(templates)).apply()
        return templates
    }

    fun createFamily(request: GroupCreateRequest, done: (Family) -> Unit) {
        if ("familyCreate" in mutable.value.busy) return
        familyAction("familyCreate") { client ->
            val family = try { client.createFamily(request) } catch (refused: ApiException) {
                if (refused.code == "family_creation_limit") { ensureCurrentAccount(); mutable.update { it.copy(canCreateFamily = false) } }
                throw refused
            }
            ensureCurrentAccount()
            mutable.value.account?.let { createdGroups += createdGroup(it.id, family.id) }
            updateKept { it.withFamily(family.id, family.name, count = family.members).withAdmitted(family) }
            mutable.update { it.copy(familyOffer = family, family = if (it.activeFamily == null) family else it.family, familyLoaded = true,
                contexts = admittedContexts(it.contexts, family)) }
            refreshContexts()
            refreshFamily()
            done(family)
        }
    }
    fun setGroupPicture(familyId: String, picture: ai.impo.client.GroupPicture?, done: (() -> Unit)? = null) {
        val previous = (mutable.value.groupPicture(familyId) as? SwitchPicture.Sticker)?.picture
        showGroupPicture(familyId, picture)
        familyAction("familyPicture") { client ->
            val family = try { client.forOwner(familyId).setGroupPicture(picture) }
                catch (error: CancellationException) { throw error }
                catch (error: Exception) {
                    showGroupPicture(familyId, previous)
                    if (done == null) throw error
                    ensureCurrentAccount()
                    android.widget.Toast.makeText(app, appString(R.string.group_picture_not_saved), android.widget.Toast.LENGTH_LONG).show()
                    done()
                    return@familyAction
                }
            ensureCurrentAccount()
            groupApplied(family)
            refreshContexts()
            done?.invoke()
        }
    }
    internal val groupSetupOutcome = MutableStateFlow<ai.impo.ui.GroupSetupOutcome?>(null)
    internal fun createCircle(draft: ai.impo.ui.GroupCreateDraft, invitees: List<ai.impo.ui.InviteCandidate>) {
        val name = draft.name ?: return
        val made = circleCreation.value?.takeIf { it.requestId == draft.requestId }?.group ?: draft.created
        fun setUp(group: Family, fresh: Boolean) {
            val renamed = name.takeIf { it != group.name }
            if (fresh && draft.scene == ai.impo.ui.CircleScene.Blank && renamed == null) finishCircle(draft, group, invitees)
            else useCircleScene(group.id, draft.scene, null, renamed, draft.requestId) { finishCircle(draft, group, invitees) }
        }
        if (made != null) setUp(made, fresh = false)
        else createFamily(GroupCreateRequest(name)) { group ->
            circleCreation.value = ai.impo.ui.CircleCreation(draft.requestId, group)
            setUp(group, fresh = true)
        }
    }
    internal fun finishCircle(draft: ai.impo.ui.GroupCreateDraft, group: Family, invitees: List<ai.impo.ui.InviteCandidate>) = invitePicked(group, invitees) { invited ->
        circleCreation.value = ai.impo.ui.CircleCreation(draft.requestId, group, ready = true, invited = invited)
    }
    internal fun useCircleScene(familyId: String, scene: ai.impo.ui.CircleScene, previous: ai.impo.ui.CircleScene?, name: String?, requestId: String, done: () -> Unit = {}) {
        if ("familySetup" in mutable.value.busy) return
        familyAction("familySetup") { client ->
            val group = client.forOwner(familyId)
            val personality = if (previous == null) "" else group.profile().customInstructions.orEmpty()
            val ours = ai.impo.ui.CircleScene.isRole(personality)
            val role = scene.role
            val template = scene.template ?: if (role == null) group.groupTemplates().firstOrNull { it.id == scene.id } else null
            val changed = if (template != null) {
                val family = group.setUpGroup(ai.impo.client.GroupSetupRequest(requestId, template.id, personality = true, skills = template.skills.map { it.id },
                    schedules = emptyList(), picture = ai.impo.client.GroupPictureUpdate.To(scene.picture), name = name, timeZone = java.util.TimeZone.getDefault().id)).family
                if (ours) group.updateProfile(ai.impo.client.ProfileUpdate(customInstructions = ""))
                family
            } else {
                val takesRole = previous != null || scene != ai.impo.ui.CircleScene.Blank
                if (role != null && takesRole && (personality.isEmpty() || ours)) group.updateProfile(ai.impo.client.ProfileUpdate(customInstructions = role))
                val pictured = group.setGroupPicture(scene.picture)
                if (name == null) pictured else group.renameFamily(name)
            }
            ensureCurrentAccount()
            groupApplied(changed)
            if (mutable.value.activeFamily?.ownerId.equals(familyId, ignoreCase = true)) retryProfile()
            refreshContexts()
            done()
        }
    }
    fun setUpGroup(familyId: String, request: ai.impo.client.GroupSetupRequest, done: (ai.impo.client.GroupSetupResult) -> Unit) {
        if ("familySetup" in mutable.value.busy) return
        familyAction("familySetup") { client ->
            val result = client.forOwner(familyId).setUpGroup(request)
            ensureCurrentAccount()
            groupApplied(result.family)
            done(result)
        }
    }
    private fun showGroupPicture(familyId: String, picture: ai.impo.client.GroupPicture?) {
        mutable.update { state ->
            state.copy(family = state.family?.let { if (it.id.equals(familyId, ignoreCase = true)) it.copy(picture = picture) else it },
                contexts = state.contexts.map { if (it.ownerId.equals(familyId, ignoreCase = true)) it.copy(picture = picture) else it })
        }
        updateKept { it.withPicture(familyId, picture) }
    }
    private fun groupApplied(changed: Family) {
        mutable.update { it.withGroupAppearance(changed) }
        updateKept { it.withFamily(changed.id, changed.name).withPicture(changed.id, changed.picture) }
    }
    fun renameFamily(familyId: String, name: String, done: () -> Unit) { familyAction("familyRename") { client ->
        val family = client.forOwner(familyId).renameFamily(name); ensureCurrentAccount()
        groupApplied(family)
        refreshContexts(); done()
    } }
    internal val keptInviteCodes = ai.impo.client.KeptInviteCodes(File(app.filesDir, "invite_codes_v1.json"))
    internal suspend fun requestFamilyCode(familyId: String, reset: Boolean): GroupCode {
        val account = state.value.account ?: throw AccountChangedException()
        val client = api?.forOwner(familyId) ?: throw AccountChangedException()
        fun isCurrentOwner() = auth.state.value.account?.contextScope == account.contextScope && state.value.mayInvite(familyId)
        if (!isCurrentOwner()) throw AccountChangedException()
        val code = if (reset) client.resetFamilyCode() else client.ensureFamilyCode()
        if (!isCurrentOwner()) throw AccountChangedException()
        return code
    }
    internal suspend fun inviteFamilyMember(familyId: String, contact: InviteContact, awaitAccount: Boolean = false): FamilyMember =
        addFamilyMember(familyId) { it.inviteFamilyMember(contact, awaitAccount) }
    internal suspend fun inviteKnownPerson(familyId: String, userId: String): FamilyMember = addFamilyMember(familyId) { it.inviteKnownPerson(userId) }
    private suspend fun addFamilyMember(familyId: String, send: suspend (ImpoClient) -> FamilyMember): FamilyMember {
        val account = state.value.account ?: throw AccountChangedException()
        val client = api?.forOwner(familyId) ?: throw AccountChangedException()
        fun justCreated() = createdGroup(account.id, familyId) in createdGroups && state.value.family?.id?.equals(familyId, ignoreCase = true) != true
        fun isCurrentOwner() = auth.state.value.account?.contextScope == account.contextScope && (state.value.mayInvite(familyId) || justCreated())
        if (!isCurrentOwner()) throw AccountChangedException()
        val member = send(client)
        if (!isCurrentOwner()) throw AccountChangedException()
        if (member.isPending && state.value.family?.id?.equals(familyId, ignoreCase = true) != false) mutable.update { it.copy(familyPendingInvites = listOf(member) + it.familyPendingInvites.filter { row -> row.id != member.id }) }
        if (member.isPending && !state.value.familyMembersLoaded && state.value.family?.id.equals(familyId, ignoreCase = true)) refreshFamilyMembers()
        return member
    }
    internal suspend fun withdrawFamilyInvite(familyId: String, memberId: String) {
        val account = state.value.account ?: throw AccountChangedException()
        val client = api?.forOwner(familyId) ?: throw AccountChangedException()
        client.removeFamilyMember(memberId)
        if (auth.state.value.account?.contextScope != account.contextScope) throw AccountChangedException()
        mutable.update { it.copy(familyPendingInvites = it.familyPendingInvites.filter { row -> row.id != memberId }) }
        refreshFamily()
    }
    private val createdGroups: MutableSet<String> = java.util.Collections.synchronizedSet(mutableSetOf())
    private fun createdGroup(accountId: String, groupId: String) = accountId + "\n" + groupId.lowercase()
    internal fun invitePicked(group: Family, candidates: List<ai.impo.ui.InviteCandidate>, done: (List<ai.impo.ui.InviteOutcome>) -> Unit) {
        if (candidates.isEmpty()) return done(emptyList())
        if ("familyInvitePeople" in mutable.value.busy) return
        familyAction("familyInvitePeople") {
            val outcomes = ai.impo.ui.sendPickedInvites(this@AppViewModel, group, candidates)
            ensureCurrentAccount()
            done(outcomes)
        }
    }
    internal val inviteTextNotes = ai.impo.client.InviteTextNotes(File(app.filesDir, "invite_texts_v1.json"))
    internal val keptKnownPeople = ai.impo.client.KeptKnownPeople(File(app.filesDir, "known_people_v1.json"))
    private val knownPeopleFlow = MutableStateFlow<ai.impo.client.AccountKnownPeople?>(null)
    internal val knownPeople: StateFlow<ai.impo.client.AccountKnownPeople?> = knownPeopleFlow
    fun loadKnownPeople() {
        val account = state.value.account ?: return
        val client = api?.personal() ?: return
        accountScope.launch {
            if (knownPeopleFlow.value?.account != account.id) {
                val kept = withContext(Dispatchers.IO) { keptKnownPeople.shown(account.id) }
                if (state.value.account?.id == account.id) knownPeopleFlow.value = ai.impo.client.AccountKnownPeople(account.id, kept)
            }
            val people = try { client.knownPeople() } catch (error: CancellationException) { throw error } catch (_: Exception) { return@launch }
            if (auth.state.value.account?.requestScope != account.requestScope) return@launch
            if (knownPeopleFlow.value?.people != people) knownPeopleFlow.value = ai.impo.client.AccountKnownPeople(account.id, people)
            withContext(Dispatchers.IO) { keptKnownPeople.keep(account.id, people) }
        }
    }
    fun removeFamilyMember(member: FamilyMember, done: () -> Unit = {}) { familyWrite("familyMembers.${member.id}") { client, family ->
        client.removeFamilyMember(member.id); ensureCurrentAccount()
        val left = mutable.value.familyMembers.filter { row -> row.id != member.id }
        mutable.update { it.copy(familyMembers = left, familyPendingInvites = it.familyPendingInvites.filter { row -> row.id != member.id }) }
        updateKept { it.withFamily(family.id, family.name, lookPeople(left), lookCount(left)) }
        refreshFamily()
        done()
    } }
    fun setFamilyMemberRole(member: FamilyMember, role: String, done: () -> Unit = {}) { familyWrite(FAMILY_ROLE_AREA) { client, family ->
        if (!FamilyRules.canSetAdmin(member, family)) return@familyWrite
        val changed = client.setMemberRole(member.id, role); ensureCurrentAccount()
        mutable.update { shown -> if (shown.family?.id != family.id) shown else shown.copy(familyMembers = shown.familyMembers.map { if (it.id == changed.id) changed else it }) }
        refreshFamilyMembers()
        done()
    } }
    fun setGroupMuted(ownerId: String, muted: Boolean) {
        val key = ownerId.lowercase()
        val before = mutable.value.groupMuted(ownerId)
        fun AppState.showing(value: Boolean, mutes: Map<String, Boolean>) = copy(groupMutes = mutes, readState = readState.muting(mapOf(key to value)),
            family = family?.let { if (it.id.equals(ownerId, ignoreCase = true)) it.copy(muted = value) else it })
        mutable.update { it.showing(muted, it.groupMutes + (key to muted)) }
        publishBadge()
        launch("groupMute.$key") { client ->
            val saved = try { client.forOwner(ownerId).setGroupMuted(muted) } catch (e: CancellationException) { throw e } catch (_: Exception) { null }
            ensureCurrentAccount()
            if (mutable.value.groupMutes[key] != muted) return@launch
            if (saved != null) {
                if (saved != muted) mutable.update { it.showing(saved, it.groupMutes + (key to saved)) }
                publishBadge()
                refreshReadState()
                return@launch
            }
            mutable.update { it.showing(before, it.groupMutes - key) }
            publishBadge()
            contextNoticeFlow.value = appString(R.string.group_mute_failed)
        } ?: run {
            mutable.update { it.showing(before, it.groupMutes - key) }
            contextNoticeFlow.value = appString(R.string.group_mute_failed)
        }
    }
    /** The reader's own location sharing with the open Family (contracts/family-everyday.md, Map). */
    fun setFamilyLocationSharing(familyId: String, sharing: Boolean) { familyWrite("familyLocationSharing") { client, family ->
        if (family.id != familyId || !state.value.groupWorkAccess(familyId).allowsSharing(sharing) || sharing && !familyLocationGranted(app)) return@familyWrite
        val saved = client.setFamilyLocationSharing(sharing); ensureCurrentAccount()
        mutable.update { if (it.family?.id == family.id) it.copy(family = it.family.copy(sharesLocation = saved)) else it }
    } }
    /** The reader's own photo sharing with the open Family (contracts/family-everyday.md, Shared photos); false when it failed. */
    suspend fun setFamilyPhotoSharing(familyId: String, range: FamilyPhotoSharing): Boolean {
        var saved = false
        familyWrite("familyPhotoSharing") { client, family ->
            if (family.id != familyId || !state.value.groupWorkAccess(familyId).allowsSharing(range != FamilyPhotoSharing.Off)) return@familyWrite
            val answer = client.setFamilyPhotoSharing(range); ensureCurrentAccount()
            mutable.update { if (it.family?.id == family.id) it.copy(family = it.family.copy(photoSharing = answer.raw)) else it }
            saved = true
        }?.join() ?: return false
        return saved
    }
    fun acceptFamilyInvite(invite: FamilyInvite, done: (Family) -> Unit) { familyAction("familyInvites.${invite.id}") { client ->
        val family = client.personal().acceptFamilyInvite(invite.id); ensureCurrentAccount()
        updateKept { it.withFamily(family.id, family.name) }
        mutable.update { it.copy(familyOffer = family, family = if (it.activeFamily == null) family else it.family, familyLoaded = true,
            familyInvites = it.familyInvites.filter { row -> row.id != invite.id }) }
        retryProfile(); refreshContexts(); refreshFamily(); done(family)
    } }
    fun declineFamilyInvite(invite: FamilyInvite) { familyAction("familyInvites.${invite.id}") { client ->
        client.personal().declineFamilyInvite(invite.id); ensureCurrentAccount()
        mutable.update { it.copy(familyInvites = it.familyInvites.filter { row -> row.id != invite.id }) }
    } }
    /** "Open {Family}", offered once right after creating or joining; the page has no switch of its own. */
    fun openFamilyOffer() {
        val offer = mutable.value.familyOffer ?: return
        openFamilyOffer(offer)
    }
    internal fun openFamilyOffer(offer: Family, invite: Boolean = false) {
        openGroup(OwnerContext(offer.id, "family", offer.name, offer.role), invite = invite)
        mutable.update { if (it.familyOffer?.id == offer.id) it.copy(familyOffer = null) else it }
    }
    fun dismissFamilyOffer() = mutable.update { it.copy(familyOffer = null) }
    fun transferFamily(member: FamilyMember, leaving: Boolean, done: () -> Unit) { familyWrite("familyTransfer") { client, family ->
        if (!FamilyRules.canTransfer(member, family)) return@familyWrite
        val answer = try { client.transferFamily(member.id) } catch (error: ApiException) {
            if (error.code == "family_creation_limit") throw TransferLimit(member.displayName)
            throw error
        }
        ensureCurrentAccount()
        if (leaving) {
            try { client.leaveFamily() } catch (error: Exception) { refreshFamily(); throw error }
            ensureCurrentAccount()
            endFamilyHere(family)
            done()
            return@familyWrite
        }
        val demoted = answer?.takeIf { it.id.equals(family.id, ignoreCase = true) } ?: family.copy(role = "member")
        val snapshot = groupSnapshot()
        mutable.update { snapshot.transferred(it, demoted) }
        updateKept { kept -> kept.withContexts(ai.impo.client.contextsWithRole(kept.contexts, demoted)) }
        refreshContexts(); refreshFamily(); retryProfile()
        done()
    } }
    /** Leaving or dissolving ends access at once; a device in that Family returns to Personal. */
    fun leaveFamily(done: () -> Unit) { familyWrite("familyLeave") { client, family ->
        client.leaveFamily(); ensureCurrentAccount()
        endFamilyHere(family)
        done()
    } }
    fun dissolveFamily(done: () -> Unit) { familyWrite("familyDissolve") { client, family ->
        client.dissolveFamily(); ensureCurrentAccount()
        endFamilyHere(family)
        done()
    } }
    /** The person's own leave or delete needs no notice (as iOS), unless items that hadn't synced stay on this phone (lostFamilyNotice). */
    private suspend fun AccountOperation.endFamilyHere(family: Family) {
        val account = mutable.value.account ?: return
        mutable.update { it.copy(family = null, familyMembers = emptyList(), familyPendingInvites = emptyList(), familyOffer = it.familyOffer?.takeIf { offer -> offer.id != family.id }) }
        updateKept { kept -> kept.copy(families = kept.families - family.id.lowercase()) }
        if (account.context != null && account.context.ownerId.equals(family.id, ignoreCase = true)) fallBackToPersonal(account, unavailable = false)
        else {
            if (forgetFamilyData(account.id, family.id, family.name))
                contextNoticeFlow.value = lostFamilyNotice(unavailable = false, hasPersonal = mutable.value.personalSetUp, waitingWork = true)
            refreshContexts(); refreshFamily()
        }
    }
    /** Moves a Personal gadget into the Family (contracts/family.md, Gadgets); it then lists only in the Family. */
    internal val movedGadget = MutableStateFlow<MovedGadget?>(null)
    internal val powerRefused = kotlinx.coroutines.flow.MutableSharedFlow<Unit>(extraBufferCapacity = 1)
    fun moveGadgetToFamily(gadget: Gadget, familyId: String, done: () -> Unit) {
        val shown = mutable.value
        val area = "gadgetMove.${gadget.pairingId}"
        if (gadget.isMember || shown.activeFamily != null || !shown.familyVisible || area in shown.busy ||
            shown.contexts.none { it.isFamily && it.ownerId == familyId }) return
        familyAction(area) { client ->
            client.moveGadgetToFamily(gadget.pairingId, familyId); ensureCurrentAccount()
            mutable.update { it.copy(gadgets = it.gadgets.filter { row -> row.pairingId != gadget.pairingId }) }
            val group = mutable.value.contexts.firstOrNull { it.isFamily && it.ownerId == familyId }
            val scope = mutable.value.account?.contextScope
            movedGadget.value = if (group != null && scope != null) MovedGadget(scope, gadget.name, group) else null
            refreshGadgets(explicit = true); done()
        }
    }
    private inner class AccountOperation(private val generation: Int, private val contextScope: String) {
        fun groupSnapshot() = GroupSnapshot(contextScope, ++groupReadSequence)
        suspend fun ensureCurrentAccount() {
            currentCoroutineContext().ensureActive()
            if (generation != accountGeneration || auth.state.value.account?.contextScope != contextScope) throw AccountChangedException()
        }
    }
    private suspend fun <T> AccountOperation.readList(area: String, read: suspend () -> T): T = try { read() } catch (refusal: ApiException) {
        if (listRefused(refusal)) { ensureCurrentAccount(); mutable.update { it.withoutList(area) } }
        throw refusal
    }
    private fun launch(area: String, replacePrevious: Boolean = false, clearErrorOnStart: Boolean = true, shared: Boolean = false, changed: Boolean = true,
        work: suspend AccountOperation.(ImpoClient) -> Unit): Job? {
        val client = api ?: return null
        val contextScope = state.value.account?.contextScope ?: return null
        val generation = accountGeneration
        val gate = refreshGate
        if (shared && !gate.begin(area, changed)) return refreshJobs[area]
        val operation = ++operationSequence
        if (replacePrevious) refreshJobs.remove(area)?.cancel()
        val job = accountScope.launch operation@ {
            if (generation != accountGeneration || auth.state.value.account?.contextScope != contextScope) return@operation
            busyOperations.getOrPut(area) { mutableSetOf() }.add(operation)
            latestOperations[area] = operation
            mutable.update { it.copy(busy = it.busy + area, errors = if (clearErrorOnStart) it.errors - area else it.errors) }
            try { do { AccountOperation(generation, contextScope).work(client) } while (shared && gate.end(area)) }
            catch (e: CancellationException) { throw e }
            catch (e: Exception) {
                if (generation == accountGeneration && auth.state.value.account?.contextScope == contextScope && latestOperations[area] == operation)
                    mutable.update { it.copy(errors = it.errors + (area to e.userText(appString(R.string.app_state_couldnt_load_this_please_try)))) }
            } finally {
                if (generation == accountGeneration && auth.state.value.account?.contextScope == contextScope) {
                    val remaining = busyOperations[area]
                    remaining?.remove(operation)
                    if (remaining.isNullOrEmpty()) {
                        busyOperations.remove(area)
                        mutable.update { it.copy(busy = it.busy - area) }
                    }
                }
            }
        }
        if (shared) job.invokeOnCompletion { gate.release(area) }
        if (replacePrevious || shared) {
            refreshJobs[area] = job
            job.invokeOnCompletion { if (refreshJobs[area] === job) refreshJobs.remove(area) }
        }
        return job
    }
    private fun quietShared(area: String, changed: Boolean, work: suspend () -> Unit) {
        val gate = refreshGate
        if (!gate.begin(area, changed)) return
        accountScope.launch { do { work() } while (gate.end(area)) }.invokeOnCompletion { gate.release(area) }
    }
    private fun accountReadKey(list: String): String? = mutable.value.account?.requestScope?.let { "$it|$list" }
    private fun accountListNeeded(list: String, need: ReadNeed): Boolean = accountReadNeeded(mutable.value.account?.requestScope, list, need)
    private fun accountListRead(list: String) = accountReadDone(mutable.value.account?.requestScope, list)
    private fun accountReadNeeded(requestScope: String?, read: String, need: ReadNeed): Boolean =
        requestScope == null || accountReads.needed("$requestScope|$read", need, android.os.SystemClock.elapsedRealtime())
    private fun accountReadDone(requestScope: String?, read: String) { requestScope?.let { accountReads.read("$it|$read", android.os.SystemClock.elapsedRealtime()) } }
    private fun modelsRead(): String = "models|" + ai.impo.AppLocale.language(app)
    fun dismissError(area: String) { mutable.update { it.copy(errors = it.errors - area) } }
    fun refreshBriefSettings() { launch("briefSettings", replacePrevious = true) { client -> val settings = client.briefSettings(); ensureCurrentAccount(); mutable.update { it.copy(briefSettings = settings) } } }
    /**
     * Resumed: open the event stream; its first `version` event reads whatever changed while Impo was away.
     * Google Play purchases are checked again because one can complete outside the app and the server only
     * learns of it (and acknowledges it) from this device. A Family's stream does not carry the other spaces'
     * unread, so there the read state is read once more (contracts/read-state.md, Spaces).
     */
    fun resumed() {
        if (!foreground && (mutable.value.readStateLoaded || mutable.value.sessions.hasCounts)) foregroundRound++
        foreground = true; auth.retryNow(); foregroundReturns.tryEmit(Unit); photoChatFlow.value?.setForeground(true); mutable.value.chat?.setForeground(true); mutable.value.taskSession?.setForeground(true); accountScope.launch { proSession?.refresh() }; accountScope.launch { webPlan?.returned() }; devices.start(); startSync(); deliverQueuedChat(); syncMessages()
        sendPendingReads()
        if (mutable.value.familyVisible && mutable.value.contextsRead) refreshContexts()
        presence.update(true, mutable.value.viewingSession)
        resumeDriveWriting()
        refreshDeviceCity()
        if (mutable.value.account?.context != null) refreshReadState()
        if (mutable.value.familyVisible) { refreshContexts(ReadNeed.WhenStale, changed = false); refreshFamilyInvites(ReadNeed.WhenStale, changed = false) }
        photoLife?.let { life ->
            viewModelScope.launch {
                photos?.continueIfNeeded()
                // Access may have changed in Settings; a withdrawal or an upload that waited for a connection goes out.
                photos?.libraryChanged()
                life.refresh(); life.indexChanged(ai.impo.photos.PhotoLifeModel.Change.Foreground)
                // Last: a profile read that hangs on a bad connection must not hold back the steps above.
                recheckPhotoModels()
            }
        }
    }
    fun paused() {
        foreground = false; photoChatFlow.value?.setForeground(false); mutable.value.chat?.setForeground(false); mutable.value.taskSession?.setForeground(false); devices.stop()
        presence.update(false, null); stopSync()
        viewModelScope.launch(Dispatchers.IO) { runCatching { downloads.trim() } }
    }

    private val messageSyncWakes = setOf("mainChat", FAMILY_RESOURCE, "readState")
    private val alwaysShown = setOf("profile", "readState", "notificationSettings", "tasks", "mainChat", "deviceRecoveries",
        // The sidebar marks a connection that needs reconnecting, so the list is always held.
        "connectors")
    private fun startSync() {
        val client = api ?: return
        val account = state.value.account
        if (!foreground || account == null) return
        startAccountStream()
        if (syncJob?.isActive == true) return
        val generation = accountGeneration
        val notices = kotlinx.coroutines.channels.Channel<SyncNotice>(kotlinx.coroutines.channels.Channel.UNLIMITED)
        val space = SpaceSync(generation, syncTracker, notices)
        spaceSync = space
        syncJob = accountScope.launch {
            launch { notices.consumeAsFlow().coalesced().collect { if (generation == accountGeneration) applySync(it) } }
            if (account.context != null) runSyncStream({ client.events() }, { space.event(it) }, onConnected = { space.connected(it) })
        }
        if (account.context == null) accountStream.version?.takeIf { accountStreamConnected }?.let { space.connected(true); space.event(SyncEvent.Version(it)) }
    }
    private inner class SpaceSync(private val generation: Int, private val tracker: SyncTracker, private val notices: kotlinx.coroutines.channels.SendChannel<SyncNotice>) {
        private val current get() = spaceSync === this && generation == accountGeneration
        fun event(event: SyncEvent) {
            if (!current) return
            when (event) {
                is SyncEvent.Version -> { answered.merge("readState", event.version, ::maxOf); refreshReadState(); tracker.apply(event)?.let { notices.trySend(it) } }
                is SyncEvent.Changed -> tracker.apply(event)?.let { notices.trySend(it) }
                is SyncEvent.SessionChanged, is SyncEvent.MessageSync, is SyncEvent.PresenceChanged -> Unit
            }
        }
        fun connected(connected: Boolean) {
            if (!current) return
            mutable.update { it.copy(syncConnected = connected) }
            if (connected) sendPendingReads()
        }
    }
    private fun prepareAccountStream(account: Account?) {
        stopAccountStream()
        forwarding.reset()
        memberPresence = MemberPresenceUpdates()
        accountStreamClient?.cancelInFlight()
        accountStreamLogin = account?.requestScope
        accountStreamClient = account?.let { ApiTransport.client(it.baseUrl, auth.personalRewindTokens(it)) }
        accountStream = AccountStream { account?.let { devices.deviceIdFor(it.id) } }
        openMessageSync(account)
    }
    private fun openMessageSync(account: Account?, reset: Boolean = false) {
        messageSyncJob?.cancel(); messageSyncJob = null
        messageSync?.close(); messageSync = null
        messageSyncFlow.value = MessageSyncState()
        account ?: return
        val tag = SpaceListKey.accountTag(account.baseUrl, account.id)
        val login = account.requestScope
        messageSyncJob = viewModelScope.launch {
            val database = withContext(Dispatchers.IO) {
                runCatching {
                    messageSyncFiles.keepOnly(tag)
                    if (reset) messageSyncFiles.remove(tag)
                    messageSyncFiles.open(tag)
                }.getOrNull()
            } ?: return@launch
            if (accountStreamLogin != login) { database.close(); return@launch }
            val engine = MessageSyncEngine(database, ApiTransport.client(account.baseUrl, auth.personalRewindTokens(account)), viewModelScope,
                legacy = LegacyMainChatCaches(conversationCache, account.id) { owner -> mutable.value.contexts.firstOrNull { it.ownerId.equals(owner, ignoreCase = true) }?.ownerId ?: owner },
                files = SyncedDownloads(downloads, tag), usage = { debug.enabled.value }, clock = android.os.SystemClock::elapsedRealtime)
            engine.removesLegacy = true
            engine.willApply = { spaces ->
                val open = mutable.value.account?.context?.ownerId?.lowercase()
                for (space in spaces) engine.migrate(space.ownerId, space.personal, seed = if (open == null) space.personal else space.ownerId.equals(open, ignoreCase = true))
            }
            messageSync = engine
            engine.state.value.inventory.mapTo(HashSet()) { it.ownerId }.let { owners ->
                val chat = mutable.value.chat
                chat?.storeChanged(owners)
                photoChatFlow.value?.takeIf { it !== chat }?.storeChanged(owners)
            }
            launch { engine.state.collect { value ->
                if (messageSync !== engine) return@collect
                messageSyncFlow.value = value
                if (mutable.value.account?.requestScope == login) useMainChatInventory(value)
            } }
            launch {
                engine.applied.collect { owners ->
                    if (messageSync !== engine) return@collect
                    val chat = mutable.value.chat
                    chat?.storeChanged(owners)
                    photoChatFlow.value?.takeIf { it !== chat }?.storeChanged(owners)
                    val active = mutable.value.account?.context?.ownerId
                    val state = engine.state.value
                    if (active != null && active.lowercase() in owners && state.ready && state.space(active) == null) refreshContexts()
                    val previews = withContext(Dispatchers.IO) { storedPreviews(engine) } ?: return@collect
                    if (messageSync === engine) updateKept { kept -> kept.withServerMessages(previews) }
                }
            }
            engine.synchronize()
        }
    }
    private fun useMainChatInventory(state: MessageSyncState) {
        if (!state.ready && !state.unsupported) return
        val current = mutable.value
        val inventory = state.inventory.takeUnless { state.unsupported }
        if (inventory == current.sessions.mainChats) return
        mutable.update { it.reads(it.sessions.withMainChats(inventory)) }
        for (key in current.sessions.sent.keys - mutable.value.sessions.sent.keys) readsInFlight.remove(key)?.cancel()
        savePendingReads()
        if (current.badge != mutable.value.badge) publishBadge()
    }
    private fun storedPreviews(engine: MessageSyncEngine): Map<String, SpaceLastMessage?>? {
        val state = engine.state.value
        if (!state.ready || state.unsupported) return null
        val viewer = state.personal?.ownerId
        val agent = mutable.value.profile.agentName
        val person = mutable.value.account?.name.orEmpty()
        val system = appString(R.string.common_system)
        return state.inventory.associate { space ->
            ShareSpaces.key(space.requestOwner) to engine.preview(space.ownerId) { localLastMessage(it, space.ownerId, viewer, agent, person, system) }
        }
    }
    private fun storeShowsPreviews(): Boolean = messageSyncFlow.value.let { it.ready && !it.unsupported }
    internal fun syncMessages(followUpIfRunning: Boolean = true): Job? = messageSync?.synchronize(followUpIfRunning)
    internal suspend fun circleGames(scope: String, space: SyncSpace?, legacy: Boolean, earlier: SyncGap? = null): ToymixHistory {
        val current = mutable.value
        val account = current.account?.takeIf { it.contextScope == scope } ?: return ToymixHistory()
        val owner = account.context?.ownerId ?: return ToymixHistory()
        val engine = messageSync
        fun valid(): Boolean {
            if (messageSync !== engine || mutable.value.account?.contextScope != scope || accountStreamLogin != account.requestScope) return false
            if (legacy) return engine?.state?.value?.unsupported == true
            return space != null && space.sameCircle(engine?.state?.value?.space(owner))
        }
        if (!valid()) return ToymixHistory()
        val history = if (legacy) {
            val snapshot = LegacyMainChatCaches(conversationCache, account.id) { it }.snapshot(owner, null)
            ToymixHistory.from(snapshot?.messages ?: current.chat?.state?.value?.messages.orEmpty(), current.hiddenMessages)
        } else {
            if (engine == null || space == null) return ToymixHistory()
            if (earlier != null) engine.fill(owner, earlier)
            withContext(Dispatchers.IO) { engine.toymix(space, current.hiddenMessages) }
        }
        return if (valid()) history else ToymixHistory()
    }

    internal suspend fun watchMemberPresence(scope: String, userId: String, show: (Boolean) -> Unit) {
        val account = mutable.value.account?.takeIf { it.contextScope == scope } ?: return
        val owner = account.context?.ownerId ?: return
        val client = api?.takeIf { it.owner == owner } ?: return
        fun current() = client === api && auth.state.value.account?.contextScope == scope
        memberPresence.watch(userId, read = {
            if (!current()) throw AccountChangedException()
            client.groupPresence()
        }) { online -> if (current()) show(online) }
    }
    private fun startAccountStream() {
        val client = accountStreamClient ?: return
        if (!foreground || accountStreamJob?.isActive == true) return
        val login = accountStreamLogin
        val rules = accountStream
        accountStreamJob = viewModelScope.launch {
            val job = coroutineContext[Job]
            val current = { accountStreamJob === job && mutable.value.account?.requestScope == login }
            val personReads = kotlinx.coroutines.channels.Channel<Unit>(kotlinx.coroutines.channels.Channel.CONFLATED)
            launch { for (read in personReads) { delay(250); if (current()) refreshReadState() } }
            runSyncStream({ client.events(app.push.installationId(), messageSync = true) }, { event ->
                if (current()) when (event) {
                    is SyncEvent.PresenceChanged -> memberPresence.changed(event.person)
                    is SyncEvent.SessionChanged -> { sessionChanged(event); personReads.trySend(Unit); syncMessages() }
                    is SyncEvent.MessageSync -> if (event.version > messageSyncFlow.value.version) syncMessages()
                    else -> {
                        if (event is SyncEvent.Version) {
                            syncMessages(followUpIfRunning = false)
                            memberPresence.reconnected()
                        }
                        if (event is SyncEvent.Changed && (event.resources.isEmpty() || event.resources.any { it in messageSyncWakes })) syncMessages()
                        val step = rules.apply(event, personal = mutable.value.account?.context == null)
                        if (step.pollDevice) devices.poll()
                        if (step.space) spaceSync?.event(event)
                        step.account?.let { notice ->
                            val names = if (notice.all) AccountSyncResources else notice.resources
                            if ("readState" in names) personReads.trySend(Unit)
                            (names - "readState").forEach { refreshResource(it, changed = !notice.all) }
                        }
                    }
                }
            }, onConnected = { connected ->
                if (current()) {
                    accountStreamConnected = connected
                    accountConnectionFlow.value = connected
                    if (connected) { sendPendingReads(); presence.streamOpened(); resumeDriveWriting() } else presence.streamClosed()
                    if (mutable.value.account?.context == null) spaceSync?.connected(connected)
                }
            })
        }
    }
    private fun stopAccountStream() {
        accountStreamJob?.cancel()
        accountStreamJob = null
        accountStreamConnected = false
        accountConnectionFlow.value = null
        presence.streamClosed()
    }
    private fun restartBrokenStreams() {
        if (!accountStreamConnected) stopAccountStream()
        if (mutable.value.syncConnected != true) { syncJob?.cancel(); syncJob = null; spaceSync = null }
        startSync()
    }
    private fun stopSync() {
        syncJob?.cancel()
        syncJob = null
        spaceSync = null
        stopAccountStream()
        mutable.update { it.copy(syncConnected = null) }
    }
    private fun sessionChanged(event: SyncEvent.SessionChanged) {
        val seq = event.lastReadSeq ?: return
        mutable.update { it.reads(it.sessions.answered(event.sessionId, seq)) }
        savePendingReads()
        app.push.clearSession(event.sessionId, mutable.value.badge)
    }
    fun viewing(sessionId: String, onScreen: Boolean) {
        val next = if (onScreen) sessionId else if (mutable.value.viewingSession?.let(::sessionKey) == sessionKey(sessionId)) null else return
        mutable.update { it.copy(viewingSession = next) }
        presence.update(foreground, next)
    }
    fun sessionOpened(scope: String, sessionId: String, messages: List<ConversationMessage>, loaded: Boolean) {
        if (!foreground || mutable.value.account?.contextScope != scope || auth.state.value.account?.contextScope != scope ||
            !sessionId.equals(mutable.value.viewingSession, ignoreCase = true)) return
        val reads = mutable.value.sessions
        openReadTarget(messages, reads.entry(sessionId)?.newestUnreadSeq, reads.cursor(sessionId), loaded)?.let { writeSessionRead(sessionId, it) }
    }
    /** What is on screen now: the state the app always holds, the open conversation, and screens' [show] leases. */
    private fun shownResources(): Set<String> = buildSet {
        addAll(alwaysShown)
        if (!mutable.value.profile.links.isEmpty) add("profileResearch")
        mutable.value.taskSession?.taskId?.let { add(conversationResource(it)) }
        leases.forEach { (resource, count) -> if (count > 0) add(resource) }
        if (activeEchoSessionId != null || echoTimelineOpen) add("rewind")
        if (browserNotices.subscriptionCount.value > 0) add("browser")
        // The context switch and invites are always on screen while Family is visible.
        if (mutable.value.familyVisible) { add(FAMILY_RESOURCE); add(FAMILY_INVITES_RESOURCE) }
    }
    private fun applySync(notice: SyncNotice) {
        val plan = planSync(notice, shownResources(), answered)
        staleResources += plan.stale
        staleResources += staleGadgetSharingResources(plan.stale, leases)
        plan.refresh.forEach { refreshResource(it, changed = !notice.all || it in notice.newer) }
        if (plan.refresh.any { (it == "profile" || it == FAMILY_RESOURCE) && (!notice.all || it in notice.newer) }) {
            if (groupChatShown) readGroupUsage() else openGroupUsage.changed()
        }
    }
    private fun refreshResource(name: String, changed: Boolean = true) {
        loadedResources += name; staleResources -= name
        when {
            name == "profile" -> restoreProfile(changed)
            name == "profileResearch" -> if (!mutable.value.profile.links.isEmpty) refreshProfileResearch()
            name == "readState" -> refreshReadState()
            name == "today" -> refreshBriefs()
            name == "todaySettings" -> refreshBriefSettings()
            name == "notificationSettings" -> if (accountListNeeded(name, if (changed) ReadNeed.Always else ReadNeed.OncePerLogin)) {
                accountListRead(name); accountScope.launch { app.push.refreshSettings() }
            }
            name == "tasks" -> refreshTasks()
            name == "mainChat" -> mutable.value.chat?.let { session ->
                if (session.readsStore) syncMessages()
                else if (mutable.value.groupChat) quietShared("chat", changed) { session.refreshGroupChat() }
                else launch("chat", shared = true, changed = changed) { session.refresh() }
            }
            name.startsWith(CONVERSATION_RESOURCE) -> mutable.value.taskSession?.takeIf { it.taskId?.let(::conversationResource) == name }?.let { session -> launch("task") { session.refresh() } }
            name == "userModel" -> refreshUserModel()
            name == "photoLife" -> photoLife?.refresh() ?: refreshPhotoLife()
            name == "memories" -> refreshMemories()
            // Invites, accepts, declines, removals and leaves are `gadgets` notices too (contracts/gadget-sharing.md).
            name == "gadgets" -> { refreshGadgets(changed); gadgetSharingResources(leases).forEach(::refreshGadgetSharing) }
            name == GADGET_INVITES_RESOURCE || name.startsWith(GADGET_MEMBERS_RESOURCE) -> refreshGadgetSharing(name)
            name == "schedules" -> refreshSchedules()
            // Only reads: a pending connector's refresh is a write whose own notice would come back here.
            name == "connectors" -> refreshConnectors(reconcilePending = false)
            name == "rewind" -> { if ((leases["rewind"] ?: 0) > 0) refreshEchoSessions(); activeEchoSessionId?.let(::openEchoSession); refreshEcho() }
            name == "vault" -> refreshVault()
            name == "deviceRecoveries" -> refreshDeviceRecoveries()
            name == "browser" -> browserNotices.tryEmit(Unit)
            name == FAMILY_RESOURCE -> if (mutable.value.familyVisible) {
                refreshFamily(changed); refreshContexts(if (changed) ReadNeed.Always else ReadNeed.OncePerLogin, changed); familyNotices.tryEmit(Unit)
            }
            name == FAMILY_INVITES_RESOURCE -> if (mutable.value.familyVisible) refreshFamilyInvites(if (changed) ReadNeed.Always else ReadNeed.OncePerLogin, changed)
            name == FAMILY_LOCATIONS_RESOURCE || name == FAMILY_LIBRARY_RESOURCE -> familyPlacesNotices.tryEmit(name)
            name == DRIVE_RESOURCE -> driveNotices.tryEmit(Unit)
        }
    }
    /**
     * A screen shows [resource] while composed (contracts/sync.md): notices then refresh it. With [load] the
     * lease also reads it when it changed while hidden or was not read yet; without, the screen reads it itself.
     * Returns the release.
     */
    fun show(resource: String, load: Boolean = true): () -> Unit {
        val generation = accountGeneration
        leases[resource] = (leases[resource] ?: 0) + 1
        if (load && (resource in staleResources || resource !in loadedResources)) refreshResource(resource, changed = resource in staleResources) else staleResources -= resource
        var released = false
        return { if (!released && generation == accountGeneration) { released = true; leases[resource] = ((leases[resource] ?: 1) - 1).coerceAtLeast(0) } }
    }
    fun refreshDeviceRecoveries() { val session = recoverySession ?: return; accountScope.launch { session.refresh() } }
    fun continueDeviceRecovery(id: String) { val session = recoverySession ?: return; accountScope.launch { session.continueReading(id) } }
    fun cancelDeviceRecovery(id: String) { val session = recoverySession ?: return; accountScope.launch { session.cancel(id) } }
    internal fun send(text: String, task: Boolean = false, attachmentIds: List<String> = emptyList(),
        gadgetTarget: GadgetMentionTarget? = null, toAgent: Boolean = false, groupFiles: List<DeliveredFile> = emptyList(),
        captured: () -> Unit = {}, captureFailed: () -> Unit = {}, driveFile: DriveFileReference? = null,
        pendingUploads: List<FileDraft> = emptyList(), mentions: List<String> = emptyList()) {
        val state = mutable.value
        val account = state.account ?: return
        val session = (if (task) state.taskSession else state.chat) ?: return
        if (!task && !state.canSendMainChat) return
        val target = gadgetTarget.takeIf { !task && state.profile.familyChat == true }
        val route = MainChatMentions.route(!task && state.groupChat, toAgent, text, target, state.driveSkills?.skills.orEmpty())
        if (!state.groupAllowsSend(task)) { captureFailed(); return }
        val batch = account.outgoingUploads(pendingUploads)
        val job = launch(if (task) "task" else "chat") {
            var saved = false
            try {
                session.send(text, attachmentIds, route, target, groupFiles, driveFile = driveFile.takeUnless { task }, uploads = batch,
                    mentions = mentions.takeIf { !task && state.groupChat }.orEmpty(), stage = { if (batch != null) attachmentStorage.stage(batch, pendingUploads) }) {
                    saved = true
                    if (route != MainChatRoute.Members) app.appReview.sent()
                    captured()
                }
            }
            catch (error: Exception) { if (!saved) captureFailed(); throw error }
        }
        if (batch != null) job?.invokeOnCompletion { attachmentWake.tryEmit(Unit) }
    }
    internal fun sendReplyLink(reply: ai.impo.client.ConversationMessage, label: String) {
        val state = mutable.value
        val scope = state.account?.dataKey ?: return
        if (!state.groupChat || !state.canSendMainChat || reply.id in usedReplies.value[scope].orEmpty()) return
        usedReplies.update { it + (scope to it[scope].orEmpty() + reply.id) }
        send(ai.impo.ui.groupReplyLinkText(reply.readableText, label), toAgent = true,
            captureFailed = { usedReplies.update { it + (scope to it[scope].orEmpty() - reply.id) } })
    }
    fun sendSticker(sticker: ai.impo.client.StickerCatalog.Sticker): Boolean {
        val state = mutable.value
        val session = state.chat ?: return false
        if (!state.groupChat || !state.canSendMainChat) return false
        val conversation = session.state.value
        if (conversation.deliveryRecovery != null) return false
        StickerStore.sent(sticker.id, auth.state.value.account?.dataKey)
        launch("chat") { session.send(sticker.emoji, route = MainChatRoute.Members, sticker = sticker.id) }
        return true
    }
    internal fun groupVoice(session: ConversationSession): GroupVoice? {
        val state = mutable.value
        val account = state.account ?: return null
        if (state.chat !== session || !state.groupChat || !state.canSendMainChat || !state.groupAllowsSend(task = false)) return null
        return GroupVoice(session, account.attachmentOrigin(), account.context?.ownerId ?: return null, account.dataKey)
    }
    internal fun keepVoice(place: GroupVoice, voice: RecordedVoice, files: ComposerSendFiles, driveFile: DriveFileReference?, sends: Boolean) {
        val now = sends && mutable.value.chat === place.session && mutable.value.groupAllowsSend(task = false)
        viewModelScope.launch(NonCancellable) {
            val waits = place.session.keepVoice(place.recording(voice), voice.audio, files.ids, files.files, driveFile, now)
            val chat = mutable.value.chat
            val shown = chat === place.session
            if (chat != null && (shown || mutable.value.account?.dataKey == place.dataKey)) this@AppViewModel.launch("chat", clearErrorOnStart = false) {
                if (!shown) chat.refreshGroupChat()
                if (waits) chat.deliverQueued()
            }
        }
    }
    suspend fun uploadAttachment(id: String, name: String, mediaType: String, bytes: ByteArray, owner: String): UploadedAttachment {
        requireVoiceOwner(owner)
        val account = auth.state.value.account ?: throw AccountChangedException()
        val client = api ?: throw AccountChangedException()
        return uploadAttachment(client, account, account.context?.ownerId, id, name, mediaType, bytes) {
            requireVoiceOwner(owner)
            if (client !== api) throw AccountChangedException()
        }
    }
    private suspend fun uploadAttachment(client: ImpoClient, account: Account, ownerId: String?, id: String, name: String, mediaType: String, bytes: ByteArray,
        assertCurrent: () -> Unit): UploadedAttachment {
        val preview = if (!ai.impo.ui.isComposerImage(name, mediaType)) null
            else withContext(Dispatchers.Default) { ImageEncoder.preview(android.graphics.ImageDecoder.createSource(java.nio.ByteBuffer.wrap(bytes))) }
        assertCurrent()
        val file = withContext(Dispatchers.IO) {
            if (preview != null) client.uploadImageAttachment(id, name, mediaType, bytes, preview, previewId = composerPreviewId(id))
            else client.uploadAttachment(id, name, mediaType, bytes)
        }
        currentCoroutineContext().ensureActive(); assertCurrent()
        withContext(Dispatchers.IO) {
            val directory = downloads.folder(account, ownerId)
            runCatching { storeDeliveredFile(directory, file.deliveredFile, bytes) }
            if (preview != null) file.deliveredFile.previewFile?.let { runCatching { storeDeliveredFile(directory, it, preview.bytes) } }
        }
        return file
    }
    internal suspend fun uploadVideo(draft: FileDraft, owner: String, progress: (Float) -> Unit = {}): UploadedAttachment {
        requireVoiceOwner(owner)
        val prepared = draft.prepared ?: throw IllegalArgumentException("The video is not prepared")
        val account = auth.state.value.account ?: throw AccountChangedException()
        val client = api ?: throw AccountChangedException()
        return uploadVideo(client, account, account.context?.ownerId, draft.id, draft.name, draft.type, prepared.file, prepared.video, prepared.poster, progress) {
            requireVoiceOwner(owner)
            if (client !== api) throw AccountChangedException()
        }
    }
    private suspend fun uploadVideo(client: ImpoClient, account: Account, ownerId: String?, id: String, name: String, mediaType: String, source: File,
        video: ai.impo.client.AttachmentVideo, poster: ai.impo.client.EncodedImage?, progress: (Float) -> Unit, assertCurrent: () -> Unit): UploadedAttachment {
        assertCurrent()
        val file = withContext(Dispatchers.IO) { client.uploadVideoAttachment(id, name, source, video, poster, mediaType, composerPreviewId(id), progress) }
        currentCoroutineContext().ensureActive(); assertCurrent()
        withContext(Dispatchers.IO) {
            val directory = downloads.folder(account, ownerId)
            runCatching { ai.impo.client.storeDeliveredCopy(directory, file.deliveredFile, source) }
            if (poster != null) file.deliveredFile.previewFile?.let { runCatching { storeDeliveredFile(directory, it, poster.bytes) } }
        }
        return file
    }
    suspend fun keptVideo(file: DeliveredFile): File? {
        if (auth.state.value.account == null) return null
        val access = deliveredAccess(file.fileId)
        val kept = withContext(Dispatchers.IO) {
            runCatching { deliveredCacheFile(access.folder, file) }.getOrNull()
                ?.takeIf { it.isFile && it.length() > 0 && (file.sizeBytes == DeliveredFile.UNKNOWN_SIZE || it.length() == file.sizeBytes) }
                ?.also { DownloadedFiles.markUsed(it) }
        } ?: return null
        access.check(null)
        return kept
    }
    suspend fun keptStill(file: DeliveredFile): File? = keptVideo(FileStill.entry(file.fileId))
    suspend fun fileStill(file: DeliveredFile, download: suspend (DeliveredFile) -> File): File {
        file.previewFile?.let { preview ->
            try { return download(preview) }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { }
        }
        keptStill(file)?.let { return it }
        if (!FileStillRules.canMake(file) && keptVideo(file) == null) throw java.io.IOException("This file has no still")
        val access = deliveredAccess(file.fileId)
        val stored = fileWork.value("still|${access.key}|${file.fileId}|${file.sizeBytes}") {
            fileWork.limited { access.check(null); makeStill(file, access, download) }
        }
        access.check(stored)
        return stored
    }
    private suspend fun makeStill(file: DeliveredFile, access: DeliveredAccess, download: suspend (DeliveredFile) -> File): File {
        val kept = keptVideo(file)
        access.requireCurrent()
        val still: ai.impo.client.EncodedImage? = if (kept == null && FileStillRules.streams(file)) {
            val link = videoStream(file)
            access.check(null)
            withContext(Dispatchers.IO) { VideoPreparer.streamFrame(link.url)?.let { VideoPreparer.posterImage(it) } }
        } else {
            val local = kept ?: run {
                if (!FileStillRules.loadsWhole(file)) throw java.io.IOException("This file is too large to load for a still")
                download(file)
            }
            access.check(null)
            withContext(Dispatchers.IO) { FileStill.of(file, local) } ?: throw UnreadableStill()
        }
        if (still == null) throw java.io.IOException("This file has no still")
        access.check(null)
        return withContext(Dispatchers.IO) { storeDeliveredFile(access.folder, FileStill.entry(file.fileId), still.bytes) }
    }
    suspend fun videoStream(file: DeliveredFile): ai.impo.client.VideoStreamLink {
        val account = auth.state.value.account ?: throw AccountChangedException()
        val client = api ?: throw AccountChangedException()
        val link = client.videoStream(file.fileId)
        if (auth.state.value.account?.contextScope != account.contextScope) throw AccountChangedException()
        return link
    }
    private fun Account.outgoingUploads(drafts: List<FileDraft>): OutgoingAttachments? =
        drafts.takeIf { it.isNotEmpty() }?.let { OutgoingAttachments(attachmentOrigin(), context?.ownerId, it.map(FileDraft::attachment)) }

    private fun attachmentUploader(client: ImpoClient, account: Account, task: Boolean = false) = OutgoingAttachmentUploader { batch ->
        fun checkAccess() {
            if (auth.state.value.account?.requestScope != account.requestScope || !state.value.groupAllowsSend(task, batch.ownerId))
                throw AccountChangedException()
        }
        checkAccess()
        require(batch.origin == account.attachmentOrigin())
        val dataKey = familyDataKey(account.id, batch.ownerId)
        if (client.currentAccountId() != dataKey) throw AccountChangedException()
        batch.files.map { file ->
            checkAccess()
            val video = file.video
            if (video != null) {
                val staged = attachmentStorage.staged(batch, file)
                val poster = withContext(Dispatchers.Default) { VideoPreparer.poster(staged) }
                return@map uploadVideo(client, account, batch.ownerId, file.id, file.name, file.mediaType, staged, video, poster, {}) { checkAccess() }.deliveredFile
            }
            val bytes = attachmentStorage.read(batch, file)
            uploadAttachment(client, account, batch.ownerId, file.id, file.name, file.mediaType, bytes) { checkAccess() }.deliveredFile
        }.also { checkAccess() }
    }
    fun driveSource(): DriveSource? {
        val scope = mutable.value.account?.contextScope ?: return null
        val client = api ?: return null
        val current = { mutable.value.account?.contextScope == scope && auth.state.value.account?.contextScope == scope && api === client }
        return DriveSource(scope, client, current) { key, listing ->
            if (current()) mutable.update { if (it.account?.contextScope == scope) it.copy(drivePages = DriveRules.keep(it.drivePages, key, listing)) else it }
        }
    }
    fun keptDrive(key: String): DriveListing? = mutable.value.drivePages[key]

    suspend fun refreshDriveSkills(scope: String): Boolean = driveSkillsRefresh.withLock {
        val source = driveSource()?.takeIf { it.scope == scope } ?: return@withLock false
        try {
            val skills = source.client.driveSkills()
            if (!source.current()) return@withLock false
            mutable.update { it.copy(driveSkills = skills) }
            true
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { false }
    }

    fun draftNewSkill(scope: String): Boolean {
        val current = mutable.value
        if (current.account?.contextScope != scope || auth.state.value.account?.contextScope != scope) return false
        val request = appString(R.string.drive_skill_request)
        val draft = if (current.activeFamily == null) request else "@Impo $request"
        mutable.update { it.copy(newSkillDraft = draft) }
        return true
    }

    fun consumeNewSkillDraft(scope: String?) {
        mutable.update { if (it.account?.contextScope == scope) it.copy(newSkillDraft = null) else it }
    }

    val driveReveal = MutableStateFlow<DriveReveal?>(null)
    fun revealInDrive(itemId: String, folder: Boolean, detail: DriveItemDetail? = null): Boolean {
        val scope = mutable.value.account?.contextScope ?: return false
        driveReveal.value = DriveReveal(scope, itemId, folder, detail)
        return true
    }
    suspend fun revealChatFile(fileId: String): Boolean {
        val source = driveSource() ?: return false
        val kept = currentDriveItemForFile(mutable.value.drivePages.values, fileId)
        val item = kept ?: source.fetch(DriveListQuery(fileId = fileId)).items.let { items ->
            items.firstOrNull { it.source == "chat" } ?: items.firstOrNull()
        } ?: return false
        val detail = source.client.driveItem(item.id)
        return source.current() && revealInDrive(detail.item.id, folder = false, detail = detail)
    }

    fun driveChanged() { driveNotices.tryEmit(Unit) }

    internal fun resumeDriveWriting() {
        val account = mutable.value.account ?: return
        val space = DriveWritingSpace.of(account)
        driveWriting.restore(space.account)
        val client = accountStreamClient ?: return
        val current = { auth.state.value.account?.requestScope == account.requestScope && client === accountStreamClient }
        if (!current() || networkAvailable.value == false) return
        driveWriting.drain(space.account, viewModelScope, { owner -> client.forOwner(owner) }, current) { saved ->
            if (mutable.value.account?.let { DriveWritingSpace.of(it) } == saved) driveChanged()
            syncMessages()
        }
    }

    internal fun discussDriveFile(scope: String, file: DriveFileReference, quote: String?, toAgent: Boolean): Boolean {
        if (mutable.value.account?.contextScope != scope || auth.state.value.account?.contextScope != scope) return false
        if (!state.value.groupWorkAccess.allowsFileDraft(toAgent)) return false
        driveChatDraft.value = DriveChatDraft(scope, file, quote, toAgent)
        return true
    }

    internal fun redrawDriveChat() {
        val shown = mutable.value
        val space = messageSync?.state?.value?.space(shown.activeFamily?.ownerId) ?: return
        shown.chat?.storeChanged(setOf(space.ownerId))
    }

    internal fun resolveDriveFileRefusal(id: String, resend: Boolean) {
        val session = mutable.value.chat ?: return
        launch("chat") { session.resolveFileRefusal(id, resend) }
    }

    fun uploadToDrive(files: List<DriveUploadFile>, parentId: String?, skill: Boolean) {
        val source = driveSource() ?: return
        val account = auth.state.value.account?.takeIf { it.contextScope == source.scope } ?: return
        val jobs = files.map { DriveUploadJob(java.util.UUID.randomUUID().toString(), account.requestScope, source.scope, parentId, skill, it) }
        driveUploadsFlow.update { it + jobs }
        accountScope.launch { jobs.forEach { runDriveUpload(source, account, it) } }
    }

    fun retryDriveUpload(id: String) {
        val source = driveSource() ?: return
        val account = auth.state.value.account?.takeIf { it.contextScope == source.scope } ?: return
        val job = driveUploadsFlow.value.firstOrNull { it.id == id && it.owner == source.scope && !it.busy } ?: return
        driveUploadsFlow.update { jobs -> jobs.map { if (it.id == id) job.copy(busy = true) else it } }
        accountScope.launch { runDriveUpload(source, account, job) }
    }

    fun dismissDriveUpload(id: String) {
        val scope = mutable.value.account?.contextScope ?: return
        driveUploadsFlow.update { jobs -> jobs.filterNot { it.id == id && it.owner == scope && !it.busy } }
    }

    private suspend fun runDriveUpload(source: DriveSource, account: Account, job: DriveUploadJob) {
        try {
            if (!source.current()) throw AccountChangedException()
            val parent = if (!job.skill) job.parentId else mutable.value.driveSkills?.folder?.id
                ?: source.client.driveSkills().folder.id
            if (!source.current()) throw AccountChangedException()
            val uploadedId = job.uploadedId ?: uploadDriveFile(source, account, job.id, job.file).also { id ->
                driveUploadsFlow.update { jobs -> jobs.map { if (it.id == job.id) it.copy(uploadedId = id) else it } }
            }
            source.client.createDriveFile(job.id, uploadedId, parent)
            driveUploadsFlow.update { jobs -> jobs.filterNot { it.id == job.id } }
            if (source.current()) driveChanged()
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) {
            driveUploadsFlow.update { jobs -> jobs.map { if (it.id == job.id) it.copy(busy = false) else it } }
        }
    }

    private suspend fun uploadDriveFile(source: DriveSource, account: Account, id: String, file: DriveUploadFile): String {
        require(file.bytes.isNotEmpty() && file.bytes.size <= DriveRules.MAXIMUM_BYTES)
        val client = source.client
        val preview = if (!DriveRules.isImage(file.mediaType, file.name)) null
            else withContext(Dispatchers.Default) { ImageEncoder.preview(android.graphics.ImageDecoder.createSource(java.nio.ByteBuffer.wrap(file.bytes))) }
        val uploaded = withContext(Dispatchers.IO) {
            if (preview != null) client.uploadImageAttachment(id, file.name, file.mediaType, file.bytes, preview, purpose = DRIVE_UPLOAD_PURPOSE)
            else client.uploadAttachment(id, file.name, file.mediaType, file.bytes, purpose = DRIVE_UPLOAD_PURPOSE)
        }
        if (!source.current()) throw AccountChangedException()
        withContext(Dispatchers.IO) {
            val directory = downloads.folder(account)
            runCatching { storeDeliveredFile(directory, uploaded.deliveredFile, file.bytes) }
            if (preview != null) uploaded.deliveredFile.previewFile?.let { runCatching { storeDeliveredFile(directory, it, preview.bytes) } }
        }
        return uploaded.id
    }
    internal fun cancelReceivingShare() { shareReader?.cancel() }
    internal fun receiveSharedInput(intent: android.content.Intent) {
        val origin = auth.state.value.account?.attachmentOrigin()
        shareReader = app.scope.launch {
            shareLock.withLock {
                try {
                    withContext(Dispatchers.IO) {
                        val reader = currentCoroutineContext()
                        try { readSharedInput(app, intent) { reader.ensureActive(); receivingShare.value = true }?.let { shareInbox.stage(it, origin) } }
                        finally { receivingShare.value = false }
                    }
                    showNextShare()
                } catch (cancelled: CancellationException) { throw cancelled }
                catch (_: Exception) {
                    if (share.value == null) share.value = SharedInput("", emptyList(), appString(R.string.shared_input_couldnt_open_a_shared_file))
                }
            }
        }
    }

    private suspend fun showNextShare() {
        val origin = auth.state.value.account?.attachmentOrigin()
        if (shownShareOrigin != origin) {
            share.value = null
            shownShareOrigin = origin
        }
        if (origin == null || share.value != null) return
        val next = withContext(Dispatchers.IO) { runCatching { shareInbox.next(origin) }.getOrNull() }
        if (auth.state.value.account?.attachmentOrigin() == origin && share.value == null) share.value = next
    }

    internal fun chooseSharedInput(input: SharedInput, space: ShareSpace) {
        viewModelScope.launch {
            shareLock.withLock {
                if (!sameSharedInput(input)) return@withLock
                try {
                    input.inboxId?.let { id -> withContext(Dispatchers.IO) { shareInbox.choose(id, space.key) } }
                } catch (cancelled: CancellationException) { throw cancelled }
                catch (_: Exception) { return@withLock }
                if (sameSharedInput(input)) share.value = input.withSpace(space.key)
            }
        }
    }

    internal fun takeSharedInput(input: SharedInput) {
        viewModelScope.launch {
            shareLock.withLock {
                if (!sameSharedInput(input)) return@withLock
                try {
                    input.inboxId?.let { id -> withContext(Dispatchers.IO) { shareInbox.remove(id) } }
                    if (sameSharedInput(input)) share.value = null
                    showNextShare()
                } catch (cancelled: CancellationException) { throw cancelled }
                catch (_: Exception) { }
            }
        }
    }

    private fun sameSharedInput(input: SharedInput): Boolean =
        share.value === input || input.inboxId != null && share.value?.inboxId == input.inboxId
    /** The gadget a sharing alert names; Gadgets opens it once it is in the list and clears it when it closes. */
    val openGadget = MutableStateFlow<String?>(null)
    private fun requireVoiceOwner(owner: String) {
        if (state.value.account?.contextScope != owner || auth.state.value.account?.contextScope != owner)
            throw AccountChangedException()
    }
    fun retryChat(task: Boolean = false, clientId: String? = null) {
        val state = mutable.value
        if (!state.groupAllowsSend(task)) return
        val session = (if (task) state.taskSession else state.chat) ?: return
        launch(if (task) "task" else "chat") { if (clientId == null) session.retryPending() else session.retry(clientId) }
    }
    fun dismissChatFailure(clientId: String, task: Boolean = false) {
        val session = (if (task) mutable.value.taskSession else mutable.value.chat) ?: return
        launch(if (task) "task" else "chat") { session.dismissFailed(clientId) }
    }
    /** Reads history again and follows running replies. It never resends a message. */
    fun reloadChat(task: Boolean = false) {
        val session = (if (task) mutable.value.taskSession else mutable.value.chat) ?: return
        launch(if (task) "task" else "chat") { session.refresh() }
    }
    internal fun forwardClient(owner: String?): ImpoClient? = api?.let { if (owner == null) it.personal() else it.forOwner(owner) }
    internal fun groupClient(owner: String): ImpoClient? = api?.forOwner(owner)
    fun deleteMessages(messages: List<ConversationMessage>) {
        accountScope.launch { for (message in messages) deleteMessage(message)?.join() }
    }
    fun deleteMessage(message: ConversationMessage): Job? {
        val current = mutable.value
        if (!current.canDeleteMessage(message) || message.id in current.hiddenMessages) return null
        val client = api ?: return null
        val chat = current.chat ?: return null
        val scope = current.account?.contextScope ?: return null
        if (auth.state.value.account?.contextScope != scope) return null
        mutable.update { it.copy(hiddenMessages = it.hiddenMessages + message.id, errors = it.errors - "messageDelete") }
        return accountScope.launch {
            try {
                client.deleteMessage(message.id)
                chat.deleted(mapOf(message.id to message.sequence))
                messageSync?.let { engine ->
                    engine.state.value.space(current.account?.context?.ownerId)?.let { space ->
                        withContext(Dispatchers.IO) { runCatching { engine.noteMessageDeletion(space, message.id, message.sequence) } }
                    }
                }
            } catch (cancelled: CancellationException) { throw cancelled
            } catch (_: Exception) {
                if (mutable.value.account?.contextScope == scope) mutable.update { it.copy(errors = it.errors + ("messageDelete" to appString(R.string.message_delete_failed))) }
            } finally { mutable.update { it.copy(hiddenMessages = it.hiddenMessages - message.id) } }
        }
    }
    fun cancelChat(task: Boolean = false) {
        val session = (if (task) mutable.value.taskSession else mutable.value.chat) ?: return
        launch(if (task) "task" else "chat") { session.cancel() }
    }
    fun loadChatGap(beforeSequence: Int) {
        val session = mutable.value.chat ?: return
        launch("chat") { session.loadGap(beforeSequence) }
    }
    fun openUnreadChat(after: Int, gap: ai.impo.client.SyncGap?) {
        val session = mutable.value.chat ?: return
        launch("chat") { session.openUnread(after, gap) }
    }
    fun loadOlderChat(task: Boolean = false) {
        val session = (if (task) mutable.value.taskSession else mutable.value.chat) ?: return
        launch(if (task) "task" else "chat") { session.loadOlder() }
    }
    fun refreshSchedules() { launch("schedules", replacePrevious = true) { client ->
        val rows = readList("schedules") { client.scheduledTasks() }; ensureCurrentAccount(); mutable.update { it.copy(schedules = rows, schedulesLoaded = true) }
    } }
    fun openSchedule(id: String, loaded: (ScheduledTask) -> Unit = {}) {
        mutable.update { it.copy(selectedSchedule = null, scheduleRuns = emptyList(), scheduleCursor = null, errors = it.errors - "scheduleSave" - "scheduleHistory") }
        launch("scheduleDetail", replacePrevious = true) { client ->
            val value = client.scheduledTask(id); ensureCurrentAccount(); mutable.update { it.copy(selectedSchedule = value) }; loaded(value); loadScheduleHistory(id, true)
        }
    }
    fun loadScheduleHistory(id: String, reset: Boolean = false) {
        val cursor = if (reset) null else state.value.scheduleCursor
        launch("scheduleHistory", replacePrevious = true) { client ->
            val page = client.scheduledTaskRuns(id, cursor); ensureCurrentAccount()
            if (state.value.selectedSchedule?.id == id) mutable.update { it.copy(scheduleRuns = (if (reset) page.runs else it.scheduleRuns + page.runs).distinctBy { run -> run.id }, scheduleCursor = page.nextCursor) }
        }
    }
    fun saveSchedule(source: ScheduledTask?, requestId: String, value: ScheduledTaskInput, rejected: () -> Unit, saved: () -> Unit) {
        if ("scheduleSave" in state.value.busy) return
        launch("scheduleSave") { client ->
            val current = state.value
            if (!current.groupWorkAccess.allowsSchedule(source != null, value.enabled) ||
                source != null && !current.groupPermissions.managesItem(source.author)) {
                rejected()
                return@launch
            }
            try {
                if (source == null) client.createScheduledTask(value, requestId) else client.updateScheduledTask(source.id, source.revision, value)
                ensureCurrentAccount(); refreshSchedules(); saved()
            } catch (error: ApiException) {
                ensureCurrentAccount(); if (error.statusCode in 400..499) rejected(); throw error
            }
        }
    }
    /** Opens a reminder's plan from its alert when the plan still exists; a fired one-time reminder deletes itself. */
    fun openReminder(id: String, open: (String) -> Unit) { launch("reminderRoute", replacePrevious = true) { client ->
        val rows = client.scheduledTasks(); ensureCurrentAccount(); mutable.update { it.copy(schedules = rows, schedulesLoaded = true) }
        if (rows.any { it.id == id }) open(id)
    } }
    fun deleteSchedule(source: ScheduledTask, done: () -> Unit) {
        if ("scheduleSave" in state.value.busy || !state.value.groupPermissions.managesItem(source.author)) return
        launch("scheduleSave") { client -> client.deleteScheduledTask(source.id, source.revision); ensureCurrentAccount(); refreshSchedules(); done() }
    }
    /** The Browser entry appears only when the server enables the personal browser for this account. */
    fun refreshBrowserStatus() { launch("browserStatus", replacePrevious = true) { client ->
        val enabled = try { client.browserStatus().enabled }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (error: Exception) { KeptToolRules.browserAfter(error) ?: throw error }
        ensureCurrentAccount(); mutable.update { it.copy(browserEnabled = enabled) }
        keepSpaceTools { tools, dataKey -> tools.withBrowser(dataKey, enabled) }
    } }
    /** The Saved logins row appears only when the server has a Vault. */
    fun refreshVault() { launch("vault", replacePrevious = true) { client -> val vault = client.vault(); ensureCurrentAccount(); mutable.update { it.copy(vaultEnabled = vault.enabled, vaultLogins = vault.logins, vaultLoaded = true) } } }
    /** One login with its password for the edit screen, which drops it when it closes; never stored in [AppState]. */
    suspend fun vaultLogin(id: String): VaultLoginDetail {
        val client = api ?: throw AccountChangedException()
        val detail = client.vaultLogin(id)
        currentCoroutineContext().ensureActive()
        if (client !== api) throw AccountChangedException()
        return detail
    }
    /** Creates with [newId] when [id] is null, so a retried create returns the same login. */
    fun saveVaultLogin(id: String?, newId: String, draft: VaultLoginDraft, savedPassword: String?, done: () -> Unit) {
        if ("vaultSave" in state.value.busy) return
        launch("vaultSave") { client ->
            if (id == null) client.createVaultLogin(newId, draft) else client.updateVaultLogin(id, draft, savedPassword.orEmpty())
            ensureCurrentAccount(); refreshVault(); done()
        }
    }
    /** The username a sign-in form prefills: the saved login covering [website], if any. */
    suspend fun signInUsername(website: String): String? {
        val client = api ?: throw AccountChangedException()
        val permissions = state.value.groupPermissions
        val logins = client.vault().logins.filter { permissions.editsOwnItem(it.author) }
        if (client !== api) throw AccountChangedException()
        return vaultLoginFor(logins, website)?.username
    }
    /** Saves a Browser card's sign-in form to the Vault; the password is never kept in [AppState]. */
    suspend fun saveSignIn(website: String, username: String, password: String) {
        val client = api ?: throw AccountChangedException()
        val permissions = state.value.groupPermissions
        client.saveSignIn(website, username, password, own = { permissions.editsOwnItem(it.author) })
        if (client !== api) throw AccountChangedException()
        refreshVault()
    }
    fun deleteVaultLogin(id: String, done: () -> Unit) {
        if ("vaultSave" in state.value.busy) return
        launch("vaultSave") { client -> client.deleteVaultLogin(id); ensureCurrentAccount(); refreshVault(); done() }
    }
    /** A new controller for one viewer screen; its detach request outlives the screen. */
    fun personalBrowser(): PersonalBrowserSession? = api?.let { PersonalBrowserSession(it, accountScope, browserNotices) }
    suspend fun browserPreview(): BrowserPreview? = api?.browserPreview()
    fun refreshTasks() { launch("tasks", replacePrevious = true) { client -> val rows = readList("tasks") { client.tasks() }.filter { it.status != "idle" }; ensureCurrentAccount(); mutable.update { it.copy(tasks = rows, tasksLoaded = true) } } }
    internal fun createTask(text: String, attachmentIds: List<String> = emptyList(), feedSource: FeedTaskSource? = null, files: List<DeliveredFile> = emptyList(), captured: () -> Unit = {}, captureFailed: () -> Unit = {},
        pendingUploads: List<FileDraft> = emptyList(), opened: (String) -> Unit) {
        if (!state.value.groupWorkAccess.allowsWork) { captureFailed(); return }
        val account = mutable.value.account ?: return
        val creator = taskCreator ?: return
        val batch = account.outgoingUploads(pendingUploads)
        val job = launch("createTask") {
            var saved = false
            try {
                val receipt = creator.create(text, attachmentIds, feedSource, files, uploads = batch,
                    stage = { if (batch != null) attachmentStorage.stage(batch, pendingUploads) }) {
                    saved = true
                    app.appReview.sent()
                    captured()
                }
                ensureCurrentAccount()
                refreshTasks(); opened(receipt.taskId); creator.acknowledge(receipt.taskId)
            } catch (error: Exception) { if (!saved) captureFailed(); throw error }
            finally { updatePendingTaskIfCurrent(creator) }
        }
        if (batch != null) job?.invokeOnCompletion { attachmentWake.tryEmit(Unit) }
    }
    fun recoverTask(opened: (String) -> Unit, clientId: String? = null) {
        if (!state.value.groupWorkAccess.allowsWork) return
        val creator = taskCreator ?: return
        launch("createTask") {
            try { (if (clientId == null) creator.retry() else creator.retry(clientId))?.let { receipt -> ensureCurrentAccount(); refreshTasks(); opened(receipt.taskId); creator.acknowledge(receipt.taskId) } }
            finally { updatePendingTaskIfCurrent(creator) }
        }
    }
    fun dismissTaskFailure(clientId: String) {
        val creator = taskCreator ?: return
        launch("createTask") {
            creator.dismissFailed(clientId)
            updatePendingTaskIfCurrent(creator)
        }
    }

    private suspend fun updatePendingTaskIfCurrent(creator: DurableTaskCreator) {
        if (currentCoroutineContext().isActive && creator === taskCreator) {
            try {
                val pending = creator.pendingCommand()?.text
                if (creator === taskCreator) mutable.update { it.copy(pendingTask = pending) }
            } catch (cancelled: CancellationException) { throw cancelled }
              catch (_: Exception) { /* Keep the prior pending indicator if its private file cannot be read. */ }
        }
    }
    fun openTask(id: String) {
        mutable.value.taskSession?.close()
        val account = mutable.value.account ?: return
        val client = api ?: return
        val session = ConversationSession(client, account.dataKey, id, outbox, accountScope, cacheStore = conversationCache,
            attachmentUploader = attachmentUploader(client, account, task = true), releaseUploads = attachmentStorage::release)
        session.setForeground(foreground)
        mutable.update { it.copy(taskSession = session) }
        launch("task") { session.refresh() }
        attachmentWake.tryEmit(Unit)
    }
    /** [date] filters Today to one day (null shows every day); a refresh without it keeps the filter applied last. */
    fun refreshBriefs(more: Boolean = false, date: String? = briefFilter): Job? {
        val cursor = if (more) mutable.value.briefCursor else null
        briefFilter = date
        val request = ++briefRequests
        return launch("briefs", replacePrevious = true) { client ->
            val page = readList("briefs") { client.briefs(cursor = cursor, date = date) }
            ensureCurrentAccount()
            val opened = openedBrief?.takeIf { it.first > request }?.second
            mutable.update {
                // A list read before a tick landed must not take the tick back.
                val rows = page.briefs.keepingNewerItems(it.briefs)
                it.copy(briefs = (if (more) it.briefs + rows else rows.keeping(opened)).distinctBy(Brief::id), briefCursor = page.nextCursor, briefDate = date, briefsLoaded = true)
            }
        }
    }
    /**
     * A failed read keeps the last known state; it never invents a mark. One read runs at a time: a refresh while one is
     * in flight joins it and runs once more after its answer, so a switch costs one or two reads, not four.
     */
    fun refreshReadState() {
        val client = api ?: return
        val contextScope = state.value.account?.contextScope ?: return
        val one = readOne
        val ticket = one.start() ?: return
        val generation = accountGeneration
        val order = readOrder
        val request = order.start()
        val round = foregroundRound
        accountScope.launch {
            try {
                val server = try { client.readState() } catch (e: CancellationException) { throw e } catch (_: Exception) { return@launch }
                if (generation != accountGeneration || auth.state.value.account?.contextScope != contextScope) return@launch
                // Reads run on every resume and push; one that started earlier but answered later is older news.
                if (!order.accept(request)) return@launch
                serverRead(server.today)
                mutable.update { val mutes = it.groupMutes.unconfirmedBy(server)
                    it.copy(readStateLoaded = true, readStateRound = round, groupMutes = mutes,
                        readState = (if (!it.readStateLoaded) server else it.readState.merged(server, it.account?.context?.ownerId)).muting(mutes))
                    .reads(it.sessions.merged(server, it.account?.context?.ownerId)) }
                savePendingReads()
                sendPendingReads()
                if (!storeShowsPreviews()) updateKept { it.withServerMessages(serverLastMessages(emptyList(), server.spaces)) }
                if (foreground) app.push.clearStaleSessions(server.sessions, mutable.value.badge) else publishBadge()
                // From now on a badge push only triggers this read, which merges it forward. Every read counts every
                // space's sessions (`appBadge`), so this holds in a Family too.
            } finally {
                if (one.end(ticket) && generation == accountGeneration) refreshReadState()
            }
        }
    }
    private fun publishBadge() { mutable.value.badge?.let(app.push::appBadge) }
    private fun serverRead(read: TodayReadState) { serverToday = serverToday?.forward(read) ?: read }
    private fun AppState.reads(next: SessionReads) = copy(sessions = next, readState = readState.withSessions(next))
    private fun sessionMessages(sessionId: String): List<ConversationMessage> =
        listOfNotNull(mutable.value.chat, mutable.value.taskSession, photoChatFlow.value).map { it.state.value }
            .firstOrNull { it.conversationId?.let(::sessionKey) == sessionKey(sessionId) }?.messages.orEmpty()
    private fun writeSessionRead(sessionId: String, seq: Int) {
        val remaining = sessionUnreadCount(sessionMessages(sessionId), seq)
        mutable.update { it.reads(it.sessions.reading(sessionId, seq, remaining)) }
        if (mutable.value.sessions.sent[sessionKey(sessionId)] != seq) return
        savePendingReads()
        app.push.clearSession(sessionId, mutable.value.badge)
        sendSessionRead(sessionId)
    }
    private fun sendPendingReads() { mutable.value.sessions.sent.keys.forEach(::sendSessionRead) }
    private fun sendSessionRead(sessionId: String) {
        val client = api ?: return
        val contextScope = state.value.account?.contextScope ?: return
        if (auth.state.value.account?.contextScope != contextScope) return
        val key = sessionKey(sessionId)
        val seq = mutable.value.sessions.sent[key] ?: return
        if (key in readsInFlight) return
        val generation = accountGeneration
        val write = accountScope.launch(start = CoroutineStart.LAZY) {
            val answer = try { client.markSessionRead(sessionId, seq) } catch (e: CancellationException) { throw e } catch (error: Exception) {
                ensureActive()
                if (generation == accountGeneration && auth.state.value.account?.contextScope == contextScope) {
                    readsInFlight -= key
                    val gone = error is ApiException && error.statusCode == 404
                    if (gone) { mutable.update { it.reads(it.sessions.settled(sessionId, seq, seq)) }; savePendingReads() }
                    if (gone && key in mutable.value.sessions.sent) sendSessionRead(sessionId)
                }
                return@launch
            }
            ensureActive()
            if (generation != accountGeneration || auth.state.value.account?.contextScope != contextScope) return@launch
            readsInFlight -= key
            mutable.update { it.copy(readState = answer.appBadge?.let { badge -> it.readState.copy(appBadge = badge) } ?: it.readState)
                .reads(it.sessions.settled(sessionId, seq, answer.lastReadSeq)) }
            savePendingReads()
            publishBadge()
            if (key in mutable.value.sessions.sent) sendSessionRead(sessionId)
        }
        readsInFlight[key] = write
        write.start()
    }
    private fun loadPendingReads(account: Account): Map<String, Int> = runCatching {
        pendingReadPrefs.getString(SpaceListKey.accountTag(account.baseUrl, account.id), null)
            ?.let { ProtocolJson.decodeFromString<Map<String, Int>>(it) }.orEmpty().filterValues { it >= 0 }
    }.getOrDefault(emptyMap()).also { savedReads = it }
    private fun savePendingReads() {
        val account = mutable.value.account ?: return
        val sent = mutable.value.sessions.sent
        if (sent == savedReads) return
        savedReads = sent
        val tag = SpaceListKey.accountTag(account.baseUrl, account.id)
        pendingReadPrefs.edit().also { if (sent.isEmpty()) it.remove(tag) else it.putString(tag, ProtocolJson.encodeToString(sent)) }.apply()
    }
    /** Today was read up to [brief], the newest post on screen. Today never moves the app badge. */
    fun markTodayRead(brief: Brief) {
        // A list filtered to one day holds only part of the posts, and maybe not the newest.
        if (briefFilter != null || mutable.value.briefDate != null) return
        val before = mutable.value.readState.today
        mutable.update { it.copy(readState = it.readState.withOpen(it.account?.context?.ownerId, today = it.readState.today.reading(brief, it.briefs))) }
        if (mutable.value.readState.today.lastReadBriefId == before.lastReadBriefId && before.lastReadBriefId != null) return
        val client = api ?: return
        val contextScope = state.value.account?.contextScope ?: return
        val generation = accountGeneration
        accountScope.launch {
            val answer = try { client.markTodayRead(brief.id) } catch (e: CancellationException) { throw e } catch (_: Exception) {
                // A failed write must not hold the position ahead of the server; the next visit sends it again.
                // When a server read already shows the position, the write committed and only its answer was lost.
                if (generation == accountGeneration && auth.state.value.account?.contextScope == contextScope) {
                    val today = mutable.value.readState.today
                    val restored = today.afterFailedWrite(brief, before, serverToday)
                    if (restored != today) {
                        mutable.update { it.copy(readState = it.readState.withOpen(it.account?.context?.ownerId, today = it.readState.today.afterFailedWrite(brief, before, serverToday))) }
                    }
                }
                return@launch
            }
            if (generation != accountGeneration || auth.state.value.account?.contextScope != contextScope) return@launch
            serverRead(answer.today)
            mutable.update { it.copy(readState = it.readState.answering(answer, it.account?.context?.ownerId)) }
            publishBadge()
        }
    }
    fun deleteBrief(id: String) { launch("briefs") { it.deleteBrief(id); ensureCurrentAccount(); refreshBriefs() } }
    fun briefAction(briefId: String, card: BriefCard, go: (String) -> Unit, play: (String, String) -> Boolean) {
        if (!state.value.groupWorkAccess.allowsMoment(card.action?.kind)) return
        launch("briefAction") { client ->
            val cardId = checkNotNull(card.id) { appString(R.string.moments_update_suggestion) }
            val action = client.briefAction(briefId, cardId)
            ensureCurrentAccount()
            if (action.kind == "open_game") {
                if (!state.value.groupWorkAccess.personal || !play(action.target, cardId)) error(appString(R.string.moments_update_suggestion))
            } else openBriefAction(action, go)
        }
    }
    /** Discuss opens a new conversation whose draft quotes the card (contracts/brief.md, Discuss and Star). */
    fun discussBriefCard(briefId: String, cardId: String, go: (String) -> Unit) {
        if (!state.value.groupWorkAccess.allowsWork) return
        launch("briefAction") { client ->
            val action = client.discussBriefCard(briefId, cardId)
            ensureCurrentAccount()
            if (state.value.groupWorkAccess.allowsWork) openBriefAction(action, go)
        }
    }
    /** Star shows at once; a failed save puts it back and shows the error. */
    fun starBriefCard(briefId: String, cardId: String, starred: Boolean) {
        mutable.update { it.copy(briefs = it.briefs.starring(briefId, cardId, starred)) }
        launch("briefAction") { client ->
            try {
                val saved = client.starBriefCard(briefId, cardId, starred); ensureCurrentAccount()
                mutable.update { it.copy(briefs = it.briefs.starring(briefId, cardId, saved)) }
            } catch (error: kotlinx.coroutines.CancellationException) { throw error }
            catch (error: Exception) {
                mutable.update { it.copy(briefs = it.briefs.starring(briefId, cardId, !starred)) }
                throw error
            }
        }
    }
    private suspend fun AccountOperation.openBriefAction(action: BriefAction, go: (String) -> Unit) {
        ensureCurrentAccount()
        val access = state.value.groupWorkAccess
        if (!access.allowsMoment(action.kind)) return
        when (action.kind) {
            "chat_draft" -> { offerMainChatDraft(action.prompt); go("chat") }
            "task_draft" -> {
                val source = checkNotNull(action.feedSource) { appString(R.string.moments_update_suggestion) }
                val prompt = checkNotNull(action.prompt) { appString(R.string.moments_update_suggestion) }
                mutable.update { it.copy(pendingTaskDraft = NewTaskDraft(prompt, source)) }; go("new-task")
            }
            "connect" -> go("connections/${action.target}")
            "open_resource" -> {
                val draft = action.prompt?.takeIf { access.allowsWork }?.let { BriefDraft(it, action.target) }
                mutable.update { it.copy(pendingBriefDraft = draft) }
                go("task/${action.target}")
            }
            "open_rewind" -> go("echo-note/${action.target}")
            "open_feature" -> when (action.target) {
                "scheduled-tasks" -> go("scheduled-tasks")
                "echo-speakers" -> go("memories")
                else -> error(appString(R.string.moments_update_suggestion))
            }
            else -> error(appString(R.string.moments_update_suggestion))
        }
    }
    fun consumeTaskDraft() { mutable.update { it.copy(pendingTaskDraft = null) } }
    fun offerMainChatDraft(prompt: String?) { mutable.update { it.copy(pendingBriefDraft = prompt?.let(::BriefDraft)) } }
    fun consumeBriefDraft(expected: BriefDraft): Boolean {
        while (true) {
            val current = state.value
            if (current.pendingBriefDraft !== expected || !current.groupWorkAccess.allowsWork) return false
            if (mutable.compareAndSet(current, current.copy(pendingBriefDraft = null))) return true
        }
    }
    fun completeBriefItem(briefId: String, card: BriefCard, completed: Boolean) { launch("briefAction") { client ->
        val id = card.id ?: return@launch
        try {
            val saved = client.completeBriefItem(briefId, id, completed, card.revision); ensureCurrentAccount()
            mutable.update { state -> state.copy(briefs = state.briefs.applyingItem(briefId, saved)) }
        } catch (error: kotlinx.coroutines.CancellationException) { throw error }
        catch (error: Exception) {
            ensureCurrentAccount()
            val updated = client.brief(briefId); ensureCurrentAccount()
            mutable.update { state -> state.copy(briefs = state.briefs.map { if (it.id == briefId) listOf(updated).keepingNewerItems(state.briefs).single() else it }) }
            throw error
        }
    } }
    fun briefFeedback(briefId: String, cardId: String, action: String) { launch("briefAction") { client ->
        // Stay busy until the list without the card lands, so no tick starts on the list being replaced.
        client.briefFeedback(briefId, cardId, action); ensureCurrentAccount(); refreshBriefs()?.join()
    } }
    fun resetBriefTopics(scope: String?) {
        if (!mayEditAgent(scope)) return
        launch("briefSettings") { client -> client.resetBriefTopics(); ensureCurrentAccount(); refreshBriefs() }
    }
    fun loadSource(briefId: String, recordId: String) {
        mutable.update { it.copy(source = null) }
        launch("source", replacePrevious = true) { client -> val source = client.briefSource(briefId, recordId); ensureCurrentAccount(); mutable.update { it.copy(source = source) } }
    }
    fun saveBriefSettings(scope: String?, value: BriefSettings) {
        if (!mayEditAgent(scope)) return
        launch("briefSettings") { client ->
            val saved = client.updateBriefSettings(value)
            ensureCurrentAccount()
            mutable.update { it.copy(briefSettings = saved) }
            refreshBriefs()
        }
    }
    fun refreshMemories(category: String? = mutable.value.memoryCategory, more: Boolean = false) {
        val request = ++memoryRequest
        val cursor = if (more) mutable.value.memoryCursor else null
        mutable.update { it.openingMemories(category) }
        launch("memories", replacePrevious = true) { client ->
            val page = client.memories(category, cursor)
            val summary = client.memorySummary()
            ensureCurrentAccount()
            if (request == memoryRequest) mutable.update { it.withMemories(category, page, summary, more) }
        }
    }
    fun refreshMemoryPreviews() {
        launch("memoryPreviews", replacePrevious = true) { client ->
            val previews = kotlinx.coroutines.coroutineScope {
                mapOf("personal_details" to 2, "user_preferences" to 2, "health" to 3).map { (category, limit) ->
                    async { category to client.memories(category, limit = limit) }
                }.awaitAll().toMap()
            }
            ensureCurrentAccount()
            mutable.update { it.copy(memoryPages = it.memoryPages + previews) }
        }
    }

    fun refreshUserModel() { launch("userModel", replacePrevious = true) { client ->
        val change = goalChanges
        val model = readList("userModel") { client.userModel() }; ensureCurrentAccount()
        if (change == goalChanges) mutable.update { it.withUserModel(model) }
    } }
    private var goalChanges = 0
    /** The stored photo profile; always the person's own, whatever context is active. */
    fun refreshPhotoLife() { launch("photoLife", replacePrevious = true) { client -> val life = client.photoLife(); ensureCurrentAccount(); mutable.update { it.copy(photoLife = life) } } }
    /** Delete profile: withdraws every source that is still open in the epoch this phone saw; a repeat changes nothing. */
    fun erasePhotoLife() { val shown = mutable.value.photoLife ?: return; launch("photoLife") { client -> val life = client.erasePhotoLife(shown); ensureCurrentAccount(); mutable.update { it.copy(photoLife = life) } } }
    /** Done or Won't happen on an open commitment; the answer is the whole model. */
    fun closeCommitment(id: String, closing: CommitmentClosing) { launch("userModel") { client -> val model = client.closeCommitment(id, closing); ensureCurrentAccount(); mutable.update { it.withUserModel(model) } } }
    fun forgetUserModel(entity: UserModelEntity, id: String) { launch("userModel") { client -> client.forgetUserModel(entity, id); val model = client.userModel(); ensureCurrentAccount(); mutable.update { it.withUserModel(model) } } }
    fun finishGoal(id: String) = leaveGoal(id, R.string.goals_not_saved) { it.finishGoal(id) }
    fun removeGoal(id: String) = leaveGoal(id, R.string.goals_not_removed) { it.forgetUserModel(UserModelEntity.THREAD, id) }
    private fun leaveGoal(id: String, failure: Int, request: suspend (ImpoClient) -> Unit) {
        if (api == null) return
        mutable.update { it.copy(leavingGoals = it.leavingGoals + id) }
        launch("goals") { client ->
            try { request(client); ensureCurrentAccount(); goalChanges++; mutable.update { it.withoutGoal(id) } }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) {
                ensureCurrentAccount()
                mutable.update { it.copy(leavingGoals = it.leavingGoals - id, errors = it.errors + ("goals" to appString(failure))) }
            }
        }
    }
    fun forgetMemory(id: String) { launch("memories") { it.deleteMemory(id); ensureCurrentAccount(); mutable.update { state -> state.withoutMemory(id) }; refreshMemories() } }
    /**
     * The recordings index lists every recording ever made, so only the Original recordings screen
     * loads it ([openEchoTimeline]) and closing that screen releases it ([closeEchoTimeline]).
     */
    fun openEchoTimeline() { echoTimelineLeases++; refreshEcho() }
    fun refreshEcho() {
        if (!echoTimelineOpen) return
        launch("echo", replacePrevious = true) { client ->
            val timeline = client.echoTimeline(ZoneId.systemDefault().id)
            ensureCurrentAccount()
            if (!echoTimelineOpen) return@launch
            val ids = timeline.days.flatMap { it.ids }.toSet()
            bodyCache.keys.retainAll(ids)
            mutable.update { it.copy(timeline = timeline, records = bodyCache.toMap(), recordErrors = emptySet()) }
            hydrate(timeline.days.flatMap { it.ids }.take(30))
        }
    }
    fun closeEchoTimeline() {
        echoTimelineLeases = (echoTimelineLeases - 1).coerceAtLeast(0)
        if (echoTimelineOpen) return
        refreshJobs.remove("echo")?.cancel()
        bodyCache.clear()
        mutable.update { it.copy(timeline = null, records = emptyMap(), recordErrors = emptySet(), errors = it.errors - "echo") }
    }
    fun refreshEchoSessions(more: Boolean = false) {
        // A completion notice replaces the old snapshot instead of being dropped while it loads.
        if (more && mutable.value.busy.any { it == "echoSessions" || it == "echoSessionsMore" }) return
        val cursor = if (more) mutable.value.echoSessionCursor ?: return else null
        if (!more) refreshJobs.remove("echoSessionsMore")?.cancel()
        if (!more) NativeBridge.retryPendingEnds(app)
        launch(if (more) "echoSessionsMore" else "echoSessions", replacePrevious = true) { client ->
            val page = client.echoSessions(cursor)
            ensureCurrentAccount()
            // Keep already loaded history during polling; the cursor still describes its tail.
            mutable.update { current ->
                val rows = if (more) current.echoSessions + page.sessions else page.sessions + current.echoSessions.filter { old -> page.sessions.none { it.id == old.id } }
                current.copy(echoSessions = rows.distinctBy(EchoSession::id), echoSessionsLoaded = true,
                    echoSessionCursor = if (!more && current.echoSessions.size > page.sessions.size && current.echoSessionsLoaded) current.echoSessionCursor else page.nextCursor?.takeUnless { it == cursor })
            }
        }
    }
    fun openEchoSession(id: String) {
        if ("echoSpeakerSave" in mutable.value.busy && activeEchoSessionId == id) return
        if (activeEchoSessionId != id) {
            activeEchoSessionId = id
            echoPresentation++
            mutable.update { it.copy(selectedEchoSession = null, selectedEchoNote = null, echoQuestions = emptyList(), pendingEchoQuestion = null, echoOutgoing = emptyList(), echoSpeakerNames = emptyList(), errors = it.errors - "echoQuestion" - "echoSpeakerSave") }
            refreshEchoQuestions(id)
        }
        launch("echoNote", replacePrevious = true) { client ->
            val session = client.echoSession(id)
            ensureCurrentAccount()
            if (activeEchoSessionId != id) return@launch
            mutable.update { it.copy(selectedEchoSession = session, selectedEchoNote = it.selectedEchoNote.takeIf { _ -> it.selectedEchoSession?.speakerLabels == session.speakerLabels && it.selectedEchoSession?.noteId == session.noteId }) }
            val note = session.noteId?.let { client.echoNote(it) }
            ensureCurrentAccount()
            if (activeEchoSessionId == id) mutable.update { it.copy(selectedEchoNote = note?.takeIf { it.status == "ready" }) }
        }
    }
    fun retryEchoSession(id: String) {
        if ("echoRetry" in mutable.value.busy) return
        launch("echoRetry") { client ->
            val session = try { client.retryEchoSession(id) }
                catch (refused: ApiException) { if (refused.statusCode == 409) client.echoSession(id) else throw refused }
            ensureCurrentAccount()
            mutable.update { state -> state.copy(
                echoSessions = state.echoSessions.map { if (it.id == id) session else it },
                selectedEchoSession = if (state.selectedEchoSession?.id == id) session else state.selectedEchoSession) }
        }
    }
    suspend fun echoSessionAudio(id: String): RewindAudioPlaylist {
        val account = auth.state.value.account ?: throw AccountChangedException()
        val client = api ?: throw AccountChangedException()
        val playlist = client.echoSessionAudio(id)
        if (auth.state.value.account?.contextScope != account.contextScope) throw AccountChangedException()
        return playlist
    }
    /** Each reader of a Rewind (note, transcript) holds it while composed; screens overlap during navigation. */
    fun retainEchoSession(id: String) { echoSessionViewers[id] = (echoSessionViewers[id] ?: 0) + 1 }
    fun closeEchoSession(id: String) {
        val left = (echoSessionViewers[id] ?: 1) - 1
        if (left > 0) { echoSessionViewers[id] = left; echoPresentation++; return }
        echoSessionViewers.remove(id)
        if (activeEchoSessionId != id) return
        activeEchoSessionId = null; echoPresentation++
        // The session carries the full transcript; do not keep it after its last reader closes.
        refreshJobs.remove("echoNote")?.cancel()
        mutable.update { it.copy(selectedEchoSession = null, selectedEchoNote = null, echoQuestions = emptyList(), pendingEchoQuestion = null, echoOutgoing = emptyList(), echoSpeakerNames = emptyList()) }
    }
    fun searchEchoSpeakerNames(query: String) {
        launch("echoSpeakerNames", replacePrevious = true) { client ->
            delay(250)
            val names = client.echoSpeakerNames(query)
            ensureCurrentAccount(); mutable.update { it.copy(echoSpeakerNames = names) }
        }
    }
    fun nameEchoSpeaker(session: EchoSession, speaker: String, name: String?, reject: Boolean = false, done: () -> Unit) {
        val labels = session.speakerLabels ?: return
        refreshJobs.remove("echoNote")?.cancel()
        launch("echoSpeakerSave") { client ->
            var committed = false
            try {
                val updated = client.nameEchoSpeaker(session.id, speaker, name?.trim(), labels.revision, labels.passRevision, reject)
                committed = true
                ensureCurrentAccount()
                if (activeEchoSessionId != session.id) return@launch
                // The old note contains old names. Do not show it after a committed rename.
                mutable.update { it.copy(selectedEchoSession = updated, selectedEchoNote = null) }
                val note = updated.noteId?.let { client.echoNote(it) }
                ensureCurrentAccount()
                if (activeEchoSessionId == session.id) { mutable.update { it.copy(selectedEchoNote = note) }; done() }
            } catch (failure: Exception) {
                ensureCurrentAccount()
                if (committed) {
                    done()
                    mutable.update { it.copy(errors = it.errors + ("echoNote" to appString(R.string.app_state_name_saved_refresh_the_rewind))) }
                    return@launch
                }
                if (failure is ApiException && failure.statusCode == 409) {
                    val fresh = client.echoSession(session.id)
                    ensureCurrentAccount()
                    if (activeEchoSessionId == session.id) mutable.update { it.copy(selectedEchoSession = fresh) }
                }
                throw failure
            }
        }
    }
    private fun questionCreator(id: String): DurableTaskCreator? {
        val account = mutable.value.account ?: return null
        val client = api ?: return null
        return questionCreators.getOrPut(id) {
            DurableTaskCreator(client, account.dataKey, outbox, echoNoteId = id).also { creator ->
                accountScope.launch { creator.rows.collect { rows ->
                    if (state.value.account?.contextScope == account.contextScope && activeEchoSessionId == id) mutable.update { it.copy(echoOutgoing = rows) }
                } }
            }
        }
    }
    fun refreshEchoQuestions(id: String) {
        val creator = questionCreator(id) ?: return
        launch("echoQuestions", replacePrevious = true) { client ->
            val pending = creator.pendingCommand()
            val tasks = client.tasks(echoNoteId = id)
            ensureCurrentAccount()
            if (activeEchoSessionId == id) mutable.update { it.copy(echoQuestions = tasks, pendingEchoQuestion = pending, echoOutgoing = creator.rows.value) }
        }
    }
    fun dismissEchoQuestionFailure(id: String, clientId: String) {
        val creator = questionCreators[id] ?: return
        launch("echoQuestion") {
            creator.dismissFailed(clientId)
            val pending = creator.pendingCommand()
            ensureCurrentAccount()
            if (activeEchoSessionId == id) mutable.update { it.copy(pendingEchoQuestion = pending, echoOutgoing = creator.rows.value) }
        }
    }
    fun askEchoQuestion(id: String, text: String, attachments: List<String>, files: List<DeliveredFile> = emptyList(), captured: () -> Unit = {}, captureFailed: () -> Unit = {},
        retrying: String? = null, accepted: (String) -> Unit) {
        val creator = questionCreator(id) ?: return
        val presentation = echoPresentation
        launch("echoQuestion") { _ ->
            var saved = false
            try {
                val receipt = (if (retrying != null) creator.retry(retrying) else creator.create(text, attachments, files = files, captured = {
                    saved = true
                    app.appReview.sent()
                    captured()
                })) ?: return@launch
                ensureCurrentAccount()
                // Accepted work survives leaving the reader. Only the current reader may navigate.
                if (activeEchoSessionId == id && presentation == echoPresentation) {
                    mutable.update { it.copy(pendingEchoQuestion = null) }
                    accepted(receipt.taskId)
                }
                creator.acknowledge(receipt.taskId)
                refreshTasks()
            } catch (error: Exception) { if (!saved) captureFailed(); throw error }
            finally {
                val pending = creator.pendingCommand()
                ensureCurrentAccount()
                if (activeEchoSessionId == id) mutable.update { it.copy(pendingEchoQuestion = pending) }
            }
        }
    }
    internal fun gadgetSetupAccount(scope: String): GadgetSetupAccount? {
        val account = auth.state.value.account?.takeIf { it.contextScope == scope } ?: return null
        if (state.value.account?.contextScope != scope) return null
        val roster = api ?: return null
        val provisioning = ApiTransport.client(account.baseUrl, auth.gadgetSetupTokens(account), owner = account.context?.ownerId)
        return object : GadgetSetupAccount {
            override suspend fun createPairing(name: String): GadgetPairingRecord {
                if (auth.state.value.account?.contextScope != scope || api !== roster) throw AccountChangedException()
                return provisioning.createGadgetPairing(name)
            }

            override suspend fun removePairing(id: String) = provisioning.removeGadget(id)

            override suspend fun isOnline(id: String): Boolean =
                roster.gadgets().any { it.pairingId == id && it.online }
        }
    }

    fun refreshGadgets(changed: Boolean = false, explicit: Boolean = false) {
        if ("gadgetManagement" in state.value.busy) return
        val backoff = accountReadKey("gadgets") ?: return
        if (!explicit && gadgetBackoff.waiting(backoff, android.os.SystemClock.elapsedRealtime())) { staleResources += "gadgets"; return }
        launch("gadgets", clearErrorOnStart = false, shared = true, changed = changed || explicit) { client ->
            val mutation = gadgetMutation
            val answer = try { readList("gadgets") { client.gadgetList() } }
                catch (cancelled: CancellationException) { throw cancelled }
                catch (failure: Exception) { if (!listRefused(failure)) gadgetBackoff.failed(backoff, android.os.SystemClock.elapsedRealtime()); throw failure }
            gadgetBackoff.succeeded(backoff)
            ensureCurrentAccount()
            loadedResources += "gadgets"
            // A list started before an edit must not restore an old name or removed pairing.
            if (mutation == gadgetMutation) mutable.update { it.copy(gadgets = answer.over(it.gadgets), gadgetsLoaded = true, gadgetsIncomplete = answer.incomplete, errors = it.errors - "gadgets") }
        }
    }
    /** The composer's Live tile: read the gadgets fresh, then start, pick or explain (docs/composer.md). */
    fun chooseLive(done: (LiveChoice) -> Unit) {
        if ("liveChoice" in state.value.busy || !state.value.groupWorkAccess.allowsWork) return
        val mutation = gadgetMutation
        launch("liveChoice", replacePrevious = true) { client ->
            val answer = client.gadgetList(); ensureCurrentAccount()
            val rows = answer.over(state.value.gadgets)
            if (mutation == gadgetMutation) mutable.update { it.copy(gadgets = rows, gadgetsLoaded = true, gadgetsIncomplete = answer.incomplete) }
            if (answer.incomplete && rows.none { it.online }) throw ApiException(503, "gadgets_unavailable", appString(R.string.gadgets_incomplete), true)
            if (state.value.groupWorkAccess.allowsWork) done(liveChoice(rows))
        }
    }
    /** A Live ticket for the gadget (contracts/client-protocol.md, Gadget Live); the Live screen owns the socket and the audio. */
    suspend fun gadgetLiveTicket(gadget: Gadget): GadgetLiveTicket {
        val client = api ?: throw AccountChangedException()
        if (!state.value.groupWorkAccess.allowsWork) throw AccountChangedException()
        val ticket = client.gadgetLiveTicket(gadget.pairingId)
        if (client !== api || !state.value.groupWorkAccess.allowsWork) throw AccountChangedException()
        return ticket
    }
    /** A Call ticket (contracts/client-protocol.md, Call); the Call screen owns the socket and the audio. */
    suspend fun callTicket(taskId: String? = null): ai.impo.client.CallTicket {
        val client = api ?: throw AccountChangedException()
        check(callAvailable(client.owner)) { appString(R.string.app_state_calls_are_available_in_personal) }
        val ticket = client.callTicket(taskId)
        if (client !== api) throw AccountChangedException()
        return ticket
    }
    fun renameGadget(gadget: Gadget, name: String, done: () -> Unit) {
        if ("gadgetManagement" in state.value.busy) return
        launch("gadgetManagement") { client ->
            gadgetMutation++
            val updated = client.renameGadget(gadget.pairingId, name); ensureCurrentAccount()
            mutable.update { state -> state.copy(gadgets = state.gadgets.map { if (it.pairingId == updated.pairingId) renamedGadget(it, updated) else it }) }
            done()
        }
    }
    fun removeGadget(gadget: Gadget, done: () -> Unit) {
        if ("gadgetManagement" in state.value.busy) return
        launch("gadgetManagement") { client ->
            gadgetMutation++
            client.removeGadget(gadget.pairingId); ensureCurrentAccount()
            mutable.update { state -> state.copy(gadgets = state.gadgets.filterNot { it.pairingId == gadget.pairingId }) }
            done()
        }
    }
    // Shared gadgets (contracts/gadget-sharing.md).
    private fun refreshGadgetSharing(resource: String) {
        if (resource == GADGET_INVITES_RESOURCE) refreshGadgetInvites() else refreshGadgetMembers(resource.removePrefix(GADGET_MEMBERS_RESOURCE))
    }
    fun refreshGadgetInvites() {
        launch(GADGET_INVITES_RESOURCE, replacePrevious = true, clearErrorOnStart = false) { client ->
            val invites = client.gadgetInvites(); ensureCurrentAccount()
            mutable.update { it.copy(gadgetInvites = invites, errors = it.errors - GADGET_INVITES_RESOURCE) }
        }
    }
    /** Accept or decline; either way the invites and the gadgets are read again. */
    fun answerGadgetInvite(invite: GadgetInvite, accept: Boolean) {
        if ("gadgetInvite" in state.value.busy) return
        launch("gadgetInvite") { client ->
            try {
                if (accept) client.acceptGadgetInvite(invite.id) else client.declineGadgetInvite(invite.id)
                ensureCurrentAccount()
                mutable.update { it.copy(gadgetInvites = it.gadgetInvites.filterNot { shown -> shown.id == invite.id }) }
            } catch (error: ApiException) {
                // An expired or withdrawn invite answers 404; the list read below drops it.
                ensureCurrentAccount(); refreshGadgetInvites(); throw error
            }
            refreshGadgets(explicit = true); refreshGadgetInvites()
        }
    }
    /** The owner's members of [pairingId]; a member's gadget has none to read. */
    fun refreshGadgetMembers(pairingId: String) {
        if (state.value.gadgets.firstOrNull { it.pairingId == pairingId }?.isMember == true) return
        launch("gadgetMembers", replacePrevious = true, clearErrorOnStart = false) { client ->
            val members = client.gadgetMembers(pairingId); ensureCurrentAccount()
            mutable.update { it.copy(gadgetMembers = it.gadgetMembers + (pairingId to members), errors = it.errors - "gadgetMembers") }
        }
    }
    /** Sends an invite from the Share dialog; its error reads as every client words it. */
    fun inviteGadgetMember(gadget: Gadget, input: String, done: () -> Unit) {
        val contact = inviteContact(input) ?: return
        if ("gadgetShare" in state.value.busy) return
        launch("gadgetShare") { client ->
            val member = try { client.inviteGadgetMember(gadget.pairingId, contact) } catch (error: ApiException) { throw java.io.IOException(gadgetInviteError(error)) }
            ensureCurrentAccount()
            mutable.update { it.copy(gadgetMembers = it.gadgetMembers + (gadget.pairingId to withMember(it.gadgetMembers[gadget.pairingId].orEmpty(), member))) }
            done()
            refreshGadgetMembers(gadget.pairingId); refreshGadgets(explicit = true)
        }
    }
    /** The owner removes a member or cancels an invite. */
    fun removeGadgetMember(gadget: Gadget, member: GadgetMember) {
        if ("gadgetMemberRemove" in state.value.busy) return
        launch("gadgetMemberRemove") { client ->
            client.removeGadgetMember(gadget.pairingId, member.id); ensureCurrentAccount()
            mutable.update { it.copy(gadgetMembers = it.gadgetMembers + (gadget.pairingId to it.gadgetMembers[gadget.pairingId].orEmpty().filterNot { shown -> shown.id == member.id })) }
            refreshGadgetMembers(gadget.pairingId); refreshGadgets(explicit = true)
        }
    }
    /** A member leaves a gadget shared with them; it leaves the list at once. */
    fun leaveGadget(gadget: Gadget, done: () -> Unit) {
        val membership = gadget.share?.membershipId?.takeIf { gadget.isMember } ?: return
        if ("gadgetManagement" in state.value.busy) return
        launch("gadgetManagement") { client ->
            gadgetMutation++
            client.removeGadgetMember(gadget.pairingId, membership); ensureCurrentAccount()
            mutable.update { state -> state.copy(gadgets = state.gadgets.filterNot { it.pairingId == gadget.pairingId }) }
            done()
        }
    }
    fun retryGadgets() = refreshGadgets(explicit = true)
    fun openGadget(gadget: Gadget, done: (String) -> Unit) { launch("gadgetConversation") { client ->
        val conversation = client.gadgetConversation(gadget.pairingId); ensureCurrentAccount(); done(conversation.taskId)
    } }
    fun hydrate(ids: List<String>, retry: Boolean = false) {
        val client = api ?: return
        val generation = accountGeneration
        ids.forEach { bodyCache[it] } // Visible rows renew their place in the bounded LRU cache.
        val needed = ids.distinct().filter { it !in bodyCache && it !in hydrating && (retry || it !in mutable.value.recordErrors) }.take(30)
        if (needed.isEmpty()) return
        hydrating.addAll(needed)
        accountScope.launch {
            try {
                val rows = client.echoRecords(needed)
                if (generation != accountGeneration || !echoTimelineOpen) return@launch
                rows.forEach { bodyCache[it.id] = it }
                while (bodyCache.size > 180) bodyCache.remove(bodyCache.keys.first())
                val missing = needed.toSet() - rows.map { it.id }.toSet()
                mutable.update { state -> state.copy(records = bodyCache.toMap(), recordErrors = state.recordErrors - needed.toSet(),
                    timeline = if (missing.isEmpty()) state.timeline else state.timeline?.copy(days = state.timeline.days.map { it.copy(ids = it.ids - missing) }.filter { it.ids.isNotEmpty() })) }
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { if (generation == accountGeneration) mutable.update { it.copy(recordErrors = it.recordErrors + needed) } }
            finally { if (generation == accountGeneration) hydrating.removeAll(needed.toSet()) }
        }
    }
    fun openRecord(id: String) {
        mutable.update { it.copy(selectedRecord = bodyCache[id]) }
        launch("record", replacePrevious = true) { client ->
            val row = client.echoRecords(listOf(id)).firstOrNull() ?: throw IllegalStateException(appString(R.string.app_state_that_rewind_was_deleted))
            ensureCurrentAccount()
            mutable.update { it.copy(selectedRecord = row) }
        }
    }
    fun labelRecord(id: String, label: String?, done: () -> Unit = {}) {
        launch("record") { client ->
            val row = client.updateEchoLabel(id, label)
            ensureCurrentAccount()
            bodyCache[id] = row
            mutable.update { it.copy(selectedRecord = if (it.selectedRecord?.id == id) row else it.selectedRecord, records = bodyCache.toMap()) }
            done()
        }
    }
    fun reviewSpeakers(record: EchoRecord, review: EchoSpeakerReview, done: () -> Unit = {}) {
        launch("speakers") { client ->
            try {
                val row = client.reviewEchoSpeakers(record.id, review)
                ensureCurrentAccount()
                bodyCache[row.id] = row
                mutable.update { it.copy(selectedRecord = if (it.selectedRecord?.id == row.id) row else it.selectedRecord, records = bodyCache.toMap()) }
                refreshMemories(); refreshBriefs(); done()
            } catch (failure: Exception) {
                ensureCurrentAccount()
                openRecord(record.id)
                throw failure
            }
        }
    }
    fun deleteRecord(id: String, done: () -> Unit) { launch("record") { it.deleteEchoRecord(id); ensureCurrentAccount(); bodyCache.remove(id); mutable.update { it.copy(selectedRecord = it.selectedRecord?.takeUnless { record -> record.id == id }) }; refreshEcho(); refreshBriefs(); done() } }
    /** [reconcilePending] asks the server to check each pending connection (a write); a notice-driven read must not. */
    fun refreshConnectors(reconcilePending: Boolean = true) = loadConnectorShelf(reconcilePending)
    internal fun refreshConnection(toolkit: String) = loadConnectorShelf(reconcilePending = false, requested = toolkit)

    private fun loadConnectorShelf(reconcilePending: Boolean, requested: String? = null) { launch("connectors", replacePrevious = true) { client ->
        val shelf = try { client.connectors() } catch (refusal: ApiException) {
            if (listRefused(refusal)) {
                ensureCurrentAccount()
                mutable.update { it.withoutConnectorShelf() }
                keepSpaceTools { tools, dataKey -> tools.withConnectors(dataKey, null) }
            }
            throw refusal
        }
        ensureCurrentAccount()
        showConnectorShelf(shelf)
        val permissions = state.value.groupPermissions
        val checks = shelf.connectors.filter {
            !it.isCustom && permissions.managesItem(it.author) && (it.toolkit == requested || reconcilePending && it.status == "pending")
        }
        checks.forEach {
            try { client.refreshConnector(it.toolkit) }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (failure: Exception) { if (it.toolkit == requested) throw failure }
        }
        if (checks.isNotEmpty()) {
            val current = client.connectors()
            ensureCurrentAccount()
            showConnectorShelf(current)
        }
    } }
    private fun showConnectorShelf(shelf: ConnectorShelf) {
        mutable.update { it.withConnectorShelf(shelf) }
        keepSpaceTools { tools, dataKey -> tools.withConnectors(dataKey, shelf) }
    }
    private fun keepTools(accountId: String, change: (KeptAccountTools) -> KeptAccountTools) {
        viewModelScope.launch { runCatching { app.settings.updateKeptTools(accountId, change) } }
    }
    /** Keeps what the open space just confirmed; call it after [AccountOperation.ensureCurrentAccount]. */
    private fun keepSpaceTools(change: (KeptAccountTools, String) -> KeptAccountTools) {
        val account = state.value.account ?: return
        keepTools(account.id) { change(it, account.dataKey) }
    }
    fun connect(toolkit: String, ownerId: String? = null, browse: (String) -> Unit) {
        if ("connectorsSave" in mutable.value.busy) return
        launch("connectorsSave") { client ->
            val result = (ownerId?.let(client::forOwner) ?: client).connectConnector(toolkit)
            ensureCurrentAccount()
            browse(result.redirectURL)
            if (ownerId == null || mutable.value.activeFamily?.ownerId == ownerId) refreshConnectors()
        }
    }
    internal suspend fun groupConnectors(groupId: String): List<Connector>? {
        val account = auth.state.value.account ?: return null
        val client = api?.forOwner(groupId) ?: return null
        val shelf = try { client.connectors() }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { return null }
        return shelf.connectors.takeIf { auth.state.value.account?.requestScope == account.requestScope }
    }
    internal suspend fun refreshGroupConnector(groupId: String, toolkit: String): List<Connector>? {
        val account = auth.state.value.account ?: return null
        val client = api?.forOwner(groupId) ?: return null
        try { client.refreshConnector(toolkit) }
        catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { }
        if (auth.state.value.account?.requestScope != account.requestScope) return null
        return groupConnectors(groupId)
    }
    fun disconnect(toolkit: String) {
        val shown = state.value
        val connector = shown.connectors.firstOrNull { it.toolkit == toolkit } ?: return
        if (!shown.groupPermissions.managesItem(connector.author) || "connectorsSave" in shown.busy) return
        launch("connectorsSave") { it.disconnectConnector(toolkit); ensureCurrentAccount(); refreshConnectors() }
    }
    fun saveCustomConnector(id: String, draft: CustomConnectorDraft, browse: (String) -> Unit) {
        customConnectorCommand(id) { client ->
            val staged = client.saveCustomConnector(id, draft)
            ensureCurrentAccount()
            val result = client.controlCustomConnector(id, draft.authType == "oauth", requireNotNull(staged.revision))
            ensureCurrentAccount()
            result.redirectURL?.let { browse(it) }
        }
    }
    fun testCustomConnector(connector: Connector) {
        val id = connector.id ?: return
        customConnectorCommand(id) { it.controlCustomConnector(id, false, requireNotNull(connector.revision)) }
    }
    fun deleteCustomConnector(connector: Connector, done: () -> Unit) {
        val id = connector.id ?: return
        customConnectorCommand(id) { client ->
            client.deleteCustomConnector(id, requireNotNull(connector.revision))
            ensureCurrentAccount(); done()
        }
    }
    private fun customConnectorCommand(@Suppress("UNUSED_PARAMETER") id: String, action: suspend AccountOperation.(ImpoClient) -> Unit) {
        launch("connectorsSave") { client ->
            try { action(client) }
            finally {
                // Commands can commit before their response is lost. Always recover the current revision.
                ensureCurrentAccount()
                try {
                    val shelf = client.connectors()
                    ensureCurrentAccount()
                    showConnectorShelf(shelf)
                } catch (cancelled: CancellationException) { throw cancelled }
                catch (_: Exception) { /* Keep the original command failure. The user can refresh. */ }
            }
        }
    }
    fun saveProfile(value: UserSettings) {
        saveProfile(value) {}
    }
    fun saveProfile(value: UserSettings, onSaved: () -> Unit) {
        val profile = profileSession ?: return
        val contextScope = state.value.account?.contextScope ?: return
        val baseline = state.value.profile
        accountScope.launch {
            val saved = profile.save(value, baseline)
            currentCoroutineContext().ensureActive()
            if (profile !== profileSession || auth.state.value.account?.contextScope != contextScope) return@launch
            if (saved) onSaved()
        }
    }
    fun completeOnboarding(allowAI: Boolean?, done: (Boolean) -> Unit) {
        val profile = profileSession ?: return done(false)
        val contextScope = state.value.account?.contextScope ?: return done(false)
        if (state.value.account?.context != null || familyJoin.value != null) return done(false)
        accountScope.launch {
            val saved = profile.completeOnboarding(allowAI)
            currentCoroutineContext().ensureActive()
            if (profile !== profileSession || auth.state.value.account?.contextScope != contextScope) return@launch
            done(saved)
        }
    }
    /** Allow or withdraw AI processing (contracts/client-protocol.md, AI data consent); `done` gets whether the server has it. */
    fun setAiConsent(allow: Boolean, done: (Boolean) -> Unit = {}) {
        val profile = profileSession ?: return
        val contextScope = state.value.account?.contextScope ?: return
        accountScope.launch {
            // Withdrawal stops an active Rewind: nothing more may go to an AI service.
            if (!allow) ai.impo.nativebridge.NativeBridge.stopEcho(app)
            val saved = profile.setAiConsent(allow)
            currentCoroutineContext().ensureActive()
            if (profile !== profileSession || auth.state.value.account?.contextScope != contextScope) return@launch
            done(saved)
        }
    }
    /** Allow on the Photo Recap prompt (contracts/client-protocol.md, Photo Recap consent); [done] says whether the server has it. */
    fun setPhotoConsent(allow: Boolean, done: (Boolean) -> Unit = {}) {
        val profile = profileSession ?: return done(false)
        val contextScope = state.value.account?.contextScope ?: return done(false)
        accountScope.launch {
            val saved = profile.setPhotoConsent(allow)
            currentCoroutineContext().ensureActive()
            if (profile !== profileSession || auth.state.value.account?.contextScope != contextScope) return@launch
            done(saved)
        }
    }
    fun setSpeechInput(value: String, done: (String?) -> Unit = {}) {
        val profile = profileSession ?: return done(SPEECH_INPUT_SAVE_FAILED)
        val contextScope = state.value.account?.contextScope ?: return done(SPEECH_INPUT_SAVE_FAILED)
        accountScope.launch {
            val saved = profile.setSpeechInput(value)
            currentCoroutineContext().ensureActive()
            if (profile !== profileSession || auth.state.value.account?.contextScope != contextScope) return@launch
            done(saved)
        }
    }
    fun setRewindAudio(value: String, done: (String?) -> Unit = {}) {
        val profile = profileSession ?: return done(REWIND_AUDIO_SAVE_FAILED)
        val contextScope = state.value.account?.contextScope ?: return done(REWIND_AUDIO_SAVE_FAILED)
        accountScope.launch {
            val saved = profile.setRewindAudio(value)
            currentCoroutineContext().ensureActive()
            if (profile !== profileSession || auth.state.value.account?.contextScope != contextScope) return@launch
            done(saved)
        }
    }
    internal fun mayEditAgent(scope: String?): Boolean =
        state.value.mayEditAgent(scope) && auth.state.value.account?.contextScope == scope

    fun saveRegion(scope: String?, update: ProfileUpdate) {
        if (!mayEditAgent(scope)) return
        val profile = profileSession ?: return
        accountScope.launch { profile.saveRegion(update) }
    }
    fun saveCustomInstructions(scope: String?, value: String, onSaved: () -> Unit) {
        if (!mayEditAgent(scope)) return
        val profile = profileSession ?: return
        val contextScope = state.value.account?.contextScope ?: return
        accountScope.launch {
            val saved = profile.saveRegion(ai.impo.client.ProfileUpdate(customInstructions = value.trim()))
            currentCoroutineContext().ensureActive()
            if (saved && profile === profileSession && auth.state.value.account?.contextScope == contextScope) onSaved()
        }
    }
    /** Saves the links to the account, which starts research when they changed (contracts/client-protocol.md). */
    fun saveLinks(links: ProfileLinks, finishOnboarding: Boolean = false, name: String? = null, onSaved: () -> Unit = {}) {
        val profile = profileSession ?: return
        val contextScope = state.value.account?.contextScope ?: return
        accountScope.launch {
            val saved = profile.saveLinks(links, finishOnboarding, name)
            currentCoroutineContext().ensureActive()
            if (profile !== profileSession || auth.state.value.account?.contextScope != contextScope) return@launch
            if (saved) { onSaved(); if (links.isEmpty) mutable.update { it.copy(profileResearch = null) } else refreshProfileResearch() }
        }
    }
    /** The city on the account; null removes it. */
    fun saveLocation(location: BriefLocation?, onSaved: () -> Unit = {}) {
        val profile = profileSession ?: return
        val contextScope = state.value.account?.contextScope ?: return
        accountScope.launch {
            val saved = profile.saveLocation(location)
            currentCoroutineContext().ensureActive()
            if (saved && profile === profileSession && auth.state.value.account?.contextScope == contextScope) onSaved()
        }
    }
    private var cityReadAt = 0L
    fun refreshDeviceCity() {
        val current = mutable.value
        val account = current.account ?: return
        if (account.context != null || !current.profileRead || !current.profile.onboarded) return
        val kept = current.profile.location
        if (kept?.source == "manual" || !ai.impo.nativebridge.RecordingLocation.hasPermission(app)) return
        val now = System.currentTimeMillis()
        if (now - cityReadAt < 60_000) return
        val captured = ai.impo.client.familyInstant(kept?.capturedAt)
        if (kept != null && captured != null && java.time.Duration.between(captured, java.time.Instant.now()) < java.time.Duration.ofHours(12)) return
        cityReadAt = now
        val scope = account.contextScope
        accountScope.launch {
            val city = try { ai.impo.nativebridge.BriefCityReader.read(app) }
                catch (cancelled: CancellationException) { throw cancelled } catch (_: Exception) { return@launch }
            val latest = mutable.value
            if (latest.account?.contextScope == scope && latest.account?.context == null && latest.profile.location?.source != "manual") saveLocation(city.copy(source = "device"))
        }
    }
    /** Not now on the one-time links prompt, or the onboarding links step skipped. */
    fun skipLinksPrompt(finishOnboarding: Boolean = false) {
        val profile = profileSession ?: return
        accountScope.launch { profile.skipLinksPrompt(finishOnboarding) }
    }
    fun refreshModels() {
        if (ai.impo.chineseInterface()) {
            modelCatalogFlow.value = ModelCatalogState()
            return
        }
        val client = api ?: return
        if (modelCatalogFlow.value.busy) return
        val generation = accountGeneration
        val scope = auth.state.value.account?.requestScope
        val read = modelsRead()
        modelCatalogFlow.update { it.copy(busy = true, error = null) }
        accountScope.launch {
            val result = try { Result.success(client.models()) } catch (e: CancellationException) { throw e } catch (e: Exception) { Result.failure(e) }
            if (generation != accountGeneration) return@launch
            if (read != modelsRead() || ai.impo.chineseInterface()) {
                modelCatalogFlow.value = ModelCatalogState()
                if (!ai.impo.chineseInterface()) refreshModels()
                return@launch
            }
            if (result.isSuccess) accountReadDone(scope, read)
            modelCatalogFlow.update { current -> result.fold({ ModelCatalogState(it) }, { current.copy(busy = false, error = appString(R.string.app_state_couldnt_load_models_please_try)) }) }
        }
    }
    fun selectPowerModel(model: String?, adminChoice: Boolean = false) {
        if (ai.impo.chineseInterface()) return
        val profile = profileSession ?: return
        val models = modelCatalogFlow.value.models ?: return
        if (adminChoice && (!models.admin || state.value.activeFamily != null)) return
        if (model != null && (if (adminChoice) models.catalog else models.power).none { it.id == model }) return
        accountScope.launch { profile.saveModel(model, activatePower = adminChoice) }
    }
    fun refreshProfileResearch() { launch("profileResearch", replacePrevious = true) { client ->
        val research = client.personal().profileResearch(); ensureCurrentAccount()
        mutable.update { it.copy(profileResearch = research) }
    } }
    /** Looks the user up again with the links they have now; `profileResearch` notices follow the run. */
    fun requestProfileResearch() { launch("profileResearch", replacePrevious = true) { client ->
        val research = client.personal().requestProfileResearch(); ensureCurrentAccount()
        mutable.update { it.copy(profileResearch = research) }
    } }
    fun openPlan() { val session = proSession ?: return; accountScope.launch { webPlan?.open() }; accountScope.launch { session.open() } }
    fun restorePurchases() {
        val session = proSession ?: return
        val web = webPlan?.takeIf { it.state.value.available }
        accountScope.launch { session.refresh(explicit = web == null) }
        if (web != null) accountScope.launch { web.restore() }
    }
    fun purchasePro(activity: Activity, open: (String) -> Unit, opened: () -> Unit = {}) {
        val session = proSession ?: return
        val store = playStore ?: return
        val web = webPlan
        accountScope.launch {
            if (web?.subscribe { url -> open(url); opened() } == true) return@launch
            session.purchase { id ->
                opened()
                try { store.launch(activity, id) } catch (failure: Exception) { purchaseEndings.tryEmit(Unit); throw failure }
            }
        }
    }
    fun manageWebPlan(open: (String) -> Unit) { val web = webPlan ?: return; accountScope.launch { web.manage(open) } }
    private suspend fun keepRestoring(profile: AccountProfileSession) {
        var attempt = 0
        while (profileSession === profile) {
            profile.state.first { it.offline && !it.busy && !it.reading }
            val signingIn = auth.state.value.restoring
            withTimeoutOrNull(syncReconnectDelayMillis(attempt++)) {
                merge(network.returns, foregroundReturns, auth.state.filter { signingIn && !it.restoring }.map { }).first()
            }
            if (profileSession !== profile) return
            if (profile.state.value.offline) try { profile.restore() } catch (cancelled: CancellationException) { throw cancelled } catch (_: Exception) { }
            if (!profile.state.value.offline) attempt = 0
        }
    }
    private fun deliverQueuedChat() {
        val chat = mutable.value.chat ?: return
        if (foreground) launch("chat", clearErrorOnStart = false) { chat.deliverQueued() }
    }
    private suspend fun resumeAttachmentSends() {
        val login = auth.state.value
        val account = login.account ?: return
        if (!foreground || login.restoring || login.refused || networkAvailable.value == false) return
        val pending = withContext(Dispatchers.IO) { outbox.waitingUploads(account.attachmentOrigin()) }
        for (entry in pending) {
            if (auth.state.value.account?.requestScope != account.requestScope) return
            val owner = entry.uploads?.ownerId
            if (entry.accountId != familyDataKey(account.id, owner)) continue
            try { resumeAttachmentSend(account, owner, entry) }
            catch (_: CancellationException) { currentCoroutineContext().ensureActive() }
            catch (_: Exception) { }
        }
    }

    private suspend fun resumeAttachmentSend(account: Account, owner: String?, entry: OutboxEntry) {
        val shown = mutable.value
        val active = shown.account ?: return
        if (active.requestScope != account.requestScope || !shown.groupAllowsSend(entry.taskId != null, owner)) return
        if (active.dataKey == entry.accountId &&
            active.contextScope == auth.state.value.account?.contextScope) {
            val creator = taskCreator
            if (entry.taskId == TASK_CREATION_LANE && creator != null) {
                try { if (creator.resumeUploads(entry.clientMessageId) != null) refreshTasks() }
                finally { updatePendingTaskIfCurrent(creator) }
                return
            }
            val conversation = if (entry.taskId == null) shown.chat else shown.taskSession?.takeIf { it.taskId == entry.taskId }
            if (conversation != null) {
                conversation.resumeUploads(entry.clientMessageId)
                return
            }
        }
        val client = ApiTransport.client(account.baseUrl, auth.outgoingAttachmentTokens(account, entry.accountId), owner = owner, localMainChat = ::storeShowsPreviews)
        try {
            val uploader = attachmentUploader(client, account, task = entry.taskId != null)
            if (entry.taskId == TASK_CREATION_LANE) {
                DurableTaskCreator(client, entry.accountId, outbox, attachmentUploader = uploader, releaseUploads = attachmentStorage::release)
                    .resumeUploads(entry.clientMessageId)
            } else {
                val conversation = ConversationSession(client, entry.accountId, entry.taskId, outbox, viewModelScope,
                    deviceId = { devices.deviceIdFor(account.id) }, attachmentUploader = uploader, releaseUploads = attachmentStorage::release,
                    voices = voiceRecordings, unsavedVoices = unsavedVoices)
                try { conversation.resumeUploads(entry.clientMessageId) }
                finally { conversation.close() }
            }
        } finally { client.cancelInFlight() }
    }
    private fun signInRestored() {
        app.push.configurationChanged()
        if (mutable.value.account?.requestScope != auth.state.value.account?.requestScope) return
        if (foreground) restartBrokenStreams()
        deliverQueuedChat()
    }
    fun retrySignIn() = auth.retrySignIn()
    fun retryProfile() = restoreProfile(changed = true)
    private fun restoreProfile(changed: Boolean) {
        val profile = profileSession ?: return
        val gate = refreshGate
        if (!gate.begin("profile", changed)) return
        val job = accountScope.launch { do { profile.restore() } while (gate.end("profile")) }
        job.invokeOnCompletion { gate.release("profile") }
        refreshJobs["profile"] = job
        job.invokeOnCompletion { if (refreshJobs["profile"] === job) refreshJobs.remove("profile") }
    }
    /** Feedback belongs to the account that started the request. */
    suspend fun messageFeedback(messageId: String): MessageFeedback? {
        val account = auth.state.value.account ?: throw AccountChangedException()
        val client = api ?: throw AccountChangedException()
        val result = client.messageFeedback(messageId)
        if (auth.state.value.account?.contextScope != account.contextScope) throw AccountChangedException()
        return result.feedback
    }
    suspend fun submitMessageFeedback(messageId: String, rating: String, requestId: String): MessageFeedback {
        val account = auth.state.value.account ?: throw AccountChangedException()
        val client = api ?: throw AccountChangedException()
        val result = client.submitMessageFeedback(messageId, rating, requestId)
        if (auth.state.value.account?.contextScope != account.contextScope) throw AccountChangedException()
        return result.feedback ?: throw ProtocolException("Feedback receipt is missing")
    }
    /** A new conversation from a Main Chat reply (`contracts/branches.md`); returns its task ID. */
    suspend fun branchMessage(messageId: String, requestId: String): String {
        val account = auth.state.value.account ?: throw AccountChangedException()
        val client = api ?: throw AccountChangedException()
        if (!state.value.groupWorkAccess.allowsWork || state.value.account?.contextScope != account.contextScope) throw AccountChangedException()
        val taskId = client.branchMessage(messageId, requestId)
        if (auth.state.value.account?.contextScope != account.contextScope || !state.value.groupWorkAccess.allowsWork) throw AccountChangedException()
        return taskId
    }
    /** A public link to a reply (`contracts/shares.md`). */
    suspend fun shareReply(messageId: String): ai.impo.client.ShareLink = withShareClient { it.shareReply(messageId) }
    /** A public link to a Rewind Note; the Note id is its session id. */
    suspend fun shareRewind(noteId: String): ai.impo.client.ShareLink = withShareClient { it.shareRewind(noteId) }
    /** A public link to a Today post. */
    suspend fun sharePost(briefId: String): ai.impo.client.ShareLink = withShareClient { it.sharePost(briefId) }
    internal suspend fun captureDay(date: String): List<Brief> = withShareClient { client ->
        val rows = mutableListOf<Brief>()
        var next: String? = null
        do {
            val page = client.briefs(limit = 30, cursor = next, date = date)
            rows += page.briefs.filter { it.visibleContent != null }
            next = page.nextCursor
        } while (next != null)
        rows
    }
    /** The account's links for Settings → Shared links, newest first. */
    suspend fun settingsMemoryTotal(): Int = withShareClient { it.memorySummary().total }
    suspend fun settingsUsage(): ai.impo.client.Usage = withShareClient { it.usage() }
    suspend fun settingsAccountUsage(): ai.impo.client.Usage = withShareClient { it.personal().usage() }
    suspend fun groupUsage(ownerId: String): ai.impo.client.Usage {
        val started = Instant.now()
        val read = withShareClient { it.forOwner(ownerId).usage() }
        auth.state.value.account?.takeIf { it.context?.ownerId.equals(ownerId, ignoreCase = true) }?.let { openGroupUsage.take(read, started, it.contextScope) }
        return read
    }
    suspend fun groupBoosts(ownerId: String): ai.impo.client.FamilyBoosts = withShareClient { it.forOwner(ownerId).familyBoosts() }
    suspend fun myBoosts(): ai.impo.client.MyBoosts = withShareClient { it.myBoosts() }
    suspend fun boostGroup(ownerId: String, seen: ai.impo.client.ExpectedBoosts?): ai.impo.client.FamilyBoosts {
        val boosts = withShareClient { it.forOwner(ownerId).boostFamily(seen) }
        boostChanged()
        return boosts
    }
    suspend fun moveBoost(ownerId: String, boostId: String): ai.impo.client.FamilyBoosts {
        val boosts = withShareClient { it.forOwner(ownerId).moveBoost(boostId) }
        boostChanged()
        return boosts
    }
    suspend fun stopBoost(boostId: String): ai.impo.client.MyBoosts {
        val mine = withShareClient { it.stopBoost(boostId) }
        boostChanged()
        return mine
    }
    internal fun boostChanged() {
        refreshContexts()
        if (mutable.value.familyVisible) { refreshFamily(); retryProfile() }
    }
    internal fun groupChatShown(shown: Boolean) {
        groupChatShown = shown
        if (shown) readGroupUsage(ifStale = true)
    }
    private fun readGroupUsage(ifStale: Boolean = false) {
        val account = auth.state.value.account ?: return
        val owner = account.context?.ownerId ?: return
        val scope = account.contextScope
        if (ifStale && (groupUsageReading == scope || openGroupUsage.state.value.freshIn(scope, Instant.now()))) return
        groupUsageReading = scope
        accountScope.launch {
            try { groupUsage(owner) }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { }
            finally { if (groupUsageReading == scope) groupUsageReading = null }
            val shown = openGroupUsage.state.value
            if (shown.drawn) shown.noteIn(scope, Instant.now())?.let { readNoteBoosts(it, owner) }
        }
    }
    private fun questionAccepted(account: Account, question: ai.impo.client.AcceptedQuestion) {
        val group = account.context
        val spent = question.spentUsage?.takeIf { it.applies(group != null) }
        val shownFor = spent?.let { UsageNoteSeen.shownFor(app, account.id, group?.ownerId ?: "personal") }
        if (openGroupUsage.asked(question.submissionId, spent, shownFor, account.contextScope) && group != null) readGroupUsage()
    }
    internal fun usageNoteDrawn(note: UsageNote) {
        val account = auth.state.value.account ?: return
        val owner = account.context?.ownerId
        if (openGroupUsage.state.value.noteIn(account.contextScope, Instant.now()) != note || !openGroupUsage.drawn(note)) return
        UsageNoteSeen.keep(app, account.id, owner ?: "personal", note.spent.resetsAt)
        if (owner != null) accountScope.launch { readNoteBoosts(note, owner) }
    }
    private suspend fun readNoteBoosts(note: UsageNote, owner: String) {
        val read = try { groupBoosts(owner).mine } catch (cancelled: CancellationException) { throw cancelled } catch (_: Exception) { null }
        openGroupUsage.boosts(read, note)
    }
    internal suspend fun personalLinks(): ProfileLinks = withShareClient { it.personal().profile().links ?: ProfileLinks() }
    internal suspend fun savePersonalLinks(links: ProfileLinks): ProfileLinks {
        val saved = withShareClient { it.personal().updateProfile(ai.impo.client.ProfileUpdate(links = links, linksPrompted = true)).links ?: links }
        if (saved.isEmpty) mutable.update { it.copy(profileResearch = null) } else refreshProfileResearch()
        return saved
    }
    suspend fun shareLinks(): List<ai.impo.client.ShareLink> = withShareClient { it.shares() }
    suspend fun stopSharing(id: String) = withShareClient { it.stopSharing(id) }
    /** Runs one share call for the signed-in account; an account switch meanwhile drops the result. */
    suspend fun replyMap(messageId: String, places: List<String>, dark: Boolean) = withShareClient { it.replyMap(messageId, places, dark) }
    private suspend fun <T> withShareClient(call: suspend (ai.impo.client.ImpoClient) -> T): T {
        val account = auth.state.value.account ?: throw AccountChangedException()
        val client = api ?: throw AccountChangedException()
        val result = call(client)
        if (auth.state.value.account?.contextScope != account.contextScope) throw AccountChangedException()
        return result
    }
    /** A playable address for a reply read aloud; the link itself carries the credential. */
    suspend fun messageSpeechUrl(messageId: String): String {
        val account = auth.state.value.account ?: throw AccountChangedException()
        val client = api ?: throw AccountChangedException()
        val url = client.speechUrl(client.messageSpeech(messageId))
        if (auth.state.value.account?.contextScope != account.contextScope) throw AccountChangedException()
        return url
    }

    /** Downloads a reply's file into the current account's cache; throws if the account changes. */
    suspend fun downloadFile(file: DeliveredFile): File {
        val access = deliveredAccess(file.fileId)
        val client = api ?: throw AccountChangedException()
        val stored = fileWork.value("file|${access.key}|${file.fileId}|${file.localName}|${file.sizeBytes}") { client.downloadFile(file, access.folder) }
        access.check(stored)
        DownloadedFiles.markUsed(stored)
        return stored
    }

    private class DeliveredAccess(val folder: File, val key: String, val requireCurrent: () -> Unit, val check: suspend (File?) -> Unit)

    private fun deliveredAccess(fileId: String): DeliveredAccess {
        val account = auth.state.value.account ?: throw AccountChangedException()
        val engine = messageSync
        val scopeOwner = account.context?.ownerId?.lowercase().orEmpty()
        val epoch = engine?.fileEpoch(scopeOwner)
        val requireCurrent: () -> Unit = {
            if (auth.state.value.account?.contextScope != account.contextScope) throw AccountChangedException()
            if (engine != null && engine.fileEpoch(scopeOwner) != epoch) throw CancellationException("The file left with its message")
        }
        return DeliveredAccess(downloads.folder(account), "${account.contextScope}|$epoch", requireCurrent) { stored ->
            if (auth.state.value.account?.contextScope != account.contextScope) {
                withContext(Dispatchers.IO) { stored?.delete() }
                throw AccountChangedException()
            }
            if (engine != null && (engine.fileEpoch(scopeOwner) != epoch || !withContext(Dispatchers.IO) { engine.permitsDeliveredFile(scopeOwner, fileId) })) {
                withContext(Dispatchers.IO) { stored?.delete() }
                throw CancellationException("The file left with its message")
            }
        }
    }

    suspend fun reportContent(ownerId: String?, reason: ContentReportReason, note: String, messageId: String?): ContentReportReceipt {
        val client = api ?: throw AccountChangedException()
        return (if (ownerId == null) client.personal() else client.forOwner(ownerId)).report(reason, note, messageId)
    }

    internal suspend fun storageUse(): StorageUse {
        val places = LocalStorage.places(app)
        return withContext(Dispatchers.IO) { LocalStorage.measure(places) }
    }

    suspend fun clearDownloadedFiles() {
        FaceCache.clear(app)
        FamilyPlaces.clearThumbnails()
        withContext(Dispatchers.IO) { LocalStorage.clearCache(app.cacheDir) }
    }

    suspend fun resetChatStorage() {
        val chat = mutable.value.chat
        var aside: File? = null
        val discard: suspend () -> Unit = { aside = conversationCache.discard() }
        if (chat == null) discard() else chat.startOver(discard)
        aside?.let { folder -> viewModelScope.launch(Dispatchers.IO + NonCancellable) { folder.deleteRecursively() } }
        openMessageSync(auth.state.value.account?.takeIf { it.requestScope == accountStreamLogin }, reset = true)
    }

    fun signOut() { launch("account") {
        NativeBridge.stopEchoAndWait(app)
        val leavingAccount = auth.state.value.account
        val leaving = leavingAccount?.id
        val leavingLists = auth.state.value.account?.let { SpaceListKey.accountTag(it.baseUrl, it.id) }
        val leavingPhotos = auth.state.value.account?.let { photoScope(it.baseUrl, it.development, it.id) }
        if (signOutReachesServer(auth.state.value.refused, networkAvailable.value)) withTimeoutOrNull(SIGN_OUT_SERVER_WAIT_MILLIS) {
            // The photo index leaves this phone with the sign-in, so what it contributed to the profile is withdrawn while
            // the account can still be reached (contracts/photo-life.md, Incremental rules).
            photoLife?.withdrawBeforeRemoval()
        }
        val pushRegistration = app.push.registrationForSignOut()
        withContext(NonCancellable) {
            auth.signOut(pushRegistration)
            leavingAccount?.let { ChatDrafts(app).removeAccount(it.baseUrl, it.id) }
            homeWordsFlow.value = null
            circleCreation.value = null
            newCircleFlow.value = null
            VoiceStandby.closeShared()
            // Photo Recap's index, models and device credential go with the sign-in (contracts/photo-intelligence.md).
            leavingPhotos?.let { scope -> viewModelScope.launch(NonCancellable) { runCatching { photos?.remove(scope) } } }
            // Chosen photos waiting to be shared with a Family go with the sign-in too; the photos stay on the phone.
            leavingPhotos?.let { scope -> runCatching { FamilyLibrarySharer.forget(app, scope) } }
            // Signing out drops the account's looks (contracts/family-everyday.md, The switch's look).
            refusedFamiliesFlow.value = emptySet()
            messageSyncJob?.cancel(); messageSyncJob = null; messageSync?.close(); messageSync = null; messageSyncFlow.value = MessageSyncState()
            viewModelScope.launch(Dispatchers.IO + NonCancellable) { runCatching { messageSyncFiles.clear() } }
            leaving?.let { id -> ai.impo.RewindShortcut.publish(app, recording = false, available = false); keptSpaces.remove(id); keptInviteCodes.forget(id); inviteTextNotes.forget(id); keptKnownPeople.forget(id); knownPeopleFlow.value = null; shownProfiles.clear(); spaceLists.clear(); FaceCache.clear(app); viewModelScope.launch(NonCancellable) { runCatching { downloads.clear() }; runCatching { app.settings.saveKeptSpaces(id, null) }; runCatching { app.settings.updateKeptTools(id, null) }; leavingLists?.let { runCatching { spaceLists.removeAccount(it) } } } }
        }
    } }
    suspend fun prepareAccountDeletion(): AccountDeletionChallenge {
        val captured = auth.state.value.account ?: throw AccountChangedException()
        val challenge = (api ?: throw AccountChangedException()).prepareAccountDeletion()
        if (auth.state.value.account?.contextScope != captured.contextScope) throw AccountChangedException()
        return challenge
    }
    suspend fun deleteAccount(challenge: AccountDeletionChallenge, confirmation: String) {
        val captured = auth.state.value.account ?: throw AccountChangedException()
        val client = api ?: throw AccountChangedException()
        app.settings.savePendingDeletion(PendingAccountDeletion(captured.id, captured.baseUrl, captured.development, challenge))
        val receipt = try { client.deleteAccount(challenge, confirmation) }
        catch (failure: Exception) {
            val recovered = runCatching { ApiTransport.client(captured.baseUrl, StaticTokenProvider(challenge.token)).accountDeletionStatus(challenge.challengeId) }.getOrNull()
            if (recovered == null) {
                if (failure is ApiException && failure.statusCode in setOf(400, 403, 409)) app.settings.savePendingDeletion(null)
                throw failure
            }
            recovered
        }
        withContext(NonCancellable) {
            val saved = SavedAccountDeletion(captured.id, captured.baseUrl, captured.development, receipt)
            app.settings.saveDeletion(saved)
            deletionCleanupError.value = null
            deletionNotices.confirmed(saved, auth.state.value.account?.id)
            if (auth.state.value.account?.requestScope == captured.requestScope) {
                mutable.value.chat?.close(); mutable.value.taskSession?.close(); devices.stop()
                messageSyncJob?.cancel(); messageSyncJob = null; messageSync?.close(); messageSync = null
                api?.cancelInFlight(); app.clearRewindAuthorization(); app.push.configure(null)
            }
            auth.finishAccountDeletion(captured)
            finishLocalDeletion(saved)
        }
    }
    private suspend fun finishLocalDeletion(saved: SavedAccountDeletion) = deletionCleanupLock.withLock {
        if (app.settings.deletionReceipt()?.receipt?.requestId != saved.receipt.requestId) return@withLock
        if (!saved.localCleanupPending) {
            app.settings.finishDeletionCleanup(saved.receipt.requestId)
            return@withLock
        }
        try {
            withContext(Dispatchers.Main.immediate) { photos?.remove(photoScope(saved.baseUrl, saved.development, saved.accountId)) }
            FamilyLibrarySharer.forget(app, photoScope(saved.baseUrl, saved.development, saved.accountId))
            NativeBridge.deleteAccountData(app, saved.accountId)
            val belongs = { key: String -> key == saved.accountId || key.startsWith(familyDataKey(saved.accountId, "")) }
            outbox.deleteAccounts(belongs)
            unsavedVoices.clear(belongs)
            val origin = SpaceListKey.accountTag(saved.baseUrl, saved.accountId)
            shareLock.withLock { withContext(Dispatchers.IO) { shareInbox.clearAccount(origin) } }
            withContext(Dispatchers.IO) { attachmentStorage.clearAccount(origin) }
            recoveryCommands.deleteAccount(saved.accountId)
            conversationCache.deleteAccount(saved.accountId)
            ChatDrafts(app).removeAccount(saved.baseUrl, saved.accountId)
            starredGroups.removeAccount(SpaceListKey.accountTag(saved.baseUrl, saved.accountId))
            spaceLists.removeAccount(SpaceListKey.accountTag(saved.baseUrl, saved.accountId))
            driveWriting.removeAccount(SpaceListKey.accountTag(saved.baseUrl, saved.accountId))
            downloads.removeAccount(SpaceListKey.accountTag(saved.baseUrl, saved.accountId))
            withContext(Dispatchers.IO) {
                agentPhotos.remove(photoScope(saved.baseUrl, saved.development, saved.accountId))
                messageSyncFiles.remove(SpaceListKey.accountTag(saved.baseUrl, saved.accountId))
            }
            app.settings.finishDeletionCleanup(saved.receipt.requestId)
            if (deletionReceipt.value?.receipt?.requestId == saved.receipt.requestId) deletionCleanupError.value = null
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            if (deletionReceipt.value?.receipt?.requestId == saved.receipt.requestId) deletionCleanupError.value = appString(R.string.app_state_your_account_is_closed_some)
        }
    }
    suspend fun checkAccountDeletion(requestId: String): String {
        val saved = deletionReceipt.value?.takeIf { it.receipt.requestId == requestId } ?: throw AccountChangedException()
        finishLocalDeletion(saved)
        val client = ApiTransport.client(saved.baseUrl, StaticTokenProvider(requireNotNull(saved.receipt.receiptToken)))
        return client.accountDeletionStatus(saved.receipt.requestId).status
    }
    fun openNotificationBrief(id: String) {
        launch("briefs") { client ->
            val brief = client.brief(id); ensureCurrentAccount()
            // A list requested before this answer (the startup refresh) keeps the post.
            openedBrief = ++briefRequests to brief
            mutable.update { it.copy(briefs = listOf(brief).keepingNewerItems(it.briefs) + it.briefs.filter { old -> old.id != id }) }
            refreshReadState()
        }
    }
    override fun onCleared() { network.close(); clipboard.removePrimaryClipChangedListener(ownCopy); playStore?.close(); devices.stop(); mutable.value.chat?.close(); mutable.value.taskSession?.close(); accountJob.cancel(); api?.cancelInFlight(); super.onCleared() }
}

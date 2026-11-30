package ai.impo.data

import android.app.Application
import android.app.Activity
import com.nomoat.voiceinput.VoiceStandby
import ai.impo.billing.*
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import ai.impo.ImpoApplication
import ai.impo.photoScope
import ai.impo.photoAccount
import ai.impo.client.*
import ai.impo.nativebridge.NativeBridge
import ai.impo.nativebridge.DeviceCoordinator
import ai.impo.nativebridge.DeviceDataAdapter
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import java.io.File
import java.time.Instant
import java.time.ZoneId

data class AppState(
    val billing: ProBillingState = ProBillingState(),
    val account: Account? = null, val profile: UserSettings = UserSettings(), val profileLoaded: Boolean = false,
    val chat: ConversationSession? = null, val taskSession: ConversationSession? = null,
    val deviceRecoveries: DeviceRecoveryState = DeviceRecoveryState(),
    val tasks: List<TaskSummary> = emptyList(), val briefs: List<Brief> = emptyList(), val briefCursor: String? = null,
    /** The day the Today list on screen is filtered to; null shows every day. */
    val briefDate: String? = null,
    val tasksLoaded: Boolean = false,
    val briefSettings: BriefSettings? = null, val memories: List<Memory> = emptyList(),
    val memorySummary: MemorySummary = MemorySummary(0, emptyMap()), val memoryCursor: String? = null,
    val memoryCategory: String? = null, val connectors: List<Connector> = emptyList(),
    /** How many connections need reconnecting, as the server counts them. */
    val connectorsExpired: Int = 0,
    val customConnectorsAvailable: Boolean = false,
    val connectorCatalogUnavailable: Boolean = false,
    val timeline: EchoTimeline? = null, val records: Map<String, EchoRecord> = emptyMap(),
    val recordErrors: Set<String> = emptySet(), val selectedRecord: EchoRecord? = null,
    val selectedEchoNote: EchoNote? = null,
    val localEchoSessions: List<EchoSession> = emptyList(), val echoSessions: List<EchoSession> = emptyList(), val echoSessionCursor: String? = null, val echoSessionsLoaded: Boolean = false,
    val selectedEchoSession: EchoSession? = null, val echoQuestions: List<TaskSummary> = emptyList(),
    val pendingEchoQuestion: MessageCommand? = null, val echoSpeakerNames: List<EchoSpeakerName> = emptyList(),
    val gadgets: List<Gadget> = emptyList(), val gadgetsLoaded: Boolean = false,
    /** Invites to use someone else's gadget (contracts/gadget-sharing.md); read when Gadgets opens. */
    val gadgetInvites: List<GadgetInvite> = emptyList(),
    /** Members and pending invites of the owner's gadgets, by pairing; read when a gadget's page opens. */
    val gadgetMembers: Map<String, List<GadgetMember>> = emptyMap(),
    val browserEnabled: Boolean = false,
    /** Saved logins (contracts/vault.md); never holds a password. */
    val vaultEnabled: Boolean = false, val vaultLogins: List<VaultLogin> = emptyList(), val vaultLoaded: Boolean = false,
    val source: BriefSource? = null, val busy: Set<String> = emptySet(), val errors: Map<String, String> = emptyMap(),
    val pendingTask: String? = null,
    val taskOutgoing: OutboxEntry? = null,
    val echoOutgoing: OutboxEntry? = null,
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
    /** The person's photo life as the server holds it (contracts/photo-life.md); null until it was read. Indexing is on iPhone only. */
    val photoLife: PhotoLife? = null,
    /** The contexts this person can switch to (contracts/family.md); only Personal until read. */
    val contexts: List<OwnerContext> = emptyList(),
    val contextsRead: Boolean = false,
    val profileRead: Boolean = false,
    /** The person's Family, null when they have none; [familyLoaded] once the server answered. */
    val family: Family? = null, val familyLoaded: Boolean = false,
    /** `GET /family` `canCreate`: offered "Create a Family"; true for a super admin also while in Families. */
    val familyCanCreate: Boolean = false,
    val familyCreationRequiresPro: Boolean = false,
    val familyMembers: List<FamilyMember> = emptyList(), val familyMembersLoaded: Boolean = false,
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
) {
    /** The active Family, or null in Personal. */
    val activeFamily: ActiveContext? get() = account?.context
    val groupChat: Boolean get() = activeFamily != null && profile.familyChat == true
    val marks: Marks get() = sessions.marks(readState.spaces, account?.context?.ownerId)
    val badge: Int? get() = readState.badge(sessions, account?.context?.ownerId)
    val canSendMainChat: Boolean get() = chat != null && (activeFamily == null || profile.familyChat != null)
    val agentMentionName: String get() = MainChatMentions.name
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
    /** The switch in Main Chat's top bar shows (contracts/family-everyday.md): live once read, else as at the last launch. */
    val switchVisible: Boolean get() = familyVisible && (switchShown(true, activeFamily?.ownerId, family, contexts, familyInvites, familyCanCreate) || (kept.switchShown && !familyLoaded))
    /** What the switch draws: only the open space's own kept look. */
    val switchLabel: SwitchLabel get() = switchLabel(activeFamily?.ownerId, activeFamily?.name, kept)
    val switchMenu: SwitchMenu get() = switchMenu(familyOnly, activeFamily?.ownerId, activeFamily?.name, contexts, family, familyMembers, familyInvites, familyCanCreate,
        readState.menuSpaces(sessions, account?.context?.ownerId))
    val familySettingsShown: Boolean get() = familySettingsShown(activeFamily?.ownerId, contexts.ifEmpty { kept.contexts }, family)
    /** The Family's name for the line under page titles (contracts/family-everyday.md); null in Personal. */
    val spaceName: String? get() = activeFamily?.let { it.name.trim().ifEmpty { family?.name ?: FamilyText.family } }
    val shareSpaces: List<ShareSpace> get() = ShareSpaces.list(switchMenu, familyVisible)
    val shareSpacesKnown: Boolean get() = profileRead && ShareSpaces.known(contextsRead || errors[FAMILY_RESOURCE + "Contexts"] != null,
        kept.contexts.any { it.isFamily }, !profile.family)
    fun shareStep(share: SharedInput?): ShareStep? =
        share?.let { ShareSpaces.step(it.usable, it.space, shareSpaces, shareSpacesKnown, activeFamily?.ownerId, it.asking) }
}
/** A Today item waiting for its first Send; it has no task ID yet. */
data class NewTaskDraft(val text: String, val feedSource: FeedTaskSource)
/** A legacy Today prompt for Main Chat or an existing task. Never sent by itself. */
data class BriefDraft(val text: String, val taskId: String? = null)
/** The draft [composer] (`chat` or `task`) shows; a task composer only takes the draft of the task its session opened. */
internal fun briefDraftFor(draft: BriefDraft?, composer: String, sessionTaskId: String?): String? = draft?.takeIf {
    if (it.taskId == null) composer == "chat" else composer == "task" && sessionTaskId == it.taskId
}?.text
class AppViewModel(application: Application) : AndroidViewModel(application) {
    val app = application as ImpoApplication
    /** Debug builds only (MainActivity `impo.test.onboarding`): let a development account go through onboarding and the links prompt. */
    var debugOnboarding = false
    /** Debug hand checks open the real drawer through MainActivity's impo.test.sidebar extra. */
    var debugSidebar = false
    val familyHomeOnScreen = MutableStateFlow(false)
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
    private val deletion = MutableStateFlow<SavedAccountDeletion?>(null)
    val deletionReceipt = deletion.asStateFlow()
    val deletionCleanupError = MutableStateFlow<String?>(null)
    private var api: ImpoClient? = null
    val debug = app.debug
    private val modelCatalogFlow = MutableStateFlow(ModelCatalogState())
    val modelCatalog = modelCatalogFlow.asStateFlow()
    private var accountJob = SupervisorJob()
    private var accountScope = CoroutineScope(viewModelScope.coroutineContext + accountJob)
    private val outbox = FileConversationOutboxStore(File(app.filesDir, "conversation_outbox"))
    private val recoveryCommands = FileDeviceRecoveryCommandStore(File(app.filesDir, "device_recovery_commands"))
    private var recoverySession: DeviceRecoverySession? = null
    private var foreground = false
    private var foregroundRound = 0
    /** The account's one `GET /events` stream while the app is resumed (contracts/sync.md). */
    private var syncJob: Job? = null
    private var syncTracker = SyncTracker { null }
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
    /**
     * The directory name carries the stored part format; raise it when message parts change form. v2: generated UI cards became
     * widgets (contracts/generated-ui.md). Older directories are dropped, not migrated: the server has the current form.
     */
    private val conversationCache = FileConversationCacheStore(File(app.filesDir, "conversation_cache_v3"))
    private val welcomeInvites = app.getSharedPreferences("family.firstOpenInvite", android.content.Context.MODE_PRIVATE)
    private var welcomeFocused = false
    private var welcomeInviteJob: Job? = null

    /** Window focus matters: Android does not let a background window read the clipboard. */
    fun welcomeInviteFocus(focused: Boolean) {
        welcomeFocused = focused
        if (!focused || welcomeInviteJob?.isActive == true) return
        welcomeInviteJob = viewModelScope.launch {
            var action = welcomeInviteAction(welcomeFocused, welcomeInvites.getBoolean("consumed", false),
                welcomeInvites.getBoolean("referrerChecked", false), welcomeInvites.getString("referrerCode", null))
            if (action == WelcomeInviteAction.Referrer) {
                // Mark the attempt before connecting, including Play unavailable / APK installs.
                welcomeInvites.edit().putBoolean("referrerChecked", true).apply()
                val code = readInstallReferrer(app)?.let(FamilyEverydayRules::installReferrerCode)
                welcomeInvites.edit().putString("referrerCode", code).apply()
                action = welcomeInviteAction(welcomeFocused, welcomeInvites.getBoolean("consumed", false), true, code)
            }
            if (action == WelcomeInviteAction.Skip) return@launch
            welcomeInvites.edit().putBoolean("consumed", true).remove("referrerCode").apply()
            val code = when (val ready = action) {
                is WelcomeInviteAction.Open -> ready.code
                WelcomeInviteAction.Clipboard -> {
                    val board = app.getSystemService(android.content.Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
                    val text = runCatching {
                        board.primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.text?.toString()
                    }.getOrNull()
                    text?.let(FamilyEverydayRules::copiedInvite)
                }
                else -> null
            }
            if (code != null && familyJoin.value == null && auth.state.value.account == null) openInvite(code)
        }
    }

    private fun stopWelcomeInvite() {
        welcomeInvites.edit().putBoolean("consumed", true).remove("referrerCode").apply()
    }

    /** Joining with an invite code, over whatever the app shows; it outlives the sign-in it may need. */
    val familyJoin = MutableStateFlow<FamilyJoinFlow?>(null)
    fun startFamilyJoin(code: String? = null) { stopWelcomeInvite(); if (familyJoin.value == null) familyJoin.value = FamilyJoinFlow(this, code) }
    fun endFamilyJoin(flow: FamilyJoinFlow) { if (familyJoin.value === flow) { familyJoin.value = null; flow.close() } }
    /**
     * Opens the join screen for the code of an invite link and checks it at once, so a signed-in person sees who
     * invited them and joins with one tap (contracts/family-everyday.md, Invite links). A join already on screen
     * or waiting for sign-in keeps its own code.
     */
    fun openInvite(code: String) {
        stopWelcomeInvite()
        // A newer link replaces a join on screen, unless that one is joining now.
        familyJoin.value?.let { if (it.state.value.joining) return }
        val flow = FamilyJoinFlow(this, code)
        familyJoin.value = flow
        flow.check()
    }
    /** Signed in as the account the app shows, with its profile read: a join can redeem its code now. */
    internal val joinSignedIn: Boolean get() = state.value.account != null && api != null && state.value.profileReady
    /**
     * Records the AI choice asked on the invite, redeems the code, reads the profile (now `family: true`) and the
     * Family, then opens it. A retry after a lost answer returns the same Family.
     */
    internal suspend fun redeemFamilyCode(code: String, allowAI: Boolean): Family {
        val client = api?.personal() ?: throw AccountChangedException()
        val account = state.value.account ?: throw AccountChangedException()
        if (allowAI && state.value.profile.aiConsent != true) {
            profileSession ?: throw AccountChangedException()
            val saved = kotlinx.coroutines.suspendCancellableCoroutine { done -> setAiConsent(true) { done.resumeWith(Result.success(it)) } }
            if (!saved) throw IllegalStateException("Couldn't record your choice. Check your connection and try again.")
        }
        val family = client.redeemInviteCode(code)
        if (state.value.account?.contextScope != account.contextScope) throw AccountChangedException()
        updateKept { it.withFamily(family.id, family.name) }
        mutable.update { it.copy(family = family, familyLoaded = true) }
        retryProfile(); refreshContexts(); refreshFamily()
        switchContext(OwnerContext(family.id, "family", family.name, family.role))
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
        updateKept { it.withSwitchShown(switchShown(shown.profile.family, shown.activeFamily?.ownerId, shown.family, shown.contexts, shown.familyInvites, shown.familyCanCreate)) }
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
    private val readCursors = ReadCursorDebounce(viewModelScope, known = { mutable.value.sessions.cursor(it) }, write = ::writeSessionRead)
    private val presence = PresenceReporter(viewModelScope) { report ->
        val client = api ?: return@PresenceReporter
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
    private val busyOperations = mutableMapOf<String, MutableSet<Long>>()
    private val latestOperations = mutableMapOf<String, Long>()
    private val refreshJobs = mutableMapOf<String, Job>()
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
                deviceId = { devices.deviceIdFor(signedIn.dataKey) }, cacheStore = conversationCache)
        }
        photoChatFlow.value = session
        session?.setForeground(foreground)
        accountScope.launch { session?.refresh() }
    }
    fun sendPhotoChatCaptured(text: String, captured: () -> Unit) { val chat = photoChatFlow.value ?: return; launch("photoChat") { chat.send(text, captured = captured) } }
    fun sendPhotoChat(text: String) { val chat = photoChatFlow.value ?: return; launch("photoChat") { chat.send(text) } }
    fun retryPhotoChat() { val chat = photoChatFlow.value ?: return; launch("photoChat") { chat.retryPending() } }
    fun reloadPhotoChat() { val chat = photoChatFlow.value ?: return; launch("photoChat") { chat.refresh() } }
    fun cancelPhotoChat() { val chat = photoChatFlow.value ?: return; launch("photoChat") { chat.cancel() } }
    fun olderPhotoChat() { val chat = photoChatFlow.value ?: return; launch("photoChat") { chat.loadOlder() } }
    suspend fun downloadPhotoChatFile(file: DeliveredFile): File {
        val session = photoChatFlow.value ?: throw AccountChangedException()
        val stored = (photoChatClient ?: api?.personal() ?: throw AccountChangedException()).downloadFile(file, deliveredDirectory())
        if (photoChatFlow.value !== session) { stored.delete(); throw AccountChangedException() }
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
    init {
        // Earlier caches hold widget tool parts and card forms that no longer render.
        viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) { listOf("conversation_cache", "conversation_cache_v2").forEach { File(app.filesDir, it).deleteRecursively() } }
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
            app.settings.pendingDeletion()?.let { intent ->
                val receipt = runCatching { ApiTransport.client(intent.baseUrl, StaticTokenProvider(intent.challenge.token)).accountDeletionStatus(intent.challenge.challengeId) }.getOrNull()
                if (receipt != null) {
                    val saved = SavedAccountDeletion(intent.accountId, intent.baseUrl, intent.development, receipt)
                    app.settings.saveDeletion(saved)
                }
            }
            app.settings.deletionReceipt()?.let { deletion.value = it; finishLocalDeletion(it) }
        }
        // A rename keeps the context scope, so the collector below never sees it. refreshContexts() writes the name
        // GET /contexts gives into the active context; the banner, account control and Settings show it from here.
        viewModelScope.launch {
            auth.state.collect { next -> mutable.update { shown -> sameContextUpdate(shown.account, next.account)?.let { shown.copy(account = it) } ?: shown } }
        }
        viewModelScope.launch {
            auth.state.distinctUntilChangedBy { it.account?.contextScope }.collect { accountState ->
                playStore?.close(); playStore = null; proSession = null
                accountGeneration++
                busyOperations.clear(); latestOperations.clear(); refreshJobs.clear()
                photoChatFlow.value?.takeIf { it !== mutable.value.chat }?.close(); photoChatFlow.value = null
                photoChatClient?.cancelInFlight(); photoChatClient = null
                mutable.value.chat?.close(); mutable.value.taskSession?.close(); api?.cancelInFlight()
                accountJob.cancel(); accountJob = SupervisorJob(viewModelScope.coroutineContext[Job])
                accountScope = CoroutineScope(viewModelScope.coroutineContext + accountJob)
                recoverySession = null; syncJob = null
                answered.clear(); leases.clear(); staleResources.clear(); loadedResources.clear()
                bodyCache.clear(); hydrating.clear(); questionCreators.clear(); activeEchoSessionId = null; taskCreator = null; profileSession = null; memoryRequest++
                readOrder = AnswerOrder(); readOne = OneReadAtATime(); serverToday = null
                readCursors.stopAll(); presence.streamClosed()
                briefFilter = null; openedBrief = null; app.push.readStateLive = false
                // Downloaded reply files belong to one account.
                withContext(Dispatchers.IO) { deliveredDirectory().deleteRecursively() }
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
                api = account?.let { ApiTransport.client(it.baseUrl, auth.tokenProvider(it), owner = it.context?.ownerId) }
                api?.askUsage = debug.enabled.value
                api?.let { client -> client.onDataVersion = { resource, version -> if (api === client) answered.merge(resource, version, ::maxOf) } }
                syncTracker = SyncTracker { account?.let { devices.deviceIdFor(it.id) } }
                modelCatalogFlow.value = ModelCatalogState()
                refreshModels()
                val chat = account?.let { ConversationSession(api!!, it.dataKey, store = outbox, scope = accountScope, deviceId = { devices.deviceIdFor(it.id) }, cacheStore = conversationCache) }
                chat?.setForeground(foreground)
                // The open space's own look and profile draw in the first frame: from memory after a switch, from this
                // device after a cold start, never the defaults or the previous space's.
                val kept = account?.let { keptSpaces.getOrPut(it.id) { runCatching { app.settings.keptSpaces(it.id) }.getOrDefault(KeptSpaces()) } } ?: KeptSpaces()
                val shownProfile = account?.let { shownProfiles[it.dataKey] ?: runCatching { ContextProfilePreferences(app.settings, it.id).read(it.dataKey).settings }.getOrNull() }
                (switchLabel(account?.context?.ownerId, account?.context?.name, kept).picture as? SwitchPicture.Faces)?.let { faces ->
                    FaceCache.loadKept(app, faces.people.mapNotNull { it.imageUrl })
                }
                // After a switch the last spaces and badge stay until the new space's read answers (contracts/read-state.md,
                // Spaces); another account, or none, starts without them.
                val samePerson = mutable.value.takeIf { account != null && it.account?.id == account.id }
                val shown = samePerson?.readState
                if (samePerson == null) presence.update(foreground, null)
                mutable.value = AppState(account = account, chat = chat, kept = kept, contexts = kept.contexts,
                    profile = shownProfile ?: UserSettings(), profileLocalLoaded = shownProfile != null,
                    profileLoaded = shownProfile != null && (shownProfile.onboarded || account.development),
                    readState = shown?.acrossSwitch() ?: ReadState(), sessions = samePerson?.sessions?.copy(sent = emptyMap()) ?: SessionReads(),
                    viewingSession = samePerson?.viewingSession)
                if (account != null) {
                    // Items of a lost Family wait for Retry or Delete. Entering that Family again resumes them, so its record ends.
                    accountScope.launch {
                        val stranded = runCatching { app.settings.updateStrandedFamilies(account.id) { list -> list.filter { it.ownerId != account.context?.ownerId } } }.getOrNull()
                        if (stranded != null && auth.state.value.account?.contextScope == account.contextScope) mutable.update { it.copy(strandedFamilies = stranded) }
                    }
                    val generation = accountGeneration
                    val profile = AccountProfileSession(account.dataKey, ContextProfilePreferences(app.settings, account.id), HttpProfileApi(api!!),
                        isCurrent = { generation == accountGeneration && auth.state.value.account?.contextScope == account.contextScope },
                        fallbackName = account.name, development = account.development,
                        device = { DeviceRegion.current(android.os.LocaleList.getDefault()[0]) })
                    profileSession = profile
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
                    val store = GooglePlayStore(app, received = { purchases ->
                        if (current()) accountScope.launch { proSession?.received(purchases) }
                    }, result = { cancelled, owned ->
                        if (current()) { proSession?.storeResult(cancelled, owned); if (owned) accountScope.launch { proSession?.refresh(explicit = true) } }
                    })
                    playStore = store
                    val billing = ProBillingSession(store, object : ProAccount {
                        override suspend fun status() = client.googleBillingStatus()
                        override suspend fun submit(token: String) = client.submitGooglePurchase(token)
                        // The purchase is the person's; a Family's profile shows the Family owner's plan, so only Personal applies it.
                        override suspend fun apply(plan: AccountPlan) { if (current() && account.context == null) profile.applyPlan(plan) }
                    }, current)
                    proSession = billing
                    accountScope.launch { billing.state.collect { value -> if (current()) mutable.update { it.copy(billing = value) } } }
                    accountScope.launch { billing.refresh() }
                    val creator = DurableTaskCreator(api!!, account.dataKey, outbox)
                    taskCreator = creator
                    accountScope.launch { creator.state.collect { entry ->
                        if (current()) mutable.update { it.copy(taskOutgoing = entry) }
                    } }
                    launch("createTask") {
                        val pending = creator.pendingCommand()?.text
                        ensureCurrentAccount()
                        mutable.update { it.copy(pendingTask = pending) }
                    }
                    accountScope.launch { profile.state.collect { saved ->
                        currentCoroutineContext().ensureActive()
                        if (generation != accountGeneration || auth.state.value.account?.contextScope != account.contextScope) return@collect
                        // Before the session read this device, its state holds defaults: the profile shown stays.
                        mutable.update { it.copy(profile = if (saved.localLoaded) saved.settings else it.profile,
                            profileLoaded = if (saved.localLoaded) saved.loaded else it.profileLoaded,
                            profileLocalLoaded = it.profileLocalLoaded || saved.localLoaded,
                            profileRead = it.profileRead || saved.answered,
                            busy = if (saved.busy) it.busy + "profile" else it.busy - "profile",
                            errors = if (saved.error == null) it.errors - "profile" else it.errors + ("profile" to saved.error)) }
                        if (!saved.localLoaded) { return@collect }
                        shownProfiles[account.dataKey] = saved.settings
                        // Personal's look is its agent; a Family's profile carries the Family agent, never Personal's look.
                        if (account.context == null && saved.loaded && (saved.settings.onboarded || !saved.busy))
                            updateKept { it.withPersonal(saved.settings.assistantName, saved.settings.avatar) }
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
                    accountScope.launch { profile.state.filter { it.loaded }.map { it.settings.family }.distinctUntilChanged().collect { allowed ->
                        if (!current()) return@collect
                        if (allowed || account.context != null) { refreshContexts(); refreshFamily(); refreshFamilyInvites() }
                    } }
                    accountScope.launch { profile.state.filter { it.localLoaded }.map { it.settings.wifiOnly to it.settings.recordingLocation }.distinctUntilChanged().collect { policy ->
                        if (generation == accountGeneration && auth.state.value.account?.contextScope == account.contextScope && NativeBridge.rewindBelongsTo(account.id)) {
                            NativeBridge.setWifiOnly(app, policy.first)
                            NativeBridge.setRecordingLocation(app, policy.second)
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
                    accountScope.launch { app.push.received.collect { if (current() && (!foreground || account.context != null)) refreshReadState() } }
                    // The stored profile and conversation show at once, also offline; the stream's first `version` event reads the rest.
                    retryProfile()
                    chat?.let { session -> launch("chat") { session.refresh() } }
                    launch("briefClient") { client -> client.registerBriefClient() }
                    startSync()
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
        if (!auth.switchContext(account, null)) return@withContext
        runCatching { app.settings.saveActiveContext(account.id, null) }
        val stranded = forgetFamilyData(account.id, family.ownerId, family.name)
        contextNoticeFlow.value = lostFamilyNotice(unavailable, hasPersonal, waitingWork = stranded)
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
            val rewinds = runCatching { NativeBridge.store(app, key).pendingBatchIds().size }.getOrDefault(0)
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
            StrandedRetry.Offline -> throw IllegalStateException("Couldn't reach Impo. Check your connection and try again.")
            StrandedRetry.StillUnavailable -> throw IllegalStateException("${stranded.name.trim().ifEmpty { "This group" }} is still not available to you.")
            is StrandedRetry.Switch -> {
                val account = mutable.value.account ?: return@launch
                if (auth.switchContext(account, decision.context)) {
                    runCatching { app.settings.saveActiveContext(account.id, decision.context) }
                    contextNoticeFlow.value = "You're back in ${decision.context.name}. Waiting items sync now."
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
            recoveryCommands.deleteAccount(key)
            val saved = app.settings.updateStrandedFamilies(account.id) { list -> list.filter { it.ownerId != stranded.ownerId } }
            mutable.update { it.copy(strandedFamilies = saved) }
        }
    } }
    fun refreshContexts() { launch(FAMILY_RESOURCE + "Contexts", replacePrevious = true) { client ->
        val contexts = client.personal().contexts(); ensureCurrentAccount()
        mutable.update { it.copy(contexts = contexts, contextsRead = true) }
        updateKept { it.withContexts(contexts) }
        // A Family renamed on another device keeps its new name in the switch.
        val account = mutable.value.account ?: return@launch
        val active = account.context ?: return@launch keepSwitchShown()
        val listed = restoredContext(active.ownerId, contexts)?.toActive()
        if (listed == null) fallBackToPersonal(account, unavailable = true)
        else if (listed != active && auth.switchContext(account, listed)) runCatching { app.settings.saveActiveContext(account.id, listed) }
    } }
    /** The open Family (in Personal: the person's first Family), and its members, which also draw the switch's faces. */
    fun refreshFamily() { launch(FAMILY_RESOURCE, replacePrevious = true) { client ->
        val status = try { client.family() } catch (error: ApiException) { if (error.statusCode == 404) { familyGateMayHaveClosed(); FamilyStatus(null, false) } else throw error }
        val family = status.family
        ensureCurrentAccount()
        mutable.update { it.copy(family = family, familyCanCreate = status.canCreate, familyCreationRequiresPro = status.creationRequiresPro, familyLoaded = true,
            familyMembers = if (family?.id == it.family?.id) it.familyMembers else emptyList(),
            familyMembersLoaded = family?.id == it.family?.id && it.familyMembersLoaded) }
        family?.let { found -> updateKept { it.withFamily(found.id, found.name) } }
        keepSwitchShown()
        if (family != null) refreshFamilyMembers()
    } }
    /**
     * 404 from a Family route means the gate may have closed (a leave, a removal, a declined invite): the profile is read
     * again, so the Family entry point, the switch and the invites go away without a reload (contracts/family.md, Sync).
     */
    private fun familyGateMayHaveClosed() = retryProfile()
    fun refreshFamilyMembers() { launch("familyMembers", replacePrevious = true) { client ->
        val family = mutable.value.family ?: return@launch
        val members = client.forOwner(family.id).familyMembers(); ensureCurrentAccount()
        if (mutable.value.family?.id != family.id) return@launch
        mutable.update { it.copy(familyMembers = members, familyMembersLoaded = true) }
        updateKept { it.withFamily(family.id, family.name, lookPeople(members)) }
    } }
    fun refreshFamilyInvites() { launch(FAMILY_INVITES_RESOURCE, replacePrevious = true) { client ->
        val invites = try { client.personal().familyInvites() } catch (error: ApiException) { if (error.statusCode == 404) { familyGateMayHaveClosed(); emptyList() } else throw error }
        ensureCurrentAccount()
        mutable.update { it.copy(familyInvites = invites) }
        keepSwitchShown()
    } }
    private fun familyAction(area: String, work: suspend AccountOperation.(ImpoClient) -> Unit) = launch(area) { client ->
        try { work(client) } catch (error: CancellationException) { throw error } catch (error: Exception) { throw IllegalStateException(familyError(error, mutable.value.personalSetUp), error) }
    }
    /** A write to the Family the page shows: it names that Family, so a super admin's write reaches the right one. */
    private fun familyWrite(area: String, work: suspend AccountOperation.(ImpoClient, Family) -> Unit) = familyAction(area) { client ->
        val family = mutable.value.family ?: throw IllegalStateException("You're not in a group.")
        work(client.forOwner(family.id), family)
    }
    /** Creating is the person's: it goes without `Impo-Owner`, also from inside a Family (a super admin's next one). */
    fun createFamily(name: String, done: (Family) -> Unit) { familyAction("familyCreate") { client ->
        val family = try { client.personal().createFamily(name) } catch (error: ApiException) {
            if (error.code != "subscription_required") throw error
            ensureCurrentAccount()
            mutable.update { it.copy(familyCreationRequiresPro = true) }
            return@familyAction
        }
        ensureCurrentAccount()
        updateKept { it.withFamily(family.id, family.name) }
        mutable.update { it.copy(familyOffer = family, family = if (it.activeFamily == null) family else it.family, familyLoaded = true) }
        refreshContexts(); refreshFamily(); done(family)
    } }
    fun renameFamily(name: String, done: () -> Unit) { familyWrite("familyRename") { client, _ ->
        val family = client.renameFamily(name); ensureCurrentAccount()
        mutable.update { it.copy(family = family) }
        updateKept { it.withFamily(family.id, family.name) }
        refreshContexts(); done()
    } }
    /** An invite that is only a code; [done] gets the code, shown once (contracts/family-everyday.md, Invite codes). */
    fun createFamilyInvite(done: (FamilyMemberWithCode) -> Unit) { familyWrite("familyInvite") { client, _ ->
        val made = client.createFamilyInvite(); ensureCurrentAccount()
        refreshFamilyMembers(); refreshFamily(); done(made)
    } }
    /** A new code for a waiting invite; the old one stops working. */
    fun newInviteCode(member: FamilyMember, done: (InviteCode) -> Unit) { familyWrite("familyMembers.${member.id}") { client, _ ->
        val code = client.newInviteCode(member.id); ensureCurrentAccount()
        refreshFamilyMembers(); done(code)
    } }
    /** Removes a member or cancels an invite; [done] runs after the server took it. */
    fun removeFamilyMember(member: FamilyMember, done: () -> Unit = {}) { familyWrite("familyMembers.${member.id}") { client, family ->
        client.removeFamilyMember(member.id); ensureCurrentAccount()
        val left = mutable.value.familyMembers.filter { row -> row.id != member.id }
        mutable.update { it.copy(familyMembers = left) }
        updateKept { it.withFamily(family.id, family.name, lookPeople(left)) }
        refreshFamily(); done()
    } }
    /** The reader's own location sharing with the open Family (contracts/family-everyday.md, Map). */
    fun setFamilyLocationSharing(sharing: Boolean) { familyWrite("familyLocationSharing") { client, family ->
        val saved = client.setFamilyLocationSharing(sharing); ensureCurrentAccount()
        mutable.update { if (it.family?.id == family.id) it.copy(family = it.family.copy(sharesLocation = saved)) else it }
    } }
    /** The reader's own photo sharing with the open Family (contracts/family-everyday.md, Shared photos); false when it failed. */
    suspend fun setFamilyPhotoSharing(range: FamilyPhotoSharing): Boolean {
        var saved = false
        familyWrite("familyPhotoSharing") { client, family ->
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
        switchContext(OwnerContext(offer.id, "family", offer.name, offer.role))
        mutable.update { it.copy(familyOffer = null) }
    }
    fun dismissFamilyOffer() = mutable.update { it.copy(familyOffer = null) }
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
        mutable.update { it.copy(family = null, familyMembers = emptyList(), familyOffer = it.familyOffer?.takeIf { offer -> offer.id != family.id }) }
        updateKept { kept -> kept.copy(families = kept.families - family.id.lowercase()) }
        if (account.context != null && account.context.ownerId.equals(family.id, ignoreCase = true)) fallBackToPersonal(account, unavailable = false)
        else {
            if (forgetFamilyData(account.id, family.id, family.name))
                contextNoticeFlow.value = lostFamilyNotice(unavailable = false, hasPersonal = mutable.value.personalSetUp, waitingWork = true)
            refreshContexts(); refreshFamily()
        }
    }
    /** Moves a Personal gadget into the Family (contracts/family.md, Gadgets); it then lists only in the Family. */
    fun moveGadgetToFamily(gadget: Gadget, done: () -> Unit) {
        val familyId = mutable.value.contexts.firstOrNull { it.isFamily }?.ownerId ?: mutable.value.family?.id ?: return
        familyAction("gadgetMove.${gadget.pairingId}") { client ->
            client.moveGadgetToFamily(gadget.pairingId, familyId); ensureCurrentAccount()
            mutable.update { it.copy(gadgets = it.gadgets.filter { row -> row.pairingId != gadget.pairingId }) }
            refreshGadgets(); done()
        }
    }
    private inner class AccountOperation(private val generation: Int, private val contextScope: String) {
        suspend fun ensureCurrentAccount() {
            currentCoroutineContext().ensureActive()
            if (generation != accountGeneration || auth.state.value.account?.contextScope != contextScope) throw AccountChangedException()
        }
    }
    private fun launch(area: String, replacePrevious: Boolean = false, clearErrorOnStart: Boolean = true, work: suspend AccountOperation.(ImpoClient) -> Unit): Job? {
        val client = api ?: return null
        val contextScope = state.value.account?.contextScope ?: return null
        val generation = accountGeneration
        val operation = ++operationSequence
        if (replacePrevious) refreshJobs.remove(area)?.cancel()
        val job = accountScope.launch operation@ {
            if (generation != accountGeneration || auth.state.value.account?.contextScope != contextScope) return@operation
            busyOperations.getOrPut(area) { mutableSetOf() }.add(operation)
            latestOperations[area] = operation
            mutable.update { it.copy(busy = it.busy + area, errors = if (clearErrorOnStart) it.errors - area else it.errors) }
            try { AccountOperation(generation, contextScope).work(client) }
            catch (e: CancellationException) { throw e }
            catch (e: Exception) {
                if (generation == accountGeneration && auth.state.value.account?.contextScope == contextScope && latestOperations[area] == operation)
                    mutable.update { it.copy(errors = it.errors + (area to (e.message ?: "Couldn't load this. Please try again."))) }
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
        if (replacePrevious) {
            refreshJobs[area] = job
            job.invokeOnCompletion { if (refreshJobs[area] === job) refreshJobs.remove(area) }
        }
        return job
    }
    fun dismissError(area: String) { mutable.update { it.copy(errors = it.errors - area) } }
    fun refreshBriefSettings() { launch("briefSettings", replacePrevious = true) { client -> val settings = client.briefSettings(); ensureCurrentAccount(); mutable.update { it.copy(briefSettings = settings) } } }
    /**
     * Resumed: open the event stream; its first `version` event reads whatever changed while Impo was away.
     * Google Play purchases are checked again because one can complete outside the app and the server only
     * learns of it (and acknowledges it) from this device. A Family's stream does not carry the other spaces'
     * unread, so there the read state is read once more (contracts/read-state.md, Spaces).
     */
    fun resumed() {
        if (!foreground && mutable.value.readStateLoaded) foregroundRound++
        foreground = true; photoChatFlow.value?.setForeground(true); mutable.value.chat?.setForeground(true); mutable.value.taskSession?.setForeground(true); accountScope.launch { proSession?.refresh() }; devices.start(); startSync()
        presence.update(true, mutable.value.viewingSession)
        if (mutable.value.account?.context != null) refreshReadState()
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
        readCursors.stopAll(); presence.update(false, null); stopSync()
    }

    // contracts/sync.md: while resumed, one stream says what changed; nothing is read on a timer.
    private val alwaysShown = setOf("profile", "readState", "today", "todaySettings", "notificationSettings", "tasks", "mainChat", "deviceInvocations", "deviceRecoveries",
        // The sidebar marks a connection that needs reconnecting, so the list is always held.
        "connectors")
    private fun startSync() {
        val client = api ?: return
        if (!foreground || syncJob?.isActive == true || state.value.account == null) return
        val generation = accountGeneration
        val tracker = syncTracker
        syncJob = accountScope.launch {
            val job = coroutineContext[Job]
            val notices = kotlinx.coroutines.channels.Channel<SyncNotice>(kotlinx.coroutines.channels.Channel.UNLIMITED)
            launch { notices.consumeAsFlow().coalesced().collect { if (generation == accountGeneration) applySync(it) } }
            val personReads = kotlinx.coroutines.channels.Channel<Unit>(kotlinx.coroutines.channels.Channel.CONFLATED)
            launch { for (read in personReads) { delay(250); if (generation == accountGeneration) refreshReadState() } }
            runSyncStream({ client.events(app.push.installationId()) }, { event ->
                    when (event) {
                        is SyncEvent.SessionChanged -> if (generation == accountGeneration) { sessionChanged(event); personReads.send(Unit) }
                        is SyncEvent.Version -> { if (generation == accountGeneration) refreshReadState(); tracker.apply(event)?.let { notices.send(it) } }
                        is SyncEvent.Changed -> tracker.apply(event)?.let { notices.send(it) }
                    }
                },
                onConnected = { connected ->
                    if (generation == accountGeneration && syncJob === job) {
                        mutable.update { it.copy(syncConnected = connected) }
                        if (connected) { presence.streamOpened(); readCursors.streamOpened() } else presence.streamClosed()
                    }
                })
        }
    }
    private fun stopSync() {
        syncJob?.cancel()
        syncJob = null
        presence.streamClosed()
        mutable.update { it.copy(syncConnected = null) }
    }
    private fun sessionChanged(event: SyncEvent.SessionChanged) {
        val seq = event.lastReadSeq ?: return
        mutable.update { it.reads(it.sessions.answered(event.sessionId, seq)) }
        publishBadge()
        app.push.clearSession(event.sessionId)
    }
    fun viewing(sessionId: String, onScreen: Boolean) {
        val next = if (onScreen) sessionId else if (mutable.value.viewingSession?.let(::sessionKey) == sessionKey(sessionId)) null else return
        mutable.update { it.copy(viewingSession = next) }
        presence.update(foreground, next)
    }
    fun sessionSeen(sessionId: String, seq: Int) { if (foreground) readCursors.seen(sessionId, seq) }
    fun sessionLeft(sessionId: String) { readCursors.stop(sessionId) }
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
        plan.refresh.forEach(::refreshResource)
    }
    private fun refreshResource(name: String) {
        loadedResources += name; staleResources -= name
        when {
            name == "profile" -> retryProfile()
            name == "profileResearch" -> if (!mutable.value.profile.links.isEmpty) refreshProfileResearch()
            name == "readState" -> refreshReadState()
            name == "today" -> refreshBriefs()
            name == "todaySettings" -> refreshBriefSettings()
            name == "notificationSettings" -> accountScope.launch { app.push.refreshSettings() }
            name == "tasks" -> refreshTasks()
            name == "mainChat" -> mutable.value.chat?.let { session ->
                if (mutable.value.groupChat) accountScope.launch { session.refreshGroupChat() }
                else launch("chat") { session.refresh() }
            }
            name.startsWith(CONVERSATION_RESOURCE) -> mutable.value.taskSession?.takeIf { it.taskId?.let(::conversationResource) == name }?.let { session -> launch("task") { session.refresh() } }
            name == "userModel" -> refreshUserModel()
            name == "photoLife" -> photoLife?.refresh() ?: refreshPhotoLife()
            name == "memories" -> refreshMemories()
            // Invites, accepts, declines, removals and leaves are `gadgets` notices too (contracts/gadget-sharing.md).
            name == "gadgets" -> { refreshGadgets(); gadgetSharingResources(leases).forEach(::refreshGadgetSharing) }
            name == GADGET_INVITES_RESOURCE || name.startsWith(GADGET_MEMBERS_RESOURCE) -> refreshGadgetSharing(name)
            name == "schedules" -> refreshSchedules()
            // Only reads: a pending connector's refresh is a write whose own notice would come back here.
            name == "connectors" -> refreshConnectors(reconcilePending = false)
            name == "rewind" -> { if ((leases["rewind"] ?: 0) > 0) refreshEchoSessions(); activeEchoSessionId?.let(::openEchoSession); refreshEcho() }
            name == "vault" -> refreshVault()
            name == "deviceInvocations" -> devices.poll()
            name == "deviceRecoveries" -> refreshDeviceRecoveries()
            name == "browser" -> browserNotices.tryEmit(Unit)
            name == FAMILY_RESOURCE -> if (mutable.value.familyVisible) { refreshFamily(); refreshContexts() }
            name == FAMILY_INVITES_RESOURCE -> if (mutable.value.familyVisible) refreshFamilyInvites()
            name == FAMILY_LOCATIONS_RESOURCE || name == FAMILY_LIBRARY_RESOURCE -> familyPlacesNotices.tryEmit(name)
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
        if (load && (resource in staleResources || resource !in loadedResources)) refreshResource(resource) else staleResources -= resource
        var released = false
        return { if (!released && generation == accountGeneration) { released = true; leases[resource] = ((leases[resource] ?: 1) - 1).coerceAtLeast(0) } }
    }
    fun refreshDeviceRecoveries() { val session = recoverySession ?: return; accountScope.launch { session.refresh() } }
    fun continueDeviceRecovery(id: String) { val session = recoverySession ?: return; accountScope.launch { session.continueReading(id) } }
    fun cancelDeviceRecovery(id: String) { val session = recoverySession ?: return; accountScope.launch { session.cancel(id) } }
    fun send(text: String, task: Boolean = false, attachmentIds: List<String> = emptyList(),
        gadgetTarget: GadgetMentionTarget? = null, toAgent: Boolean = false, groupFiles: List<DeliveredFile> = emptyList(), captured: () -> Unit = {}, captureFailed: () -> Unit = {}) {
        val state = mutable.value
        val session = (if (task) state.taskSession else state.chat) ?: return
        if (!task && !state.canSendMainChat) return
        val target = gadgetTarget.takeIf { !task && state.profile.familyChat == true }
        val groupChat = !task && state.groupChat
        val message = if (groupChat && toAgent && !MainChatMentions.mentionsAgent(text)) "@${state.agentMentionName} $text" else text
        val route = MainChatMentions.route(groupChat, message, target)
        launch(if (task) "task" else "chat") {
            var saved = false
            try { session.send(message, attachmentIds, route, target, groupFiles) { saved = true; captured() } }
            catch (error: Exception) { if (!saved) captureFailed(); throw error }
        }
    }
    suspend fun uploadAttachment(id: String, name: String, mediaType: String, bytes: ByteArray, owner: String): UploadedAttachment {
        requireVoiceOwner(owner)
        val account = auth.state.value.account ?: throw AccountChangedException()
        val client = api ?: throw AccountChangedException()
        val preview = if (!ai.impo.ui.isComposerImage(name, mediaType)) null
            else withContext(Dispatchers.Default) { ImageEncoder.preview(android.graphics.ImageDecoder.createSource(java.nio.ByteBuffer.wrap(bytes))) }
        val file = withContext(Dispatchers.IO) {
            if (preview != null) client.uploadImageAttachment(id, name, mediaType, bytes, preview) else client.uploadAttachment(id, name, mediaType, bytes)
        }
        currentCoroutineContext().ensureActive(); requireVoiceOwner(owner)
        if (client !== api) throw AccountChangedException()
        withContext(Dispatchers.IO) {
            val directory = File(deliveredDirectory(), ai.impo.data.accountScope(account.dataKey))
            runCatching { storeDeliveredFile(directory, file.deliveredFile, bytes) }
            if (preview != null) file.deliveredFile.previewFile?.let { runCatching { storeDeliveredFile(directory, it, preview.bytes) } }
        }
        return file
    }
    /** A share from another app waits here until Main Chat's composer takes it (contracts/share-to-impo.md). */
    val share = MutableStateFlow<SharedInput?>(null)
    /** The gadget a sharing alert names; Gadgets opens it once it is in the list and clears it when it closes. */
    val openGadget = MutableStateFlow<String?>(null)
    private fun requireVoiceOwner(owner: String) {
        if (state.value.account?.contextScope != owner || auth.state.value.account?.contextScope != owner)
            throw AccountChangedException()
    }
    fun retryChat(task: Boolean = false) {
        val session = (if (task) mutable.value.taskSession else mutable.value.chat) ?: return
        launch(if (task) "task" else "chat") { session.retryPending() }
    }
    /** Reads history again and follows running replies. It never resends a message. */
    fun reloadChat(task: Boolean = false) {
        val session = (if (task) mutable.value.taskSession else mutable.value.chat) ?: return
        launch(if (task) "task" else "chat") { session.refresh() }
    }
    fun cancelChat(task: Boolean = false) {
        val session = (if (task) mutable.value.taskSession else mutable.value.chat) ?: return
        launch(if (task) "task" else "chat") { session.cancel() }
    }
    fun loadOlderChat(task: Boolean = false) {
        val session = (if (task) mutable.value.taskSession else mutable.value.chat) ?: return
        launch(if (task) "task" else "chat") { session.loadOlder() }
    }
    fun refreshSchedules() { launch("schedules", replacePrevious = true) { client ->
        val rows = client.scheduledTasks(); ensureCurrentAccount(); mutable.update { it.copy(schedules = rows) }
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
        val rows = client.scheduledTasks(); ensureCurrentAccount(); mutable.update { it.copy(schedules = rows) }
        if (rows.any { it.id == id }) open(id)
    } }
    fun deleteSchedule(source: ScheduledTask, done: () -> Unit) {
        if ("scheduleSave" in state.value.busy) return
        launch("scheduleSave") { client -> client.deleteScheduledTask(source.id, source.revision); ensureCurrentAccount(); refreshSchedules(); done() }
    }
    /** The Browser entry appears only when the server enables the personal browser for this account. */
    fun refreshBrowserStatus() { launch("browserStatus", replacePrevious = true) { client -> val enabled = client.browserStatus().enabled; ensureCurrentAccount(); mutable.update { it.copy(browserEnabled = enabled) } } }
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
        val logins = client.vault().logins
        if (client !== api) throw AccountChangedException()
        return vaultLoginFor(logins, website)?.username
    }
    /** Saves a Browser card's sign-in form to the Vault; the password is never kept in [AppState]. */
    suspend fun saveSignIn(website: String, username: String, password: String) {
        val client = api ?: throw AccountChangedException()
        client.saveSignIn(website, username, password)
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
    fun refreshTasks() { launch("tasks", replacePrevious = true) { client -> val rows = client.tasks().filter { it.status != "idle" }; ensureCurrentAccount(); mutable.update { it.copy(tasks = rows, tasksLoaded = true) } } }
    fun createTask(text: String, attachmentIds: List<String> = emptyList(), feedSource: FeedTaskSource? = null, files: List<DeliveredFile> = emptyList(), captured: () -> Unit = {}, captureFailed: () -> Unit = {}, opened: (String) -> Unit) {
        val creator = taskCreator ?: return
        launch("createTask") {
            var saved = false
            try {
                val receipt = creator.create(text, attachmentIds, feedSource, files) { saved = true; captured() }
                ensureCurrentAccount()
                refreshTasks(); opened(receipt.taskId); creator.acknowledge(receipt.taskId)
            } catch (error: Exception) { if (!saved) captureFailed(); throw error }
            finally { updatePendingTaskIfCurrent(creator) }
        }
    }
    fun recoverTask(opened: (String) -> Unit) {
        val creator = taskCreator ?: return
        launch("createTask") {
            try { creator.retry()?.let { receipt -> ensureCurrentAccount(); refreshTasks(); opened(receipt.taskId); creator.acknowledge(receipt.taskId) } }
            finally { updatePendingTaskIfCurrent(creator) }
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
        val session = ConversationSession(client, account.dataKey, id, outbox, accountScope, cacheStore = conversationCache)
        session.setForeground(foreground)
        mutable.update { it.copy(taskSession = session) }
        launch("task") { session.refresh() }
    }
    /** [date] filters Today to one day (null shows every day); a refresh without it keeps the filter applied last. */
    fun refreshBriefs(more: Boolean = false, date: String? = briefFilter): Job? {
        val cursor = if (more) mutable.value.briefCursor else null
        briefFilter = date
        val request = ++briefRequests
        return launch("briefs", replacePrevious = true) { client ->
            val page = client.briefs(cursor = cursor, date = date)
            ensureCurrentAccount()
            val opened = openedBrief?.takeIf { it.first > request }?.second
            mutable.update {
                // A list read before a tick landed must not take the tick back.
                val rows = page.briefs.keepingNewerItems(it.briefs)
                it.copy(briefs = (if (more) it.briefs + rows else rows.keeping(opened)).distinctBy(Brief::id), briefCursor = page.nextCursor, briefDate = date)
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
                mutable.update { it.copy(readStateLoaded = true, readStateRound = round, readState = if (!it.readStateLoaded) server else it.readState.merged(server, it.account?.context?.ownerId))
                    .reads(it.sessions.merged(server, it.account?.context?.ownerId)) }
                publishBadge()
                if (foreground) app.push.clearStaleSessions(server.sessions)
                // From now on a badge push only triggers this read, which merges it forward. Every read counts every
                // space's sessions (`appBadge`), so this holds in a Family too.
                app.push.readStateLive = true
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
        val client = api ?: return
        val contextScope = state.value.account?.contextScope ?: return
        val generation = accountGeneration
        val before = mutable.value.sessions.entry(sessionId)
        val remaining = sessionUnreadCount(sessionMessages(sessionId), seq)
        mutable.update { it.reads(it.sessions.reading(sessionId, seq, remaining)) }
        if (mutable.value.sessions.sent[sessionKey(sessionId)] != seq) return
        publishBadge()
        app.push.clearSession(sessionId)
        accountScope.launch {
            val answer = try { client.markSessionRead(sessionId, seq) } catch (e: CancellationException) { throw e } catch (error: Exception) {
                if (generation == accountGeneration && auth.state.value.account?.contextScope == contextScope) {
                    val refused = error is ApiException && error.statusCode in 400..499 && error.statusCode != 408 && error.statusCode != 429
                    mutable.update { it.reads(if (refused) it.sessions.answered(sessionId, seq) else it.sessions.afterFailedWrite(sessionId, seq, before)) }
                    publishBadge()
                    if (refused) refreshReadState() else readCursors.failed(sessionId)
                }
                return@launch
            }
            if (generation != accountGeneration || auth.state.value.account?.contextScope != contextScope) return@launch
            mutable.update { it.copy(readState = answer.appBadge?.let { badge -> it.readState.copy(appBadge = badge) } ?: it.readState)
                .reads(it.sessions.answered(sessionId, answer.lastReadSeq)) }
            publishBadge()
        }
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
    fun briefAction(briefId: String, cardId: String, go: (String) -> Unit) { launch("briefAction") { client ->
        openBriefAction(client.briefAction(briefId, cardId), go)
    } }
    /** Discuss opens a new conversation whose draft quotes the card (contracts/brief.md, Discuss and Star). */
    fun discussBriefCard(briefId: String, cardId: String, go: (String) -> Unit) { launch("briefAction") { client ->
        openBriefAction(client.discussBriefCard(briefId, cardId), go)
    } }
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
        when (action.kind) {
            "chat_draft" -> { offerMainChatDraft(action.prompt); go("chat") }
            "task_draft" -> {
                val source = action.feedSource ?: throw ProtocolException("This suggestion has no source")
                val prompt = action.prompt ?: throw ProtocolException("This suggestion has no draft")
                mutable.update { it.copy(pendingTaskDraft = NewTaskDraft(prompt, source)) }; go("new-task")
            }
            "connect" -> go("connections/${action.target}")
            "open_resource" -> { mutable.update { it.copy(pendingBriefDraft = action.prompt?.let { prompt -> BriefDraft(prompt, action.target) }) }; go("task/${action.target}") }
            "open_rewind" -> go("echo-note/${action.target}")
            "open_feature" -> when (action.target) {
                "scheduled-tasks" -> go("scheduled-tasks")
                "echo-speakers" -> go("memories")
            }
        }
    }
    fun consumeTaskDraft() { mutable.update { it.copy(pendingTaskDraft = null) } }
    fun offerMainChatDraft(prompt: String?) { mutable.update { it.copy(pendingBriefDraft = prompt?.let(::BriefDraft)) } }
    fun consumeBriefDraft() { mutable.update { it.copy(pendingBriefDraft = null) } }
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
    fun resetBriefTopics() { launch("briefSettings") { client -> client.resetBriefTopics(); ensureCurrentAccount(); refreshBriefs() } }
    fun loadSource(briefId: String, recordId: String) {
        mutable.update { it.copy(source = null) }
        launch("source", replacePrevious = true) { client -> val source = client.briefSource(briefId, recordId); ensureCurrentAccount(); mutable.update { it.copy(source = source) } }
    }
    fun saveBriefSettings(value: BriefSettings, done: () -> Unit) { launch("briefSettings") { client -> val saved = client.updateBriefSettings(value); ensureCurrentAccount(); mutable.update { it.copy(briefSettings = saved) }; refreshBriefs(); done() } }
    fun refreshMemories(category: String? = mutable.value.memoryCategory, more: Boolean = false) {
        val request = ++memoryRequest
        val cursor = if (more) mutable.value.memoryCursor else null
        mutable.update { it.copy(memoryCategory = category) }
        launch("memories", replacePrevious = true) { client ->
            val page = client.memories(category, cursor)
            val summary = client.memorySummary()
            ensureCurrentAccount()
            if (request == memoryRequest) mutable.update { it.copy(memories = (if (more) it.memories + page.memories else page.memories).distinctBy(Memory::id), memoryCursor = page.nextCursor, memorySummary = summary) }
        }
    }
    fun refreshUserModel() { launch("userModel", replacePrevious = true) { client -> val model = client.userModel(); ensureCurrentAccount(); mutable.update { it.copy(userModel = model) } } }
    /** The stored photo profile; always the person's own, whatever context is active. */
    fun refreshPhotoLife() { launch("photoLife", replacePrevious = true) { client -> val life = client.photoLife(); ensureCurrentAccount(); mutable.update { it.copy(photoLife = life) } } }
    /** Delete profile: withdraws every source that is still open in the epoch this phone saw; a repeat changes nothing. */
    fun erasePhotoLife() { val shown = mutable.value.photoLife ?: return; launch("photoLife") { client -> val life = client.erasePhotoLife(shown); ensureCurrentAccount(); mutable.update { it.copy(photoLife = life) } } }
    /** Done or Won't happen on an open commitment; the answer is the whole model. */
    fun closeCommitment(id: String, closing: CommitmentClosing) { launch("userModel") { client -> val model = client.closeCommitment(id, closing); ensureCurrentAccount(); mutable.update { it.copy(userModel = model) } } }
    fun forgetUserModel(entity: UserModelEntity, id: String) { launch("userModel") { client -> client.forgetUserModel(entity, id); val model = client.userModel(); ensureCurrentAccount(); mutable.update { it.copy(userModel = model) } } }
    fun forgetMemory(id: String) { launch("memories") { it.deleteMemory(id); ensureCurrentAccount(); refreshMemories() } }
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
        launch(if (more) "echoSessionsMore" else "echoSessions", replacePrevious = true) { client ->
            val owner = mutable.value.account?.dataKey ?: return@launch
            val local = withContext(Dispatchers.IO) { NativeBridge.pendingRewindSessions(app, owner) }
            ensureCurrentAccount()
            mutable.update { it.copy(localEchoSessions = local) }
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
            mutable.update { it.copy(selectedEchoSession = null, selectedEchoNote = null, echoQuestions = emptyList(), pendingEchoQuestion = null, echoOutgoing = null, echoSpeakerNames = emptyList(), errors = it.errors - "echoQuestion" - "echoSpeakerSave") }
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
        mutable.update { it.copy(selectedEchoSession = null, selectedEchoNote = null, echoQuestions = emptyList(), pendingEchoQuestion = null, echoOutgoing = null, echoSpeakerNames = emptyList()) }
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
                    mutable.update { it.copy(errors = it.errors + ("echoNote" to "Name saved. Refresh the Rewind to load the updated note.")) }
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
    fun retryEchoSession(session: EchoSession) {
        launch("echoRetry") { client ->
            session.failedBatchIds.forEach { client.retryBatch(it); ensureCurrentAccount() }
            if (activeEchoSessionId == session.id) openEchoSession(session.id)
        }
    }
    private fun questionCreator(id: String): DurableTaskCreator? {
        val account = mutable.value.account ?: return null
        val client = api ?: return null
        return questionCreators.getOrPut(id) {
            DurableTaskCreator(client, account.dataKey, outbox, echoNoteId = id).also { creator ->
                accountScope.launch { creator.state.collect { entry ->
                    if (state.value.account?.contextScope == account.contextScope && activeEchoSessionId == id) mutable.update { it.copy(echoOutgoing = entry) }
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
            if (activeEchoSessionId == id) mutable.update { it.copy(echoQuestions = tasks, pendingEchoQuestion = pending, echoOutgoing = creator.state.value) }
        }
    }
    fun askEchoQuestion(id: String, text: String, attachments: List<String>, files: List<DeliveredFile> = emptyList(), captured: () -> Unit = {}, captureFailed: () -> Unit = {}, accepted: (String) -> Unit) {
        if ("echoQuestion" in mutable.value.busy) return
        val creator = questionCreator(id) ?: return
        val presentation = echoPresentation
        launch("echoQuestion") { _ ->
            var saved = false
            try {
                val receipt = if (creator.state.value?.delivery?.canRetry == true) creator.retry()!! else creator.create(text, attachments, files = files, captured = { saved = true; captured() })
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
    fun refreshGadgets() {
        if ("gadgetManagement" in state.value.busy) return
        val mutation = gadgetMutation
        launch("gadgets", replacePrevious = true, clearErrorOnStart = false) { client ->
            val rows = client.gadgets(); ensureCurrentAccount()
            // A list started before an edit must not restore an old name or removed pairing.
            if (mutation == gadgetMutation) mutable.update { it.copy(gadgets = rows, gadgetsLoaded = true, errors = it.errors - "gadgets") }
        }
    }
    /** The composer's Live tile: read the gadgets fresh, then start, pick or explain (docs/composer.md). */
    fun chooseLive(done: (LiveChoice) -> Unit) {
        if ("liveChoice" in state.value.busy) return
        val mutation = gadgetMutation
        launch("liveChoice", replacePrevious = true) { client ->
            val rows = client.gadgets(); ensureCurrentAccount()
            if (mutation == gadgetMutation) mutable.update { it.copy(gadgets = rows, gadgetsLoaded = true) }
            done(liveChoice(rows))
        }
    }
    /** A Live ticket for the gadget (contracts/client-protocol.md, Gadget Live); the Live screen owns the socket and the audio. */
    suspend fun gadgetLiveTicket(gadget: Gadget): GadgetLiveTicket {
        val client = api ?: throw AccountChangedException()
        val ticket = client.gadgetLiveTicket(gadget.pairingId)
        if (client !== api) throw AccountChangedException()
        return ticket
    }
    /** A Call ticket (contracts/client-protocol.md, Call); the Call screen owns the socket and the audio. */
    suspend fun callTicket(taskId: String? = null): ai.impo.client.CallTicket {
        val client = api ?: throw AccountChangedException()
        check(callAvailable(client.owner)) { "Calls are available in Personal." }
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
            refreshGadgets(); refreshGadgetInvites()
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
            refreshGadgetMembers(gadget.pairingId); refreshGadgets()
        }
    }
    /** The owner removes a member or cancels an invite. */
    fun removeGadgetMember(gadget: Gadget, member: GadgetMember) {
        if ("gadgetMemberRemove" in state.value.busy) return
        launch("gadgetMemberRemove") { client ->
            client.removeGadgetMember(gadget.pairingId, member.id); ensureCurrentAccount()
            mutable.update { it.copy(gadgetMembers = it.gadgetMembers + (gadget.pairingId to it.gadgetMembers[gadget.pairingId].orEmpty().filterNot { shown -> shown.id == member.id })) }
            refreshGadgetMembers(gadget.pairingId); refreshGadgets()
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
            val row = client.echoRecords(listOf(id)).firstOrNull() ?: throw IllegalStateException("That Rewind was deleted.")
            ensureCurrentAccount()
            mutable.update { it.copy(selectedRecord = row) }
        }
    }
    fun labelRecord(id: String, label: String?) { launch("record") { client -> val row = client.updateEchoLabel(id, label); ensureCurrentAccount(); bodyCache[id] = row; mutable.update { it.copy(selectedRecord = if (it.selectedRecord?.id == id) row else it.selectedRecord, records = bodyCache.toMap()) } } }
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
    fun retryTranscription(id: String) { launch("record") { it.retryBatch(id); ensureCurrentAccount(); mutable.value.selectedRecord?.let { openRecord(it.id) } } }
    /** [reconcilePending] asks the server to check each pending connection (a write); a notice-driven read must not. */
    fun refreshConnectors(reconcilePending: Boolean = true) { launch("connectors", replacePrevious = true) { client ->
        val shelf = client.connectors()
        if (reconcilePending) shelf.connectors.filter { it.status == "pending" && !it.isCustom }.forEach {
            try { client.refreshConnector(it.toolkit) }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { /* Preserve the explicit pending state and retry on resume. */ }
        }
        val current = if (reconcilePending && shelf.connectors.any { it.status == "pending" && !it.isCustom }) client.connectors() else shelf
        ensureCurrentAccount()
        mutable.update { it.copy(connectors = current.connectors, connectorsExpired = current.expired, customConnectorsAvailable = current.customAvailable, connectorCatalogUnavailable = current.catalogUnavailable) }
    } }
    fun connect(toolkit: String, browse: (String) -> Unit) { launch("connectors") { client -> val result = client.connectConnector(toolkit); ensureCurrentAccount(); browse(result.redirectURL); refreshConnectors() } }
    fun disconnect(toolkit: String) { launch("connectors") { it.disconnectConnector(toolkit); ensureCurrentAccount(); refreshConnectors() } }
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
        launch("connectors") { client ->
            try { action(client) }
            finally {
                // Commands can commit before their response is lost. Always recover the current revision.
                ensureCurrentAccount()
                try {
                    val shelf = client.connectors()
                    ensureCurrentAccount()
                    mutable.update { it.copy(connectors = shelf.connectors, connectorsExpired = shelf.expired, customConnectorsAvailable = shelf.customAvailable, connectorCatalogUnavailable = shelf.catalogUnavailable) }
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
    fun saveRegion(update: ProfileUpdate) {
        val profile = profileSession ?: return
        accountScope.launch { profile.saveRegion(update) }
    }
    fun saveCustomInstructions(value: String, onSaved: () -> Unit) {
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
    /** Not now on the one-time links prompt, or the onboarding links step skipped. */
    fun skipLinksPrompt(finishOnboarding: Boolean = false) {
        val profile = profileSession ?: return
        accountScope.launch { profile.skipLinksPrompt(finishOnboarding) }
    }
    /** Public model catalog for Power, with the full catalog exposed in the UI only in Debug mode. */
    fun refreshModels() {
        val client = api ?: return
        if (modelCatalogFlow.value.busy) return
        val generation = accountGeneration
        modelCatalogFlow.update { it.copy(busy = true, error = null) }
        accountScope.launch {
            val result = try { Result.success(client.models()) } catch (e: CancellationException) { throw e } catch (e: Exception) { Result.failure(e) }
            if (generation != accountGeneration) return@launch
            modelCatalogFlow.update { current -> result.fold({ ModelCatalogState(it) }, { current.copy(busy = false, error = "Couldn't load models. Please try again.") }) }
        }
    }
    fun selectPowerModel(model: String?, activatePower: Boolean = false) {
        val profile = profileSession ?: return
        accountScope.launch { profile.saveModel(model, activatePower) }
    }
    fun refreshProfileResearch() { launch("profileResearch", replacePrevious = true) { client ->
        val research = client.profileResearch(); ensureCurrentAccount()
        mutable.update { it.copy(profileResearch = research) }
    } }
    /** Looks the user up again with the links they have now; `profileResearch` notices follow the run. */
    fun requestProfileResearch() { launch("profileResearch", replacePrevious = true) { client ->
        val research = client.requestProfileResearch(); ensureCurrentAccount()
        mutable.update { it.copy(profileResearch = research) }
    } }
    fun openPlan() { val session = proSession ?: return; accountScope.launch { session.open() } }
    fun restorePurchases() { val session = proSession ?: return; accountScope.launch { session.refresh(explicit = true) } }
    fun purchasePro(activity: Activity) {
        val session = proSession ?: return
        val store = playStore ?: return
        accountScope.launch { session.purchase { id -> store.launch(activity, id) } }
    }
    fun retryProfile() {
        val profile = profileSession ?: return
        refreshJobs.remove("profile")?.cancel()
        val job = accountScope.launch { profile.restore() }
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
        val taskId = client.branchMessage(messageId, requestId)
        if (auth.state.value.account?.contextScope != account.contextScope) throw AccountChangedException()
        return taskId
    }
    /** A public link to a reply (`contracts/shares.md`). */
    suspend fun shareReply(messageId: String): ai.impo.client.ShareLink = withShareClient { it.shareReply(messageId) }
    /** A public link to a Rewind Note; the Note id is its session id. */
    suspend fun shareRewind(noteId: String): ai.impo.client.ShareLink = withShareClient { it.shareRewind(noteId) }
    /** A public link to a Today post. */
    suspend fun sharePost(briefId: String): ai.impo.client.ShareLink = withShareClient { it.sharePost(briefId) }
    /** The account's links for Settings → Shared links, newest first. */
    suspend fun settingsMemoryTotal(): Int = withShareClient { it.memorySummary().total }
    suspend fun settingsUsage(): ai.impo.client.Usage = withShareClient { it.usage() }
    suspend fun shareLinks(): List<ai.impo.client.ShareLink> = withShareClient { it.shares() }
    suspend fun stopSharing(id: String) = withShareClient { it.stopSharing(id) }
    /** Runs one share call for the signed-in account; an account switch meanwhile drops the result. */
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
        val account = auth.state.value.account ?: throw AccountChangedException()
        val client = api ?: throw AccountChangedException()
        val directory = File(deliveredDirectory(), ai.impo.data.accountScope(account.dataKey))
        val stored = client.downloadFile(file, directory)
        if (auth.state.value.account?.contextScope != account.contextScope) {
            withContext(Dispatchers.IO) { stored.delete() }
            throw AccountChangedException()
        }
        return stored
    }
    private fun deliveredDirectory() = File(app.cacheDir, "delivered")

    fun signOut() { launch("account") {
        NativeBridge.stopEcho(app)
        val leaving = auth.state.value.account?.id
        val leavingPhotos = auth.state.value.account?.let { photoScope(it.baseUrl, it.development, it.id) }
        try {
            app.push.revokeBeforeSignOut()
            // The photo index leaves this phone with the sign-in, so what it contributed to the profile is withdrawn while
            // the account can still be reached (contracts/photo-life.md, Incremental rules).
            photoLife?.withdrawBeforeRemoval()
            auth.signOut()
            VoiceStandby.closeShared()
            // Photo Recap's index, models and device credential go with the sign-in (contracts/photo-intelligence.md).
            leavingPhotos?.let { scope -> viewModelScope.launch(NonCancellable) { runCatching { photos?.remove(scope) } } }
            // Chosen photos waiting to be shared with a Family go with the sign-in too; the photos stay on the phone.
            leavingPhotos?.let { scope -> runCatching { FamilyLibrarySharer.forget(app, scope) } }
            // Signing out drops the account's looks (contracts/family-everyday.md, The switch's look).
            refusedFamiliesFlow.value = emptySet()
            leaving?.let { id -> keptSpaces.remove(id); shownProfiles.clear(); FaceCache.clear(app); viewModelScope.launch(NonCancellable) { runCatching { app.settings.saveKeptSpaces(id, null) } } }
        }
        catch (error: Exception) { app.push.configure(auth.state.value.account); throw error }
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
            app.settings.saveDeletion(saved); deletion.value = saved
            if (auth.state.value.account?.requestScope == captured.requestScope) {
                mutable.value.chat?.close(); mutable.value.taskSession?.close(); devices.stop()
                api?.cancelInFlight(); app.clearRewindAuthorization(); app.push.configure(null)
            }
            auth.finishAccountDeletion(captured)
            finishLocalDeletion(saved)
        }
    }
    private suspend fun finishLocalDeletion(saved: SavedAccountDeletion) {
        if (!saved.localCleanupPending) return
        try {
            withContext(Dispatchers.Main.immediate) { photos?.remove(photoScope(saved.baseUrl, saved.development, saved.accountId)) }
            FamilyLibrarySharer.forget(app, photoScope(saved.baseUrl, saved.development, saved.accountId))
            NativeBridge.deleteAccountData(app, saved.accountId)
            outbox.deleteAccount(saved.accountId)
            recoveryCommands.deleteAccount(saved.accountId)
            conversationCache.deleteAccount(saved.accountId)
            val completed = saved.copy(localCleanupPending = false)
            app.settings.saveDeletion(completed); deletion.value = completed; deletionCleanupError.value = null
        } catch (_: Exception) { deletionCleanupError.value = "Your account is closed. Some local data still needs to be removed. Reopen Impo to retry." }
    }
    suspend fun checkAccountDeletion(): String {
        val saved = deletion.value ?: throw IllegalStateException("No deletion receipt")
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
    override fun onCleared() { app.push.readStateLive = false; playStore?.close(); devices.stop(); mutable.value.chat?.close(); mutable.value.taskSession?.close(); accountJob.cancel(); api?.cancelInFlight(); super.onCleared() }
}

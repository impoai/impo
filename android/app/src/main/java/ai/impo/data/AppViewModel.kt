package ai.impo.data

import android.app.Application
import android.app.Activity
import ai.impo.billing.*
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import ai.impo.ImpoApplication
import ai.impo.client.*
import ai.impo.nativebridge.NativeBridge
import ai.impo.nativebridge.DeviceCoordinator
import ai.impo.nativebridge.DeviceDataAdapter
import ai.impo.nativebridge.RecordedVoiceClip
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import java.io.File
import java.time.Instant
import java.time.ZoneId
import java.util.Locale

data class AppState(
    val billing: ProBillingState = ProBillingState(),
    val account: Account? = null, val profile: UserSettings = UserSettings(), val profileLoaded: Boolean = false,
    val chat: ConversationSession? = null, val taskSession: ConversationSession? = null,
    val deviceRecoveries: DeviceRecoveryState = DeviceRecoveryState(),
    val tasks: List<TaskSummary> = emptyList(), val briefs: List<Brief> = emptyList(), val briefCursor: String? = null,
    val tasksLoaded: Boolean = false,
    val briefSettings: BriefSettings? = null, val memories: List<Memory> = emptyList(),
    val memorySummary: MemorySummary = MemorySummary(0, emptyMap()), val memoryCursor: String? = null,
    val memoryCategory: String? = null, val connectors: List<Connector> = emptyList(),
    val timeline: EchoTimeline? = null, val records: Map<String, EchoRecord> = emptyMap(),
    val recordErrors: Set<String> = emptySet(), val selectedRecord: EchoRecord? = null,
    val selectedEchoNote: EchoNote? = null,
    val localEchoSessions: List<EchoSession> = emptyList(), val echoSessions: List<EchoSession> = emptyList(), val echoSessionCursor: String? = null, val echoSessionsLoaded: Boolean = false,
    val selectedEchoSession: EchoSession? = null, val echoQuestions: List<TaskSummary> = emptyList(),
    val pendingEchoQuestion: MessageCommand? = null, val echoSpeakerNames: List<EchoSpeakerName> = emptyList(),
    val gadgets: List<Gadget> = emptyList(), val gadgetsLoaded: Boolean = false,
    val source: BriefSource? = null, val busy: Set<String> = emptySet(), val errors: Map<String, String> = emptyMap(),
    val pendingTask: String? = null,
    val pendingBriefDraft: String? = null,
    val schedules: List<ScheduledTask> = emptyList(), val selectedSchedule: ScheduledTask? = null,
    val scheduleRuns: List<ScheduledTaskRun> = emptyList(), val scheduleCursor: String? = null,
)
class AppViewModel(application: Application) : AndroidViewModel(application) {
    val app = application as ImpoApplication
    val auth = app.auth
    private val mutable = MutableStateFlow(AppState())
    val state = mutable.asStateFlow()
    private val deletion = MutableStateFlow<SavedAccountDeletion?>(null)
    val deletionReceipt = deletion.asStateFlow()
    val deletionCleanupError = MutableStateFlow<String?>(null)
    private var api: ImpoClient? = null
    private var accountJob = SupervisorJob()
    private var accountScope = CoroutineScope(viewModelScope.coroutineContext + accountJob)
    private val outbox = FileConversationOutboxStore(File(app.filesDir, "conversation_outbox"))
    private val recoveryCommands = FileDeviceRecoveryCommandStore(File(app.filesDir, "device_recovery_commands"))
    private var recoverySession: DeviceRecoverySession? = null
    private var recoveryRefresh: Job? = null
    private var foreground = false
    private val conversationCache = FileConversationCacheStore(File(app.filesDir, "conversation_cache"))
    private var cachedAccountId: String? = null
    private val bodyCache = LinkedHashMap<String, EchoRecord>(180, .75f, true)
    private val hydrating = mutableSetOf<String>()
    private var memoryRequest = 0
    private var gadgetMutation = 0
    private var accountGeneration = 0
    private var operationSequence = 0L
    private val busyOperations = mutableMapOf<String, MutableSet<Long>>()
    private val latestOperations = mutableMapOf<String, Long>()
    private val refreshJobs = mutableMapOf<String, Job>()
    val devices = DeviceCoordinator(app)
    val deviceAdapter = DeviceDataAdapter(app)
    private var taskCreator: DurableTaskCreator? = null
    private var echoPresentation = 0L
    private var activeEchoSessionId: String? = null
    private val questionCreators = mutableMapOf<String, DurableTaskCreator>()
    private var profileSession: AccountProfileSession? = null
    private var playStore: GooglePlayStore? = null
    private var proSession: ProBillingSession? = null
    init {
        viewModelScope.launch {
            app.settings.pendingDeletion()?.let { intent ->
                val client = ImpoClient(intent.baseUrl, StaticTokenProvider(intent.challenge.token), allowInsecureLocalhost = intent.development)
                val receipt = runCatching { client.accountDeletionStatus(intent.challenge.challengeId) }.getOrNull()
                if (receipt != null) {
                    val saved = SavedAccountDeletion(intent.accountId, intent.baseUrl, intent.development, receipt)
                    app.settings.saveDeletion(saved)
                }
            }
            app.settings.deletionReceipt()?.let { deletion.value = it; finishLocalDeletion(it) }
        }
        viewModelScope.launch {
            auth.state.distinctUntilChangedBy { it.account?.requestScope }.collect { accountState ->
                playStore?.close(); playStore = null; proSession = null
                accountGeneration++
                busyOperations.clear(); latestOperations.clear(); refreshJobs.clear()
                mutable.value.chat?.close(); mutable.value.taskSession?.close(); api?.cancelInFlight()
                accountJob.cancel(); accountJob = SupervisorJob(viewModelScope.coroutineContext[Job])
                accountScope = CoroutineScope(viewModelScope.coroutineContext + accountJob)
                recoverySession = null; recoveryRefresh = null
                bodyCache.clear(); hydrating.clear(); questionCreators.clear(); activeEchoSessionId = null; taskCreator = null; profileSession = null; memoryRequest++
                // Downloaded reply files belong to one account.
                withContext(Dispatchers.IO) { deliveredDirectory().deleteRecursively() }
                val account = accountState.account
                // Stored conversations belong to the account that left this device; a cold start keeps them.
                if (cachedAccountId != null && cachedAccountId != account?.id) runCatching { conversationCache.removeAll() }
                cachedAccountId = account?.id
                api = account?.let { ImpoClient(it.baseUrl, auth.tokenProvider(it), allowInsecureLocalhost = it.development) }
                val chat = account?.let { ConversationSession(api!!, it.id, store = outbox, scope = accountScope, deviceId = { devices.deviceIdFor(it.id) }, cacheStore = conversationCache) }
                chat?.setForeground(foreground)
                mutable.value = AppState(account = account, chat = chat)
                if (account != null) {
                    val generation = accountGeneration
                    val profile = AccountProfileSession(account.id, app.settings, HttpProfileApi(api!!),
                        isCurrent = { generation == accountGeneration && auth.state.value.account?.requestScope == account.requestScope },
                        fallbackName = account.name, development = account.development)
                    profileSession = profile
                    val client = api!!
                    val current = { generation == accountGeneration && auth.state.value.account?.requestScope == account.requestScope }
                    val recoveries = DeviceRecoverySession(HttpDeviceRecoveryApi(client), account.id, recoveryCommands, current,
                        prepareDevice = devices::prepareRecovery, accepted = { id ->
                            if (!current()) throw AccountChangedException()
                            chat?.followSubmission(id)
                        }, reloadHistory = {
                            if (!current()) throw AccountChangedException()
                            chat?.refresh()
                        })
                    recoverySession = recoveries
                    accountScope.launch { recoveries.state.collect { value -> if (current()) mutable.update { it.copy(deviceRecoveries = value) } } }
                    startRecoveryRefresh()
                    val store = GooglePlayStore(app, received = { purchases ->
                        if (current()) accountScope.launch { proSession?.received(purchases) }
                    }, result = { cancelled, owned ->
                        if (current()) { proSession?.storeResult(cancelled, owned); if (owned) accountScope.launch { proSession?.refresh(explicit = true) } }
                    })
                    playStore = store
                    val billing = ProBillingSession(store, object : ProAccount {
                        override suspend fun status() = client.googleBillingStatus()
                        override suspend fun submit(token: String) = client.submitGooglePurchase(token)
                        override suspend fun apply(plan: AccountPlan) { if (current()) profile.applyPlan(plan) }
                    }, current)
                    proSession = billing
                    accountScope.launch { billing.state.collect { value -> if (current()) mutable.update { it.copy(billing = value) } } }
                    accountScope.launch { billing.refresh() }
                    val creator = DurableTaskCreator(api!!, account.id, outbox)
                    taskCreator = creator
                    launch("createTask") {
                        val pending = creator.pendingCommand()?.text
                        ensureCurrentAccount()
                        mutable.update { it.copy(pendingTask = pending) }
                    }
                    accountScope.launch { profile.state.collect { saved ->
                        currentCoroutineContext().ensureActive()
                        if (generation != accountGeneration || auth.state.value.account?.requestScope != account.requestScope) return@collect
                        mutable.update { it.copy(profile = saved.settings, profileLoaded = saved.loaded,
                            busy = if (saved.busy) it.busy + "profile" else it.busy - "profile",
                            errors = if (saved.error == null) it.errors - "profile" else it.errors + ("profile" to saved.error)) }
                    } }
                    accountScope.launch { profile.state.filter { it.localLoaded }.map { it.settings.wifiOnly to it.settings.recordingLocation }.distinctUntilChanged().collect { policy ->
                        if (generation == accountGeneration && auth.state.value.account?.requestScope == account.requestScope && app.nativeAccount?.accountId == account.id) {
                            NativeBridge.setWifiOnly(app, policy.first)
                            NativeBridge.setRecordingLocation(app, policy.second)
                        }
                    } }
                    accountScope.launch { profile.state.filter { it.localLoaded }.map { Triple(it.settings.calendarEnabled, it.settings.healthEnabled, it.settings.contactsEnabled) }.distinctUntilChanged().collectLatest { settings ->
                        if (generation != accountGeneration || auth.state.value.account?.requestScope != account.requestScope) return@collectLatest
                        try { devices.configure(settings.first, settings.second, settings.third) }
                        catch (cancelled: CancellationException) { throw cancelled }
                        catch (_: Exception) { /* Capability registration is retried on resume. */ }
                    } }
                    retryProfile()
                    refreshAll()
                }
            }
        }
    }
    private inner class AccountOperation(private val generation: Int, private val requestScope: String) {
        suspend fun ensureCurrentAccount() {
            currentCoroutineContext().ensureActive()
            if (generation != accountGeneration || auth.state.value.account?.requestScope != requestScope) throw AccountChangedException()
        }
    }
    private fun launch(area: String, replacePrevious: Boolean = false, clearErrorOnStart: Boolean = true, work: suspend AccountOperation.(ImpoClient) -> Unit): Job? {
        val client = api ?: return null
        val requestScope = state.value.account?.requestScope ?: return null
        val generation = accountGeneration
        val operation = ++operationSequence
        if (replacePrevious) refreshJobs.remove(area)?.cancel()
        val job = accountScope.launch operation@ {
            if (generation != accountGeneration || auth.state.value.account?.requestScope != requestScope) return@operation
            busyOperations.getOrPut(area) { mutableSetOf() }.add(operation)
            latestOperations[area] = operation
            mutable.update { it.copy(busy = it.busy + area, errors = if (clearErrorOnStart) it.errors - area else it.errors) }
            try { AccountOperation(generation, requestScope).work(client) }
            catch (e: CancellationException) { throw e }
            catch (e: Exception) {
                if (generation == accountGeneration && auth.state.value.account?.requestScope == requestScope && latestOperations[area] == operation)
                    mutable.update { it.copy(errors = it.errors + (area to (e.message ?: "Couldn't load this. Please try again."))) }
            } finally {
                if (generation == accountGeneration && auth.state.value.account?.requestScope == requestScope) {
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
    fun refreshAll() {
        launch("chat") { mutable.value.chat?.refresh() }
        refreshTasks(); refreshBriefs(); refreshMemories(); refreshEcho(); refreshConnectors()
        launch("briefSettings") { client -> client.registerBriefClient(); val settings = client.briefSettings(); ensureCurrentAccount(); mutable.update { it.copy(briefSettings = settings) } }
    }
    fun resumed() { foreground = true; mutable.value.chat?.setForeground(true); mutable.value.taskSession?.setForeground(true); accountScope.launch { proSession?.refresh() }; devices.start(); startRecoveryRefresh(); launch("chat") { mutable.value.chat?.refresh() }; retryProfile(); refreshTasks(); refreshConnectors() }
    fun paused() { foreground = false; mutable.value.chat?.setForeground(false); mutable.value.taskSession?.setForeground(false); devices.stop(); recoveryRefresh?.cancel(); recoveryRefresh = null }
    private fun startRecoveryRefresh() {
        val recoveries = recoverySession ?: return
        if (!foreground || recoveryRefresh?.isActive == true) return
        recoveryRefresh = accountScope.launch {
            while (isActive) { recoveries.refresh(); delay(5000) }
        }
    }
    fun refreshDeviceRecoveries() { val session = recoverySession ?: return; accountScope.launch { session.refresh() } }
    fun continueDeviceRecovery(id: String) { val session = recoverySession ?: return; accountScope.launch { session.continueReading(id) } }
    fun cancelDeviceRecovery(id: String) { val session = recoverySession ?: return; accountScope.launch { session.cancel(id) } }
    fun send(text: String, task: Boolean = false, attachmentIds: List<String> = emptyList()) {
        val session = (if (task) mutable.value.taskSession else mutable.value.chat) ?: return
        launch(if (task) "task" else "chat") { session.send(text, attachmentIds) }
    }
    /** Once released into Chat, acceptance belongs to the account, not the visible screen. */
    suspend fun sendVoice(clip: RecordedVoiceClip, owner: String): Boolean {
        requireVoiceOwner(owner)
        val session = mutable.value.chat ?: throw AccountChangedException()
        val value = VoiceClip.fromBytes(clip.bytes(), clip.mimeType)
        return accountScope.async {
            requireVoiceOwner(owner)
            if (mutable.value.chat !== session) throw AccountChangedException()
            session.sendVoice(value)
        }.await()
    }
    /** Draft/task transcription does not accept a Chat message and follows the caller's lifecycle. */
    suspend fun transcribeVoice(clip: RecordedVoiceClip, owner: String): String {
        requireVoiceOwner(owner)
        val client = api ?: throw AccountChangedException()
        val text = client.transcribeVoice(VoiceClip.fromBytes(clip.bytes(), clip.mimeType))
        currentCoroutineContext().ensureActive()
        requireVoiceOwner(owner)
        if (client !== api) throw AccountChangedException()
        return text
    }
    suspend fun uploadAttachment(id: String, name: String, mediaType: String, bytes: ByteArray, owner: String): UploadedAttachment {
        requireVoiceOwner(owner)
        val client = api ?: throw AccountChangedException()
        val file = withContext(Dispatchers.IO) { client.uploadAttachment(id, name, mediaType, bytes) }
        currentCoroutineContext().ensureActive(); requireVoiceOwner(owner)
        if (client !== api) throw AccountChangedException()
        return file
    }
    private fun requireVoiceOwner(owner: String) {
        if (state.value.account?.requestScope != owner || auth.state.value.account?.requestScope != owner)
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
    fun deleteSchedule(source: ScheduledTask, done: () -> Unit) {
        if ("scheduleSave" in state.value.busy) return
        launch("scheduleSave") { client -> client.deleteScheduledTask(source.id, source.revision); ensureCurrentAccount(); refreshSchedules(); done() }
    }
    fun refreshTasks() { launch("tasks", replacePrevious = true) { client -> val rows = client.tasks(); ensureCurrentAccount(); mutable.update { it.copy(tasks = rows, tasksLoaded = true) } } }
    fun createTask(text: String, attachmentIds: List<String> = emptyList(), opened: (String) -> Unit) {
        val creator = taskCreator ?: return
        launch("createTask") {
            try {
                val receipt = creator.create(text, attachmentIds)
                ensureCurrentAccount()
                refreshTasks(); opened(receipt.taskId); creator.acknowledge(receipt.taskId)
            } finally { updatePendingTaskIfCurrent(creator) }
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
        val session = ConversationSession(client, account.id, id, outbox, accountScope, cacheStore = conversationCache)
        session.setForeground(foreground)
        mutable.update { it.copy(taskSession = session) }
        launch("task") { session.refresh() }
    }
    fun refreshBriefs(more: Boolean = false, date: String? = null) {
        val cursor = if (more) mutable.value.briefCursor else null
        launch("briefs", replacePrevious = true) { client ->
            val page = client.briefs(cursor = cursor, date = date)
            ensureCurrentAccount()
            mutable.update { it.copy(briefs = (if (more) it.briefs + page.briefs else page.briefs).distinctBy(Brief::id), briefCursor = page.nextCursor) }
        }
    }
    fun deleteBrief(id: String) { launch("briefs") { it.deleteBrief(id); ensureCurrentAccount(); refreshBriefs() } }
    fun briefAction(briefId: String, cardId: String, go: (String) -> Unit) { launch("briefAction") { client ->
        val action = client.briefAction(briefId, cardId); ensureCurrentAccount()
        when (action.kind) {
            "chat_draft" -> { mutable.update { it.copy(pendingBriefDraft = action.prompt) }; go("chat") }
            "connect" -> go("connections/${action.target}")
            "open_resource" -> go("task/${action.target}")
            "open_rewind" -> go("echo-note/${action.target}")
            "open_feature" -> when (action.target) {
                "scheduled-tasks" -> go("scheduled-tasks")
                "echo-speakers" -> go("memories")
            }
        }
    } }
    fun consumeBriefDraft() { mutable.update { it.copy(pendingBriefDraft = null) } }
    fun completeBriefItem(briefId: String, card: BriefCard, completed: Boolean) { launch("briefAction") { client ->
        val id = card.id ?: return@launch
        try {
            val saved = client.completeBriefItem(briefId, id, completed, card.revision); ensureCurrentAccount()
            mutable.update { state -> state.copy(briefs = state.briefs.map { brief -> brief.copy(content = brief.content?.let { content ->
                content.copy(cards = content.cards.map { parent -> parent.copy(items = parent.items.map { item ->
                    if (item.id == saved.id) item.copy(completed = saved.completed, revision = saved.revision) else item
                }) })
            }) }) }
        } catch (error: kotlinx.coroutines.CancellationException) { throw error }
        catch (error: Exception) {
            ensureCurrentAccount()
            val updated = client.brief(briefId); ensureCurrentAccount()
            mutable.update { state -> state.copy(briefs = state.briefs.map { if (it.id == briefId) updated else it }) }
            throw error
        }
    } }
    fun briefFeedback(briefId: String, cardId: String, action: String) { launch("briefAction") { client ->
        client.briefFeedback(briefId, cardId, action); ensureCurrentAccount(); refreshBriefs()
    } }
    fun resetBriefTopics() { launch("briefSettings") { client -> client.resetBriefTopics(); ensureCurrentAccount(); refreshBriefs() } }
    fun loadSource(briefId: String, recordId: String) {
        mutable.update { it.copy(source = null) }
        launch("source", replacePrevious = true) { client -> val source = client.briefSource(briefId, recordId); ensureCurrentAccount(); mutable.update { it.copy(source = source) } }
    }
    fun saveBriefSettings(value: BriefSettings, done: () -> Unit) { launch("briefSettings") { client -> val saved = client.updateBriefSettings(value); ensureCurrentAccount(); mutable.update { it.copy(briefSettings = saved) }; refreshBriefs(); done() } }
    fun defaultBriefSettings() = BriefSettings(ZoneId.systemDefault().id, Locale.getDefault().toLanguageTag(), mutable.value.profile.displayName,
        slots = listOf(BriefSlot("morning", "Morning Brief", 8, true), BriefSlot("midday", "Midday Brief", 13, false), BriefSlot("evening", "Evening Brief", 20, false)))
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
    fun forgetMemory(id: String) { launch("memories") { it.deleteMemory(id); ensureCurrentAccount(); refreshMemories() } }
    fun refreshEcho() {
        launch("echo", replacePrevious = true) { client ->
            val timeline = client.echoTimeline(ZoneId.systemDefault().id)
            ensureCurrentAccount()
            val ids = timeline.days.flatMap { it.ids }.toSet()
            bodyCache.keys.retainAll(ids)
            mutable.update { it.copy(timeline = timeline, records = bodyCache.toMap(), recordErrors = emptySet()) }
            hydrate(timeline.days.flatMap { it.ids }.take(30))
        }
    }
    fun refreshEchoSessions(more: Boolean = false) {
        if (mutable.value.busy.any { it == "echoSessions" || it == "echoSessionsMore" }) return
        val cursor = if (more) mutable.value.echoSessionCursor ?: return else null
        launch(if (more) "echoSessionsMore" else "echoSessions", replacePrevious = true) { client ->
            val owner = mutable.value.account?.id ?: return@launch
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
            mutable.update { it.copy(selectedEchoSession = null, selectedEchoNote = null, echoQuestions = emptyList(), pendingEchoQuestion = null, echoSpeakerNames = emptyList(), errors = it.errors - "echoQuestion" - "echoSpeakerSave") }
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
    fun closeEchoSession(id: String) { if (activeEchoSessionId == id) { activeEchoSessionId = null; echoPresentation++ } }
    fun searchEchoSpeakerNames(query: String) {
        launch("echoSpeakerNames", replacePrevious = true) { client ->
            delay(250)
            val names = client.echoSpeakerNames(query)
            ensureCurrentAccount(); mutable.update { it.copy(echoSpeakerNames = names) }
        }
    }
    fun nameEchoSpeaker(session: EchoSession, speaker: String, name: String?, done: () -> Unit) {
        val labels = session.speakerLabels ?: return
        refreshJobs.remove("echoNote")?.cancel()
        launch("echoSpeakerSave") { client ->
            var committed = false
            try {
                val updated = client.nameEchoSpeaker(session.id, speaker, name?.trim(), labels.revision, labels.passRevision)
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
        return questionCreators.getOrPut(id) { DurableTaskCreator(client, account.id, outbox, echoNoteId = id) }
    }
    fun refreshEchoQuestions(id: String) {
        val creator = questionCreator(id) ?: return
        launch("echoQuestions", replacePrevious = true) { client ->
            val pending = creator.pendingCommand()
            val tasks = client.tasks(echoNoteId = id)
            ensureCurrentAccount()
            if (activeEchoSessionId == id) mutable.update { it.copy(echoQuestions = tasks, pendingEchoQuestion = pending) }
        }
    }
    fun askEchoQuestion(id: String, text: String, attachments: List<String>, accepted: (String) -> Unit) {
        if ("echoQuestion" in mutable.value.busy) return
        val creator = questionCreator(id) ?: return
        val presentation = echoPresentation
        launch("echoQuestion") { _ ->
            try {
                val receipt = if (creator.pendingCommand() != null) creator.retry()!! else creator.create(text, attachments)
                ensureCurrentAccount()
                // Accepted work survives leaving the reader. Only the current reader may navigate.
                if (activeEchoSessionId == id && presentation == echoPresentation) {
                    mutable.update { it.copy(pendingEchoQuestion = null) }
                    accepted(receipt.taskId)
                }
                creator.acknowledge(receipt.taskId)
                refreshTasks()
            } finally {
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
    fun renameGadget(gadget: Gadget, name: String, done: () -> Unit) {
        if ("gadgetManagement" in state.value.busy) return
        launch("gadgetManagement") { client ->
            gadgetMutation++
            val updated = client.renameGadget(gadget.pairingId, name); ensureCurrentAccount()
            mutable.update { state -> state.copy(gadgets = state.gadgets.map { if (it.pairingId == updated.pairingId) updated else it }) }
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
                if (generation != accountGeneration) return@launch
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
    fun refreshConnectors() { launch("connectors", replacePrevious = true) { client ->
        val rows = client.connectors()
        rows.filter { it.status == "pending" }.forEach {
            try { client.refreshConnector(it.toolkit) }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { /* Preserve the explicit pending state and retry on resume. */ }
        }
        val current = if (rows.any { it.status == "pending" }) client.connectors() else rows
        ensureCurrentAccount()
        mutable.update { it.copy(connectors = current) }
    } }
    fun connect(toolkit: String, browse: (String) -> Unit) { launch("connectors") { client -> val result = client.connectConnector(toolkit); ensureCurrentAccount(); browse(result.redirectURL); refreshConnectors() } }
    fun disconnect(toolkit: String) { launch("connectors") { it.disconnectConnector(toolkit); ensureCurrentAccount(); refreshConnectors() } }
    fun saveProfile(value: UserSettings) {
        saveProfile(value) {}
    }
    fun saveProfile(value: UserSettings, onSaved: () -> Unit) {
        val profile = profileSession ?: return
        val requestScope = state.value.account?.requestScope ?: return
        val baseline = state.value.profile
        accountScope.launch {
            val saved = profile.save(value, baseline)
            currentCoroutineContext().ensureActive()
            if (profile !== profileSession || auth.state.value.account?.requestScope != requestScope) return@launch
            if (saved) onSaved()
        }
    }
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
        if (auth.state.value.account?.requestScope != account.requestScope) throw AccountChangedException()
        return result.feedback
    }
    suspend fun submitMessageFeedback(messageId: String, rating: String, requestId: String): MessageFeedback {
        val account = auth.state.value.account ?: throw AccountChangedException()
        val client = api ?: throw AccountChangedException()
        val result = client.submitMessageFeedback(messageId, rating, requestId)
        if (auth.state.value.account?.requestScope != account.requestScope) throw AccountChangedException()
        return result.feedback ?: throw ProtocolException("Feedback receipt is missing")
    }

    /** Downloads a reply's file into the current account's cache; throws if the account changes. */
    suspend fun downloadFile(file: DeliveredFile): File {
        val account = auth.state.value.account ?: throw AccountChangedException()
        val client = api ?: throw AccountChangedException()
        val directory = File(deliveredDirectory(), ai.impo.data.accountScope(account.id))
        val stored = client.downloadFile(file, directory)
        if (auth.state.value.account?.requestScope != account.requestScope) {
            withContext(Dispatchers.IO) { stored.delete() }
            throw AccountChangedException()
        }
        return stored
    }
    private fun deliveredDirectory() = File(app.cacheDir, "delivered")

    fun signOut() { launch("account") {
        NativeBridge.stopEcho(app)
        try { app.push.revokeBeforeSignOut(); auth.signOut() }
        catch (error: Exception) { app.push.configure(auth.state.value.account); throw error }
    } }
    suspend fun prepareAccountDeletion(): AccountDeletionChallenge {
        val captured = auth.state.value.account ?: throw AccountChangedException()
        val challenge = (api ?: throw AccountChangedException()).prepareAccountDeletion()
        if (auth.state.value.account?.requestScope != captured.requestScope) throw AccountChangedException()
        return challenge
    }
    suspend fun deleteAccount(challenge: AccountDeletionChallenge, confirmation: String) {
        val captured = auth.state.value.account ?: throw AccountChangedException()
        val client = api ?: throw AccountChangedException()
        app.settings.savePendingDeletion(PendingAccountDeletion(captured.id, captured.baseUrl, captured.development, challenge))
        val receipt = try { client.deleteAccount(challenge, confirmation) }
        catch (failure: Exception) {
            val recovery = ImpoClient(captured.baseUrl, StaticTokenProvider(challenge.token), allowInsecureLocalhost = captured.development)
            val recovered = runCatching { recovery.accountDeletionStatus(challenge.challengeId) }.getOrNull()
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
                client.cancelInFlight(); app.nativeAccount?.api?.cancelInFlight(); app.nativeAccount = null
                NativeBridge.accountChanged(app); app.push.configure(null)
            }
            auth.finishAccountDeletion(captured)
            finishLocalDeletion(saved)
        }
    }
    private suspend fun finishLocalDeletion(saved: SavedAccountDeletion) {
        if (!saved.localCleanupPending) return
        try {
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
        val client = ImpoClient(saved.baseUrl, StaticTokenProvider(requireNotNull(saved.receipt.receiptToken)), allowInsecureLocalhost = saved.development)
        return client.accountDeletionStatus(saved.receipt.requestId).status
    }
    fun openNotificationBrief(id: String) {
        launch("briefs") { client ->
            val brief = client.brief(id); ensureCurrentAccount()
            mutable.update { it.copy(briefs = listOf(brief) + it.briefs.filter { old -> old.id != id }) }
        }
    }
    override fun onCleared() { playStore?.close(); devices.stop(); mutable.value.chat?.close(); mutable.value.taskSession?.close(); accountJob.cancel(); api?.cancelInFlight(); super.onCleared() }
}

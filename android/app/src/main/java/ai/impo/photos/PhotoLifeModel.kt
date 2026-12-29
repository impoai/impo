package ai.impo.photos

import ai.impo.appString
import ai.impo.R
import ai.impo.client.OutgoingDelivery
import ai.impo.client.OutgoingMessage
import ai.impo.client.MessageCommand
import ai.impo.client.MessageReceipt
import ai.impo.client.ApiException
import ai.impo.client.definitiveSendRefusal
import ai.impo.client.ImpoClient
import ai.impo.client.PhotoLife
import ai.impo.client.PhotoLifeEvidence
import ai.impo.client.PhotoLifeSource
import ai.impo.client.PhotoLifeSourceResult
import ai.impo.client.PhotoLifeStatement
import ai.impo.PhotoLifeText
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.photolife.intelligence.IndexingState
import com.photolife.intelligence.LifeSummary
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File
import java.util.UUID

/**
 * What this phone remembers about its own evidence source, per account, kept with the account's photo data and removed
 * with it (contracts/photo-life.md, Incremental rules).
 */
@Serializable data class PhotoLifeLocalState(
    /** The person turned the profile on, on this phone. False the moment they turn it off, online or not. */
    val profileOn: Boolean = false,
    /** This phone's source on the server, once known: statements that cite it are judged here too. */
    val sourceId: String? = null,
    /** The epoch and the sequence this phone last knew for its source. */
    val epoch: Int = 0,
    val sequence: Int = 0,
    val uploadedRevision: String? = null,
    /** The indexed count of the last upload, for the doubling rule during a long run. */
    val uploadedIndexed: Int? = null,
    /** An open that was sent and not answered yet: its retry is the same command. */
    val openCommand: OpenCommand? = null,
    /** A withdrawal of this phone's source the server has not acknowledged yet. */
    val withdrawEpoch: Int? = null,
    /**
     * Delete profile for every device, not acknowledged yet: each source with the epoch it was seen in. Sent again as it
     * is, so it never erases what was turned on after the person asked.
     */
    val eraseEpochs: Map<String, Int>? = null,
) {
    @Serializable data class OpenCommand(val id: String, val expectedEpoch: Int)
    val hasPendingWithdrawal: Boolean get() = withdrawEpoch != null || eraseEpochs != null
}

/** The server's side of photo life, always in the person's own space; tests give a fake. */
interface PhotoLifeTransport {
    suspend fun view(): PhotoLife
    suspend fun open(deviceId: String, expectedEpoch: Int, commandId: String): PhotoLifeSourceResult
    suspend fun put(deviceId: String, evidence: PhotoLifeEvidence): PhotoLifeSourceResult
    suspend fun withdraw(deviceId: String, epoch: Int): PhotoLife
    /** Withdraws each named source that is still open in the epoch given. */
    suspend fun erase(epochs: Map<String, Int>): PhotoLife
    suspend fun requestProfile(): PhotoLife
    /** Sends a question to the person's own Main Chat with this phone attached and follows the answer. */
    fun ask(question: String, deviceId: String): Flow<PhotoLifeAnswerUpdate>
    fun ask(command: PhotoQuestionCommand): Flow<PhotoLifeAnswerUpdate> = ask(command.command.text, command.deviceId)
}

/** The answer so far, and the tool calls of its turn. */
@Serializable data class PhotoQuestionCommand(val scope: String, val command: MessageCommand, val deviceId: String,
    val delivery: OutgoingDelivery, val receipt: MessageReceipt? = null)
data class PhotoLifeAnswerUpdate(val text: String, val toolCalls: Set<String>, val toolsRunning: Boolean, val receipt: MessageReceipt? = null)

/** The real server. Every call acts in Personal, whatever context the app shows (contracts/photo-life.md). */
class LivePhotoLifeTransport(client: ImpoClient) : PhotoLifeTransport {
    private val personal = client.personal()
    override suspend fun view() = personal.photoLife()
    override suspend fun open(deviceId: String, expectedEpoch: Int, commandId: String) = personal.openPhotoLifeSource(deviceId, expectedEpoch, commandId)
    override suspend fun put(deviceId: String, evidence: PhotoLifeEvidence) = personal.putPhotoLifeEvidence(deviceId, evidence)
    override suspend fun withdraw(deviceId: String, epoch: Int) = personal.withdrawPhotoLifeSource(deviceId, epoch)
    override suspend fun erase(epochs: Map<String, Int>) = personal.erasePhotoLife(epochs)
    override suspend fun requestProfile() = personal.requestPhotoLifeProfile()
    override fun ask(question: String, deviceId: String): Flow<PhotoLifeAnswerUpdate> {
        val command = PhotoAskCommand.create(question)
        return ask(PhotoQuestionCommand("personal/photos", command, deviceId, OutgoingDelivery("personal/photos", command.clientMessageId, question)))
    }
    override fun ask(command: PhotoQuestionCommand): Flow<PhotoLifeAnswerUpdate> = kotlinx.coroutines.flow.flow {
        val receipt = command.receipt ?: personal.sendMessage(command.command, command.deviceId)
        emit(PhotoLifeAnswerUpdate("", emptySet(), false, receipt))
        personal.streamSubmission(receipt.submissionId).map { state ->
            PhotoLifeAnswerUpdate(state.text, state.tools.map { it.toolCallId }.toSet(), state.tools.any { it.output == null && it.error == null })
        }.collect { emit(it) }
    }
}

/** What the model needs from the app; tests give fakes. */
class PhotoLifeServices(
    /** Null while nobody is signed in. */
    val transport: () -> PhotoLifeTransport?,
    val deviceId: () -> String?,
    /** The person's AI consent as the app knows it; null while the account's profile was not read yet. */
    val aiConsent: () -> Boolean?,
    /** Reads again what the app does not know yet: the account's profile, and starts this phone's registration. */
    val prepare: suspend () -> Unit = {},
)

/** Why a question or the profile cannot start now, in the person's words. Nothing is refused silently. */
enum class PhotoLifeBlock(val text: String) {
    NoAccount(appString(R.string.photo_life_model_impo_isnt_connected_to_your)),
    ConsentUnknown(appString(R.string.photo_life_model_couldnt_check_your_account_yet)),
    ConsentMissing(appString(R.string.photo_life_model_allow_ai_processing_in_settings)),
    NotConnected(appString(R.string.photo_life_model_this_phone_isnt_connected_to)),
}

/**
 * The person's photo life on this phone (contracts/photo-life.md): what the index shows, the evidence it sends with AI
 * consent, and the profile the server keeps. The port of the iOS model, with the same four rules:
 * 1. **Off is off at once.** Turning the profile off, Delete profile, search off and Photos access gone change the local
 *    state in the same call: nothing more is computed for sending, an upload under way does not go out after it, and
 *    every statement that rests on a source being withdrawn leaves the screen. Only the network withdrawal waits in
 *    line, and is kept until the server took it.
 * 2. **What is shown follows this phone's evidence of now.** The evidence is computed from the index on its own lane,
 *    never behind a network call, and kept on the phone.
 * 3. **A change that may take photos away suspends first.** When the library or the access to it changed, nothing that
 *    rests on this phone's evidence is shown until the evidence was computed again under the access of now.
 * 4. **Every late answer is for one sign-in and one intent.** Each step carries the number of the sign-in it started in
 *    (`session`), and writes only while that is current and the profile is still on.
 * All of it runs on the main thread; the fields are Compose state, so a screen follows them.
 */
class PhotoLifeModel(private val index: MyPhotosIndex, private val services: PhotoLifeServices) {
    sealed class Phase { data object Idle : Phase(); data object Working : Phase(); data class Failed(val text: String) : Phase() }
    /** What waits for a connection. */
    enum class Pending(val text: String) {
        Upload(appString(R.string.photo_life_model_your_profile_updates_when_this)),
        Withdrawal(appString(R.string.photo_life_model_your_profile_is_hidden_here)),
        Consent(appString(R.string.photo_life_model_allow_ai_processing_to_update)),
    }

    /** The server's view; null until it was read once. */
    var view: PhotoLife? by mutableStateOf(null); private set
    /** The groups of the person's life in the index of now, for the screen. */
    var summary: LifeSummary? by mutableStateOf(null); private set
    /** The evidence this phone last computed: what it sends, and the photos behind each item. Kept on the phone. */
    var evidence: PhotoLifeLocalEvidence? by mutableStateOf(null); private set
    /** The library or the access to it changed and the evidence was not computed again yet (rule 3). */
    var suspended by mutableStateOf(false); private set
    var local by mutableStateOf(PhotoLifeLocalState()); private set
    var phase: Phase by mutableStateOf(Phase.Idle); private set
    var pending: Pending? by mutableStateOf(null); private set
    /** The app is reading again what a question or the profile needs; shown, so that a tap never looks ignored. */
    var checking by mutableStateOf(false); private set
    var asked: Asked? by mutableStateOf(null); private set

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var account: String? = null
    /** Goes up with every account change, also back to an account that was here before. */
    private var session = 0
    private var stateFile: File? = null
    private var evidenceFile: File? = null
    /** Network steps, one after the other. */
    private var network: Job? = null
    /** Reads of the index, one after the other; never behind the network. */
    private var reads: Job? = null
    private var retry: Job? = null
    private var asking: Job? = null
    private var questionCommand by mutableStateOf<PhotoQuestionCommand?>(null)
    private val questionFile get() = stateFile?.parentFile?.let { File(it, "impo-photo-question.json") }
    val outgoing: OutgoingMessage? get() = questionCommand?.takeIf { it.scope == account }?.let { OutgoingMessage(it.delivery, it.command.clientContext?.currentDate) }
    private fun saveQuestion(command: PhotoQuestionCommand) {
        val file = questionFile ?: error(appString(R.string.photo_life_model_this_accounts_message_storage_is))
        file.parentFile?.mkdirs()
        val temporary = File(file.parentFile, file.name + ".tmp")
        java.io.FileOutputStream(temporary).use { it.write(json.encodeToString(PhotoQuestionCommand.serializer(), command).toByteArray(Charsets.UTF_8)); it.fd.sync() }
        java.nio.file.Files.move(temporary.toPath(), file.toPath(), java.nio.file.StandardCopyOption.REPLACE_EXISTING, java.nio.file.StandardCopyOption.ATOMIC_MOVE)
        questionCommand = command
    }
    fun dismissFailedQuestion(clientId: String) {
        val command = questionCommand ?: return
        if (command.scope != account || command.command.clientMessageId != clientId ||
            command.delivery.phase != "failed" || command.receipt != null || asking?.isActive == true) return
        val file = questionFile ?: return
        if (file.exists() && !file.delete()) return
        questionCommand = null
        asked = null
    }

    fun retryAsk(): Boolean {
        val command = questionCommand?.takeIf { it.scope == account && (it.delivery.canRetry || it.receipt != null) } ?: return false
        return startQuestion(command)
    }

    /** The signed-in account's state; another account's view, evidence and photos are dropped first. */
    fun use(account: PhotoAccount?) {
        if (account?.scope == this.account) return
        this.account = account?.scope
        session += 1
        asking?.cancel()
        retry?.cancel(); retry = null
        view = null; summary = null; evidence = null; suspended = false; phase = Phase.Idle; pending = null; asked = null; checking = false
        val storage = account?.let { index.storage(it.scope) }
        stateFile = storage?.lifeFile
        evidenceFile = storage?.evidenceFile
        questionCommand = questionFile?.let { decode(it, PhotoQuestionCommand.serializer()) }?.takeIf { it.scope == this.account }?.let { it.copy(delivery = it.delivery.event("restored")) }
        questionCommand?.let { asked = Asked(it.command.text, working = false) }
        // An open whose answer never came belongs to the sign-in that sent it. Here the profile is off; when the server
        // did open the source, the next read finds it open with nothing behind it and withdraws it.
        local = (stateFile?.let { decode(it, PhotoLifeLocalState.serializer()) } ?: PhotoLifeLocalState()).copy(openCommand = null)
        // The evidence of the last time, so that what is shown at launch is judged before anything is read anew.
        if (local.profileOn) evidence = evidenceFile?.let { decode(it, PhotoLifeLocalEvidence.serializer()) }
        if (local.hasPendingWithdrawal) { pending = Pending.Withdrawal; retryWhilePending() }
    }

    private fun <T> decode(file: File, serializer: kotlinx.serialization.KSerializer<T>): T? =
        runCatching { json.decodeFromString(serializer, file.readText()) }.getOrNull()

    private fun save() {
        val file = stateFile ?: return
        writeAtomically(file, json.encodeToString(PhotoLifeLocalState.serializer(), local))
    }

    private fun keep(next: PhotoLifeLocalEvidence?) {
        evidence = next
        val file = evidenceFile ?: return
        if (next != null) writeAtomically(file, json.encodeToString(PhotoLifeLocalEvidence.serializer(), next)) else file.delete()
    }

    private fun update(change: (PhotoLifeLocalState) -> PhotoLifeLocalState) { local = change(local) }

    /** This phone's source in the server's view. */
    val source: PhotoLifeSource? get() = view?.source(services.deviceId()) ?: view?.sources?.firstOrNull { it.id == local.sourceId }
    val profileOn: Boolean get() = local.profileOn
    /** This phone's source, also before the server was reached in this run of the app. */
    private val sourceId: String? get() = source?.id ?: local.sourceId
    /** The evidence statements are judged and opened by: none while the profile is off here or suspended. */
    private val standing: PhotoLifeLocalEvidence? get() = if (local.profileOn && !suspended) evidence else null

    data class Field(val key: String, val title: String, val statements: List<PhotoLifeStatement>)
    data class Statements(val summary: PhotoLifeStatement?, val fields: List<Field>, val hidden: Int)

    /**
     * The profile as this phone may show it: the server's visible statements, less those that rest on this phone's
     * evidence when the profile is off here, suspended, or the evidence here is another version, and less those that
     * rest on any source the person asked to delete.
     */
    val statements: Statements get() {
        val profile = view?.profile ?: return Statements(null, emptyList(), 0)
        var hidden = profile.hidden
        val sourceId = sourceId; val mine = standing; val erasing = local.eraseEpochs?.keys ?: emptySet()
        fun kept(list: List<PhotoLifeStatement>) = list.filter { statement ->
            val ok = statement.evidence.none { it.source in erasing } && PhotoLifeRules.stands(statement, sourceId, mine)
            if (!ok) hidden += 1
            ok
        }
        val summary = profile.summary?.let { kept(listOf(it)).firstOrNull() }
        val fields = PhotoLifeText.fields.mapNotNull { (key, title) -> kept(profile.fields[key] ?: emptyList()).takeIf { it.isNotEmpty() }?.let { Field(key, title, it) } }
        return Statements(summary, fields, hidden)
    }

    /** The photos a statement may open here, and the text of its evidence for every reader. */
    fun photos(statement: PhotoLifeStatement): List<String> = PhotoLifeRules.photos(statement, sourceId, standing)
    fun evidenceText(statement: PhotoLifeStatement): List<String> = statement.evidence.mapNotNull { view?.evidence?.get(it.source)?.get(it.item)?.text }

    private fun alive(token: Int) = session == token

    /** What stands in the way of sending something to Impo's AI services now, or null. */
    val block: PhotoLifeBlock? get() {
        if (account == null) return PhotoLifeBlock.NoAccount
        when (services.aiConsent()) {
            null -> return PhotoLifeBlock.ConsentUnknown
            false -> return PhotoLifeBlock.ConsentMissing
            true -> {}
        }
        if (services.transport() == null) return PhotoLifeBlock.NoAccount
        return if (services.deviceId() == null) PhotoLifeBlock.NotConnected else null
    }

    /**
     * Before a question or turning the profile on: when something they need is not known here yet (the account's
     * profile after a launch without a connection, this phone's registration), reads it again and waits a moment for
     * the registration. What still stands in the way afterwards is `block`, which the caller shows.
     */
    suspend fun prepare() {
        if (block == null || checking) return
        val token = session
        checking = true
        try {
            services.prepare()
            var waited = 0L
            while (alive(token) && block == PhotoLifeBlock.NotConnected && waited < registrationWaitMillis) { delay(50); waited += 50 }
        } finally { if (alive(token)) checking = false }
    }

    /** A network step: runs after the network steps queued before it, in the sign-in it was queued in. */
    private fun online(work: suspend (Int) -> Unit) {
        if (account == null) return
        val previous = network; val token = session
        network = scope.launch { previous?.join(); if (alive(token)) work(token) }
    }

    /** A read of the index: runs after the reads queued before it and never waits for the network. */
    private fun locally(work: suspend (Int) -> Unit) {
        if (account == null) return
        val previous = reads; val token = session
        reads = scope.launch { previous?.join(); if (alive(token)) work(token) }
    }

    /** Everything queued so far is done (tests, and callers that show the result). */
    suspend fun settle() {
        // A read may queue a network step and the reverse, so wait until neither lane moved.
        while (true) {
            val before = reads to network
            before.first?.join(); before.second?.join()
            if (before.first === reads && before.second === network) return
        }
    }

    // Reading

    /**
     * Reads the server's view and brings this phone's state in line with it. What waits for the server (a withdrawal,
     * Delete profile, newer evidence) goes out in the same step: whoever reaches the server sends it.
     */
    fun refresh() = online { token -> flushWithdrawals(token); read(token); send(token) }

    /**
     * While something waits for the server, it is sent again after 2, 4, 8 … 30 s until the server took it, the person
     * signed out, or nothing waits any more: it is the person's own withdrawal or evidence, and it must not need
     * another tap to go out.
     */
    private fun retryWhilePending() {
        if (retry != null || (pending != Pending.Withdrawal && pending != Pending.Upload)) return
        val token = session
        retry = scope.launch {
            var seconds = 2L
            while (isActive) {
                delay(seconds * retryStepMillis)
                if (!alive(token) || !isActive) return@launch
                if (pending != Pending.Withdrawal && pending != Pending.Upload) break
                online { t -> flushWithdrawals(t); send(t) }
                settle()
                seconds = minOf(seconds * 2, 30)
            }
            if (alive(token)) { retry = null; retryWhilePending() }
        }
    }

    private suspend fun read(token: Int) {
        val client = services.transport() ?: return
        try {
            val next = client.view()
            if (!alive(token)) return
            view = next
            reconcile()
            if (phase is Phase.Failed) phase = Phase.Idle
        } catch (cancelled: CancellationException) { throw cancelled } catch (_: Exception) {
            if (!alive(token)) return
            if (view == null) phase = Phase.Failed(appString(R.string.photo_life_model_couldnt_load_your_profile_check))
        }
    }

    /**
     * The server is the record of the epoch. A source withdrawn elsewhere (Delete profile on another client) turns the
     * profile off here until the person turns it on again; an open source this phone knows nothing about (its data here
     * was removed) is withdrawn, because this phone no longer holds what stands behind it.
     */
    private fun reconcile() {
        val mine = view?.source(services.deviceId()) ?: return
        update { it.copy(sourceId = mine.id) }
        if (local.profileOn && (!mine.isOpen || mine.epoch != local.epoch)) {
            stopContributing(withdraw = false)
            update { it.copy(epoch = mine.epoch, sequence = maxOf(it.sequence, mine.sequence)) }
        } else if (!local.profileOn && local.openCommand == null && !local.hasPendingWithdrawal && mine.isOpen) {
            update { it.copy(epoch = mine.epoch, withdrawEpoch = mine.epoch) }
            pending = Pending.Withdrawal
            online { flushWithdrawals(it) }
        } else if (!local.profileOn && local.openCommand == null && !local.hasPendingWithdrawal) {
            update { it.copy(epoch = mine.epoch, sequence = maxOf(it.sequence, mine.sequence)) }
        }
        save()
    }

    /** The groups the screen shows, from the index of now. Works offline and with the profile off. */
    fun loadSummary() = locally { token ->
        val now = index.current
        if (!now.isEnabled || !now.state.isSearchable) { summary = null; return@locally }
        val next = runCatching { index.lifeSummary() }.getOrNull()
        if (alive(token) && next != null) summary = next
    }

    // Turning on and off

    /** The person's own action: opens a new epoch for this phone, then sends the evidence of now. A withdrawal that still waits goes out first. */
    fun turnOn() {
        // The reason is shown, never a button that does nothing; the person can try again.
        block?.let { phase = Phase.Failed(it.text); return }
        phase = Phase.Working
        online { token ->
            flushWithdrawals(token)
            if (!alive(token)) return@online
            if (local.hasPendingWithdrawal) { phase = Phase.Failed(appString(R.string.photo_life_model_this_phone_is_offline_try)); return@online }
            val client = services.transport(); val deviceId = services.deviceId()
            if (client == null || deviceId == null) { phase = Phase.Failed((block ?: PhotoLifeBlock.NotConnected).text); return@online }
            // At most two tries: the epoch may have moved since this phone last heard of it.
            repeat(2) {
                // The epoch this phone last heard of: from the server's view when it was read, or from the answer to the try before.
                val command = local.openCommand ?: PhotoLifeLocalState.OpenCommand(UUID.randomUUID().toString().lowercase(), local.epoch)
                update { it.copy(openCommand = command) }
                save()
                try {
                    val result = client.open(deviceId, command.expectedEpoch, command.id)
                    // Turned off, or another sign-in, while the open was under way: its answer opens nothing here.
                    if (!alive(token) || local.openCommand != command) return@online
                    update { it.copy(openCommand = null) }
                    result.source?.let { source -> update { it.copy(sourceId = source.id, epoch = source.epoch, sequence = maxOf(it.sequence, source.sequence)) } }
                    if (result.outcome == "opened") {
                        update { it.copy(profileOn = true, uploadedRevision = null, uploadedIndexed = null) }
                        suspended = true
                        save()
                        phase = Phase.Idle
                        if (compute(token, Change.RunEnded)) send(token)
                        read(token)
                        return@online
                    }
                    save()
                } catch (cancelled: CancellationException) { throw cancelled } catch (error: Exception) {
                    if (!alive(token)) return@online
                    // The command stays: the next try sends the same one.
                    phase = Phase.Failed(message(error)); return@online
                }
            }
            phase = Phase.Failed(appString(R.string.photo_life_model_couldnt_turn_the_profile_on))
        }
    }

    /**
     * Off at once, in this call: nothing more is sent for this phone's source, the evidence kept here is removed and every
     * statement that rests on it leaves the screen. `withdraw` keeps the epoch to withdraw on the server.
     */
    private fun stopContributing(withdraw: Boolean) {
        val wasOpen = local.profileOn || local.openCommand != null
        update { it.copy(profileOn = false, openCommand = null, uploadedRevision = null, uploadedIndexed = null) }
        if (withdraw && wasOpen && (local.epoch > 0 || local.withdrawEpoch != null)) update { it.copy(withdrawEpoch = it.withdrawEpoch ?: it.epoch) }
        keep(null)
        suspended = false
        if (local.hasPendingWithdrawal) pending = Pending.Withdrawal else if (pending == Pending.Upload || pending == Pending.Consent) pending = null
        if (phase == Phase.Working) phase = Phase.Idle
        save()
        retryWhilePending()
    }

    /** Delete my profile, from this phone: off here at once; the server withdrawal waits in line and is kept until the server took it. */
    fun turnOff() {
        if (!local.profileOn && local.openCommand == null) return
        stopContributing(withdraw = true)
        online { flushWithdrawals(it) }
    }

    /** Search was turned off, or Photos access was taken away: what this phone contributed is withdrawn. */
    fun indexUnavailable() = turnOff()

    /**
     * Delete profile for every device, as the person saw them: off here at once, every statement that rests on one of
     * those sources leaves the screen at once, and each source is withdrawn in the epoch it was seen in. Kept until the
     * server took it; a later repeat never touches what was turned on after.
     */
    fun eraseEverywhere() {
        val epochs = (view?.sources ?: emptyList()).filter { it.isOpen }.associate { it.id to it.epoch }.toMutableMap()
        val id = sourceId
        if (id != null && local.profileOn && epochs[id] == null) epochs[id] = local.epoch
        stopContributing(withdraw = true)
        if (epochs.isNotEmpty()) {
            update { it.copy(eraseEpochs = (it.eraseEpochs ?: emptyMap()) + epochs) }
            // This phone's own source is part of the erase when the server's view names it.
            if (id != null && epochs[id] != null) update { it.copy(withdrawEpoch = null) }
            pending = Pending.Withdrawal
            save()
        }
        online { flushWithdrawals(it) }
    }

    /**
     * Before this account's photo data is removed from the phone (sign-out): withdraw what it contributed while the
     * account can still be reached. When that fails, the next sign-in here finds the source open with nothing behind it
     * and withdraws it then (`reconcile`).
     */
    suspend fun withdrawBeforeRemoval() {
        if (local.profileOn || local.openCommand != null) stopContributing(withdraw = true)
        val token = session
        network?.join()
        if (alive(token)) flushWithdrawals(token)
    }

    /** Sends what waits: Delete profile for every device, then this phone's own withdrawal. */
    private suspend fun flushWithdrawals(token: Int) {
        if (!local.hasPendingWithdrawal) return
        val client = services.transport() ?: run { pending = Pending.Withdrawal; retryWhilePending(); return }
        try {
            local.eraseEpochs?.let { epochs ->
                val next = client.erase(epochs)
                if (!alive(token)) return
                view = next
                // Only the request that was sent is done: one made meanwhile stays.
                if (local.eraseEpochs == epochs) update { it.copy(eraseEpochs = null) }
                save()
            }
            local.withdrawEpoch?.let { epoch ->
                val deviceId = services.deviceId() ?: run { pending = Pending.Withdrawal; retryWhilePending(); return }
                val next = client.withdraw(deviceId, epoch)
                if (!alive(token)) return
                view = next
                if (local.withdrawEpoch == epoch) update { it.copy(withdrawEpoch = null) }
                save()
            }
            val mine = view?.source(services.deviceId())
            if (mine != null && !local.profileOn && local.openCommand == null) { update { it.copy(epoch = mine.epoch, sourceId = mine.id) }; save() }
            if (!local.hasPendingWithdrawal && pending == Pending.Withdrawal) pending = null
        } catch (cancelled: CancellationException) { throw cancelled } catch (_: Exception) {
            if (!alive(token)) return
            pending = Pending.Withdrawal
            retryWhilePending()
        }
    }

    /** Update, Try again. */
    fun requestProfile() = online { token ->
        val client = services.transport() ?: return@online
        try { val next = client.requestProfile(); if (alive(token)) view = next }
        catch (cancelled: CancellationException) { throw cancelled } catch (error: Exception) { if (alive(token)) phase = Phase.Failed(message(error)) }
    }

    // Evidence

    /** What changed in the index, and so when the evidence is computed again. */
    enum class Change { RunEnded, Batch, Library, Foreground }

    /**
     * The index changed. What waits for the server goes out. With the profile on, a change that may have taken photos
     * away (the library, the access, a return to the app) suspends what rests on this phone's evidence at once; the
     * evidence is then computed again from the index, on its own lane, and sent when it is new: when a run ended, when
     * the indexed count doubled during a run, and at once after a narrowing.
     */
    fun indexChanged(change: Change) {
        if (local.hasPendingWithdrawal) online { flushWithdrawals(it) }
        if (!local.profileOn) return
        if (change == Change.Library || change == Change.Foreground) suspended = true
        locally { token -> if (compute(token, change)) online { send(it) } }
    }

    /**
     * Computes the evidence from the index of now, with no network. True when there is evidence to send. While it cannot
     * be computed (no access, the index is not open yet), what rests on it stays suspended.
     */
    private suspend fun compute(token: Int, change: Change): Boolean {
        if (!local.profileOn) return false
        val state = index.current.state
        val running = state is IndexingState.Indexing || state is IndexingState.Preparing
        val indexed = when (state) {
            is IndexingState.Indexing -> state.progress.completed
            is IndexingState.Preparing -> state.progress.completed
            is IndexingState.Ready -> state.summary.indexedCount
            is IndexingState.Unfinished -> state.summary.indexedCount
            is IndexingState.Paused -> state.summary.indexedCount
            else -> 0
        }
        // Between the points of a long run nothing is computed again: the evidence that stands is the last one.
        if (change == Change.Batch && !PhotoLifeRules.uploadDue(indexed, local.uploadedIndexed, running)) return false
        if (!index.current.isEnabled || !state.isSearchable) return false
        val summary = runCatching { index.lifeSummary() }.getOrNull() ?: return false
        if (!alive(token) || !local.profileOn) return false
        val next = PhotoLifeEvidenceBuilder.build(summary, evidenceScope())
        this.summary = summary
        // During a run a library notice counts only when something was taken away; growth waits for its point.
        val before = evidence
        if (change == Change.Library && running && before != null && !narrowed(before, next)) { suspended = false; return false }
        keep(next)
        suspended = false
        return true
    }

    /** Sends the evidence this phone holds when its revision is new. */
    private suspend fun send(token: Int) {
        // At most twice: the server may hold a higher sequence than this phone remembers.
        repeat(2) {
            if (!alive(token) || !local.profileOn || local.hasPendingWithdrawal) return
            val next = evidence ?: return
            if (next.revision == local.uploadedRevision) { if (pending == Pending.Upload || pending == Pending.Consent) pending = null; return }
            if (services.aiConsent() != true) { pending = Pending.Consent; return }
            val client = services.transport(); val deviceId = services.deviceId()
            if (client == null || deviceId == null) { pending = Pending.Upload; retryWhilePending(); return }
            val sequence = local.sequence + 1; val epoch = local.epoch
            try {
                val result = client.put(deviceId, PhotoLifeEvidence(epoch = epoch, sequence = sequence, revision = next.revision,
                    analysisVersion = next.analysisVersion, coverage = next.coverage, items = next.items))
                // Turned off, reopened or another sign-in while it was under way: the answer changes nothing here.
                if (!alive(token) || !local.profileOn || local.epoch != epoch) return
                result.source?.let { source -> update { it.copy(sourceId = source.id) } }
                when (result.outcome) {
                    "stored", "unchanged" -> {
                        update { it.copy(sequence = sequence, uploadedRevision = next.revision, uploadedIndexed = next.coverage.indexed) }
                        if (pending == Pending.Upload || pending == Pending.Consent) pending = null
                        save()
                        return
                    }
                    "stale_evidence" -> {
                        // The watermark is higher than this phone remembers: send again, one above it.
                        update { it.copy(sequence = result.source?.sequence ?: sequence) }
                        save()
                    }
                    else -> {
                        // Withdrawn, or another epoch: the profile is off here until the person turns it on again.
                        stopContributing(withdraw = false)
                        result.source?.let { source -> update { it.copy(epoch = source.epoch, sequence = maxOf(it.sequence, source.sequence)) }; save() }
                        return
                    }
                }
            } catch (cancelled: CancellationException) { throw cancelled } catch (error: Exception) {
                if (!alive(token)) return
                pending = if ((error as? ApiException)?.code == "ai_consent_required") Pending.Consent else Pending.Upload
                retryWhilePending()
                return
            }
        }
    }

    private fun evidenceScope(): PhotoLifeEvidenceBuilder.Scope {
        val now = index.current
        val total = when (val state = now.state) {
            is IndexingState.Indexing -> state.progress.total.takeIf { it > 0 }
            is IndexingState.Preparing -> state.progress.total.takeIf { it > 0 }
            is IndexingState.Ready -> state.summary.indexedCount
            else -> null
        }
        return PhotoLifeEvidenceBuilder.Scope(allPhotos = now.options.allPhotos, chosen = now.options.range == MyPhotosRange.chosen, people = now.options.people,
            places = now.options.index.places, limitedAccess = index.limitedAccess, complete = now.state is IndexingState.Ready, total = total)
    }

    // Ask

    /** One question about the person's life and its answer, with the photos this phone returned for it. */
    data class Asked(
        val question: String, val answer: String = "", val status: String? = null, val working: Boolean = true, val failed: String? = null,
        /** The agent's photo links, each with the photos of this turn that this phone may open. */
        val photos: List<Link> = emptyList(),
    ) {
        data class Link(val id: Int, val label: String, val ids: List<String>)
        /** An answer was written: only then is there one in the person's chat to point at. */
        val answered: Boolean get() = !working && failed == null && answer.isNotEmpty()
    }

    /**
     * Sends the question to the person's own Main Chat (never a Family's) with this phone attached, so the agent can use
     * the photo tools here, and follows the answer. A photo link opens only when the server named this phone as its
     * source and this phone returned those photos to the tool calls of this very turn.
     *
     * True when the question was sent on its way. When it cannot start, the reason is shown under the question and the
     * caller keeps the text, to send it again.
     */
    fun ask(text: String, captured: () -> Unit = {}, onAccepted: () -> Unit = {}): Boolean {
        val question = text.trim()
        if (question.isEmpty() || questionCommand?.receipt == null && questionCommand != null) return false
        block?.let { asked = Asked(question, working = false, failed = it.text); return false }
        val deviceId = services.deviceId() ?: return false
        val owner = account ?: return false
        val command = PhotoAskCommand.create(question)
        val pending = PhotoQuestionCommand(owner, command, deviceId, OutgoingDelivery(owner, command.clientMessageId, question))
        try { saveQuestion(pending) } catch (_: Exception) { asked = Asked(question, working = false, failed = appString(R.string.photo_life_model_couldnt_save_this_message_your)); return false }
        captured()
        return startQuestion(pending, onAccepted)
    }
    private fun startQuestion(captured: PhotoQuestionCommand, onAccepted: () -> Unit = {}): Boolean {
        if (captured.scope != account) return false
        val client = services.transport() ?: return false
        asking?.cancel()
        var command = if (captured.receipt == null) captured.copy(delivery = captured.delivery.event("attemptStarted", attempt = captured.delivery.attempt + 1)) else captured
        try { saveQuestion(command) } catch (_: Exception) {
            if (command.receipt == null) {
                questionCommand = command.copy(delivery = command.delivery.event("attemptFailed", attempt = command.delivery.attempt, code = "storage", retryable = true))
                asked = Asked(command.command.text, working = false, failed = appString(R.string.photo_life_model_couldnt_save_this_attempt_retry))
                return true
            }
        }
        val question = command.command.text
        val deviceId = command.deviceId
        val token = session
        asked = Asked(question)
        asking = scope.launch {
            try {
                val calls = HashSet<String>(); var answer = ""; var opened = false
                client.ask(command).collect { update ->
                    if (!alive(token)) throw CancellationException()
                    update.receipt?.let { receipt ->
                        command = command.copy(receipt = receipt, delivery = command.delivery.event("receiptAccepted", receiptKey = receipt.submissionId, serverMessageId = receipt.messageId))
                        questionCommand = command
                        runCatching { saveQuestion(command) }
                    }
                    if (!opened) { opened = true; onAccepted() }
                    calls.addAll(update.toolCalls); answer = update.text
                    asked = asked?.copy(answer = PhotoLifeRules.withoutPhotoLinks(answer), status = if (update.toolsRunning) appString(R.string.photo_life_model_looking_through_your_photos) else null)
                }
                if (!alive(token)) return@launch
                val links = PhotoLifeRules.photoLinks(answer).mapIndexedNotNull { number, link ->
                    if (!link.deviceId.equals(deviceId, ignoreCase = true)) return@mapIndexedNotNull null
                    val ids = index.photos(calls, link.ids)
                    if (ids.isEmpty()) null else Asked.Link(number, link.label, ids)
                }
                asked = asked?.copy(photos = links, working = false, status = null)
            } catch (cancelled: CancellationException) { throw cancelled } catch (error: Exception) {
                if (!alive(token)) return@launch
                command = command.copy(delivery = command.delivery.event("attemptFailed", attempt = command.delivery.attempt,
                    code = (error as? ApiException)?.code ?: "unconfirmed", retryable = !definitiveSendRefusal(error)))
                questionCommand = command
                runCatching { saveQuestion(command) }
                val apiError = error as? ApiException
                val reason = if (apiError?.code == "ai_consent_required") PhotoLifeBlock.ConsentMissing.text
                    else apiError?.serverMessage ?: appString(R.string.photo_life_model_couldnt_get_an_answer_check)
                asked = asked?.copy(working = false, status = null, failed = reason)
            }
        }
        return true
    }

    fun clearAsked() { asking?.cancel(); asked = null }

    private fun message(error: Exception): String = when ((error as? ApiException)?.code) {
        "ai_consent_required" -> appString(R.string.photo_life_model_allow_ai_processing_first)
        "no_evidence" -> appString(R.string.photo_life_model_there_is_nothing_indexed_to)
        "device_not_found" -> appString(R.string.photo_life_model_this_phone_isnt_registered_yet)
        else -> appString(R.string.photo_life_model_couldnt_reach_impo_try_again)
    }

    companion object {
        /** One second; tests make it shorter. */
        var retryStepMillis = 1_000L
        /** How long a tap waits for this phone's registration, which a first visit to Photo Recap starts. */
        var registrationWaitMillis = 3_000L
        private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

        /** An item of the evidence before is gone, smaller, or stands on other photos now. */
        fun narrowed(before: PhotoLifeLocalEvidence, after: PhotoLifeLocalEvidence): Boolean {
            val now = after.items.associateBy { it.id }
            return before.items.any { old -> val item = now[old.id]; item == null || item.photos < old.photos || (item.photos == old.photos && item.hash != old.hash) }
        }

        private fun writeAtomically(file: File, text: String) {
            runCatching {
                file.parentFile?.mkdirs()
                val temporary = File(file.parentFile, file.name + ".tmp")
                temporary.writeText(text)
                if (!temporary.renameTo(file)) { file.delete(); temporary.renameTo(file) }
            }
        }
    }
}

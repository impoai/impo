package ai.impo.photos

import ai.impo.appString
import ai.impo.R
import ai.impo.BuildConfig
import android.content.Context
import android.database.ContentObserver
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import com.photolife.intelligence.AttestationMode
import com.photolife.intelligence.CredentialVault
import com.photolife.intelligence.Facet
import com.photolife.intelligence.IndexFailure
import com.photolife.intelligence.IndexOptions
import com.photolife.intelligence.IndexWindow
import com.photolife.intelligence.IndexedBatch
import com.photolife.intelligence.IndexingState
import com.photolife.intelligence.Interest
import com.photolife.intelligence.InterestWindow
import com.photolife.intelligence.KeystoreSecretStore
import com.photolife.intelligence.LifeSummary
import com.photolife.intelligence.MediaKind
import com.photolife.intelligence.Person
import com.photolife.intelligence.PhotoAuthorization
import com.photolife.intelligence.PhotoIntelligence
import com.photolife.intelligence.PhotoIntelligenceConfiguration
import com.photolife.intelligence.PhotoIntelligenceError
import com.photolife.intelligence.SearchResponse
import com.photolife.intelligence.ServerConfiguration
import com.photolife.intelligence.TimeSpan
import com.photolife.intelligence.TrustRoot
import com.photolife.intelligence.forDevice
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.io.File
import java.net.URI
import java.security.MessageDigest
import java.time.ZoneId

/**
 * Where Photo Recap indexes on this phone (contracts/photo-intelligence.md): the impo.ai build on Android 10 or later.
 * A Google Play build has no photo-library permission (Play allows a chat app only the Photo Picker), and the SDK
 * needs Android 10; there Photo Recap is the stored profile as text. No class of the SDK is touched otherwise.
 */
object PhotoFeature {
    val available: Boolean get() = BuildConfig.DISTRIBUTION == "apk" && Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q
}

/** The part of one PhotoIntelligence instance the app uses; tests give a fake. */
interface PhotoIndexInstance {
    val isEnabled: Boolean
    /** Photos access is to the photos the person selected only (Android 14 and later). */
    val limitedAccess: Boolean
    val state: IndexingState
    val states: Flow<IndexingState>
    /** Why the last run failed, while the state is `Failed`: set before that state. */
    val failure: IndexFailure?
    suspend fun enable()
    fun disable()
    fun continueIfNeeded()
    suspend fun shutdown()
    /** Shuts down, then removes everything the instance stored (index, models, choice, credential, keys). */
    suspend fun shutdownAndRemoveAllData()
    /** New options; a change that needs other data (people) indexes again. */
    fun configure(options: IndexOptions)
    /** Pauses indexing until `resume()`; what is indexed stays usable. The pause lasts across launches. */
    fun pause()
    fun resume()
    /** The photos each part of a run makes searchable, about a hundred at a time, from now on. */
    val batches: Flow<IndexedBatch>
    /** The local search under the Photos access of now (photo-life D-25). */
    suspend fun page(query: String, people: List<Int>, limit: Int, offset: Int): PhotoSearchPage
    suspend fun topFacets(limit: Int): List<Facet>
    suspend fun peopleGroups(): List<Person>
    suspend fun interestGroups(): List<Interest>
    /** The groups of the person's life with the photos behind each, read from one state of the index (photo-life D-30). */
    suspend fun lifeSummary(samples: Int): LifeSummary
    /** One of the nine on-device tools (photo-life PROTOCOL.md §5), under the same rules. */
    suspend fun toolResult(name: String, arguments: Map<String, Any?>, zone: ZoneId): JsonElement
}

private class LiveInstance(private val module: PhotoIntelligence) : PhotoIndexInstance {
    override val isEnabled get() = module.isEnabled
    override val limitedAccess get() = module.configuration.library.authorization == PhotoAuthorization.limited
    override val state get() = module.state
    override val states get() = module.states
    override val failure get() = module.lastFailure
    override suspend fun enable() = module.enable()
    override fun disable() = module.disable()
    override fun continueIfNeeded() = module.continueIfNeeded()
    override suspend fun shutdown() = module.shutdown()
    override suspend fun shutdownAndRemoveAllData() = module.shutdownAndRemoveAllData()
    override fun configure(options: IndexOptions) = module.configure(options)
    override fun pause() = module.pause()
    override fun resume() = module.resume()
    override val batches get() = module.batches
    override suspend fun page(query: String, people: List<Int>, limit: Int, offset: Int) =
        PhotoSearchPage.of(withContext(Dispatchers.Default) { module.searchWithCurrentAccess(query, people = people, limit = limit, offset = offset) })
    override suspend fun topFacets(limit: Int) = withContext(Dispatchers.Default) { module.facetsWithCurrentAccess(limit = limit, samples = 4) }
    override suspend fun peopleGroups() = withContext(Dispatchers.Default) { module.peopleWithCurrentAccess() }
    override suspend fun interestGroups() = withContext(Dispatchers.Default) { module.interestsWithCurrentAccess(window = InterestWindow.lifetime) }
    override suspend fun lifeSummary(samples: Int) = withContext(Dispatchers.Default) { module.lifeSummaryWithCurrentAccess(samples = samples) }
    override suspend fun toolResult(name: String, arguments: Map<String, Any?>, zone: ZoneId) =
        withContext(Dispatchers.Default) { PhotoToolResult.json(module.runTool(name, arguments, zone)) }
}

class MyPhotosStorage(val key: String, val root: File) {
    /** The person's choices for this account (MyPhotosOptions); removed with the rest. */
    val optionsFile: File get() = File(root, "impo-options.json")
    /** What this phone remembers about its evidence source (PhotoLifeModel). */
    val lifeFile: File get() = File(root, "impo-life.json")
    val evidenceFile: File get() = File(root, "impo-life-evidence.json")

    companion object {
        fun key(scope: String): String = MessageDigest.getInstance("SHA-256").digest(scope.toByteArray()).take(16).joinToString("") { "%02x".format(it) }
        /** The folder the SDK's `forDevice(account:)` uses for this key. */
        fun of(context: Context, scope: String): MyPhotosStorage = key(scope).let { MyPhotosStorage(it, File(context.applicationContext.noBackupFilesDir, "PhotoLife/accounts/$it")) }
    }
}

/**
 * Which photos Photo Recap reads: only the photos the person chose (a fixed choice), or how far back: from 3 months
 * or a year before the first run on (then every new photo), or all.
 */
@Serializable enum class MyPhotosRange { chosen, recent, year, all }

/** What the person chose for Photo Recap on this account. People grouping is off until they turn it on. */
@Serializable data class MyPhotosOptions(
    /** Which photos the index reads (the person's one choice when they start). */
    val range: MyPhotosRange = MyPhotosRange.recent,
    /** The photos the person chose, by asset id (content URI) in the order picked, for `chosen`. */
    val chosen: List<String> = emptyList(),
    /** Recognize faces on this phone to group photos of the same person (downloads the face models). */
    val people: Boolean = false,
    /** The person allowed downloading the photo models over cellular data (or a metered network). */
    val cellular: Boolean = false,
) {
    /** The whole library: the profile's coverage says "all" only then. */
    val allPhotos: Boolean get() = range == MyPhotosRange.all

    val index: IndexOptions get() = IndexOptions(
        window = when (range) {
            MyPhotosRange.chosen -> IndexWindow.Chosen(chosen.toSet())
            MyPhotosRange.recent -> IndexWindow.Growing(TimeSpan.months(3))
            MyPhotosRange.year -> IndexWindow.Growing(TimeSpan.years(1))
            MyPhotosRange.all -> IndexWindow.Everything
        },
        mediaTypes = setOf(MediaKind.photo, MediaKind.screenshot, MediaKind.video),
        people = people,
        // Venues from the POIs around the photos (contracts/photo-intelligence.md, Places): only 0.01° cell numbers leave
        // the phone. Events have no source, so they stay off.
        places = true, events = false,
        allowsCellular = cellular,
    )

    companion object {
        private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
        fun read(storage: MyPhotosStorage): MyPhotosOptions =
            runCatching { json.decodeFromString(serializer(), storage.optionsFile.readText()) }.getOrDefault(MyPhotosOptions())
        fun write(storage: MyPhotosStorage, options: MyPhotosOptions) {
            storage.root.mkdirs()
            val temporary = File(storage.root, "impo-options.json.tmp")
            temporary.writeText(json.encodeToString(serializer(), options))
            check(temporary.renameTo(storage.optionsFile))
        }
    }
}

/** The signed-in account Photo Recap indexes for: its scope (server and account) and the server's base URL. */
data class PhotoAccount(val scope: String, val endpoint: String)

/**
 * Photo Recap on this phone (contracts/photo-intelligence.md): one PhotoIntelligence instance for the signed-in account.
 * The index and the models stay on the phone. The app keeps one for the process (ImpoApplication), because a
 * WorkManager worker runs the instance attached at that moment.
 *
 * Every lifecycle step runs on one chain, in order: an account change shuts the old instance down before the next one
 * exists, and the removal of an account's data (sign-out, account deletion) happens between the steps, so no later
 * instance starts before it ends. Every call records the account (`epoch`) and the on/off state (`generation`) it
 * started with and checks them after each wait: an answer for an earlier account, or from before search was turned
 * off, is dropped. All of it runs on the main thread, as the iOS model runs on the main actor.
 */
class MyPhotosIndex(
    private val storageOf: (String) -> MyPhotosStorage,
    private val make: (PhotoAccount, MyPhotosStorage, MyPhotosOptions) -> PhotoIndexInstance,
    private val erase: suspend (MyPhotosStorage) -> Unit,
) {
    constructor(context: Context) : this(
        { scope -> MyPhotosStorage.of(context.applicationContext, scope) }, live(context.applicationContext),
        { storage -> eraseStorage(context.applicationContext, storage) })

    data class State(
        val state: IndexingState = IndexingState.NotConfigured,
        /** Why the run failed, while `state` is `Failed`: what Photo Recap says and offers. Null otherwise. */
        val failure: IndexFailure? = null,
        /** The person turned search on for this account (kept on the phone; known offline). */
        val isEnabled: Boolean = false,
        /** Changes with the account, when search is turned off and when the options change. */
        val generation: Int = 0,
        /** The account's choices; the defaults until its instance exists. */
        val options: MyPhotosOptions = MyPhotosOptions(),
        /** Changes when the photo library or the access to it may have changed: what a screen shows is read again. */
        val libraryVersion: Int = 0,
        /** Goes up each time a part of a run made photos usable: screens read their groups again. */
        val batchCount: Int = 0,
        /** The photos the latest parts made usable, newest first (at most 24). */
        val recentlyIndexed: List<String> = emptyList(),
        val account: PhotoAccount? = null,
    ) {
        val isPaused: Boolean get() = state is IndexingState.Paused
    }

    private val mutable = MutableStateFlow(State())
    val state: StateFlow<State> = mutable
    val current: State get() = mutable.value

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    /** Account changes only; an instance made for an older one is never used. */
    private var epoch = 0
    private var chain: Deferred<PhotoIndexInstance?>? = null
    private var watchers: List<Job> = emptyList()
    /**
     * What this phone returned to the person's agent, by tool call: the only photos a photo link of that turn may open
     * here (contracts/photo-life.md, Photo links). Kept in memory, per account, never sent.
     */
    private val toolPhotos = LinkedHashMap<String, Set<String>>()

    fun storage(scope: String): MyPhotosStorage = storageOf(scope)

    /** The instance of the account now, once made; null while it is being made or nobody is signed in. */
    private var made: PhotoIndexInstance? = null
    /** Photos access is to the photos the person selected only. */
    val limitedAccess: Boolean get() = made?.limitedAccess ?: false

    /** The signed-in account, or null when nobody is signed in. Keeps the account's data. */
    fun use(account: PhotoAccount?) {
        if (account == mutable.value.account) return
        mutable.update { it.copy(account = account) }
        restart(erasing = null)
    }

    suspend fun remove(scope: String) {
        val storage = storage(scope)
        if (mutable.value.account?.scope == scope) {
            mutable.update { it.copy(account = null) }
            restart(erasing = storage)
        } else {
            val previous = chain
            chain = this.scope.async { val instance = previous?.await(); withContext(NonCancellable) { erase(storage) }; instance }
        }
        chain?.await()
    }

    private fun restart(erasing: MyPhotosStorage?) {
        epoch += 1
        val epoch = epoch
        val previous = chain
        val account = mutable.value.account
        watchers.forEach { it.cancel() }; watchers = emptyList()
        made = null
        toolPhotos.clear()
        mutable.update { State(generation = it.generation + 1, libraryVersion = it.libraryVersion, account = account) }
        chain = scope.async {
            // Never two instances at once: their background work and files would overlap.
            withContext(NonCancellable) {
                val old = previous?.await()
                if (erasing != null) { runCatching { old?.shutdownAndRemoveAllData() }; old?.shutdown(); erase(erasing) } else old?.shutdown()
            }
            if (account == null || this@MyPhotosIndex.epoch != epoch) return@async null
            val storage = storage(account.scope)
            val options = withContext(Dispatchers.IO) { MyPhotosOptions.read(storage) }
            if (this@MyPhotosIndex.epoch != epoch) return@async null
            val instance = make(account, storage, options)
            made = instance
            mutable.update { it.copy(options = options) }
            watch(instance, epoch)
            instance
        }
    }

    /** The state with its reason: the reason is set first, so whoever reads a failed state finds why. */
    private fun show(next: IndexingState, instance: PhotoIndexInstance) {
        mutable.update {
            // A retry clears the package's reason a moment before its state changes: what is still failed keeps its words.
            it.copy(state = next, failure = if (next is IndexingState.Failed) instance.failure ?: it.failure else null, isEnabled = instance.isEnabled)
        }
    }

    private fun watch(instance: PhotoIndexInstance, epoch: Int) {
        show(instance.state, instance)
        watchers = listOf(
            scope.launch { instance.states.collect { if (this@MyPhotosIndex.epoch == epoch) show(it, instance) } },
            scope.launch {
                instance.batches.collect { batch ->
                    if (this@MyPhotosIndex.epoch != epoch) return@collect
                    val newest = batch.items.sortedByDescending { it.date ?: java.time.Instant.MIN }.map { it.assetID }
                    mutable.update { it.copy(batchCount = it.batchCount + 1, recentlyIndexed = (newest + it.recentlyIndexed).take(24)) }
                }
            },
        )
    }

    /** The instance of the account `epoch` names, once it exists; null when the account changed meanwhile. */
    private suspend fun instance(epoch: Int): PhotoIndexInstance? {
        if (this.epoch != epoch) return null
        val instance = chain?.await()
        return if (this.epoch == epoch) instance else null
    }

    /** Pauses indexing; what is indexed stays usable. Nothing more is read until `resume()`, also after a relaunch. */
    suspend fun pause() { val epoch = epoch; val instance = instance(epoch) ?: return; instance.pause(); show(instance.state, instance) }
    suspend fun resume() { val epoch = epoch; val instance = instance(epoch) ?: return; instance.resume(); show(instance.state, instance) }

    /** Turns search on: asks for Photos access, then downloads the models once and indexes on this phone. */
    suspend fun enable() {
        val epoch = epoch
        val instance = instance(epoch) ?: return
        instance.enable()
        // The Photos prompt or the download may outlast the account it was started for.
        if (this.epoch != epoch) return
        show(instance.state, instance)
    }

    /** The person allows cellular data for the photo models: saved for this account, and the download goes on. */
    suspend fun allowCellular() { setOptions(mutable.value.options.copy(cellular = true)); enable() }

    /** Turns search off. The index stays until the account's data is removed. */
    suspend fun disable() {
        val epoch = epoch
        val instance = instance(epoch) ?: return
        mutable.update { it.copy(generation = it.generation + 1) }
        instance.disable()
        show(instance.state, instance)
    }

    /**
     * Saves the person's choices for this account and applies them; with search on, indexing follows them at once. Runs
     * on the lifecycle chain, so it never writes into an account's folder that is being removed.
     */
    suspend fun setOptions(new: MyPhotosOptions) {
        val epoch = epoch
        if (new == mutable.value.options || mutable.value.account == null) return
        mutable.update { it.copy(generation = it.generation + 1, options = new) }
        val previous = chain
        chain = scope.async {
            val instance = previous?.await()
            val account = mutable.value.account
            if (this@MyPhotosIndex.epoch != epoch || instance == null || account == null) return@async instance
            val storage = storage(account.scope)
            withContext(Dispatchers.IO) { runCatching { MyPhotosOptions.write(storage, new) } }
            instance.configure(new.index)
            // The instance may have been made after this call, with the options on disk then.
            mutable.update { it.copy(options = new) }
            instance
        }
        chain?.await()
    }

    /** The library or the access to it may have changed: screens read again. */
    fun libraryChanged() { mutable.update { it.copy(libraryVersion = it.libraryVersion + 1, recentlyIndexed = emptyList()) } }

    private var libraryObserver: ContentObserver? = null
    private var libraryNotice: Job? = null

    /**
     * Follows changes of the photo library while the app runs, from the first time Photo Recap was shown. A burst of
     * MediaStore notices (a camera burst, a sync) counts as one change half a second later.
     */
    fun observeLibrary(context: Context) {
        if (libraryObserver != null) return
        val observer = object : ContentObserver(Handler(Looper.getMainLooper())) {
            override fun onChange(selfChange: Boolean) {
                libraryNotice?.cancel()
                libraryNotice = scope.launch { delay(500); libraryChanged() }
            }
        }
        val resolver = context.applicationContext.contentResolver
        runCatching {
            resolver.registerContentObserver(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, true, observer)
            resolver.registerContentObserver(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, true, observer)
            libraryObserver = observer
        }
    }

    /**
     * The app became active: continue a run the person started. A run that failed for the connection or the server is
     * tried again, because that may be over now; it asks for nothing, and on a connection that is still not allowed it
     * stops at once without using data.
     */
    suspend fun continueIfNeeded() {
        val epoch = epoch
        val instance = instance(epoch) ?: return
        val now = mutable.value
        if (now.state is IndexingState.Failed && now.isEnabled && now.failure?.kind in retriedKinds) {
            instance.enable()
            if (this.epoch == epoch) show(instance.state, instance)
            return
        }
        instance.continueIfNeeded()
    }

    /** One page of the local search: the matches with why each matched, how many there are, and how search read the query. */
    suspend fun searchPage(query: String, people: List<Int> = emptyList(), limit: Int = 60, offset: Int = 0): PhotoSearchPage =
        read { it.page(query, people, limit, offset) }

    /** What the person does, strongest first; empty until visits with activities are indexed. */
    suspend fun interests(): List<Interest> = read { it.interestGroups() }
    /** The groups of the person's life with the photos behind each (photo-life D-30). */
    suspend fun lifeSummary(samples: Int = 64): LifeSummary = read { it.lifeSummary(samples) }
    /** Reads details locally for the latest completed photo. This does not invoke the agent or send a tool result. */
    suspend fun reading(id: String, groups: List<com.photolife.intelligence.LifeGroup> = emptyList()): PhotoRecapPresentation.Reading? = read {
        PhotoRecapPresentation.reading(it.toolResult("get_details", mapOf("asset_ids" to listOf(id)), ZoneId.systemDefault()), id, groups)
    }

    /** The people grouped on this phone; empty unless the person turned grouping on. */
    suspend fun people(): List<Person> = if (!mutable.value.options.people) emptyList() else read { it.peopleGroups() }
    suspend fun facets(limit: Int = 12): List<Facet> = read { it.topFacets(limit) }

    /** The photos a photo link may open for these tool calls of one turn: only identifiers this phone returned to them. */
    fun photos(returnedTo: Collection<String>, among: List<String>): List<String> {
        val returned = returnedTo.flatMapTo(HashSet()) { toolPhotos[it] ?: emptySet() }
        return among.filter { it in returned }
    }

    private suspend fun <T> read(body: suspend (PhotoIndexInstance) -> T): T {
        val epoch = epoch
        val generation = mutable.value.generation
        val instance = instance(epoch)
        if (instance == null || mutable.value.generation != generation || !instance.isEnabled) throw CancellationException("photos_off")
        val value = try { body(instance) } catch (error: Exception) {
            // An error of a read that outlived its account or search being on is not this screen's either.
            if (this.epoch != epoch || mutable.value.generation != generation) throw CancellationException("photos_off")
            throw error
        }
        if (this.epoch != epoch || mutable.value.generation != generation || !instance.isEnabled) throw CancellationException("photos_off")
        return value
    }

    sealed class ToolOutcome {
        data class Result(val output: JsonElement) : ToolOutcome()
        /** Nothing of the photos goes out; the reason is the tool's error. */
        data class Refused(val code: String) : ToolOutcome()
        /** The account changed: the call belongs to nobody here. */
        data object Cancelled : ToolOutcome()
    }

    /**
     * Runs a photo tool for the personal agent. The result leaves only when, after the tool ran, the account is the
     * same, search is still on and AI consent still holds: a late result after turning off is never sent.
     */
    suspend fun runTool(name: String, arguments: Map<String, Any?>, zone: ZoneId, toolCallId: String?, consent: () -> Boolean): ToolOutcome {
        val epoch = epoch
        val generation = mutable.value.generation
        if (!consent()) return ToolOutcome.Refused("ai_consent_required")
        val instance = instance(epoch) ?: return ToolOutcome.Cancelled
        if (mutable.value.generation != generation || !instance.isEnabled) return ToolOutcome.Refused("photos_off")
        val outcome = try { ToolOutcome.Result(instance.toolResult(name, arguments, zone)) }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (_: PhotoIntelligenceError.PhotoAccessDenied) { ToolOutcome.Refused("photo_access_denied") }
            catch (_: PhotoIntelligenceError.NetworkNotPermitted) { ToolOutcome.Refused("photos_off") }
            catch (_: Exception) { ToolOutcome.Refused("photos_unavailable") }
        if (this.epoch != epoch) return ToolOutcome.Cancelled
        if (mutable.value.generation != generation || !instance.isEnabled) return ToolOutcome.Refused("photos_off")
        if (!consent()) return ToolOutcome.Refused("ai_consent_required")
        // What leaves is what a photo link of this turn may open here, and nothing else.
        if (outcome is ToolOutcome.Result && toolCallId != null) {
            if (toolPhotos.size >= 200) toolPhotos.clear()
            toolPhotos[toolCallId] = PhotoToolResult.assetIds(outcome.output)
        }
        return outcome
    }

    companion object {
        const val API_PATH = "/api/v1/photo-intelligence"
        /**
         * The public key the model packs are signed with (photo-life `dist-encrypted/trust.json`, Ed25519); the app
         * installs only packs it signed. Packs signed with another key need a new app build.
         */
        val trustRoot = TrustRoot(keyID = "photolife-sdk-2026-11", publicKeyBase64 = "XlHws3Ft3XZMEcADlFcjVgEK06fZxUD26o+9+CmxEDQ=")
        private val retriedKinds = setOf(IndexFailure.Kind.cellularNotAllowed, IndexFailure.Kind.offline, IndexFailure.Kind.network, IndexFailure.Kind.server)

        /** Call once while the process starts, before any instance exists; later calls do nothing. */
        fun registerBackgroundTasks(context: Context) { if (PhotoFeature.available) PhotoIntelligence.registerBackgroundTasks(context.packageName) }

        fun live(app: Context): (PhotoAccount, MyPhotosStorage, MyPhotosOptions) -> PhotoIndexInstance = { account, storage, options ->
            // A release accepts only hardware Key Attestation; a debug build on an emulator uses a development key,
            // which only a development server accepts.
            val attestation = if (BuildConfig.DEBUG) AttestationMode.automatic else AttestationMode.keyAttestation
            val server = ServerConfiguration(baseURL = URI(account.endpoint.trimEnd('/')), trustRoot = trustRoot, clientVersion = BuildConfig.VERSION_NAME,
                attestationMode = attestation, apiPath = API_PATH)
            LiveInstance(PhotoIntelligence(PhotoIntelligenceConfiguration.forDevice(
                app, server, options.index, PhotoPermissions.requester, account = storage.key, sharedModels = true,
            )))
        }

        /**
         * Removes an account's photo data without an instance (what an instance's removal left, or an account whose
         * instance is not open): its device credential and content keys, their sealed files, then its folder.
         */
        suspend fun eraseStorage(app: Context, storage: MyPhotosStorage) = withContext(Dispatchers.IO) {
            runCatching { CredentialVault(KeystoreSecretStore(app, storage.key)).wipe() }
            File(app.noBackupFilesDir, "PhotoLifeSecrets/${storage.key}").deleteRecursively()
            storage.root.deleteRecursively()
            Unit
        }
    }
}

/** The photo identifiers a tool result names (photo-life PROTOCOL.md §5: `asset_id`, `asset_ids`, `sample_asset_ids`). */
object PhotoToolResult {
    private val keys = setOf("asset_id", "asset_ids", "sample_asset_ids")

    fun assetIds(result: JsonElement): Set<String> {
        val ids = HashSet<String>()
        fun walk(value: JsonElement, key: String?) {
            when (value) {
                is JsonObject -> value.forEach { (name, child) -> walk(child, name) }
                is JsonArray -> value.forEach { walk(it, key) }
                is JsonPrimitive -> if (value.isString && key in keys) ids.add(value.content)
                else -> {}
            }
        }
        walk(result, null)
        return ids
    }

    /** A tool's result as JSON: maps, lists, text, numbers, true and false, null. */
    fun json(value: Any?): JsonElement = when (value) {
        null -> JsonNull
        is JsonElement -> value
        is String -> JsonPrimitive(value)
        is Boolean -> JsonPrimitive(value)
        is Int -> JsonPrimitive(value)
        is Long -> JsonPrimitive(value)
        is Double -> if (value.isFinite()) JsonPrimitive(value) else JsonNull
        is Float -> if (value.isFinite()) JsonPrimitive(value.toDouble()) else JsonNull
        is Number -> JsonPrimitive(value.toDouble())
        is Map<*, *> -> JsonObject(value.entries.associate { (k, v) -> k.toString() to json(v) })
        is Iterable<*> -> JsonArray(value.map(::json))
        is Array<*> -> JsonArray(value.map(::json))
        else -> JsonPrimitive(value.toString())
    }

    /** JSON arguments of an invocation as the SDK's tool runner takes them. */
    fun arguments(input: JsonObject): Map<String, Any?> = input.mapValues { (_, v) -> plain(v) }
    private fun plain(value: JsonElement): Any? = when (value) {
        is JsonNull -> null
        is JsonPrimitive -> when {
            value.isString -> value.content
            value.content == "true" -> true
            value.content == "false" -> false
            else -> value.content.toLongOrNull()?.let { if (it in Int.MIN_VALUE..Int.MAX_VALUE) it.toInt() else it } ?: value.content.toDoubleOrNull()
        }
        is JsonArray -> value.map(::plain)
        is JsonObject -> value.mapValues { (_, v) -> plain(v) }
    }
}

/** One page of the local search, as the screen shows it. */
data class PhotoSearchPage(val matches: List<Match> = emptyList(), val total: Int = 0, val reading: String? = null) {
    data class Match(val id: String, val reason: String?, val duplicates: Int)

    companion object {
        fun of(response: SearchResponse): PhotoSearchPage {
            val plan = response.plan
            val matches = response.results.map { result ->
                val reason = when {
                    !result.matchedText.isNullOrEmpty() -> appString(R.string.my_photos_index_text_in_the_photo_1, result.matchedText!!.take(60))
                    result.relevance != null && result.labels.isNotEmpty() -> appString(R.string.my_photos_index_shows_1_s, result.labels.first().lowercase())
                    result.relevance != null -> appString(R.string.my_photos_index_looks_like_1_s, plan.visualText)
                    else -> null
                }
                Match(result.assetID, reason, result.duplicates.size)
            }
            val read = buildList {
                addAll(plan.placeNames)
                plan.unknownPlace?.let { add(appString(R.string.my_photos_index_no_photos_in_1_s, it)) }
                plan.dayRanges.take(2).forEach { add(it.label.ifEmpty { if (it.start == it.end) it.start else appString(R.string.my_photos_index_1_s_to_2_s, it.start, it.end) }) }
                addAll(plan.includeKinds.map { if (it == MediaKind.photo) "photos" else if (it == MediaKind.video) "videos" else "screenshots" }.sorted())
                if (plan.favoritesOnly) add("favorites")
                if (plan.selfie == true) add("selfies")
                if (plan.groupOfPeople) add(appString(R.string.my_photos_index_with_people))
            }
            return PhotoSearchPage(matches, response.totalCount, read.takeIf { it.isNotEmpty() }?.joinToString(" · "))
        }
    }
}

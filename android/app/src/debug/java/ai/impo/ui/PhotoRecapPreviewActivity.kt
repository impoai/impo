package ai.impo.ui

import ai.impo.R
import androidx.compose.ui.res.stringResource
import ai.impo.client.*
import ai.impo.data.*
import ai.impo.photos.*
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.viewModels
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.lifecycleScope
import com.photolife.intelligence.*
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import java.io.File
import java.time.Instant
import java.time.ZoneId

/** Manual visual fixture only. Uses real local MediaStore thumbnails; no model inference or network. */
class PhotoRecapPreviewActivity : ComponentActivity() {
    private val vm: AppViewModel by viewModels()
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        lifecycleScope.launch {
            val available = PhotoAssets.selected(this@PhotoRecapPreviewActivity)
            val ramen = available.firstOrNull { id ->
                contentResolver.query(android.net.Uri.parse(id), arrayOf(android.provider.MediaStore.MediaColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
                    cursor.moveToFirst() && cursor.getString(0).contains("ramen")
                } == true
            }
            val ids = (listOfNotNull(ramen) + available).distinct()
            check(ids.isNotEmpty()) { "Seed the isolated AVD and grant Photos access first." }
            val groups = buildList {
                fun add(id: String, kind: LifeGroup.Kind, title: String, count: Int, date: String, photos: List<String> = ids) {
                    add(LifeGroup(id, kind, title, count, 12, firstDay = date, lastDay = date, facts = emptyMap(), sampleAssetIDs = photos.take(minOf(64, count)), membersFingerprint = id))
                }
                add("trip:tokyo", LifeGroup.Kind.trip, "Tokyo, JP", 212, "2026-03-14")
                add("trip:alps", LifeGroup.Kind.trip, "Swiss Alps", 18, "2025-08-04", ids.reversed().take(18))
                add("interest:tennis", LifeGroup.Kind.interest, "Tennis", 37, "2026-10-26", ids.drop(4))
                add("city:tokyo|jp", LifeGroup.Kind.city, "Tokyo, JP", 212, "2026-03-14")
                add("food", LifeGroup.Kind.food, "Food", 320, "2026-11-20", ids.reversed())
                add("label:dog", LifeGroup.Kind.label, "Dog", 80, "2026-11-20", ids.drop(6))
                for (year in 2026 downTo 2022) add("year:$year", LifeGroup.Kind.year, "$year", 400, "$year-11-20", ids.drop((2026 - year) * 3))
            }
            val summary = LifeSummary(LifeSummary.Library(2418, 2418, firstDay = "2022-04-02", lastDay = "2026-11-20"), groups = groups, analysisVersion = "preview-v1")
            val fake = PreviewIndex(summary, intent.getBooleanExtra("reading", false))
            val root = File(cacheDir, "photo-recap-preview").apply { deleteRecursively(); mkdirs() }
            val storage = MyPhotosStorage("preview", root)
            MyPhotosOptions.write(storage, MyPhotosOptions(range = MyPhotosRange.all))
            val index = MyPhotosIndex({ storage }, { _, _, _ -> fake }, {})
            val account = PhotoAccount("preview", "http://127.0.0.1:3079")
            index.use(account)
            while (!index.current.isEnabled) delay(20)
            val evidence = PhotoLifeEvidenceBuilder.build(summary, PhotoLifeEvidenceBuilder.Scope(true, people = false, limitedAccess = false, complete = true, total = 2418))
            storage.lifeFile.writeText(Json.encodeToString(PhotoLifeLocalState.serializer(), PhotoLifeLocalState(true, "preview", 1, 1, evidence.revision, 2418)))
            storage.evidenceFile.writeText(Json.encodeToString(PhotoLifeLocalEvidence.serializer(), evidence))
            val remote = intent.getStringExtra("api")?.let { endpoint ->
                vm.auth.connectDevelopment(endpoint)
                val ready = withTimeout(10_000) { vm.state.first { it.account != null && it.profileReady } }
                LivePhotoLifeTransport(ApiTransport.client(endpoint, vm.auth.tokenProvider(ready.account!!)))
            }
            val transport = PreviewLife(evidence, remote)
            val life = PhotoLifeModel(index, PhotoLifeServices({ transport }, {
                if (remote == null) "preview-device" else vm.state.value.account?.let { vm.devices.deviceIdFor(it.dataKey) }
            }, { true }, prepare = { vm.myPhotosShown() }))
            life.use(account); life.loadSummary(); life.refresh()
            val state = AppState(profile = UserSettings(photoConsent = true, photoModels = true, aiConsent = true))
            setContent {
                ImpoTheme(appearance = if (intent.getBooleanExtra("dark", false)) Appearance.Dark else Appearance.Light) {
                    androidx.compose.material3.Surface(Modifier.fillMaxSize().background(Paper).safeDrawingPadding(), color = Paper, contentColor = Ink) {
                        var chat by remember { mutableStateOf(false) }
                        val appState by vm.state.collectAsState()
                        if (chat) PhotoMainChatScreen(vm, appState) { chat = false } else Column(Modifier.fillMaxSize().background(Paper)) {
                            PageHeader(stringResource(R.string.common_photo_recap), back = { finish() })
                            Column(Modifier.verticalScroll(rememberScrollState(initial = intent.getIntExtra("scroll", 0))).padding(horizontal = 18.dp).padding(bottom = 28.dp)) {
                                MyPhotosView(vm, state, index, life) {
                                    if (remote != null) { vm.openPhotoMainChat(); chat = true } else finish()
                                }
                            }
                        }
                    }
                }
            }
            delay(500)
            fake.batches.emit(IndexedBatch(1, listOf(IndexedBatch.Item(ids.first(), Instant.now(), listOf("noodles")))))
        }
    }
}

private class PreviewIndex(val summary: LifeSummary, reading: Boolean) : PhotoIndexInstance {
    override val isEnabled = true
    override val limitedAccess = false
    private val flow = MutableStateFlow<IndexingState>(if (reading) IndexingState.Indexing(IndexProgress(2418, 5400, isSearchable = true)) else IndexingState.Ready(IndexSummary(2418, isSearchable = true)))
    override val state get() = flow.value
    override val states = flow
    override val failure: IndexFailure? = null
    override val batches = MutableSharedFlow<IndexedBatch>()
    override suspend fun enable() {}
    override fun disable() {}
    override fun continueIfNeeded() {}
    override suspend fun shutdown() {}
    override suspend fun shutdownAndRemoveAllData() {}
    override fun configure(options: IndexOptions) {}
    override fun pause() { flow.value = IndexingState.Paused(IndexSummary(2418, isSearchable = true)) }
    override fun resume() { flow.value = IndexingState.Indexing(IndexProgress(2418, 5400, isSearchable = true)) }
    override suspend fun page(query: String, people: List<Int>, limit: Int, offset: Int) = PhotoSearchPage()
    override suspend fun topFacets(limit: Int) = emptyList<Facet>()
    override suspend fun peopleGroups() = emptyList<Person>()
    override suspend fun interestGroups() = emptyList<Interest>()
    override suspend fun lifeSummary(samples: Int) = summary
    override suspend fun toolResult(name: String, arguments: Map<String, Any?>, zone: ZoneId): JsonElement = Json.parseToJsonElement("""{"photos":[{"asset_id":"${(arguments["asset_ids"] as List<*>).first()}","date":"2026-03-14 20:12","places":["Ramen shop"],"location":{"city":"Tokyo","country":"JP"},"labels":[{"label":"noodles"},{"label":"egg"}],"food":{"dishes":["ramen"]}}]}""")
}

private class PreviewLife(val local: PhotoLifeLocalEvidence, val remote: PhotoLifeTransport? = null) : PhotoLifeTransport {
    private fun line(text: String, kind: String) = PhotoLifeStatement(text, local.items.firstOrNull { it.kind == kind }?.let { listOf(PhotoLifeEvidenceRef("preview", it.id, it.hash)) }.orEmpty())
    private val view = PhotoLife(listOf(PhotoLifeSource("preview", "preview-device", "open", 1, 1, local.revision, local.coverage)),
        PhotoLifeProfile(status = "ready", fields = mapOf(
            "travel" to listOf(line("Spent time in Tokyo this March.", "trip")),
            "interests" to listOf(line("Plays tennis regularly.", "interest")),
            "food" to listOf(line("Enjoys Japanese food.", "food"), line("Takes photos of meals when traveling.", "food")),
            "pets" to listOf(line("Often has a dog in their photos.", "label")),
            "recent" to listOf(line("A recent trip to the Swiss Alps.", "trip")))))
    override suspend fun view() = view
    override suspend fun open(deviceId: String, expectedEpoch: Int, commandId: String) = PhotoLifeSourceResult("opened", view.sources.first())
    override suspend fun put(deviceId: String, evidence: PhotoLifeEvidence) = PhotoLifeSourceResult("unchanged", view.sources.first())
    override suspend fun withdraw(deviceId: String, epoch: Int) = PhotoLife()
    override suspend fun erase(epochs: Map<String, Int>) = PhotoLife()
    override suspend fun requestProfile() = view
    override fun ask(question: String, deviceId: String): Flow<PhotoLifeAnswerUpdate> = remote?.ask(question, deviceId) ?: flowOf(PhotoLifeAnswerUpdate("Preview only", emptySet(), false))
}

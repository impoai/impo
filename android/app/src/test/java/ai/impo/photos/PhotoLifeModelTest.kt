package ai.impo.photos

import ai.impo.client.*
import com.photolife.intelligence.Facet
import com.photolife.intelligence.IndexFailure
import com.photolife.intelligence.IndexOptions
import com.photolife.intelligence.IndexSummary
import com.photolife.intelligence.IndexedBatch
import com.photolife.intelligence.IndexingState
import com.photolife.intelligence.Interest
import com.photolife.intelligence.LifeSummary
import com.photolife.intelligence.Person
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.newSingleThreadContext
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.time.ZoneId

/** A server for the photo life routes with the source rules of contracts/photo-life.md, a connection that can be cut, and calls that can be held. */
private class FakeLifeServer : PhotoLifeTransport {
    data class Stored(val id: String, val deviceId: String, var open: Boolean = false, var epoch: Int = 0, var sequence: Int = 0, var revision: String? = null,
        var items: List<PhotoLifeEvidenceItem> = emptyList(), var command: String? = null)
    private val sources = mutableListOf<Stored>()
    private var profile = PhotoLifeProfile()
    private var evidence: Map<String, Map<String, PhotoLifeItem>> = emptyMap()
    val calls = mutableListOf<String>()
    @Volatile var online = true
    var viewGate: CompletableDeferred<Unit>? = null
    var putGate: CompletableDeferred<Unit>? = null
    var openGate: CompletableDeferred<Unit>? = null
    @Volatile var waiting = 0
    var answer: List<PhotoLifeAnswerUpdate> = emptyList()
    var answerGate: CompletableDeferred<Unit>? = null

    @Synchronized fun stored(device: String) = sources.firstOrNull { it.deviceId == device }?.copy()
    @Synchronized fun add(source: String, device: String, epoch: Int) { sources.add(Stored(source, device, open = true, epoch = epoch, sequence = 1, revision = "r")) }
    @Synchronized fun set(profile: PhotoLifeProfile) { this.profile = profile }

    private suspend fun gate(gate: CompletableDeferred<Unit>?) { if (gate != null) { waiting++; gate.await(); waiting-- } }
    @Synchronized private fun reach(call: String) { if (!online) throw IOException("offline"); calls.add(call) }
    private fun view(s: Stored) = PhotoLifeSource(s.id, s.deviceId, if (s.open) "open" else "withdrawn", s.epoch, s.sequence, s.revision)
    @Synchronized private fun snapshot() = PhotoLife(sources.map(::view), if (sources.any { it.open }) profile else PhotoLifeProfile(), evidence)

    override suspend fun view(): PhotoLife { gate(viewGate); reach("view"); return snapshot() }
    override suspend fun open(deviceId: String, expectedEpoch: Int, commandId: String): PhotoLifeSourceResult {
        gate(openGate); reach("open $expectedEpoch")
        synchronized(this) {
            val index = sources.indexOfFirst { it.deviceId == deviceId }
            val current = sources.getOrNull(index)
            if (current != null && current.command == commandId) return PhotoLifeSourceResult(if (current.open) "opened" else "evidence_withdrawn", view(current))
            if ((current?.epoch ?: 0) != expectedEpoch) return PhotoLifeSourceResult("stale_epoch", current?.let(::view))
            val next = (current ?: Stored("source-$deviceId", deviceId)).apply { open = true; epoch = expectedEpoch + 1; command = commandId; revision = null; items = emptyList() }
            if (index < 0) sources.add(next)
            return PhotoLifeSourceResult("opened", view(next))
        }
    }
    override suspend fun put(deviceId: String, evidence: PhotoLifeEvidence): PhotoLifeSourceResult {
        gate(putGate); reach("put ${evidence.epoch}.${evidence.sequence}")
        synchronized(this) {
            val source = sources.firstOrNull { it.deviceId == deviceId }
            if (source == null || !source.open || source.epoch != evidence.epoch) return PhotoLifeSourceResult("evidence_withdrawn", source?.let(::view))
            if (source.sequence == evidence.sequence && source.revision == evidence.revision) return PhotoLifeSourceResult("unchanged", view(source))
            if (evidence.sequence <= source.sequence) return PhotoLifeSourceResult("stale_evidence", view(source))
            source.sequence = evidence.sequence; source.revision = evidence.revision; source.items = evidence.items
            return PhotoLifeSourceResult("stored", view(source))
        }
    }
    override suspend fun withdraw(deviceId: String, epoch: Int): PhotoLife {
        reach("withdraw $epoch")
        synchronized(this) { sources.firstOrNull { it.deviceId == deviceId && it.open && it.epoch == epoch }?.apply { open = false; this.epoch += 1; revision = null; items = emptyList() } }
        return snapshot()
    }
    override suspend fun erase(epochs: Map<String, Int>): PhotoLife {
        reach("erase " + epochs.toSortedMap().entries.joinToString(",") { "${it.key}@${it.value}" })
        synchronized(this) { sources.filter { it.open && epochs[it.id] == it.epoch }.forEach { it.open = false; it.epoch += 1; it.revision = null; it.items = emptyList() } }
        return snapshot()
    }
    override suspend fun requestProfile(): PhotoLife { reach("request"); return snapshot() }
    override fun ask(command: PhotoQuestionCommand): Flow<PhotoLifeAnswerUpdate> = kotlinx.coroutines.flow.flow {
        gate(answerGate)
        emit(PhotoLifeAnswerUpdate("", emptySet(), false, ai.impo.client.MessageReceipt(command.command.clientMessageId + "/user", command.command.clientMessageId + "/run")))
        answer.forEach { emit(it) }
    }
    override fun ask(question: String, deviceId: String): Flow<PhotoLifeAnswerUpdate> = kotlinx.coroutines.flow.flow {
        gate(answerGate)
        answer.forEach { emit(it) }
    }
}

/** The index as the package reports it, with the summary and tool results a test sets. */
private class FakeInstance : PhotoIndexInstance {
    var enabled = true
    override val isEnabled get() = enabled
    override val limitedAccess = true
    val flow = MutableStateFlow<IndexingState>(IndexingState.NotConfigured)
    override val state get() = flow.value
    override val states: Flow<IndexingState> get() = flow
    override val failure: IndexFailure? = null
    @Volatile var summaryJson = ""
    var toolJson = "{}"
    override suspend fun enable() { enabled = true }
    override fun disable() { enabled = false }
    override fun continueIfNeeded() {}
    override suspend fun shutdown() {}
    override suspend fun shutdownAndRemoveAllData() {}
    override fun configure(options: IndexOptions) {}
    override fun pause() {}
    override fun resume() {}
    override val batches = MutableSharedFlow<IndexedBatch>()
    override suspend fun page(query: String, people: List<Int>, limit: Int, offset: Int) = PhotoSearchPage()
    override suspend fun topFacets(limit: Int) = emptyList<Facet>()
    override suspend fun peopleGroups() = emptyList<Person>()
    override suspend fun interestGroups() = emptyList<Interest>()
    override suspend fun lifeSummary(samples: Int): LifeSummary = decode(summaryJson)
    override suspend fun toolResult(name: String, arguments: Map<String, Any?>, zone: ZoneId): JsonElement = Json.parseToJsonElement(toolJson)
}

private val json = Json { ignoreUnknownKeys = true }
private fun decode(text: String): LifeSummary = json.decodeFromString(LifeSummary.serializer(), text)

/** The index as the package reports it: Oakland as home, Tokyo with `tokyo` photos behind `fingerprint`, tennis, a dog. */
private fun summary(tokyo: Int = 212, fingerprint: String = "t1", indexed: Int = 1840): String = """
{"library":{"indexed":$indexed,"photos":${indexed - 20},"videos":20,"screenshots":0,"firstDay":"2024-08-01","lastDay":"2026-11-14"},
 "home":{"city":"Oakland","countryCode":"US"},"analysisVersion":"0123456789abcdef",
 "groups":[
  {"id":"interest:sports.racket.tennis","kind":"interest","title":"Tennis","photoCount":37,"dayCount":14,"firstDay":"2025-04-12","lastDay":"2026-10-26","facts":{"status":"active","days":"14","daysLastYear":"11","path":"Sports > Racket Sports > Tennis"},"sampleAssetIDs":["TEN-1/L0/001","TEN-2/L0/001"],"membersFingerprint":"n1"},
  {"id":"city:oakland|us","kind":"city","title":"Oakland, US","photoCount":900,"dayCount":300,"firstDay":"2024-08-01","lastDay":"2026-11-14","facts":{"city":"Oakland","countryCode":"US"},"sampleAssetIDs":["OAK-1/L0/001"],"membersFingerprint":"o1"},
  {"id":"city:tokyo|jp","kind":"city","title":"Tokyo, JP","photoCount":$tokyo,"dayCount":9,"firstDay":"2026-03-01","lastDay":"2026-03-09","facts":{"city":"Tokyo","countryCode":"JP"},"sampleAssetIDs":["TOK-1/L0/001","TOK-2/L0/001"],"membersFingerprint":"$fingerprint"},
  {"id":"label:dog","kind":"label","title":"Dog","photoCount":80,"dayCount":30,"firstDay":"2025-01-01","lastDay":"2026-11-01","facts":{},"sampleAssetIDs":["DOG-1/L0/001"],"membersFingerprint":"d1"},
  {"id":"label:church","kind":"label","title":"Church","photoCount":12,"dayCount":6,"firstDay":"2025-01-01","lastDay":"2026-11-01","facts":{},"sampleAssetIDs":["CH-1/L0/001"],"membersFingerprint":"c1"},
  {"id":"people","kind":"people","title":"People","photoCount":400,"dayCount":200,"firstDay":"2024-08-01","lastDay":"2026-11-14","facts":{"groups":"6","photosWithTwoOrMore":"120"},"sampleAssetIDs":[],"membersFingerprint":"p1"}
 ]}
"""

/** contracts/photo-life.md on the phone: the evidence, the visibility rule, and the model's order of things (the iOS PhotoLifeTests). */
@OptIn(ExperimentalCoroutinesApi::class)
class PhotoLifeModelTest {
    @get:org.junit.Rule val translations: org.junit.rules.TestRule = ai.impo.TestAppCatalog()
    private val device = "0f8fad5b-d9cb-469f-a165-70867728950e"
    private val scope = PhotoLifeEvidenceBuilder.Scope(allPhotos = false, people = false, limitedAccess = true, complete = false, total = 5400)
    private val main = newSingleThreadContext("main")
    private lateinit var base: File

    @Before fun setUp() { Dispatchers.setMain(main); base = Files.createTempDirectory("PhotoLifeTest").toFile(); PhotoLifeModel.retryStepMillis = 1_000 }
    @After fun tearDown() { Dispatchers.resetMain(); main.close(); base.deleteRecursively(); PhotoLifeModel.retryStepMillis = 1_000 }

    // Evidence

    @Test fun evidenceIsTextWithCountsAndNoPhotoLeavesInIt() {
        val evidence = PhotoLifeEvidenceBuilder.build(decode(summary()), scope)
        assertEquals("home first; the sensitive label and, without grouping, people are left out",
            listOf("home", "interest:sports.racket.tennis", "city:oakland|us", "city:tokyo|jp", "label:dog"), evidence.items.map { it.id })
        val tokyo = evidence.items.first { it.id == "city:tokyo|jp" }
        assertEquals(listOf("place", "Tokyo, JP", "Tokyo, JP: 212 photos on 9 days, 2026-03-01 to 2026-03-09"), listOf(tokyo.kind, tokyo.title, tokyo.text))
        assertEquals("Home: most everyday photos are taken in Oakland, US", evidence.items.first().text)
        assertEquals("Tennis (Sports > Racket Sports > Tennis): 14 days with photos, 11 in the last year, 2025-04-12 to 2026-10-26, active now", evidence.items[1].text)
        assertEquals(PhotoLifeCoverage(indexed = 1840, total = 5400, photos = 1820, videos = 20, screenshots = 0, oldest = "2024-08-01", newest = "2026-11-14",
            scope = "recent", access = "limited", people = false, places = true, complete = false), evidence.coverage)
        val chosen = PhotoLifeEvidenceBuilder.build(decode(summary()), scope.copy(chosen = true))
        assertEquals("chosen", chosen.coverage.scope)
        assertTrue(PhotoLifeProfileLine.coverage(chosen.coverage, null)!!.contains("only the photos you chose"))
        // What goes out names no photo: the identifiers stay in `photos`, on the phone.
        val sent = String(PhotoLifeEvidence.canonical(evidence.analysisVersion, evidence.coverage, evidence.items))
        for (id in listOf("TOK-1", "TEN-1", "OAK-1", "DOG-1", "L0/001", "t1", "Church")) assertFalse("$id is in the evidence", sent.contains(id))
        assertEquals(listOf("TOK-1/L0/001", "TOK-2/L0/001"), evidence.photos["city:tokyo|jp"])
        assertNull(evidence.photos["label:church"])
        assertEquals(64, evidence.revision.length)
        // People are counted only when the person turned grouping on.
        assertEquals("People: 400 photos show faces, 120 with two or more; 6 people appear in more than one photo",
            PhotoLifeEvidenceBuilder.build(decode(summary()), scope.copy(people = true)).items.last().text)
    }

    @Test fun anItemsHashFollowsItsCountsAndTheExactPhotosBehindIt() {
        val first = PhotoLifeEvidenceBuilder.build(decode(summary()), scope)
        val same = PhotoLifeEvidenceBuilder.build(decode(summary()), scope)
        assertEquals(first, same)
        val fewer = PhotoLifeEvidenceBuilder.build(decode(summary(tokyo = 1)), scope)
        val swapped = PhotoLifeEvidenceBuilder.build(decode(summary(fingerprint = "t2")), scope)
        for (changed in listOf(fewer, swapped)) {
            assertNotEquals(first.hash("city:tokyo|jp"), changed.hash("city:tokyo|jp"))
            assertEquals("an item whose photos did not change keeps its version", first.hash("label:dog"), changed.hash("label:dog"))
            assertNotEquals(first.revision, changed.revision)
            assertTrue(PhotoLifeModel.narrowed(first, changed))
        }
        assertEquals("the same count over other photos is another version", 212, swapped.items.first { it.id == "city:tokyo|jp" }.photos)
        val grown = PhotoLifeEvidenceBuilder.build(decode(summary(tokyo = 300, fingerprint = "t3", indexed = 2000)), scope)
        assertFalse("more photos is not a narrowing", PhotoLifeModel.narrowed(first, grown))
        val hash = first.hash("city:tokyo|jp")!!
        assertEquals(listOf("TOK-1/L0/001", "TOK-2/L0/001"), first.photos("city:tokyo|jp", hash))
        assertNull("other photos never stand behind an older statement", fewer.photos("city:tokyo|jp", hash))
    }

    @Test fun theRules() {
        val evidence = PhotoLifeEvidenceBuilder.build(decode(summary()), scope)
        val tokyo = PhotoLifeEvidenceRef("mine", "city:tokyo|jp", evidence.hash("city:tokyo|jp")!!)
        val other = PhotoLifeEvidenceRef("theirs", "city:paris|fr", "00")
        val mine = PhotoLifeStatement("Nine days in Tokyo.", listOf(tokyo)); val both = PhotoLifeStatement("Tokyo and Paris.", listOf(tokyo, other))
        assertTrue(PhotoLifeRules.stands(mine, "mine", evidence))
        assertFalse("no evidence here: nothing that rests on this phone stands", PhotoLifeRules.stands(mine, "mine", null))
        assertFalse(PhotoLifeRules.stands(mine, "mine", PhotoLifeEvidenceBuilder.build(decode(summary(tokyo = 1)), scope)))
        assertTrue("another device's items are the server's to judge", PhotoLifeRules.stands(PhotoLifeStatement("Paris.", listOf(other)), "mine", null))
        assertEquals(listOf("TOK-1/L0/001", "TOK-2/L0/001"), PhotoLifeRules.photos(both, "mine", evidence))
        assertEquals(emptyList<String>(), PhotoLifeRules.photos(both, "mine", null))
        // During a long run: at the first batch, then each time the indexed count doubled; after it, on any change.
        assertEquals(listOf(true, false, true, false, true, false), listOf(Triple(100, null, true), Triple(150, 100, true), Triple(200, 100, true), Triple(0, null, true),
            Triple(150, 100, false), Triple(100, 100, false)).map { PhotoLifeRules.uploadDue(it.first, it.second, it.third) })
    }

    @Test fun photoLinksNameTheirDeviceOrNothing() {
        val answer = "You ate at two places. [2 photos from Lisbon](ai.impo://photos/$device/AAA/L0/001,BBB/L0/001) and [more](ai.impo://photos/) and [raw](ai.impo://photos/CCC/L0/001)."
        assertEquals("an address without a device opens nothing", listOf(
            PhotoLifeRules.PhotoLink("2 photos from Lisbon", device, listOf("AAA/L0/001", "BBB/L0/001")),
            PhotoLifeRules.PhotoLink("more", null, emptyList()), PhotoLifeRules.PhotoLink("raw", null, emptyList())), PhotoLifeRules.photoLinks(answer))
        assertEquals("You ate at two places. 2 photos from Lisbon and more and raw.", PhotoLifeRules.withoutPhotoLinks(answer))
        assertNull(PhotoLifeRules.photoLinkTarget("ai.impo://reply"))
        assertEquals(device, PhotoLifeRules.photoLinkTarget("ai.impo://photos/${device.uppercase()}/X/L0/001")?.first)
        // In a chat reply only this phone's own links open; another device's, an empty one, and any while unregistered are text.
        val other = "11111111-2222-3333-4444-555555555555"
        var registered: String? = device.uppercase()
        val links = ai.impo.ui.PhotoLinks({ registered }) { _, _ -> }
        assertEquals(listOf("AAA/L0/001", "BBB/L0/001"), links.ids("<ai.impo://photos/$device/AAA/L0/001,BBB/L0/001>"))
        assertNull(links.ids("ai.impo://photos/$other/AAA/L0/001"))
        assertNull(links.ids("ai.impo://photos/$device/"))
        assertNull(links.ids("ai.impo://reply"))
        registered = null
        assertNull(links.ids("ai.impo://photos/$device/AAA/L0/001"))
        // A content URI, percent-encoded in the link, comes back whole.
        assertEquals(listOf("content://media/external_primary/images/media/42"),
            PhotoLifeRules.photoLinkTarget("ai.impo://photos/$device/content%3A%2F%2Fmedia%2Fexternal_primary%2Fimages%2Fmedia%2F42")?.second)
    }

    @Test fun aToolResultNamesItsPhotosAndArgumentsKeepTheirTypes() {
        val result = Json.parseToJsonElement("""{"total":2,"photos":[{"asset_id":"AAA"},{"asset_id":"BBB"}],"groups":[{"sample_asset_ids":["CCC"]}],"note":"asset_id"}""")
        assertEquals(setOf("AAA", "BBB", "CCC"), PhotoToolResult.assetIds(result))
        val arguments = PhotoToolResult.arguments(Json.parseToJsonElement("""{"query":"beach","limit":20,"min":0.5,"newest":true,"places":["a"],"none":null}""") as kotlinx.serialization.json.JsonObject)
        assertEquals(mapOf("query" to "beach", "limit" to 20, "min" to 0.5, "newest" to true, "places" to listOf("a"), "none" to null), arguments)
        assertEquals(Json.parseToJsonElement("""{"a":[1,2.5,"x",true,null]}"""), PhotoToolResult.json(mapOf("a" to listOf(1, 2.5, "x", true, null))))
        assertTrue(PhotoDeviceTools.isPersonal("ACC-1", "acc-1")); assertFalse(PhotoDeviceTools.isPersonal(null, "acc-1")); assertFalse(PhotoDeviceTools.isPersonal("", ""))
        assertEquals(9, PhotoDeviceTools.names.size)
    }

    // The model

    private class Knobs { var consent: Boolean? = true; var deviceId: String? = null }
    private class Fixture(val model: PhotoLifeModel, val index: MyPhotosIndex, val fake: () -> FakeInstance, val server: FakeLifeServer, val account: PhotoAccount, val make: () -> PhotoLifeModel)

    private suspend fun fixture(consent: Boolean? = true, knobs: Knobs = Knobs()): Fixture {
        var made: FakeInstance? = null
        val home = Files.createTempDirectory(base.toPath(), "fixture").toFile()
        val index = MyPhotosIndex({ scope -> MyPhotosStorage(MyPhotosStorage.key(scope), File(home, MyPhotosStorage.key(scope))) },
            { _, _, _ -> FakeInstance().also { it.summaryJson = summary(); made = it } }, { it.root.deleteRecursively() })
        val account = PhotoAccount("https://impo.test|clerk:alice", "https://impo.test")
        index.use(account)
        waitFor { made != null }
        made!!.flow.value = IndexingState.Ready(IndexSummary(indexedCount = 1840, isSearchable = true))
        waitFor { index.current.state.isSearchable && index.current.isEnabled }
        val server = FakeLifeServer()
        knobs.consent = consent; knobs.deviceId = device
        val make = { PhotoLifeModel(index, PhotoLifeServices(transport = { if (server.online) server else null }, deviceId = { knobs.deviceId }, aiConsent = { knobs.consent })) }
        val model = make()
        model.use(account)
        return Fixture(model, index, { made!! }, server, account, make)
    }

    private suspend fun waitFor(condition: () -> Boolean) { repeat(1500) { if (condition()) return; delay(2) }; fail("timed out") }

    private fun profile(f: Fixture, tokyoHash: String, other: String? = null) {
        val fields = mutableMapOf<String, List<PhotoLifeStatement>?>("travel" to listOf(PhotoLifeStatement("You spent nine days in Tokyo.", listOf(PhotoLifeEvidenceRef("source-$device", "city:tokyo|jp", tokyoHash)))))
        if (other != null) fields["places"] = listOf(PhotoLifeStatement("You were in Paris.", listOf(PhotoLifeEvidenceRef(other, "city:paris|fr", "aa"))))
        f.server.set(PhotoLifeProfile(status = "ready", fields = fields))
    }

    private suspend fun on(f: Fixture): String {
        f.model.turnOn(); f.model.settle()
        assertTrue(f.model.profileOn)
        val hash = f.model.evidence!!.hash("city:tokyo|jp")!!
        profile(f, hash)
        f.model.refresh(); f.model.settle()
        return hash
    }

    private fun test(body: suspend () -> Unit) = runBlocking(Dispatchers.Main) { body() }

    @Test fun turningOnOpensAnEpochAndSendsTheEvidenceOfNow() = test {
        val f = fixture()
        assertFalse(f.model.profileOn)
        on(f)
        assertEquals(listOf("open 0", "put 1.1"), f.server.calls.take(2))
        val stored = f.server.stored(device)!!
        assertEquals(listOf(1, 1), listOf(stored.epoch, stored.sequence))
        assertEquals(f.model.evidence!!.items.map { it.id }, stored.items.map { it.id })
        assertEquals(listOf("travel"), f.model.statements.fields.map { it.key })
        assertEquals(listOf("TOK-1/L0/001", "TOK-2/L0/001"), f.model.photos(f.model.statements.fields[0].statements[0]))
        // The same evidence again sends nothing.
        f.model.indexChanged(PhotoLifeModel.Change.RunEnded); f.model.settle()
        assertEquals(listOf("put 1.1"), f.server.calls.filter { it.startsWith("put") })
        // Without AI consent nothing is opened, and the reason is shown.
        val refused = fixture(consent = false)
        refused.model.turnOn(); refused.model.settle()
        assertEquals(emptyList<String>(), refused.server.calls); assertFalse(refused.model.profileOn)
        assertEquals(PhotoLifeModel.Phase.Failed(PhotoLifeBlock.ConsentMissing.text), refused.model.phase)
    }

    @Test fun offIsOffAtOnceAlsoWhileAnUploadIsUnderWay() = test {
        val f = fixture()
        on(f)
        val gate = CompletableDeferred<Unit>()
        f.server.putGate = gate
        f.fake().summaryJson = summary(tokyo = 300, fingerprint = "t9", indexed = 2000)
        f.model.indexChanged(PhotoLifeModel.Change.RunEnded)
        waitFor { f.server.waiting == 1 }
        // The person deletes the profile: off in the same call, with the upload still hanging.
        f.model.turnOff()
        assertFalse(f.model.profileOn)
        assertNull(f.model.evidence)
        assertEquals("what rests on this phone is hidden before the server knows", 0, f.model.statements.fields.size)
        assertEquals(1, f.model.statements.hidden)
        assertEquals(PhotoLifeModel.Pending.Withdrawal, f.model.pending)
        f.model.indexChanged(PhotoLifeModel.Change.RunEnded); f.model.indexChanged(PhotoLifeModel.Change.Library)
        gate.complete(Unit)
        f.model.settle()
        assertFalse("the late answer of the upload turns nothing back on", f.model.profileOn)
        assertEquals("no upload after the off", 2, f.server.calls.count { it.startsWith("put") })
        assertEquals("withdraw 1", f.server.calls.last())
        assertEquals(false, f.server.stored(device)?.open)
        assertNull(f.model.pending)
        assertFalse(f.index.storage(f.account.scope).evidenceFile.exists())
    }

    @Test fun aNarrowingHidesWhatRestedOnItWithoutAConnection() = test {
        val f = fixture()
        val hash = on(f)
        assertEquals(1, f.model.statements.fields.size)
        // Offline. The selection shrinks: Tokyo is 1 photo now.
        f.server.online = false
        f.fake().summaryJson = summary(tokyo = 1)
        f.model.indexChanged(PhotoLifeModel.Change.Library)
        assertTrue("suspended in the same call", f.model.suspended)
        assertEquals(0, f.model.statements.fields.size)
        f.model.settle()
        assertFalse(f.model.suspended)
        assertNotEquals(hash, f.model.evidence?.hash("city:tokyo|jp"))
        assertEquals("the statement about 212 photos does not come back for 1 photo", 0, f.model.statements.fields.size)
        assertEquals(PhotoLifeModel.Pending.Upload, f.model.pending)
        // Back online: the pending evidence goes out, one above the watermark.
        f.server.online = true
        f.model.indexChanged(PhotoLifeModel.Change.Foreground); f.model.settle()
        assertEquals("put 1.2", f.server.calls.last { it.startsWith("put") })
        assertNull(f.model.pending)
        f.model.use(null)
    }

    @Test fun deleteProfileForEveryDeviceHidesAtOnceIsKeptOfflineAndNeverErasesAReopenedSource() = test {
        val f = fixture()
        val hash = on(f)
        f.server.add("other", "another-phone", 4)
        profile(f, hash, other = "other")
        f.model.refresh(); f.model.settle()
        assertEquals(listOf("places", "travel"), f.model.statements.fields.map { it.key })
        f.server.online = false
        f.model.eraseEverywhere()
        assertEquals("the other phone's statement is hidden at once too", 0, f.model.statements.fields.size)
        assertEquals(2, f.model.statements.hidden)
        assertEquals(mapOf("source-$device" to 1, "other" to 4), f.model.local.eraseEpochs)
        assertNull("this phone's source is part of the erase", f.model.local.withdrawEpoch)
        f.model.settle()
        assertEquals(PhotoLifeModel.Pending.Withdrawal, f.model.pending)
        // The app restarts: what waits is still there, and still hides.
        f.model.use(null)
        val again = f.make()
        again.use(f.account)
        assertEquals(mapOf("source-$device" to 1, "other" to 4), again.local.eraseEpochs)
        assertEquals(PhotoLifeModel.Pending.Withdrawal, again.pending)
        f.server.online = true
        again.indexChanged(PhotoLifeModel.Change.Foreground); again.settle()
        assertTrue(f.server.calls.contains("erase other@4,source-$device@1"))
        assertEquals(listOf(false, false), listOf(f.server.stored(device)?.open, f.server.stored("another-phone")?.open))
        assertNull(again.local.eraseEpochs); assertNull(again.pending)
        // Turned on again: the old erase arriving once more touches nothing.
        again.turnOn(); again.settle()
        assertEquals(3, f.server.stored(device)?.epoch)
        f.server.erase(mapOf("source-$device" to 1, "other" to 4))
        assertEquals(true, f.server.stored(device)?.open)
        again.use(null)
    }

    @Test fun whatWaitsGoesOutWhenTheServerIsBack() = test {
        PhotoLifeModel.retryStepMillis = 10
        val f = fixture()
        on(f)
        f.server.online = false
        f.model.indexUnavailable()
        f.model.settle()
        assertEquals(PhotoLifeModel.Pending.Withdrawal, f.model.pending)
        assertEquals("the server does not know yet", true, f.server.stored(device)?.open)
        // The server is back. Nothing else happens on the phone.
        f.server.online = true
        waitFor { f.model.pending == null }
        assertEquals(false, f.server.stored(device)?.open)
        assertEquals("withdraw 1", f.server.calls.last { it.startsWith("withdraw") })
        f.model.use(null)
    }

    @Test fun anAccountThatComesBackGetsNoAnswerOfItsEarlierSignIn() = test {
        val f = fixture()
        val bob = PhotoAccount("https://impo.test|clerk:bob", "https://impo.test")
        val gate = CompletableDeferred<Unit>()
        f.server.openGate = gate
        f.model.turnOn()
        waitFor { f.server.waiting == 1 }
        f.model.use(bob)
        f.model.use(f.account)
        assertFalse(f.model.profileOn)
        gate.complete(Unit)
        delay(50); f.model.settle()
        assertFalse("the open of the earlier sign-in turns nothing on in this one", f.model.profileOn)
        assertNull(f.model.evidence)
        assertEquals(emptyList<String>(), f.server.calls.filter { it.startsWith("put") })
        assertEquals(PhotoLifeModel.Phase.Idle, f.model.phase)
        // The server did open the source for that command; this sign-in holds nothing behind it and withdraws it.
        f.model.refresh(); f.model.settle()
        assertEquals(false, f.server.stored(device)?.open)
    }

    @Test fun theServerIsTheRecord() = test {
        val f = fixture()
        on(f)
        // Deleted from another client: off here, with nothing to withdraw.
        f.server.erase(mapOf("source-$device" to 1))
        f.model.refresh(); f.model.settle()
        assertFalse(f.model.profileOn); assertNull(f.model.pending)
        assertEquals(2, f.model.local.epoch)
        // An upload for an epoch the server no longer has open turns the profile off here.
        f.model.turnOn(); f.model.settle()
        assertEquals(3, f.server.stored(device)?.epoch)
        f.server.withdraw(device, 3)
        f.fake().summaryJson = summary(tokyo = 250, fingerprint = "t7")
        f.model.indexChanged(PhotoLifeModel.Change.RunEnded); f.model.settle()
        assertFalse(f.model.profileOn)
        // A higher watermark than this phone remembers: the evidence goes out one above it.
        f.model.turnOn(); f.model.settle()
        assertEquals("put 5.3", f.server.calls.last { it.startsWith("put") })
    }

    @Test fun anAnswersPhotosOpenOnlyForThisPhoneAndTheToolCallsOfItsTurn() = test {
        val f = fixture()
        f.index.runTool("search_photos", emptyMap(), ZoneId.of("UTC"), "call-1") { true }
        assertEquals("the fake tool result names no photo", emptyList<String>(), f.index.photos(listOf("call-1"), listOf("x")))
        f.fake().toolJson = """{"total":2,"photos":[{"asset_id":"AAA/L0/001"},{"asset_id":"BBB/L0/001"}],"groups":[{"sample_asset_ids":["CCC/L0/001"]}]}"""
        f.index.runTool("search_photos", emptyMap(), ZoneId.of("UTC"), "call-2") { true }
        assertEquals(listOf("BBB/L0/001", "CCC/L0/001"), f.index.photos(listOf("call-2"), listOf("BBB/L0/001", "ZZZ/L0/001", "CCC/L0/001")))
        // Turned off or without consent at the end: nothing of the photos leaves.
        assertEquals(MyPhotosIndex.ToolOutcome.Refused("ai_consent_required"), f.index.runTool("count", emptyMap(), ZoneId.of("UTC"), "call-3") { false })
        val other = "11111111-2222-3333-4444-555555555555"
        val text = "Two places. [Lisbon](ai.impo://photos/$device/AAA/L0/001,ZZZ/L0/001) [other phone](ai.impo://photos/$other/AAA/L0/001) [none](ai.impo://photos/)"
        f.server.answer = listOf(PhotoLifeAnswerUpdate("Two", setOf("call-2"), true), PhotoLifeAnswerUpdate(text, setOf("call-2"), false))
        var opened = 0
        assertTrue(f.model.ask("Where did I eat in Lisbon?") { opened++ })
        waitFor { f.model.asked?.working == false }
        assertEquals("Open Main Chat once, after acceptance, not for each streamed delta", 1, opened)
        val asked = f.model.asked!!
        assertEquals("Two places. Lisbon other phone none", asked.answer)
        assertEquals("this phone's link, and only the photos it returned in this turn", listOf(PhotoLifeModel.Asked.Link(0, "Lisbon", listOf("AAA/L0/001"))), asked.photos)
        f.server.answer = listOf(PhotoLifeAnswerUpdate(text, setOf("call-9"), false))
        f.model.ask("Again?")
        waitFor { f.model.asked?.working == false && f.model.asked?.question == "Again?" }
        assertEquals(emptyList<PhotoLifeModel.Asked.Link>(), f.model.asked?.photos)
    }

    @Test fun aPreviousAccountsAcceptedQuestionCannotOpenMainChat() = test {
        val f = fixture()
        val held = CompletableDeferred<Unit>()
        f.server.answerGate = held
        f.server.answer = listOf(PhotoLifeAnswerUpdate("Accepted", emptySet(), false))
        var opened = 0
        assertTrue(f.model.ask("Where did I eat?") { opened++ })
        waitFor { f.server.waiting > 0 }
        f.model.use(null)
        held.complete(Unit)
        delay(20)
        assertEquals(0, opened)
        assertNull(f.model.asked)
    }

    @Test fun aQuestionThatCannotStartSaysWhy() = test {
        val knobs = Knobs()
        val f = fixture(knobs = knobs)
        knobs.consent = null
        assertFalse(f.model.ask("Cats?") { fail("Blocked questions must stay in Photo Recap") })
        assertEquals(PhotoLifeBlock.ConsentUnknown.text, f.model.asked?.failed)
        knobs.consent = true; knobs.deviceId = null
        assertFalse(f.model.ask("Cats?") { fail("Blocked questions must stay in Photo Recap") })
        assertEquals(PhotoLifeBlock.NotConnected.text, f.model.asked?.failed)
        f.model.turnOn()
        assertEquals(PhotoLifeModel.Phase.Failed(PhotoLifeBlock.NotConnected.text), f.model.phase)
    }

    @Test fun signingOutRemovesTheAccountsPhotoDataAndKeepsAnothers() = test {
        val f = fixture()
        on(f)
        val storage = f.index.storage(f.account.scope)
        assertTrue(storage.lifeFile.exists())
        f.index.remove(f.account.scope)
        assertNull(f.index.current.account)
        assertFalse(storage.root.exists())
        assertFalse(f.index.current.isEnabled)
    }

    @Test fun pickedPhotoIsTheLibraryItemOnlyWithItsSizeAndNameOrId() {
        // The Photo Picker of Android 13+ names a local item "<id>.<extension>".
        assertTrue(PhotoAssets.pickedIsItem(1000000034, "1000000034.jpg", 52_100, "PXL_20250601_101500.jpg", 52_100))
        assertTrue(PhotoAssets.pickedIsItem(42, "IMG_0042.JPG", 900, "IMG_0042.JPG", 900))
        assertFalse(PhotoAssets.pickedIsItem(1000000034, "1000000034.jpg", 52_101, "PXL_20250601_101500.jpg", 52_100))
        assertFalse(PhotoAssets.pickedIsItem(1000000034, "1000000035.jpg", 52_100, "PXL_20250601_101500.jpg", 52_100))
        assertFalse(PhotoAssets.pickedIsItem(42, "other.jpg", 900, "IMG_0042.JPG", 900))
        assertFalse(PhotoAssets.pickedIsItem(42, null, 900, "IMG_0042.JPG", 900))
    }
}

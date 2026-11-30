package ai.impo.client

import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.*
import org.junit.Test
import kotlinx.serialization.json.*
import java.time.ZoneId

/** contracts/photo-life.md on Android: the stored profile as text, never as current, always Personal. */
class PhotoLifeTest {
    private val view = """{
      "sources":[
        {"id":"S1","deviceId":"D1","contributorUserId":"U1","status":"open","epoch":3,"sequence":7,"revision":"r","analysisVersion":"v","syncedAt":"2026-11-15T01:00:00.000Z",
         "coverage":{"indexed":1840,"total":5400,"photos":1820,"videos":20,"screenshots":0,"oldest":"2024-08-01","newest":"2026-11-14","scope":"recent","access":"limited","people":false,"places":false,"complete":false}},
        {"id":"S0","deviceId":"D0","contributorUserId":"U1","status":"withdrawn","epoch":4,"sequence":9,"revision":null,"analysisVersion":null,"coverage":null,"syncedAt":null}],
      "profile":{"status":"ready","stale":false,"generatedAt":"2026-11-15T01:01:00.000Z","basis":[{"sourceId":"S1","epoch":3,"revision":"r"}],"hidden":0,
        "summary":{"text":"Your photos show tennis and a trip to Tokyo.","evidence":[{"source":"S1","item":"city:tokyo|jp","hash":"01"}]},
        "fields":{"home":null,"places":null,"travel":[{"text":"You spent nine days in Tokyo.","evidence":[{"source":"S1","item":"city:tokyo|jp","hash":"01"},{"source":"S1","item":"gone","hash":"02"}]}],
          "interests":[{"text":"You play tennis.","evidence":[{"source":"S1","item":"interest:tennis","hash":"03"}]}],"food":null,"routines":null,"pets":null,"social":null,"recent":null}},
      "evidence":{"S1":{"city:tokyo|jp":{"kind":"place","title":"Tokyo, JP","text":"Tokyo, JP: 212 photos on 9 days","photos":212,"hash":"01"},"interest:tennis":{"kind":"interest","title":"Tennis","text":"Tennis: 14 days with photos","photos":37,"hash":"03"}}}
    }"""
    private fun decoded(json: String = view) = ProtocolJson.decodeFromString(PhotoLife.serializer(), json)
    private val utc = ZoneId.of("UTC")

    @Test fun theProfileIsStatementsWithTheTextOfTheirEvidenceInTheSharedOrder() {
        val shown = PhotoLifeText.shown(decoded(), utc)
        assertEquals(listOf("travel" to "Travel", "interests" to "Interests"), shown.sections.map { it.key to it.title })
        assertEquals(listOf(PhotoLifeLine("You spent nine days in Tokyo.", listOf("Tokyo, JP: 212 photos on 9 days"))), shown.sections[0].statements)
        assertEquals(PhotoLifeLine("Your photos show tennis and a trip to Tokyo.", listOf("Tokyo, JP: 212 photos on 9 days")), shown.summary)
        assertEquals(2, shown.count)
        assertFalse(shown.empty)
        assertNull(shown.state)
        // No index here: what the iPhone covers and when it last synced, never that this is current. A tombstone is no source.
        assertEquals(listOf("Your iPhone · 1,840 photos indexed · recent photos only · only the photos you selected · indexing is not finished · last synced Nov 15, 2026"), shown.sources)
    }

    @Test fun theStateLineSaysWhenTheProfileIsBeingWrittenOlderThanThePhotosFailedOrPartlyHidden() {
        fun state(profile: String) = PhotoLifeText.shown(decoded("""{"sources":[{"id":"S1","deviceId":"D1","status":"open","epoch":1}],"profile":$profile}"""), utc).state
        val statement = """"fields":{"travel":[{"text":"x","evidence":[]}]}"""
        assertEquals("Impo is writing your profile.", state("""{"status":"running"}"""))
        assertEquals("Impo is updating this with newer photos.", state("""{"status":"pending",$statement}"""))
        assertEquals("The last update failed. What you see is from before.", state("""{"status":"failed",$statement}"""))
        assertEquals("Impo couldn't write your profile. Try again in Impo on iPhone.", state("""{"status":"failed"}"""))
        assertEquals("Your photos changed since this was written. An update is on its way.", state("""{"status":"ready","stale":true,$statement}"""))
        assertEquals("1 statement is hidden because the photos behind it changed.", state("""{"status":"ready","hidden":1,$statement}"""))
        assertEquals("3 statements are hidden because the photos behind them changed.", state("""{"status":"ready","hidden":3,$statement}"""))
    }

    @Test fun withoutAnOpenSourceThereIsNothingToShow() {
        assertTrue(PhotoLifeText.shown(decoded("{}"), utc).empty)
        val withdrawn = PhotoLifeText.shown(decoded("""{"sources":[{"id":"S1","deviceId":"D1","status":"withdrawn","epoch":4}],"profile":{"status":"none"}}"""), utc)
        assertTrue(withdrawn.empty); assertEquals(emptyList<String>(), withdrawn.sources)
        val two = PhotoLifeText.shown(decoded("""{"sources":[{"id":"S1","deviceId":"D1","status":"open","epoch":1,"coverage":{"indexed":1,"scope":"all","access":"full","complete":true}},{"id":"S2","deviceId":"D2","status":"open","epoch":1}]}"""), utc)
        assertEquals(listOf("iPhone 1 · 1 photo indexed · not synced yet", "iPhone 2 · no photos sent yet · not synced yet"), two.sources)
    }

    @Test fun thePhotoLifeRoutesAreAlwaysPersonalAndDeleteIsByTheEpochsSeen() = runBlocking {
        assertFalse(ownerHeaderApplies(listOf("photo-life")))
        assertFalse(ownerHeaderApplies(listOf("photo-life", "erase")))
        assertTrue(ownerHeaderApplies(listOf("family", "albums")))
        assertEquals("photoLife", syncResourceForRead(listOf("photo-life"), emptyMap()))
        assertTrue("photoLife" in SyncResources)
        assertEquals("""{"epochs":{"S1":3}}""", PhotoLifeText.eraseBody(decoded()).toString())
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setHeader("Content-Type", "application/json").setBody(view))
            server.enqueue(MockResponse().setHeader("Content-Type", "application/json").setBody("""{"sources":[{"id":"S1","deviceId":"D1","status":"withdrawn","epoch":4}],"profile":{"status":"none"}}"""))
            // The client acts for a Family; these two requests still go as the person.
            val client = ImpoClient(server.url("/").toString(), StaticTokenProvider("token", "alice"), true).forOwner("11111111-2222-3333-4444-555555555555")
            val read = client.photoLife()
            assertEquals(3, read.sources.first().epoch)
            val first = server.takeRequest()
            assertEquals("/api/v1/photo-life", first.path); assertNull(first.getHeader(OWNER_HEADER))
            val erased = client.erasePhotoLife(read)
            assertFalse(erased.sources.single().isOpen)
            val second = server.takeRequest()
            assertEquals("POST", second.method); assertEquals("/api/v1/photo-life/erase", second.path); assertNull(second.getHeader(OWNER_HEADER))
            assertEquals("""{"epochs":{"S1":3}}""", second.body.readUtf8())
        }
    }

    @Test fun thePhoneTurnsItsSourceOnSendsEvidenceAndReadsA409AsTheSourceOfNow() = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setHeader("Content-Type", "application/json").setBody("""{"outcome":"opened","source":{"id":"S1","deviceId":"D1","status":"open","epoch":4,"sequence":7}}"""))
            server.enqueue(MockResponse().setResponseCode(409).setHeader("Content-Type", "application/json").setBody("""{"error":{"code":"stale_evidence","message":"m"},"source":{"id":"S1","deviceId":"D1","status":"open","epoch":4,"sequence":9}}"""))
            server.enqueue(MockResponse().setResponseCode(403).setHeader("Content-Type", "application/json").setBody("""{"error":{"code":"ai_consent_required","message":"m"}}"""))
            server.enqueue(MockResponse().setHeader("Content-Type", "application/json").setBody("""{"sources":[{"id":"S1","deviceId":"D1","status":"withdrawn","epoch":5}]}"""))
            server.enqueue(MockResponse().setHeader("Content-Type", "application/json").setBody("""{"sources":[]}"""))
            val client = ImpoClient(server.url("/").toString(), StaticTokenProvider("token", "alice"), true).forOwner("11111111-2222-3333-4444-555555555555")
            val device = "aaaaaaaa-bbbb-cccc-dddd-eeeeeeeeeeee"
            val opened = client.openPhotoLifeSource(device, expectedEpoch = 3, commandId = "c1")
            assertEquals("opened", opened.outcome); assertEquals(4, opened.source?.epoch)
            val open = server.takeRequest()
            assertEquals("POST", open.method); assertEquals("/api/v1/photo-life/sources/$device/open", open.path); assertNull(open.getHeader(OWNER_HEADER))
            assertEquals("""{"expectedEpoch":3,"commandId":"c1"}""", open.body.readUtf8())
            val coverage = PhotoLifeCoverage(indexed = 2, photos = 2, scope = "chosen", access = "full", places = true, complete = true)
            val items = listOf(PhotoLifeEvidenceItem("interest:tennis", "interest", "Tennis", "Tennis: 2 days", 2, "0123456789abcdef"))
            val evidence = PhotoLifeEvidence(4, 8, PhotoLifeEvidence.revision("v1", coverage, items), analysisVersion = "v1", coverage = coverage, items = items)
            val stale = client.putPhotoLifeEvidence(device, evidence)
            assertEquals("stale_evidence", stale.outcome); assertEquals(9, stale.source?.sequence)
            val put = server.takeRequest()
            assertEquals("PUT", put.method); assertEquals("/api/v1/photo-life/sources/$device", put.path)
            // Only the fields the server takes; an unknown total, oldest or newest is left out.
            val body = ProtocolJson.parseToJsonElement(put.body.readUtf8()).jsonObject
            assertEquals(setOf("epoch", "sequence", "revision", "schemaVersion", "analysisVersion", "coverage", "items"), body.keys)
            assertEquals(setOf("indexed", "photos", "videos", "screenshots", "scope", "access", "people", "places", "complete"), body.getValue("coverage").jsonObject.keys)
            val refused = runCatching { client.putPhotoLifeEvidence(device, evidence) }.exceptionOrNull() as ApiException
            assertEquals("ai_consent_required", refused.code); server.takeRequest()
            assertFalse(client.withdrawPhotoLifeSource(device, 4).sources.single().isOpen)
            val withdraw = server.takeRequest()
            assertEquals("DELETE", withdraw.method); assertEquals("/api/v1/photo-life/sources/$device?epoch=4", withdraw.path)
            client.erasePhotoLife(mapOf("S1" to 4, "S2" to 1))
            assertEquals("""{"epochs":{"S1":4,"S2":1}}""", server.takeRequest().body.readUtf8())
        }
    }

    @Test fun theRevisionIsTheSha256OfTheContentWithSortedKeysAndWithoutTheEpochOrSequence() {
        val coverage = PhotoLifeCoverage(indexed = 1, photos = 1, scope = "recent", access = "limited")
        val items = listOf(PhotoLifeEvidenceItem("home", "place", "Home", "Home: Oakland", 1, "00ff00ff00ff00ff"))
        val canonical = String(PhotoLifeEvidence.canonical("v", coverage, items))
        assertEquals("""{"analysisVersion":"v","coverage":{"access":"limited","complete":false,"indexed":1,"people":false,"photos":1,"places":false,"scope":"recent","screenshots":0,"videos":0},"items":[{"hash":"00ff00ff00ff00ff","id":"home","kind":"place","photos":1,"text":"Home: Oakland","title":"Home"}],"schemaVersion":1}""", canonical)
        assertEquals(64, PhotoLifeEvidence.revision("v", coverage, items).length)
        assertNotEquals(PhotoLifeEvidence.revision("v", coverage, items), PhotoLifeEvidence.revision("v", coverage.copy(indexed = 2), items))
    }

    @Test fun sensitiveSubjectsMatchTheSharedFixture() {
        val fixture = ProtocolJson.parseToJsonElement(java.io.File("../../contracts/fixtures/photo-life-sensitive.json").readText()).jsonObject
        assertEquals(fixture.getValue("prefixes").jsonArray.map { it.jsonPrimitive.content }, PhotoLifeSensitive.prefixes)
        assertEquals(fixture.getValue("words").jsonArray.map { it.jsonPrimitive.content }.toSet(), PhotoLifeSensitive.words)
        val cases = fixture.getValue("cases").jsonArray.map { it.jsonObject }
        assertTrue(cases.isNotEmpty())
        for (case in cases) assertEquals(case.toString(), case.getValue("sensitive").jsonPrimitive.boolean, PhotoLifeSensitive.matches(case.getValue("text").jsonPrimitive.content))
    }
}

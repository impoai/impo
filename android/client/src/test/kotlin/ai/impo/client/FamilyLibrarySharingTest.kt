package ai.impo.client

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.double
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.*
import org.junit.Test
import java.time.Instant
import java.util.UUID

/**
 * Sharing one's own photos with the Family (contracts/family-everyday.md, Shared photos); the same cases as iOS
 * FamilyEverydayTests (routes, the plan, chosen photos) and FamilyChosenPhotosTests (the queue, the card's words).
 */
class FamilyLibrarySharingTest {
    private val familyId = "7b0f4d36-5b8a-4f53-9d1e-0c4c2b8b9a11"
    private fun client(server: MockWebServer) = ImpoClient(server.url("/").toString(), StaticTokenProvider("t", "lin"), true, owner = familyId)
    private fun body(request: okhttp3.mockwebserver.RecordedRequest) = ProtocolJson.parseToJsonElement(request.body.readUtf8()).jsonObject

    @Test fun routesAndTheSetting() = runBlocking {
        MockWebServer().use { server ->
            val api = client(server)
            server.enqueue(MockResponse().setBody("""{"range":"recent","from":"2026-08-18T00:00:00.000Z","removed":0}"""))
            assertEquals(FamilyPhotoSharing.Recent, api.setFamilyPhotoSharing(FamilyPhotoSharing.Recent))
            val set = server.takeRequest()
            assertEquals("PUT /api/v1/family/library/sharing", "${set.method} ${set.path}")
            assertEquals("every call names the Family", familyId, set.getHeader(OWNER_HEADER))
            assertEquals("recent", body(set)["range"]!!.jsonPrimitive.content)

            server.enqueue(MockResponse().setBody("""{"range":"recent","from":"2026-08-18T00:00:00.000Z","assets":[{"assetId":"A/1","id":"p1"},{"assetId":"A/2","id":"p2"}]}"""))
            val mine = api.myFamilyLibrary("lib-1")
            assertEquals("only this phone's library", "library=lib-1", server.takeRequest().requestUrl!!.encodedQuery)
            assertEquals(FamilyPhotoSharing.Recent, mine.range); assertEquals(setOf("A/1", "A/2"), mine.assetIds)
            assertEquals(Instant.parse("2026-08-18T00:00:00Z"), mine.from)
            server.enqueue(MockResponse().setBody("""{"range":"all","from":null,"assets":[]}"""))
            val all = api.myFamilyLibrary("lib-1"); server.takeRequest()
            assertEquals(FamilyPhotoSharing.All, all.range); assertNull(all.from)
            server.enqueue(MockResponse().setBody("""{"range":"chosen","from":null,"assets":[{"assetId":"A/9","id":"p9"}]}"""))
            val chosen = api.myFamilyLibrary("lib-1"); server.takeRequest()
            assertEquals(FamilyPhotoSharing.Chosen, chosen.range); assertFalse(chosen.range.followsLibrary)
            server.enqueue(MockResponse().setBody("""{"range":"weekly","from":null,"assets":[]}"""))
            assertThrows(ProtocolException::class.java) { runBlocking { api.myFamilyLibrary("lib-1") } }; server.takeRequest()

            server.enqueue(MockResponse().setBody("""{"stored":2}"""))
            val taken = Instant.ofEpochSecond(1_763_400_000)
            assertEquals(2, api.addFamilyLibraryPhotos(listOf(
                FamilyLibraryUpload("p3", "A/3", "t3", 640, 480, taken, 39.99, 116.39, "Olympic Park"),
                FamilyLibraryUpload("p4", "A/4", "t4", 480, 640, null, null, null, null),
            ), "lib-1"))
            val add = server.takeRequest()
            assertEquals("POST /api/v1/family/library", "${add.method} ${add.path}")
            val sent = body(add)
            assertEquals("lib-1", sent["library"]!!.jsonPrimitive.content)
            val photos = sent["photos"]!!.jsonArray.map { it.jsonObject }
            assertEquals("Olympic Park", photos[0]["place"]!!.jsonPrimitive.content)
            assertEquals(FamilyDates.string(taken), photos[0]["takenAt"]!!.jsonPrimitive.content)
            assertEquals(116.39, photos[0]["longitude"]!!.jsonPrimitive.double, 0.0)
            assertEquals("no time, place or coordinates, no fields", setOf("id", "assetId", "thumbnailId", "thumbnailWidth", "thumbnailHeight"), photos[1].keys)

            server.enqueue(MockResponse().setBody("""{"removed":1}"""))
            assertEquals(1, api.removeFamilyLibraryPhotos(listOf("A/1"), "lib-1"))
            val remove = body(server.takeRequest())
            assertEquals(listOf("A/1"), remove["assetIds"]!!.jsonArray.map { it.jsonPrimitive.content })
            assertEquals("lib-1", remove["library"]!!.jsonPrimitive.content)

            server.enqueue(MockResponse().setBody("""{"removed":1}"""))
            api.removeFamilyLibraryPhoto("p9")
            val one = server.takeRequest()
            assertEquals("DELETE /api/v1/family/library/p9", "${one.method} ${one.path}")
            // A range would share the photo again: the server refuses, and the refusal reaches the screen.
            server.enqueue(MockResponse().setResponseCode(409).setBody("""{"error":{"code":"photos_not_chosen","message":"Only chosen photos are removed one by one.","retryable":false}}"""))
            val refused = assertThrows(ApiException::class.java) { runBlocking { api.removeFamilyLibraryPhoto("p9") } }
            assertEquals(409, refused.statusCode); assertEquals("photos_not_chosen", refused.code)
        }
    }

    @Test fun theRowSendsBothCoordinatesOrNeitherAndAShortPlace() {
        val row = FamilyLibraryUpload("p", "A", "t", 1, 1, null, 39.9, null, "x".repeat(260)).json
        assertNull(row["latitude"]); assertNull(row["longitude"])
        assertEquals(200, row["place"]!!.jsonPrimitive.content.length)
        assertNull("an empty place is no field", FamilyLibraryUpload("p", "A", "t", 1, 1, null, null, null, "").json["place"])
    }

    @Test fun thePlanRemovesWhatIsGoneAndAddsNewestFirst() {
        val day = 86_400L; val now = Instant.ofEpochSecond(1_763_400_000)
        val plan = FamilyLibraryPlan.plan(listOf(FamilyLibraryPlan.Asset("old", now.minusSeconds(9 * day)), FamilyLibraryPlan.Asset("new", now),
            FamilyLibraryPlan.Asset("kept", now.minusSeconds(day)), FamilyLibraryPlan.Asset("undated", null)), setOf("kept", "gone"))
        assertEquals(listOf("gone"), plan.remove)
        assertEquals("newest first", listOf("new", "old", "undated"), plan.add.map { it.id })
    }

    @Test fun chosenPhotosQueueWhatIsNewAndRemoveWhatIsNoLongerPicked() {
        // Done (or Choose again): queues what is newly picked (in order, once), removes shared ones no longer picked,
        // and drops queued ones no longer picked; the queue uploads what is not shared yet.
        assertEquals(FamilyChosenPhotos.Change(listOf("q1", "n1", "n2"), listOf("s2")),
            FamilyChosenPhotos.apply(listOf("s1", "q1", "n1", "n2", "n1"), setOf("s1", "s2"), listOf("q1", "q2")))
        assertEquals("nothing picked removes everything", FamilyChosenPhotos.Change(emptyList(), listOf("s1")), FamilyChosenPhotos.apply(emptyList(), setOf("s1"), listOf("q1")))
        val pending = FamilyChosenPhotos.pending(listOf("q1", "s1", "n1"), setOf("s1"))
        assertEquals(listOf("q1", "n1"), pending.upload); assertEquals(listOf("s1"), pending.done)
        // Add photos (Android's picker cannot show what is shared): the picks join; nothing is removed.
        assertEquals(FamilyChosenPhotos.Change(listOf("q1", "q2", "n1"), emptyList()),
            FamilyChosenPhotos.add(listOf("s1", "n1", "q1", "n1"), setOf("s1", "s2"), listOf("q1", "q2")))
    }

    @Test fun theSettingAndWhatFollowsTheLibrary() {
        assertEquals(FamilyPhotoSharing.Year, FamilyPhotoSharing.of("year"))
        assertTrue(FamilyPhotoSharing.Year.followsLibrary); assertTrue(FamilyPhotoSharing.All.followsLibrary)
        assertFalse(FamilyPhotoSharing.Chosen.followsLibrary); assertFalse(FamilyPhotoSharing.Off.followsLibrary)
        assertEquals("a server from before photo sharing", FamilyPhotoSharing.Off, FamilyPhotoSharing.of(null))
        val family = ProtocolJson.decodeFromString(Family.serializer(), """{"id":"f","name":"Lins","role":"member","owner":{"userId":"u","name":"Lin","imageUrl":null,"self":false},"members":2,"pending":0,"photoSharing":"chosen"}""")
        assertEquals(FamilyPhotoSharing.Chosen, FamilyPhotoSharing.of(family.photoSharing))
    }

    private class MemoryStore : FamilyChosenQueue.Store {
        val values = linkedMapOf<String, String>()
        override fun read(name: String) = values[name]
        override fun write(name: String, value: String?) { if (value == null) values.remove(name) else values[name] = value }
        override fun names() = values.keys.toList()
    }

    /** The queue keeps the order picked, per account and Family, and empties to nothing; signing out removes the account's. */
    @Test fun theQueueIsPerAccountAndFamilyInTheOrderPicked() {
        val store = MemoryStore(); val queue = FamilyChosenQueue(store)
        val alice = "https://api.impo.ai|clerk:alice"; val bob = "https://api.impo.ai|clerk:bob"
        val a = "content://media/external_primary/images/media/"
        queue.write(listOf("${a}2", "${a}1", "${a}3"), alice, "lins")
        assertEquals(listOf("${a}2", "${a}1", "${a}3"), queue.read(alice, "lins"))
        assertEquals("another Family's queue is its own", emptyList<String>(), queue.read(alice, "smiths"))
        assertEquals("the Family id in any case", queue.read(alice, "lins"), queue.read(alice, "LINS"))
        queue.remove(listOf("${a}1", "unknown"), alice, "lins")
        assertEquals(listOf("${a}2", "${a}3"), queue.read(alice, "lins"))
        queue.remove(listOf("${a}2", "${a}3"), alice, "lins")
        assertTrue("an empty queue leaves nothing behind", store.values.isEmpty())
        assertFalse("the entry names no account", FamilyChosenQueue.name(alice, "lins").contains("alice"))

        queue.write(listOf("${a}7"), alice, "lins"); queue.write(listOf("${a}8"), alice, "smiths"); queue.write(listOf("${a}9"), bob, "lins")
        queue.forget(alice)
        assertEquals(emptyList<String>(), queue.read(alice, "lins")); assertEquals(emptyList<String>(), queue.read(alice, "smiths"))
        assertEquals("another account keeps its own", listOf("${a}9"), queue.read(bob, "lins"))
    }

    /** One id per device for this app, a UUID the server takes, and nothing of the device id in it. */
    @Test fun thisPhoneNamesItsLibraryOnce() {
        val device = "9f3a6c1b2d4e5f60"
        val id = FamilyPhotoLibraryId.of(device)!!
        assertEquals(id, UUID.fromString(id).toString())
        assertEquals("the same on every read, so a reinstall finds its photos", id, FamilyPhotoLibraryId.of(device))
        assertNotEquals("another phone, another library", id, FamilyPhotoLibraryId.of("0123456789abcdef"))
        assertEquals(8, UUID.fromString(id).version()); assertEquals(2, UUID.fromString(id).variant())
        assertFalse(id.replace("-", "").contains(device))
        assertNull(FamilyPhotoLibraryId.of(" ")); assertNull(FamilyPhotoLibraryId.of(null))
    }

    @Test fun photosOnlyAndThumbnailSizes() {
        assertTrue(FamilyLibraryRules.isScreenshot("Pictures/Screenshots/", "IMG_1.png"))
        assertTrue(FamilyLibraryRules.isScreenshot("DCIM/Screenshots/", "photo.jpg"))
        assertTrue(FamilyLibraryRules.isScreenshot(null, "Screenshot_20261120-101010.png"))
        assertFalse(FamilyLibraryRules.isScreenshot("DCIM/Camera/", "PXL_20261120_101010.jpg"))
        assertFalse("a folder that only starts with the word", FamilyLibraryRules.isScreenshot("Pictures/Screenshots from work 2/", "a.jpg"))

        assertEquals(640 to 480, FamilyLibraryRules.thumbnailSize(4032, 3024))
        assertEquals(480 to 640, FamilyLibraryRules.thumbnailSize(3024, 4032))
        assertEquals("never larger than the photo", 300 to 200, FamilyLibraryRules.thumbnailSize(300, 200))
        assertEquals(640 to 1, FamilyLibraryRules.thumbnailSize(10_000, 10))
        assertEquals(4, FamilyLibraryRules.sampleSize(4032, 3024))
        assertEquals(1, FamilyLibraryRules.sampleSize(1200, 900))
        assertEquals(1, FamilyLibraryRules.sampleSize(300, 200))
        val (north, east) = FamilyLibraryRules.exifCoordinates("39/1,59/1,3123/100", "N", "116/1,23/1,2716/100", "E")!!
        assertEquals(39.99200833, north, 1e-8); assertEquals(116.39087778, east, 1e-8)
        val (south, west) = FamilyLibraryRules.exifCoordinates("33/1,52/1,0/1", "S", "151/1,12/1,30/1", "W")!!
        assertTrue(south < 0 && west < 0)
        assertNull("no reference, no place", FamilyLibraryRules.exifCoordinates("39/1,59/1,0/1", null, "116/1,23/1,0/1", "E"))
        assertNull("both or neither", FamilyLibraryRules.exifCoordinates("39/1,59/1,0/1", "N", null, null))
        assertNull(FamilyLibraryRules.exifCoordinates("39/0,59/1,0/1", "N", "116/1,23/1,0/1", "E"))
        assertNull(FamilyLibraryRules.exifCoordinates("95/1,0/1,0/1", "N", "116/1,23/1,0/1", "E"))
        assertEquals("39.993,116.391", FamilyLibraryRules.placeCell(39.99312, 116.39088))
        assertEquals("a cell is about 100 m", FamilyLibraryRules.placeCell(39.9931, 116.3911), FamilyLibraryRules.placeCell(39.9934, 116.3914))
    }

    /** Picked photos upload at once, ranges over Wi-Fi; the card says which, and a range after chosen photos warns. */
    @Test fun theCardSaysWhatEachChoiceShares() {
        assertTrue(FamilyPhotoSharingText.upload("The Lins", chosen = true).contains("each photo you pick"))
        assertTrue(FamilyPhotoSharingText.upload("The Lins", chosen = true).contains("upload right away"))
        assertTrue(FamilyPhotoSharingText.upload("The Lins", chosen = false).contains("over Wi-Fi"))
        assertFalse("a phone, not an iPhone", FamilyPhotoSharingText.upload("The Lins", chosen = false).contains("iPhone"))
        assertEquals("Only the photos you pick.", FamilyPhotoSharingText.rangeDetail(FamilyPhotoSharing.Chosen))
        assertEquals("1 photo shared", FamilyPhotoSharingText.chosenLine(FamilyLibraryStatus.Shared(1)))
        assertEquals("3 photos shared", FamilyPhotoSharingText.chosenLine(FamilyLibraryStatus.Shared(3)))
        assertNull(FamilyPhotoSharingText.chosenLine(FamilyLibraryStatus.Working(0, 2)))
        assertEquals("Share the last 3 months", FamilyPhotoSharingText.automaticAction(FamilyPhotoSharing.Recent))
        assertEquals("Impo shares a small copy from the last 3 months with The Lins, then every new photo you take. Chosen photos taken before that are removed.",
            FamilyPhotoSharingText.automaticWarning(FamilyPhotoSharing.Recent, "The Lins"))
        assertFalse("all photos removes nothing", FamilyPhotoSharingText.automaticWarning(FamilyPhotoSharing.All, "The Lins").contains("removed"))

        assertEquals("Sharing photos… 2 of 5 Only the photos you let Impo see are shared.",
            FamilyPhotoSharingText.statusLine(FamilyLibraryStatus.Working(2, 5), limited = true, chosen = false))
        assertNull("chosen photos say their count beside the choice", FamilyPhotoSharingText.statusLine(FamilyLibraryStatus.Shared(4), limited = true, chosen = true))
        assertEquals("4 photos shared.", FamilyPhotoSharingText.statusLine(FamilyLibraryStatus.Shared(4), limited = false, chosen = false))
        assertEquals("Waiting for Wi-Fi to share your photos.", FamilyPhotoSharingText.statusLine(FamilyLibraryStatus.WaitingForWiFi, limited = false, chosen = false))
        assertNull(FamilyPhotoSharingText.statusLine(FamilyLibraryStatus.NeedsAccess, limited = false, chosen = false))

        assertNull(FamilyPhotoSharingText.skipped(3, 3))
        assertTrue(FamilyPhotoSharingText.skipped(3, 1)!!.startsWith("2 of the items you picked aren't shared"))
        assertTrue(FamilyPhotoSharingText.skipped(2, 1)!!.startsWith("1 of the items you picked isn't shared"))
        assertEquals("Impo can't read 1 photo you chose yet.", FamilyPhotoSharingText.unreadable(1))
    }

    /** The Google Play build reads no photo library: the card says where sharing is, or what the person shares from elsewhere. */
    @Test fun aBuildWithoutThePhotoLibrarySaysWhereSharingIs() {
        val play = FamilyPhotoSharingText.elsewhere(FamilyPhotoSharing.Off, apk = false)
        assertTrue(play.contains("Impo on iPhone or Impo for Android from impo.ai"))
        assertTrue(FamilyPhotoSharingText.elsewhere(FamilyPhotoSharing.Off, apk = true).contains("Android 10"))
        assertTrue(FamilyPhotoSharingText.elsewhere(FamilyPhotoSharing.Chosen, apk = false).contains("the photos you chose"))
        assertTrue(FamilyPhotoSharingText.elsewhere(FamilyPhotoSharing.Year, apk = false).contains("from the last year, then every new photo"))
    }
}

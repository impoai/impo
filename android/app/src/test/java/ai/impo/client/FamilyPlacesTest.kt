package ai.impo.client

import ai.impo.*

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.double
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.*
import org.junit.Test
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset
import java.util.Locale
import java.util.UUID

class FamilyPlacesTest {
    @get:org.junit.Rule val translations: org.junit.rules.TestRule = ai.impo.TestAppCatalog()
    private val familyId = "7b0f4d36-5b8a-4f53-9d1e-0c4c2b8b9a11"
    private fun client(server: MockWebServer, owner: String? = null) = ImpoClient(server.url("/").toString(), StaticTokenProvider("t", "lin"), true, owner = owner)
    private val start: Instant = Instant.ofEpochSecond(1_763_000_000)

    @Test fun manualLocationIsSeparateFromDeviceReports() = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setBody("""{"members":[{"person":{"userId":"u1","name":"Lin","self":true},"role":"owner","sharing":false,"locationControl":{"point":null}},{"person":{"userId":"u2","name":"Leo","self":false},"role":"member","sharing":false}]}"""))
            server.enqueue(MockResponse().setBody("""{"point":{"latitude":0,"longitude":-73.1,"at":"2026-12-19T10:00:00.000Z"}}"""))
            val api = client(server, familyId)
            val members = api.familyLocations()
            server.takeRequest()
            assertNotNull(members[0].locationControl)
            assertNull(members[0].location)
            assertNull(members[1].locationControl)
            val point = requireNotNull(GroupCoordinate.parse("0, -73.1"))
            assertEquals(point, GroupCoordinate.parse(point.text))
            for (invalid in listOf("", "1,", "-90.1,0", "0,181", "NaN,0", "0,1,2")) assertNull(GroupCoordinate.parse(invalid))
            assertEquals(point, api.setFixedGroupLocation(point).point)
            val write = server.takeRequest()
            assertEquals("PUT /api/v1/family/locations/fixed", "${write.method} ${write.path}")
            assertEquals(familyId, write.getHeader(OWNER_HEADER))
            val body = ProtocolJson.parseToJsonElement(write.body.readUtf8()).jsonObject
            assertEquals(setOf("point"), body.keys)
            assertEquals(setOf("latitude", "longitude"), body.getValue("point").jsonObject.keys)
        }
    }

    @Test fun latestPointsAndReports() = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setBody("""{"members":[{"person":{"userId":"u1","name":"Lin","imageUrl":null,"self":true},"role":"owner","sharing":true,"location":{"latitude":39.99,"longitude":116.39,"accuracy":12.5,"at":"2026-11-17T10:00:00.000Z","place":"Olympic Park, Chaoyang"}},{"person":{"userId":"u2","name":"Leo","imageUrl":null,"self":false},"role":"member","sharing":false,"location":null}]}"""))
            server.enqueue(MockResponse().setBody("""{"stored":1}"""))
            val api = client(server)
            val members = api.familyLocations()
            val read = server.takeRequest()
            assertEquals("GET /api/v1/family/locations", "${read.method} ${read.path}")
            assertNull("the account client sends no Impo-Owner: points go to every Family", read.getHeader(OWNER_HEADER))
            assertEquals(listOf("u1", "u2"), members.map { it.id })
            assertTrue(members[0].person.self)
            assertEquals(12.5, members[0].location!!.accuracy, 0.0)
            assertNotNull(members[0].location!!.instant)
            assertEquals(listOf(true, false), members.map { it.sharing })
            assertNull("no report yet", members[1].location)

            val at = Instant.ofEpochSecond(1_763_000_000)
            assertEquals(1, api.reportFamilyLocations(listOf(FamilyLocationPoint("p1", 39.99, 116.39, -1.0, at, place = "Home", named = true),
                FamilyLocationPoint("p2", 39.99, 116.39, 5.0, at, named = true))))
            val report = server.takeRequest()
            assertEquals("POST /api/v1/family/locations", "${report.method} ${report.path}")
            val points = ProtocolJson.parseToJsonElement(report.body.readUtf8()).jsonObject["points"]!!.jsonArray.map { it.jsonObject }
            assertEquals("p1", points[0]["id"]!!.jsonPrimitive.content)
            assertEquals(39.99, points[0]["latitude"]!!.jsonPrimitive.double, 0.0)
            assertEquals("an invalid accuracy is sent as 0, never negative", 0.0, points[0]["accuracy"]!!.jsonPrimitive.double, 0.0)
            assertEquals(FamilyDates.string(at), points[0]["at"]!!.jsonPrimitive.content)
            assertEquals("2025-11-13T02:13:20.000Z", points[0]["at"]!!.jsonPrimitive.content)
            assertEquals("Home", points[0]["place"]!!.jsonPrimitive.content)
            assertNull("no place, no field", points[1]["place"])
        }
    }

    @Test fun replyMapUsesOnlyTheCompletedReplyAndItsVisiblePlaces() = runBlocking {
        val labels = listOf("Pike Place Market, Seattle", "Café A+B & Co, Seattle")
        val links = labels.joinToString("\n") { "- [$it](ai.impo://map)" }
        val pieces = familyReplyPieces("Two stops.\n\n$links\n\nWalk.")
        assertEquals(listOf(FamilyReplyPiece.Text("Two stops."), FamilyReplyPiece.Map(labels), FamilyReplyPiece.Text("Walk.")), pieces)
        for (invalid in listOf("~~~\n$links\n~~~", "See [Seattle](ai.impo://map)", "[X|Y](ai.impo://map)", "[37,-122](ai.impo://map)")) {
            assertEquals(listOf(FamilyReplyPiece.Text(invalid)), familyReplyPieces(invalid))
        }
        assertEquals("https://www.google.com/maps/search/?api=1&query=Caf%C3%A9%20A%2BB%20%26%20Co%2C%20Seattle", googleMapsSearch(labels[1]))
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setHeader("Content-Type", "image/png").setBody("PNG"))
            val api = client(server, owner = familyId)
            assertArrayEquals("PNG".toByteArray(), api.replyMap("answer", labels))
            val call = server.takeRequest()
            assertEquals("POST /api/v1/messages/answer/map", "${call.method} ${call.path}")
            assertEquals(familyId, call.getHeader(OWNER_HEADER))
            assertEquals(labels, ProtocolJson.parseToJsonElement(call.body.readUtf8()).jsonObject["places"]!!.jsonArray.map { it.jsonPrimitive.content })
        }
    }

    @Test fun trailRead() = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setBody("""{"trail":{"person":{"userId":"6f9619ff-8b86-d011-b42d-00c04fc964ff","name":"Leo","imageUrl":null,"self":false},"sharing":true,"from":"2026-11-18T07:00:00.000Z","to":"2026-11-18T09:00:00.000Z","points":[{"latitude":39.9,"longitude":116.3,"accuracy":10,"at":"2026-11-18T07:05:00.000Z","place":"School"},{"latitude":39.95,"longitude":116.35,"accuracy":8,"at":"2026-11-18T08:10:00.000Z","place":null}],"truncated":false}}"""))
            val api = client(server, owner = familyId)
            val link = FamilyTrailLink.parse("ai.impo://family/trail/6F9619FF-8B86-D011-B42D-00C04FC964FF?from=2026-11-18T15:00:00%2B08:00&to=2026-11-18T09:00:00Z")!!
            assertEquals("6f9619ff-8b86-d011-b42d-00c04fc964ff", link.member)
            assertEquals("sent as UTC", "2026-11-18T07:00:00.000Z", link.from)
            val trail = api.familyTrail(link)
            val read = server.takeRequest()
            assertEquals("/api/v1/family/locations/trail", read.requestUrl!!.encodedPath)
            assertEquals(listOf("member", "from", "to"), read.requestUrl!!.queryParameterNames.toList())
            assertEquals("2026-11-18T09:00:00.000Z", read.requestUrl!!.queryParameter("to"))
            assertEquals(listOf("School", null), trail.points.map { it.place })
            assertEquals("Leo", trail.person.name)
        }
    }

    @Test fun sharedPhotos() = runBlocking {
        MockWebServer().use { server ->
            val body = """{"photos":[{"id":"p3","person":{"userId":"u2","name":"Mia","imageUrl":null,"self":false},"takenAt":"2025-11-17T17:20:00.000Z","latitude":39.99,"longitude":116.39,"place":"Olympic Park","thumbnail":{"fileId":"upload_t3","width":640,"height":480,"mediaType":"image/jpeg"}},{"id":"p4","person":{"userId":"u2","name":"Mia","imageUrl":null,"self":false},"takenAt":null,"latitude":null,"longitude":null,"place":null,"thumbnail":{"fileId":"upload_t4","width":480,"height":640,"mediaType":"image/jpeg"}}],"truncated":false}"""
            server.enqueue(MockResponse().setBody(body))
            server.enqueue(MockResponse().setBody(body.replace("\"truncated\":false", "\"truncated\":true")))
            val api = client(server, owner = familyId)
            val photos = api.familyLibrary(listOf("p3", "p4"))
            assertEquals("ids=p3,p4", server.takeRequest().requestUrl!!.encodedQuery?.replace("%2C", ","))
            assertEquals(listOf(true, false), photos.map { it.located })
            assertEquals("upload_t3", photos.first().thumbnail.fileId)
            assertNotNull(photos.first().instant)
            val everything = api.familyLibrary()
            val read = server.takeRequest()
            assertEquals("GET /api/v1/family/library", "${read.method} ${read.path}")
            assertTrue(everything.truncated)
            assertEquals(2, everything.photos.size)
        }
    }

    @Test fun theFamilyViewCarriesTheReadersSwitches() {
        val family = ProtocolJson.decodeFromString(Family.serializer(), """{"id":"f","name":"Lins","role":"member","owner":{"userId":"u","name":"Lin","imageUrl":null,"self":false},"members":2,"pending":0,"sharesLocation":false,"photoSharing":"year"}""")
        assertFalse(family.sharesLocation); assertEquals("year", family.photoSharing)
        val older = ProtocolJson.decodeFromString(Family.serializer(), """{"id":"f","name":"Lins","role":"member","owner":{"userId":"u","name":"Lin","imageUrl":null,"self":false},"members":2,"pending":0}""")
        assertFalse("a missing sharing choice is off, as on iOS (contracts/family.md)", older.sharesLocation)
        assertEquals("off", older.photoSharing)
    }

    private fun point(seconds: Long, north: Double = 0.0, accuracy: Double = 10.0) =
        FamilyLocationPoint(latitude = 39.99 + north / 111_195, longitude = 116.39, accuracy = accuracy, at = start.plusSeconds(seconds), named = true)

    @Test fun theQueueReportsOnStartAMoveOnceAMinuteAndEveryFiveMinutes() {
        val queue = FamilyLocationQueue()
        assertTrue("the first point", queue.offer(point(0)))
        assertFalse("a move within a minute waits", queue.offer(point(30, north = 200.0)))
        assertFalse("a small move is not reported", queue.offer(point(90, north = 20.0)))
        assertTrue("a move of 50 m after a minute", queue.offer(point(120, north = 80.0)))
        assertFalse("standing still: less than 5 minutes since the last", queue.offer(point(400, north = 80.0)))
        assertTrue("every 5 minutes, also standing still", queue.offer(point(421, north = 80.0)))
        assertEquals(3, queue.pending.size)

        val batch = queue.next
        queue.sent(batch.take(2))
        assertEquals("only answered points leave", listOf(batch[2].id), queue.pending.map { it.id })
        for (i in 0 until 600) queue.offer(point(1_000 + i * 300L))
        assertEquals("the oldest go when sending keeps failing", FamilyLocationQueue.KEPT, queue.pending.size)
        assertEquals(FamilyLocationQueue.BATCH, queue.next.size)
        queue.reset()
        assertTrue(queue.pending.isEmpty())
        assertTrue("after a reset the next point is a first point again", queue.offer(point(0, accuracy = 4000.0)))
        assertTrue("a coarse first fix is replaced by the precise one at once", queue.offer(point(2, north = 30.0, accuracy = 65.0)))
        assertFalse("not much sharper", queue.offer(point(3, north = 30.0, accuracy = 40.0)))
    }

    @Test fun aPointIsSentOnlyAfterItsPlaceWasTried() {
        val queue = FamilyLocationQueue()
        queue.offer(FamilyLocationPoint("a", 39.99, 116.39, 10.0, start))
        queue.offer(FamilyLocationPoint("b", 39.99, 116.39, 10.0, start.plusSeconds(400)))
        assertEquals("nothing goes before its place was tried", emptyList<FamilyLocationPoint>(), queue.next)
        assertEquals("the oldest first", "a", queue.unnamed?.id)
        queue.name("a", "Olympic Park, Chaoyang")
        assertEquals("up to the first that still waits", listOf("a"), queue.next.map { it.id })
        assertEquals("Olympic Park, Chaoyang", queue.next.first().place)
        queue.name("b", null)
        assertEquals("a place that could not be found does not hold a point", listOf("a", "b"), queue.next.map { it.id })
        assertNull(queue.unnamed)
        queue.name("gone", "x")
        assertEquals(2, queue.pending.size)
    }

    @Test fun aCheckInIsDueTwoHoursAfterThisPhonesLastPoint() {
        val sent = Instant.parse("2026-11-29T08:00:00Z")
        assertTrue("this phone never sent a point", FamilyCheckIn.due(null, sent))
        assertFalse("just sent", FamilyCheckIn.due(sent, sent))
        assertFalse("one second short of two hours", FamilyCheckIn.due(sent, sent.plusSeconds(7_199)))
        assertTrue("two hours to the second", FamilyCheckIn.due(sent, sent.plusSeconds(7_200)))
        assertTrue(FamilyCheckIn.due(sent, sent.plusSeconds(86_400)))
        assertTrue("a clock set back does not hold it", FamilyCheckIn.due(sent, sent.minusSeconds(60)))
    }

    @Test fun aCheckInSendsTheFirstFixWithin100MetresElseTheBest() {
        val waiting = FamilyCheckInFix()
        assertNull(waiting.best)
        assertFalse("a coarse fix keeps waiting", waiting.offer(point(0, accuracy = 1_500.0)))
        assertFalse(waiting.offer(point(5, accuracy = 400.0)))
        assertFalse("a rougher one does not replace the best", waiting.offer(point(8, accuracy = 900.0)))
        assertEquals(400.0, waiting.best!!.accuracy, 0.0)
        assertFalse("a broken accuracy is ignored", waiting.offer(point(9, accuracy = Double.NaN)))
        assertEquals(400.0, waiting.best!!.accuracy, 0.0)
        assertTrue("100 m is good enough", waiting.offer(point(12, accuracy = 100.0)))
        assertEquals(100.0, waiting.best!!.accuracy, 0.0)

        val first = FamilyCheckInFix()
        assertTrue("a precise first fix ends the wait at once", first.offer(point(0, accuracy = 12.0)))
        assertEquals(start, first.best!!.at)
        assertEquals(100.0, FamilyCheckIn.GOOD_ACCURACY, 0.0)
        assertEquals(30L, FamilyCheckIn.WAIT_SECONDS)
    }

    @Test fun pointIdsAreClientUuids() {
        val id = FamilyLocationPoint(latitude = 1.0, longitude = 2.0, accuracy = 3.0, at = start).id
        assertEquals(id, UUID.fromString(id).toString())
        assertNotEquals(id, FamilyLocationPoint(latitude = 1.0, longitude = 2.0, accuracy = 3.0, at = start).id)
    }

    @Test fun trailLinks() {
        val id = "6f9619ff-8b86-d011-b42d-00c04fc964ff"
        assertNotNull(FamilyTrailLink.parse("ai.impo://family/trail/$id?from=2026-11-18T07:00:00Z&to=2026-11-18T09:00:00Z"))
        assertEquals("a + stays a plus sign", "2026-11-18T07:00:00.000Z",
            FamilyTrailLink.parse("ai.impo://family/trail/$id?from=2026-11-18T15:00:00+08:00&to=2026-11-18T09:00:00Z")?.from)
        for (bad in listOf("ai.impo://family/trail/$id?from=2026-11-18T09:00:00Z&to=2026-11-18T07:00:00Z",
            "ai.impo://family/trail/leo?from=2026-11-18T07:00:00Z&to=2026-11-18T09:00:00Z",
            "ai.impo://family/trail/1-1-1-1-1?from=2026-11-18T07:00:00Z&to=2026-11-18T09:00:00Z",
            "ai.impo://family/trail/$id?from=yesterday&to=2026-11-18T09:00:00Z", "ai.impo://family/trail/$id", "ai.impo://photos/$id",
            "https://impo.ai/family/trail/$id?from=2026-11-18T07:00:00Z&to=2026-11-18T09:00:00Z")) {
            assertNull(bad, FamilyTrailLink.parse(bad))
        }
    }

    @Test fun familyPhotosLinks() {
        val a = "6f9619ff-8b86-d011-b42d-00c04fc964ff"; val b = "0e9a2b1c-1d2e-4f50-8a6b-7c8d9e0f1a2b"
        assertEquals("lower case, each once, in order", listOf(a, b), FamilyPhotosLink.parse("ai.impo://family/photos/${a.uppercase()},$b,$a")?.ids)
        val many = (0 until 13).joinToString(",") { UUID.randomUUID().toString() }
        for (bad in listOf("ai.impo://family/photos/", "ai.impo://family/photos/park", "ai.impo://family/photos/$a?x=1", "ai.impo://family/trail/$a",
            "https://impo.ai/family/photos/$a", "ai.impo://family/photos/$many")) {
            assertNull(bad, FamilyPhotosLink.parse(bad))
        }
    }

    @Test fun aLinkAloneOnItsLineIsACard() {
        val id = "6f9619ff-8b86-d011-b42d-00c04fc964ff"
        val trail = "[Leo, 3–5 pm](ai.impo://family/trail/$id?from=2026-11-18T07:00:00Z&to=2026-11-18T09:00:00Z)"
        val photos = "[3 photos from the park](ai.impo://family/photos/$id)"
        val pieces = familyReplyPieces("Leo went to school.\n\n$trail\n\nThen:\n- $photos\n\nThat's all.")
        assertEquals(5, pieces.size)
        assertEquals(FamilyReplyPiece.Text("Leo went to school."), pieces[0])
        assertEquals("Leo, 3–5 pm", (pieces[1] as FamilyReplyPiece.Trail).label)
        assertEquals(id, (pieces[1] as FamilyReplyPiece.Trail).link.member)
        assertEquals(FamilyReplyPiece.Text("Then:"), pieces[2])
        assertEquals(listOf(id), (pieces[3] as FamilyReplyPiece.Photos).link.ids)
        assertEquals(FamilyReplyPiece.Text("That's all."), pieces[4])

        assertEquals("inside a sentence it stays text", 1, familyReplyPieces("See $trail for the route.").size)
        assertEquals("inside a code fence it stays text", 1, familyReplyPieces("```\n$trail\n```").size)
        assertEquals("an address the client cannot read stays text", 1, familyReplyPieces("[Leo](ai.impo://family/trail/leo?from=x&to=y)").size)
        assertEquals("no Family link: the text as it is", listOf(FamilyReplyPiece.Text("Hello")), familyReplyPieces("Hello"))
        assertTrue(familyReplyPieces("  ").isEmpty())
    }

    @Test fun ago() {
        val now = start
        assertEquals("Now", FamilyGeo.ago(now.minusSeconds(20), now))
        assertEquals("a clock slightly ahead", "Now", FamilyGeo.ago(now.plusSeconds(20), now))
        assertEquals("4 min ago", FamilyGeo.ago(now.minusSeconds(4 * 60 + 5), now))
        assertEquals("2 h ago", FamilyGeo.ago(now.minusSeconds(2 * 3600 + 5), now))
        assertEquals("Yesterday", FamilyGeo.ago(now.minusSeconds(30 * 3600), now))
        assertEquals("3 days ago", FamilyGeo.ago(now.minusSeconds(3 * 86_400 + 5), now))
    }

    @Test fun mapBounds() {
        assertNull(FamilyGeo.fit(emptyList()))
        val one = FamilyGeo.fit(listOf(39.99 to 116.39), leastMetres = 1500.0)!!
        assertEquals(39.99, one.centerLatitude, 1e-9); assertEquals(116.39, one.centerLongitude, 1e-9)
        assertEquals("a single point is at least 1500 m tall", 1500.0, FamilyGeo.distance(one.south, 116.39, one.north, 116.39), 5.0)
        assertEquals("and wide", 1500.0, FamilyGeo.distance(39.99, one.west, 39.99, one.east), 5.0)
        val two = FamilyGeo.fit(listOf(39.90 to 116.30, 40.00 to 116.50))!!
        assertEquals("a margin around the points", 0.14, two.north - two.south, 1e-9)
        assertEquals(0.28, two.east - two.west, 1e-9)
        assertTrue(two.south < 39.90 && two.north > 40.00 && two.west < 116.30 && two.east > 116.50)
        val near = FamilyGeo.around(39.99, 116.39, 600.0)
        assertEquals(600.0, FamilyGeo.distance(near.south, 116.39, near.north, 116.39), 5.0)
        assertEquals(1111.95, FamilyGeo.distance(0.0, 0.0, 0.01, 0.0), 0.5)
    }

    @Test fun aSnapshotCameraShowsEveryPoint() {
        val points = listOf(39.90 to 116.30, 40.00 to 116.50, 39.95 to 116.42)
        val bounds = FamilyGeo.fit(points)!!
        val camera = FamilyMercator.camera(bounds, 360.0, 220.0, padding = 16.0)
        for ((latitude, longitude) in points) {
            val (x, y) = FamilyMercator.project(latitude, longitude, camera, 360.0, 220.0)
            assertTrue("($x, $y) inside", x in 16.0..344.0 && y in 16.0..204.0)
        }
        val (cx, cy) = FamilyMercator.project(camera.latitude, camera.longitude, camera, 360.0, 220.0)
        assertEquals(180.0, cx, 1e-6); assertEquals(110.0, cy, 1e-6)
        val (west, _) = FamilyMercator.project(39.95, bounds.west, camera, 360.0, 220.0)
        val (east, _) = FamilyMercator.project(39.95, bounds.east, camera, 360.0, 220.0)
        val (_, north) = FamilyMercator.project(bounds.north, 116.4, camera, 360.0, 220.0)
        val (_, south) = FamilyMercator.project(bounds.south, 116.4, camera, 360.0, 220.0)
        assertTrue("the bounds fill one side of the padded area", kotlin.math.abs(east - west - 328.0) < 1e-6 || kotlin.math.abs(south - north - 188.0) < 1e-6)
        assertEquals("one point at least 1500 m: a street-level zoom, never the maximum", 17.0,
            FamilyMercator.camera(FamilyGeo.around(39.99, 116.39, 1.0), 360.0, 220.0).zoom, 0.0)
        assertTrue(FamilyMercator.camera(FamilyGeo.around(39.99, 116.39, 1500.0), 360.0, 220.0).zoom in 12.0..15.0)
    }

    @Test fun memberLines() {
        val person = FamilyPerson("u", "Leo")
        val here = FamilyLocation(1.0, 2.0, 10.0, "2026-11-18T07:00:00Z")
        assertEquals("Not sharing location", familyMemberLine(FamilyMemberLocation(person, sharing = false), null))
        assertEquals("No location yet", familyMemberLine(FamilyMemberLocation(person), null))
        assertEquals("Finding the place…", familyMemberLine(FamilyMemberLocation(person, location = here), null))
        assertEquals("Home", familyMemberLine(FamilyMemberLocation(person, location = here), "Home"))
        assertEquals("the reporting phone's name first", "School", familyMemberLine(FamilyMemberLocation(person, location = here.copy(place = "School")), "Home"))
    }

    @Test fun trailStopsAndSummary() {
        val zone = ZoneOffset.UTC
        fun at(time: String, place: String?) = FamilyLocation(1.0, 2.0, 10.0, "2026-11-18T${time}:00Z", place)
        val trail = FamilyTrail(FamilyPerson("u", "Leo"), from = "2026-11-18T07:00:00Z", to = "2026-11-18T17:00:00Z",
            points = listOf(at("07:05", "School"), at("08:00", null), at("09:10", "School"), at("15:00", "Park"), at("16:50", "Home")))
        val stops = FamilyTrailStops.stops(trail)
        assertEquals(listOf("School", "Park", "Home"), stops.map { it.place })
        assertEquals(Instant.parse("2026-11-18T09:10:00Z"), stops[0].end)
        assertEquals("School → Home · 7:05 AM–4:50 PM", FamilyTrailStops.summary(trail, zone, Locale.US).replace(' ', ' '))
        assertEquals("Nov 17, 9:00 PM – Nov 18, 7:10 AM",
            FamilyTrailStops.span(Instant.parse("2026-11-17T21:00:00Z"), Instant.parse("2026-11-18T07:10:00Z"), zone, Locale.US).replace(' ', ' '))
        assertEquals("7:05 AM", FamilyTrailStops.span(stops[0].start, stops[0].start, zone, Locale.US).replace(' ', ' '))
        assertEquals("first 1,000 points", FamilyTrailStops.summary(trail.copy(points = emptyList(), truncated = true), zone, Locale.US))
    }

    @Test fun photoText() {
        val zone = ZoneId.of("UTC")
        val image = FamilyLibraryImage("upload_t", 640, 480)
        val mia = FamilyPerson("u2", "Mia"); val me = FamilyPerson("u1", "Lin", self = true)
        val photos = listOf(
            FamilyLibraryPhoto("a", mia, "2026-11-17T15:05:00Z", 1.0, 2.0, "Olympic Park, Chaoyang", image),
            FamilyLibraryPhoto("b", me, "2026-11-15T09:00:00Z", null, null, null, image),
            FamilyLibraryPhoto("c", mia, null, null, null, null, image))
        assertTrue(FamilyPhotoText.caption(photos[0], zone, Locale.US).replace(' ', ' ').matches(Regex("Mia · Nov 17(, 2026)?, 3:05 PM · Olympic Park, Chaoyang")))
        assertEquals("You", FamilyPhotoText.caption(photos[2].copy(person = me), zone, Locale.US))
        assertEquals("Shared by Mia and you · Nov 15 – Nov 17", FamilyPhotoText.summary(photos, zone, Locale.US))
        assertEquals("Shared by Mia · Nov 17", FamilyPhotoText.summary(photos.take(1), zone, Locale.US))
        assertEquals("Mia, Leo and you", FamilyPhotoText.andList(listOf("Mia", "Leo", "you")))
        assertEquals(listOf("u2", "u1"), familyPhotoPeople(photos).map { it.userId })
        assertEquals(listOf("b"), familyPhotosOf(photos, "u1").map { it.id })
        assertEquals(3, familyPhotosOf(photos, null).size)
    }

    @Test fun placeNames() {
        assertEquals("Olympic Park, Chaoyang", FamilyPlaceName.of("Olympic Park", null, "Beichen Rd", "Chaoyang", null))

        assertEquals("Zhichun Rd, Haidian", FamilyPlaceName.of("X8H8+MC9", null, "Zhichun Rd", "Haidian", null))
        assertEquals("Haidian", FamilyPlaceName.of("X8H8+MC9", null, null, "Haidian", null))
        assertEquals("Main St, Springfield", FamilyPlaceName.of("12", "12", "Main St", "Springfield", "12 Main St, Springfield"))
        assertEquals("Somewhere Rd 5", FamilyPlaceName.of(null, null, null, null, "Somewhere Rd 5"))
        assertNull(FamilyPlaceName.of("8Q7X+FQ", null, null, null, "8Q7X+FQ Beijing"))
    }
}

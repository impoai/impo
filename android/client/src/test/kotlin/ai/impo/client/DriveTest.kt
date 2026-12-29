package ai.impo.client

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import kotlinx.serialization.json.*
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.*
import org.junit.Test

class DriveTest {
    private val group = "6d3f7a9e-2b4c-4d8e-9f10-1a2b3c4d5e6f"
    private val item = "11111111-2222-4333-8444-555555555555"
    private val folder = "aaaaaaaa-bbbb-4ccc-8ddd-eeeeeeeeeeee"
    private val v1 = "00000000-0000-4000-8000-000000000001"
    private val v2 = "00000000-0000-4000-8000-000000000002"
    private val v3 = "00000000-0000-4000-8000-000000000003"

    private fun author(name: String, self: Boolean = false, id: String? = "u-$name") =
        """{"kind":"member","userId":${id?.let { "\"$it\"" } ?: "null"},"name":"$name","imageUrl":null,"self":$self}"""
    private fun version(id: String, number: Int, base: String? = null, name: String = "IMG_0001.jpg", type: String = "image/jpeg", impo: Boolean = false,
        requestedBy: String? = null, restored: String? = null) =
        """{"id":"$id","number":$number,"baseVersionId":${base?.let { "\"$it\"" } ?: "null"},${restored?.let { "\"restoredFromVersionId\":\"$it\"," } ?: ""}"fileId":"upload_$id","name":"$name","mediaType":"$type","sizeBytes":2048,"sha256":"ab","preview":{"fileId":"upload_p$number","width":640,"height":480},"author":${if (impo) "null" else author("Wang")},"impo":$impo,"requestedBy":${requestedBy ?: "null"},"createdAt":"2026-12-07T10:00:00.000Z"}"""
    private fun file(id: String = item, current: String = version(v1, 1), count: Int = 1, canHide: Boolean = true, parent: String? = null) =
        """{"id":"$id","parentId":${parent?.let { "\"$it\"" } ?: "null"},"kind":"file","name":"IMG_0001.jpg","source":"chat","sourceMessageId":"m1","createdBy":${author("Wang")},"createdAt":"2026-12-07T10:00:00.000Z","updatedAt":"2026-12-07T10:00:00.000Z","canHide":$canHide,"fileId":"upload_$v1","currentVersion":$current,"versionCount":$count}"""
    private val chatFiles = """{"id":"$folder","parentId":null,"kind":"folder","name":"Chat files","system":"chatFiles","source":"chat","sourceMessageId":null,"createdBy":null,"createdAt":"2026-12-07T10:00:00.000Z","updatedAt":"2026-12-07T10:00:00.000Z","canHide":false,"childCount":3}"""

    private fun client(server: MockWebServer) = ImpoClient(server.url("/").toString(), StaticTokenProvider("alice", "alice"), true, owner = group)
    private fun body(request: okhttp3.mockwebserver.RecordedRequest) = Json.parseToJsonElement(request.body.readUtf8()).jsonObject

    @Test fun aListPageDecodesFoldersFilesVersionsAndUsageAndSendsTheSpaceAndFilters() = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setBody("""{"items":[$chatFiles,${file()}],"nextCursor":"c2","usage":{"bytes":4096},"unknown":1}"""))
            val page = client(server).driveItems(DriveListQuery(parentId = folder, kind = "photo", author = "u-Wang", cursor = "c1", limit = 50))
            val request = server.takeRequest()
            assertEquals("GET", request.method)
            assertEquals(group, request.getHeader(OWNER_HEADER))
            val url = request.requestUrl!!
            assertEquals("/api/v1/drive/items", url.encodedPath)
            assertEquals(mapOf("parentId" to folder, "kind" to "photo", "author" to "u-Wang", "cursor" to "c1", "limit" to "50"),
                url.queryParameterNames.associateWith { url.queryParameter(it) })
            assertEquals("c2", page.nextCursor)
            assertEquals(4096L, page.usage?.bytes)
            val (system, photo) = page.items
            assertTrue(system.isFolder && system.isChatFiles)
            assertEquals(3, system.childCount)
            assertFalse(photo.isFolder)
            assertEquals("Wang", photo.createdBy?.name)
            assertEquals(DeliveredFile("upload_$v1", "IMG_0001.jpg", "image/jpeg", 2048, ImagePreview("upload_p1", 640, 480)), photo.currentVersion?.deliveredFile)
            assertEquals(mapOf<String, String>(), DriveListQuery().parameters)
        }
    }

    @Test fun anItemReadsItsPathAndVersionsWithImpoForAMember() = runBlocking {
        MockWebServer().use { server ->
            val impo = version(v2, 2, base = v1, impo = true, requestedBy = author("Li"))
            server.enqueue(MockResponse().setBody("""{"item":${file(current = impo, count = 2)},"path":[{"id":"$folder","name":"Chat files","system":"chatFiles"}],"versions":[$impo,${version(v1, 1)}]}"""))
            val detail = client(server).driveItem(item)
            assertEquals("/api/v1/drive/items/$item", server.takeRequest().path)
            assertTrue(detail.path.single().isChatFiles)
            assertEquals(listOf(2, 1), detail.versions.map { it.number })
            assertTrue(detail.versions[0].impo)
            assertNull(detail.versions[0].author)
            assertEquals("Li", detail.versions[0].requestedBy?.name)
        }
    }

    @Test fun createVersionRenameMoveAndHideSendTheContractBodies() = runBlocking {
        MockWebServer().use { server ->
            val drive = client(server)
            val made = """{"id":"$folder","parentId":null,"kind":"folder","name":"Trip","source":"drive","createdBy":${author("Alice", self = true)},"createdAt":"2026-12-07T10:00:00.000Z","updatedAt":"2026-12-07T10:00:00.000Z","canHide":true,"childCount":0}"""
            server.enqueue(MockResponse().setResponseCode(201).setBody("""{"item":$made}"""))
            assertEquals("Trip", drive.createDriveFolder(folder, "Trip", null).name)
            server.takeRequest().let {
                assertEquals("POST", it.method); assertEquals("/api/v1/drive/items", it.path)
                assertEquals(buildJsonObject { put("id", folder); put("kind", "folder"); put("name", "Trip") }, body(it))
            }
            server.enqueue(MockResponse().setResponseCode(200).setBody("""{"item":${file(parent = folder)}}"""))
            assertEquals("a retry of the same id answers 200 and is accepted", folder, drive.createDriveFile(item, v1, folder).parentId)
            assertEquals(buildJsonObject { put("id", item); put("kind", "file"); put("attachmentId", v1); put("parentId", folder) }, body(server.takeRequest()))

            server.enqueue(MockResponse().setResponseCode(201).setBody("""{"item":${file(current = version(v3, 3, base = v2, restored = v1), count = 3)},"version":${version(v3, 3, base = v2, restored = v1)}}"""))
            val undone = drive.restoreDriveVersion(item, v3, DriveUndo(baseVersionId = v2, fromVersionId = v1))
            assertEquals(v1, undone.version.restoredFromVersionId)
            server.takeRequest().let {
                assertEquals("/api/v1/drive/items/$item/versions", it.path)
                assertEquals(buildJsonObject { put("id", v3); put("baseVersionId", v2); put("fromVersionId", v1) }, body(it))
            }
            server.enqueue(MockResponse().setResponseCode(201).setBody("""{"item":${file(current = version(v2, 2, base = v1), count = 2)},"version":${version(v2, 2, base = v1)}}"""))
            drive.addDriveVersion(item, v2, v1, v3)
            assertEquals(buildJsonObject { put("id", v2); put("baseVersionId", v1); put("attachmentId", v3) }, body(server.takeRequest()))

            server.enqueue(MockResponse().setBody("""{"item":${file()}}"""))
            drive.renameDriveItem(item, "Beach.jpg")
            server.takeRequest().let { assertEquals("PATCH", it.method); assertEquals(buildJsonObject { put("name", "Beach.jpg") }, body(it)) }
            server.enqueue(MockResponse().setBody("""{"item":${file()}}"""))
            drive.moveDriveItem(item, null)
            assertEquals("the top level is an explicit null", buildJsonObject { put("parentId", JsonNull) }, body(server.takeRequest()))
            server.enqueue(MockResponse().setBody("""{"item":${file(parent = folder)}}"""))
            drive.moveDriveItem(item, folder)
            assertEquals(buildJsonObject { put("parentId", folder) }, body(server.takeRequest()))

            server.enqueue(MockResponse().setBody("""{"hidden":true}"""))
            drive.hideDriveItem(item)
            server.takeRequest().let { assertEquals("DELETE", it.method); assertEquals("/api/v1/drive/items/$item", it.path); assertEquals(0L, it.bodySize) }
        }
    }

    @Test fun refusalsKeepTheirCodesAndTheServerWords() = runBlocking {
        MockWebServer().use { server ->
            val drive = client(server)
            server.enqueue(MockResponse().setResponseCode(409).setBody("""{"error":{"code":"drive_version_conflict","message":"Someone changed it."},"currentVersion":${version(v2, 2, base = v1)}}"""))
            val conflict = runCatching { drive.restoreDriveVersion(item, v3, DriveUndo(v1, v1)) }.exceptionOrNull()!!
            assertTrue(DriveRules.isConflict(conflict))
            server.enqueue(MockResponse().setResponseCode(403).setBody("""{"error":{"code":"author_only","message":"Only the person who added it or the group owner can hide it."}}"""))
            val refused = runCatching { drive.hideDriveItem(item) }.exceptionOrNull()!!
            assertFalse(DriveRules.isConflict(refused))
            assertEquals("Only the person who added it or the group owner can hide it.", DriveRules.failure(refused, "fallback"))
            server.enqueue(MockResponse().setResponseCode(500).setBody("""{"error":{"code":"internal_error","message":"Stack trace"}}"""))
            assertEquals("an unexplained failure says only the fallback", "fallback", DriveRules.failure(runCatching { drive.hideDriveItem(item) }.exceptionOrNull()!!, "fallback"))
            assertEquals("fallback", DriveRules.failure(java.io.IOException("offline"), "fallback"))
            server.enqueue(MockResponse().setBody("""{"hidden":false}"""))
            assertTrue(runCatching { drive.hideDriveItem(item) }.exceptionOrNull() is ProtocolException)
        }
    }

    @Test fun locationsKeyTheirPagesAndAskTheirFilter() {
        assertEquals("top|all", DriveLocation().key)
        assertEquals(DriveListQuery(parentId = folder, kind = "photo"), DriveLocation(folder, DriveFilter.Photos).query)
        assertEquals(DriveListQuery(kind = "file"), DriveLocation(filter = DriveFilter.Files).query)
        assertEquals(DriveListQuery(author = "u1"), DriveLocation(filter = DriveFilter.Person("u1", "Wang")).query)
        assertEquals("$folder|author:u1", DriveLocation(folder, DriveFilter.Person("u1", "Wang")).key)
    }

    @Test fun whoMayHideRenameAndMoveFollowsTheServer() {
        val photo = ProtocolJson.decodeFromString<DriveItem>(file())
        val system = ProtocolJson.decodeFromString<DriveItem>(chatFiles)
        assertTrue(DriveRules.showsHide(photo))
        assertFalse("another member's item", DriveRules.showsHide(photo.copy(canHide = false)))
        assertFalse("Chat files never hides, renames or moves", DriveRules.showsHide(system.copy(canHide = true)) || DriveRules.changesPlace(system))
        val empty = system.copy(system = null, canHide = true, childCount = 0)
        assertTrue(DriveRules.showsHide(empty) && DriveRules.changesPlace(empty))
        assertFalse("a folder with items keeps Hide away", DriveRules.showsHide(empty.copy(childCount = 1)))
    }

    @Test fun photosNamesAndPeople() {
        val photo = ProtocolJson.decodeFromString<DriveItem>(file())
        val pdf = photo.copy(id = "pdf", currentVersion = photo.currentVersion!!.copy(fileId = "upload_pdf", name = "Plan.pdf", mediaType = "application/pdf"))
        val again = photo.copy(id = "copy")
        assertTrue(DriveRules.isPhoto(photo))
        assertFalse(DriveRules.isPhoto(pdf))
        assertEquals("one viewer entry per picture, in list order", listOf("upload_$v1"), DriveRules.photos(listOf(pdf, photo, again)).map { it.fileId })
        assertEquals(listOf("pdf", item, "copy"), DriveRules.merged(listOf(pdf, photo), listOf(photo, again)).map { it.id })

        assertEquals("Trip", DriveRules.validName("  Trip  "))
        assertNull(DriveRules.validName("   "))
        assertNull(DriveRules.validName("a/b"))
        assertNull(DriveRules.validName("a\\b"))
        assertNull(DriveRules.validName("a\u0007"))
        assertNotNull(DriveRules.validName("x".repeat(200)))
        assertNull(DriveRules.validName("x".repeat(201)))

        val people = DriveRules.people(listOf(FamilyPerson("u-Li", "Li"), FamilyPerson("u-Wang", "Wang"), FamilyPerson("u-x", "")), listOf(photo, pdf))
        assertEquals("members first, then authors, once each, never nameless", listOf(DrivePerson("u-Li", "Li"), DrivePerson("u-Wang", "Wang")), people)
        assertEquals(listOf(DrivePerson("u-Wang", "Wang")), DriveRules.people(emptyList(), listOf(photo)))
    }

    @Test fun undoAddsAVersionFromTheChangedVersionsBase() {
        val current = ProtocolJson.decodeFromString<DriveVersion>(version(v3, 3, base = v2))
        val second = ProtocolJson.decodeFromString<DriveVersion>(version(v2, 2, base = v1))
        val first = ProtocolJson.decodeFromString<DriveVersion>(version(v1, 1))
        assertEquals(DriveUndo(baseVersionId = v3, fromVersionId = v1), DriveRules.undo(second, current))
        assertNull("version 1 has nothing to undo", DriveRules.undo(first, current))
        assertNull(DriveRules.undo(second, null))
    }

    @Test fun eachFileOpensInItsViewer() {
        fun kind(name: String, type: String) = DriveRules.documentKind(DeliveredFile("upload_x", name, type, 10))
        assertEquals(DriveDocumentKind.Image, kind("a.png", "image/png"))
        assertEquals(DriveDocumentKind.Image, kind("a.heic", "application/octet-stream"))
        assertEquals(DriveDocumentKind.Pdf, kind("a.pdf", "application/pdf"))
        assertEquals(DriveDocumentKind.Markdown, kind("notes.md", "text/plain"))
        assertEquals(DriveDocumentKind.Markdown, kind("notes", "text/markdown; charset=utf-8"))
        assertEquals(DriveDocumentKind.Html, kind("page.html", "text/html"))
        assertEquals(DriveDocumentKind.Text, kind("a.txt", "text/plain"))
        assertEquals(DriveDocumentKind.Text, kind("data.json", "application/json"))
        assertEquals(DriveDocumentKind.Text, kind("main.kt", "application/octet-stream"))
        assertEquals(DriveDocumentKind.Other, kind("talk.mp4", "video/mp4"))
        assertEquals(DriveDocumentKind.Other, kind("sheet.xlsx", "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"))
    }

    @Test fun keptPagesStayFewAndTheNewestLast() {
        var kept = emptyMap<String, DriveListing>()
        repeat(DriveRules.KEPT_PAGES + 3) { kept = DriveRules.keep(kept, "p$it", DriveListing(nextCursor = "c$it")) }
        assertEquals(DriveRules.KEPT_PAGES, kept.size)
        assertFalse("the oldest pages go first", "p0" in kept || "p2" in kept)
        kept = DriveRules.keep(kept, "p3", DriveListing(nextCursor = "again"))
        assertEquals("a page kept again becomes the newest", "p3", kept.keys.last())
        assertEquals("again", kept["p3"]?.nextCursor)
    }

    @Test fun theModelDrawsKeptRowsThenTheAnswerAndDropsAnswersForALeftFolder() = runBlocking {
        val model = DriveModel()
        val photo = ProtocolJson.decodeFromString<DriveItem>(file())
        val system = ProtocolJson.decodeFromString<DriveItem>(chatFiles)
        val kept = mutableMapOf<String, DriveListing>()
        model.show(DriveLocation(), DriveListing(listOf(system)))
        assertEquals("kept rows at once, before any answer", listOf(system), model.page.value.items)
        assertFalse(model.page.value.answered)
        model.refresh({ DriveListing(listOf(system, photo), "c2") }) { key, listing -> kept[key] = listing }
        assertEquals(listOf(system, photo), model.page.value.items)
        assertTrue(model.page.value.answered)
        assertEquals("c2", kept["top|all"]?.nextCursor)

        model.refresh({ throw java.io.IOException("offline") }) { _, _ -> fail("a failure keeps nothing") }
        assertTrue("a failure keeps the rows and says so", model.page.value.failed && model.page.value.items.size == 2)

        val asked = CompletableDeferred<Unit>()
        val answer = CompletableDeferred<DriveListing>()
        val late = async(Dispatchers.Unconfined) { model.refresh({ asked.complete(Unit); answer.await() }) { key, _ -> fail("a late answer is not kept for $key") } }
        asked.await()
        model.show(DriveLocation(folder), null)
        answer.complete(DriveListing(listOf(photo)))
        late.await()
        yield()
        assertEquals("the folder opened since shows its own state", DriveLocation(folder), model.page.value.location)
        assertTrue(model.page.value.items.isEmpty() && !model.page.value.answered)
    }

    @Test fun moreRowsComeOnlyAfterTheAnswerAndOnlyOnce() = runBlocking {
        val model = DriveModel()
        val photo = ProtocolJson.decodeFromString<DriveItem>(file())
        val other = photo.copy(id = "other")
        model.show(DriveLocation(), DriveListing(listOf(photo), "kept-cursor"))
        model.loadMore { throw AssertionError("a kept cursor is not paged before the answer") }
        model.refresh({ DriveListing(listOf(photo), "c2") }) { _, _ -> }
        var asked: DriveListQuery? = null
        model.loadMore { query -> asked = query; DriveListing(listOf(photo, other), null) }
        assertEquals(DriveListQuery(cursor = "c2"), asked)
        assertEquals(listOf(item, "other"), model.page.value.items.map { it.id })
        assertNull(model.page.value.nextCursor)
        assertFalse(model.page.value.loadingMore)
        model.loadMore { throw AssertionError("no cursor, no page") }
    }

    @Test fun fileLinksNameAnItemAndMaybeOneVersion() {
        assertEquals(DriveLink(item), DriveLink.parse("ai.impo://files/$item"))
        assertEquals(DriveLink(item, v3), DriveLink.parse("ai.impo://files/$item?v=$v3"))
        assertEquals("ids are lowercase, the scheme any case", DriveLink(item, v3), DriveLink.parse("<AI.IMPO://Files/${item.uppercase()}?v=${v3.uppercase()}>"))
        assertEquals("a malformed version opens the current one", DriveLink(item), DriveLink.parse("ai.impo://files/$item?v=3"))
        assertEquals(DriveLink(item, v3), DriveLink.parse("ai.impo://files/$item?x=1&v=$v3"))
        assertNull(DriveLink.parse("ai.impo://files/"))
        assertNull(DriveLink.parse("ai.impo://files/not-an-id"))
        assertNull(DriveLink.parse("ai.impo://files/$item/$folder"))
        assertNull(DriveLink.parse("ai.impo://rewind/$item"))
        assertNull(DriveLink.parse("https://impo.ai/files/$item"))
        assertNull(DriveLink.parse("ai.impo://files/$item?v=$v3 extra"))
    }

    @Test fun aReplysFileLinksComeWithTheirLabelsOnceEach() {
        val reply = """
            I saved [Story.md](ai.impo://files/$item) and kept [Story.md, version 3](ai.impo://files/$item?v=$v3).
            The [trip \[draft\]](<ai.impo://files/$folder>) folder has both. Again: [Story](ai.impo://files/$item).
            Not a file: [photos](ai.impo://photos/a,b) and [bad](ai.impo://files/nope).
        """.trimIndent()
        assertEquals(listOf("Story.md" to DriveLink(item), "Story.md, version 3" to DriveLink(item, v3), "trip [draft]" to DriveLink(folder)), DriveLink.all(reply))
        assertTrue(DriveLink.all("No links here.").isEmpty())
    }

    @Test fun aLinkOpensTheKeptRowAtOnceAndAnOlderVersionAfterTheAnswer() {
        val photo = ProtocolJson.decodeFromString<DriveItem>(file())
        val renamed = photo.copy(name = "Beach.jpg")
        val system = ProtocolJson.decodeFromString<DriveItem>(chatFiles)
        val pages = DriveRules.keep(DriveRules.keep(emptyMap(), "top|all", DriveListing(listOf(system, photo))), "$folder|all", DriveListing(listOf(renamed)))
        assertEquals("the newest kept page wins", "Beach.jpg", DriveRules.kept(pages, item.uppercase())?.name)
        assertEquals(system, DriveRules.kept(pages, folder))
        assertNull(DriveRules.kept(pages, v1))

        val current = photo.currentVersion!!
        val older = ProtocolJson.decodeFromString<DriveVersion>(version(v2, 2, base = v1, name = "Old.jpg"))
        assertEquals(current.deliveredFile, DriveRules.linkFile(photo, emptyList(), null))
        assertEquals(current.deliveredFile, DriveRules.linkFile(photo, emptyList(), v1))
        assertNull("a kept row knows only its current version", DriveRules.linkFile(photo, emptyList(), v2))
        assertEquals("Old.jpg", DriveRules.linkFile(photo, listOf(current, older), v2)?.name)
        assertNull("a folder opens the drive page, not a file", DriveRules.linkFile(system, emptyList(), null))
    }
}

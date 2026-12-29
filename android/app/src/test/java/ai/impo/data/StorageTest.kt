package ai.impo.data

import ai.impo.client.*
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.SocketPolicy
import okio.Buffer
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException

class StorageTest {
    @get:Rule val temporary = TemporaryFolder()
    @get:Rule val translations: org.junit.rules.TestRule = ai.impo.TestAppCatalog()
    private val chens = "0c4c2b8b-9a11-4f53-9d1e-7b0f4d365b8a"
    private val smiths = "7d1f0e2a-3b4c-4d5e-8f60-718293a4b5c6"
    private val photo = "upload_4e008ba9-565e-4898-908b-5630604a7ffc"
    private val alice = Account("alice", "Alice", null, "https://api.impo.ai", false, "s1")
    private val aliceInChens = alice.copy(context = ActiveContext(chens, "The Chens", "member"))
    private val bob = Account("bob", "Bob", null, "https://api.impo.ai", false, "s2")
    private val jpeg = byteArrayOf(-1, -40, -1, -32, 1, 2, 3, 4, 5, 6, 7, 8)
    private val tag = SpaceListKey.accountTag(alice.baseUrl, alice.id)

    private fun MockWebServer.client(owner: String?) = ImpoClient(url("/").toString(), StaticTokenProvider("t", "alice"), true, owner = owner)
    private fun picture(bytes: ByteArray) = MockResponse().setBody(Buffer().write(bytes))
    private fun File.put(path: String, size: Int, used: Long? = null) =
        File(this, path).apply { parentFile!!.mkdirs(); writeBytes(ByteArray(size)); used?.let(::setLastModified) }
    private fun message(sequence: Int) = ConversationMessage("m$sequence", "assistant", sequence, "Message $sequence", "completed", "2026-12-07T00:00:00Z")

    @Test fun eachAccountAndGroupHasItsOwnFolderAndLosesItOnAccountChangeOrRefusal() = runBlocking {
        val root = temporary.newFolder("delivered")
        val downloads = DownloadedFiles(root)
        val personal = downloads.folder(alice)
        val inChens = downloads.folder(aliceInChens)
        val inSmiths = downloads.folder(alice, smiths)
        val bobs = downloads.folder(bob)
        assertEquals("four separate folders", 4, setOf(personal, inChens, inSmiths, bobs).size)
        assertEquals("Personal's view of a Group uses that Group's folder", inChens, downloads.folder(alice, chens))
        val kept = listOf(personal, inChens, inSmiths, bobs).map { it.put("$photo/preview.jpg", 8) }
        val legacy = root.put("0123456789abcdef/$photo/preview.jpg", 8)

        downloads.keepOnlyAccount(tag)
        assertTrue("a switch between Alice's spaces keeps all of hers", kept.take(3).all { it.isFile })
        assertFalse("another account's pictures go", kept[3].exists())
        assertFalse("so do files in the old one-folder layout", legacy.exists())

        downloads.forget(SpaceListKey.of(aliceInChens))
        assertFalse("a refused Group's pictures go", kept[1].exists())
        assertTrue("Personal and the other Group keep theirs", kept[0].isFile && kept[2].isFile)

        downloads.removeAccount(tag)
        assertTrue("signing out leaves nothing of the account", root.walk().none { it.isFile })
    }

    @Test fun aGroupNeverShowsAnotherGroupsCopyOfTheSameFile() = runBlocking {
        MockWebServer().use { server ->
            val downloads = DownloadedFiles(temporary.newFolder("delivered"))
            val other = byteArrayOf(-1, -40, 9, 9)
            server.enqueue(picture(jpeg)); server.enqueue(picture(other))
            assertArrayEquals(jpeg, ServerFamilyPlaces("chens", server.client(chens), downloads.folder(aliceInChens)).file(photo))
            assertArrayEquals("the Smiths read their own copy", other, ServerFamilyPlaces("smiths", server.client(smiths), downloads.folder(alice, smiths)).file(photo))
            assertEquals(2, server.requestCount)
        }
    }

    @Test fun aSecondVisitToTheGroupMakesNoFileRequest() = runBlocking {
        MockWebServer().use { server ->
            val downloads = DownloadedFiles(temporary.newFolder("delivered"))
            server.enqueue(picture(jpeg))
            fun places() = ServerFamilyPlaces("chens", server.client(chens), downloads.folder(aliceInChens))
            assertArrayEquals(jpeg, places().file(photo))
            val stored = downloads.folder(aliceInChens).walk().single { it.isFile }
            stored.setLastModified(1_000_000_000_000L)
            assertArrayEquals("the next screen reads the kept copy", jpeg, places().file(photo))
            assertEquals("one request in all", 1, server.requestCount)
            assertTrue("a read marks the file used", stored.lastModified() > 1_000_000_000_000L)

            val preview = DeliveredFile("upload_675a6162-3a28-4f2d-9ede-10582cd9293c", DeliveredFile.PREVIEW_NAME, "image/jpeg", DeliveredFile.UNKNOWN_SIZE)
            server.enqueue(picture(jpeg))
            val chat = server.client(chens)
            chat.downloadFile(preview, downloads.folder(aliceInChens))
            downloads.keepOnlyAccount(tag)
            chat.downloadFile(preview, downloads.folder(aliceInChens))
            assertEquals("a chat picture survives a switch and is read once", 2, server.requestCount)
        }
    }

    @Test fun aFailedOrCutDownloadLeavesNoFile() = runBlocking {
        MockWebServer().use { server ->
            val folder = DownloadedFiles(temporary.newFolder("delivered")).folder(aliceInChens)
            val offline = runCatching { DownloadedFiles.bytes(folder, photo) { throw IOException("offline") } }.exceptionOrNull()
            assertTrue(offline is IOException)
            assertTrue("a failed download leaves nothing", folder.walk().none { it.isFile })
            server.enqueue(picture(ByteArray(256 * 1024)).setSocketPolicy(SocketPolicy.DISCONNECT_DURING_RESPONSE_BODY))
            assertNotNull("a cut download fails", runCatching { ServerFamilyPlaces("chens", server.client(chens), folder).file(photo) }.exceptionOrNull())
            assertTrue("and leaves no file, not even a partial one", folder.walk().none { it.isFile })
            server.enqueue(picture(jpeg))
            assertArrayEquals("the next read downloads it whole", jpeg, ServerFamilyPlaces("chens", server.client(chens), folder).file(photo))
        }
    }

    @Test fun theSizesSplitIntoChatHistoryImagesAndFilesAndOther() {
        val app = temporary.newFolder("data")
        app.put("files/conversation_cache_v3/a/main/messages/000000000001.json", 100)
        app.put("files/conversation_cache_v2/old.json", 10)
        app.put("cache/delivered/a/b/$photo/preview.jpg", 200)
        app.put("cache/stickers/catalog.json", 50)
        app.put("cache/faces/face", 5)
        app.put("files/echo/recording.m4a", 300)
        app.put("files/conversation_outbox/entry.json", 20)
        app.put("files/space_lists_v1/a/b.json", 15)
        app.put("shared_prefs/settings.xml", 25)
        val use = LocalStorage.measure(StoragePlaces(app, LocalStorage.chatFolders(File(app, "files")), listOf(File(app, "cache"))))
        assertEquals("the chat cache and the older message caches", 110L, use.chat)
        assertEquals("every cache", 255L, use.files)
        assertEquals("recordings, unsent messages, space lists and settings", 360L, use.other)
        assertEquals(725L, use.total)
    }

    @Test fun clearingDeletesDownloadsKeepsOtherAndAFileAFlowIsUsing() {
        val app = temporary.newFolder("data")
        val cache = File(app, "cache")
        val now = 1_800_000_000_000L
        val old = now - 10 * 60_000L
        val downloaded = cache.put("delivered/a/b/$photo/preview.jpg", 200, used = now)
        val sticker = cache.put("stickers/catalog.json", 50, used = now)
        val face = cache.put("faces/face", 5, used = old)
        val healthParts = cache.put("device-data/part.csv", 40, used = old)
        val oldInvite = cache.put("shared/group-invites/invite.png", 30, used = old)
        val camera = cache.put("camera/photo.jpg", 70, used = now - 5_000L)
        val recording = app.put("files/echo/recording.m4a", 300, used = old)
        val chats = app.put("files/conversation_cache_v3/a/main/messages/000000000001.json", 100, used = old)
        val places = StoragePlaces(app, LocalStorage.chatFolders(File(app, "files")), listOf(cache))
        val before = LocalStorage.measure(places)

        LocalStorage.clearCache(cache, now)
        assertFalse("downloaded images and files go, even one just opened", downloaded.exists())
        assertFalse(sticker.exists()); assertFalse(face.exists())
        assertFalse("other caches go", healthParts.exists()); assertFalse(oldInvite.exists())
        assertTrue("a photo the camera wrote a moment ago stays", camera.isFile)
        assertTrue("Other is never deleted here", recording.isFile)
        assertTrue("nor is chat history", chats.isFile)
        val after = LocalStorage.measure(places)
        assertEquals(70L, after.files)
        assertEquals(before.other, after.other)
        assertEquals(before.chat, after.chat)
    }

    @Test fun resettingChatStorageKeepsUnsentMessagesSpaceListsRecordingsAndRecoveryCommands() = runBlocking {
        val files = temporary.newFolder("files")
        val chats = FileConversationCacheStore(File(files, LocalStorage.CHAT_CACHE))
        chats.open(aliceInChens.dataKey, null).store(listOf(message(1), message(2)))
        FileConversationOutboxStore(File(files, "conversation_outbox"))
            .save(OutboxEntry(PendingMessage(aliceInChens.dataKey, MessageCommand("unsent-1", "Still here", ClientContext("UTC", "2026-12-07T10:00:00Z")))))
        val trigger = ScheduledTask("8f2c1e6a-trigger", "Bins out", "Remind everyone", "notify", TaskSchedule(timeZone = "UTC"), true, "r1", null,
            "2026-12-05T08:00:00Z", "2026-12-05T08:00:00Z")
        val key = SpaceListKey.of(aliceInChens)
        SpaceListMemory(File(files, "space_lists_v1")).apply { keep(key, SpaceLists(schedules = listOf(trigger))); persist(key) }
        val recording = files.put("echo/recording.m4a", 300)
        val recovery = files.put("device_recovery_commands/command.json", 20)

        chats.discard()?.deleteRecursively()
        assertTrue("chat history is gone", chats.open(aliceInChens.dataKey, null).latest().isEmpty())
        assertEquals(0L, LocalStorage.chatFolders(files).sumOf { LocalStorage.size(it) })
        assertEquals("the unsent message stays", "unsent-1",
            FileConversationOutboxStore(File(files, "conversation_outbox")).load(aliceInChens.dataKey, null)?.clientMessageId)
        val lists = SpaceListMemory(File(files, "space_lists_v1")).apply { load(key) }
        assertEquals("the space lists stay", listOf(trigger), lists.restore(key, AppState(account = aliceInChens)).schedules)
        assertTrue("Rewind recordings stay", recording.isFile)
        assertTrue("device recovery commands stay", recovery.isFile)
    }

    @Test fun theLimitTrimsTheLeastRecentlyUsedFirst() {
        val downloads = DownloadedFiles(temporary.newFolder("delivered"))
        val folder = downloads.folder(aliceInChens)
        val start = 1_000_000_000_000L
        val oldest = folder.put("upload_a/preview.jpg", 400, used = start)
        val middle = folder.put("upload_b/preview.jpg", 400, used = start + 60_000L)
        val newest = folder.put("upload_c/preview.jpg", 400, used = start + 120_000L)
        DownloadedFiles.markUsed(oldest)

        downloads.trim(limit = 800)
        assertFalse("the least recently used goes first", middle.exists())
        assertFalse("with its emptied folder", middle.parentFile!!.exists())
        assertTrue("a file opened again counts as recent", oldest.isFile)
        assertTrue(newest.isFile)
        downloads.trim(limit = 800)
        assertTrue("nothing goes once the files fit", oldest.isFile && newest.isFile)
        assertEquals("the automatic limit", 1_000_000_000L, DownloadedFiles.LIMIT)
    }
}

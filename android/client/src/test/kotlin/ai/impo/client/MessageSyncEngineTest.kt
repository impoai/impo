package ai.impo.client

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit

/** contracts/message-sync.md: paging, cursor recovery, servers without sync, gaps and the `messageSync` wake-up. */
class MessageSyncEngineTest {
    private val server = MockWebServer()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val requests = CopyOnWriteArrayList<RecordedRequest>()
    private val database = MessageSyncDatabase(JdbcSqlDriver())
    private var answer: (RecordedRequest) -> MockResponse = { MockResponse().setResponseCode(404) }

    init {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse { requests += request; return answer(request) }
        }
    }

    @After fun stop() { scope.cancel(); server.shutdown(); runCatching { database.close() } }

    private fun client() = ImpoClient(server.url("/").toString(), StaticTokenProvider("token", "alice"), true,
        OkHttpClient.Builder().retryOnConnectionFailure(false).readTimeout(5, TimeUnit.SECONDS).build())

    private fun engine() = MessageSyncEngine(database, client(), scope, wait = {})

    private fun json(value: String) = MockResponse().setHeader("Content-Type", "application/json").setBody(value)

    private fun error(status: Int, code: String) = json("""{"error":{"code":"$code","message":"$code","retryable":false}}""").setResponseCode(status)

    private fun page(version: Long, cursor: String?, changes: List<SpaceChanges> = emptyList(), spaces: List<SyncSpace> = listOf(personalSpace(), groupSpace())) =
        ProtocolJson.encodeToString(MessageSyncPage.serializer(), MessageSyncPage(version, cursor, spaces, changes))

    private fun changes(owner: String, conversation: String, rows: List<JsonObject>, gap: SyncGap? = null) = SpaceChanges(owner, conversation, rows, gap = gap)

    @Test fun pagesUntilTheCursorEndsOnThePersonalConnectionWithTheSyncHeader() = runBlocking {
        answer = { request ->
            when (request.requestUrl?.queryParameter("cursor")) {
                null -> json(page(5, "c1", listOf(changes(PERSONAL_OWNER, "conversation-p", listOf(syncRow(2), syncRow(1))))))
                "c1" -> json(page(5, null, listOf(changes(GROUP_OWNER, "conversation-g", listOf(syncRow(7, role = "user"))))))
                else -> error(400, "invalid_sync_cursor")
            }
        }
        val engine = engine()
        engine.synchronize()!!.join()
        assertEquals(listOf("/api/v1/sync?since=0", "/api/v1/sync?since=0&cursor=c1"), requests.map { it.path })
        assertTrue("every page sends the header", requests.all { it.getHeader(MESSAGE_SYNC_HEADER) == "1" })
        assertTrue("and no space owner", requests.all { it.getHeader(OWNER_HEADER) == null })
        val state = engine.state.value
        assertTrue(state.ready)
        assertEquals(5L, state.version)
        assertFalse(state.syncing)
        assertEquals(listOf(1, 2), engine.history(PERSONAL_OWNER).messages.map { it.sequence })
        assertEquals(listOf(7), engine.history(GROUP_OWNER).messages.map { it.sequence })
        requests.clear()
        answer = { json(page(6, null)) }
        engine.synchronize()!!.join()
        assertEquals("the next batch starts from the saved version", "/api/v1/sync?since=5", requests.single().path)
    }

    @Test fun anInvalidCursorDropsTheContinuationThenStartsFromZero() = runBlocking {
        database.apply(MessageSyncPage(9, null, listOf(personalSpace())))
        database.apply(MessageSyncPage(12, "stale", listOf(personalSpace())))
        answer = { request ->
            val url = request.requestUrl!!
            if (url.queryParameter("since") == "0") json(page(3, null)) else error(400, "invalid_sync_cursor")
        }
        val engine = engine()
        engine.synchronize()!!.join()
        assertEquals(listOf("/api/v1/sync?since=9&cursor=stale", "/api/v1/sync?since=9", "/api/v1/sync?since=0"), requests.map { it.path })
        assertEquals(3L, engine.state.value.version)
        assertTrue(engine.state.value.ready)
    }

    @Test fun aServerWithoutMessageSyncKeepsTheOldHistoryPath() = runBlocking {
        answer = { MockResponse().setResponseCode(404) }
        val engine = engine()
        engine.synchronize()!!.join()
        assertTrue(engine.state.value.unsupported)
        assertNull("no more batches", engine.synchronize())
    }

    @Test fun aRetryableFailureIsTriedTwiceMore() = runBlocking {
        var calls = 0
        answer = { if (++calls < 3) json("""{"error":{"code":"unavailable","message":"busy","retryable":true}}""").setResponseCode(503) else json(page(4, null)) }
        val engine = engine()
        engine.synchronize()!!.join()
        assertEquals(3, calls)
        assertEquals(4L, engine.state.value.version)
    }

    @Test fun aGapLoadsUnderItsGroupAndStaysOnFailure() = runBlocking {
        answer = { json(page(2, null, listOf(changes(GROUP_OWNER, "conversation-g", (200 downTo 151).map { syncRow(it) }, SyncGap(0, 151))))) }
        val engine = engine()
        engine.synchronize()!!.join()
        requests.clear()
        answer = { error(500, "internal") }
        assertTrue(runCatching { engine.fill(GROUP_OWNER, SyncGap(0, 151)) }.isFailure)
        assertEquals("the gap stays", listOf(SyncGap(0, 151)), engine.history(GROUP_OWNER).gaps)
        answer = { json(ProtocolJson.encodeToString(SyncedHistoryPage.serializer(), SyncedHistoryPage("conversation-g", (101..150).map { syncRow(it) }, hasMore = true, nextBeforeSequence = 101))) }
        engine.fill(GROUP_OWNER, SyncGap(0, 151))
        val read = requests.last()
        assertEquals("/api/v1/conversation?beforeSequence=151&limit=50", read.path)
        assertEquals(GROUP_OWNER, read.getHeader(OWNER_HEADER))
        assertEquals("1", read.getHeader(MESSAGE_SYNC_HEADER))
        assertEquals(listOf(SyncGap(0, 101)), engine.history(GROUP_OWNER).gaps)
    }

    @Test fun aSpaceThatLeavesPurgesItsDownloads() = runBlocking {
        val purged = CopyOnWriteArrayList<MessageSyncDatabase.FilePurge>()
        val files = object : SyncedFiles {
            override fun purge(purge: MessageSyncDatabase.FilePurge) { purged += purge }
            override fun sweep(keeping: List<SyncSpace>) {}
        }
        answer = { json(page(1, null, listOf(changes(GROUP_OWNER, "conversation-g", listOf(syncRow(3, fileId = "file-3")))))) }
        val engine = MessageSyncEngine(database, client(), scope, files = files, wait = {})
        engine.synchronize()!!.join()
        answer = { json(page(2, null, spaces = listOf(personalSpace()))) }
        engine.synchronize()!!.join()
        assertEquals(listOf(MessageSyncDatabase.FilePurge(GROUP_OWNER, "")), purged)
        assertFalse(engine.permitsDeliveredFile(GROUP_OWNER, "file-3"))
        assertNull(engine.state.value.space(GROUP_OWNER))
    }

    @Test fun theStreamCarriesTheMessageSyncVersion() {
        assertEquals(SyncEvent.MessageSync(12), decodeSyncEvent(SseMessage("messageSync", """{"version":12}""")))
        assertNull("an account tracker ignores it", SyncTracker { null }.apply(SyncEvent.MessageSync(12)))
    }
}

package ai.impo.client

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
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

/** Main Chat on the message sync store (contracts/message-sync.md), as iOS `showSyncedChat` and `loadOlderSyncedMessages`. */
class SyncedMainChatTest {
    private val server = MockWebServer()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val requests = CopyOnWriteArrayList<RecordedRequest>()
    private val database = MessageSyncDatabase(JdbcSqlDriver())
    @Volatile private var syncPage: () -> MessageSyncPage = { MessageSyncPage(1, null, listOf(personalSpace(), groupSpace())) }
    @Volatile private var history: (RecordedRequest) -> MockResponse = { MockResponse().setResponseCode(500) }

    init {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                requests += request
                val path = request.requestUrl?.encodedPath.orEmpty()
                return when {
                    path == "/api/v1/sync" -> json(ProtocolJson.encodeToString(MessageSyncPage.serializer(), syncPage()))
                    path == "/api/v1/conversation" -> history(request)
                    else -> MockResponse().setResponseCode(404)
                }
            }
        }
    }

    @After fun stop() { scope.cancel(); server.shutdown(); runCatching { database.close() } }

    private fun json(value: String) = MockResponse().setHeader("Content-Type", "application/json").setBody(value)

    private fun client() = ImpoClient(server.url("/").toString(), StaticTokenProvider("token", "alice"), true,
        OkHttpClient.Builder().retryOnConnectionFailure(false).readTimeout(5, TimeUnit.SECONDS).build())

    private fun session(engine: MessageSyncEngine, owner: String? = null) =
        ConversationSession(client(), "alice", store = MemoryConversationOutboxStore(), scope = scope, messageSync = { engine }, spaceOwner = owner)

    private fun historyReads() = requests.filter { it.requestUrl?.encodedPath == "/api/v1/conversation" }

    @Test fun mainChatShowsTheStoreAndDoesNotReadHistoryItself() = runBlocking {
        syncPage = { MessageSyncPage(4, null, listOf(personalSpace(), groupSpace()),
            listOf(SpaceChanges(PERSONAL_OWNER, "conversation-p", listOf(syncRow(3), syncRow(2)), gap = SyncGap(0, 2)))) }
        val engine = MessageSyncEngine(database, client(), scope, wait = {})
        val chat = session(engine)
        chat.refresh()
        val state = chat.state.value
        assertEquals(listOf("m2", "m3"), state.messages.map { it.id })
        assertEquals("one marker per gap", listOf(SyncGap(0, 2)), state.gaps)
        assertTrue(state.hasOlder)
        assertTrue(state.historyChecked)
        assertFalse(state.connectionLost)
        assertTrue("the store keeps the chat current", chat.readsStore)
        assertTrue("only the engine reads the server", historyReads().isEmpty())
    }

    @Test fun anOfflineColdStartShowsTheStoredChatWithoutSignIn() = runBlocking {
        syncPage = { MessageSyncPage(3, null, listOf(personalSpace(), groupSpace()),
            listOf(SpaceChanges(PERSONAL_OWNER, "conversation-p", listOf(syncRow(2), syncRow(1))))) }
        MessageSyncEngine(database, client(), scope, wait = {}).synchronize()?.join()
        val offline = offlineClient(server.url("/").toString(), SignInUnavailable("alice"))
        val engine = MessageSyncEngine(database, offline, scope, wait = {})
        val chat = ConversationSession(offline, "alice", store = MemoryConversationOutboxStore(), scope = scope, messageSync = { engine })
        chat.refresh()
        assertEquals("the stored window shows", listOf("m1", "m2"), chat.state.value.messages.map { it.id })
        assertTrue("the sync that failed without sign-in marks the chat not connected", chat.state.value.connectionLost)
        assertFalse("the sync that failed ends the loading row", chat.state.value.loading)
    }

    @Test fun aTombstoneRemovesTheShownMessage() = runBlocking {
        syncPage = { MessageSyncPage(1, null, listOf(personalSpace(), groupSpace()),
            listOf(SpaceChanges(PERSONAL_OWNER, "conversation-p", listOf(syncRow(2), syncRow(1))))) }
        val engine = MessageSyncEngine(database, client(), scope, wait = {})
        val chat = session(engine)
        chat.refresh()
        assertEquals(listOf("m1", "m2"), chat.state.value.messages.map { it.id })
        syncPage = { MessageSyncPage(2, null, listOf(personalSpace(), groupSpace()),
            listOf(SpaceChanges(PERSONAL_OWNER, "conversation-p", deleted = listOf(SyncTombstone("m2", 2))))) }
        chat.refresh()
        assertEquals(listOf("m1"), chat.state.value.messages.map { it.id })
    }

    @Test fun scrollingToTheTopFillsTheGapUnderItsGroup() = runBlocking {
        syncPage = { MessageSyncPage(1, null, listOf(personalSpace(), groupSpace()),
            listOf(SpaceChanges(GROUP_OWNER, "conversation-g", (200 downTo 151).map { syncRow(it) }, gap = SyncGap(0, 151)))) }
        history = { json(ProtocolJson.encodeToString(SyncedHistoryPage.serializer(),
            SyncedHistoryPage("conversation-g", (150 downTo 101).map { syncRow(it) }, hasMore = true, nextBeforeSequence = 101))) }
        val engine = MessageSyncEngine(database, client(), scope, wait = {})
        val chat = session(engine, GROUP_OWNER)
        chat.refresh()
        assertEquals(151, chat.state.value.messages.first().sequence)
        chat.loadOlder()
        val read = historyReads().single()
        assertEquals("/api/v1/conversation?beforeSequence=151&limit=50", read.path)
        assertEquals(GROUP_OWNER, read.getHeader(OWNER_HEADER))
        assertEquals(MESSAGE_SYNC_HEADER + " on the gap read", "1", read.getHeader(MESSAGE_SYNC_HEADER))
        val state = chat.state.value
        assertEquals((101..200).toList(), state.messages.map { it.sequence })
        assertEquals("what is still missing keeps its marker", listOf(SyncGap(0, 101)), state.gaps)
        assertFalse(state.loadingOlder)
        assertNull(state.loadingGap)
    }

    @Test fun aGapInsideTheChatLoadsFromItsRow() = runBlocking {
        syncPage = { MessageSyncPage(1, null, listOf(personalSpace(), groupSpace()),
            listOf(SpaceChanges(PERSONAL_OWNER, "conversation-p", (55 downTo 50).map { syncRow(it) } + (5 downTo 1).map { syncRow(it) }, gap = SyncGap(5, 50)))) }
        history = { json(ProtocolJson.encodeToString(SyncedHistoryPage.serializer(), SyncedHistoryPage("conversation-p", (49 downTo 6).map { syncRow(it) }))) }
        val engine = MessageSyncEngine(database, client(), scope, wait = {})
        val chat = session(engine)
        chat.refresh()
        assertEquals(listOf(SyncGap(5, 50)), chat.state.value.gaps)
        assertEquals((1..5).toList() + (50..55).toList(), chat.state.value.messages.map { it.sequence })
        chat.loadGap(50)
        assertEquals("/api/v1/conversation?beforeSequence=50&limit=50", historyReads().single().path)
        assertEquals((1..55).toList(), chat.state.value.messages.map { it.sequence })
        assertTrue(chat.state.value.gaps.isEmpty())
    }

    @Test fun aServerWithoutMessageSyncKeepsReadingHistory() = runBlocking {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                requests += request
                return when (request.requestUrl?.encodedPath) {
                    "/api/v1/conversation" -> json(ProtocolJson.encodeToString(ConversationPage.serializer(),
                        ConversationPage("conversation-p", listOf(ConversationMessage("old", "assistant", 1, "Kept answer", "completed")))))
                    else -> MockResponse().setResponseCode(404)
                }
            }
        }
        val engine = MessageSyncEngine(database, client(), scope, wait = {})
        val chat = session(engine)
        chat.refresh()
        assertTrue(engine.state.value.unsupported)
        assertEquals(listOf("Kept answer"), chat.state.value.messages.map { it.text })
        assertFalse(chat.readsStore)
        assertNull("the old path sends no sync header", historyReads().single().getHeader(MESSAGE_SYNC_HEADER))
    }
}

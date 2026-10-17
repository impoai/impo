package ai.impo.client

import kotlinx.coroutines.*
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/** The device cache contract (`contracts/conversation-cache.md`) on Android. */
class ConversationCacheTest {
    @get:Rule val temporary = TemporaryFolder()
    private fun message(sequence: Int, text: String = "Message $sequence", role: String = "assistant", status: String = "completed") =
        ConversationMessage("m$sequence", role, sequence, text, status, "2026-10-14T00:00:00Z")
    private fun client(server: MockWebServer) = ImpoClient(server.url("/").toString(), StaticTokenProvider("token", "alice"), true,
        OkHttpClient.Builder().retryOnConnectionFailure(false).readTimeout(2, TimeUnit.SECONDS).build())
    private fun json(message: ConversationMessage) = ProtocolJson.encodeToString(ConversationMessage.serializer(), message)

    @Test fun diskCachePreservesKnownInvalidAndMissingTimestampsExactly() = runBlocking {
        val directory = temporary.newFolder()
        val rows = listOf(message(1).copy(createdAt = "2026-10-16T23:59:59-07:00"),
            message(2).copy(createdAt = null), message(3).copy(createdAt = "not-a-date"))
        FileConversationCacheStore(directory).open("alice", null).store(rows)
        val restored = FileConversationCacheStore(directory).open("alice", null).latest()
        assertEquals(rows, restored)
    }
    /** A server whose history is `messages`, paged like the API: `beforeSequence` reads the newest page below a bound, `afterSequence` reads forward. */
    private fun history(server: MockWebServer, messages: MutableList<ConversationMessage>, conversationId: () -> String = { "main" },
        onRequest: (RecordedRequest) -> Unit = {}): CopyOnWriteArrayList<String> {
        val requests = CopyOnWriteArrayList<String>()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                onRequest(request)
                val url = request.requestUrl!!
                val before = url.queryParameter("beforeSequence")?.toLong()
                val after = url.queryParameter("afterSequence")?.toInt()
                requests += if (before != null) "before=$before" else "after=$after"
                val eligible = messages.filter { if (before != null) it.sequence < before else it.sequence > after!! }.sortedBy { it.sequence }
                val page = if (before != null) eligible.takeLast(50) else eligible.take(50)
                return MockResponse().setBody("""{"conversationId":"${conversationId()}","messages":[${page.joinToString(",") { json(it) }}],"activeSubmissions":[],
                    "hasMore":${eligible.size > 50},"nextAfterSequence":${page.lastOrNull()?.sequence ?: after ?: 0},"nextBeforeSequence":${page.firstOrNull()?.sequence ?: before ?: 0}}""")
            }
        }
        return requests
    }

    @Test fun reopenedChatShowsStoredMessagesBeforeAnyRequestAndSyncsOnlyWhatIsNew() = runBlocking {
        val server = MockWebServer(); server.start(); val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val cache = MemoryConversationCacheStore()
            val messages = (1..60).map { message(it) }.toMutableList()
            var second: ConversationSession? = null
            val shownAtRequest = AtomicInteger(-1)
            val requests = history(server, messages) { second?.let { s -> shownAtRequest.set(s.state.value.messages.size) } }
            val first = ConversationSession(client(server), "alice", store = MemoryConversationOutboxStore(), scope = scope, cacheStore = cache)
            first.refresh()
            assertEquals(listOf("before=$NEWEST_SEQUENCE"), requests.toList())
            assertEquals((11..60).toList(), first.state.value.messages.map { it.sequence }); assertTrue(first.state.value.hasOlder)
            first.close()
            messages += message(61); messages += message(62)
            val reopened = ConversationSession(client(server), "alice", store = MemoryConversationOutboxStore(), scope = scope, cacheStore = cache)
            second = reopened
            reopened.refresh()
            assertEquals(50, shownAtRequest.get())
            assertEquals(listOf("before=$NEWEST_SEQUENCE", "after=60"), requests.toList())
            assertEquals((11..62).toList(), reopened.state.value.messages.map { it.sequence })
            assertFalse(reopened.state.value.loading); assertTrue(reopened.state.value.hasOlder)
            reopened.close()
        } finally { scope.cancel(); server.shutdown() }
    }
    @Test fun olderPagesComeFromTheDeviceWhenItHasThem() = runBlocking {
        val server = MockWebServer(); server.start(); val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val cache = MemoryConversationCacheStore()
            val requests = history(server, (1..120).map { message(it) }.toMutableList())
            val first = ConversationSession(client(server), "alice", store = MemoryConversationOutboxStore(), scope = scope, cacheStore = cache)
            first.refresh(); first.loadOlder(); first.loadOlder()
            assertEquals(listOf("before=$NEWEST_SEQUENCE", "before=71", "before=21"), requests.toList())
            assertEquals(120, first.state.value.messages.size); assertFalse(first.state.value.hasOlder)
            first.close()
            val reopened = ConversationSession(client(server), "alice", store = MemoryConversationOutboxStore(), scope = scope, cacheStore = cache)
            reopened.refresh()
            assertEquals(50, reopened.state.value.messages.size); assertTrue(reopened.state.value.hasOlder)
            reopened.loadOlder(); reopened.loadOlder()
            assertEquals((1..120).toList(), reopened.state.value.messages.map { it.sequence }); assertFalse(reopened.state.value.hasOlder)
            assertEquals(listOf("before=$NEWEST_SEQUENCE", "before=71", "before=21", "after=120"), requests.toList())
            reopened.close()
        } finally { scope.cancel(); server.shutdown() }
    }
    @Test fun unfinishedRepliesAreNotStoredAndAreReadAgain() = runBlocking {
        val server = MockWebServer(); server.start(); val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val cache = MemoryConversationCacheStore()
            val messages = (1..20).map { message(it) }.toMutableList()
            messages[19] = message(20, "Partial", status = "running")
            val requests = history(server, messages)
            val first = ConversationSession(client(server), "alice", store = MemoryConversationOutboxStore(), scope = scope, cacheStore = cache)
            first.refresh(); first.close()
            assertEquals(19, cache.open("alice", null).newestSequence())
            messages[19] = message(20, "Complete answer")
            val reopened = ConversationSession(client(server), "alice", store = MemoryConversationOutboxStore(), scope = scope, cacheStore = cache)
            reopened.refresh()
            assertEquals("after=19", requests.last())
            assertEquals("Complete answer", reopened.state.value.messages.single { it.id == "m20" }.text)
            assertEquals(20, cache.open("alice", null).newestSequence())
            reopened.close()
        } finally { scope.cancel(); server.shutdown() }
    }
    @Test fun replacedConversationResetsTheCacheAndStartsFromTheNewestPage() = runBlocking {
        val server = MockWebServer(); server.start(); val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val cache = MemoryConversationCacheStore()
            val messages = (1..60).map { message(it) }.toMutableList()
            var conversationId = "main"
            val requests = history(server, messages, { conversationId })
            val first = ConversationSession(client(server), "alice", store = MemoryConversationOutboxStore(), scope = scope, cacheStore = cache)
            first.refresh(); first.close()
            conversationId = "fresh"; messages.clear(); messages += message(1, "New"); messages += message(2, "Start")
            val reopened = ConversationSession(client(server), "alice", store = MemoryConversationOutboxStore(), scope = scope, cacheStore = cache)
            reopened.refresh()
            assertEquals(listOf("before=$NEWEST_SEQUENCE", "after=60", "before=$NEWEST_SEQUENCE"), requests.toList())
            assertEquals(listOf("New", "Start"), reopened.state.value.messages.map { it.text })
            assertEquals("fresh", reopened.state.value.conversationId); assertFalse(reopened.state.value.hasOlder)
            assertEquals("fresh", cache.open("alice", null).conversationId()); assertEquals(2, cache.open("alice", null).newestSequence())
            reopened.close()
        } finally { scope.cancel(); server.shutdown() }
    }
    @Test fun theStartOfTheConversationIsFinalEvenWhenTheCacheCannotKeepMetadata() = runBlocking {
        val server = MockWebServer(); server.start(); val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            // Metadata writes are lost, as when the private files directory is unavailable.
            val amnesiac = object : ConversationCacheStore {
                val inner = MemoryConversationCacheStore()
                override fun open(accountId: String, taskId: String?) = object : ConversationCache by inner.open(accountId, taskId) { override suspend fun setReachedStart(value: Boolean) {} }
                override suspend fun deleteAccount(accountId: String) {}
                override suspend fun removeAll() {}
            }
            val requests = history(server, (1..120).map { message(it) }.toMutableList())
            val session = ConversationSession(client(server), "alice", store = MemoryConversationOutboxStore(), scope = scope, cacheStore = amnesiac)
            session.refresh(); session.loadOlder(); session.loadOlder()
            assertEquals(120, session.state.value.messages.size); assertFalse(session.state.value.hasOlder)
            val count = requests.size
            session.loadOlder()
            assertEquals(count, requests.size)
            session.close()
        } finally { scope.cancel(); server.shutdown() }
    }
    @Test fun fileStoreMirrorsTheIOSLayoutAndNeverRewritesAStoredSequence() = runBlocking {
        val directory = temporary.newFolder()
        val store = FileConversationCacheStore(directory)
        val cache = store.open("alice", null)
        cache.store(listOf(message(1, "Hello", role = "user"), message(2, "Partial", status = "running"), message(3, ""), message(4, "Reply")))
        val conversation = directory.listFiles()!!.single().listFiles()!!.single()
        assertEquals(listOf("000000000001.json", "000000000004.json"), File(conversation, "messages").list()!!.sorted())
        assertFalse(directory.walk().any { it.path.contains("alice") })
        cache.store(listOf(message(1, "Rewritten", role = "user")))
        assertEquals("Hello", cache.latest().first().text)
        assertEquals(4, cache.newestSequence()); assertEquals(listOf(1), cache.before(4).map { it.sequence })
        assertFalse(cache.reachedStart()); cache.setReachedStart(true); assertTrue(File(conversation, "start").exists())
        cache.setConversationId("main"); assertEquals("main", File(conversation, "conversation").readText())
        val reopened = FileConversationCacheStore(directory).open("alice", null)
        assertEquals(listOf(1, 4), reopened.latest().map { it.sequence }); assertTrue(reopened.reachedStart()); assertEquals("main", reopened.conversationId())
        store.open("alice", "task").setReachedStart(true)
        assertEquals(2, conversation.parentFile!!.listFiles()!!.size) // Main Chat and the task share the account directory.
        reopened.reset(); assertNull(reopened.newestSequence()); assertFalse(reopened.reachedStart())
        store.deleteAccount("alice"); assertTrue(directory.listFiles().isNullOrEmpty())
    }

    @Test fun corruptColdStartCacheDoesNotSkipServerHistoryAndIsRepaired() = runBlocking {
        val server = MockWebServer(); server.start(); val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val directory = temporary.newFolder()
            val cache = FileConversationCacheStore(directory)
            cache.open("alice", null).store(listOf(message(1), message(2)))
            directory.walk().filter { it.extension == "json" }.forEach { it.writeText("{incompatible cached message") }
            val requests = history(server, mutableListOf(message(1), message(2)))
            val chat = ConversationSession(client(server), "alice", store = MemoryConversationOutboxStore(), scope = scope, cacheStore = cache)
            chat.refresh()
            assertEquals(listOf("before=$NEWEST_SEQUENCE"), requests.toList())
            assertEquals(listOf("Message 1", "Message 2"), chat.state.value.messages.map { it.text })
            assertFalse(chat.state.value.connectionLost)
            assertEquals(2, cache.open("alice", null).latest().size)
            chat.close()
        } finally { scope.cancel(); server.shutdown() }
    }

    @Test fun unavailableDiskDoesNotPreventFirstServerHistoryFromRendering() = runBlocking {
        val server = MockWebServer(); server.start(); val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val disk = object : ConversationCacheStore {
                override fun open(accountId: String, taskId: String?) = object : ConversationCache by MemoryConversationCache() {
                    override suspend fun store(messages: List<ConversationMessage>) { throw java.io.IOException("Disk unavailable") }
                }
                override suspend fun deleteAccount(accountId: String) {}
                override suspend fun removeAll() {}
            }
            history(server, mutableListOf(message(1)))
            val chat = ConversationSession(client(server), "alice", store = MemoryConversationOutboxStore(), scope = scope, cacheStore = disk)
            chat.refresh()
            assertEquals("Message 1", chat.state.value.messages.single().text)
            assertFalse(chat.state.value.loading)
            assertFalse(chat.state.value.connectionLost)
            chat.close()
        } finally { scope.cancel(); server.shutdown() }
    }
}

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
import java.util.concurrent.atomic.AtomicReference

/** Settings → Storage → Reset chat storage (contracts/settings.md, Storage) on Android, which keeps chats in files. */
class ChatStorageResetTest {
    @get:Rule val temporary = TemporaryFolder()
    private fun message(sequence: Int) = ConversationMessage("m$sequence", "assistant", sequence, "Message $sequence", "completed", "2026-12-07T00:00:00Z")
    private fun page(messages: List<ConversationMessage>) =
        """{"conversationId":"main","messages":[${messages.joinToString(",") { ProtocolJson.encodeToString(ConversationMessage.serializer(), it) }}],
            "activeSubmissions":[],"hasMore":false,"nextAfterSequence":${messages.lastOrNull()?.sequence ?: 0},"nextBeforeSequence":${messages.firstOrNull()?.sequence ?: 0}}"""

    @Test fun aCacheOpenedBeforeTheResetNeverWritesAgain() = runBlocking {
        val directory = File(temporary.root, "conversation_cache_v3")
        val store = FileConversationCacheStore(directory)
        val before = store.open("alice", null)
        before.store(listOf(message(1)))
        val aside = store.discard()
        assertNotNull("the stored chats move aside in one step", aside)
        assertTrue("with their messages", aside!!.walk().any { it.name == "000000000001.json" })
        assertFalse("the chat folder leaves with them", directory.exists())
        val late = runCatching { before.store(listOf(message(2))) }.exceptionOrNull()
        assertTrue("a write from before the reset fails", late is java.io.IOException)
        assertTrue("and puts nothing back", directory.walk().none { it.isFile })
        assertTrue("a cache opened after the reset starts empty", store.open("alice", null).latest().isEmpty())
        store.open("alice", null).store(listOf(message(3)))
        assertEquals(listOf(3), store.open("alice", null).latest().map { it.sequence })
        store.removeDiscarded()
        assertFalse("the moved files are deleted afterwards", aside.exists())
        assertEquals("the new chats stay", listOf(3), store.open("alice", null).latest().map { it.sequence })
    }

    @Test fun startOverReadsTheNewestPageAgainAndKeepsTheUnsentMessage() = runBlocking {
        val files = temporary.newFolder("files")
        val store = FileConversationCacheStore(File(files, "conversation_cache_v3"))
        val outbox = FileConversationOutboxStore(File(files, "conversation_outbox"))
        val server = MockWebServer(); val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val queries = CopyOnWriteArrayList<String>()
        val history = AtomicReference((1..3).map(::message))
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val url = request.requestUrl!!
                if (!url.encodedPath.endsWith("/conversation")) return MockResponse().setResponseCode(404)
                queries += url.query.orEmpty()
                return MockResponse().setBody(page(history.get()))
            }
        }
        try {
            outbox.save(OutboxEntry(PendingMessage("alice", MessageCommand("unsent-1", "Still here", ClientContext("UTC", "2026-12-07T10:00:00Z")), deviceId = "phone"), queued = true))
            val client = ImpoClient(server.url("/").toString(), StaticTokenProvider("token", "alice"), true,
                OkHttpClient.Builder().retryOnConnectionFailure(false).readTimeout(5, TimeUnit.SECONDS).build())
            val chat = ConversationSession(client, "alice", store = outbox, scope = scope, cacheStore = store)
            chat.refresh()
            assertEquals(listOf(1, 2, 3), chat.state.value.messages.map { it.sequence })
            queries.clear()
            chat.refresh()
            assertTrue("a plain refresh reads on from the stored tail", queries.single().contains("afterSequence="))

            history.set((1..4).map(::message))
            queries.clear()
            var aside: File? = null
            chat.startOver { aside = store.discard() }
            assertTrue("the read after the reset asks for the newest page, as after a new install", queries.first().contains("beforeSequence=$NEWEST_SEQUENCE"))
            assertEquals(listOf(1, 2, 3, 4), chat.state.value.messages.map { it.sequence })
            assertTrue(chat.state.value.historyChecked)
            assertEquals("the new cache holds what the server answered", listOf(1, 2, 3, 4), store.open("alice", null).latest().map { it.sequence })
            assertTrue("the old chats were moved aside for the caller to delete", aside?.exists() == true)
            assertEquals("the unsent message stays in the outbox", "unsent-1",
                FileConversationOutboxStore(File(files, "conversation_outbox")).load("alice", null)?.clientMessageId)
            assertTrue("and still shows", chat.state.value.outgoing.any { it.delivery.clientId == "unsent-1" })
            chat.close()
        } finally { scope.cancel(); server.shutdown() }
    }
}

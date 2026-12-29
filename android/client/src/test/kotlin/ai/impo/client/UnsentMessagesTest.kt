package ai.impo.client

import java.nio.file.Files
import java.util.concurrent.CountDownLatch
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Assert.*
import org.junit.Test

/** contracts/outgoing-delivery.md, Several unsent messages, through the Android conversation session. */
class UnsentMessagesTest {
    private val emptyPage = """{"conversationId":"main","messages":[],"activeSubmissions":[],"hasMore":false,"nextAfterSequence":0,"nextBeforeSequence":0}"""
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val server = MockWebServer()
    private val posts = LinkedBlockingQueue<String>()
    private val seen = AtomicInteger()
    private val inFlight = AtomicInteger()
    private val most = AtomicInteger()
    private val refuseFirst = AtomicBoolean(false)
    private val failAll = AtomicBoolean(false)
    @Volatile private var hold: CountDownLatch? = null
    @Volatile private var holdPost = 0
    @Volatile private var holdReads: CountDownLatch? = null
    private val readArrived = CountDownLatch(1)
    private val directory = Files.createTempDirectory("impo-unsent").toFile()

    init {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                if (request.method != "POST") {
                    holdReads?.let { held -> readArrived.countDown(); held.await(5, TimeUnit.SECONDS) }
                    return MockResponse().setBody(emptyPage)
                }
                val number = seen.incrementAndGet()
                val now = inFlight.incrementAndGet()
                most.accumulateAndGet(now, ::maxOf)
                try {
                    posts.add(ProtocolJson.parseToJsonElement(request.body.readUtf8()).jsonObject.getValue("clientMessageId").jsonPrimitive.content)
                    if (number == holdPost) hold?.await(5, TimeUnit.SECONDS)
                    if (failAll.get() || (number == 1 && refuseFirst.get()))
                        return MockResponse().setResponseCode(503).setBody("""{"error":{"code":"family_chat_unavailable","message":"Try again.","retryable":true}}""")
                    return MockResponse().setResponseCode(201).setBody("""{"messageId":"saved-$number","sequence":$number,"text":"Hello"}""")
                } finally { inFlight.decrementAndGet() }
            }
        }
    }
    @After fun clean() { scope.cancel(); server.shutdown(); directory.deleteRecursively() }

    private fun session(store: ConversationOutboxStore) = ConversationSession(
        ImpoClient(server.url("/").toString(), StaticTokenProvider("token", "alice"), true, owner = "smiths"), "alice", store = store, scope = scope)
    private fun post() = checkNotNull(posts.poll(2, TimeUnit.SECONDS)) { "a request" }
    private fun noMorePosts() = assertNull("no request", posts.poll(200, TimeUnit.MILLISECONDS))
    private fun ConversationSession.ids() = state.value.outgoing.map { it.delivery.clientId }
    private fun ConversationSession.phase(id: String) = state.value.outgoing.single { it.delivery.clientId == id }.delivery.phase
    private suspend fun ConversationSession.capture(text: String) = CompletableDeferred<Unit>().let { captured ->
        val job = scope.async { send(text, route = MainChatRoute.Members, captured = { captured.complete(Unit) }) }
        withTimeout(2000) { captured.await() }
        job
    }

    @Test fun aFailedMessageThenANewSendTheNewOneLeavesAndTheFailedOneStaysFailed() = runBlocking {
        refuseFirst.set(true)
        val store = MemoryConversationOutboxStore()
        val chat = session(store)
        chat.send("First", route = MainChatRoute.Members)
        val failed = post()
        assertEquals("failed", chat.phase(failed))
        assertTrue(chat.state.value.outgoing.single().delivery.canRetry)
        assertTrue("a failed message never disables Send", chat.state.value.canSendMore)
        chat.send("Second", route = MainChatRoute.Members)
        val second = post()
        assertNotEquals(failed, second)
        assertEquals("failed", chat.phase(failed))
        assertTrue("the new one is accepted", chat.state.value.outgoing.none { it.delivery.clientId == second && it.delivery.phase != "accepted" })
        assertEquals(listOf(failed), store.loadAll("alice", null).map { it.clientMessageId })
        assertTrue(chat.state.value.hasPendingMessage)
        noMorePosts()
        chat.close()
    }

    @Test fun threeQuickSendsLeaveInTheirOrderOneAtATime() = runBlocking {
        hold = CountDownLatch(1); holdPost = 1
        val store = MemoryConversationOutboxStore()
        val chat = session(store)
        val admission = store.admissionLock("alice", null)
        admission.lock()
        val taps = ArrayList<String>()
        val sends = listOf("One", "Two", "Three").map { text -> chat.capture(text).also { taps += chat.ids().single { it !in taps } } }
        assertEquals("rows keep the order of the taps", taps, chat.state.value.entries.map { it.key })
        admission.unlock()
        assertEquals(taps.first(), post())
        assertEquals("the first one starting to send moves no row", taps, chat.ids())
        assertEquals(taps, chat.state.value.entries.map { it.key })
        noMorePosts()
        hold!!.countDown()
        sends.awaitAll()
        assertEquals(taps.drop(1), listOf(post(), post()))
        assertEquals("one request at a time", 1, most.get())
        assertTrue(store.loadAll("alice", null).isEmpty())
        noMorePosts()
        chat.close()
    }

    /**
     * A broken stream starts a history read; after a proxy restart that read can wait for its timeout. A message tapped
     * meanwhile is sent at once, as nothing else is on its way.
     */
    @Test fun aHistoryReadWithNoAnswerNeverHoldsTheNextSend() = runBlocking {
        holdReads = CountDownLatch(1)
        val store = MemoryConversationOutboxStore()
        val chat = session(store)
        val read = scope.async { chat.refresh() }
        assertTrue("the read reached the server", readArrived.await(2, TimeUnit.SECONDS))
        val job = chat.capture("While the read waits")
        val sent = post()
        assertEquals(listOf(sent), chat.ids())
        withTimeout(2000) { job.await() }
        assertEquals("accepted", chat.phase(sent))
        assertTrue(read.isActive)
        holdReads!!.countDown()
        read.await()
        noMorePosts()
        chat.close()
    }

    @Test fun retryOfAnOlderFailedMessageLeavesAfterTheNewerOnesWithTheSameIdAndItsRowMovesToTheEnd() = runBlocking {
        refuseFirst.set(true); hold = CountDownLatch(1); holdPost = 2
        val store = MemoryConversationOutboxStore()
        val chat = session(store)
        chat.send("Older", route = MainChatRoute.Members)
        val older = post()
        assertEquals("failed", chat.phase(older))
        val second = chat.capture("Newer")
        val newer = post()
        val third = chat.capture("Newest")
        val newest = chat.ids().last()
        val retry = scope.async { chat.retry(older) }
        withTimeout(2000) { while (chat.ids().last() != older) delay(10) }
        assertEquals("the retried row moves to the end at once", listOf(newer, newest, older), chat.ids())
        assertEquals(listOf(newer, newest, older), chat.state.value.entries.map { it.key })
        assertEquals("no exclamation mark while it waits", "preparing", chat.phase(older))
        noMorePosts()
        hold!!.countDown()
        listOf(second, third, retry).awaitAll()
        assertEquals(listOf(newest, older), listOf(post(), post()))
        assertEquals(1, most.get())
        assertTrue(store.loadAll("alice", null).isEmpty())
        noMorePosts()
        chat.close()
    }

    @Test fun aRestartWithTwoUnsentMessagesRestoresBothInTheirOrder() = runBlocking {
        failAll.set(true)
        val first = session(FileConversationOutboxStore(directory))
        first.send("One", route = MainChatRoute.Members)
        first.send("Two", route = MainChatRoute.Members)
        val sent = listOf(post(), post())
        first.close()
        val store = FileConversationOutboxStore(directory)
        val relaunched = session(store)
        relaunched.refresh()
        assertEquals(sent, relaunched.ids())
        assertTrue(relaunched.state.value.outgoing.all { it.delivery.phase == "failed" && it.delivery.canRetry })
        assertEquals(2, relaunched.state.value.unsentMessages)
        noMorePosts()
        failAll.set(false)
        relaunched.retryPending()
        assertEquals("both leave again under their own ids, in order", sent, listOf(post(), post()))
        assertTrue(store.loadAll("alice", null).isEmpty())
        relaunched.close()
    }

    @Test fun theSingleMessageAnOlderVersionSavedIsMigratedAndKept() = runBlocking {
        val command = MessageCommand.create("Saved by the old version")
        val old = OutboxEntry(PendingMessage("alice", command), route = MainChatRoute.Members)
        FileConversationOutboxStore(directory).save(old)
        val file = directory.listFiles()!!.single()
        file.writeText(ProtocolJson.encodeToString(OutboxEntry.serializer(), old))
        val store = FileConversationOutboxStore(directory)
        assertEquals(1, store.count("alice"))
        assertEquals(listOf(old), store.loadAll("alice", null))
        assertTrue("written again as a list", ProtocolJson.parseToJsonElement(file.readText()) is JsonArray)
        val chat = session(store)
        chat.refresh()
        assertEquals(listOf(command.clientMessageId), chat.ids())
        assertTrue(chat.state.value.outgoing.single().delivery.canRetry)
        chat.send("A new one", route = MainChatRoute.Members)
        assertNotEquals(command.clientMessageId, post())
        assertEquals(listOf(old), FileConversationOutboxStore(directory).loadAll("alice", null))
        noMorePosts()
        chat.close()
    }

    @Test fun theFiftyFirstUnsentMessageIsRefusedUntilOneIsDeleted() = runBlocking {
        val store = MemoryConversationOutboxStore()
        repeat(UNSENT_MESSAGE_LIMIT) { index ->
            val command = MessageCommand.create("Unsent $index")
            store.save(OutboxEntry(PendingMessage("alice", command), route = MainChatRoute.Members,
                delivery = OutgoingDelivery("alice/main", command.clientMessageId, command.text, phase = "failed", attempt = 1, failureCode = "unconfirmed", retryable = true)))
        }
        val chat = session(store)
        chat.refresh()
        assertFalse(chat.state.value.canSendMore)
        try { chat.send("One too many", route = MainChatRoute.Members); fail("The cap refuses a new message") }
        catch (refused: ClientNoticeException) { assertEquals(ClientNotice.Local.TooManyUnsentMessages, refused.notice) }
        assertEquals(UNSENT_MESSAGE_LIMIT, chat.state.value.outgoing.size)
        noMorePosts()
        chat.dismissFailed(chat.ids().first())
        assertTrue(chat.state.value.canSendMore)
        chat.send("Now it fits", route = MainChatRoute.Members)
        post()
        assertEquals(UNSENT_MESSAGE_LIMIT - 1, store.loadAll("alice", null).size)
        chat.close()
    }
}

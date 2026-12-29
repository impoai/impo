package ai.impo.client

import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.nio.file.Files
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okhttp3.mockwebserver.SocketPolicy
import org.junit.After
import org.junit.Assert.*
import org.junit.Test

class QueuedSendTest {
    private val emptyPage = """{"conversationId":"main","messages":[],"activeSubmissions":[],"hasMore":false,"nextAfterSequence":0,"nextBeforeSequence":0}"""
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val server = MockWebServer()
    private val posts = LinkedBlockingQueue<RecordedRequest>()
    private val answers = ArrayDeque<MockResponse>()
    private val directory = Files.createTempDirectory("impo-queued-send").toFile()
    @Volatile private var recovering = true
    @Volatile private var online = true

    init {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                if (request.method != "POST") return MockResponse().setBody(emptyPage)
                posts.add(request)
                return synchronized(answers) { answers.removeFirstOrNull() } ?: accepted(posts.size)
            }
        }
    }
    @After fun clean() { scope.cancel(); server.shutdown(); directory.deleteRecursively() }

    private fun accepted(sequence: Int) = MockResponse().setResponseCode(201).setBody("""{"messageId":"saved-$sequence","sequence":$sequence,"text":"Hello"}""")
    private fun answer(response: MockResponse) { synchronized(answers) { answers.addLast(response) } }
    private fun client(account: String = "alice") =
        ImpoClient(server.url("/").newBuilder().host("127.0.0.1").build().toString(), StaticTokenProvider("token", account), true, owner = "smiths")
    private fun session(store: ConversationOutboxStore, account: String = "alice", recovery: (() -> Boolean)? = { recovering }) =
        ConversationSession(client(account), account, store = store, scope = scope, accountRecovering = recovery, online = { online },
            sendRetryDelays = listOf(10L, 20L, 40L))
    private fun clientId(request: RecordedRequest) = ProtocolJson.parseToJsonElement(request.body.readUtf8()).jsonObject["clientMessageId"]?.jsonPrimitive?.content
    private fun noMorePosts() = assertNull("no request", posts.poll(200, TimeUnit.MILLISECONDS))

    @Test fun aSendWhileTheAccountRecoversWaitsQueuedAndIsDeliveredOnceWhenItReturns() = runBlocking {
        val store = MemoryConversationOutboxStore()
        val chat = session(store)
        chat.send("Hello", route = MainChatRoute.Members)
        noMorePosts()
        val row = chat.state.value.outgoing.single().delivery
        assertEquals("queued, not failed", "preparing", row.phase)
        assertTrue("the sending mark shows", row.sending)
        assertEquals("the indicator, no failure mark", OutgoingDelivery.Presentation.Indicator, row.presentation)
        assertEquals("the message is a row from the tap", listOf(row.clientId), chat.state.value.entries.map { it.key })
        assertTrue(chat.state.value.hasPendingMessage)
        assertFalse(chat.state.value.sending)
        val saved = checkNotNull(store.load("alice", null))
        assertTrue(saved.waiting)
        assertFalse("still recovering: nothing is sent", chat.deliverQueued())
        noMorePosts()
        recovering = false
        assertTrue(chat.deliverQueued())
        assertEquals(saved.clientMessageId, clientId(checkNotNull(posts.poll(1, TimeUnit.SECONDS))))
        assertNull(store.load("alice", null))
        assertTrue(chat.state.value.outgoing.all { it.delivery.phase == "accepted" })
        assertFalse("delivered once", chat.deliverQueued())
        chat.retryPending()
        noMorePosts()
        chat.close()
    }

    @Test fun aSendWithNoAnswerWhileOfflineWaitsQueuedAndTheNextTryUsesTheSameMessageId() = runBlocking {
        recovering = false
        online = false
        answer(MockResponse().setResponseCode(503).setBody("""{"error":{"code":"family_chat_unavailable","message":"Try again."}}"""))
        val store = MemoryConversationOutboxStore()
        val chat = session(store)
        chat.send("Hello", route = MainChatRoute.Members)
        val first = checkNotNull(posts.poll(1, TimeUnit.SECONDS))
        val row = chat.state.value.outgoing.single().delivery
        assertEquals("preparing", row.phase)
        assertEquals(OutgoingDelivery.Presentation.Indicator, row.presentation)
        assertEquals(listOf(row.clientId), chat.state.value.entries.map { it.key })
        assertEquals(TimelinePhase.Sending, chat.state.value.entries.single().phase)
        assertNull(chat.state.value.sendError)
        assertTrue(checkNotNull(store.load("alice", null)).waiting)
        noMorePosts()
        online = true
        assertTrue(chat.deliverQueued())
        val second = checkNotNull(posts.poll(1, TimeUnit.SECONDS))
        assertEquals(clientId(first), clientId(second))
        assertNull(store.load("alice", null))
        assertEquals("the next try keeps the row", listOf(row.clientId), chat.state.value.entries.map { it.key })
        assertEquals(TimelinePhase.Sent, chat.state.value.entries.single().phase)
        assertFalse(chat.deliverQueued())
        noMorePosts()
        chat.close()
    }

    /** The owner's case: Wi-Fi works and the server does not answer. The message never spins for ever and never holds the next one. */
    @Test fun aSendWithNoAnswerWhileOnlineIsTriedAgainThenFailsWithRetryAndTheNextLeaves() = runBlocking {
        recovering = false
        repeat(4) { answer(MockResponse().setResponseCode(503).setBody("""{"error":{"code":"service_unavailable","message":"Try again.","retryable":true}}""")) }
        val store = MemoryConversationOutboxStore()
        val chat = session(store)
        chat.send("Hello", route = MainChatRoute.Members)
        val tries = List(4) { clientId(checkNotNull(posts.poll(1, TimeUnit.SECONDS))) }
        assertEquals("the first try and three more, all with one id", 1, tries.toSet().size)
        val failed = checkNotNull(tries.first())
        val row = chat.state.value.outgoing.single().delivery
        assertEquals("failed", row.phase)
        assertTrue(row.canRetry)
        assertEquals(OutgoingDelivery.Presentation.Failed, row.presentation)
        assertEquals(TimelinePhase.Failed, chat.state.value.entries.single().phase)
        assertFalse("it does not wait for the connection", checkNotNull(store.load("alice", null)).waiting)
        assertFalse(chat.deliverQueued())
        noMorePosts()
        chat.send("Next", route = MainChatRoute.Members)
        val next = clientId(checkNotNull(posts.poll(1, TimeUnit.SECONDS)))
        assertNotEquals(failed, next)
        assertTrue("the next one is accepted", chat.state.value.outgoing.none { it.delivery.clientId == next && it.delivery.phase != "accepted" })
        assertEquals("failed", chat.state.value.outgoing.first { it.delivery.clientId == failed }.delivery.phase)
        assertEquals(listOf(failed), store.loadAll("alice", null).map { it.clientMessageId })
        chat.retry(failed)
        assertEquals(failed, clientId(checkNotNull(posts.poll(1, TimeUnit.SECONDS))))
        assertTrue(store.loadAll("alice", null).isEmpty())
        noMorePosts()
        chat.close()
    }

    @Test fun aDroppedConnectionWhileOnlineIsTriedAgainWithTheSameIdWithoutAFailure() = runBlocking {
        recovering = false
        answer(MockResponse().setSocketPolicy(SocketPolicy.DISCONNECT_AFTER_REQUEST))
        val store = MemoryConversationOutboxStore()
        val chat = session(store)
        chat.send("Hello", route = MainChatRoute.Members)
        val first = clientId(checkNotNull(posts.poll(1, TimeUnit.SECONDS)))
        assertEquals(first, clientId(checkNotNull(posts.poll(1, TimeUnit.SECONDS))))
        assertTrue(chat.state.value.outgoing.all { it.delivery.phase == "accepted" })
        assertNull(chat.state.value.sendError)
        assertTrue(store.loadAll("alice", null).isEmpty())
        noMorePosts()
        chat.close()
    }

    @Test fun aSendThatFailsWhileTheNetworkIsGoneIsNotTriedAgainUntilItReturns() = runBlocking {
        recovering = false
        online = false
        answer(MockResponse().setSocketPolicy(SocketPolicy.DISCONNECT_AFTER_REQUEST))
        val store = MemoryConversationOutboxStore()
        val chat = session(store)
        chat.send("Hello", route = MainChatRoute.Members)
        val first = clientId(checkNotNull(posts.poll(1, TimeUnit.SECONDS)))
        noMorePosts()
        assertEquals("waiting, not failed", "preparing", chat.state.value.outgoing.single().delivery.phase)
        assertTrue(checkNotNull(store.load("alice", null)).waiting)
        online = true
        assertTrue(chat.deliverQueued())
        assertEquals(first, clientId(checkNotNull(posts.poll(1, TimeUnit.SECONDS))))
        assertTrue(chat.state.value.outgoing.all { it.delivery.phase == "accepted" })
        assertTrue(store.loadAll("alice", null).isEmpty())
        noMorePosts()
        chat.close()
    }

    @Test fun aRefusalShowsTheFailureIsNeverSentAgainAndNeverBlocksTheNextSend() = runBlocking {
        recovering = false
        answer(MockResponse().setResponseCode(403).setBody("""{"error":{"code":"forbidden","message":"Not allowed."}}"""))
        val store = MemoryConversationOutboxStore()
        val chat = session(store)
        chat.send("Hello", route = MainChatRoute.Members)
        val refused = clientId(checkNotNull(posts.poll(1, TimeUnit.SECONDS)))
        val row = chat.state.value.outgoing.single().delivery
        assertEquals(refused, row.clientId)
        assertEquals("failed", row.phase)
        assertEquals(OutgoingDelivery.Presentation.Failed, row.presentation)
        assertFalse("a refusal has no Retry (contracts/outgoing-delivery.md)", row.canRetry)
        assertEquals("the failure is a state of the message's row", listOf(row.clientId), chat.state.value.entries.map { it.key })
        assertEquals(TimelinePhase.Failed, chat.state.value.entries.single().phase)
        assertFalse(checkNotNull(store.load("alice", null)).waiting)
        assertFalse(chat.deliverQueued())
        chat.retryPending()
        noMorePosts()
        assertTrue("Send stays open", chat.state.value.canSendMore)
        chat.send("Next", route = MainChatRoute.Members)
        val next = clientId(checkNotNull(posts.poll(1, TimeUnit.SECONDS)))
        assertNotEquals(refused, next)
        assertEquals("the refused message stays failed", "failed", chat.state.value.outgoing.first { it.delivery.clientId == refused }.delivery.phase)
        assertEquals(listOf(refused), store.loadAll("alice", null).map { it.clientMessageId })
        noMorePosts()
        chat.close()
    }

    @Test fun aQueuedSendSurvivesARestartAndStaysWithItsAccountAndSpace() = runBlocking {
        val first = session(FileConversationOutboxStore(directory))
        first.send("Hello", route = MainChatRoute.Members)
        val id = first.state.value.outgoing.single().delivery.clientId
        first.close()
        val other = session(FileConversationOutboxStore(directory), account = "alice:other-group")
        recovering = false
        other.refresh()
        assertTrue("another space shows nothing", other.state.value.outgoing.isEmpty())
        assertFalse(other.deliverQueued())
        noMorePosts()
        other.close()
        recovering = true
        val relaunched = session(FileConversationOutboxStore(directory))
        relaunched.refresh()
        val row = relaunched.state.value.outgoing.single().delivery
        assertEquals(id, row.clientId)
        assertEquals("still queued after the restart", "preparing", row.phase)
        assertEquals(OutgoingDelivery.Presentation.Indicator, row.presentation)
        assertEquals("the saved send is a row again", listOf(id), relaunched.state.value.entries.map { it.key })
        noMorePosts()
        recovering = false
        assertTrue(relaunched.deliverQueued())
        assertEquals(id, clientId(checkNotNull(posts.poll(1, TimeUnit.SECONDS))))
        relaunched.close()
    }

    @Test fun aQueuedAskKeepsItsRouteAndAddressedToThroughARestart() = runBlocking {
        val first = session(FileConversationOutboxStore(directory))
        first.send("What should we bring?", route = MainChatRoute.GroupAskAgent)
        assertEquals("the queued row shows the Summoned Impo tag", "agent", first.state.value.outgoing.single().addressedTo)
        first.close()
        noMorePosts()
        val relaunched = session(FileConversationOutboxStore(directory))
        relaunched.refresh()
        assertEquals("agent", relaunched.state.value.outgoing.single().addressedTo)
        recovering = false
        answer(MockResponse().setResponseCode(202).setBody("""{"messageId":"m1","submissionId":"run-1"}"""))
        assertTrue(relaunched.deliverQueued())
        val post = checkNotNull(posts.poll(1, TimeUnit.SECONDS))
        assertEquals("still goes to Impo after the restart", "/api/v1/family/main-chat/agent", post.path)
        val body = ProtocolJson.parseToJsonElement(post.body.readUtf8()).jsonObject
        assertEquals("agent", body["addressedTo"]?.jsonPrimitive?.content)
        assertEquals("What should we bring?", body["text"]?.jsonPrimitive?.content)
        relaunched.close()
    }

    @Test fun anAttemptCutByTheProcessIsRestoredAsUnconfirmedWithRetry() = runBlocking {
        val store = MemoryConversationOutboxStore()
        val command = MessageCommand.create("Hello")
        val started = OutgoingDelivery("alice/main", command.clientMessageId, "Hello").event("attemptStarted", attempt = 1)
        store.save(OutboxEntry(PendingMessage("alice", command), route = MainChatRoute.Members, delivery = started, queued = true))
        recovering = false
        val chat = session(store)
        chat.refresh()
        val row = chat.state.value.outgoing.single().delivery
        assertEquals("failed", row.phase)
        assertTrue(row.canRetry)
        assertFalse("it may have reached the server: only Retry sends it", chat.deliverQueued())
        noMorePosts()
        chat.close()
    }

    @Test fun aConversationWithoutTheRecoveryHookNeverQueues() = runBlocking {
        answer(MockResponse().setResponseCode(503).setBody("""{"error":{"code":"family_chat_unavailable","message":"Try again."}}"""))
        val store = MemoryConversationOutboxStore()
        val chat = session(store, recovery = null)
        chat.send("Hello", route = MainChatRoute.Members)
        checkNotNull(posts.poll(1, TimeUnit.SECONDS))
        assertTrue(chat.state.value.outgoing.single().delivery.canRetry)
        assertFalse(chat.deliverQueued())
        noMorePosts()
        chat.close()
    }

    @Test fun onlyASendWithoutAnAnswerWaitsForTheConnection() {
        assertTrue(sendWaitsForConnection(ConnectException("refused")))
        assertTrue(sendWaitsForConnection(UnknownHostException("api.impo.ai")))
        assertTrue(sendWaitsForConnection(SocketTimeoutException("timeout")))
        assertTrue(sendWaitsForConnection(ApiException(503, "session_token_unavailable", "Couldn't connect.", retryable = true)))
        assertTrue(sendWaitsForConnection(ApiException(502, "bad_gateway", "Bad gateway")))
        assertTrue(sendWaitsForConnection(ApiException(429, "rate_limited", "Slow down")))
        assertFalse(sendWaitsForConnection(ApiException(401, "unauthorized", "Sign in")))
        assertFalse(sendWaitsForConnection(ApiException(403, "owner_unavailable", "Unavailable")))
        assertFalse(sendWaitsForConnection(ApiException(409, "idempotency_conflict", "Different content")))
        assertFalse(sendWaitsForConnection(ProtocolException("Group response is missing its receipt")))
        assertFalse(sendWaitsForConnection(IllegalStateException("bug")))
    }
}

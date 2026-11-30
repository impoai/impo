package ai.impo.client

import kotlinx.coroutines.*
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.*
import org.junit.Assert.*
import org.junit.Test
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

class ConversationSessionTest {
    private val receipt = """{"messageId":"user","submissionId":"run"}"""
    private fun run(status: String) = """{"submissionId":"run","messageId":"assistant","status":"$status"}"""
    private fun message(id: String, role: String, sequence: Int, text: String, status: String = "completed") = """{"id":"$id","role":"$role","sequence":$sequence,"text":"$text","status":"$status","createdAt":"2026-09-30T00:00:00Z"}"""
    private fun page(messages: String = "", active: Boolean = false, more: Boolean = false, cursor: Int = 0) = """{"conversationId":"main","messages":[$messages],"activeSubmissions":[${if (active) """{"submissionId":"run","messageId":"assistant","status":"running"}""" else ""}],"hasMore":$more,"nextAfterSequence":$cursor}"""
    private fun stream() = listOf("""{"type":"start","messageId":"assistant"}""", """{"type":"text-start","id":"text"}""",
        """{"type":"text-delta","id":"text","delta":"Final response"}""", """{"type":"text-end","id":"text"}""",
        """{"type":"data-instant-submission","data":{"schemaVersion":1,"submissionId":"run","status":"completed"}}""", """{"type":"finish"}""", "[DONE]").joinToString("") { "data: $it\n\n" }
    private fun client(server: MockWebServer) = ImpoClient(server.url("/").toString(), StaticTokenProvider("token", "alice"), true,
        OkHttpClient.Builder().retryOnConnectionFailure(false).readTimeout(2, TimeUnit.SECONDS).build())

    @Test fun acceptedMessageWithDelayedHistoryDoesNotOfferSendRetry() = runBlocking {
        val server = MockWebServer()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val readStarted = CountDownLatch(1)
        val releaseHistory = CountDownLatch(1)
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = when {
                request.path == "/api/v1/family/main-chat/agent" ->
                    MockResponse().setResponseCode(202).setBody(receipt)
                request.path!!.endsWith("/stream") ->
                    MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE)
                request.path!!.startsWith("/api/v1/conversation?") -> {
                    readStarted.countDown()
                    releaseHistory.await(4, TimeUnit.SECONDS)
                    MockResponse().setBody(page(message("user", "user", 1, "@impo Hello"), active = true))
                }
                else -> MockResponse().setResponseCode(404)
            }
        }
        server.start()
        val store = MemoryConversationOutboxStore()
        val session = ConversationSession(client(server), "alice", store = store, scope = scope)
        try {
            session.send("@impo Hello", route = MainChatRoute.GroupAgent)
            assertTrue(readStarted.await(2, TimeUnit.SECONDS))
            assertEquals(MessageReceipt("user", "run"), store.load("alice", null)?.receipt)
            assertFalse(session.state.value.hasPendingMessage)
            assertTrue(session.state.value.busy)
            assertFalse(session.state.value.sending)
            assertFalse(session.state.value.canRetryPendingMessage)
            assertEquals(listOf(0), session.state.value.outgoingAfter.values.toList())
            releaseHistory.countDown()
            withTimeout(3000) { while (session.state.value.hasPendingMessage) delay(10) }
            assertFalse(session.state.value.canRetryPendingMessage)
            withTimeout(3000) { while (session.state.value.outgoing.isNotEmpty()) delay(10) }
            assertEquals(emptyMap<String, Int>(), session.state.value.outgoingAfter)
        } finally {
            releaseHistory.countDown()
            session.close()
            scope.cancel()
            server.shutdown()
        }
    }

    @Test fun liveTextClearsAFailedHistoryReadWithoutReplacingTheStream() = runBlocking {
        val server = MockWebServer(); server.start()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val failHistory = java.util.concurrent.atomic.AtomicBoolean(false)
        val streams = AtomicInteger()
        val methods = CopyOnWriteArrayList<String>()
        try {
            val events = listOf("""{"type":"start","messageId":"assistant"}""", """{"type":"text-start","id":"text"}""",
                """{"type":"text-delta","id":"text","delta":"First"}""", """{"type":"text-delta","id":"text","delta":" second"}""",
                """{"type":"text-end","id":"text"}""", """{"type":"data-instant-submission","data":{"schemaVersion":1,"submissionId":"run","status":"completed"}}""",
                """{"type":"finish"}""", "[DONE]").joinToString("") { "data: $it\n\n" }
            server.dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse {
                    methods += request.method!!
                    return when {
                        request.path!!.endsWith("/stream") -> {
                            streams.incrementAndGet()
                            MockResponse().setHeader("Content-Type", "text/event-stream").setHeader("x-vercel-ai-ui-message-stream", "v1")
                                .setBody(events).throttleBody(32, 100, TimeUnit.MILLISECONDS)
                        }
                        failHistory.get() -> MockResponse().setResponseCode(503)
                        else -> MockResponse().setBody(page(active = true))
                    }
                }
            }
            val session = ConversationSession(client(server), "alice", store = MemoryConversationOutboxStore(), scope = scope)
            try {
                session.refresh()
                withTimeout(5000) { while (session.state.value.messages.firstOrNull()?.text != "First") delay(10) }
                failHistory.set(true)
                session.refresh()
                assertTrue(session.state.value.connectionLost)
                withTimeout(5000) { while (session.state.value.messages.firstOrNull()?.text != "First second") delay(10) }
                assertFalse("A healthy reply must clear the history error warning", session.state.value.connectionLost)
                withTimeout(5000) { while (session.state.value.messages.firstOrNull()?.status != "completed") delay(10) }
                assertFalse(session.state.value.connectionLost)
                assertEquals(1, streams.get())
                assertTrue(methods.all { it == "GET" })
            } finally { session.close() }
        } finally { scope.cancel(); server.shutdown() }
    }

    @Test fun aNewAccountsEmptyConversationLoadsWithoutLosingTheConnection() = runBlocking {
        val server = MockWebServer(); server.start()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            // The production answer to a backward read from NEWEST_SEQUENCE when the conversation has no messages.
            server.enqueue(MockResponse().setBody("""{"conversationId":"main","messages":[],"activeSubmissions":[],"hasMore":false,"nextAfterSequence":9007199254740990,"nextBeforeSequence":9007199254740991}"""))
            val session = ConversationSession(client(server), "alice", store = MemoryConversationOutboxStore(), scope = scope)
            session.refresh()
            assertTrue(server.takeRequest().path!!.contains("beforeSequence=$NEWEST_SEQUENCE"))
            assertFalse(session.state.value.connectionLost)
            assertEquals("main", session.state.value.conversationId)
            assertTrue(session.state.value.messages.isEmpty())
            session.close()
        } finally { scope.cancel(); server.shutdown() }
    }

    @Test fun restoredAcceptedInputUsesItsOriginalSubmissionTimeOrStaysUndated() = runBlocking {
        val server = MockWebServer(); server.start()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            for (context in listOf(null, ClientContext("UTC", "2025-12-31T23:59:59Z"))) {
                val command = MessageCommand.create("Saved before restart").copy(clientContext = context)
                val saved = OutboxEntry(PendingMessage("alice", command), MessageReceipt("user", "run"))
                val restored = ProtocolJson.decodeFromString<OutboxEntry>(ProtocolJson.encodeToString(OutboxEntry.serializer(), saved))
                val store = MemoryConversationOutboxStore().apply { save(restored) }
                server.enqueue(MockResponse().setResponseCode(503))
                val session = ConversationSession(client(server), "alice", store = store, scope = scope)
                session.retryPending()
                assertTrue(session.state.value.messages.isEmpty())
                assertEquals(context?.currentDate, session.state.value.outgoing.single().createdAt)
                assertEquals("Saved before restart", session.state.value.outgoing.single().delivery.text)
                assertEquals("GET", server.takeRequest().method)
                session.close()
            }
        } finally { scope.cancel(); server.shutdown() }
    }

    @Test fun streamingKeepsAnExistingUnknownTimestampAndANewReplyFirstObservedTime() = runBlocking {
        for (hasExistingUndatedReply in listOf(true, false)) {
            val server = MockWebServer(); server.start()
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            try {
                val reads = AtomicInteger()
                val observed = CopyOnWriteArrayList<ConversationMessage>()
                val events = listOf("""{"type":"start","messageId":"assistant"}""", """{"type":"text-start","id":"text"}""",
                    """{"type":"text-delta","id":"text","delta":"First "}""", """{"type":"text-delta","id":"text","delta":"second"}""",
                    """{"type":"text-end","id":"text"}""", """{"type":"finish"}""", "[DONE]").joinToString("") { "data: $it\n\n" }
                server.dispatcher = object : Dispatcher() {
                    override fun dispatch(request: RecordedRequest): MockResponse = when {
                        request.path!!.endsWith("/stream") -> MockResponse().setHeader("Content-Type", "text/event-stream")
                            .setHeader("x-vercel-ai-ui-message-stream", "v1").setBody(events).throttleBody(48, 30, TimeUnit.MILLISECONDS)
                        reads.incrementAndGet() == 1 -> MockResponse().setBody(page(if (hasExistingUndatedReply)
                            """{"id":"assistant","role":"assistant","sequence":1,"text":"","status":"running","createdAt":null}""" else "", active = true))
                        else -> MockResponse().setBody(page(message("assistant", "assistant", 1, "Final response")))
                    }
                }
                val session = ConversationSession(client(server), "alice", store = MemoryConversationOutboxStore(), scope = scope)
                val collector = scope.launch(start = CoroutineStart.UNDISPATCHED) {
                    session.state.collect { state -> state.messages.firstOrNull { it.id == "assistant" }?.let { observed += it } }
                }
                session.refresh()
                withTimeout(5000) { while (session.state.value.messages.none { it.text == "Final response" }) delay(10) }
                val chunks = observed.filter { it.text == "First " || it.text == "First second" }
                assertTrue("Both streamed text states must be observed", chunks.map { it.text }.toSet().size == 2)
                assertEquals(1, chunks.map { it.createdAt }.distinct().size)
                if (hasExistingUndatedReply) assertNull(chunks.first().createdAt) else assertNotNull(chunks.first().createdAt)
                assertEquals("2026-09-30T00:00:00Z", session.state.value.messages.single().createdAt)
                collector.cancelAndJoin(); session.close()
            } finally { scope.cancel(); server.shutdown() }
        }
    }

    @Test fun lostAcceptancePersistsFrozenCommandThenRestartRetriesAndRecovers() = runBlocking {
        val server = MockWebServer(); server.start()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val posted = CopyOnWriteArrayList<String>(); val sends = AtomicInteger(); var complete = false
            server.dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse = when {
                    request.path == "/api/v1/conversation/messages" -> {
                        posted += request.body.readUtf8()
                        if (sends.incrementAndGet() == 1) MockResponse().setSocketPolicy(SocketPolicy.DISCONNECT_AFTER_REQUEST)
                        else MockResponse().setResponseCode(202).setBody(receipt)
                    }
                    request.path == "/api/v1/submissions/run" -> MockResponse().setBody(run(if (complete) "completed" else "running"))
                    request.path == "/api/v1/submissions/run/stream" -> { complete = true; MockResponse().setHeader("Content-Type", "text/event-stream").setHeader("x-vercel-ai-ui-message-stream", "v1").setBody(stream()) }
                    request.path!!.startsWith("/api/v1/conversation?") -> MockResponse().setBody(page(message("user", "user", 1, "Hello") + "," + message("assistant", "assistant", 2, "Final response")))
                    else -> MockResponse().setResponseCode(404)
                }
            }
            val store = MemoryConversationOutboxStore()
            val first = ConversationSession(client(server), "alice", store = store, scope = scope, deviceId = { "device" })
            first.send("Hello")
            assertTrue(first.state.value.hasPendingMessage); assertNull(first.state.value.sendError)
            assertTrue(first.state.value.canRetryPendingMessage)
            val original = store.load("alice", null)!!
            assertNull(original.receipt); assertEquals("device", original.pending!!.deviceId)
            first.close()
            val reopened = ConversationSession(client(server), "alice", store = store, scope = scope)
            reopened.retryPending()
            withTimeout(5000) { while (reopened.state.value.messages.none { it.text == "Final response" } || reopened.state.value.hasPendingMessage) delay(20) }
            assertEquals(2, sends.get()); assertEquals(posted[0], posted[1])
            assertNull(store.load("alice", null)); assertFalse(reopened.state.value.busy)
            reopened.close()
        } finally { scope.cancel(); server.shutdown() }
    }
    @Test fun rejectedVoiceDoesNotBlockHistoryAfterReopen() = runBlocking {
        val server = MockWebServer(); server.start()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val posted = CopyOnWriteArrayList<String>()
            server.dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse = when {
                    request.path == "/api/v1/conversation/voice-messages" -> {
                        posted += request.body.readUtf8()
                        MockResponse().setResponseCode(400).setBody("""{"error":{"code":"invalid_request","message":"Invalid message ID or text length","retryable":false}}""")
                    }
                    request.path!!.startsWith("/api/v1/conversation?") -> MockResponse().setBody(page(message("assistant", "assistant", 2, "Existing reply")))
                    else -> MockResponse().setResponseCode(404)
                }
            }
            val store = MemoryConversationOutboxStore()
            store.save(OutboxEntry(voice = savedVoice(command = savedVoiceCommand(audio = "voice clip".toByteArray(), steer = true))))
            val first = ConversationSession(client(server), "alice", store = store, scope = scope)
            first.retryPending()
            assertTrue(first.state.value.hasPendingMessage)
            val original = store.load("alice", null)
            first.close()
            val reopened = ConversationSession(client(server), "alice", store = store, scope = scope)
            reopened.refresh()
            assertEquals("Existing reply", reopened.state.value.messages.single().text)
            assertTrue(reopened.state.value.hasPendingMessage)
            assertEquals(original, store.load("alice", null))
            assertEquals("Loading history does not resend the voice", 1, posted.size)
            reopened.retryPending()
            assertEquals(2, posted.size)
            assertEquals("Retry keeps the audio, identity and context", posted[0], posted[1])
            assertEquals("Existing reply", reopened.state.value.messages.single().text)
            reopened.close()
        } finally { scope.cancel(); server.shutdown() }
    }

    @Test fun acceptedReceiptAfterRestartRecoversWithoutResubmittingPrompt() = runBlocking {
        val server = MockWebServer(); server.start(); val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val store = MemoryConversationOutboxStore()
            store.save(OutboxEntry(PendingMessage("alice", MessageCommand.create("Hello")), MessageReceipt("user", "run")))
            val methods = CopyOnWriteArrayList<String>()
            server.dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse {
                    methods += request.method!!
                    return if (request.path == "/api/v1/submissions/run") MockResponse().setBody(run("completed"))
                    else MockResponse().setBody(page(message("user", "user", 1, "Hello"), false))
                }
            }
            val session = ConversationSession(client(server), "alice", store = store, scope = scope)
            session.retryPending()
            withTimeout(5000) { while (store.load("alice", null) != null) delay(20) }
            assertTrue(methods.all { it == "GET" }); assertNull(store.load("alice", null)); session.close()
        } finally { scope.cancel(); server.shutdown() }
    }
    @Test fun refreshOpensFromTheNewestPageThenReadsForwardFromTheNewestStoredPage() = runBlocking {
        val server = MockWebServer(); server.start(); val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            server.enqueue(MockResponse().setBody(page(message("a", "assistant", 1, "Hello"))))
            val session = ConversationSession(client(server), "alice", store = MemoryConversationOutboxStore(), scope = scope)
            session.refresh()
            server.enqueue(MockResponse().setBody(page(message("b", "user", 2, "Later"), more = true, cursor = 2)))
            server.enqueue(MockResponse().setBody(page(message("c", "assistant", 3, "Reply"))))
            session.refresh()
            assertEquals(listOf("Hello", "Later", "Reply"), session.state.value.messages.map { it.text })
            assertFalse(session.state.value.hasOlder)
            assertEquals("/api/v1/conversation?beforeSequence=$NEWEST_SEQUENCE&limit=$CONVERSATION_PAGE_SIZE", server.takeRequest().path)
            assertTrue(server.takeRequest().path!!.contains("afterSequence=0&")); assertTrue(server.takeRequest().path!!.contains("afterSequence=2&"))
            session.close()
        } finally { scope.cancel(); server.shutdown() }
    }
    @Test fun closeOnlyDetachesWhileExplicitCancelUsesCommand() = runBlocking {
        val server = MockWebServer(); server.start(); val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val paths = CopyOnWriteArrayList<String>(); var cancelled = false
            server.dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse {
                    paths += request.path!!
                    return when {
                        request.path!!.endsWith("/cancel") -> { cancelled = true; MockResponse().setBody(run("cancelled")) }
                        request.path!!.endsWith("/stream") -> MockResponse().setHeader("Content-Type", "text/event-stream").setHeader("x-vercel-ai-ui-message-stream", "v1").setBody("data: {\"type\":\"start\",\"messageId\":\"assistant\"}\n\n")
                        else -> MockResponse().setBody(page(active = !cancelled))
                    }
                }
            }
            val first = ConversationSession(client(server), "alice", store = MemoryConversationOutboxStore(), scope = scope)
            first.refresh(); first.close(); assertFalse(paths.any { it.endsWith("/cancel") })
            val second = ConversationSession(client(server), "alice", store = MemoryConversationOutboxStore(), scope = scope)
            second.refresh(); second.cancel(); assertTrue(paths.any { it.endsWith("/cancel") })
            // A stream event during the cancel's read keeps the run active until a later read (contracts/message-store.md, Active).
            withTimeout(10_000) { while (second.state.value.busy) delay(20) }
            second.close()
        } finally { scope.cancel(); server.shutdown() }
    }
    @Test fun retryWithoutPendingCommandRecoversHistoryInsteadOfPostingAgain() = runBlocking {
        val server = MockWebServer(); server.start(); val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val session = ConversationSession(client(server), "alice", store = MemoryConversationOutboxStore(), scope = scope)
            server.enqueue(MockResponse().setResponseCode(503)); session.refresh()
            assertTrue(session.state.value.connectionLost)
            server.enqueue(MockResponse().setBody(page(message("assistant", "assistant", 1, "Recovered"))))
            session.retryPending()
            assertEquals("Recovered", session.state.value.messages.single().text)
            assertFalse(session.state.value.connectionLost)
            assertEquals("GET", server.takeRequest().method); assertEquals("GET", server.takeRequest().method)
            session.close()
        } finally { scope.cancel(); server.shutdown() }
    }
    @Test fun pendingCommandCannotBeOverwrittenAndAccountMismatchCannotSend() = runBlocking {
        val server = MockWebServer(); server.start(); val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val store = MemoryConversationOutboxStore(); val original = OutboxEntry(PendingMessage("alice", MessageCommand.create("Original"))); store.save(original)
            val session = ConversationSession(client(server), "alice", store = store, scope = scope)
            try { session.send("Replacement"); fail("Expected unresolved-message protection") } catch (_: IllegalStateException) {}
            assertEquals(original, store.load("alice", null)); assertEquals(0, server.requestCount); session.close()
            try { PendingMessage("bob", MessageCommand.create("Private")).send(client(server)); fail("Expected ownership rejection") } catch (_: AccountChangedException) {}
            assertEquals(0, server.requestCount)
        } finally { scope.cancel(); server.shutdown() }
    }
}

package ai.impo.client

import kotlinx.coroutines.*
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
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
    /** A run that ends with no words: its reply has only what a later read brings, such as a file or a card. */
    private fun wordless() = listOf("""{"type":"start","messageId":"assistant"}""",
        """{"type":"data-instant-submission","data":{"schemaVersion":1,"submissionId":"run","status":"completed"}}""", """{"type":"finish"}""", "[DONE]").joinToString("") { "data: $it\n\n" }
    private val fileOnly = """{"id":"assistant","role":"assistant","sequence":2,"text":"","status":"completed","createdAt":"2026-12-08T00:00:00Z","parts":[{"type":"data-instant-file","id":"f1","data":{"schemaVersion":1,"fileId":"f1","name":"card.png","mediaType":"image/png","sizeBytes":3}}]}"""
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
            val id = session.state.value.outgoing.single().delivery.clientId
            assertEquals("the message and, from the receipt, its reply", listOf(id, ChatTimeline.replyKey(id)), session.state.value.entries.map { it.key })
            assertTrue(session.state.value.entries.last().open)
            assertNull("history has not returned the message yet", session.state.value.entries.first().server)
            releaseHistory.countDown()
            withTimeout(3000) { while (session.state.value.hasPendingMessage) delay(10) }
            assertFalse(session.state.value.canRetryPendingMessage)
            withTimeout(3000) { while (session.state.value.outgoing.isNotEmpty()) delay(10) }
            val entries = session.state.value.entries
            assertEquals("the read fills the row the tap made", id, entries.first().key)
            assertEquals("user", entries.first().server?.id)
            assertEquals(1, entries.first().sequence)
            assertNull("the saved input left with the outgoing row", entries.first().local)
            assertTrue("no other row came", entries.drop(1).all { it.key == ChatTimeline.replyKey(id) })
            assertEquals(id, session.state.value.messages.first { it.id == "user" }.clientMessageId)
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
            val lost = first.state.value.entries.single { it.key == original.clientMessageId }
            assertEquals("the failure is a state of the message's row", TimelinePhase.Failed, lost.phase)
            assertTrue("a send without a receipt has no reply row", first.state.value.entries.none { it.kind == TimelineKind.Reply && it.clientId == lost.key })
            first.close()
            val reopened = ConversationSession(client(server), "alice", store = store, scope = scope)
            reopened.retryPending()
            withTimeout(5000) { while (reopened.state.value.messages.none { it.text == "Final response" } || reopened.state.value.hasPendingMessage) delay(20) }
            assertEquals(2, sends.get()); assertEquals(posted[0], posted[1])
            assertNull(store.load("alice", null)); assertFalse(reopened.state.value.busy)
            reopened.close()
        } finally { scope.cancel(); server.shutdown() }
    }

    @Test fun anAskIsOneRowFromTheTapAndItsReplyOneRowFromTheReceipt() = runBlocking {
        val server = MockWebServer(); server.start()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val posted = CountDownLatch(1); val admit = CountDownLatch(1); val streaming = CountDownLatch(1)
        val asked = java.util.concurrent.atomic.AtomicBoolean(false); val complete = java.util.concurrent.atomic.AtomicBoolean(false)
        val earlier = message("u0", "user", 1, "Earlier") + "," + message("a0", "assistant", 2, "Earlier answer")
        try {
            server.dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse = when {
                    request.path == "/api/v1/conversation/messages" -> {
                        posted.countDown(); admit.await(5, TimeUnit.SECONDS); asked.set(true)
                        MockResponse().setResponseCode(202).setBody(receipt)
                    }
                    request.path == "/api/v1/submissions/run" -> MockResponse().setBody(run(if (complete.get()) "completed" else "running"))
                    request.path == "/api/v1/submissions/run/stream" -> {
                        streaming.await(5, TimeUnit.SECONDS); complete.set(true)
                        MockResponse().setHeader("Content-Type", "text/event-stream").setHeader("x-vercel-ai-ui-message-stream", "v1").setBody(stream())
                    }
                    request.path!!.startsWith("/api/v1/conversation?") -> MockResponse().setBody(when {
                        !asked.get() -> page(earlier)
                        complete.get() -> page(earlier + "," + message("user", "user", 3, "Hello") + "," + message("assistant", "assistant", 4, "Final response"))
                        else -> page(earlier + "," + message("user", "user", 3, "Hello") + "," + message("assistant", "assistant", 4, "", "streaming"), active = true)
                    })
                    else -> MockResponse().setResponseCode(404)
                }
            }
            val session = ConversationSession(client(server), "alice", store = MemoryConversationOutboxStore(), scope = scope)
            val witness = TimelineWitness()
            val collector = scope.launch(start = CoroutineStart.UNDISPATCHED) { session.state.collect { state -> witness.record(state.entries) } }
            fun keys() = session.state.value.entries.map { it.key }
            session.refresh()
            assertEquals(listOf("u0", "a0"), keys())
            val sending = async(Dispatchers.Default) { session.send("Hello") }
            assertTrue(posted.await(5, TimeUnit.SECONDS))
            val id = session.state.value.outgoing.single().delivery.clientId
            assertEquals("the message is a row from the tap; Thinking does not show before the receipt", listOf("u0", "a0", id), keys())
            assertEquals(TimelinePhase.Sending, session.state.value.entries.last().phase)
            admit.countDown(); sending.await()
            assertEquals("the receipt adds the reply's row", listOf("u0", "a0", id, ChatTimeline.replyKey(id)), keys())
            assertTrue("Thinking is the open reply row", session.state.value.entries.last().open)
            assertEquals(TimelinePhase.Sent, session.state.value.entries[2].phase)
            streaming.countDown()
            withTimeout(5000) {
                while (session.state.value.busy || session.state.value.loading || session.state.value.outgoing.isNotEmpty() ||
                    session.state.value.entries.last().let { it.open || it.server?.text != "Final response" }) delay(20)
            }
            val entries = session.state.value.entries
            assertEquals("the words and the end are states of the same rows", listOf("u0", "a0", id, ChatTimeline.replyKey(id)), entries.map { it.key })
            assertEquals("user", entries[2].server?.id)
            assertEquals(3, entries[2].sequence)
            assertEquals("assistant", entries[3].server?.id)
            assertEquals(4, entries[3].sequence)
            collector.cancelAndJoin()
            witness.check()
            session.close()
        } finally { admit.countDown(); streaming.countDown(); scope.cancel(); server.shutdown() }
    }

    @Test fun aGadgetEventThatGetsNoAnswerDrawsNoRowAndOneThatDoesGetsItsRowWithTheFirstWords() = runBlocking {
        val server = MockWebServer(); server.start()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val streaming = CountDownLatch(1)
        val complete = java.util.concurrent.atomic.AtomicBoolean(false)
        val event = """{"id":"event","role":"user","sequence":1,"text":"Door opened","status":"completed","createdAt":"2026-12-08T00:00:00Z","parts":[{"type":"data-impo-gadget","data":{"origin":"event","name":"door_opened","label":"Door opened"}}]}"""
        try {
            server.dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse = when {
                    request.path == "/api/v1/submissions/run" -> MockResponse().setBody(run(if (complete.get()) "completed" else "running"))
                    request.path == "/api/v1/submissions/run/stream" -> {
                        streaming.await(5, TimeUnit.SECONDS); complete.set(true)
                        MockResponse().setHeader("Content-Type", "text/event-stream").setHeader("x-vercel-ai-ui-message-stream", "v1").setBody(stream())
                    }
                    request.path!!.startsWith("/api/v1/conversation?") -> MockResponse().setBody(
                        if (complete.get()) page(event + "," + message("assistant", "assistant", 2, "Final response"))
                        else page(event + "," + message("assistant", "assistant", 2, "", "streaming"), active = true))
                    else -> MockResponse().setResponseCode(404)
                }
            }
            val session = ConversationSession(client(server), "alice", store = MemoryConversationOutboxStore(), scope = scope)
            val witness = TimelineWitness()
            val collector = scope.launch(start = CoroutineStart.UNDISPATCHED) { session.state.collect { state -> witness.record(state.entries) } }
            session.refresh()
            assertTrue("the run works", session.state.value.busy)
            assertEquals("a run that may stay quiet draws no Thinking row", listOf("event"), session.state.value.entries.map { it.key })
            streaming.countDown()
            withTimeout(5000) {
                while (session.state.value.busy || session.state.value.loading ||
                    session.state.value.entries.last().let { it.open || it.server?.text != "Final response" }) delay(20)
            }
            assertEquals("the reply's row comes with its first words", listOf("event", "assistant"), session.state.value.entries.map { it.key })
            collector.cancelAndJoin()
            witness.check()
            session.close()
        } finally { streaming.countDown(); scope.cancel(); server.shutdown() }
    }

    /**
     * Round 6 (nav/verify-timeline-6.md): another member's reply was already running with words when the read
     * showed it, with the Debug trace the read gives. The first stream snapshot made the message again without the
     * trace, the trace line left the row and the question above moved down 44.2 dp.
     */
    @Test fun aRunningReplyFromAReadKeepsEveryPartOfItsRowWhenItsStreamStarts() = runBlocking {
        val server = MockWebServer(); server.start()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val streaming = CountDownLatch(1); val lastRead = CountDownLatch(1)
        val complete = java.util.concurrent.atomic.AtomicBoolean(false)
        val trace = """"trace":{"turnId":"turn","submissionId":"run"}"""
        val asked = """{"id":"user","role":"user","sequence":1,"text":"What should we bring?","status":"completed","createdAt":"2026-12-08T00:00:00Z","clientMessageId":"bob-c1","addressedTo":"agent","author":{"name":"Bob","self":false,"kind":"member","userId":"bob"},$trace}"""
        fun reply(text: String, status: String) = """{"id":"assistant","role":"assistant","sequence":2,"text":"$text","status":"$status","createdAt":"2026-12-08T00:00:00Z",$trace}"""
        try {
            server.dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse = when {
                    request.path == "/api/v1/submissions/run" -> MockResponse().setBody(run(if (complete.get()) "completed" else "running"))
                    request.path == "/api/v1/submissions/run/stream" -> {
                        streaming.await(5, TimeUnit.SECONDS); complete.set(true)
                        MockResponse().setHeader("Content-Type", "text/event-stream").setHeader("x-vercel-ai-ui-message-stream", "v1").setBody(stream())
                    }
                    request.path!!.startsWith("/api/v1/conversation?") -> {
                        if (complete.get()) { lastRead.await(5, TimeUnit.SECONDS); MockResponse().setBody(page(asked + "," + reply("Final response", "completed"))) }
                        else MockResponse().setBody(page(asked + "," + reply("Final", "running"), active = true))
                    }
                    else -> MockResponse().setResponseCode(404)
                }
            }
            val session = ConversationSession(client(server), "alice", store = MemoryConversationOutboxStore(), scope = scope)
            val witness = TimelineWitness()
            val collector = scope.launch(start = CoroutineStart.UNDISPATCHED) { session.state.collect { state -> witness.record(state.entries) } }
            fun reply() = session.state.value.entries.last()
            session.refresh()
            assertEquals("another member's ask is keyed by its client id, the reply by its server id", listOf("bob-c1", "assistant"), session.state.value.entries.map { it.key })
            assertEquals("Final", reply().server?.text)
            assertEquals(MessageTrace("turn", "run"), reply().server?.trace)
            assertTrue(reply().open)
            streaming.countDown()
            withTimeout(5000) { while (reply().server?.text != "Final response") delay(10) }
            assertEquals("the stream's words take nothing from the row", MessageTrace("turn", "run"), reply().server?.trace)
            lastRead.countDown()
            withTimeout(5000) { while (session.state.value.busy || session.state.value.loading || reply().open) delay(20) }
            assertEquals(listOf("bob-c1", "assistant"), session.state.value.entries.map { it.key })
            assertEquals(MessageTrace("turn", "run"), reply().server?.trace)
            collector.cancelAndJoin()
            witness.check()
            session.close()
        } finally { streaming.countDown(); lastRead.countDown(); scope.cancel(); server.shutdown() }
    }

    /**
     * contracts/message-store.md, rule 5, parts. A read shows a running reply that already has a card. Its stream
     * replays the run from the start, so the first snapshots have the words and not yet the call. Parts taken from
     * the snapshot alone would take the card out of the row and put it back a moment later.
     */
    @Test fun aCardFromAReadStaysOnItsReplyWhileItsStreamReplays() = runBlocking {
        val server = MockWebServer(); server.start()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val streaming = CountDownLatch(1); val lastRead = CountDownLatch(1)
        val complete = java.util.concurrent.atomic.AtomicBoolean(false)
        val browser = "0b9f3c1e-6f0a-4c56-9b1d-3f1f2a7c9e10"
        val call = """"toolCallId":"call-1","toolName":"impo_browser","input":{"action":"open","url":"https://example.com"}"""
        val output = """"output":{"kind":"browser","browserId":"$browser","title":"Example"}"""
        val asked = message("user", "user", 1, "Open the page")
        fun reply(text: String, status: String) = """{"id":"assistant","role":"assistant","sequence":2,"text":"$text","status":"$status","createdAt":"2026-12-08T00:00:00Z","parts":[{"type":"dynamic-tool",$call,"state":"output-available",$output}]}"""
        fun events(vararg values: String) = values.joinToString("") { "data: $it\n\n" }
        val rest = events("""{"type":"tool-input-available",$call}""", """{"type":"tool-output-available","toolCallId":"call-1",$output}""",
            """{"type":"text-delta","id":"text","delta":" for you"}""", """{"type":"text-end","id":"text"}""",
            """{"type":"data-instant-submission","data":{"schemaVersion":1,"submissionId":"run","status":"completed"}}""", """{"type":"finish"}""", "[DONE]")
        val words = events("""{"type":"start","messageId":"assistant"}""", """{"type":"text-start","id":"text"}""", """{"type":"text-delta","id":"text","delta":"Opening the page"}""")
            .let { it + ": " + "-".repeat(maxOf(0, rest.length - it.length)) + "\n\n" }
        try {
            server.dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse = when {
                    request.path == "/api/v1/submissions/run" -> MockResponse().setBody(run(if (complete.get()) "completed" else "running"))
                    request.path == "/api/v1/submissions/run/stream" -> {
                        streaming.await(5, TimeUnit.SECONDS); complete.set(true)
                        MockResponse().setHeader("Content-Type", "text/event-stream").setHeader("x-vercel-ai-ui-message-stream", "v1")
                            .setBody(words + rest).throttleBody(words.length.toLong(), 600, TimeUnit.MILLISECONDS)
                    }
                    request.path!!.startsWith("/api/v1/conversation?") -> {
                        if (complete.get()) { lastRead.await(5, TimeUnit.SECONDS); MockResponse().setBody(page(asked + "," + reply("Opening the page for you", "completed"))) }
                        else MockResponse().setBody(page(asked + "," + reply("Opening", "running"), active = true))
                    }
                    else -> MockResponse().setResponseCode(404)
                }
            }
            val session = ConversationSession(client(server), "alice", store = MemoryConversationOutboxStore(), scope = scope)
            val witness = TimelineWitness()
            val collector = scope.launch(start = CoroutineStart.UNDISPATCHED) { session.state.collect { state -> witness.record(state.entries) } }
            fun reply() = session.state.value.entries.last()
            fun cards() = reply().server?.browserCards.orEmpty().map { it.browserId }
            session.refresh()
            assertEquals(listOf("user", "assistant"), session.state.value.entries.map { it.key })
            assertEquals(listOf(browser), cards())
            streaming.countDown()
            withTimeout(5000) { while (reply().server?.text != "Opening the page") delay(10) }
            assertEquals("the replay has the words and not yet the call: the card stays", listOf(browser), cards())
            withTimeout(5000) { while (reply().server?.text != "Opening the page for you") delay(10) }
            assertEquals("the replayed call is the same card, not a second one", listOf(browser), cards())
            assertEquals(1, reply().server?.parts?.size)
            lastRead.countDown()
            withTimeout(5000) { while (session.state.value.busy || session.state.value.loading || reply().open) delay(20) }
            assertEquals(listOf("user", "assistant"), session.state.value.entries.map { it.key })
            assertEquals(listOf(browser), cards())
            collector.cancelAndJoin()
            witness.check()
            session.close()
        } finally { streaming.countDown(); lastRead.countDown(); scope.cancel(); server.shutdown() }
    }

    /**
     * contracts/timeline.md, rule 6. The read that follows the receipt is still going when the run ends with no
     * words. Its page is from before the end, so it does not settle the reply: Thinking stays, and the read after
     * it brings the reply's file into the same row.
     */
    @Test fun aReadFromBeforeTheEndOfARunDoesNotSettleItsReply() = runBlocking {
        val server = MockWebServer(); server.start()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val reading = CountDownLatch(1); val early = CountDownLatch(1); val later = CountDownLatch(1)
        val reads = AtomicInteger()
        val asked = message("user", "user", 1, "Send me the card")
        try {
            server.dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse = when {
                    request.path == "/api/v1/conversation/messages" -> MockResponse().setResponseCode(202).setBody(receipt)
                    request.path == "/api/v1/submissions/run" -> MockResponse().setBody(run("completed"))
                    request.path == "/api/v1/submissions/run/stream" -> {
                        reading.await(5, TimeUnit.SECONDS)
                        MockResponse().setHeader("Content-Type", "text/event-stream").setHeader("x-vercel-ai-ui-message-stream", "v1").setBody(wordless())
                    }
                    request.path!!.startsWith("/api/v1/conversation?") -> if (reads.incrementAndGet() == 1) {
                        reading.countDown(); early.await(5, TimeUnit.SECONDS)
                        MockResponse().setBody(page(asked + "," + message("assistant", "assistant", 2, "", "streaming"), active = true))
                    } else { later.await(5, TimeUnit.SECONDS); MockResponse().setBody(page(asked + "," + fileOnly)) }
                    else -> MockResponse().setResponseCode(404)
                }
            }
            val session = ConversationSession(client(server), "alice", store = MemoryConversationOutboxStore(), scope = scope)
            val witness = TimelineWitness()
            val collector = scope.launch(start = CoroutineStart.UNDISPATCHED) { session.state.collect { state -> witness.record(state.entries) } }
            fun keys() = session.state.value.entries.map { it.key }
            fun reply() = session.state.value.entries.last()
            session.send("Send me the card")
            val id = session.state.value.entries.first().key
            val rows = listOf(id, ChatTimeline.replyKey(id))
            assertEquals("the reply's row comes with the receipt", rows, keys())
            withTimeout(5000) { while (session.state.value.activeSubmissionIds.isNotEmpty()) delay(10) }
            assertEquals("the run ended with no words: Thinking stays", rows, keys())
            assertTrue(reply().open)
            early.countDown()
            withTimeout(5000) { while (!session.state.value.historyChecked) delay(10) }
            assertEquals("a read from before the end of the run does not settle its reply", rows, keys())
            assertTrue(reply().open)
            later.countDown()
            withTimeout(5000) { while (reply().open) delay(10) }
            assertEquals("the reply's file fills the Thinking row", rows, keys())
            assertEquals(listOf("f1"), reply().server?.files?.map { it.fileId })
            withTimeout(8000) { while (session.state.value.busy || session.state.value.loading || session.state.value.historyHydrating) delay(20) }
            assertEquals(rows, keys())
            collector.cancelAndJoin()
            witness.check()
            session.close()
        } finally { reading.countDown(); early.countDown(); later.countDown(); scope.cancel(); server.shutdown() }
    }

    /**
     * contracts/timeline.md, rule 6. The read that follows the receipt started while the run was followed. Its page
     * ends the run and shows the reply with nothing in it, before the stream has said anything. That read does not
     * settle: the session reads once more, and the reply's file fills the Thinking row. The stream's end with no
     * words then takes nothing away.
     */
    @Test fun aReadThatBeganWhileItsRunWasFollowedDoesNotTakeTheReplyRowAway() = runBlocking {
        val server = MockWebServer(); server.start()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val streaming = CountDownLatch(1); val later = CountDownLatch(1)
        val reads = AtomicInteger()
        val asked = message("user", "user", 1, "Send me the card")
        try {
            server.dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse = when {
                    request.path == "/api/v1/conversation/messages" -> MockResponse().setResponseCode(202).setBody(receipt)
                    request.path == "/api/v1/submissions/run" -> MockResponse().setBody(run("completed"))
                    request.path == "/api/v1/submissions/run/stream" -> {
                        streaming.await(5, TimeUnit.SECONDS)
                        MockResponse().setHeader("Content-Type", "text/event-stream").setHeader("x-vercel-ai-ui-message-stream", "v1").setBody(wordless())
                    }
                    request.path!!.startsWith("/api/v1/conversation?") ->
                        if (reads.incrementAndGet() == 1) MockResponse().setBody(page(asked + "," + message("assistant", "assistant", 2, "")))
                        else { later.await(5, TimeUnit.SECONDS); MockResponse().setBody(page(asked + "," + fileOnly)) }
                    else -> MockResponse().setResponseCode(404)
                }
            }
            val session = ConversationSession(client(server), "alice", store = MemoryConversationOutboxStore(), scope = scope)
            val witness = TimelineWitness()
            val collector = scope.launch(start = CoroutineStart.UNDISPATCHED) { session.state.collect { state -> witness.record(state.entries) } }
            fun keys() = session.state.value.entries.map { it.key }
            fun reply() = session.state.value.entries.last()
            session.send("Send me the card")
            val id = session.state.value.entries.first().key
            val rows = listOf(id, ChatTimeline.replyKey(id))
            assertEquals("the reply's row comes with the receipt", rows, keys())
            withTimeout(5000) { while (!session.state.value.historyChecked) delay(10) }
            assertEquals("the page ends the run and has nothing of the reply yet: Thinking stays", rows, keys())
            assertTrue(reply().open)
            later.countDown()
            withTimeout(5000) { while (reply().open) delay(10) }
            assertEquals("the reply's file fills the Thinking row", rows, keys())
            assertEquals(listOf("f1"), reply().server?.files?.map { it.fileId })
            streaming.countDown()
            withTimeout(8000) { while (reads.get() < 3 || session.state.value.busy || session.state.value.loading) delay(20) }
            assertEquals(rows, keys())
            assertEquals("a stream that ends with no words takes nothing from the row", listOf("f1"), reply().server?.files?.map { it.fileId })
            collector.cancelAndJoin()
            witness.check()
            session.close()
        } finally { streaming.countDown(); later.countDown(); scope.cancel(); server.shutdown() }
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
            assertFalse("a refusal has no Retry", first.state.value.outgoing.single().delivery.canRetry)
            first.close()
            val reopened = ConversationSession(client(server), "alice", store = store, scope = scope)
            reopened.refresh()
            assertEquals("Existing reply", reopened.state.value.messages.single().text)
            assertTrue(reopened.state.value.hasPendingMessage)
            assertEquals(original, store.load("alice", null))
            assertEquals("Loading history does not resend the voice", 1, posted.size)
            assertFalse(reopened.state.value.outgoing.single().delivery.canRetry)
            assertTrue("the refused clip never blocks Send", reopened.state.value.canSendMore)
            reopened.retryPending()
            assertEquals("a refused clip is never sent again", 1, posted.size)
            assertEquals(original, store.load("alice", null))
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
    @Test fun aSavedUnsentMessageStaysWhenANewOneIsSentAndAccountMismatchCannotSend() = runBlocking {
        val server = MockWebServer(); server.start(); val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val store = MemoryConversationOutboxStore(); val original = OutboxEntry(PendingMessage("alice", MessageCommand.create("Original"))); store.save(original)
            val session = ConversationSession(client(server), "alice", store = store, scope = scope)
            server.enqueue(MockResponse().setResponseCode(503))
            session.send("Replacement")
            val posted = ProtocolJson.parseToJsonElement(server.takeRequest().body.readUtf8()).jsonObject
            assertEquals("Replacement", posted.getValue("text").jsonPrimitive.content)
            assertEquals(original, store.load("alice", null)); assertEquals(1, server.requestCount)
            assertEquals(listOf("Original", "Replacement"), store.loadAll("alice", null).map { it.pending!!.command.text })
            session.close()
            try { PendingMessage("bob", MessageCommand.create("Private")).send(client(server)); fail("Expected ownership rejection") } catch (_: AccountChangedException) {}
            assertEquals(1, server.requestCount)
        } finally { scope.cancel(); server.shutdown() }
    }
}

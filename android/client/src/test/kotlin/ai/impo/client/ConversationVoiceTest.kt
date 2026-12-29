package ai.impo.client

import kotlinx.coroutines.*
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.*
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.*
import org.junit.Assert.*
import org.junit.Test
import java.nio.file.Files
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

class ConversationVoiceTest {
    private val transcript = "你好 👋 — remember this"
    private val receipt = ProtocolJson.encodeToString(VoiceMessageReceipt("user-voice", "run-voice", transcript))
    private val run = """{"submissionId":"run-voice","messageId":"assistant","status":"completed"}"""
    private fun page(includeVoice: Boolean = false, files: List<DeliveredFile> = emptyList()) = ProtocolJson.encodeToString(ConversationPage("main",
        if (includeVoice) listOf(ConversationMessage("user-voice", "user", 1, transcript, "completed", "2026-10-01T00:00:00.000Z", parts = files.map { it.part() })) else emptyList()))
    private fun client(server: MockWebServer, provider: TokenProvider = StaticTokenProvider("alice-token", "alice")) =
        ImpoClient(server.url("/").toString(), provider, true, OkHttpClient.Builder().readTimeout(2, TimeUnit.SECONDS).build())

    private fun assertAcceptedOverlay(state: ConversationState, files: List<DeliveredFile> = emptyList()) {
        val row = state.outgoing.single()
        assertEquals("saved-voice", row.delivery.clientId)
        assertEquals("user-voice", row.delivery.serverMessageId)
        assertEquals("run-voice", row.delivery.receiptKey)
        assertEquals(transcript, row.delivery.text)
        assertEquals("accepted", row.delivery.phase); assertFalse(row.delivery.canRetry)
        assertEquals(files, row.files)
        val projection = OutgoingDelivery.project(row.delivery.scope, row.delivery, state.messages.map {
            OutgoingDelivery.Message(row.delivery.scope, it.id, it.role, it.clientMessageId)
        })
        assertTrue(projection.localVisible); assertEquals(1, projection.visibleUserRows); assertNull(projection.matchedServerId)
        assertTrue(state.messages.isEmpty()); assertNull(state.pendingVoice)
        assertFalse(state.hasPendingMessage); assertTrue(state.hasSavedMessageReceipt); assertNull(state.sendError)
    }
    private fun assertFrozenVoice(original: OutboxEntry, actual: OutboxEntry) {
        assertEquals(original.accountId, actual.accountId); assertEquals(original.taskId, actual.taskId)
        assertEquals(original.clientMessageId, actual.clientMessageId)
        assertEquals(original.voice!!.command, actual.voice!!.command)
        assertEquals(original.voice.deviceId, actual.voice.deviceId); assertEquals(original.voice.files, actual.voice.files)
        assertEquals(original.route, actual.route); assertEquals(original.gadgetTarget, actual.gadgetTarget)
        assertEquals(original.feedSource, actual.feedSource); assertEquals(original.groupFiles, actual.groupFiles)
        assertEquals(original.devicePrepared, actual.devicePrepared); assertEquals(original.pending, actual.pending)
        assertNull(actual.receipt); assertNull(actual.taskReceipt); assertNull(actual.groupReceipt); assertNull(actual.acceptedVoiceText)
    }

    @Test fun aSavedClipSurvivesALostResponseAndRestartsThenRecoversWithoutAnotherPost() = runBlocking {
        val directory = Files.createTempDirectory("impo-voice-outbox").toFile()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        MockWebServer().use { server ->
            try {
                val posted = CopyOnWriteArrayList<String>()
                val calls = AtomicInteger()
                val recover = AtomicBoolean(false)
                val files = listOf(DeliveredFile("original-file", "Original.pdf", "application/pdf", 4))
                server.dispatcher = object : Dispatcher() {
                    override fun dispatch(request: RecordedRequest): MockResponse = when {
                        request.path == "/api/v1/conversation/voice-messages" -> {
                            posted += request.body.readUtf8()
                            if (calls.incrementAndGet() == 1) MockResponse().setSocketPolicy(SocketPolicy.DISCONNECT_AFTER_REQUEST)
                            else MockResponse().setResponseCode(202).setBody(receipt)
                        }
                        request.path == "/api/v1/submissions/run-voice" -> if (recover.get()) MockResponse().setBody(run) else MockResponse().setResponseCode(503)
                        request.path!!.startsWith("/api/v1/conversation?") -> MockResponse().setBody(page(includeVoice = recover.get(), files = files))
                        else -> MockResponse().setResponseCode(404)
                    }
                }
                val original = OutboxEntry(voice = savedVoice(deviceId = "frozen-device",
                    command = savedVoiceCommand(attachmentIds = listOf("original-file"), steer = true)).copy(files = files))
                var store = FileConversationOutboxStore(directory)
                store.save(original)
                val first = ConversationSession(client(server), "alice", store = store, scope = scope, deviceId = { "new-device-must-not-be-used" })
                first.retryPending()
                assertEquals(1, posted.size)
                assertEquals("frozen-device", ProtocolJson.parseToJsonElement(posted[0]).jsonObject.getValue("deviceId").jsonPrimitive.content)
                val failed = store.load("alice", null)!!
                assertFrozenVoice(original, failed)
                assertEquals("failed", failed.delivery!!.phase); assertEquals("unconfirmed", failed.delivery.failureCode)
                assertTrue(failed.delivery.canRetry)
                assertEquals(original.clientMessageId, first.state.value.pendingVoice!!.clientMessageId)
                assertFalse(first.state.value.pendingVoice!!.transcribing)
                assertTrue(first.state.value.hasPendingMessage); assertNull(first.state.value.sendError)
                assertNull(store.load("bob", null)); assertNull(store.load("alice", "task"))
                first.close()

                store = FileConversationOutboxStore(directory)
                val second = ConversationSession(client(server), "alice", store = store, scope = scope, deviceId = { "new-device-must-not-be-used" })
                second.refresh()
                assertEquals(1, posted.size)
                assertFrozenVoice(original, store.load("alice", null)!!)
                assertTrue(second.state.value.outgoing.single().delivery.canRetry)
                assertEquals(original.clientMessageId, second.state.value.pendingVoice!!.clientMessageId)
                second.retryPending()
                assertEquals(2, posted.size)
                assertEquals(posted[0], posted[1])
                assertAcceptedOverlay(second.state.value, files)
                val accepted = store.load("alice", null)!!
                assertEquals(transcript, accepted.acceptedVoiceText)
                assertEquals("user-voice", accepted.receipt!!.messageId)
                second.close()

                recover.set(true)
                store = FileConversationOutboxStore(directory)
                val third = ConversationSession(client(server), "alice", store = store, scope = scope)
                third.retryPending()
                withTimeout(3000) { while (store.load("alice", null) != null || third.state.value.outgoing.isNotEmpty()) delay(10) }
                assertEquals(2, posted.size)
                assertEquals(listOf(transcript), third.state.value.messages.map { it.text })
                assertNull(store.load("alice", null))
                assertTrue(store.loadDeliveries("alice", null).isEmpty())
                assertEquals(0, store.count("alice"))
                directory.listFiles()!!.forEach { file ->
                    assertTrue(file.name.startsWith("delivery-"))
                    assertEquals(JsonArray(emptyList()), ProtocolJson.parseToJsonElement(file.readText()))
                }
                third.close()
            } finally { scope.cancel(); directory.deleteRecursively() }
        }
    }

    @Test fun aSavedClipShowsItsPendingBubbleWhileSendingAndAcceptedTextUsesServerIdentity() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        MockWebServer().use { server ->
            val admit = CountDownLatch(1)
            val posted = CompletableDeferred<Unit>()
            val posts = AtomicInteger()
            server.dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse {
                    if (request.path == "/api/v1/conversation/voice-messages") {
                        posts.incrementAndGet(); posted.complete(Unit)
                        if (!admit.await(3, TimeUnit.SECONDS)) return MockResponse().setResponseCode(503)
                        return MockResponse().setResponseCode(202).setBody(receipt)
                    }
                    return MockResponse().setResponseCode(503)
                }
            }
            val store = MemoryConversationOutboxStore(); val cache = MemoryConversationCacheStore()
            store.save(OutboxEntry(voice = savedVoice()))
            val session = ConversationSession(client(server), "alice", store = store, scope = scope, cacheStore = cache)
            try {
                val sending = async(Dispatchers.Default) { session.retryPending() }
                withTimeout(3000) { posted.await() }
                assertTrue(session.state.value.pendingVoice!!.transcribing)
                assertTrue(session.state.value.busy)
                assertTrue(session.state.value.messages.isEmpty())
                val pending = session.state.value.outgoing.single().delivery
                assertEquals("saved-voice", pending.clientId); assertEquals("sending", pending.phase); assertNull(pending.serverMessageId)
                assertNotNull(store.load("alice", null)?.voice)
                admit.countDown(); sending.await()
                assertAcceptedOverlay(session.state.value)
                session.refresh()
                assertTrue(session.state.value.connectionLost)
                assertAcceptedOverlay(session.state.value)
                assertEquals("run-voice", session.state.value.activeSubmissionId)
                assertTrue(cache.open("alice", null).latest().isEmpty()); assertNull(cache.open("alice", null).newestSequence())
                session.retryPending()
                assertEquals(1, posts.get()); assertAcceptedOverlay(session.state.value)
                assertNotNull(store.load("alice", null)?.voice)
            } finally { admit.countDown(); session.close(); scope.cancel() }
        }
    }

    @Test fun anEmptyTranscriptDropsTheSavedClip() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        MockWebServer().use { server ->
            try {
                server.enqueue(MockResponse().setResponseCode(422).setBody("""{"error":{"code":"empty_transcript","message":"No speech heard","retryable":false}}"""))
                val store = MemoryConversationOutboxStore()
                store.save(OutboxEntry(voice = savedVoice()))
                val session = ConversationSession(client(server), "alice", store = store, scope = scope)
                session.retryPending()
                val rejected = ProtocolJson.parseToJsonElement(server.takeRequest().body.readUtf8()).jsonObject.getValue("clientMessageId")
                assertEquals("saved-voice", rejected.jsonPrimitive.content)
                assertNull(store.load("alice", null)); assertNull(session.state.value.pendingVoice)
                assertFalse(session.state.value.hasPendingMessage); assertFalse(session.state.value.busy)
                assertEquals("No speech heard", session.state.value.sendError)
                session.close()
            } finally { scope.cancel() }
        }
    }

    @Test fun offlineHistoryStillRestoresThePendingClipAndANewMessageLeavesWithoutReplacingIt() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        MockWebServer().use { server ->
            try {
                val posts = CopyOnWriteArrayList<String>()
                server.dispatcher = object : Dispatcher() {
                    override fun dispatch(request: RecordedRequest): MockResponse {
                        if (request.method == "POST") posts += "${request.path} ${request.body.readUtf8()}"
                        return MockResponse().setResponseCode(503)
                    }
                }
                val store = MemoryConversationOutboxStore()
                val pending = OutboxEntry(voice = savedVoice())
                store.save(pending)
                val session = ConversationSession(client(server), "alice", store = store, scope = scope)
                session.refresh()
                assertEquals(pending.clientMessageId, session.state.value.pendingVoice!!.clientMessageId)
                assertFalse(session.state.value.pendingVoice!!.transcribing)
                session.send("A new message")
                assertEquals("only the new message is sent", 1, posts.size)
                assertTrue(posts.single().startsWith("/api/v1/conversation/messages "))
                assertTrue(posts.single().contains("A new message"))
                assertEquals(pending, store.load("alice", null))
                assertEquals(2, store.loadAll("alice", null).size)
                assertEquals(pending.clientMessageId, session.state.value.pendingVoice!!.clientMessageId)
                session.close()
            } finally { scope.cancel() }
        }
    }

    @Test fun acceptedTranscriptStaysVisibleWhileHistoryLagsAndAudioWaitsForConfirmation() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        MockWebServer().use { server ->
            try {
                val store = MemoryConversationOutboxStore()
                val accepted = OutboxEntry(voice = savedVoice(),
                    receipt = MessageReceipt("user-voice", "run-voice"), acceptedVoiceText = transcript)
                store.save(accepted)
                server.enqueue(MockResponse().setBody(page()))
                server.enqueue(MockResponse().setBody(run))
                val cache = MemoryConversationCacheStore()
                val session = ConversationSession(client(server), "alice", store = store, scope = scope, cacheStore = cache)
                session.refresh()
                assertAcceptedOverlay(session.state.value)
                assertEquals(accepted, store.load("alice", null))
                assertTrue(cache.open("alice", null).latest().isEmpty()); assertNull(cache.open("alice", null).newestSequence())
                server.enqueue(MockResponse().setBody(page(includeVoice = true)))
                session.refresh()
                assertNull(store.load("alice", null))
                assertFalse(session.state.value.hasPendingMessage); assertTrue(session.state.value.outgoing.isEmpty())
                assertEquals("user-voice", session.state.value.messages.single().id)
                assertEquals(transcript, session.state.value.messages.single().text)
                assertEquals(1, cache.open("alice", null).newestSequence())
                assertEquals(listOf("user-voice"), cache.open("alice", null).latest().map { it.id })
                repeat(3) { assertEquals("GET", server.takeRequest().method) }
                session.close()
            } finally { scope.cancel() }
        }
    }

    @Test fun preVoiceTextOutboxSchemaStillRestoresTheOriginalCommand() {
        val oldJson = """{"pending":{"accountId":"alice","command":{"clientMessageId":"old-id","text":"Original text"},"deviceId":"device"},"receipt":{"messageId":"user","submissionId":"run"}}"""
        val restored = ProtocolJson.decodeFromString<OutboxEntry>(oldJson)
        assertEquals("Original text", restored.pending!!.command.text)
        assertEquals("old-id", restored.clientMessageId)
        assertEquals("alice", restored.accountId)
        assertEquals("user", restored.receipt!!.messageId)
        assertNull(restored.voice)
    }

    @Test fun closingTheLoginCancelsAdmissionSubscriptionButKeepsTheExactUncertainClip() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        MockWebServer().use { server ->
            try {
                server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE))
                val store = MemoryConversationOutboxStore()
                store.save(OutboxEntry(voice = savedVoice()))
                val session = ConversationSession(client(server), "alice", store = store, scope = scope)
                val sending = async(Dispatchers.Default) { session.retryPending() }
                val request = withContext(Dispatchers.IO) { server.takeRequest(2, TimeUnit.SECONDS) }
                assertNotNull(request)
                val pending = store.load("alice", null)!!
                session.close()
                withTimeout(1500) { sending.join() }
                assertTrue(sending.isCancelled)
                assertEquals(pending, store.load("alice", null))
                assertEquals(1, server.requestCount)
                assertEquals("/api/v1/conversation/voice-messages", request!!.path)
                try { session.retryPending(); fail("A closed login must not retry") } catch (_: CancellationException) { }
                assertTrue(scope.isActive) // Closing a conversation never cancels its owner's entire scope.
            } finally { scope.cancel() }
        }
    }

    @Test fun receiptFromReplacedLoginCannotClearOrAcknowledgeTheNewSessionOutbox() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        MockWebServer().use { server ->
            try {
                val current = AtomicBoolean(true)
                val provider = object : TokenProvider {
                    override suspend fun token(): SessionToken {
                        if (!current.get()) throw AccountChangedException()
                        return SessionToken("alice", "old-session")
                    }
                    override suspend fun refresh(rejected: SessionToken) = token()
                }
                server.enqueue(MockResponse().setResponseCode(202).setBody(receipt).setBodyDelay(150, TimeUnit.MILLISECONDS))
                val store = MemoryConversationOutboxStore()
                store.save(OutboxEntry(voice = savedVoice()))
                val old = ConversationSession(client(server, provider), "alice", store = store, scope = scope)
                val sending = async(Dispatchers.Default) { old.retryPending() }
                assertNotNull(withContext(Dispatchers.IO) { server.takeRequest(2, TimeUnit.SECONDS) })
                current.set(false)
                val replacement = OutboxEntry(voice = savedVoice(command = savedVoiceCommand("replacement-voice")))
                store.save(replacement)
                try { sending.await(); fail("Old login should be fenced") } catch (_: AccountChangedException) { }
                val saved = store.loadAll("alice", null)
                assertEquals(replacement, saved.single { it.clientMessageId == replacement.clientMessageId })
                assertTrue("the old login acknowledged nothing", saved.none { it.hasAdmission })
                assertTrue(old.state.value.messages.isEmpty())
                assertEquals(1, server.requestCount)
                old.close()
            } finally { scope.cancel() }
        }
    }
}

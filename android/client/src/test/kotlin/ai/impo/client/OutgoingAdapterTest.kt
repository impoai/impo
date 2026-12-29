package ai.impo.client

import kotlinx.coroutines.*
import kotlinx.serialization.json.*
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.*
import org.junit.Assert.*
import org.junit.Test
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

class OutgoingAdapterTest {
    private fun client(server: MockWebServer) = ImpoClient(server.url("/").toString(), StaticTokenProvider("token", "alice"), true,
        OkHttpClient.Builder().retryOnConnectionFailure(false).readTimeout(2, TimeUnit.SECONDS).build())
    private fun history(id: String? = null) = """{"conversationId":"conversation","messages":${if (id == null) "[]" else """[{"id":"canonical","clientMessageId":"$id","role":"user","sequence":17,"text":"Hello","status":"completed"}]"""},"activeSubmissions":[],"hasMore":false,"nextAfterSequence":17,"nextBeforeSequence":17}"""
    private fun storedHistory(canonical: Boolean = false) = """{"conversationId":"conversation","messages":[{"id":"prior","role":"assistant","sequence":1,"text":"Normal history","status":"completed"}${if (canonical) """,{"id":"canonical","role":"user","sequence":2,"text":"Accepted text","status":"completed"}""" else ""}],"activeSubmissions":[],"hasMore":false,"nextAfterSequence":2,"nextBeforeSequence":1}"""
    @Test fun interruptedUploadResumesTheExactSendInItsOriginalSpace() = runBlocking {
        val directory = kotlin.io.path.createTempDirectory().toFile()
        val accountId = "alice|owner:original-group"
        val firstFile = OutgoingAttachment("first", "First.png", "image/png", 3)
        val middleFile = DeliveredFile("upload_ready", "Second.pdf", "application/pdf", 2)
        val lastFile = OutgoingAttachment("last", "Third.pdf", "application/pdf", 1)
        val batch = OutgoingAttachments("original-origin", "original-group", listOf(firstFile, lastFile))
        val ids = listOf(firstFile.id, "ready", lastFile.id)
        val progress = CompletableDeferred<Unit>()
        val historyGate = java.util.concurrent.CountDownLatch(1)
        try { MockWebServer().use { server ->
            server.dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse = if (request.method == "POST")
                    MockResponse().setResponseCode(201).setBody("""{"messageId":"sent","sequence":7,"text":"Hello"}""")
                else { historyGate.await(5, TimeUnit.SECONDS); MockResponse().setBody(history()) }
            }
            val client = ImpoClient(server.url("/").toString(), StaticTokenProvider("token", accountId), true, owner = batch.ownerId)
            val original = FileConversationOutboxStore(directory)
            val first = ConversationSession(client, accountId, store = original, scope = this,
                attachmentUploader = OutgoingAttachmentUploader { progress.complete(Unit); awaitCancellation() })
            var staged = false
            val send = launch {
                first.send("Hello", ids, MainChatRoute.Members, groupFiles = listOf(firstFile.file, middleFile, lastFile.file),
                    uploads = batch, stage = { staged = true }) { assertTrue(staged) }
            }
            try {
                withTimeout(5_000) { progress.await() }
                assertEquals(0, server.requestCount)
            } finally { first.close(); send.join() }

            val reopened = FileConversationOutboxStore(directory)
            assertTrue(reopened.waitingUploads("other-origin").isEmpty())
            val saved = reopened.waitingUploads(batch.origin).single()
            val preview = ImagePreview("preview", 10, 20)
            val resumed = ConversationSession(client, accountId, store = reopened, scope = this,
                attachmentUploader = OutgoingAttachmentUploader {
                    assertEquals(batch, it)
                    listOf(firstFile.file.copy(preview = preview), lastFile.file)
                })
            try {
                assertTrue(resumed.resumeUploads(saved.clientMessageId))
                val files = reopened.loadDeliveries(accountId, null).single().groupFiles
                assertEquals(listOf(firstFile.file.fileId, middleFile.fileId, lastFile.file.fileId), files.map { it.fileId })
                assertEquals(preview, files.first().preview)
                historyGate.countDown()
                assertFalse(resumed.resumeUploads(saved.clientMessageId))
                val request = server.takeRequest(2, TimeUnit.SECONDS)!!
                assertEquals("original-group", request.getHeader("Impo-Owner"))
                val body = Json.parseToJsonElement(request.body.readUtf8()).jsonObject
                assertEquals(saved.clientMessageId, body.getValue("clientMessageId").jsonPrimitive.content)
                assertEquals(ids, body.getValue("attachmentIds").jsonArray.map { it.jsonPrimitive.content })
            } finally { historyGate.countDown(); resumed.close() }
        } } finally { directory.deleteRecursively() }
    }

    @Test fun rowPrecedesPreparationAndHistoryCannotDiscardFailedWorkflowAdmission() = runBlocking {
        val server = MockWebServer(); val posts = CopyOnWriteArrayList<String>(); val accept = AtomicBoolean(false)
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = when {
                request.path == "/api/v1/conversation/messages" -> {
                    posts += request.body.readUtf8()
                    if (accept.get()) MockResponse().setResponseCode(202).setBody("""{"messageId":"canonical","submissionId":"run"}""")
                    else MockResponse().setResponseCode(503).setBody("""{"error":{"code":"agent_unavailable","message":"DB committed, signal failed","retryable":true}}""")
                }
                request.path!!.startsWith("/api/v1/conversation?") -> MockResponse().setBody(history(posts.firstOrNull()?.let { Json.parseToJsonElement(it).jsonObject.getValue("clientMessageId").jsonPrimitive.content }))
                request.path!!.endsWith("/stream") -> MockResponse().setResponseCode(503)
                else -> MockResponse().setResponseCode(404)
            }
        }
        server.start()
        val owner = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val prepared = CompletableDeferred<String?>(); var captured = false
        val store = MemoryConversationOutboxStore()
        val session = ConversationSession(client(server), "alice", store = store, scope = owner, deviceId = { prepared.await() })
        try {
            val attachmentIds = mutableListOf("file")
            val files = mutableListOf(DeliveredFile("file", "Original.pdf", "application/pdf", 1))
            val sending = async(start = CoroutineStart.UNDISPATCHED) { session.send("Hello", attachmentIds = attachmentIds, groupFiles = files, captured = { captured = true }) }
            assertEquals("Hello", session.state.value.outgoing.single().delivery.text)
            assertTrue(captured); assertTrue(posts.isEmpty())
            assertTrue(store.load("alice", null)!!.pending!!.command.steer)
            attachmentIds += "later-file"; files.clear()
            assertEquals(listOf("file"), store.load("alice", null)?.pending?.command?.attachmentIds)
            assertEquals("Original.pdf", session.state.value.outgoing.single().files.single().name)
            prepared.complete("original-device"); sending.await()
            assertEquals(JsonPrimitive(true), Json.parseToJsonElement(posts.single()).jsonObject["steer"])
            session.refresh()
            val outgoing = session.state.value.outgoing.single().delivery
            assertEquals("failed", outgoing.phase); assertTrue(outgoing.canRetry); assertEquals("canonical", outgoing.serverMessageId)
            assertNotNull(store.load("alice", null))
            assertFalse(OutgoingDelivery.project(outgoing.scope, outgoing, session.state.value.messages.map {
                OutgoingDelivery.Message(outgoing.scope, it.id, it.role, it.clientMessageId)
            }).localVisible)
            val reopened = ConversationSession(client(server), "alice", store = store, scope = owner, deviceId = { error("Preparation must not run twice") })
            reopened.refresh(); assertEquals(1, posts.size)
            accept.set(true); reopened.retryPending()
            assertEquals(2, posts.size); assertEquals(posts[0], posts[1])
            assertTrue(reopened.state.value.outgoing.all { it.delivery.phase == "accepted" })
            assertTrue(reopened.state.value.outgoing.isNotEmpty() || reopened.state.value.messages.any { it.id == "canonical" })
            reopened.close()
        } finally { session.close(); owner.cancel(); server.shutdown() }
    }
    @Test fun definitiveRefusalCanBeDismissedWithoutRepostingOrRemovingHistory() = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setBody(storedHistory()))
            server.enqueue(MockResponse().setResponseCode(422)
                .setBody("""{"error":{"code":"invalid_message","message":"Attachment is invalid","retryable":false}}"""))
            val store = MemoryConversationOutboxStore()
            val session = ConversationSession(client(server), "alice", store = store, scope = this)
            try {
                session.refresh()
                session.send("Keep the rest of the conversation")
                val rejected = session.state.value.outgoing.single().delivery
                assertEquals("failed", rejected.phase)
                assertFalse(rejected.canRetry)
                assertEquals("Attachment is invalid", session.state.value.sendError)
                session.retryPending()
                session.dismissFailed("different-request")
                assertEquals(rejected.clientId, store.load("alice", null)?.clientMessageId)

                session.dismissFailed(rejected.clientId)
                assertEquals(2, server.requestCount)
                assertTrue(session.state.value.outgoing.isEmpty())
                assertNull(store.load("alice", null))
                assertEquals(listOf("prior"), session.state.value.messages.map { it.id })
            } finally { session.close() }
        }
    }

    @Test fun failedLocalStorageDoesNotConsumeTheComposerOrPost() = runBlocking {
        val server = MockWebServer(); server.start()
        val owner = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val store = object : ConversationOutboxStore {
            override suspend fun load(accountId: String, taskId: String?) = null
            override suspend fun save(entry: OutboxEntry) { throw java.io.IOException("disk full") }
            override suspend fun remove(accountId: String, taskId: String?) {}
        }
        val session = ConversationSession(client(server), "alice", store = store, scope = owner)
        var captured = false
        try {
            try { session.send("Keep this draft", captured = { captured = true }); fail("Storage must fail") } catch (_: java.io.IOException) {}
            assertFalse(captured); assertEquals(0, server.requestCount)
            assertEquals("Keep this draft", session.state.value.outgoing.single().delivery.text)
        } finally { session.close(); owner.cancel(); server.shutdown() }
    }
    @Test fun taskReceiptIsDurableBeforeTargetHandoffAndRestoredCreationDoesNotPost() = runBlocking {
        val server = MockWebServer(); server.start()
        server.enqueue(MockResponse().setResponseCode(202).setBody("""{"taskId":"task","conversationId":"conversation","messageId":"user","submissionId":"run"}"""))
        val store = MemoryConversationOutboxStore(); val creator = DurableTaskCreator(client(server), "alice", store)
        try {
            var captured = false
            val receipt = creator.create("First message", captured = { captured = true })
            assertTrue(captured); assertEquals("accepted", creator.state.value?.delivery?.phase)
            assertEquals(receipt.submissionId, store.loadDeliveries("alice", "task").single().receipt?.submissionId)
            val reopened = DurableTaskCreator(client(server), "alice", store)
            reopened.pendingCommand(); assertEquals(1, server.requestCount)
            assertEquals(receipt, reopened.retry()); assertEquals(1, server.requestCount)
        } finally { server.shutdown() }
    }
    @Test fun memberOnlyReceiptSurvivesLocalCleanupFailureWithoutReposting() = runBlocking {
        val server = MockWebServer(); val posts = CopyOnWriteArrayList<String>()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = if (request.method == "POST") {
                posts += request.body.readUtf8()
                MockResponse().setResponseCode(201).setBody("""{"messageId":"member-user","sequence":7,"text":"Hello"}""")
            } else MockResponse().setBody(history()).setBodyDelay(1, TimeUnit.SECONDS)
        }
        server.start()
        val owner = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val memory = MemoryConversationOutboxStore(); var failCleanup = true
        val store = object : ConversationOutboxStore by memory {
            override suspend fun removeMessage(accountId: String, taskId: String?, clientMessageId: String) {
                if (failCleanup) { failCleanup = false; throw java.io.IOException("Cleanup unavailable") }
                memory.removeMessage(accountId, taskId, clientMessageId)
            }
        }
        val client = ImpoClient(server.url("/").toString(), StaticTokenProvider("token", "alice"), true, owner = "family")
        val first = ConversationSession(client, "alice", store = store, scope = owner)
        val reopened = ConversationSession(client, "alice", store = store, scope = owner)
        try {
            first.send("Hello", route = MainChatRoute.Members)
            assertEquals("accepted", first.state.value.outgoing.single().delivery.phase)
            assertFalse(first.state.value.hasPendingMessage)
            assertNotNull(store.load("alice", null)?.groupReceipt)
            reopened.retryPending()
            assertEquals(1, posts.size)
            assertEquals(7, reopened.state.value.messages.first { it.id == "member-user" }.sequence)
        } finally { first.close(); reopened.close(); owner.cancel(); server.shutdown() }
    }
    @Test fun acceptedTaskStillReturnsAndBindsItsReceiptWhenLocalReceiptWritesFail() = runBlocking {
        val server = MockWebServer(); server.start()
        server.enqueue(MockResponse().setResponseCode(202).setBody("""{"taskId":"task","conversationId":"conversation","messageId":"user","submissionId":"run"}"""))
        val memory = MemoryConversationOutboxStore(); var failReceipt = true
        val store = object : ConversationOutboxStore by memory {
            override suspend fun save(entry: OutboxEntry) {
                if (failReceipt && entry.taskReceipt != null) throw java.io.IOException("Receipt storage unavailable")
                memory.save(entry)
            }
            override suspend fun saveDeliveries(accountId: String, taskId: String?, entries: List<OutboxEntry>) {
                memory.saveDeliveries(accountId, taskId, entries)
                if (failReceipt) throw java.io.IOException("Target persistence unavailable")
            }
        }
        val creator = DurableTaskCreator(client(server), "alice", store)
        try {
            val receipt = creator.create("Original first message")
            assertEquals("task", receipt.taskId); assertEquals("accepted", creator.state.value?.delivery?.phase)
            assertNull(store.load("alice", "__task_creation__")?.taskReceipt)
            creator.pendingCommand()
            assertEquals("accepted", creator.state.value?.delivery?.phase)
            assertEquals(receipt, creator.retry()); assertEquals(1, server.requestCount)
            assertEquals(receipt.submissionId, store.loadDeliveries("alice", "task").single().receipt?.submissionId)
            failReceipt = false; creator.acknowledge(receipt.taskId)
            assertNull(store.load("alice", "__task_creation__"))
        } finally { server.shutdown() }
    }
    @Test fun acceptedMessageFollowsItsRunDespiteReceiptStorageFailure() = runBlocking {
        val server = MockWebServer(); val posts = CopyOnWriteArrayList<String>(); val followed = CompletableDeferred<Unit>()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = when {
                request.path == "/api/v1/conversation/messages" -> {
                    posts += request.body.readUtf8()
                    MockResponse().setResponseCode(202).setBody("""{"messageId":"canonical","submissionId":"run"}""")
                }
                request.path!!.endsWith("/stream") -> { followed.complete(Unit); MockResponse().setResponseCode(503) }
                request.path!!.startsWith("/api/v1/conversation?") -> MockResponse().setBody(history())
                else -> MockResponse().setBody("""{"submissionId":"run","messageId":"answer","status":"completed"}""")
            }
        }
        server.start()
        val owner = CoroutineScope(SupervisorJob() + Dispatchers.Default); val memory = MemoryConversationOutboxStore()
        val store = object : ConversationOutboxStore by memory {
            override suspend fun save(entry: OutboxEntry) {
                if (entry.receipt != null) throw java.io.IOException("Receipt storage unavailable")
                memory.save(entry)
            }
        }
        val session = ConversationSession(client(server), "alice", store = store, scope = owner)
        try {
            session.send("Hello")
            withTimeout(3000) { followed.await() }
            assertEquals("accepted", session.state.value.outgoing.single().delivery.phase)
            assertFalse(session.state.value.hasPendingMessage)
            session.retryPending()
            assertEquals(1, posts.size); assertEquals("accepted", session.state.value.outgoing.single().delivery.phase)
        } finally { session.close(); owner.cancel(); server.shutdown() }
    }
    @Test fun canonicalHistoryPrunesAcceptedPresentationPayloadWithoutReposting() = runBlocking {
        val server = MockWebServer(); server.start(); server.enqueue(MockResponse().setBody(history("intent")))
        val owner = CoroutineScope(SupervisorJob() + Dispatchers.Default); val store = MemoryConversationOutboxStore()
        val entry = OutboxEntry(PendingMessage("alice", MessageCommand("intent", "Hello")), receipt = MessageReceipt("canonical", "run"))
        store.saveDeliveries("alice", null, listOf(entry))
        val session = ConversationSession(client(server), "alice", store = store, scope = owner)
        try {
            session.refresh()
            assertTrue(store.loadDeliveries("alice", null).isEmpty()); assertTrue(session.state.value.outgoing.isEmpty())
            assertEquals("canonical", session.state.value.messages.single().id)
            assertEquals("GET", server.takeRequest().method); assertEquals(1, server.requestCount)
        } finally { session.close(); owner.cancel(); server.shutdown() }
    }
    @Test fun mixedDeliveryRecordsKeepValidNeighborsAndNormalHistoryWithoutDiscardingOpaqueData() = runBlocking {
        val directory = java.nio.file.Files.createTempDirectory("delivery-records").toFile()
        val seed = FileConversationOutboxStore(directory)
        val pending = OutboxEntry(PendingMessage("alice", MessageCommand.create("Original pending")))
        val one = OutboxEntry(PendingMessage("alice", MessageCommand("accepted-one", "Accepted text")), receipt = MessageReceipt("canonical", "run-one"))
        val two = OutboxEntry(PendingMessage("alice", MessageCommand("accepted-two", "Other accepted")), receipt = MessageReceipt("other-canonical", "run-two"))
        seed.save(pending); seed.saveDeliveries("alice", null, listOf(one, two))
        val file = directory.listFiles()!!.single { it.name.startsWith("delivery-") }
        val opaque = Json.parseToJsonElement("""{"pending":{"accountId":"alice","command":{"clientMessageId":"opaque-original","text":"Keep original"}},"delivery":{"phase":"unknown"}}""")
        file.writeText(JsonArray(listOf(ProtocolJson.encodeToJsonElement(one), opaque, ProtocolJson.encodeToJsonElement(two))).toString())
        val store = FileConversationOutboxStore(directory); val canonical = AtomicBoolean(false); val posts = CopyOnWriteArrayList<String>()
        val server = MockWebServer()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = if (request.method == "POST") {
                posts += request.body.readUtf8()
                MockResponse().setResponseCode(503).setBody("""{"error":{"code":"agent_unavailable","message":"Signal failed","retryable":true}}""")
            } else MockResponse().setBody(storedHistory(canonical.get()))
        }
        server.start(); val owner = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val session = ConversationSession(client(server), "alice", store = store, scope = owner)
        try {
            session.refresh()
            assertEquals(setOf("accepted-one", "accepted-two", pending.clientMessageId), session.state.value.outgoing.map { it.delivery.clientId }.toSet())
            assertTrue(session.state.value.messages.any { it.id == "prior" }); assertNotNull(session.state.value.deliveryRecovery)
            var captured = false
            try { session.send("Do not replace", captured = { captured = true }); fail("Recovery must precede a new intent") } catch (_: IllegalStateException) {}
            assertFalse(captured); assertTrue(posts.isEmpty())
            session.retryPending()
            assertEquals(1, posts.size)
            assertEquals(pending.pending!!.command, store.load("alice", null)!!.pending!!.command)
            canonical.set(true); session.refresh()
            val values = Json.parseToJsonElement(file.readText()).jsonArray
            assertTrue(values.contains(opaque))
            assertEquals(listOf("accepted-two"), store.loadDeliveries("alice", null).map { it.clientMessageId })
            assertTrue(session.state.value.messages.any { it.id == "prior" }); assertNotNull(session.state.value.deliveryRecovery)
        } finally { session.close(); owner.cancel(); server.shutdown(); directory.deleteRecursively() }
    }
    @Test fun truncatedOrUnreadableDeliveryFileCannotBlockHistoryOrReplaceAnUncertainIdentity() = runBlocking {
        for (unreadable in listOf(false, true)) {
            val directory = java.nio.file.Files.createTempDirectory("delivery-read").toFile()
            val seed = FileConversationOutboxStore(directory)
            val pending = OutboxEntry(PendingMessage("alice", MessageCommand.create("Original pending")))
            val accepted = pending.copy(receipt = MessageReceipt("canonical", "run"))
            seed.save(pending); seed.saveDeliveries("alice", null, listOf(accepted))
            val file = directory.listFiles()!!.single { it.name.startsWith("delivery-") }
            if (unreadable) { file.delete(); file.mkdir(); java.io.File(file, "preserved").writeText("Original data") } else file.writeText("[truncated")
            val server = MockWebServer(); server.dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse { return MockResponse().setBody(storedHistory()) }
            }
            server.start()
            val owner = CoroutineScope(SupervisorJob() + Dispatchers.Default); val store = FileConversationOutboxStore(directory)
            val session = ConversationSession(client(server), "alice", store = store, scope = owner)
            try {
                session.refresh()
                assertTrue(session.state.value.messages.any { it.id == "prior" }); assertNotNull(session.state.value.deliveryRecovery)
                assertEquals(pending.clientMessageId, session.state.value.outgoing.single().delivery.clientId)
                assertEquals("failed", session.state.value.outgoing.single().delivery.phase)
                try { store.saveDeliveries("alice", null, emptyList()); fail("Unreadable data cannot be overwritten") } catch (_: java.io.IOException) {}
                if (unreadable) assertEquals("Original data", java.io.File(file, "preserved").readText()) else assertEquals("[truncated", file.readText())
                if (unreadable) file.deleteRecursively()
                file.writeText("[]"); session.refresh()
                assertNull(session.state.value.deliveryRecovery)
                assertEquals(pending.clientMessageId, session.state.value.outgoing.first { it.delivery.phase == "failed" }.delivery.clientId)
                repeat(server.requestCount) { assertEquals("GET", server.takeRequest().method) }
            } finally { session.close(); owner.cancel(); server.shutdown(); directory.deleteRecursively() }
        }
    }
    @Test fun unreadablePendingCommandIsRetainedWhileNormalHistoryLoadsAndExplicitReloadRestoresItsId() = runBlocking {
        val directory = java.nio.file.Files.createTempDirectory("pending-read").toFile(); val seed = FileConversationOutboxStore(directory)
        val pending = OutboxEntry(PendingMessage("alice", MessageCommand.create("Original pending"))); seed.save(pending)
        val file = directory.listFiles()!!.single(); val original = file.readText(); file.writeText("{broken")
        val server = MockWebServer(); server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse { return MockResponse().setBody(storedHistory()) }
        }
        server.start()
        val owner = CoroutineScope(SupervisorJob() + Dispatchers.Default); val store = FileConversationOutboxStore(directory)
        val session = ConversationSession(client(server), "alice", store = store, scope = owner)
        try {
            session.refresh()
            assertTrue(session.state.value.messages.any { it.id == "prior" }); assertNotNull(session.state.value.deliveryRecovery)
            try { store.save(pending); fail("Unknown pending data cannot be replaced") } catch (_: java.io.IOException) {}
            try { store.remove("alice", null); fail("Unknown pending data cannot be cleared") } catch (_: java.io.IOException) {}
            assertEquals("{broken", file.readText())
            file.writeText(original); session.refresh()
            assertNull(session.state.value.deliveryRecovery); assertEquals(pending.clientMessageId, session.state.value.outgoing.single().delivery.clientId)
            repeat(server.requestCount) { assertEquals("GET", server.takeRequest().method) }
        } finally { session.close(); owner.cancel(); server.shutdown(); directory.deleteRecursively() }
    }
}

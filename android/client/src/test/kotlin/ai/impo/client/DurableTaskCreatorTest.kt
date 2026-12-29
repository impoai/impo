package ai.impo.client

import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.SocketPolicy
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.IOException

class DurableTaskCreatorTest {
    @get:Rule val temporary = TemporaryFolder()
    private val receipt = """{"taskId":"task","conversationId":"conversation","messageId":"user","submissionId":"run"}"""
    private fun client(server: MockWebServer, owner: String = "alice") = ImpoClient(server.url("/").toString(), StaticTokenProvider("token", owner), true, OkHttpClient.Builder().retryOnConnectionFailure(false).build())
    @Test fun lostTaskAcceptanceAndProcessRestartPreserveExactCommandThenRecoverSavedReceipt() = runBlocking {
        val server = MockWebServer(); server.start()
        try {
            val directory = temporary.newFolder()
            val first = DurableTaskCreator(client(server), "alice", FileConversationOutboxStore(directory))
            server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.DISCONNECT_AFTER_REQUEST))
            try { first.create("Research something"); fail("Expected lost acceptance") } catch (_: IOException) {}
            val command = first.pendingCommand()!!
            val restarted = DurableTaskCreator(client(server), "alice", FileConversationOutboxStore(directory))
            assertEquals(command, restarted.pendingCommand())
            server.enqueue(MockResponse().setResponseCode(202).setBody(receipt))
            assertEquals("task", restarted.retry()!!.taskId)
            assertEquals(server.takeRequest().body.readUtf8(), server.takeRequest().body.readUtf8())
            val accepted = DurableTaskCreator(client(server), "alice", FileConversationOutboxStore(directory))
            assertEquals("task", accepted.retry()!!.taskId)
            assertEquals(2, server.requestCount) // Saved acceptance is replayed without another POST.
            try { accepted.acknowledge("other-task"); fail("Expected mismatch") } catch (_: ProtocolException) {}
            assertNotNull(accepted.pendingCommand())
            accepted.acknowledge("task"); assertNull(accepted.pendingCommand())
        } finally { server.shutdown() }
    }
    @Test fun todayDraftSourceSurvivesLostAcceptanceAndProcessRestart() = runBlocking {
        MockWebServer().use { server ->
            val directory = temporary.newFolder()
            val source = FeedTaskSource("11111111-1111-4111-8111-111111111111", "a".repeat(24))
            val first = DurableTaskCreator(client(server), "alice", FileConversationOutboxStore(directory))
            assertNull(first.pendingCommand())
            assertEquals(0, server.requestCount)
            server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.DISCONNECT_AFTER_REQUEST))
            try { first.create("My edited draft", feedSource = source); fail("Expected lost response") } catch (_: IOException) {}
            val body = server.takeRequest().body.readUtf8()
            assertTrue(body.contains("\"feedSource\"")); assertTrue(body.contains(source.cardId))
            val restarted = DurableTaskCreator(client(server), "alice", FileConversationOutboxStore(directory))
            server.enqueue(MockResponse().setResponseCode(503))
            try { restarted.create("Another draft", feedSource = source.copy(cardId = "b".repeat(24))); fail("Expected unavailable") } catch (_: ApiException) {}
            assertTrue("the saved draft does not hold back another", server.takeRequest().body.readUtf8().contains("b".repeat(24)))
            server.enqueue(MockResponse().setResponseCode(202).setBody(receipt))
            assertEquals("task", restarted.retry()!!.taskId)
            assertEquals(body, server.takeRequest().body.readUtf8())
            restarted.acknowledge("task")
            assertEquals("Another draft", restarted.pendingCommand()!!.text)
        }
    }
    @Test fun changingUncertainTaskTextOrSwitchingAccountsCannotDiscardPendingWork() = runBlocking {
        val server = MockWebServer(); server.start()
        try {
            val store = MemoryConversationOutboxStore(); val creator = DurableTaskCreator(client(server), "alice", store)
            server.enqueue(MockResponse().setResponseCode(503))
            try { creator.create("Original"); fail("Expected unavailable") } catch (_: ApiException) {}
            server.enqueue(MockResponse().setResponseCode(503))
            try { creator.create("Changed"); fail("Expected unavailable") } catch (_: ApiException) {}
            assertEquals("Original", creator.pendingCommand()!!.text); assertEquals(2, server.requestCount)
            assertEquals(listOf("Original", "Changed"), store.loadAll("alice", TASK_CREATION_LANE).map { it.pending!!.command.text })
            assertNull(DurableTaskCreator(client(server, "bob"), "bob", store).pendingCommand())
            try { DurableTaskCreator(client(server, "bob"), "alice", store).retry(); fail("Expected ownership rejection") } catch (_: AccountChangedException) {}
            assertEquals(2, server.requestCount)
        } finally { server.shutdown() }
    }
    @Test fun noteQuestionRetriesKeepTheirSourceAndCannotCrossNotesOrAccounts() = runBlocking {
        MockWebServer().use { server ->
            val directory = temporary.newFolder()
            val creator = DurableTaskCreator(client(server), "alice", FileConversationOutboxStore(directory), "note-one")
            server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.DISCONNECT_AFTER_REQUEST))
            try { creator.create("What did we decide?", listOf("attachment")); fail("Expected lost response") } catch (_: IOException) {}
            val first = server.takeRequest().body.readUtf8()
            assertTrue(first.contains("\"echoNoteId\":\"note-one\""))
            val restarted = DurableTaskCreator(client(server), "alice", FileConversationOutboxStore(directory), "note-one")
            assertEquals(listOf("attachment"), restarted.pendingCommand()!!.attachmentIds)
            assertNull(DurableTaskCreator(client(server), "alice", FileConversationOutboxStore(directory), "note-two").pendingCommand())
            assertNull(DurableTaskCreator(client(server, "bob"), "bob", FileConversationOutboxStore(directory), "note-one").pendingCommand())
            server.enqueue(MockResponse().setResponseCode(202).setBody(receipt))
            restarted.retry()
            assertEquals(first, server.takeRequest().body.readUtf8())
            restarted.acknowledge("task")
            assertNull(restarted.pendingCommand())
        }
    }
    @Test fun definitiveQuestionRejectionAllowsEditingButUncertainFailureKeepsTheCommand() = runBlocking {
        MockWebServer().use { server ->
            val creator = DurableTaskCreator(client(server), "alice", MemoryConversationOutboxStore(), "note")
            server.enqueue(MockResponse().setResponseCode(400).setBody("""{"error":{"code":"invalid_request","message":"Invalid input"}}"""))
            try { creator.create("Original"); fail("Expected rejection") } catch (_: ApiException) {}
            assertNull(creator.pendingCommand())
            server.enqueue(MockResponse().setResponseCode(503))
            try { creator.create("Edited"); fail("Expected unavailable") } catch (_: ApiException) {}
            assertEquals("Edited", creator.pendingCommand()!!.text)
        }
    }
    @Test fun aFailedQuestionNeverBlocksTheNextAndItsRetryKeepsItsIdentityAndGoesLast() = runBlocking {
        MockWebServer().use { server ->
            val store = MemoryConversationOutboxStore()
            val creator = DurableTaskCreator(client(server), "alice", store, "note")
            server.enqueue(MockResponse().setResponseCode(503))
            try { creator.create("First question"); fail("Expected unavailable") } catch (_: ApiException) {}
            val first = server.takeRequest().body.readUtf8()
            val failed = creator.rows.value.single()
            assertTrue(failed.delivery!!.canRetry)
            server.enqueue(MockResponse().setResponseCode(202).setBody(receipt))
            assertEquals("task", creator.create("Second question").taskId)
            assertTrue(server.takeRequest().body.readUtf8().contains("Second question"))
            assertEquals("failed", creator.rows.value.first { it.clientMessageId == failed.clientMessageId }.delivery!!.phase)
            creator.acknowledge("task")
            server.enqueue(MockResponse().setResponseCode(202).setBody(receipt.replace("\"task\"", "\"task-two\"")))
            assertEquals("task-two", creator.retry(failed.clientMessageId)!!.taskId)
            assertEquals("the same question leaves again", first, server.takeRequest().body.readUtf8())
            assertEquals(failed.clientMessageId, creator.rows.value.last().clientMessageId)
            assertEquals(3, server.requestCount)
        }
    }

}

package ai.impo.client

import kotlinx.coroutines.*
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.*
import org.junit.Test
import java.io.IOException
import java.nio.file.Files

class DeviceRecoveriesTest {
    private val pending = DeviceRecovery("recovery", "main", "reply", "phone", "impo_get_health_summary",
        "Continue reading Health", "Open Impo on the original device.", "pending", "2026-10-16T00:00:00Z", "2026-10-23T00:00:00Z")
    private class FakeApi(var rows: List<DeviceRecovery>) : DeviceRecoveryApi {
        val calls = mutableListOf<Triple<String, String, String>>()
        var failure: Exception? = null
        var listFailure: Exception? = null
        var nextSubmission = "run"
        override suspend fun list(): List<DeviceRecovery> { listFailure?.let { throw it }; return rows }
        override suspend fun continueReading(id: String, deviceId: String, clientMessageId: String): DeviceRecoveryContinuation {
            calls += Triple(id, deviceId, clientMessageId)
            failure?.let { throw it }
            val row = rows.single().copy(status = "running", submissionId = nextSubmission)
            rows = listOf(row)
            return DeviceRecoveryContinuation(row, "message", nextSubmission)
        }
        override suspend fun cancel(id: String): DeviceRecovery = rows.single().copy(status = "cancelled").also { rows = listOf(it) }
    }

    @Test fun uncertainResponseAndRestartKeepOneContinuationIdentityAndDoNotExecuteDuringRefresh() = runBlocking {
        val directory = Files.createTempDirectory("recovery-commands").toFile()
        try {
            val api = FakeApi(listOf(pending))
            val submissions = mutableListOf<String>()
            var preparationCount = 0
            fun session() = DeviceRecoverySession(api, "alice", FileDeviceRecoveryCommandStore(directory), { true },
                { preparationCount++; "phone" }, { submissions += it }, {})
            val first = session()
            first.refresh()
            assertEquals(0, preparationCount)
            assertTrue(api.calls.isEmpty())
            api.failure = IOException("Uncertain response")
            first.continueReading(pending.id)
            assertNotNull(first.state.value.actionErrors[pending.id])
            assertTrue(submissions.isEmpty())

            val restarted = session()
            restarted.refresh()
            api.failure = null
            restarted.continueReading(pending.id)
            assertEquals(2, api.calls.size)
            assertEquals(api.calls.first(), api.calls.last())
            assertEquals(listOf("run"), submissions)
            assertEquals("running", restarted.state.value.recoveries.single().status)
            assertTrue(restarted.state.value.actionErrors.isEmpty())
            assertNotEquals(api.calls.singleOrNull()?.third ?: api.calls.first().third,
                FileDeviceRecoveryCommandStore(directory).requestId("bob", "${pending.id}/initial"))
        } finally { directory.deleteRecursively() }
    }

    @Test fun wrongDeviceAndMissingPermissionNeverAdmitWork() = runBlocking {
        val api = FakeApi(listOf(pending))
        var device = "other-phone"
        val session = DeviceRecoverySession(api, "alice", MemoryDeviceRecoveryCommandStore(), { true },
            { if (device == "revoked") throw ClientNoticeException(ClientNotice.Local.DeviceAccessRequired); device }, { fail("No submission expected") }, {})
        session.refresh()
        session.continueReading(pending.id)
        assertEquals(ClientNotice.Local.DeviceOpenRequired, session.state.value.actionErrors[pending.id])
        device = "revoked"
        session.continueReading(pending.id)
        assertEquals(ClientNotice.Local.DeviceAccessRequired, session.state.value.actionErrors[pending.id])
        assertTrue(api.calls.isEmpty())
    }

    @Test fun anotherPendingAttemptGetsANewKeyAndMissedRunningStateStillRefreshesItsReply() = runBlocking {
        val directory = Files.createTempDirectory("recovery-attempts").toFile()
        try {
            val api = FakeApi(listOf(pending))
            val followed = mutableListOf<String>()
            val session = DeviceRecoverySession(api, "alice", FileDeviceRecoveryCommandStore(directory), { true }, { "phone" }, { followed += it }, {})
            session.refresh(); session.continueReading(pending.id)
            val initialKey = api.calls.single().third
            api.rows = listOf(pending.copy(submissionId = "run"))
            session.refresh()
            assertEquals(listOf("run", "run"), followed)
            api.nextSubmission = "second-run"
            api.failure = IOException("Lost response")
            session.continueReading(pending.id)
            val nextKey = api.calls.last().third
            assertNotEquals(initialKey, nextKey)
            api.failure = null
            session.continueReading(pending.id)
            assertEquals(nextKey, api.calls.last().third)
            assertEquals("second-run", followed.last())
        } finally { directory.deleteRecursively() }
    }

    @Test fun committedButUnsignalledRunningRequestCanReplayItsUnconfirmedCommandAfterRestart() = runBlocking {
        val directory = Files.createTempDirectory("recovery-unsignalled").toFile()
        try {
            val api = FakeApi(listOf(pending))
            fun session() = DeviceRecoverySession(api, "alice", FileDeviceRecoveryCommandStore(directory), { true }, { "phone" }, {}, {})
            val first = session()
            first.refresh()
            api.failure = ApiException(503, "signal_unavailable", "Try again.", true)
            first.continueReading(pending.id)
            val originalKey = api.calls.single().third
            api.rows = listOf(pending.copy(status = "running", submissionId = "committed-run"))
            val restarted = session()
            restarted.refresh()
            assertEquals(setOf(pending.id), restarted.state.value.unconfirmed)
            assertEquals(1, api.calls.size)
            assertNull(FileDeviceRecoveryCommandStore(directory).unconfirmed("bob", pending.id))
            api.failure = null
            api.nextSubmission = "committed-run"
            restarted.continueReading(pending.id)
            assertEquals(originalKey, api.calls.last().third)
            assertTrue(restarted.state.value.unconfirmed.isEmpty())
            assertNull(FileDeviceRecoveryCommandStore(directory).unconfirmed("alice", pending.id))
            restarted.continueReading(pending.id)
            assertEquals(2, api.calls.size)
        } finally { directory.deleteRecursively() }
    }

    @Test fun leavingTheListOrLaterPendingResultClearsUnconfirmedAttemptBeforeAnotherExplicitRead() = runBlocking {
        for (ended in listOf(true, false)) {
            val commands = MemoryDeviceRecoveryCommandStore()
            val api = FakeApi(listOf(pending))
            var reloads = 0
            val session = DeviceRecoverySession(api, "alice", commands, { true }, { "phone" }, {}, { reloads++ })
            session.refresh()
            api.failure = IOException("Lost response")
            session.continueReading(pending.id)
            val originalKey = api.calls.single().third
            api.rows = if (ended) emptyList() else listOf(pending.copy(submissionId = "finished-run"))
            session.refresh()
            assertTrue(session.state.value.unconfirmed.isEmpty())
            if (ended) assertTrue(session.state.value.actionErrors.isEmpty())
            assertNull(commands.unconfirmed("alice", pending.id))
            assertEquals(1, api.calls.size)
            assertEquals(if (ended) 1 else 0, reloads)
            session.refresh()
            assertEquals(if (ended) 1 else 0, reloads)
            if (ended) assertTrue(session.state.value.recoveries.isEmpty())
            else {
                api.failure = null
                session.continueReading(pending.id)
                assertNotEquals(originalKey, api.calls.last().third)
            }
        }
    }

    @Test fun failedRefreshKeepsCardsAndExplicitCancelUpdatesThem() = runBlocking {
        val api = FakeApi(listOf(pending))
        val session = DeviceRecoverySession(api, "alice", MemoryDeviceRecoveryCommandStore(), { true }, { "phone" }, {}, {})
        session.refresh()
        api.listFailure = IOException("Offline")
        session.refresh()
        assertEquals(listOf(pending), session.state.value.recoveries)
        assertNotNull(session.state.value.error)
        assertFalse(session.state.value.loading)
        api.listFailure = null
        session.cancel(pending.id)
        assertTrue(session.state.value.recoveries.isEmpty())
        api.rows = emptyList()
        session.refresh()
        assertNull(session.state.value.error)
    }

    @Test fun accountChangeWhileReadingCannotPublishOrContinueAnotherAccountsRequest() = runBlocking {
        var current = true
        val api = object : DeviceRecoveryApi {
            override suspend fun list(): List<DeviceRecovery> { current = false; return listOf(pending) }
            override suspend fun continueReading(id: String, deviceId: String, clientMessageId: String): DeviceRecoveryContinuation = error("No write expected")
            override suspend fun cancel(id: String): DeviceRecovery = error("No write expected")
        }
        val session = DeviceRecoverySession(api, "alice", MemoryDeviceRecoveryCommandStore(), { current }, { "phone" }, {}, {})
        try { session.refresh(); fail("Stale account should cancel") } catch (_: AccountChangedException) { }
        assertTrue(session.state.value.recoveries.isEmpty())
        try { session.continueReading(pending.id); fail("Stale account should cancel") } catch (_: AccountChangedException) { }
    }

    @Test fun ownedEndpointsUseExactDeviceAndStableCommandWithoutResendingUserText() = runBlocking {
        MockWebServer().use { server ->
            val client = ImpoClient(server.url("/").toString(), StaticTokenProvider("alice-token", "alice"), true)
            server.enqueue(MockResponse().setBody(ProtocolJson.encodeToString(DeviceRecoveriesResponse(listOf(pending)))))
            assertEquals(listOf(pending), client.deviceRecoveries())
            assertEquals("/api/v1/device-recoveries", server.takeRequest().path)
            val receipt = DeviceRecoveryContinuation(pending.copy(status = "running", submissionId = "run"), "message", "run")
            server.enqueue(MockResponse().setResponseCode(202).setBody(ProtocolJson.encodeToString(receipt)))
            assertEquals(receipt, client.continueDeviceRecovery(pending.id, "phone", "stable-command"))
            val request = server.takeRequest()
            assertEquals("/api/v1/device-recoveries/recovery/continue", request.path)
            assertEquals("POST", request.method)
            assertEquals("Bearer alice-token", request.getHeader("Authorization"))
            val body = ProtocolJson.parseToJsonElement(request.body.readUtf8()).jsonObject
            assertEquals(setOf("deviceId", "clientMessageId"), body.keys)
            assertEquals("phone", body["deviceId"]!!.jsonPrimitive.content)
            assertEquals("stable-command", body["clientMessageId"]!!.jsonPrimitive.content)
            server.enqueue(MockResponse().setBody(ProtocolJson.encodeToString(DeviceRecoveryResponse(pending.copy(status = "cancelled")))))
            assertEquals("cancelled", client.cancelDeviceRecovery(pending.id).status)
            assertEquals("/api/v1/device-recoveries/recovery/cancel", server.takeRequest().path)
        }
    }

    @Test fun continuationFollowsSubmissionWhenHistoryHasNotCaughtUp() = runBlocking {
        MockWebServer().use { server ->
            val stream = listOf("""{"type":"start","messageId":"reply"}""",
                """{"type":"data-instant-submission","data":{"schemaVersion":1,"submissionId":"run","status":"completed"}}""",
                """{"type":"text-start","id":"text"}""", """{"type":"text-delta","id":"text","delta":"Your Health reading is ready."}""",
                """{"type":"text-end","id":"text"}""", """{"type":"finish"}""", "[DONE]").joinToString("") { "data: $it\n\n" }
            val paths = java.util.Collections.synchronizedList(mutableListOf<String>())
            server.dispatcher = object : okhttp3.mockwebserver.Dispatcher() {
                override fun dispatch(request: okhttp3.mockwebserver.RecordedRequest): MockResponse {
                    val path = request.path!!.substringBefore('?'); paths += path
                    return if (path == "/api/v1/submissions/run/stream") MockResponse().setHeader("Content-Type", "text/event-stream")
                        .setHeader("x-vercel-ai-ui-message-stream", "v1").setBody(stream)
                    // History has not caught up: no messages and no active run.
                    else MockResponse().setBody("""{"conversationId":"main","messages":[],"activeSubmissions":[],"hasMore":false,"nextAfterSequence":0}""")
                }
            }
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            val client = ImpoClient(server.url("/").toString(), StaticTokenProvider("alice", "alice"), true)
            val chat = ConversationSession(client, "alice", store = MemoryConversationOutboxStore(), scope = scope)
            try {
                chat.followSubmission("run")
                // contracts/message-store.md, Followed: the run is active at once and its stream writes the reply.
                assertTrue(chat.state.value.busy)
                withTimeout(5000) { while (chat.state.value.messages.none { it.text == "Your Health reading is ready." && it.status == "completed" }) delay(10) }
                withTimeout(5000) { while (chat.state.value.busy) delay(10) }
                assertTrue("/api/v1/submissions/run/stream" in paths)
                assertFalse("/api/v1/submissions/run" in paths)
            } finally { chat.close(); scope.cancel() }
        }
    }
}

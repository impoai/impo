package ai.impo.client

import kotlinx.coroutines.*
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.*
import org.junit.Test

/** Branches from Main Chat replies (`contracts/branches.md`). */
class BranchTest {
    private fun page(branch: String) = """{"taskId":"task","title":"Branch","conversationId":"c","messages":[]$branch}"""

    @Test fun branchPostsTheRequestIdAndReturnsTheTask() = runBlocking {
        val server = MockWebServer(); server.start()
        try {
            val client = ImpoClient(server.url("/").toString(), StaticTokenProvider("token", "alice"), true)
            server.enqueue(MockResponse().setBody("""{"taskId":"t1"}"""))
            assertEquals("t1", client.branchMessage("reply", "req-1"))
            val request = server.takeRequest()
            assertEquals("POST", request.method)
            assertEquals("/api/v1/conversation/messages/reply/branch", request.path)
            assertEquals("""{"clientRequestId":"req-1"}""", request.body.readUtf8())
        } finally { server.shutdown() }
    }

    @Test fun pagesDecodeWithAndWithoutBranch() {
        assertNull(ProtocolJson.decodeFromString<TaskConversationPage>(page("")).branch)
        val ready = ProtocolJson.decodeFromString<TaskConversationPage>(page(""","branch":{"sourceMessageId":"m","status":"ready","summary":"About Kyoto.","excerpt":"Here is","future":1}"""))
        assertEquals(ConversationBranch("m", "ready", "About Kyoto.", "Here is"), ready.branch)
        val partial = ProtocolJson.decodeFromString<TaskConversationPage>(page(""","branch":{"sourceMessageId":"m"}"""))
        assertEquals(ConversationBranch("m", "summarizing", null, ""), partial.branch)
    }

    @Test fun sessionShowsTheBranchFromEachRead() = runBlocking {
        val server = MockWebServer(); server.start()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val client = ImpoClient(server.url("/").toString(), StaticTokenProvider("token", "alice"), true)
            server.enqueue(MockResponse().setBody(page(""","branch":{"sourceMessageId":"m","status":"summarizing","summary":null,"excerpt":"Here"}""")))
            server.enqueue(MockResponse().setBody(page(""","branch":{"sourceMessageId":"m","status":"ready","summary":"About Kyoto.","excerpt":"Here"}""")))
            val session = ConversationSession(client, "alice", "task", MemoryConversationOutboxStore(), scope)
            session.refresh()
            assertEquals("summarizing", session.state.value.branch?.status)
            session.refresh()
            assertEquals("About Kyoto.", session.state.value.branch?.summary)
        } finally { scope.cancel(); server.shutdown() }
    }
}

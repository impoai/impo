package ai.impo.client

import ai.impo.*

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.jsonObject
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.*
import org.junit.Test

class CallTest {
    @get:org.junit.Rule val translations: org.junit.rules.TestRule = ai.impo.TestAppCatalog()
    @Test fun onlyExistingConversationsOfferCallAndKeepTheirTask() {
        assertNotNull(ConversationCallTarget.page(mainChat = true, name = "Momo"))
        assertNull(ConversationCallTarget.page(mainChat = true, name = "Momo")?.taskId)
        for (name in listOf("Task", "Branch", "Trigger run", "Desk Buddy")) {
            assertEquals(ConversationCallTarget("task-1", name), ConversationCallTarget.page(taskId = "task-1", name = name))
        }
        assertNull(ConversationCallTarget.page(name = "New task"))
        assertNull(ConversationCallTarget.page(name = "Gadget without conversation"))
        assertNull(ConversationCallTarget.page(mainChat = true, name = "Family", family = true))
        assertNull(ConversationCallTarget.page(taskId = "task-1", name = "Family task", family = true))
    }

    @Test fun taskCallTicketSendsTheSelectedTask() = runBlocking {
        MockWebServer().use { server ->
            val client = ImpoClient(server.url("/").toString(), StaticTokenProvider("alice-jwt", "alice"), true)
            server.enqueue(MockResponse().setResponseCode(201).setBody("""{"url":"wss://gateway/live","ticket":"t","expiresIn":60,"call":null}"""))
            client.callTicket("task-1")
            assertEquals("""{"taskId":"task-1"}""", server.takeRequest().body.readUtf8())
        }
    }

    @Test fun callTicketIsRequestedAndCarriesTheRunningCall() = runBlocking {
        MockWebServer().use { server ->
            val client = ImpoClient(server.url("/instant/").toString(), StaticTokenProvider("alice-jwt", "alice"), true)
            server.enqueue(MockResponse().setResponseCode(201).setBody("""{"url":"wss://gadgets.impo.ai/v1/live","ticket":"a/b","expiresIn":60,"call":{"startedAt":"2026-10-25T00:00:00Z","apps":1}}"""))
            val ticket = client.callTicket()
            assertEquals("wss://gadgets.impo.ai/v1/live?ticket=a%2Fb", ticket.socketUrl())
            assertEquals(1, ticket.call?.apps)
            val request = server.takeRequest()
            assertEquals("POST", request.method)
            assertEquals("/instant/api/v1/calls", request.path)
            assertEquals("{}", request.body.readUtf8())

            server.enqueue(MockResponse().setResponseCode(503).setBody("""{"error":{"code":"live_unavailable","message":"Off"}}"""))
            assertEquals("live_unavailable", (runCatching { client.callTicket() }.exceptionOrNull() as? ApiException)?.code)
            server.enqueue(MockResponse().setResponseCode(201).setBody("""{"url":"ws://127.0.0.1:3013/v1/live","ticket":"t","expiresIn":60,"call":null}"""))
            assertNull(client.callTicket().call)
        }
    }

    @Test fun callPartsBecomeARecordAndOtherPartsAreIgnored() {
        fun message(parts: String) = ProtocolJson.decodeFromString(ConversationMessage.serializer(),
            """{"id":"m","role":"user","sequence":1,"text":"","status":"completed","parts":$parts}""")
        val call = message("""[{"type":"data-impo-call","data":{"startedAt":"2026-10-25T10:00:00Z","endedAt":"2026-10-25T10:03:20Z",
            "transcript":[{"who":"person","text":"Hi"},{"who":"agent","text":"Hello"},{"who":"gadget","text":"x"},{"who":"person"}]}}]""").call!!
        assertEquals(3L, call.minutes)
        assertEquals(listOf(CallRecord.Line(true, "Hi"), CallRecord.Line(false, "Hello")), call.transcript)
        assertNull(message("""[{"type":"data-impo-call","data":{"startedAt":"nope","endedAt":"2026-10-25T10:03:20Z"}}]""").call)
        assertNull(message("""[{"type":"data-impo-gadget","data":{"origin":"voice"}}]""").call)
        assertEquals(1L, message("""[{"type":"data-impo-call","data":{"startedAt":"2026-10-25T10:00:00Z","endedAt":"2026-10-25T10:00:05Z"}}]""").call!!.minutes)
    }

    @Test fun callSocketMessagesFoldWithoutGadgetParts() {
        val state = listOf(
            """{"type":"snapshot","live":{"by":"app","started_at":5,"model":"m"},"name":"Impo","phase":"listening","transcript":[],"tools":[],"mic":true,"max_ms":900000}""",
            """{"type":"tool","id":"x","lane":"agent","name":"execute","args":{"task":"Check my calendar"},"state":"done","text":"You are free.","ms":3000}""",
            """{"type":"live","on":false,"reason":"voice"}""",
        ).fold(GadgetLiveState()) { state, json -> state.apply(ProtocolJson.parseToJsonElement(json).jsonObject, 1.0) }
        assertEquals("Impo", state.name)
        assertTrue(state.readings.isEmpty())
        assertEquals(listOf("agent" to "You are free."), state.transcript.map { it.who to it.text })
        assertEquals("Ended by voice", CallRecord.endedLabel(state.endedReason))
        assertEquals("Calls are unavailable right now", CallRecord.endedLabel("brain_unavailable"))
    }
}

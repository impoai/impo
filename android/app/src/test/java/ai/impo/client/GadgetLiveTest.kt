package ai.impo.client

import ai.impo.*

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.*
import org.junit.Test

class GadgetLiveTest {
    @get:org.junit.Rule val translations: org.junit.rules.TestRule = ai.impo.TestAppCatalog()
    private fun message(json: String) = ProtocolJson.parseToJsonElement(json).jsonObject
    private fun fold(vararg messages: String, from: GadgetLiveState = GadgetLiveState(), now: Double = 1_000.0) =
        messages.fold(from) { state, json -> state.apply(message(json), now) }

    @Test fun snapshotSeedsTheScreenAndTurnsBuildTheTranscript() {
        var state = fold("""{"type":"snapshot","live":{"by":"gadget","started_at":5,"model":"m"},"name":"Desk Buddy","phase":"listening","readings":{"battery":40},"transcript":[{"at":1,"who":"live","text":"Hello"}],"tools":[],"mic":false,"max_ms":1000}""")
        assertEquals("Desk Buddy", state.name)
        assertEquals("gadget", state.by)
        assertEquals(GadgetLiveState.Phase.LISTENING, state.phase)
        assertEquals(1000, state.maxMs)
        assertEquals(GadgetLiveState.Mic.FREE, state.mic)
        assertEquals(listOf("Hello"), state.transcript.map { it.text })
        state = fold("""{"type":"heard","text":"How much "}""", """{"type":"heard","text":"battery?"}""", """{"type":"phase","phase":"thinking"}""",
            """{"type":"said","text":"About "}""", """{"type":"said","text":"forty percent."}""", """{"type":"turn"}""", from = state, now = 2_000.0)
        assertEquals(listOf("live" to "Hello", "you" to "How much battery?", "live" to "About forty percent."), state.transcript.map { it.who to it.text })
        assertTrue(state.heard.isEmpty() && state.said.isEmpty())
        assertEquals(GadgetLiveState.Phase.LISTENING, state.phase)
        assertEquals(GadgetLiveState.Phase.CONNECTING, fold("""{"type":"snapshot","phase":"starting"}""").phase)
    }

    @Test fun interruptionKeepsWhatWasSaid() {
        val state = fold("""{"type":"said","text":"Let me tell you about"}""", """{"type":"interrupted"}""", """{"type":"turn"}""")
        assertEquals(listOf("Let me tell you about …"), state.transcript.map { it.text })
    }

    @Test fun toolCardsUpdateInPlaceAndAgentResultsJoinTheTranscript() {
        val state = fold(
            """{"type":"tool","id":"a","lane":"gadget","name":"led.set","args":{"color":"red"},"state":"running"}""",
            """{"type":"tool","id":"b","lane":"agent","name":"execute","args":{"task":"remind me"},"state":"running"}""",
            """{"type":"tool","id":"b","lane":"agent","name":"execute","state":"running","text":"Adding"}""",
            """{"type":"tool","id":"a","lane":"gadget","name":"led.set","state":"done","text":"{\"color\":\"red\"}","ms":12}""",
            """{"type":"tool","id":"b","lane":"agent","name":"execute","state":"done","text":"Added to your calendar.","ms":4000}""",
        )
        assertEquals(listOf("a" to "done", "b" to "done"), state.tools.map { it.id to it.state })
        assertEquals("remind me", state.tools[1].task)
        assertEquals(12, state.tools[0].ms)
        assertEquals(listOf("agent" to "Added to your calendar."), state.transcript.map { it.who to it.text })
        assertTrue(state.runningTools("agent").isEmpty())
        assertEquals(1, fold("""{"type":"tool","id":"c","lane":"agent","name":"execute","state":"running"}""").runningTools("agent").size)
    }

    @Test fun readingsEventsMicrophoneAndTheEnd() {
        var state = fold(
            """{"type":"stream","name":"battery","value":19}""",
            """{"type":"event","name":"battery_low","data":{"battery":19}}""",
            """{"type":"event","name":"button_pressed","data":{}}""",
            """{"type":"mic","yours":true,"free":false}""",
            """{"type":"latency","ms":812}""",
            """{"type":"typed","text":"bye"}""",
            """{"type":"live","on":false,"reason":"voice"}""",
            """{"type":"phase","phase":"listening"}""",
        )
        assertEquals(mapOf("battery" to JsonPrimitive(19)), state.readings)
        assertEquals(listOf("gadget" to "battery_low battery 19", "gadget" to "button_pressed", "you" to "bye"), state.transcript.map { it.who to it.text })
        assertEquals(GadgetLiveState.Mic.MINE, state.mic)
        assertEquals(812, state.latencyMs)
        assertEquals(GadgetLiveState.Phase.ENDED, state.phase)
        assertEquals("voice", state.endedReason)
        state = state.apply(message("""{"type":"mic","yours":false,"free":false}"""))
        assertEquals(GadgetLiveState.Mic.TAKEN, state.mic)
        assertEquals("Ended by voice", GadgetLiveState.endedLabel("voice"))
        assertEquals("The gadget went offline", GadgetLiveState.endedLabel("gadget_offline"))
        assertEquals("Ended", GadgetLiveState.endedLabel("something_new"))
        assertEquals("Ended", GadgetLiveState.endedLabel(null))
        assertEquals("c 24.5, charging yes", GadgetLiveState.describe(buildJsonObject { put("c", 24.5); put("charging", true) }))
        assertEquals(GadgetLiveState.Phase.ENDED, GadgetLiveState().apply(GadgetLiveState.ended("connection_lost")).phase)
    }

    @Test fun aLostSocketIsTriedAgainAndNothingReopensAnEndedLive() {
        assertEquals(listOf(500L, 1_000L, 2_000L, 4_000L, 5_000L, 5_000L), (0..5).map(GadgetLiveState::rejoinPause))
        assertTrue(GadgetLiveState.rejoinable(java.io.IOException("offline")))
        assertTrue(GadgetLiveState.rejoinable(ApiException(503, "calls_unavailable", "Off")))
        assertFalse(GadgetLiveState.rejoinable(ApiException(409, "call_in_progress", "Busy")))
        val said = fold("""{"type":"said","text":"Half a"}""", """{"type":"snapshot","phase":"listening"}""")
        assertEquals("", said.said)
        assertEquals(GadgetLiveState.Phase.ENDED, GadgetLiveState().apply(GadgetLiveState.ended("app")).apply(message("""{"type":"snapshot","phase":"listening"}""")).phase)
    }

    @Test fun anIncompleteGadgetListKeepsWhatIsShown() {
        fun list(json: String) = ProtocolJson.decodeFromString(GadgetsResponse.serializer(), json)
        val shown = list("""{"gadgets":[{"pairingId":"a","nodeId":"a","name":"Old","online":true},{"pairingId":"b","nodeId":"b","name":"Shared","online":true}]}""").gadgets
        assertEquals(listOf("New"), list("""{"gadgets":[{"pairingId":"a","nodeId":"a","name":"New","online":true}]}""").over(shown).map { it.name })
        assertEquals(listOf("New", "Shared"), list("""{"gadgets":[{"pairingId":"a","nodeId":"a","name":"New","online":true}],"incomplete":true}""").over(shown).map { it.name })
    }

    @Test fun ticketsAndLiveGadgetsDecodeAndTheSocketUrlCarriesTheTicket() {
        val ticket = ProtocolJson.decodeFromString(GadgetLiveTicket.serializer(), """{"url":"wss://gadgets.example/v1/live","ticket":"t.1/+x","nodeId":"desk","expiresIn":60,"live":null}""")
        assertEquals("wss://gadgets.example/v1/live?ticket=t.1%2F%2Bx", ticket.socketUrl())
        assertEquals("ws://127.0.0.1:3013/v1/live?ticket=t", ticket.copy(url = "ws://127.0.0.1:3013/v1/live", ticket = "t").socketUrl())
        assertNull(ticket.copy(url = "ftp://x").socketUrl())
        assertEquals("ws://127.0.0.1:3013/v1/live?ticket=t&client=c-1", ticket.copy(url = "ws://127.0.0.1:3013/v1/live", ticket = "t").socketUrl("c-1"))
        assertFalse(ticket.running)
        val gadget = ProtocolJson.decodeFromString(Gadget.serializer(), """{"pairingId":"p","nodeId":"n","name":"Desk","platform":null,"version":null,"online":true,"live":{"by":"app","startedAt":"2026-10-18T00:00:00Z","apps":1}}""")
        assertEquals("app", gadget.live?.by)
        assertNull(ProtocolJson.decodeFromString(Gadget.serializer(), """{"pairingId":"p","nodeId":"n","name":"Desk","online":true}""").live)
    }

    @Test fun liveTicketIsRequestedForTheOwnedPairing() = runBlocking {
        MockWebServer().use { server ->
            val client = ImpoClient(server.url("/instant/").toString(), StaticTokenProvider("alice-jwt", "alice"), true)
            val pairing = "064268df-715f-47fe-8b6d-2df722234b19"
            server.enqueue(MockResponse().setResponseCode(201).setBody("""{"url":"wss://gadgets.impo.ai/v1/live","ticket":"abc","nodeId":"desk","expiresIn":60,"live":{"by":"gadget","startedAt":"2026-10-18T00:00:00Z","apps":1}}"""))
            val ticket = client.gadgetLiveTicket(pairing)
            assertEquals("abc", ticket.ticket)
            assertEquals("gadget", ticket.live?.by)
            val request = server.takeRequest()
            assertEquals("POST", request.method)
            assertEquals("/instant/api/v1/gadgets/pairings/$pairing/live", request.path)
            assertEquals("Bearer alice-jwt", request.getHeader("Authorization"))
            assertEquals("{}", request.body.readUtf8())

            server.enqueue(MockResponse().setResponseCode(409).setBody("""{"error":{"code":"gadget_offline","message":"Offline"}}"""))
            val refused = runCatching { client.gadgetLiveTicket(pairing) }.exceptionOrNull()
            assertEquals("gadget_offline", (refused as? ApiException)?.code)
        }
    }
}

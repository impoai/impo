package ai.impo.client

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.*
import org.junit.Test

class UserModelTest {
    private val model = """{
      "portrait":"Working on:\n- Inference partnership: pricing comes next.",
      "threads":[{"id":"t1","title":"Inference partnership","summary":"Pricing comes next.","status":"paused","lastActivityAt":"2026-10-24T09:00:00.000Z","future":1}],
      "commitments":[
        {"id":"c1","direction":"mine","counterpart":"Jerry","what":"Send the pricing deck","dueAt":"2026-10-30T00:00:00.000Z","status":"open","closedAt":null},
        {"id":"c2","direction":"theirs","counterpart":null,"what":"Share the contract","dueAt":null,"status":"open","closedAt":null},
        {"id":"c3","direction":"mine","counterpart":"Mia","what":"Book the venue","dueAt":null,"status":"done","closedAt":"2026-10-23T10:00:00.000Z"}
      ],
      "people":[{"id":"p1","name":"Jerry","relation":"partnership lead","aliases":[],"lastSeenAt":"2026-10-24T09:00:00.000Z"},{"id":"p2","name":"Mia"}]
    }"""

    @Test fun decodesTheContractShapeWithNullsUnknownFieldsAndDefaults() {
        val decoded = ProtocolJson.decodeFromString(UserModel.serializer(), model)
        assertFalse(decoded.isEmpty)
        assertEquals("paused", decoded.threads.single().status)
        assertEquals(listOf("c1", "c2"), decoded.open.map { it.id })
        assertEquals(listOf("c3"), decoded.closed.map { it.id })
        assertEquals("You owe Jerry", decoded.commitments[0].heading)
        assertEquals("Someone owes you", decoded.commitments[1].heading)
        assertNull(decoded.commitments[1].dueAt)
        assertEquals("2026-10-23T10:00:00.000Z", decoded.closed.single().closedAt)
        assertNull(decoded.people[1].relation)
        assertTrue(ProtocolJson.decodeFromString(UserModel.serializer(), """{"portrait":"","threads":[],"commitments":[],"people":[]}""").isEmpty)
    }

    @Test fun routesReadCloseAndForgetWithOnlyTheContractFields() : Unit = runBlocking {
        MockWebServer().use { server ->
            val client = ImpoClient(server.url("/").toString(), StaticTokenProvider("token", "alice"), true)
            server.enqueue(MockResponse().setBody(model))
            assertEquals(3, client.userModel().commitments.size)
            val read = server.takeRequest(); assertEquals("GET", read.method); assertEquals("/api/v1/user-model", read.path)

            server.enqueue(MockResponse().setBody("""{"portrait":"","threads":[],"commitments":[{"id":"c1","direction":"mine","counterpart":"Jerry","what":"Send the pricing deck","status":"done","closedAt":"2026-10-25T00:00:00.000Z"}],"people":[]}"""))
            val closed = client.closeCommitment("c1", CommitmentClosing.DONE)
            assertEquals("done", closed.commitments.first { it.id == "c1" }.status)
            val patch = server.takeRequest(); assertEquals("PATCH", patch.method); assertEquals("/api/v1/user-model/commitments/c1", patch.path)
            assertEquals(buildJsonObject { put("status", "done") }, ProtocolJson.parseToJsonElement(patch.body.readUtf8()))

            server.enqueue(MockResponse().setBody(model)); client.closeCommitment("c2", CommitmentClosing.DROPPED)
            assertEquals("""{"status":"dropped"}""", server.takeRequest().body.readUtf8())

            for ((entity, path) in listOf(UserModelEntity.PERSON to "people", UserModelEntity.THREAD to "threads", UserModelEntity.COMMITMENT to "commitments")) {
                server.enqueue(MockResponse().setBody("""{"status":"deleted"}""")); client.forgetUserModel(entity, "x1")
                val delete = server.takeRequest(); assertEquals("DELETE", delete.method); assertEquals("/api/v1/user-model/$path/x1", delete.path)
            }
            server.enqueue(MockResponse().setBody("""{"status":"unknown"}"""))
            assertTrue(runCatching { client.forgetUserModel(UserModelEntity.PERSON, "x1") }.exceptionOrNull() is ProtocolException)
            server.takeRequest()
            server.enqueue(MockResponse().setResponseCode(404).setBody("""{"error":{"code":"not_found","message":"Not found"}}"""))
            assertEquals(404, (runCatching { client.closeCommitment("c3", CommitmentClosing.DONE) }.exceptionOrNull() as ApiException).statusCode)
        }
    }

    @Test fun profileCarriesTheNameAndTheCityWithAnExplicitNullToRemoveIt() : Unit = runBlocking {
        MockWebServer().use { server ->
            val client = ImpoClient(server.url("/").toString(), StaticTokenProvider("token", "alice"), true)
            server.enqueue(MockResponse().setBody("""{"onboarded":true,"displayName":"Alex","location":{"city":"Shanghai","country":"China","capturedAt":"2026-10-25T00:00:00.000Z","source":"manual"}}"""))
            val profile = client.updateProfile(ProfileUpdate(displayName = "Alex", links = ProfileLinks(github = "alex"), linksPrompted = true))
            assertEquals("Shanghai", profile.location?.city)
            val named = ProtocolJson.parseToJsonElement(server.takeRequest().body.readUtf8()).jsonObject
            assertEquals(setOf("displayName", "links", "linksPrompted"), named.keys)
            assertEquals("Alex", named["displayName"]!!.jsonPrimitive.content)

            val city = BriefLocation("Shanghai", "China", "2026-10-25T00:00:00.000Z", "device")
            server.enqueue(MockResponse().setBody("""{"onboarded":true}""")); client.updateProfileLocation(city)
            val saved = server.takeRequest(); assertEquals("PATCH", saved.method); assertEquals("/api/v1/profile", saved.path)
            assertEquals(buildJsonObject { putJsonObject("location") { put("city", "Shanghai"); put("country", "China"); put("capturedAt", "2026-10-25T00:00:00.000Z"); put("source", "device") } },
                ProtocolJson.parseToJsonElement(saved.body.readUtf8()))
            server.enqueue(MockResponse().setBody("""{"onboarded":true}"""))
            assertNull(client.updateProfileLocation(null).location)
            assertEquals("""{"location":null}""", server.takeRequest().body.readUtf8())

            assertEquals("B", (ProfileUpdate(displayName = "A") + ProfileUpdate(displayName = "B")).displayName)
            assertThrows(IllegalArgumentException::class.java) { ProfileUpdate(displayName = "a".repeat(101)) }
        }
    }

    @Test fun todaySettingsCarryOnlyTheSwitch() : Unit = runBlocking {
        MockWebServer().use { server ->
            val client = ImpoClient(server.url("/").toString(), StaticTokenProvider("token", "alice"), true)
            server.enqueue(MockResponse().setBody("""{"settings":{"userId":"alice","enabled":false,"topics":[]}}"""))
            val saved = client.updateBriefSettings(BriefSettings(enabled = false))
            assertFalse(saved.enabled)
            val body = ProtocolJson.parseToJsonElement(server.takeRequest().body.readUtf8()).jsonObject
            assertEquals(setOf("enabled", "briefClientVersion"), body.keys)
            assertFalse(body["enabled"]!!.jsonPrimitive.boolean)
            server.enqueue(MockResponse().setBody("""{"settings":null}"""))
            assertNull(client.briefSettings())
        }
    }
}

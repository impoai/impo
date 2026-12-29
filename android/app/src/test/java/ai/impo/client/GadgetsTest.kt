package ai.impo.client

import ai.impo.*

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.*
import org.junit.Test

class GadgetsTest {
    @get:org.junit.Rule val translations: org.junit.rules.TestRule = ai.impo.TestAppCatalog()
    @Test fun renameAndRemoveUseOwnedPairingAndPreserveConversation() = runBlocking {
        MockWebServer().use { server ->
            val client = ImpoClient(server.url("/instant/").toString(), StaticTokenProvider("alice-jwt", "alice"), true)
            val pairing = "064268df-715f-47fe-8b6d-2df722234b19"
            val conversation = "4f93c9c5-3513-4278-9792-a06c46e81d9e"
            server.enqueue(MockResponse().setBody("""{"pairingId":"$pairing","nodeId":"desk","name":"Reading lamp","online":false,"conversation":{"taskId":"$conversation"}}"""))
            val renamed = client.renameGadget(pairing, "  Reading lamp  ")
            assertEquals("Reading lamp", renamed.name)
            assertEquals(conversation, renamed.conversation?.taskId)
            assertFalse(renamed.online)
            val rename = server.takeRequest()
            assertEquals("PATCH", rename.method)
            assertEquals("/instant/api/v1/gadgets/pairings/$pairing", rename.path)
            assertEquals("Bearer alice-jwt", rename.getHeader("Authorization"))
            val body = ProtocolJson.parseToJsonElement(rename.body.readUtf8()).jsonObject
            assertEquals(setOf("name"), body.keys)
            assertEquals("Reading lamp", body["name"]!!.jsonPrimitive.content)

            server.enqueue(MockResponse().setBody("""{"status":"unpaired"}"""))
            client.removeGadget(pairing)
            val remove = server.takeRequest()
            assertEquals("DELETE", remove.method)
            assertEquals("/instant/api/v1/gadgets/pairings/$pairing", remove.path)
            assertEquals("Bearer alice-jwt", remove.getHeader("Authorization"))
            assertEquals(0, remove.bodySize)
        }
    }

    @Test fun commandsDecodeWithTheirPrototypesAndOlderServersOmitThem() {
        val older = ProtocolJson.decodeFromString(Gadget.serializer(), """{"pairingId":"p","nodeId":"desk","name":"Desk","online":true}""")
        assertNull(older.commands)
        val prototype = "head.move(\\n  yaw?: number -120…120,\\n  pitch?: number 0…85\\n) → {yaw: number, pitch: number}"
        val gadget = ProtocolJson.decodeFromString(Gadget.serializer(), """{"pairingId":"p","nodeId":"desk","name":"Desk","online":true,
            "commands":[{"name":"head.move","description":"Turns the head.","prototype":"$prototype"},{"name":"speaker.stop","description":"","prototype":"speaker.stop() → {}"}]}""")
        assertEquals(listOf("head.move", "speaker.stop"), gadget.commands!!.map { it.name })
        assertEquals("head.move(\n  yaw?: number -120…120,\n  pitch?: number 0…85\n) → {yaw: number, pitch: number}", gadget.commands!![0].prototype)
        assertEquals("Turns the head.", gadget.commands!![0].description)
        assertEquals("speaker.stop() → {}", gadget.commands!![1].prototype)
    }

    @Test fun originDecodesAsNotSetUpByDefaultAndLabelsOfficialAndBoundUnits() {
        val older = ProtocolJson.decodeFromString(Gadget.serializer(), """{"pairingId":"p","nodeId":"","name":"Desk","online":false}""")
        assertFalse(older.isOfficial)
        assertNull(older.product)
        assertNull(older.environment)
        assertFalse(older.isSetUp)
        assertEquals("Custom · Not set up", older.originLabel)
        val dev = ProtocolJson.decodeFromString(Gadget.serializer(), """{"pairingId":"p","nodeId":"desk","name":"Desk","online":true,"origin":"official","product":{"id":"impo-desk","name":"Impo Desk"},"environment":"dev"}""")
        assertEquals(GadgetProduct("impo-desk", "Impo Desk"), dev.product)
        assertEquals("Impo Desk · Official · Dev", dev.originLabel)
        assertEquals("Impo Desk · Official", dev.copy(environment = "production").originLabel)
        val custom = ProtocolJson.decodeFromString(Gadget.serializer(), """{"pairingId":"p","nodeId":"desk","name":"Desk","online":true,"origin":"custom","product":null,"environment":null}""")
        assertEquals("Custom · Not set up", custom.originLabel)
        val bound = custom.copy(product = GadgetProduct("lamp", "Lamp"))
        assertTrue(bound.isSetUp)
        assertEquals("Lamp · Custom", bound.originLabel)
        assertEquals("Custom · Not set up", dev.copy(product = null).originLabel)
        assertEquals("Custom · Not set up", bound.copy(origin = "partner").originLabel)
        assertEquals("Custom · Not set up", bound.copy(origin = null).originLabel)
    }

    @Test fun invalidNamesNeverWriteAndUnicodeLimitCountsCodePoints() = runBlocking {
        MockWebServer().use { server ->
            val client = ImpoClient(server.url("/").toString(), StaticTokenProvider("alice", "alice"), true)
            for (name in listOf("", "  ", "x".repeat(81), "Desk\nLamp", "Desk\u007fLamp")) {
                try { client.renameGadget("pairing", name); fail("Invalid name must not reach the server") }
                catch (_: IllegalArgumentException) { }
            }
            assertEquals(0, server.requestCount)
            assertTrue(isValidGadgetName("💡".repeat(80)))
            assertFalse(isValidGadgetName("💡".repeat(81)))
        }
    }

    @Test fun missingPairingAndUnknownRemovalAcknowledgmentAreNotSuccess() = runBlocking {
        MockWebServer().use { server ->
            val client = ImpoClient(server.url("/").toString(), StaticTokenProvider("bob", "bob"), true)
            server.enqueue(MockResponse().setResponseCode(404).setBody("""{"error":{"code":"not_found","message":"Gadget not found"}}"""))
            try { client.renameGadget("alice-pairing", "Desk"); fail("Another account's pairing is not editable") }
            catch (error: ApiException) { assertEquals(404, error.statusCode) }
            server.enqueue(MockResponse().setBody("""{"status":"unexpected"}"""))
            try { client.removeGadget("pairing"); fail("Removal must have an explicit acknowledgment") }
            catch (_: ProtocolException) { }
        }
    }
}

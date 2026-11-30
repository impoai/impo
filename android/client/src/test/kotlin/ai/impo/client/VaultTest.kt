package ai.impo.client

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.*
import org.junit.Test

class VaultTest {
    private val id = "a06eb94f-b2a2-484a-9bc4-cfcb67a629bc"
    private val row = """{"id":"$id","name":"Chase","username":"me@example.com","websites":["chase.com"],"updatedAt":"2026-10-21T18:00:00.000Z"}"""

    @Test fun routesCarryOnlyContractFieldsAndOmitAnUnchangedPassword() = runBlocking {
        MockWebServer().use { server ->
            val client = ImpoClient(server.url("/").toString(), StaticTokenProvider("alice", "alice"), true)
            server.enqueue(MockResponse().setBody("""{"enabled":true,"logins":[$row]}"""))
            assertEquals("Chase", client.vault().logins.single().name)
            assertEquals("/api/v1/vault", server.takeRequest().path)

            val draft = VaultLoginDraft(" Chase ", "me@example.com", "s3cret", listOf("https://www.chase.com/login", " "))
            server.enqueue(MockResponse().setResponseCode(201).setBody(row)); client.createVaultLogin(id, draft)
            val create = server.takeRequest(); assertEquals("POST", create.method); assertEquals("/api/v1/vault/logins", create.path)
            assertEquals(buildJsonObject {
                put("id", id); put("name", "Chase"); put("username", "me@example.com"); put("password", "s3cret")
                putJsonArray("websites") { add("https://www.chase.com/login") }
            }, ProtocolJson.parseToJsonElement(create.body.readUtf8()))

            server.enqueue(MockResponse().setBody(row.dropLast(1) + ""","password":"s3cret"}"""))
            val detail = client.vaultLogin(id)
            assertEquals("/api/v1/vault/logins/$id", server.takeRequest().path)
            assertFalse("A password never reaches logs", detail.toString().contains("s3cret"))
            assertFalse(VaultLoginDraft.from(detail).toString().contains("s3cret"))

            server.enqueue(MockResponse().setBody(row)); client.updateVaultLogin(id, VaultLoginDraft.from(detail).copy(name = "Bank"), detail.password)
            val unchanged = server.takeRequest(); assertEquals("PUT", unchanged.method)
            assertEquals(setOf("name", "username", "websites"), ProtocolJson.parseToJsonElement(unchanged.body.readUtf8()).jsonObject.keys)
            server.enqueue(MockResponse().setBody(row)); client.updateVaultLogin(id, VaultLoginDraft.from(detail).copy(password = "new"), detail.password)
            assertEquals("new", ProtocolJson.parseToJsonElement(server.takeRequest().body.readUtf8()).jsonObject["password"]!!.jsonPrimitive.content)

            server.enqueue(MockResponse().setBody("""{"deleted":true}""")); client.deleteVaultLogin(id)
            val delete = server.takeRequest(); assertEquals("DELETE", delete.method); assertEquals(0L, delete.bodySize)
        }
    }
    @Test fun invalidLoginReportsTheServerMessage() = runBlocking {
        MockWebServer().use { server ->
            val client = ImpoClient(server.url("/").toString(), StaticTokenProvider("alice", "alice"), true)
            server.enqueue(MockResponse().setResponseCode(400).setBody("""{"error":{"code":"invalid_vault_login","message":"Enter a website such as example.com."}}"""))
            val error = runCatching { client.createVaultLogin(id, VaultLoginDraft("Chase", "", "pw", listOf("bad"))) }.exceptionOrNull() as ApiException
            assertEquals("invalid_vault_login", error.code); assertEquals("Enter a website such as example.com.", error.message)
        }
    }
    @Test fun draftNeedsNamePasswordAndAWebsite() {
        assertFalse(VaultLoginDraft().valid)
        assertFalse(VaultLoginDraft("Chase", "", "", listOf("chase.com")).valid)
        assertFalse(VaultLoginDraft("Chase", "", "pw", listOf(" ")).valid)
        assertFalse(VaultLoginDraft(" ", "", "pw", listOf("chase.com")).valid)
        assertFalse(VaultLoginDraft("Chase", "", "pw", List(11) { "site$it.com" }).valid)
        assertTrue(VaultLoginDraft("Chase", "", "pw", listOf("chase.com", "")).valid)
        assertThrows(IllegalArgumentException::class.java) { runBlocking { ImpoClient("https://api.example.com", StaticTokenProvider("t")).createVaultLogin(id, VaultLoginDraft()) } }
    }

    @Test fun aSignInFormUpdatesTheLoginCoveringTheWebsiteOrCreatesOne() = runBlocking {
        fun login(id: String, vararg sites: String) = VaultLogin(id, id, "", sites.toList(), "")
        val logins = listOf(login("a", "example.com"), login("b", "x.com"))
        assertEquals("b", vaultLoginFor(logins, "x.com")?.id)
        assertEquals("a", vaultLoginFor(logins, "accounts.example.com")?.id)
        assertNull(vaultLoginFor(logins, "notx.com"))
        assertEquals("I saved my login for x.com. Please sign in.", signInMessage("x.com"))
        MockWebServer().use { server ->
            val client = ImpoClient(server.url("/").toString(), StaticTokenProvider("alice", "alice"), true)
            server.enqueue(MockResponse().setBody("""{"enabled":true,"logins":[$row]}"""))
            server.enqueue(MockResponse().setBody(row))
            client.saveSignIn("secure.chase.com", "me", "pw")
            server.takeRequest()
            val update = server.takeRequest(); assertEquals("PUT", update.method); assertEquals("/api/v1/vault/logins/$id", update.path)
            assertEquals(buildJsonObject { put("name", "Chase"); put("username", "me"); put("password", "pw"); putJsonArray("websites") { add("chase.com") } },
                ProtocolJson.parseToJsonElement(update.body.readUtf8()))
            server.enqueue(MockResponse().setBody("""{"enabled":true,"logins":[]}"""))
            server.enqueue(MockResponse().setResponseCode(201).setBody(row))
            client.saveSignIn("x.com", "", "pw", id)
            server.takeRequest()
            val create = server.takeRequest(); assertEquals("POST", create.method)
            assertEquals(buildJsonObject { put("id", id); put("name", "x.com"); put("username", ""); put("password", "pw"); putJsonArray("websites") { add("x.com") } },
                ProtocolJson.parseToJsonElement(create.body.readUtf8()))
        }
    }
}

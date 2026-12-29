package ai.impo.client

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.*
import org.junit.Test

class FamilyInviteTest {
    @Test fun invitesSendExactlyOneContactToTheGroupOwnersRoute(): Unit = runBlocking {
        MockWebServer().use { server ->
            val client = ImpoClient(server.url("/").toString(), StaticTokenProvider("token", "alice"), true).forOwner("group-1")
            server.enqueue(MockResponse().setResponseCode(201).setBody("""{"member":{"id":"m1","status":"pending","role":"member",
                "person":{"userId":"bob","name":"Bob"},"contact":"••••1234","invitedAt":"2026-12-04T09:00:00.000Z","joinedAt":null,"expiresAt":"2026-12-18T09:00:00.000Z"}}"""))
            val member = client.inviteFamilyMember(InviteContact.Phone("+8613800001234"))
            assertEquals("m1", member.id)
            assertTrue(member.isPending)
            assertEquals("Bob", member.person?.name)
            assertEquals("••••1234", member.contact)
            val phone = server.takeRequest()
            assertEquals("POST", phone.method)
            assertEquals("/api/v1/family/members", phone.path)
            assertEquals("group-1", phone.getHeader(OWNER_HEADER))
            assertEquals(buildJsonObject { put("phone", "+8613800001234") }, Json.parseToJsonElement(phone.body.readUtf8()))

            server.enqueue(MockResponse().setResponseCode(201).setBody("""{"member":{"id":"m2","status":"pending","person":null,"contact":"b•••@example.com"}}"""))
            assertNull(client.inviteFamilyMember(InviteContact.Email("bob@example.com")).person)
            assertEquals(buildJsonObject { put("email", "bob@example.com") }, Json.parseToJsonElement(server.takeRequest().body.readUtf8()))
        }
    }

    @Test fun anUnknownPhoneIsAnAccountNotFoundError(): Unit = runBlocking {
        MockWebServer().use { server ->
            val client = ImpoClient(server.url("/").toString(), StaticTokenProvider("token", "alice"), true).forOwner("group-1")
            server.enqueue(MockResponse().setResponseCode(404).setBody("""{"error":{"code":"account_not_found","message":"No Impo account uses this phone number yet.","retryable":false}}"""))
            val error = runCatching { client.inviteFamilyMember(InviteContact.Phone("+14155550100")) }.exceptionOrNull()
            assertTrue(error is ApiException)
            assertEquals(404, (error as ApiException).statusCode)
            assertEquals("account_not_found", error.code)
        }
    }

    @Test fun theRosterKeepsPendingInvitesAndTheMemberListDropsThem(): Unit = runBlocking {
        MockWebServer().use { server ->
            val client = ImpoClient(server.url("/").toString(), StaticTokenProvider("token", "alice"), true).forOwner("group-1")
            val body = """{"members":[{"id":"o","status":"active","role":"owner","person":{"userId":"alice","name":"Alice","self":true}},
                {"id":"p","status":"pending","person":null,"contact":"••••0100","invitedAt":"2026-12-04T09:00:00.000Z"}]}"""
            server.enqueue(MockResponse().setBody(body))
            assertEquals(listOf("o", "p"), client.familyRoster().map { it.id })
            server.enqueue(MockResponse().setBody(body))
            assertEquals(listOf("o"), client.familyMembers().map { it.id })
            assertEquals("/api/v1/family/members", server.takeRequest().path)
        }
    }
}

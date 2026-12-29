package ai.impo.client

import java.io.File
import java.nio.file.Files
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.*
import org.junit.Test

class KnownPeopleTest {
    private fun client(server: MockWebServer) = ImpoClient(server.url("/").toString(), StaticTokenProvider("token", "alice"), true)

    @Test fun peopleYouKnowAreReadWithoutAGroupOwner(): Unit = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setBody("""{"people":[{"person":{"userId":"bob","name":"Bob","imageUrl":"https://impo.ai/f/bob.jpg"},
                "groups":["The Lins","Book club"]},{"person":{"userId":"cy","name":"Cy"},"groups":[]}]}"""))
            val people = client(server).forOwner("group-1").personal().knownPeople()
            assertEquals(listOf("bob", "cy"), people.map { it.id })
            assertEquals(listOf("The Lins", "Book club"), people.first().groups)
            assertEquals("https://impo.ai/f/bob.jpg", people.first().person.imageUrl)
            val request = server.takeRequest()
            assertEquals("GET", request.method)
            assertEquals("/api/v1/family/people", request.path)
            assertNull(request.getHeader(OWNER_HEADER))
        }
    }

    @Test fun aKnownPersonIsInvitedByUserId(): Unit = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setResponseCode(201).setBody("""{"member":{"id":"m1","status":"pending","person":{"userId":"bob","name":"Bob"},"delivery":"app"}}"""))
            val member = client(server).forOwner("group-1").inviteKnownPerson("bob")
            assertEquals("app", member.delivery)
            assertFalse(member.awaitsText)
            val request = server.takeRequest()
            assertEquals("/api/v1/family/members", request.path)
            assertEquals("group-1", request.getHeader(OWNER_HEADER))
            assertEquals(buildJsonObject { put("userId", "bob") }, Json.parseToJsonElement(request.body.readUtf8()))
        }
    }

    @Test fun aPhoneWithoutAnAccountIsHeldOnlyWhenAsked(): Unit = runBlocking {
        MockWebServer().use { server ->
            val group = client(server).forOwner("group-1")
            server.enqueue(MockResponse().setResponseCode(201).setBody("""{"member":{"id":"m2","status":"pending","person":null,"contact":"••••0100","delivery":"text"}}"""))
            val held = group.inviteFamilyMember(InviteContact.Phone("+14155550100"), awaitAccount = true)
            assertTrue(held.awaitsText)
            assertNull(held.person)
            assertEquals(buildJsonObject { put("phone", "+14155550100"); put("awaitAccount", true) }, Json.parseToJsonElement(server.takeRequest().body.readUtf8()))

            server.enqueue(MockResponse().setResponseCode(201).setBody("""{"member":{"id":"m3","status":"pending","person":null,"delivery":"email"}}"""))
            group.inviteFamilyMember(InviteContact.Email("bob@example.com"), awaitAccount = true)
            assertEquals(buildJsonObject { put("email", "bob@example.com") }, Json.parseToJsonElement(server.takeRequest().body.readUtf8()))

            server.enqueue(MockResponse().setResponseCode(201).setBody("""{"member":{"id":"m4","status":"pending","person":null}}"""))
            group.inviteFamilyMember(InviteContact.Phone("+14155550101"))
            assertEquals(buildJsonObject { put("phone", "+14155550101") }, Json.parseToJsonElement(server.takeRequest().body.readUtf8()))
        }
    }

    @Test fun tooManyInvitesCarryRetryAfterAndTheServerText(): Unit = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setResponseCode(429).setHeader("Retry-After", "120")
                .setBody("""{"error":{"code":"rate_limited","message":"Too many invitations. Wait a while and try again.","retryable":true}}"""))
            val error = runCatching { client(server).forOwner("group-1").inviteFamilyMember(InviteContact.Phone("+14155550100"), awaitAccount = true) }.exceptionOrNull()
            assertTrue(error is ApiException)
            error as ApiException
            assertEquals(429, error.statusCode)
            assertEquals("rate_limited", error.code)
            assertEquals("120", error.retryAfter)
            assertEquals("Too many invitations. Wait a while and try again.", error.serverMessage)
        }
    }

    @Test fun groupsCarryTheirMemberLimitAndPlacesLeft() {
        val family = ProtocolJson.decodeFromString<Family>("""{"id":"g","name":"G","role":"owner","owner":{"userId":"alice","name":"Alice"},
            "members":4,"pending":2,"memberLimit":100}""")
        assertEquals(100, family.memberLimit)
        assertEquals(95, family.placesLeft)
        val older = ProtocolJson.decodeFromString<Family>("""{"id":"g","name":"G","role":"owner","owner":{"userId":"alice","name":"Alice"},"members":1}""")
        assertEquals(FAMILY_MEMBER_LIMIT, older.memberLimit)
        assertEquals(100, older.placesLeft)
        assertEquals(0, family.copy(members = 99, pending = 5).placesLeft)
    }

    @Test fun onlyAPendingTextInviteAwaitsAText() {
        assertTrue(FamilyMember("m", "pending", delivery = "text").awaitsText)
        assertFalse(FamilyMember("m", "active", delivery = "text").awaitsText)
        assertFalse(FamilyMember("m", "pending", delivery = "email").awaitsText)
        assertFalse(FamilyMember("m", "pending").awaitsText)
    }

    @Test fun anInviteShowsTheGroupsPeopleAndPicture() {
        val invite = ProtocolJson.decodeFromString<FamilyInvite>("""{"id":"i","from":{"userId":"alice","name":"Alice"},
            "family":{"name":"The Lins","people":[{"name":"Alice","imageUrl":"https://impo.ai/f/a.jpg"},{"name":"Mei","imageUrl":null}],"picture":null}}""")
        assertEquals(listOf("Alice", "Mei"), invite.family.people.map { it.name })
        assertNull(invite.family.picture)
        val older = ProtocolJson.decodeFromString<FamilyInvite>("""{"id":"i","from":{"userId":"alice","name":"Alice"},"family":{"name":"The Lins"}}""")
        assertTrue(older.family.people.isEmpty())
    }

    @Test fun knownPeopleAreKeptPerAccount() {
        val folder = Files.createTempDirectory("known").toFile()
        try {
            val file = File(folder, "known.json")
            val bob = KnownPerson(FamilyPerson("bob", "Bob"), listOf("The Lins"))
            KeptKnownPeople(file).keep("alice", listOf(bob))
            KeptKnownPeople(file).keep("carol", emptyList())
            assertEquals(listOf(bob), KeptKnownPeople(file).shown("alice"))
            assertTrue(KeptKnownPeople(file).shown("dave").isEmpty())
            KeptKnownPeople(file).forget("alice")
            assertTrue(KeptKnownPeople(file).shown("alice").isEmpty())
        } finally { folder.deleteRecursively() }
    }

    @Test fun textNotesAreKeptPerGroupAndBounded() {
        val folder = Files.createTempDirectory("notes").toFile()
        try {
            val file = File(folder, "notes.json")
            val notes = InviteTextNotes(file)
            notes.remember("alice", "Group-1", "m1", "Bob", "+14155550100")
            assertEquals(InviteTextNote("Bob", "+14155550100"), InviteTextNotes(file).note("alice", "group-1", "m1"))
            assertNull(InviteTextNotes(file).note("alice", "group-2", "m1"))
            assertNull(InviteTextNotes(file).note("carol", "group-1", "m1"))
            for (index in 0..InviteTextNotes.LIMIT) notes.remember("alice", "group-1", "n$index", "P$index", "+1415555$index")
            val kept = InviteTextNotes(file)
            assertNull(kept.note("alice", "group-1", "m1"))
            assertNull(kept.note("alice", "group-1", "n0"))
            assertEquals("P${InviteTextNotes.LIMIT}", kept.note("alice", "group-1", "n${InviteTextNotes.LIMIT}")?.name)
            kept.forget("alice")
            assertNull(InviteTextNotes(file).note("alice", "group-1", "n${InviteTextNotes.LIMIT}"))
        } finally { folder.deleteRecursively() }
    }
}

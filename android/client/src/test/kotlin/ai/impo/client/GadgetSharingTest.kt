package ai.impo.client

import kotlinx.coroutines.*
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.*
import org.junit.Test

/** Shared gadgets (contracts/gadget-sharing.md). */
class GadgetSharingTest {
    private val pairing = "064268df-715f-47fe-8b6d-2df722234b19"
    private fun gadget(share: String) = ProtocolJson.decodeFromString(Gadget.serializer(), """{"pairingId":"p","nodeId":"desk","name":"Desk","online":true$share}""")
    private fun body(request: okhttp3.mockwebserver.RecordedRequest) = ProtocolJson.parseToJsonElement(request.body.readUtf8()).jsonObject

    @Test fun gadgetsDecodeWithAndWithoutShareAndLabelIt() {
        val older = gadget("")
        assertNull(older.share); assertFalse(older.isMember); assertNull(older.shareLabel)
        val alone = gadget(""","share":{"role":"owner","members":0,"pending":2}""")
        assertFalse(alone.isMember); assertNull(alone.shareLabel)
        assertEquals("Shared with 1 person", gadget(""","share":{"role":"owner","members":1,"pending":0}""").shareLabel)
        assertEquals("Shared with 3 people", gadget(""","share":{"role":"owner","members":3,"pending":1}""").shareLabel)
        val member = gadget(""","share":{"role":"member","owner":{"name":"Ana"},"membershipId":"m1","future":true}""")
        assertTrue(member.isMember)
        assertEquals("m1", member.share?.membershipId)
        assertEquals("Shared by Ana", member.shareLabel)
        assertNull(gadget(""","share":{"role":"viewer"}""").shareLabel)
    }

    @Test fun inviteInputWithAtIsAnEmailElseAPhoneWithoutSpaces() {
        assertNull(inviteContact("   "))
        assertEquals(InviteContact.Email("ana@example.com"), inviteContact("  ana@example.com "))
        assertEquals(InviteContact.Phone("+14155550123"), inviteContact(" +1 415 555 0123 "))
        assertEquals(InviteContact.Phone("4155550123"), inviteContact("415 555\t0123"))
    }

    @Test fun copyMatchesEveryClient() {
        val active = GadgetMember("m1", "active", "Ana", "e3•••@gmail.com", "2026-11-03T10:00:00Z", "2026-11-03T11:00:00Z")
        val pending = GadgetMember("m2", "pending", null, "the phone number ending in 1995")
        assertEquals("Ana", active.label)
        assertEquals("Invited · the phone number ending in 1995", pending.label)
        assertEquals("e3•••@gmail.com", active.copy(name = " ").label)
        assertEquals("Remove Ana?" to "They lose access to Desk and its conversation.", removeMemberConfirmation(active, "Desk"))
        assertEquals("Remove the phone number ending in 1995?" to "They lose access to Desk and its conversation.", removeMemberConfirmation(pending, "Desk"))
        assertEquals("Leave Desk?" to "You lose access to it and its conversation.", leaveGadgetConfirmation("Desk"))
        assertEquals("Share Desk", shareGadgetTitle("Desk"))
        assertEquals("They can talk to Desk, use Live and control it. Only you can rename, share or remove it.", shareGadgetHelp("Desk"))
        assertEquals("Email or phone number", InviteContactPlaceholder)
        assertEquals("Invite sent.", InviteSentNotice)
        val invite = ProtocolJson.decodeFromString(GadgetInvite.serializer(),
            """{"id":"i1","gadget":{"name":"Desk"},"from":{"name":"Ana"},"invitedAt":"2026-11-03T10:00:00Z","expiresAt":"2026-11-17T10:00:00Z"}""")
        assertEquals("Ana shared Desk with you", invite.text)
    }

    @Test fun inviteErrorsSayWhatToDoOtherwiseTheServerMessage() {
        fun error(code: String, message: String = "Server words") = gadgetInviteError(ApiException(400, code, message))
        assertEquals("Enter an email address or a phone number with its country code.", error("invalid_contact"))
        assertEquals("No Impo account uses this phone number yet.", error("account_not_found"))
        assertEquals("They already use this gadget or have an invite.", error("already_member"))
        assertEquals("A gadget can be shared with at most 10 people.", error("member_limit"))
        assertEquals("You already own this gadget.", error("cannot_invite_self"))
        assertEquals("Only the gadget's owner can do this.", error("owner_only", "Only the gadget's owner can do this."))
        assertEquals("Offline", gadgetInviteError(java.io.IOException("Offline")))
    }

    @Test fun ownerListsInvitesAndRemovesMembers() = runBlocking {
        MockWebServer().use { server ->
            val client = ImpoClient(server.url("/instant/").toString(), StaticTokenProvider("alice-jwt", "alice"), true)
            server.enqueue(MockResponse().setBody("""{"members":[{"id":"m1","status":"active","name":"Ana","contact":"a•••@x.com","invitedAt":"2026-11-03T10:00:00Z","acceptedAt":"2026-11-03T11:00:00Z"},
                {"id":"m2","status":"pending","name":null,"contact":"the phone number ending in 1995","invitedAt":"2026-11-03T12:00:00Z","acceptedAt":null}]}"""))
            val members = client.gadgetMembers(pairing)
            assertEquals(listOf("Ana", "Invited · the phone number ending in 1995"), members.map { it.label })
            val list = server.takeRequest()
            assertEquals("GET", list.method)
            assertEquals("/instant/api/v1/gadgets/pairings/$pairing/members", list.path)
            assertEquals("Bearer alice-jwt", list.getHeader("Authorization"))

            server.enqueue(MockResponse().setResponseCode(201).setBody("""{"member":{"id":"m3","status":"pending","name":null,"contact":"b•••@x.com","invitedAt":"2026-11-03T12:00:00Z","acceptedAt":null}}"""))
            assertEquals("m3", client.inviteGadgetMember(pairing, InviteContact.Email("b@x.com")).id)
            val email = server.takeRequest()
            assertEquals("POST", email.method)
            assertEquals("/instant/api/v1/gadgets/pairings/$pairing/members", email.path)
            val emailBody = body(email)
            assertEquals(setOf("email"), emailBody.keys); assertEquals("b@x.com", emailBody["email"]!!.jsonPrimitive.content)

            server.enqueue(MockResponse().setResponseCode(404).setBody("""{"error":{"code":"account_not_found","message":"No Impo account uses this phone number yet."}}"""))
            try { client.inviteGadgetMember(pairing, InviteContact.Phone("+14155550123")); fail("A phone with no account is not invited") }
            catch (error: ApiException) { assertEquals("account_not_found", error.code); assertEquals("No Impo account uses this phone number yet.", gadgetInviteError(error)) }
            val phoneBody = body(server.takeRequest())
            assertEquals(setOf("phone"), phoneBody.keys); assertEquals("+14155550123", phoneBody["phone"]!!.jsonPrimitive.content)

            // Only 201 is an invite that was made.
            server.enqueue(MockResponse().setBody("""{"member":{"id":"m4","status":"pending","contact":"c"}}"""))
            try { client.inviteGadgetMember(pairing, InviteContact.Email("c@x.com")); fail("200 is not a created invite") }
            catch (_: ApiException) { }
            server.takeRequest()

            server.enqueue(MockResponse().setBody("""{"status":"removed"}"""))
            client.removeGadgetMember(pairing, "m1")
            val remove = server.takeRequest()
            assertEquals("DELETE", remove.method)
            assertEquals("/instant/api/v1/gadgets/pairings/$pairing/members/m1", remove.path)
            assertEquals(0, remove.bodySize)
            server.enqueue(MockResponse().setBody("""{"status":"unpaired"}"""))
            try { client.removeGadgetMember(pairing, "m1"); fail("Removal needs its own acknowledgment") } catch (_: ProtocolException) { }
        }
    }

    @Test fun inviteeListsAcceptsAndDeclines() = runBlocking {
        MockWebServer().use { server ->
            val client = ImpoClient(server.url("/").toString(), StaticTokenProvider("bob-jwt", "bob"), true)
            server.enqueue(MockResponse().setBody("""{"invites":[{"id":"i1","gadget":{"name":"Desk"},"from":{"name":"Ana"},"invitedAt":"2026-11-03T10:00:00Z","expiresAt":"2026-11-17T10:00:00Z"}]}"""))
            assertEquals(listOf("Ana shared Desk with you"), client.gadgetInvites().map { it.text })
            val list = server.takeRequest()
            assertEquals("GET", list.method); assertEquals("/api/v1/gadgets/invites", list.path)

            server.enqueue(MockResponse().setBody("""{"status":"accepted"}"""))
            client.acceptGadgetInvite("i1")
            val accept = server.takeRequest()
            assertEquals("POST", accept.method); assertEquals("/api/v1/gadgets/invites/i1/accept", accept.path)
            assertEquals(emptySet<String>(), body(accept).keys)

            server.enqueue(MockResponse().setBody("""{"status":"declined"}"""))
            client.declineGadgetInvite("i2")
            val decline = server.takeRequest()
            assertEquals("POST", decline.method); assertEquals("/api/v1/gadgets/invites/i2/decline", decline.path)

            server.enqueue(MockResponse().setBody("""{"status":"accepted"}"""))
            try { client.declineGadgetInvite("i3"); fail("A decline is acknowledged as declined") } catch (_: ProtocolException) { }
            server.takeRequest()
            server.enqueue(MockResponse().setResponseCode(404).setBody("""{"error":{"code":"not_found","message":"Invite not found."}}"""))
            try { client.acceptGadgetInvite("expired"); fail("An expired invite is not accepted") } catch (error: ApiException) { assertEquals(404, error.statusCode) }
        }
    }

    @Test fun conversationDecodesAuthorAndAccessAndPutsOnlyOthersLeft() {
        val page = ProtocolJson.decodeFromString<TaskConversationPage>("""{"taskId":"t","title":"Desk","conversationId":"c","access":{"role":"member"},"messages":[
            {"id":"a","role":"user","sequence":1,"text":"Lights on","status":"completed","author":{"name":"Ana","self":false}},
            {"id":"b","role":"user","sequence":2,"text":"Thanks","status":"completed","author":{"name":"Bob","self":true}},
            {"id":"c","role":"assistant","sequence":3,"text":"Done.","status":"completed"},
            {"id":"d","role":"user","sequence":4,"text":"Hi","status":"completed","parts":[{"type":"data-impo-gadget","data":{"origin":"voice"}}]}]}""")
        assertTrue(page.access!!.isMember)
        assertEquals(listOf("Ana", null, null, null), page.messages.map { it.otherAuthor(page.access)?.name })
        // Without access the conversation looks as before, even for a message that names its author.
        assertEquals(listOf(null, null, null, null), page.messages.map { it.otherAuthor(null) })
        val older = ProtocolJson.decodeFromString<TaskConversationPage>("""{"taskId":"t","title":"Desk","conversationId":"c","messages":[{"id":"a","role":"user","sequence":1,"text":"Hi","status":"completed"}]}""")
        assertNull(older.access); assertNull(older.messages.single().author)
        val owner = ConversationAccess("owner")
        assertFalse(owner.isMember)
        // Someone else without a name is still someone else: the left side, with the fallback name.
        val blank = page.messages.first().copy(author = MessageAuthor(" ", false))
        assertEquals(OtherAuthor("Impo user", null, gadget = false), blank.otherAuthor(owner))
    }

    @Test fun sessionShowsTheAccessOfEachRead() = runBlocking {
        val server = MockWebServer(); server.start()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val client = ImpoClient(server.url("/").toString(), StaticTokenProvider("token", "bob"), true)
            server.enqueue(MockResponse().setBody("""{"taskId":"task","title":"Desk","conversationId":"c","access":{"role":"member"},
                "messages":[{"id":"a","role":"user","sequence":1,"text":"Lights on","status":"completed","author":{"name":"Ana","self":false}}]}"""))
            server.enqueue(MockResponse().setBody("""{"taskId":"task","title":"Desk","conversationId":"c","messages":[]}"""))
            val session = ConversationSession(client, "bob", "task", MemoryConversationOutboxStore(), scope)
            session.refresh()
            assertEquals(ConversationAccess("member"), session.state.value.access)
            assertEquals("Ana", session.state.value.messages.single().otherAuthor(session.state.value.access)?.name)
            // The last member left: the next read has no access, and the conversation looks as before.
            session.refresh()
            assertNull(session.state.value.access)
            assertNull(session.state.value.messages.single().otherAuthor(session.state.value.access))
        } finally { scope.cancel(); server.shutdown() }
    }
}

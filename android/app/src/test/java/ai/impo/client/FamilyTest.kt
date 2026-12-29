package ai.impo.client

import ai.impo.*

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.SocketPolicy
import org.junit.Assert.*
import org.junit.Test
import java.io.IOException
import java.util.concurrent.TimeUnit

class FamilyTest {
    @get:org.junit.Rule val translations: org.junit.rules.TestRule = ai.impo.TestAppCatalog()
    private val familyId = "7b0f4d36-5b8a-4f53-9d1e-0c4c2b8b9a11"
    private val familyJson = """{"id":"$familyId","name":"The Smiths","role":"owner","owner":{"userId":"u1","name":"Alice","imageUrl":null,"self":true},"members":2,"pending":1,"createdAt":"2026-11-11T10:00:00Z"}"""
    private fun body(request: okhttp3.mockwebserver.RecordedRequest) = ProtocolJson.parseToJsonElement(request.body.readUtf8()).jsonObject

    @Test fun ownerHeaderTravelsOnEveryRequestOnlyForAFamily() = runBlocking {
        MockWebServer().use { server ->
            val personal = ImpoClient(server.url("/").toString(), StaticTokenProvider("t", "alice"), true)
            server.enqueue(MockResponse().setBody("""{"onboarded":true}"""))
            personal.profile()
            assertNull(server.takeRequest().getHeader(OWNER_HEADER))
            val family = ImpoClient(server.url("/").toString(), StaticTokenProvider("t", "alice"), true, owner = familyId)
            server.enqueue(MockResponse().setBody("""{"onboarded":true}"""))
            server.enqueue(MockResponse().setBody("""{"tasks":[]}"""))
            family.profile(); runCatching { family.tasks() }
            assertEquals(familyId, server.takeRequest().getHeader(OWNER_HEADER))
            assertEquals(familyId, server.takeRequest().getHeader(OWNER_HEADER))
        }
    }

    @Test fun ownerUnavailableCallsTheFallbackOnlyForAFamilyClient() = runBlocking {
        MockWebServer().use { server ->
            var fallbacks = 0
            val family = ImpoClient(server.url("/").toString(), StaticTokenProvider("t", "alice"), true, owner = familyId)
            family.onOwnerUnavailable = { fallbacks++ }
            server.enqueue(MockResponse().setResponseCode(403).setBody("""{"error":{"code":"owner_unavailable","message":"Gone"}}"""))
            val error = runCatching { family.profile() }.exceptionOrNull() as ApiException
            assertEquals("owner_unavailable", error.code)
            assertEquals(1, fallbacks)

            server.enqueue(MockResponse().setResponseCode(403).setBody("""{"error":{"code":"family_owner_only","message":"No"}}"""))
            runCatching { family.ensureFamilyCode() }
            assertEquals(1, fallbacks)
            val personal = ImpoClient(server.url("/").toString(), StaticTokenProvider("t", "alice"), true)
            personal.onOwnerUnavailable = { fallbacks++ }
            server.enqueue(MockResponse().setResponseCode(403).setBody("""{"error":{"code":"owner_unavailable","message":"Gone"}}"""))
            runCatching { personal.profile() }
            assertEquals(1, fallbacks)
        }
    }

    @Test fun profileCarriesTheGateOnlyWhenAllowed() {
        assertNull(ProtocolJson.decodeFromString(AccountProfile.serializer(), """{"onboarded":true}""").family)
        assertEquals(true, ProtocolJson.decodeFromString(AccountProfile.serializer(), """{"onboarded":true,"family":true}""").family)
    }

    @Test fun contextsAndFamilyRoutes() = runBlocking {
        MockWebServer().use { server ->
            val client = ImpoClient(server.url("/instant/").toString(), StaticTokenProvider("t", "alice"), true)
            server.enqueue(MockResponse().setBody("""{"contexts":[{"ownerId":"p1","kind":"personal","name":"Personal","role":null},{"ownerId":"$familyId","kind":"family","name":"The Smiths","role":"member","future":1}]}"""))
            val contexts = client.contexts()
            assertEquals("/instant/api/v1/contexts", server.takeRequest().path)
            assertEquals(listOf("Personal", "The Smiths"), contexts.map { it.title })
            assertFalse(contexts[0].isFamily); assertTrue(contexts[1].isFamily); assertFalse(contexts[1].isFamilyOwner)
            assertEquals("an older server sends no activity time", listOf(null, null), contexts.map { it.lastActivityAt })
            server.enqueue(MockResponse().setBody("""{"contexts":[{"ownerId":"p1","kind":"personal","name":"Personal","role":null,"lastActivityAt":"2026-12-05T09:00:00.000Z"},
                {"ownerId":"$familyId","kind":"family","name":"The Smiths","role":"member","lastActivityAt":"2026-12-05T08:30:00.000Z"},{"ownerId":"quiet","kind":"family","name":"Quiet","role":"member","lastActivityAt":null}]}"""))
            assertEquals(listOf("2026-12-05T09:00:00.000Z", "2026-12-05T08:30:00.000Z", null), client.contexts().map { it.lastActivityAt })
            server.takeRequest()

            server.enqueue(MockResponse().setBody("""{"family":null}"""))

            assertEquals(FamilyStatus(null, false), client.family())
            assertEquals("GET", server.takeRequest().method)
            server.enqueue(MockResponse().setBody("""{"family":null,"canCreate":true}"""))
            assertEquals(FamilyStatus(null, true), client.family()); server.takeRequest()
            server.enqueue(MockResponse().setBody("""{"family":$familyJson,"canCreate":true}"""))
            assertTrue(client.family().canCreate); server.takeRequest()
            server.enqueue(MockResponse().setBody("""{"family":$familyJson}"""))
            assertFalse(client.family().family!!.sharesLocation); server.takeRequest()

            server.enqueue(MockResponse().setResponseCode(201).setBody("""{"family":$familyJson}"""))
            val created = client.createFamily("  The Smiths ")
            val create = server.takeRequest()
            assertEquals("POST", create.method); assertEquals("/instant/api/v1/family", create.path)
            assertEquals("The Smiths", body(create)["name"]!!.jsonPrimitive.content)
            assertTrue(created.isFamilyOwner); assertEquals(2, created.members)

            server.enqueue(MockResponse().setBody("""{"family":$familyJson}"""))
            client.renameFamily("Smiths")
            assertEquals("PATCH", server.takeRequest().method)

            server.enqueue(MockResponse().setResponseCode(202).setBody("""{"status":"dissolving"}"""))
            client.dissolveFamily()
            val dissolve = server.takeRequest()
            assertEquals("DELETE", dissolve.method); assertTrue(body(dissolve)["confirm"]!!.jsonPrimitive.boolean)

            server.enqueue(MockResponse().setResponseCode(404).setBody("""{"error":{"code":"not_found","message":"Not found"}}"""))
            client.dissolveFamily(); server.takeRequest()
            server.enqueue(MockResponse().setResponseCode(403).setBody("""{"error":{"code":"family_owner_only","message":"No"}}"""))
            assertEquals("family_owner_only", (runCatching { client.dissolveFamily() }.exceptionOrNull() as ApiException).code); server.takeRequest()

            server.enqueue(MockResponse().setBody("""{"status":"left"}"""))
            client.leaveFamily()
            assertEquals("/instant/api/v1/family/leave", server.takeRequest().path)

            server.enqueue(MockResponse().setBody("""{"members":[
                {"id":"o","status":"active","role":"owner","person":{"userId":"u1","name":"Alice","imageUrl":null,"self":true},"contact":null,"invitedAt":null,"joinedAt":"2026-11-11T10:00:00Z","expiresAt":null},
                {"id":"m","status":"active","role":"member","person":{"userId":"u2","name":"Bob","imageUrl":"https://img/b","self":false},"contact":"b•••@x.com","invitedAt":"2026-11-11T10:00:00Z","joinedAt":"2026-11-11T11:00:00Z","expiresAt":null},
                {"id":"i","status":"pending","role":"member","person":null,"contact":"c•••@x.com","invitedAt":"2026-11-11T12:00:00Z","joinedAt":null,"expiresAt":"2026-11-25T12:00:00Z"}]}"""))
            val members = client.familyMembers()
            server.takeRequest()
            assertEquals(listOf("Alice", "Bob"), members.map { it.displayName })
            assertEquals(listOf("Group owner", "Member"), members.map { it.detail })
            assertEquals("Admin", members[1].copy(role = "admin").detail)
            val owned = ProtocolJson.decodeFromString(Family.serializer(), familyJson)
            val joined = ProtocolJson.decodeFromString(Family.serializer(), familyJson.replace("\"owner\",\"owner\"", "\"member\",\"owner\""))
            assertEquals(listOf(false, true), members.map { FamilyRules.canRemove(it, owned) })
            assertEquals(listOf(false, false), members.map { FamilyRules.canRemove(it, joined) })
            server.enqueue(MockResponse().setBody("""{"sharing":false}"""))
            assertFalse(client.forOwner(familyId).setFamilyLocationSharing(false))
            val sharing = server.takeRequest()
            assertEquals("PUT", sharing.method); assertEquals("/instant/api/v1/family/locations/sharing", sharing.path)
            assertEquals(familyId, sharing.getHeader(OWNER_HEADER))

            server.enqueue(MockResponse().setBody("""{"status":"removed"}"""))
            client.removeFamilyMember("m")
            val remove = server.takeRequest()
            assertEquals("DELETE", remove.method); assertEquals("/instant/api/v1/family/members/m", remove.path)

            server.enqueue(MockResponse().setBody("""{"invites":[{"id":"v1","family":{"name":"The Smiths"},"from":{"userId":"u1","name":"Alice","imageUrl":null,"self":false},"invitedAt":"2026-11-11T12:00:00Z","expiresAt":"2026-11-25T12:00:00Z"}]}"""))
            val invites = client.familyInvites()
            server.takeRequest()
            assertEquals("Alice invited you to The Smiths", invites.single().text)

            server.enqueue(MockResponse().setBody("""{"family":${familyJson.replace("\"owner\",\"owner\"", "\"member\",\"owner\"")}}"""))
            client.acceptFamilyInvite("v1")
            assertEquals("/instant/api/v1/family/invites/v1/accept", server.takeRequest().path)
            server.enqueue(MockResponse().setBody("""{"status":"declined"}"""))
            client.declineFamilyInvite("v1")
            assertEquals("/instant/api/v1/family/invites/v1/decline", server.takeRequest().path)

            server.enqueue(MockResponse().setBody("""{"gadget":{"pairingId":"p","nodeId":"desk","name":"Desk","online":true}}"""))
            assertEquals("Desk", client.moveGadgetToFamily("p", familyId).name)
            val move = server.takeRequest()
            assertEquals("/instant/api/v1/gadgets/pairings/p/move", move.path)
            assertEquals(familyId, body(move)["ownerId"]!!.jsonPrimitive.content)
        }
    }

    @Test fun locationReportsRequireSharingInTheOpenGroup() {
        val family = ProtocolJson.decodeFromString(Family.serializer(), familyJson)
        assertNull(familyLocationTarget(familyId, family))
        val sharing = family.copy(sharesLocation = true)
        assertNull(familyLocationTarget(familyId, null))
        assertNull(familyLocationTarget(null, sharing))
        assertNull(familyLocationTarget("another-group", sharing))
        assertEquals(familyId, familyLocationTarget(familyId.uppercase(), sharing))
        assertEquals("Nobody in the group sees where you are", FamilyText.locationSharingDetail(false))
        assertEquals("Everyone in the group sees you on the map", FamilyText.locationSharingDetail(true))
    }

    @Test fun callsAndPlansStayThePersons() = runBlocking {
        assertTrue(callAvailable(null)); assertFalse(callAvailable(familyId))
        assertFalse(ownerHeaderApplies(listOf("subscription", "google"))); assertTrue(ownerHeaderApplies(listOf("calls")))
        MockWebServer().use { server ->
            val family = ImpoClient(server.url("/").toString(), StaticTokenProvider("t", "alice"), true, owner = familyId)
            server.enqueue(MockResponse().setBody("""{"available":true,"accountId":"a","plan":{"tier":"free"}}"""))
            family.googleBillingStatus()
            assertNull(server.takeRequest().getHeader(OWNER_HEADER))
            server.enqueue(MockResponse().setBody("""{"plan":{"tier":"pro"}}"""))
            family.submitGooglePurchase("token")
            assertNull(server.takeRequest().getHeader(OWNER_HEADER))

            server.enqueue(MockResponse().setResponseCode(404).setBody("""{"error":{"code":"not_found","message":"Not found"}}"""))
            runCatching { family.callTicket() }
            assertEquals(familyId, server.takeRequest().getHeader(OWNER_HEADER))
        }
    }


    @Test fun aSuperAdminMayJoinAndCreateWhileInAFamily() {
        assertTrue(FamilyRules.showsJoin(familyAllowed = false)); assertFalse(FamilyRules.showsJoin(familyAllowed = true))
    }

    @Test fun aDeviceUploadsAResultFileForTheOwnerWhoseTurnAsked() = runBlocking {
        MockWebServer().use { server ->
            val family = ImpoClient(server.url("/").toString(), StaticTokenProvider("t", "alice"), true, owner = familyId)
            var fallbacks = 0
            family.onOwnerUnavailable = { fallbacks++ }
            server.enqueue(MockResponse().setBody("""{"invocations":[{"invocationId":"i","toolCallId":"c","deviceId":"d","expiresAt":"2026-11-11T10:00:00Z","toolName":"t","input":{},"ownerId":"p1"}]}"""))
            val invocation = family.pendingDeviceInvocations("d").single()
            server.takeRequest()
            assertEquals("p1", invocation.ownerId)
            val forTurn = family.forOwner(invocation.ownerId)
            server.enqueue(MockResponse().setResponseCode(403).setBody("""{"error":{"code":"owner_unavailable","message":"Gone"}}"""))
            runCatching { forTurn.profile() }
            assertEquals("p1", server.takeRequest().getHeader(OWNER_HEADER))

            assertEquals(0, fallbacks)
            assertSame(family, family.forOwner(null)); assertSame(family, family.forOwner(familyId))
        }
    }

    @Test fun familyNamesAreTrimmedAndBounded() {
        assertEquals("Enter a name for your group.", familyNameError("   "))
        assertNull(familyNameError(" The Smiths "))
        assertNull(familyNameError("x".repeat(60)))
        assertEquals("Use at most 60 characters.", familyNameError("x".repeat(61)))
        assertEquals("Remove the unsupported character.", familyNameError("a\u0000b"))
        assertEquals("The Smiths", FamilyRules.validName("  The Smiths ")); assertNull(FamilyRules.validName(" "))
    }

    @Test fun errorsSayWhatToDo() {
        fun error(code: String, hasPersonal: Boolean = true) = familyError(ApiException(409, code, "Server words"), hasPersonal)
        assertEquals("A group can have up to 100 members and invites.", error("member_limit"))
        assertEquals("You're already in a group. Leave it before you join another.", error("already_in_family"))
        assertEquals("the server's words for the owner's Leave", "Server words", error("family_owner_cannot_leave"))
        assertEquals("Make another member the owner before leaving the group.", familyError(ApiException(409, "family_owner_cannot_leave", "", serverMessage = ""), true))
        assertEquals("Server words", familyError(ApiException(403, "family_owner_only", "Server words"), true))
        assertEquals("Only the group owner or an admin can do that.", familyError(ApiException(403, "family_owner_only", "HTTP 403", serverMessage = null), true))

        assertEquals("This group is no longer available.", error("owner_unavailable", hasPersonal = true))
        assertEquals("This group is no longer available.", error("owner_unavailable", hasPersonal = false))
        assertEquals("Server words", error("something_new"))
        assertEquals("Couldn't reach Impo. Check your connection and try again.", familyError(java.io.IOException("unexpected end of stream on http://10.0.2.2"), hasPersonal = true))
    }

    @Test fun theLostFamilyNoticeNeverSendsSomeoneWithOnlyAFamilyBackToPersonal() {
        val unsent = "Unsent work stays here. Retry or delete it from Groups."
        assertEquals("This group is no longer available.", lostFamilyNotice(unavailable = true, hasPersonal = true, waitingWork = false))
        assertEquals("This group is no longer available.", lostFamilyNotice(unavailable = true, hasPersonal = false, waitingWork = false))
        assertEquals("This group is no longer available. $unsent", lostFamilyNotice(unavailable = true, hasPersonal = false, waitingWork = true))
        assertEquals("This group is no longer available. $unsent", lostFamilyNotice(unavailable = true, hasPersonal = true, waitingWork = true))
        assertEquals(unsent, lostFamilyNotice(unavailable = false, hasPersonal = true, waitingWork = true))
        assertEquals(unsent, lostFamilyNotice(unavailable = false, hasPersonal = false, waitingWork = true))
        assertNull("Leaving with nothing waiting needs no notice", lostFamilyNotice(unavailable = false, hasPersonal = true, waitingWork = false))
        assertNull(lostFamilyNotice(unavailable = false, hasPersonal = false, waitingWork = false))
        assertFalse(FamilyText.unavailableWithoutPersonal.contains("Personal"))
    }

    @Test fun restoreKeepsOnlyAListedFamily() {
        val contexts = listOf(OwnerContext("p1", "personal", "Personal"), OwnerContext(familyId, "family", "Renamed", "member"))
        assertEquals("Renamed", restoredContext(familyId, contexts)?.name)
        assertNull(restoredContext(null, contexts))
        assertNull(restoredContext("other", contexts))
        assertNull(restoredContext("p1", contexts))
        assertNull(restoredContext(familyId, contexts.take(1)))
        assertEquals("Renamed", restoredContext(familyId.uppercase(), contexts)?.name)
    }

    @Test fun othersMessagesGoLeftWithTheirPictureAndName() {
        fun message(author: String?, role: String = "user") = ProtocolJson.decodeFromString(ConversationMessage.serializer(),
            """{"id":"m","role":"$role","sequence":1,"text":"Hi","status":"completed"${author?.let { ",\"author\":$it" } ?: ""}}""")

        assertNull(message(null).otherAuthor(null))
        val paid = message("""{"kind":"member","userId":"u2","name":"Bob","self":false,"pro":true}""")
        assertTrue(paid.otherAuthor(null)!!.pro)
        assertFalse(message("""{"kind":"member","name":"Former member","self":false,"pro":true}""").otherAuthor(null)!!.pro)
        assertFalse(message("""{"kind":"gadget","name":"Kitchen","self":false,"pro":true}""").otherAuthor(null)!!.pro)
        assertFalse(message("""{"name":"Bob","self":false,"pro":true}""").otherAuthor(ConversationAccess("owner"))!!.pro)
        assertEquals(OtherAuthor("Bob", "https://x/bob.png", gadget = false),
            message("""{"kind":"member","userId":"u2","name":"Bob","imageUrl":"https://x/bob.png","self":false}""").otherAuthor(null))
        assertEquals(OtherAuthor("Bob", null, gadget = false), message("""{"kind":"member","userId":"u2","name":"Bob","imageUrl":null,"self":false}""").otherAuthor(null))
        assertEquals(OtherAuthor("Bob", null, gadget = false), message("""{"kind":"member","userId":"u2","name":"Bob","imageUrl":" ","self":false}""").otherAuthor(null))

        assertNull(message("""{"kind":"member","userId":"u1","name":"Alice","imageUrl":"https://x/a.png","self":true}""").otherAuthor(null))
        assertEquals(OtherAuthor("", null, gadget = false, formerMember = true), message("""{"kind":"member","userId":null,"name":"","imageUrl":null,"self":false}""").otherAuthor(null))

        assertEquals(OtherAuthor("Kitchen", null, gadget = true), message("""{"kind":"gadget","pairingId":"p","name":"Kitchen","self":false}""").otherAuthor(null))
        assertEquals(OtherAuthor("", null, gadget = true), message("""{"kind":"gadget","pairingId":"p","name":" ","self":false}""").otherAuthor(null))

        assertNull(message("""{"kind":"member","userId":"u2","name":"Bob","self":false}""", role = "assistant").otherAuthor(null))

        assertNull(message("""{"name":"Ana","self":false}""").otherAuthor(null))
        assertEquals(OtherAuthor("Ana", null, gadget = false), message("""{"name":"Ana","self":false}""").otherAuthor(ConversationAccess("owner")))
        assertNull(message("""{"name":"Ana","self":true}""").otherAuthor(ConversationAccess("member")))

        assertNull(familyItemAuthor(null))
        assertNull(familyItemAuthor(MessageAuthor("Ana", false)))
        assertEquals("You", familyItemAuthor(MessageAuthor("Alice", true, "member", "u1")))
        assertEquals("Bob", familyItemAuthor(MessageAuthor("Bob", false, "member", "u2")))
        val task = ProtocolJson.decodeFromString(TaskSummary.serializer(),
            """{"taskId":"t","conversationId":"c","title":"T","status":"completed","createdAt":"2026-11-11T10:00:00Z","author":{"kind":"member","userId":"u2","name":"Bob","imageUrl":null,"self":false}}""")
        assertEquals("Bob", familyItemAuthor(task.author))

        assertEquals("Recorded by Bob", rewindRecordedBy(MessageAuthor("Bob", false, "member", "u2")))
        assertEquals("Recorded by Former member", rewindRecordedBy(MessageAuthor("", false, "member", null)))
        assertEquals("Recorded by Kitchen", rewindRecordedBy(MessageAuthor("Kitchen", false, "gadget", pairingId = "p")))
        assertNull(rewindRecordedBy(MessageAuthor("Alice", true, "member", "u1")))
        assertNull(rewindRecordedBy(null))
        assertNull(rewindRecordedBy(MessageAuthor("Ana", false)))
    }

    @Test fun copyAndInitials() {
        assertEquals("Delete this group?", FamilyText.dissolveTitle)
        assertEquals("Deletes everything in this group for everyone. You can't undo this.", FamilyText.dissolveWarning)
        assertEquals("Leave The Smiths?", FamilyText.leaveTitle("The Smiths"))
        assertEquals("You joined The Smiths.", FamilyText.joinedOffer("The Smiths"))

        assertEquals("Nobody in the group sees where you are", FamilyText.locationSharingDetail(false))
        assertEquals("Everyone in the group sees you on the map", FamilyText.locationSharingDetail(true))
        assertEquals("Memory", SettingsText.about("The Smiths")); assertEquals("Memory", SettingsText.about(null))
        assertEquals("Agent", SettingsText.agent("The Smiths")); assertEquals("Agent", SettingsText.agent(null))
        assertEquals("AS", personInitials(" Alice  Smith ")); assertEquals("B", personInitials("bob")); assertEquals("?", personInitials(" "))
        assertEquals("MJ", personInitials("Mary Jane Smith"))
        assertEquals("𠮷野", personInitials("𠮷田\u3000野口"))
        assertEquals("E\u0301M", personInitials("e\u0301lodie\u00a0muñoz"))
        assertEquals("Ⅱ7", personInitials("👩‍🔧 Ⅱ 7th"))
        assertEquals("?", personInitials("☀️ 🐝"))
        assertEquals("family", syncResourceForRead(listOf("family"), emptyMap()))
        assertEquals("familyInvites", syncResourceForRead(listOf("family", "invites"), emptyMap()))
    }

    @Test fun aTappedAlertSwitchesToItsContextFirst() {
        val personal = OwnerContext("p1", "personal", "Personal")
        val family = OwnerContext(familyId, "family", "The Smiths", "member")
        val both = listOf(personal, family)
        fun decide(owner: String?, active: String?, contexts: List<OwnerContext> = both) = pushContextDecision(owner, active, contexts, true, true)
        assertEquals(PushContextDecision.Open, decide(null, familyId))
        assertEquals(PushContextDecision.Open, decide(familyId, familyId))

        assertEquals(PushContextDecision.Open, decide(familyId.uppercase(), familyId))
        assertEquals(PushContextDecision.Switch(family), decide(familyId.uppercase(), null))
        assertEquals(PushContextDecision.Switch(family), decide(familyId, null))
        assertEquals(PushContextDecision.Switch(personal), decide("p1", familyId))
        assertEquals(PushContextDecision.Open, decide("p1", null))
        assertEquals(PushContextDecision.Drop, decide("gone", null))

        assertEquals(PushContextDecision.Open, pushContextDecision("p1", null, emptyList(), false, false))
        assertEquals(PushContextDecision.Wait, pushContextDecision("p1", familyId, emptyList(), false, false))
    }

    @Test fun aTappedAlertSwitchesFromTheKeptListAtOnceAndOnlyOnce() {
        val chensId = "9e8d7c6b-5a49-4382-9170-6f5e4d3c2b1a"
        val personal = OwnerContext("p1", "personal", "Personal")
        val smiths = OwnerContext(familyId, "family", "The Smiths", "member")
        val chens = OwnerContext(chensId, "family", "The Chens", "owner")
        val all = listOf(personal, smiths, chens)
        assertEquals("cold start: the kept list opens the Group at once", PushContextDecision.Switch(smiths),
            pushContextDecision(familyId, chensId, all, contextsRead = false, familyGate = null))
        assertEquals(PushContextDecision.Switch(smiths), pushContextDecision(familyId, null, all, contextsRead = false, familyGate = null))
        assertEquals(PushContextDecision.Switch(smiths), pushContextDecision(familyId, chensId, all, contextsRead = false, familyGate = true))
        assertEquals(PushContextDecision.Switch(personal), pushContextDecision("p1", chensId, all, contextsRead = false, familyGate = null))
        assertEquals(PushContextDecision.Wait, pushContextDecision(familyId, null, emptyList(), contextsRead = false, familyGate = null))
        assertEquals("a Group the kept list does not name waits for this launch's list, never opens here", PushContextDecision.Wait,
            pushContextDecision(familyId, chensId, listOf(personal, chens), contextsRead = false, familyGate = null))
        assertEquals(PushContextDecision.Wait, pushContextDecision(familyId, chensId, listOf(personal, chens), contextsRead = true, familyGate = null))
        assertEquals(PushContextDecision.Wait, pushContextDecision("p1", chensId, all, contextsRead = false, familyGate = null, personalOpen = false))
        assertEquals(PushContextDecision.Open, pushContextDecision(chensId, chensId, emptyList(), contextsRead = false, familyGate = null))
        assertEquals(PushContextDecision.Switch(smiths), pushContextDecision(familyId, chensId, all, contextsRead = true, familyGate = true))
        assertEquals(PushContextDecision.Drop, pushContextDecision(familyId, chensId, all, contextsRead = true, familyGate = true, switched = true))
        assertEquals(PushContextDecision.Open, pushContextDecision(familyId, familyId, all, contextsRead = false, familyGate = null, switched = true))
        assertEquals(PushContextDecision.Switch(smiths), pushContextDecision(familyId, chensId, all, contextsRead = true, familyGate = true, personalOpen = false))
        assertEquals(PushContextDecision.Drop, pushContextDecision("p1", chensId, all, contextsRead = true, familyGate = true, personalOpen = false))
    }

    @Test fun thisLaunchsAnswerReplacesTheKeptListAndARefusalEndsTheAlert() {
        val personal = OwnerContext("p1", "personal", "Personal")
        val kept = OwnerContext(familyId, "family", "The Smiths", "member")
        val renamed = kept.copy(name = "Smith Family")
        assertEquals(PushContextDecision.Switch(renamed), pushContextDecision(familyId, null, listOf(personal, renamed), contextsRead = true, familyGate = true))
        assertEquals("this launch's list without the Group: nothing opens", PushContextDecision.Drop,
            pushContextDecision(familyId, null, listOf(personal), contextsRead = true, familyGate = true))
        assertEquals("a stale kept entry: owner_unavailable moved the app back, the alert ends", PushContextDecision.Drop,
            pushContextDecision(familyId, null, listOf(personal, kept), contextsRead = false, familyGate = null, switched = true))
        assertEquals("the Family gate closed this launch: Personal opens it", PushContextDecision.Open,
            pushContextDecision(familyId, null, listOf(personal, kept), contextsRead = false, familyGate = false))
        assertEquals(PushContextDecision.Wait, pushContextDecision(familyId, "f9", listOf(personal, kept), contextsRead = false, familyGate = false))
    }

    @Test fun pushPayloadsCarryTheirOwner() {
        val base = mapOf("version" to "1", "category" to "family", "eventId" to "0b9a0f2e-6c2c-4f0a-9a43-55c1f1b0a001",
            "registrationId" to "0b9a0f2e-6c2c-4f0a-9a43-55c1f1b0a002", "targetId" to "0b9a0f2e-6c2c-4f0a-9a43-55c1f1b0a003", "expiresAt" to "2030-01-01T00:00:00Z")
        assertNull(PushRoute.parse(base)!!.ownerId)
        assertEquals(familyId, PushRoute.parse(base + ("ownerId" to familyId))!!.ownerId)
        assertNull(PushRoute.parse(base + ("ownerId" to "not-a-uuid"))!!.ownerId)
        assertTrue(NotificationPreferences().setting("family", false).let { !it.enabled("family") })
    }

    @Test fun outboxCountsOneOwnersWaitingMessages() = runBlocking {
        val directory = java.nio.file.Files.createTempDirectory("outbox").toFile()
        try {
            val store = FileConversationOutboxStore(directory)
            val family = "alice|owner:$familyId"
            store.save(OutboxEntry(PendingMessage(family, MessageCommand.create("Milk"))))
            store.save(OutboxEntry(PendingMessage(family, MessageCommand.create("Eggs"), taskId = "t1")))
            store.save(OutboxEntry(PendingMessage("alice", MessageCommand.create("Mine"))))
            assertEquals(2, store.count(family))
            assertEquals(1, store.count("alice"))
            store.deleteAccount(family)
            assertEquals(0, store.count(family)); assertEquals(1, store.count("alice"))
        } finally { directory.deleteRecursively() }
    }

    @Test fun createIsSentOnANewConnectionAfterTheServerClosedAPooledOne() = runBlocking {
        MockWebServer().use { server ->
            val group = ImpoClient(server.url("/").toString(), StaticTokenProvider("t", "alice"), true, owner = familyId)
            server.enqueue(MockResponse().setBody("""{"family":$familyJson}""").setSocketPolicy(SocketPolicy.DISCONNECT_AT_END))
            assertNotNull(group.family().family)
            server.enqueue(MockResponse().setResponseCode(201).setBody("""{"family":$familyJson}"""))
            val created = group.personal().createFamily("Android Alignment QA")
            assertEquals(familyId, created.id)

            assertEquals("GET", server.takeRequest(2, TimeUnit.SECONDS)?.method)
            val create = requireNotNull(server.takeRequest(2, TimeUnit.SECONDS))
            assertEquals("POST", create.method); assertEquals("/api/v1/family", create.path)
            assertEquals("Android Alignment QA", body(create)["name"]!!.jsonPrimitive.content)
            assertNull(create.getHeader(OWNER_HEADER))
            assertEquals(0, create.sequenceNumber)
            assertEquals(2, server.requestCount)
        }
    }

    @Test fun aLostCreateAnswerIsNotSentAgain() = runBlocking {
        MockWebServer().use { server ->
            val client = ImpoClient(server.url("/").toString(), StaticTokenProvider("t", "alice"), true)
            server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.DISCONNECT_AFTER_REQUEST))
            server.enqueue(MockResponse().setResponseCode(201).setBody("""{"family":$familyJson}"""))
            val failure = runCatching { client.createFamily("The Smiths") }.exceptionOrNull()
            assertTrue(failure is IOException && failure !is ApiException)
            assertEquals(1, server.requestCount)
            assertEquals("/api/v1/family", server.takeRequest(2, TimeUnit.SECONDS)?.path)
        }
    }
}

package ai.impo.client

import ai.impo.*

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.SocketPolicy
import org.junit.Assert.*
import org.junit.Test
import java.io.IOException
import java.time.Instant
import java.util.concurrent.TimeUnit

class FamilyEverydayTest {
    @get:org.junit.Rule val translations: org.junit.rules.TestRule = ai.impo.TestAppCatalog()
    private val familyId = "7b0f4d36-5b8a-4f53-9d1e-0c4c2b8b9a11"
    private fun error(status: Int, code: String) = MockResponse().setResponseCode(status).setBody("""{"error":{"code":"$code","message":"No.","retryable":false}}""")

    @Test fun theCodeCheckSendsNoTokenAndRedeemDoes() = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setBody("""{"invite":{"family":{"ownerId":"$familyId","name":"The Chens","people":[{"name":"Mei"}]},"from":{"userId":"u1","name":"Mei"},"expiresAt":"2026-11-21T00:00:00Z"}}"""))
            val invite = checkInviteCode(server.url("/").toString(), "ABCD-EF23")
            assertEquals(familyId, invite.family.ownerId)
            assertEquals("The Chens", invite.family.name)
            assertEquals("Mei", invite.family.people.single().name)
            assertEquals("Mei", invite.from.displayName)
            assertEquals("2026-11-21T00:00:00Z", invite.expiresAt)
            val check = server.takeRequest()
            assertEquals("/api/v1/family/codes/check", check.path)
            assertEquals("""{"code":"ABCD-EF23"}""", check.body.readUtf8())
            assertNull(check.getHeader("Authorization")); assertNull(check.getHeader(OWNER_HEADER))
            server.enqueue(MockResponse().setBody("""{"family":{"id":"$familyId","name":"The Chens","role":"member","owner":{"userId":"u1","name":"Mei"}}}"""))
            val client = ImpoClient(server.url("/").toString(), StaticTokenProvider("t", "lin"), true)
            assertFalse(client.redeemInviteCode("ABCD-EF23").sharesLocation)
            val redeem = server.takeRequest()
            assertEquals("/api/v1/family/codes/redeem", redeem.path)
            assertEquals("""{"code":"ABCD-EF23"}""", redeem.body.readUtf8())
            assertEquals("Bearer t", redeem.getHeader("Authorization"))
            server.enqueue(error(409, "member_limit"))
            val full = runCatching { client.redeemInviteCode("ABCD-EF23") }.exceptionOrNull() as ApiException
            assertEquals("The Chens is full. Ask Mei to make room.", familyCodeError(full, hasPersonal = true, invite = invite))
            server.enqueue(error(404, "code_not_found"))
            val missing = runCatching { checkInviteCode(server.url("/").toString(), "ABCD-EF23") }.exceptionOrNull() as ApiException
            assertEquals("code_not_found", missing.code)
        }
    }

    @Test fun ownersReadEnsureAndResetTheirGroupCode() = runBlocking {
        MockWebServer().use { server ->
            val client = ImpoClient(server.url("/").toString(), StaticTokenProvider("t", "mei"), true).forOwner(familyId)
            server.enqueue(MockResponse().setBody("""{"code":null}"""))
            assertNull(client.familyCode())
            server.takeRequest().let {
                assertEquals("GET", it.method)
                assertEquals("/api/v1/family/code", it.path)
                assertEquals(familyId, it.getHeader(OWNER_HEADER))
                assertEquals("", it.body.readUtf8())
            }

            val initial = """{"code":{"value":"ABCD-EF23","link":"https://impo.ai/join/ABCD-EF23","expiresAt":"2026-12-10T00:00:00Z"}}"""
            repeat(2) {
                server.enqueue(MockResponse().setBody(initial))
                assertEquals(GroupCode("ABCD-EF23", "https://impo.ai/join/ABCD-EF23", "2026-12-10T00:00:00Z"), client.ensureFamilyCode())
                server.takeRequest().let { request ->
                    assertEquals("POST", request.method)
                    assertEquals("/api/v1/family/code", request.path)
                    assertEquals(familyId, request.getHeader(OWNER_HEADER))
                    assertEquals("{}", request.body.readUtf8())
                }
            }
            server.enqueue(MockResponse().setBody(initial.replace("ABCD-EF23", "WXYZ-2345")))
            assertEquals("https://impo.ai/join/WXYZ-2345", client.resetFamilyCode().link)
            server.takeRequest().let {
                assertEquals("POST", it.method)
                assertEquals("/api/v1/family/code/reset", it.path)
                assertEquals("{}", it.body.readUtf8())
                assertEquals(familyId, it.getHeader(OWNER_HEADER))
            }
        }
    }

    @Test fun ensureGroupCodeRecoversAClosedConnectionAndDecodesTheFixtureResponse() = runBlocking {
        MockWebServer().use { server ->
            val smiths = "7d1f0e2a-3b4c-4d5e-8f60-718293a4b5c6"
            val client = ImpoClient(server.url("/").toString(), StaticTokenProvider("instant-dev-alice", "alice"), true, owner = smiths)
            val fixture = """{"code":{"value":"KMTQ-7H2C","link":"https://impo.ai/join/KMTQ-7H2C","expiresAt":"2026-12-10T13:37:49.832Z"}}"""
            server.enqueue(MockResponse().setBody(fixture))
            assertNotNull(client.familyCode())
            assertEquals("GET", server.takeRequest(2, TimeUnit.SECONDS)?.method)

            server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.DISCONNECT_AFTER_REQUEST))
            server.enqueue(MockResponse().setHeader("Content-Type", "application/json").setBody(fixture))
            val code = client.forOwner(smiths).ensureFamilyCode()
            assertEquals(GroupCode("KMTQ-7H2C", "https://impo.ai/join/KMTQ-7H2C", "2026-12-10T13:37:49.832Z"), code)
            assertEquals(Instant.ofEpochMilli(1796909869832L), familyInstant(code.expiresAt))

            val requests = List(2) { requireNotNull(server.takeRequest(2, TimeUnit.SECONDS)) }
            assertTrue(requests.first().sequenceNumber > 0)
            for (request in requests) {
                assertEquals("POST", request.method)
                assertEquals("/api/v1/family/code", request.path)
                assertEquals(smiths, request.getHeader(OWNER_HEADER))
                assertEquals("Bearer instant-dev-alice", request.getHeader("Authorization"))
                assertEquals("{}", request.body.readUtf8())
            }
        }
    }

    @Test fun aLostResetResponseDoesNotSendAnotherReset() = runBlocking {
        MockWebServer().use { server ->
            val client = ImpoClient(server.url("/").toString(), StaticTokenProvider("t", "alice"), true, owner = familyId)
            server.enqueue(MockResponse().setBody("""{"code":null}"""))
            assertNull(client.familyCode())
            server.takeRequest(2, TimeUnit.SECONDS)

            server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.DISCONNECT_AFTER_REQUEST))
            server.enqueue(error(503, "unexpected_second_reset"))
            val failure = runCatching { client.resetFamilyCode() }.exceptionOrNull()
            assertTrue(failure is IOException)
            assertEquals(2, server.requestCount)
            assertEquals("/api/v1/family/code/reset", server.takeRequest(2, TimeUnit.SECONDS)?.path)
        }
    }

    @Test fun automaticCopiesMustBeRecognizableInvites() {
        for (text in listOf("https://impo.ai/join/abcd-ef23", "应诺邀请码 ABCD-EF23 https://impo.ai/join/ABCD-EF23", "Impo invite code ABCD-EF23"))
            assertEquals("ABCD-EF23", FamilyEverydayRules.copiedInvite(text))
        for (text in listOf("BACKPACK", "ABCD-EF23", "some code ABCD-EF23", "important code ABCD-EF23", "impossible ABCD-EF23", "impo abcd-ef23", "https://evil.test/join/ABCD-EF23", "https://impo.ai/join/ABCD-EF21"))
            assertNull(text, FamilyEverydayRules.copiedInvite(text))
    }

    @Test fun onlyCurrentMembershipInTheExactGroupSuppressesAValidCopiedInvite() = runBlocking {
        val invite = CodeInvite(CodeInviteFamily("The Chens", ownerId = familyId), FamilyPerson("u1", "Mei"), "2099-01-01T00:00:00Z")
        assertSame(invite, checkedCopiedInvite(check = { invite }))
        assertSame(invite, checkedCopiedInvite(check = { invite }, contexts = {
            listOf(OwnerContext("other-group", "family", "The Chens"))
        }))
        assertNull(checkedCopiedInvite(check = { invite }, contexts = {
            listOf(OwnerContext(familyId.uppercase(), "family", "New Group Name"))
        }))
        val legacy = invite.copy(family = invite.family.copy(ownerId = null))
        assertNull(checkedCopiedInvite(check = { legacy }, contexts = { emptyList() }))
        assertSame(legacy, checkedCopiedInvite(check = { legacy }))
    }

    @Test fun copiedInviteCheckSilentlyIgnoresRefusalsAndOfflineFailures() = runBlocking {
        for ((status, code) in listOf(400 to "invalid_code", 404 to "code_not_found", 410 to "code_expired", 410 to "code_used")) {
            assertNull(checkedCopiedInvite(
                check = { throw ApiException(status, code, "No.") },
                contexts = { throw AssertionError("A refused code needs no membership check") },
            ))
        }
        assertNull(checkedCopiedInvite(check = { throw IOException("offline") }))
        val invite = CodeInvite(CodeInviteFamily("The Chens", ownerId = familyId), FamilyPerson("u1"), "2099-01-01T00:00:00Z")
        assertNull(checkedCopiedInvite(check = { invite }, contexts = { throw IOException("offline") }))
        val cancelled = CancellationException("account closed")
        assertSame(cancelled, runCatching { checkedCopiedInvite(check = { throw cancelled }) }.exceptionOrNull())
    }

    @Test fun playReferrerUsesOnlyOneValidJoinParameter() {
        assertEquals("ABCD-EF23", FamilyEverydayRules.installReferrerCode("join=ABCD-EF23"))
        assertEquals("ABCD-EF23", FamilyEverydayRules.installReferrerCode("utm_source=invite&join=abcd%2Def23"))
        for (text in listOf("", "utm_source=ABCD-EF23", "join=ABCD-EF21", "join=%ZZ", "join=ABCD-EF23&join=WXYZ-2345", "join%3DABCD-EF23"))
            assertNull(text, FamilyEverydayRules.installReferrerCode(text))
    }

    @Test fun everyFocusChecksReferrerOnceThenReadsEachNewCopyOnce() {
        assertEquals(CopiedInviteAction.Skip, copiedInviteAction(false, false, null, 5, null))
        assertEquals(CopiedInviteAction.Referrer, copiedInviteAction(true, false, null, 5, null))
        assertEquals(CopiedInviteAction.Skip, copiedInviteAction(false, true, "ABCD-EF23", 5, null))
        assertEquals(CopiedInviteAction.Open("ABCD-EF23"), copiedInviteAction(true, true, "ABCD-EF23", 5, null))
        assertEquals(CopiedInviteAction.Clipboard(5), copiedInviteAction(true, true, null, 5, null))
        assertEquals(CopiedInviteAction.Clipboard(7), copiedInviteAction(true, true, null, 7, 5))
        assertEquals(CopiedInviteAction.Skip, copiedInviteAction(true, true, null, 5, 5))
        assertEquals(CopiedInviteAction.Skip, copiedInviteAction(true, true, null, null, 5))
        assertEquals(CopiedInviteAction.Skip, copiedInviteAction(true, true, null, null, null))
    }

    @Test fun codeRules() {
        assertEquals("ABCD-EF23", FamilyEverydayRules.normalizedCode(" abcd ef23 "))
        assertNull("I, L, O, 0 and 1 aren't in codes", FamilyEverydayRules.normalizedCode("ABCD-EF2I"))
        assertEquals("ABCD-E", FamilyEverydayRules.codeFieldText("abcde"))

        var field = ""
        for (letter in "KMTQ7H2C") {
            val edit = FamilyEverydayRules.codeEdit(field, field + letter, field.length + 1, field.length + 1)
            assertEquals(edit.letters.length, edit.start)
            field = edit.letters
        }
        assertEquals("KMTQ7H2C", field)

        assertEquals(FamilyEverydayRules.CodeEdit("KMTQ", 4, 4), FamilyEverydayRules.codeEdit("KMTQ", "KMTQ-", 5, 5))
        assertEquals(FamilyEverydayRules.CodeEdit("KMTQ7", 5, 5), FamilyEverydayRules.codeEdit("KMTQ", "kmtq7", 5, 5))
        assertEquals(FamilyEverydayRules.CodeEdit("KMTQ", 2, 2), FamilyEverydayRules.codeEdit("KMTQ", "KMOTQ", 3, 3))

        assertEquals(FamilyEverydayRules.CodeEdit("KMXTQ7H2", 3, 3), FamilyEverydayRules.codeEdit("KMTQ7H2", "KMXTQ7H2", 3, 3))
        assertEquals(FamilyEverydayRules.CodeEdit("KMQ7H2C", 2, 2), FamilyEverydayRules.codeEdit("KMTQ7H2C", "KMQ7H2C", 2, 2))

        assertEquals("KMTQ7H2C", FamilyEverydayRules.codeEdit("KMTQ7H2C", "KMTQ7H2CA", 9, 9).letters)

        assertEquals(FamilyEverydayRules.CodeEdit("KMTQ7H2C", 8, 8), FamilyEverydayRules.codeEdit("", "kmtq-7h2c", 9, 9))
        assertEquals(FamilyEverydayRules.CodeEdit("KMTQ7H2C", 8, 8), FamilyEverydayRules.codeEdit("", "Your code: KMTQ-7H2C (expires Friday)", 37, 37))

        assertEquals(4, FamilyEverydayRules.codeDrawnOffset(4, 8))
        assertEquals(6, FamilyEverydayRules.codeDrawnOffset(5, 8))
        assertEquals(9, FamilyEverydayRules.codeDrawnOffset(8, 8))
        assertEquals(4, FamilyEverydayRules.codeDrawnOffset(4, 4))
        assertEquals(4, FamilyEverydayRules.codeLetterOffset(5, 8))
        assertEquals(5, FamilyEverydayRules.codeLetterOffset(6, 8))
        assertEquals(8, FamilyEverydayRules.codeLetterOffset(9, 8))
        assertEquals("ABCD-EF23", FamilyEverydayRules.codeIn("Mei invited you. Code: abcd-ef23. See you soon"))

        assertEquals(FamilyEverydayRules.CodeEdit("KMTQ7H2C", 8, 8), FamilyEverydayRules.codeEdit("", "Tap to join: https://impo.ai/join/KMTQ-7H2C", 44, 44))
        assertEquals("That code doesn't match an invite. Check it against your invite.", familyCodeError(ApiException(404, "code_not_found", "x"), hasPersonal = true))
    }

    @Test fun inviteLinks() {
        assertEquals("ABCD-EF23", FamilyEverydayRules.inviteCode("https://impo.ai/join/ABCD-EF23"))
        assertEquals("ABCD-EF23", FamilyEverydayRules.inviteCode("https://www.impo.ai/join/abcdef23"))
        assertEquals("ABCD-EF23", FamilyEverydayRules.inviteCode("ai.impo://join?code=ABCD-EF23"))
        assertEquals("ABCD-EF23", FamilyEverydayRules.inviteCode("ai.impo://join?x=1&code=abcd%2Def23"))
        assertNull("another host", FamilyEverydayRules.inviteCode("https://evil.example/join/ABCD-EF23"))
        assertNull("plain http", FamilyEverydayRules.inviteCode("http://impo.ai/join/ABCD-EF23"))
        assertNull("another path", FamilyEverydayRules.inviteCode("https://impo.ai/join/ABCD-EF23/more"))
        assertNull("not a code", FamilyEverydayRules.inviteCode("https://impo.ai/join/BACKPACK1"))
        assertNull(FamilyEverydayRules.inviteCode("ai.impo://share"))
        assertEquals("ABCD-EF23", FamilyEverydayRules.inviteIn("Alice invited you. Tap to join: https://impo.ai/join/ABCD-EF23\n"))

    }

    @Test fun inviteTextCarriesOneLinkAndASeparateReusableCode() {
        val code = GroupCode("ABCD-EF23", "https://impo.ai/join/ABCD-EF23", "2026-12-10T00:00:00Z")
        val text = FamilyText.inviteMessage("The Smiths", code)
        assertEquals("Download or open Impo\nhttps://impo.ai/join/ABCD-EF23\nJoin “The Smiths” with code ABCD-EF23", text)
        assertEquals(code.value, FamilyEverydayRules.copiedInvite(text))
    }

    @Test fun familyReadsAreSyncResources() {
        assertEquals(FAMILY_RESOURCE, syncResourceForRead(listOf("family"), emptyMap()))
        assertNull("the albums of the earlier layout are gone", syncResourceForRead(listOf("family", "albums"), emptyMap()))
    }
}



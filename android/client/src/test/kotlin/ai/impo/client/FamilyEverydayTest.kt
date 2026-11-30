package ai.impo.client

import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.*
import org.junit.Test

/** Invite codes and invite links (contracts/family-everyday.md); the same cases as iOS FamilyEverydayTests. */
class FamilyEverydayTest {
    private val familyId = "7b0f4d36-5b8a-4f53-9d1e-0c4c2b8b9a11"
    private fun error(status: Int, code: String) = MockResponse().setResponseCode(status).setBody("""{"error":{"code":"$code","message":"No.","retryable":false}}""")

    @Test fun theCodeCheckSendsNoTokenAndRedeemDoes() = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setBody("""{"invite":{"family":{"name":"The Chens","people":[{"name":"Mei"}]},"from":{"userId":"u1","name":"Mei"},"email":"lin@example.com","expiresAt":"2026-11-21T00:00:00Z"}}"""))
            val invite = checkInviteCode(server.url("/").toString(), "ABCD-EF23")
            assertEquals("The Chens", invite.family.name)
            val check = server.takeRequest()
            assertEquals("/api/v1/family/codes/check", check.path)
            assertNull(check.getHeader("Authorization")); assertNull(check.getHeader(OWNER_HEADER))
            server.enqueue(MockResponse().setBody("""{"family":{"id":"$familyId","name":"The Chens","role":"member","owner":{"userId":"u1","name":"Mei"}}}"""))
            ImpoClient(server.url("/").toString(), StaticTokenProvider("t", "lin"), true).redeemInviteCode("ABCD-EF23")
            assertEquals("Bearer t", server.takeRequest().getHeader("Authorization"))
            server.enqueue(error(404, "code_not_found"))
            val missing = runCatching { checkInviteCode(server.url("/").toString(), "ABCD-EF23") }.exceptionOrNull() as ApiException
            assertEquals("code_not_found", missing.code)
        }
    }

    @Test fun automaticCopiesMustBeRecognizableInvites() {
        for (text in listOf("https://impo.ai/join/abcd-ef23", "应诺邀请码 ABCD-EF23 https://impo.ai/join/ABCD-EF23", "Impo invite code ABCD-EF23"))
            assertEquals("ABCD-EF23", FamilyEverydayRules.copiedInvite(text))
        for (text in listOf("BACKPACK", "ABCD-EF23", "some code ABCD-EF23", "important code ABCD-EF23", "impossible ABCD-EF23", "impo abcd-ef23", "https://evil.test/join/ABCD-EF23", "https://impo.ai/join/ABCD-EF21"))
            assertNull(text, FamilyEverydayRules.copiedInvite(text))
    }

    @Test fun playReferrerUsesOnlyOneValidJoinParameter() {
        assertEquals("ABCD-EF23", FamilyEverydayRules.installReferrerCode("join=ABCD-EF23"))
        assertEquals("ABCD-EF23", FamilyEverydayRules.installReferrerCode("utm_source=invite&join=abcd%2Def23"))
        for (text in listOf("", "utm_source=ABCD-EF23", "join=ABCD-EF21", "join=%ZZ", "join=ABCD-EF23&join=WXYZ-2345", "join%3DABCD-EF23"))
            assertNull(text, FamilyEverydayRules.installReferrerCode(text))
    }

    @Test fun firstFocusedWelcomeChecksReferrerBeforeClipboardAndConsumesOnce() {
        assertEquals(WelcomeInviteAction.Skip, welcomeInviteAction(false, false, false, null))
        assertEquals(WelcomeInviteAction.Referrer, welcomeInviteAction(true, false, false, null))
        assertEquals(WelcomeInviteAction.Skip, welcomeInviteAction(false, false, true, "ABCD-EF23"))
        assertEquals(WelcomeInviteAction.Open("ABCD-EF23"), welcomeInviteAction(true, false, true, "ABCD-EF23"))
        assertEquals(WelcomeInviteAction.Clipboard, welcomeInviteAction(true, false, true, null))
        // The app persists consumed before the clipboard read, even for non-invite text. Link, typing and join also consume it.
        for (focused in listOf(false, true)) for (checked in listOf(false, true)) for (referrer in listOf(null, "ABCD-EF23"))
            assertEquals(WelcomeInviteAction.Skip, welcomeInviteAction(focused, true, checked, referrer))
    }

    @Test fun codeRules() {
        assertEquals("ABCD-EF23", FamilyEverydayRules.normalizedCode(" abcd ef23 "))
        assertNull("I, L, O, 0 and 1 aren't in codes", FamilyEverydayRules.normalizedCode("ABCD-EF2I"))
        assertEquals("ABCD-E", FamilyEverydayRules.codeFieldText("abcde"))
        // Typing letter by letter, the fifth one too, keeps the order (the dash is only drawn).
        var field = ""
        for (letter in "KMTQ7H2C") {
            val edit = FamilyEverydayRules.codeEdit(field, field + letter, field.length + 1, field.length + 1)
            assertEquals(edit.letters.length, edit.start)
            field = edit.letters
        }
        assertEquals("KMTQ7H2C", field)
        // Typed with the dash, lowercase, or with a letter outside the alphabet: the same letters, cursor after them.
        assertEquals(FamilyEverydayRules.CodeEdit("KMTQ", 4, 4), FamilyEverydayRules.codeEdit("KMTQ", "KMTQ-", 5, 5))
        assertEquals(FamilyEverydayRules.CodeEdit("KMTQ7", 5, 5), FamilyEverydayRules.codeEdit("KMTQ", "kmtq7", 5, 5))
        assertEquals(FamilyEverydayRules.CodeEdit("KMTQ", 2, 2), FamilyEverydayRules.codeEdit("KMTQ", "KMOTQ", 3, 3))
        // Inserting and deleting in the middle keep the cursor after the same letters.
        assertEquals(FamilyEverydayRules.CodeEdit("KMXTQ7H2", 3, 3), FamilyEverydayRules.codeEdit("KMTQ7H2", "KMXTQ7H2", 3, 3))
        assertEquals(FamilyEverydayRules.CodeEdit("KMQ7H2C", 2, 2), FamilyEverydayRules.codeEdit("KMTQ7H2C", "KMQ7H2C", 2, 2))
        // Never more than 8 letters.
        assertEquals("KMTQ7H2C", FamilyEverydayRules.codeEdit("KMTQ7H2C", "KMTQ7H2CA", 9, 9).letters)
        // Pasting a code, or a whole message with one, keeps just the code.
        assertEquals(FamilyEverydayRules.CodeEdit("KMTQ7H2C", 8, 8), FamilyEverydayRules.codeEdit("", "kmtq-7h2c", 9, 9))
        assertEquals(FamilyEverydayRules.CodeEdit("KMTQ7H2C", 8, 8), FamilyEverydayRules.codeEdit("", "Your code: KMTQ-7H2C (expires Friday)", 37, 37))
        // The dash is drawn after the fourth letter; offsets map both ways.
        assertEquals(4, FamilyEverydayRules.codeDrawnOffset(4, 8))
        assertEquals(6, FamilyEverydayRules.codeDrawnOffset(5, 8))
        assertEquals(9, FamilyEverydayRules.codeDrawnOffset(8, 8))
        assertEquals(4, FamilyEverydayRules.codeDrawnOffset(4, 4))
        assertEquals(4, FamilyEverydayRules.codeLetterOffset(5, 8))
        assertEquals(5, FamilyEverydayRules.codeLetterOffset(6, 8))
        assertEquals(8, FamilyEverydayRules.codeLetterOffset(9, 8))
        assertEquals("ABCD-EF23", FamilyEverydayRules.codeIn("Mei invited you. Code: abcd-ef23. See you soon"))
        // A pasted share text with a link keeps the link's code.
        assertEquals(FamilyEverydayRules.CodeEdit("KMTQ7H2C", 8, 8), FamilyEverydayRules.codeEdit("", "Tap to join: https://impo.ai/join/KMTQ-7H2C", 44, 44))
        assertEquals("That code doesn't match an invite. Check it against your invite.", FamilyEverydayRules.message(ApiException(404, "code_not_found", "x"), hasPersonal = true))
        assertEquals("A group can have up to 10 members and invites.", FamilyEverydayRules.message(ApiException(409, "member_limit", "x"), hasPersonal = true))
    }

    @Test fun inviteLinks() {
        assertEquals("https://impo.ai/join/ABCD-EF23", FamilyEverydayRules.inviteLink("abcdef23"))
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
        val message = FamilyText.inviteMessage("Alice", "The Smiths", "ABCD-EF23", "Dec 2, 2026")
        assertTrue(message.startsWith("Alice invited you to join \u201CThe Smiths\u201D on Impo"))
        assertTrue(message.contains("Tap to join: https://impo.ai/join/ABCD-EF23"))
        assertTrue(message.contains("type ABCD-EF23."))
        assertTrue(message.endsWith("The code works once and is good until Dec 2, 2026."))
        assertTrue(FamilyText.inviteMessage(" ", "The Smiths", "ABCD-EF23", null).startsWith("You're invited to join"))
    }

    @Test fun familyReadsAreSyncResources() {
        assertEquals(FAMILY_RESOURCE, syncResourceForRead(listOf("family"), emptyMap()))
        assertNull("the albums of the earlier layout are gone", syncResourceForRead(listOf("family", "albums"), emptyMap()))
    }
}



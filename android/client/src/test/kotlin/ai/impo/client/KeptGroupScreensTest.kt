package ai.impo.client

import org.junit.Assert.*
import org.junit.Test
import java.time.Instant

class KeptGroupScreensTest {
    private val smiths = "0E7A1F44-0000-4000-8000-000000000001"
    private val hikers = "0e7a1f44-0000-4000-8000-000000000002"
    private val me = LookPerson("Alice", "https://cdn.example/alice.jpg", self = true)
    private val ben = LookPerson("Ben")
    private val kept = KeptSpaces().withFamily(smiths, "The Smiths", listOf(me, ben), 2)
    private fun family(id: String, name: String = "The Smiths", members: Int = 2) =
        Family(id, name, "owner", FamilyPerson("alice", "Alice", self = true), members)

    @Test fun anOpenGroupDrawsItsOpeningAtOnceFromWhatWasKept() {
        assertEquals(GroupOpening.Personal, groupOpening(null, null, familyLoaded = false))
        assertEquals("kept, not answered yet or the read failed", GroupOpening.Group, groupOpening(smiths, null, familyLoaded = false))
        val shown = keptGroup(smiths, "The Smiths", "owner", kept)
        assertEquals(KeptGroup("The Smiths", listOf(me, ben), 2, owner = true), shown)
    }

    @Test fun theAnswerReplacesWhatWasKept() {
        assertEquals(GroupOpening.Group, groupOpening(smiths, family(smiths.lowercase()), familyLoaded = true))
        val renamed = kept.withFamily(smiths, "Smith family", listOf(me, ben, LookPerson("Cleo")), 3)
        assertEquals(KeptGroup("Smith family", listOf(me, ben, LookPerson("Cleo")), 3, owner = false), keptGroup(smiths, null, "member", renamed))
        assertEquals("the context's newer name wins", "Smith family", keptGroup(smiths, "Smith family", "owner", kept)?.name)
    }

    @Test fun aRefusalOrAnAnswerWithoutTheGroupClearsIt() {
        assertEquals("answered without the open Group", GroupOpening.Gone, groupOpening(smiths, null, familyLoaded = true))
        assertEquals("answered with another Group", GroupOpening.Gone, groupOpening(smiths, family(hikers), familyLoaded = true))
        val left = kept.withContexts(listOf(OwnerContext(hikers, "family", "Hikers")))
        assertNull("a Group no longer listed keeps no look", left.family(smiths))
        assertEquals(KeptGroup("The Smiths", emptyList(), null, owner = true), keptGroup(smiths, "The Smiths", "owner", left))
        assertNull("nothing names it", keptGroup(smiths, null, "owner", left))
    }

    @Test fun anotherSpaceNeverDrawsThisGroupsLook() {
        assertNull(keptGroup(null, null, null, kept))
        assertEquals(KeptGroup("Hikers", emptyList(), null, owner = false), keptGroup(hikers, "Hikers", "member", kept))
        assertNull("another account's spaces are another KeptSpaces", keptGroup(smiths, null, "owner", KeptSpaces()))
        val unread = KeptSpaces().withFamily(smiths, "The Smiths")
        assertEquals("a name alone has no faces or count", KeptGroup("The Smiths", emptyList(), null, owner = true), keptGroup(smiths, null, "owner", unread))
    }

    private val now = Instant.parse("2026-12-05T10:00:00Z")
    private val code = GroupCode("ABCD-EFGH", "https://impo.ai/join/ABCD-EFGH", "2026-12-12T10:00:00.000Z")

    @Test fun aKeptCodeShowsAtOnceUntilItsExpiry() {
        val codes = KeptInviteCodes()
        assertNull(codes.shown("acct-a", smiths, now))
        codes.keep("acct-a", smiths, code)
        assertEquals(code, codes.shown("acct-a", smiths, now))
        assertEquals("the Group id's case does not matter", code, codes.shown("acct-a", smiths.lowercase(), now))
        assertNull("at its expiry", codes.shown("acct-a", smiths, Instant.parse("2026-12-12T10:00:00Z")))
        assertNull("an expired code is dropped", codes.shown("acct-a", smiths, now))
        codes.keep("acct-a", smiths, code.copy(expiresAt = "soon"))
        assertNull("an unreadable expiry never shows", codes.shown("acct-a", smiths, now))
        codes.keep("acct-a", smiths, code.copy(link = "https://impo.ai/join/JKLM-NPQR"))
        assertNull("a mismatched link never shows", codes.shown("acct-a", smiths, now))
    }

    @Test fun aKeptCodeOutlivesTheProcessUntilSignOut() {
        val file = java.io.File(kotlin.io.path.createTempDirectory("invite-codes").toFile(), "codes.json")
        KeptInviteCodes(file).keep("acct-a", smiths, code)
        val restarted = KeptInviteCodes(file)
        assertEquals(code, restarted.shown("acct-a", smiths, now))
        restarted.forget("acct-a")
        assertNull("signing out drops the account's codes", KeptInviteCodes(file).shown("acct-a", smiths, now))
        file.parentFile.deleteRecursively()
    }

    @Test fun aDifferentAnswerReplacesTheKeptCode() {
        val codes = KeptInviteCodes()
        codes.keep("acct-a", smiths, code)
        val reset = GroupCode("JKLM-NPQR", "https://impo.ai/join/JKLM-NPQR", "2026-12-12T11:00:00.000Z")
        codes.keep("acct-a", smiths, reset)
        assertEquals(reset, codes.shown("acct-a", smiths, now))
    }

    @Test fun aRefusalClearsTheKeptCode() {
        val codes = KeptInviteCodes()
        codes.keep("acct-a", smiths, code)
        codes.refused("acct-a", smiths)
        assertNull(codes.shown("acct-a", smiths, now))
        assertTrue(refusesKeptState(ApiException(401, "unauthorized", "Sign in again.")))
        assertTrue(refusesKeptState(ApiException(403, "forbidden", "Not allowed.")))
        assertTrue(refusesKeptState(ApiException(409, "owner_unavailable", "Not in this group.")))
        assertTrue(refusesKeptState(ApiException(404, "not_found", "No such group.")))
        assertFalse("a server failure is not an answer", refusesKeptState(ApiException(503, "unavailable", "Try again.", retryable = true)))
        assertFalse("nor is a lost connection", refusesKeptState(java.io.IOException("offline")))
        assertFalse(refusesKeptState(ProtocolException("bad body")))
    }

    @Test fun aCodeStaysWithItsAccountAndGroup() {
        val codes = KeptInviteCodes()
        codes.keep("acct-a", smiths, code)
        assertNull("another account", codes.shown("acct-b", smiths, now))
        assertNull("another Group", codes.shown("acct-a", hikers, now))
        codes.refused("acct-b", smiths)
        assertEquals("another account's refusal leaves it", code, codes.shown("acct-a", smiths, now))
    }
}

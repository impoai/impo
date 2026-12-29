package ai.impo.client

import org.junit.Assert.*
import org.junit.Test

/** Who may use the one Invite screen, before and after `GET /family` answers (as iOS `groupForInvite`/`canInvite`). */
class GroupInviteTest {
    private val cedar = "0E7A1F44-0000-4000-8000-000000000003"
    private val smiths = "0e7a1f44-0000-4000-8000-000000000001"
    private val me = FamilyPerson("alice", "Alice", self = true)
    private val kept = KeptSpaces().withFamily(cedar, "Cedar QA", listOf(LookPerson("Alice", self = true), LookPerson("Ben")), 2)
    private fun read(id: String = cedar.lowercase(), role: String = "owner", members: Int = 2) = Family(id, "Cedar QA", role, me, members)
    private fun open(family: Family? = null, loaded: Boolean = false, role: String? = "owner", name: String? = "Cedar QA",
        spaces: KeptSpaces = kept, contexts: List<OwnerContext> = emptyList(), contextsRead: Boolean = false, visible: Boolean = true, owner: String? = cedar) =
        inviteGroup(owner, name, role, family, loaded, spaces, contexts, contextsRead, visible, me)

    @Test fun anOwnerInvitesFromTheKeptGroupBeforeTheRosterAnswers() {
        assertEquals(Family(cedar, "Cedar QA", "owner", me, 2), open())
        val created = KeptSpaces().withFamily(cedar, "Cedar QA", listOf(LookPerson("Alice", self = true)), 1)
        assertEquals("right after Create, from the created Group's look", 1, open(spaces = created)?.members)
        assertEquals("the open space's newer name", "Cedar", open(name = "Cedar")?.name)
        assertEquals("the look's name when the space has none", "Cedar QA", open(name = null)?.name)
    }

    @Test fun theReadGroupDecidesOnceItAnswered() {
        val answered = read(members = 3)
        assertSame(answered, open(family = answered, loaded = true))
        assertNull("a member never invites", open(family = read(role = "member"), loaded = true))
        assertNull("answered without the open Group", open(family = null, loaded = true))
        assertNull("answered with another Group", open(family = read(id = smiths), loaded = true))
    }

    @Test fun membersAndRefusedGroupsCannotInvite() {
        assertNull("a member's kept space", open(role = "member"))
        assertNull("no role kept", open(role = null))
        assertEquals("the listed role stands in", cedar, open(role = null, contexts = listOf(OwnerContext(cedar, "family", "Cedar QA", "owner")))?.id)
        assertNull("listed as a member", open(contexts = listOf(OwnerContext(cedar, "family", "Cedar QA", "member"))))
        assertNull("no longer listed", open(contexts = listOf(OwnerContext(smiths, "family", "The Smiths", "owner")), contextsRead = true))
        assertNull("the Family gate is closed", open(visible = false))
        assertNull("Personal", open(owner = null))
    }

    @Test fun anAdminInvitesLikeTheOwner() {
        assertEquals("kept as an admin", Family(cedar, "Cedar QA", "admin", me, 2), open(role = "admin"))
        assertEquals("listed as an admin", cedar, open(role = null, contexts = listOf(OwnerContext(cedar, "family", "Cedar QA", "admin")))?.id)
        val answered = read(role = "admin")
        assertSame(answered, open(family = answered, loaded = true))
        assertTrue(mayInvite(answered.id, answered, open = null))
    }

    @Test fun anUnknownNameOrCountWaitsForTheRead() {
        assertNull("nothing names it", open(name = null, spaces = KeptSpaces()))
        assertNull("its people count was never read", open(spaces = KeptSpaces().withFamily(cedar, "Cedar QA")))
    }

    @Test fun theInviteScreenStaysOnlyWhileTheReaderMayInvite() {
        val group = read().id
        assertTrue("the Personal page's read Group", mayInvite(group, read(), open = null))
        assertFalse("the read Group says member", mayInvite(group, read(role = "member"), open = read()))
        assertTrue("kept, not read yet", mayInvite(group, null, open = Family(cedar, "Cedar QA", "owner", me, 2)))
        assertFalse("another Group is open", mayInvite(group, null, open = Family(smiths, "The Smiths", "owner", me, 2)))
        assertFalse("nothing allows it", mayInvite(group, null, open = null))
    }

    @Test fun createOpensInviteBeforeTheContextsAnswerAgain() {
        val personal = OwnerContext("me", "personal", "Personal")
        val read = listOf(personal, OwnerContext(smiths, "family", "The Smiths", "member"))
        val created = read(members = 1)
        val looks = KeptSpaces().withContexts(read).withFamily(cedar, "Cedar QA", listOf(LookPerson("Alice", self = true)), 1).withAdmitted(created)
        assertNull("before: the read list does not list the new Group yet", open(spaces = looks, contexts = read, contextsRead = true))
        val listed = admittedContexts(read, created)
        assertEquals(OwnerContext(created.id, "family", "Cedar QA", "owner"), listed.last())
        assertEquals("the Invite screen opens at once, from the created Group", Family(cedar, "Cedar QA", "owner", me, 1),
            open(spaces = looks, contexts = listed, contextsRead = true))
        assertEquals("the kept list, which the new space opens with, lists it too", listed, looks.contexts)
        assertEquals("The Smiths keeps its look", "The Smiths", looks.family(smiths)?.name)
        assertSame("listed already: unchanged", listed, admittedContexts(listed, created))
        assertEquals("a list never read stays empty", emptyList<OwnerContext>(), admittedContexts(emptyList(), created))
        assertEquals(KeptSpaces(), KeptSpaces().withAdmitted(created))
    }
}

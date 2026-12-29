package ai.impo.client

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.*
import org.junit.Test

class GroupPermissionsTest {
    private val group = "6f1b8c2e-1d3a-4c5b-9e7f-0a1b2c3d4e5f"
    private val owner = FamilyPerson("sam", "Sam")
    private fun family(role: String) = Family(group, "The Chens", role, owner, members = 3)
    private fun context(role: String?) = OwnerContext(group, "family", "The Chens", role)
    private val mine = MessageAuthor("Alice", self = true, kind = "member", userId = "alice")
    private val theirs = MessageAuthor("Bob", self = false, kind = "member", userId = "bob")

    @Test fun personalEditsEverything() {
        val personal = GroupPermissions.of(null, family("member"), listOf(context("member")), KeptSpaces())
        assertTrue(personal.editsAgent)
        assertTrue(personal.editsOwnItem(null))
        assertTrue(personal.managesItem(theirs))
    }

    @Test fun aMemberEditsOnlyTheirOwnItemsAndNoImpoSettings() {
        val member = GroupPermissions.of(group, null, listOf(context("member")), KeptSpaces())
        assertFalse(member.editsAgent)
        assertTrue(member.editsOwnItem(mine))
        assertTrue(member.managesItem(mine))
        assertFalse(member.editsOwnItem(theirs))
        assertFalse(member.managesItem(theirs))
        assertFalse(member.managesItem(null))
    }

    @Test fun theOwnerManagesEveryItemButEditsOnlyTheirOwn() {
        val owner = GroupPermissions.of(group, null, listOf(context("owner")), KeptSpaces())
        assertTrue(owner.editsAgent)
        assertTrue(owner.managesItem(theirs))
        assertTrue(owner.managesItem(null))
        assertFalse(owner.editsOwnItem(theirs))
    }

    @Test fun anAdminManagesLikeTheOwner() {
        val admin = GroupPermissions.of(group, null, listOf(context("admin")), KeptSpaces())
        assertTrue(admin.editsAgent)
        assertTrue(admin.managesItem(theirs))
        assertFalse(admin.editsOwnItem(theirs))
        assertTrue("the read Group's role", GroupPermissions.of(group, family("admin"), emptyList(), KeptSpaces()).editsAgent)
        assertTrue(family("admin").isManager)
        assertTrue(context("admin").isManager)
        assertFalse(context("admin").isFamilyOwner)
        assertFalse(family("member").isManager)
    }

    @Test fun theFamilyReadComesBeforeTheContextsAndTheKeptList() {
        val kept = KeptSpaces(contexts = listOf(context("owner")))
        assertFalse(GroupPermissions.of(group.uppercase(), family("member"), listOf(context("owner")), kept).editsAgent)
        assertFalse(GroupPermissions.of(group, null, listOf(context("member")), kept).editsAgent)
        assertTrue(GroupPermissions.of(group, null, emptyList(), kept).editsAgent)
        assertFalse(GroupPermissions.of(group, null, emptyList(), KeptSpaces()).editsAgent)
    }

    @Test fun aTransferChangesTheRoleInTheContextList() {
        val personal = OwnerContext("alice", "personal", "Personal")
        val contexts = listOf(personal, context("owner"))
        val changed = contextsWithRole(contexts, family("member"))
        assertEquals(listOf(personal, context("member").copy(boosted = false)), changed)
        assertSame(changed, contextsWithRole(changed, family("member")))
        assertSame(contexts, contextsWithRole(contexts, Family("other", "Other", "member", owner)))
    }

    @Test fun boostChangesBothWaysWithoutChangingTheRoleOrOtherContextFields() {
        val personal = OwnerContext("alice", "personal", "Personal")
        val other = OwnerContext("other", "family", "Other", "owner", boosted = true)
        val message = SpaceLastMessage(id = "last", seq = 7, kind = "text", text = "Hello", createdAt = "2026-12-18T12:00:00Z")
        val listed = context("admin").copy(ownerId = group.uppercase(), name = "Cedar", lastActivityAt = message.createdAt,
            lastMessage = message, lastMessageListed = true, picture = GroupPicture("impo/hello", "forest"))
        for (boosted in listOf(true, false)) {
            val before = listed.copy(boosted = !boosted)
            val contexts = listOf(personal, other, before)
            val detail = family("admin").copy(boosted = boosted, boosts = if (boosted) 1 else 0)
            val changed = contextsWithRole(contexts, detail)
            assertEquals(listOf(personal, other, listed.copy(boosted = boosted)), changed)
            assertEquals(listOf(personal, other, before), contexts)
            assertSame(changed, contextsWithRole(changed, detail))
        }
    }

    @Test fun onlyAnActiveOtherMemberCanBecomeTheOwner() {
        val active = FamilyMember("m1", "active", person = FamilyPerson("bob", "Bob"))
        assertTrue(FamilyRules.canTransfer(active, family("owner")))
        assertFalse(FamilyRules.canTransfer(active, family("member")))
        assertFalse(FamilyRules.canTransfer(active.copy(status = "pending"), family("owner")))
        assertFalse(FamilyRules.canTransfer(active.copy(person = null), family("owner")))
        assertFalse(FamilyRules.canTransfer(active.copy(person = FamilyPerson("alice", "Alice", self = true)), family("owner")))
        assertFalse(FamilyRules.canTransfer(active.copy(role = "owner"), family("owner")))
        assertTrue("an admin can become the owner", FamilyRules.canTransfer(active.copy(role = "admin"), family("owner")))
        assertFalse("an admin never transfers", FamilyRules.canTransfer(active, family("admin")))
    }

    @Test fun managersSetAdminsOnOtherActiveMembersButOnlyTheOwnerTransfersOrDeletes() {
        val active = FamilyMember("m1", "active", person = FamilyPerson("bob", "Bob"))
        for (role in listOf("owner", "admin")) {
            assertTrue(role, FamilyRules.canSetAdmin(active, family(role)))
            assertTrue(role, FamilyRules.canSetAdmin(active.copy(role = "admin"), family(role)))
            assertTrue(role, FamilyRules.canRemove(active, family(role)))
            assertTrue(role, FamilyRules.canInvite(family(role)))
            assertFalse("never the owner", FamilyRules.canSetAdmin(active.copy(role = "owner"), family(role)))
            assertFalse("never the owner", FamilyRules.canRemove(active.copy(role = "owner"), family(role)))
            assertFalse("never a pending invite", FamilyRules.canSetAdmin(active.copy(status = "pending"), family(role)))
            assertFalse("never yourself", FamilyRules.canSetAdmin(active.copy(person = FamilyPerson("alice", "Alice", self = true)), family(role)))
        }
        assertFalse(FamilyRules.canSetAdmin(active, family("member")))
        assertFalse(FamilyRules.canRemove(active, family("member")))
        assertFalse(FamilyRules.canInvite(family("member")))
        assertTrue(FamilyRules.canDissolve(family("owner")))
        assertFalse(FamilyRules.canDissolve(family("admin")))
        assertFalse("the owner cannot leave", FamilyRules.canLeave(family("owner")))
        assertTrue("an admin can leave", FamilyRules.canLeave(family("admin")))
    }

    @Test fun setMemberRolePatchesTheMember(): Unit = runBlocking {
        MockWebServer().use { server ->
            val client = ImpoClient(server.url("/").toString(), StaticTokenProvider("token", "alice"), true).forOwner(group)
            server.enqueue(MockResponse().setResponseCode(200).setBody("""{"member":{"id":"m1","status":"active","role":"admin",
                "person":{"userId":"bob","name":"Bob","imageUrl":null,"self":false},"joinedAt":"2026-12-01T10:00:00Z"}}"""))
            val answer = client.setMemberRole("m1", FAMILY_ADMIN_ROLE)
            val request = server.takeRequest()
            assertEquals("PATCH", request.method)
            assertEquals("/api/v1/family/members/m1", request.path)
            assertEquals(group, request.getHeader("Impo-Owner"))
            assertEquals(buildJsonObject { put("role", "admin") }, Json.parseToJsonElement(request.body.readUtf8()))
            assertTrue(answer.isAdmin)
            assertEquals("Bob", answer.person?.name)
        }
    }

    @Test fun transferPostsTheMemberToTheGroupOwnersRoute(): Unit = runBlocking {
        MockWebServer().use { server ->
            val client = ImpoClient(server.url("/").toString(), StaticTokenProvider("token", "alice"), true).forOwner(group)
            server.enqueue(MockResponse().setResponseCode(200).setBody("""{"family":{"id":"$group","name":"The Chens","role":"member",
                "owner":{"userId":"bob","name":"Bob","imageUrl":null,"self":false},"members":3,"pending":0}}"""))
            val answer = client.transferFamily("m1")
            val request = server.takeRequest()
            assertEquals("POST", request.method)
            assertEquals("/api/v1/family/transfer", request.path)
            assertEquals(group, request.getHeader("Impo-Owner"))
            assertEquals("m1", Json.parseToJsonElement(request.body.readUtf8()).jsonObject["memberId"]?.jsonPrimitive?.content)
            assertEquals("member", answer?.role)
            assertEquals("Bob", answer?.owner?.name)
        }
    }
}

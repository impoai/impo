package ai.impo.client

import ai.impo.*

import org.junit.Assert.*
import org.junit.Test

class OwnerSwitchTest {
    @get:org.junit.Rule val translations: org.junit.rules.TestRule = ai.impo.TestAppCatalog()
    private val smiths = "7b0f4d36-5b8a-4f53-9d1e-0c4c2b8b9a11"
    private val lins = "0c4c2b8b-9a11-4f53-9d1e-7b0f4d365b8a"
    private val personal = OwnerContext("p1", "personal", "Personal")
    private val smithsContext = OwnerContext(smiths, "family", "The Smiths", "owner")
    private val linsContext = OwnerContext(lins, "family", "The Lins", "member")
    private fun person(name: String, self: Boolean = false, image: String? = null) = FamilyPerson("u-$name", name, image, self)
    private fun member(name: String, self: Boolean = false, pending: Boolean = false, image: String? = null) =
        FamilyMember("m-$name", if (pending) "pending" else "active", "member", if (pending) null else person(name, self, image))
    private val family = Family(smiths, "The Smiths", "owner", person("Alice", true), 3)
    private val invite = FamilyInvite("v1", FamilyInviteName("The Lins"), person("Mei"))

    @Test fun theSwitchDrawsOnlyTheOpenSpacesOwnLook() {
        val kept = KeptSpaces().withFamily(smiths, "The Smiths", listOf(LookPerson("Alice"), LookPerson("Bob", "https://img/b")))
        assertEquals(SwitchLabel(SwitchPicture.Agent, "Impo"), switchLabel(null, null, kept))
        assertEquals(SwitchLabel(SwitchPicture.Faces(listOf(LookPerson("Alice"), LookPerson("Bob", "https://img/b"))), "The Smiths"), switchLabel(smiths, "The Smiths", kept))

        assertEquals("Smiths & Co", switchLabel(smiths, "Smiths & Co", kept).name)

        assertTrue(switchLabel(smiths.uppercase(), null, kept).picture is SwitchPicture.Faces)
    }

    @Test fun withoutALookTheSlotStaysEmptyNeverAStandIn() {

        assertEquals(SwitchLabel(SwitchPicture.Agent, "Impo"), switchLabel(null, null, KeptSpaces()))

        val personalOnly = KeptSpaces()
        assertEquals(SwitchLabel(SwitchPicture.Empty, "The Lins"), switchLabel(lins, "The Lins", personalOnly))

        assertEquals(SwitchPicture.Empty, switchLabel(lins, null, personalOnly.withFamily(lins, "The Lins")).picture)
        assertEquals("The Lins", switchLabel(lins, null, personalOnly.withFamily(lins, "The Lins")).name)
    }

    @Test fun theLookFollowsProfileAndMembersAnswers() {
        val members = listOf(member("Bob"), member("Alice", self = true), member("Invite", pending = true), member("Cy"), member("Dee"), member("Eve"))

        assertEquals(listOf("Alice", "Bob", "Cy", "Dee", "Eve"), lookPeople(members).map { it.name })
        assertEquals("the reader is marked, so the app can show the account photo", listOf(true, false, false, false, false), lookPeople(members).map { it.self })
        var kept = KeptSpaces().withFamily(smiths, "The Smiths", lookPeople(members))

        kept = kept.withFamily(smiths, "Smiths")
        assertEquals("Smiths", kept.family(smiths)?.name)
        assertEquals(5, kept.family(smiths)?.people?.size)

        assertSame(kept, kept.withFamily(smiths, "Smiths", lookPeople(members)))

        val listed = kept.withContexts(listOf(personal, linsContext))
        assertNull(listed.family(smiths))
        assertEquals("The Lins", listed.family(lins)?.name)
        assertEquals(listOf(personal, linsContext), listed.contexts)
    }

    @Test fun theMenuListsSpacesAndARowIntoAFamilyOnlyForSomeoneInNone() {
        val members = listOf(member("Alice", self = true), member("Bob"), member("Invite", pending = true))
        val inFamily = switchMenu(false, smiths, "The Smiths", listOf(personal, smithsContext), family, members, emptyList())
        assertTrue(inFamily.personal); assertFalse(inFamily.personalSelected); assertFalse(inFamily.setUp)
        assertEquals(listOf(SwitchFamily(smiths, "The Smiths", 2, true, boosted = false)), inFamily.families)
        assertNull("no row about the Family's people", inFamily.invite)
        assertNull("a waiting invite is not offered to someone in a Family", switchMenu(false, smiths, "The Smiths", listOf(personal, smithsContext), family, members, listOf(invite)).invite)
        assertEquals("Only you", OwnerSwitchText.onlyYou)
        assertEquals("Everyone in it", OwnerSwitchText.people(0)); assertEquals("1 person", OwnerSwitchText.people(1))

        val inPersonal = switchMenu(false, null, null, listOf(personal, smithsContext), family, members, emptyList())
        assertTrue(inPersonal.personalSelected)
        assertEquals(listOf(SwitchFamily(smiths, "The Smiths", 2, false, boosted = false)), inPersonal.families)
        assertNull(inPersonal.invite)

        assertEquals(invite, switchMenu(false, null, null, listOf(personal), null, emptyList(), listOf(invite)).invite)
        assertNull(switchMenu(false, null, null, listOf(personal), null, emptyList(), emptyList()).invite)
    }

    @Test fun aGroupThatIsNotOpenKeepsItsPeopleCount() {
        val smithsMembers = listOf(member("Alice", self = true), member("Bob"), member("Cy"), member("Dee"), member("Invite", pending = true))
        val kept = KeptSpaces().withFamily(smiths, "The Smiths", lookPeople(smithsMembers), lookCount(smithsMembers))
        assertEquals(4, kept.family(smiths)?.count)
        assertEquals("a name alone keeps the count", 4, kept.withFamily(smiths, "Smiths & Co").family(smiths)?.count)
        val contexts = listOf(personal, smithsContext, linsContext)
        val linsFamily = family.copy(id = lins, name = "The Lins")
        val inLins = switchMenu(false, lins, "The Lins", contexts, linsFamily, listOf(member("Mei", self = true)), emptyList(), kept = kept)
        assertEquals(listOf("4 people", "1 person"), inLins.families.map { it.detail })
        val neverCounted = switchMenu(false, lins, "The Lins", contexts, linsFamily, listOf(member("Mei", self = true)), emptyList(), kept = KeptSpaces())
        assertEquals(listOf("Group", "1 person"), neverCounted.families.map { it.detail })
        val inSmithsBeforeItsMembers = switchMenu(false, smiths, "The Smiths", contexts, family, emptyList(), emptyList(), kept = kept)
        assertEquals(listOf("4 people", "Group"), inSmithsBeforeItsMembers.families.map { it.detail })
    }

    @Test fun aSuperAdminSeesEveryFamily() {
        val contexts = listOf(personal, smithsContext, linsContext)
        val inPersonal = switchMenu(false, null, null, contexts, family, listOf(member("Alice", true)), emptyList())
        assertEquals(listOf("The Smiths", "The Lins"), inPersonal.families.map { it.name })

        assertEquals(listOf("1 person", "Group"), inPersonal.families.map { it.detail })
        assertNull(inPersonal.invite)
        val inLins = switchMenu(false, lins, "The Lins", contexts, family.copy(id = lins, name = "The Lins"), emptyList(), emptyList())
        assertEquals(listOf(false, true), inLins.families.map { it.selected })
        assertNull(inLins.invite)
    }

    @Test fun theSettingsButtonShowsOnlyForTheOpenFamilysOwner() {
        val contexts = listOf(personal, smithsContext, linsContext)
        assertEquals("Group settings", OwnerSwitchText.settings)
        assertTrue(familySettingsShown(smiths, contexts, null))
        assertFalse("a member has none", familySettingsShown(lins, contexts, null))
        assertTrue("an admin has it", familySettingsShown(lins, listOf(personal, linsContext.copy(role = "admin")), null))
        assertFalse("Personal has none", familySettingsShown(null, contexts, family))
        assertTrue("owner ids and roles compare without case", familySettingsShown(smiths.uppercase(), listOf(personal, smithsContext.copy(role = "Owner")), null))
        assertFalse("the list's role wins over the read Family's", familySettingsShown(smiths, listOf(smithsContext.copy(role = "member")), family))
        assertTrue("no role listed: the read Family's", familySettingsShown(smiths, listOf(smithsContext.copy(role = null)), family))
        assertTrue("the list not read yet: the read Family's", familySettingsShown(smiths, emptyList(), family))
        assertFalse("a read Family that is not the open one says nothing", familySettingsShown(lins, listOf(personal), family))
        assertFalse("the read Family as a member", familySettingsShown(smiths, emptyList(), family.copy(role = "member")))
        assertFalse("unknown: no button", familySettingsShown(smiths, emptyList(), null))
        assertFalse("unknown: no button", familySettingsShown(smiths, listOf(smithsContext.copy(role = "")), null))
        assertFalse("a Personal context never counts", familySettingsShown("p1", listOf(personal.copy(role = "owner")), null))

        val stored = ProtocolJson.encodeToString(KeptSpaces.serializer(), KeptSpaces().withContexts(contexts))
        val kept = ProtocolJson.decodeFromString(KeptSpaces.serializer(), stored)
        assertTrue("a cold start draws it from the kept list", familySettingsShown(smiths, kept.contexts, null))
        assertFalse(familySettingsShown(lins, kept.contexts, null))
    }

    @Test fun someoneWithOnlyAFamilyIsOfferedTheirOwnImpo() {
        val menu = switchMenu(true, smiths, "The Smiths", listOf(personal, smithsContext), family, emptyList(), emptyList())
        assertFalse(menu.personal); assertTrue(menu.setUp)
        assertEquals(smiths, familyOnlyOwner(listOf(personal, smithsContext), null, emptySet())?.ownerId)
        assertEquals(smiths, familyOnlyOwner(listOf(personal), family, emptySet())?.ownerId)
        assertNull(familyOnlyOwner(listOf(personal), null, emptySet()))
    }

    @Test fun aFamilyThatRefusedThisLaunchIsNotEnteredAgain() {
        assertNull(familyOnlyOwner(listOf(personal, smithsContext), family, setOf(smiths)))
        assertNull("Owner ids compare without case", familyOnlyOwner(listOf(personal, smithsContext), family, setOf(smiths.uppercase())))
        assertEquals("Another Family is still entered", lins, familyOnlyOwner(listOf(personal, smithsContext, linsContext), family, setOf(smiths))?.ownerId)
    }

    @Test fun everyRowShowsItsChatCountElseATodayDot() {
        val contexts = listOf(personal, smithsContext, linsContext)
        fun menu(open: String?, vararg spaces: SpaceUnread, familyOnly: Boolean = false) =
            switchMenu(familyOnly, open, null, contexts, family, emptyList(), emptyList(), spaces.toList())
        val quiet = menu(null, SpaceUnread("p1"), SpaceUnread(smiths), SpaceUnread(lins))
        assertEquals(UnreadMark.None, quiet.personalMark)
        assertEquals(listOf(UnreadMark.None, UnreadMark.None), quiet.families.map { it.mark })
        assertEquals("no read yet", listOf(UnreadMark.None, UnreadMark.None), menu(null).families.map { it.mark })
        assertEquals("owner ids compare without case", UnreadMark.Count(3), menu(smiths.uppercase(), SpaceUnread("p1"), SpaceUnread(smiths.uppercase(), 3)).families[0].mark)

        val rows = menu(null, SpaceUnread("p1", 42), SpaceUnread(smiths, 120, true), SpaceUnread(lins, 0, true))
        assertEquals(UnreadMark.Count(42), rows.personalMark)
        assertEquals(listOf(UnreadMark.Count(120), UnreadMark.Dot), rows.families.map { it.mark })
        assertEquals("99+", (rows.families[0].mark as UnreadMark.Count).text)
        assertEquals("a Family the list does not hold shows nothing", UnreadMark.None, menu(null, SpaceUnread("p1", 42), SpaceUnread(smiths, 3)).families[1].mark)
    }

    @Test fun theBoostBadgeReadsTheListThenTheFamilyThenTheKeptList() {
        val boostedContext = smithsContext.copy(boosted = true)
        assertEquals(true, groupBoosted(smiths.uppercase(), family, listOf(personal, boostedContext), KeptSpaces()))
        assertEquals(false, groupBoosted(smiths, family, listOf(personal, smithsContext), KeptSpaces()))
        assertEquals(true, groupBoosted(smiths, null, emptyList(), KeptSpaces().withContexts(listOf(personal, boostedContext))))
        assertNull(groupBoosted(lins, family, listOf(personal, smithsContext), KeptSpaces()))
    }

    @Test fun theMenuStillListsTheOpenFamilyWhileItsListLoads() {
        val menu = switchMenu(false, smiths, "The Smiths", emptyList(), null, emptyList(), emptyList())
        assertEquals(listOf(SwitchFamily(smiths, "The Smiths", 0, true)), menu.families)
    }

    @Test fun rewindIsPersonalOnlyAndLocationTheFamilys() {
        assertEquals("gadgets", SpaceNavigation.route("gadgets", family = false))
        for (rewind in listOf("memories", "echo/s1", "echo-note/s1", "echo-transcript/s1", "recordings", "rewind-settings"))
            assertEquals(rewind, "chat", SpaceNavigation.route(rewind, family = true))
        assertEquals("the Rewind plan page is the person's own page in any space", "plan/rewind", SpaceNavigation.route("plan/rewind", family = true))
        assertFalse(SpaceNavigation.isRewind("plan/rewind"))
        assertEquals("memories", SpaceNavigation.route("memories", family = false))
        assertEquals("chat", SpaceNavigation.route("location", family = false))
        assertEquals("location", SpaceNavigation.route("location", family = true))
        assertEquals("gadgets", SpaceNavigation.route("gadgets", family = true))
        assertEquals("plan", SpaceNavigation.route("plan", family = true))
    }

    @Test fun aLaunchReadCanOnlyTakeTheFamilyAway() {
        val listed = listOf(personal, smithsContext)
        assertFalse(familyTakenAway(null, true, false, listOf(personal)))
        assertFalse("not read yet", familyTakenAway(smiths, false, false, null))
        assertFalse(familyTakenAway(smiths, true, true, listed))
        assertFalse("offline keeps it", familyTakenAway(smiths, true, true, null))
        assertTrue("the gate closed", familyTakenAway(smiths, true, false, null))
        assertTrue("no longer listed", familyTakenAway(smiths, false, false, listOf(personal)))
    }
}

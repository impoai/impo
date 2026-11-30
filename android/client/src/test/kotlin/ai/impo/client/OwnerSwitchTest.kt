package ai.impo.client

import org.junit.Assert.*
import org.junit.Test

/** The switch in Main Chat's top bar (contracts/family-everyday.md); the same cases as iOS OwnerSwitch. */
class OwnerSwitchTest {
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
        val kept = KeptSpaces().withPersonal("Momo", 2).withFamily(smiths, "The Smiths", listOf(LookPerson("Alice"), LookPerson("Bob", "https://img/b")))
        assertEquals(SwitchLabel(SwitchPicture.Agent(2), "Momo"), switchLabel(null, null, kept))
        assertEquals(SwitchLabel(SwitchPicture.Faces(listOf(LookPerson("Alice"), LookPerson("Bob", "https://img/b"))), "The Smiths"), switchLabel(smiths, "The Smiths", kept))
        // The context list's newer name wins; the faces stay.
        assertEquals("Smiths & Co", switchLabel(smiths, "Smiths & Co", kept).name)
        // Owner ids compare without case.
        assertTrue(switchLabel(smiths.uppercase(), null, kept).picture is SwitchPicture.Faces)
    }

    @Test fun withoutALookTheSlotStaysEmptyNeverAStandIn() {
        // No Personal look yet: no default agent picture, no name.
        assertEquals(SwitchLabel(SwitchPicture.Empty, null), switchLabel(null, null, KeptSpaces()))
        // A Family never seen: the name it is known by, an empty picture; never the Personal look it came from.
        val personalOnly = KeptSpaces().withPersonal("Momo", 2)
        assertEquals(SwitchLabel(SwitchPicture.Empty, "The Lins"), switchLabel(lins, "The Lins", personalOnly))
        // Its name known but its people not read yet: still empty.
        assertEquals(SwitchPicture.Empty, switchLabel(lins, null, personalOnly.withFamily(lins, "The Lins")).picture)
        assertEquals("The Lins", switchLabel(lins, null, personalOnly.withFamily(lins, "The Lins")).name)
    }

    @Test fun theLookFollowsProfileAndMembersAnswers() {
        val members = listOf(member("Bob"), member("Alice", self = true), member("Invite", pending = true), member("Cy"), member("Dee"), member("Eve"))
        // The reader first, only people who joined, at most four.
        assertEquals(listOf("Alice", "Bob", "Cy", "Dee"), lookPeople(members).map { it.name })
        var kept = KeptSpaces().withFamily(smiths, "The Smiths", lookPeople(members))
        // A rename keeps the faces.
        kept = kept.withFamily(smiths, "Smiths")
        assertEquals("Smiths", kept.family(smiths)?.name)
        assertEquals(4, kept.family(smiths)?.people?.size)
        // The same answer again changes nothing.
        assertSame(kept, kept.withFamily(smiths, "Smiths", lookPeople(members)))
        val renamed = kept.withPersonal("Luna", 1)
        assertSame(renamed, renamed.withPersonal("Luna", 1))
        // A Family no longer listed drops its look; a listed one takes its listed name.
        val listed = renamed.withContexts(listOf(personal, linsContext))
        assertNull(listed.family(smiths))
        assertEquals("The Lins", listed.family(lins)?.name)
        assertEquals(listOf(personal, linsContext), listed.contexts)
    }

    @Test fun theMenuListsSpacesAndARowIntoAFamilyOnlyForSomeoneInNone() {
        val members = listOf(member("Alice", self = true), member("Bob"), member("Invite", pending = true))
        val inFamily = switchMenu(false, smiths, "The Smiths", listOf(personal, smithsContext), family, members, emptyList(), canCreate = false)
        assertTrue(inFamily.personal); assertFalse(inFamily.personalSelected); assertFalse(inFamily.setUp)
        assertEquals(listOf(SwitchFamily(smiths, "The Smiths", "2 people", true)), inFamily.families)
        assertNull("no row about the Family's people", inFamily.familyRow)
        assertNull("a waiting invite is not offered to someone in a Family", switchMenu(false, smiths, "The Smiths", listOf(personal, smithsContext), family, members, listOf(invite), false).familyRow)
        assertFalse(inFamily.createAnother)
        assertEquals("Only you", OwnerSwitchText.onlyYou)
        assertEquals("Everyone in it", OwnerSwitchText.people(0)); assertEquals("1 person", OwnerSwitchText.people(1))

        // In Personal the first Family's people are counted; Personal has the check.
        val inPersonal = switchMenu(false, null, null, listOf(personal, smithsContext), family, members, emptyList(), canCreate = false)
        assertTrue(inPersonal.personalSelected)
        assertEquals(listOf(SwitchFamily(smiths, "The Smiths", "2 people", false)), inPersonal.families)
        assertNull(inPersonal.familyRow)

        // No Family: the waiting invite, else Create for someone who may, else nothing.
        assertEquals("Mei invited you to The Lins", switchMenu(false, null, null, listOf(personal), null, emptyList(), listOf(invite), false).familyRow)
        assertEquals("Create a group", switchMenu(false, null, null, listOf(personal), null, emptyList(), emptyList(), true).familyRow)
        assertNull(switchMenu(false, null, null, listOf(personal), null, emptyList(), emptyList(), false).familyRow)
    }

    @Test fun aSuperAdminSeesEveryFamilyAndCreateAgain() {
        val contexts = listOf(personal, smithsContext, linsContext)
        val inPersonal = switchMenu(false, null, null, contexts, family, listOf(member("Alice", true)), emptyList(), canCreate = true)
        assertEquals(listOf("The Smiths", "The Lins"), inPersonal.families.map { it.name })
        // People are counted only for the Family whose members were read.
        assertEquals(listOf("1 person", "Group"), inPersonal.families.map { it.detail })
        assertNull(inPersonal.familyRow)
        assertTrue(inPersonal.createAnother)
        val inLins = switchMenu(false, lins, "The Lins", contexts, family.copy(id = lins, name = "The Lins"), emptyList(), emptyList(), canCreate = true)
        assertEquals(listOf(false, true), inLins.families.map { it.selected })
        assertNull(inLins.familyRow)
        assertTrue("Create stays in a Family too", inLins.createAnother)
    }

    /** The group settings button beside the switch: only in a Family the reader owns, never on a guess. */
    @Test fun theSettingsButtonShowsOnlyForTheOpenFamilysOwner() {
        val contexts = listOf(personal, smithsContext, linsContext)
        assertEquals("Group settings", OwnerSwitchText.settings)
        assertTrue(familySettingsShown(smiths, contexts, null))
        assertFalse("a member has none", familySettingsShown(lins, contexts, null))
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
        val menu = switchMenu(true, smiths, "The Smiths", listOf(personal, smithsContext), family, emptyList(), emptyList(), false)
        assertFalse(menu.personal); assertTrue(menu.setUp)
        assertEquals(smiths, familyOnlyOwner(listOf(personal, smithsContext), null, emptySet())?.ownerId)
        assertEquals(smiths, familyOnlyOwner(listOf(personal), family, emptySet())?.ownerId)
        assertNull(familyOnlyOwner(listOf(personal), null, emptySet()))
    }

    /** A Family listed in /contexts but refusing every read (403 owner_unavailable) is not entered again and again. */
    @Test fun aFamilyThatRefusedThisLaunchIsNotEnteredAgain() {
        assertNull(familyOnlyOwner(listOf(personal, smithsContext), family, setOf(smiths)))
        assertNull("Owner ids compare without case", familyOnlyOwner(listOf(personal, smithsContext), family, setOf(smiths.uppercase())))
        assertEquals("Another Family is still entered", lins, familyOnlyOwner(listOf(personal, smithsContext, linsContext), family, setOf(smiths))?.ownerId)
    }

    /** contracts/read-state.md, Spaces: the switch carries no mark; each row shows its chat count or a Today dot. */
    @Test fun everyRowShowsItsChatCountElseATodayDot() {
        val contexts = listOf(personal, smithsContext, linsContext)
        fun menu(open: String?, vararg spaces: SpaceUnread, familyOnly: Boolean = false) =
            switchMenu(familyOnly, open, null, contexts, family, emptyList(), emptyList(), false, spaces.toList())
        val quiet = menu(null, SpaceUnread("p1"), SpaceUnread(smiths), SpaceUnread(lins))
        assertEquals(UnreadMark.None, quiet.personalMark)
        assertEquals(listOf(UnreadMark.None, UnreadMark.None), quiet.families.map { it.mark })
        assertEquals("no read yet", listOf(UnreadMark.None, UnreadMark.None), menu(null).families.map { it.mark })
        assertEquals("owner ids compare without case", UnreadMark.Count(3), menu(smiths.uppercase(), SpaceUnread("p1"), SpaceUnread(smiths.uppercase(), 3)).families[0].mark)

        // Every row, the open one too, ends with its own unread.
        val rows = menu(null, SpaceUnread("p1", 42), SpaceUnread(smiths, 120, true), SpaceUnread(lins, 0, true))
        assertEquals(UnreadMark.Count(42), rows.personalMark)
        assertEquals(listOf(UnreadMark.Count(120), UnreadMark.Dot), rows.families.map { it.mark })
        assertEquals("99+", (rows.families[0].mark as UnreadMark.Count).text)
        assertEquals("a Family the list does not hold shows nothing", UnreadMark.None, menu(null, SpaceUnread("p1", 42), SpaceUnread(smiths, 3)).families[1].mark)
    }

    @Test fun theMenuStillListsTheOpenFamilyWhileItsListLoads() {
        val menu = switchMenu(false, smiths, "The Smiths", emptyList(), null, emptyList(), emptyList(), false)
        assertEquals(listOf(SwitchFamily(smiths, "The Smiths", "Everyone in it", true)), menu.families)
    }

    @Test fun theSwitchShowsForAFamilyOrAWayIntoOne() {
        assertFalse("outside the gate", switchShown(false, null, family, listOf(personal, smithsContext), emptyList(), true))
        assertTrue(switchShown(true, smiths, null, emptyList(), emptyList(), false))
        assertTrue(switchShown(true, null, null, listOf(personal, smithsContext), emptyList(), false))
        assertTrue(switchShown(true, null, null, listOf(personal), listOf(invite), false))
        assertTrue(switchShown(true, null, null, listOf(personal), emptyList(), true))
        assertFalse("nothing to switch to or start", switchShown(true, null, null, listOf(personal), emptyList(), false))
    }

    @Test fun rewindIsPersonalOnlyAndLocationTheFamilys() {
        assertEquals("every space has a dock of three: Main Chat, the middle button, Moments", listOf("chat", "brief"), SpaceNavigation.dockTabs(family = false))
        assertEquals(listOf("chat", "brief"), SpaceNavigation.dockTabs(family = true))
        assertEquals(1, SpaceNavigation.DOCK_MIDDLE)
        assertEquals("Gadgets and Rewind open from the sidebar and stay root pages", listOf("chat", "brief", "gadgets", "memories"), SpaceNavigation.rootPages(family = false))
        assertEquals(listOf("chat", "location", "brief", "gadgets"), SpaceNavigation.rootPages(family = true))
        assertEquals("gadgets", SpaceNavigation.route("gadgets", family = false))
        for (rewind in listOf("memories", "echo/s1", "echo-note/s1", "echo-transcript/s1", "recordings", "rewind-settings", "plan/rewind"))
            assertEquals(rewind, "chat", SpaceNavigation.route(rewind, family = true))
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

package ai.impo.ui

import ai.impo.client.ConversationMessage
import ai.impo.client.Gadget
import ai.impo.client.GadgetConversation
import ai.impo.client.KeptSpaces
import ai.impo.client.OwnerContext
import ai.impo.client.ProtocolJson
import ai.impo.client.ShareSpace
import ai.impo.client.ShareSpaces
import ai.impo.client.SpaceUnread
import ai.impo.client.TaskSummary
import java.time.Instant
import org.junit.Assert.*
import org.junit.Test

class GroupNavigationTest {
    private val personal = ShareSpace(null, "", null, active = false)
    private val smiths = ShareSpace("SMITHS", "The Smiths", 3, active = false)
    private val climbers = ShareSpace("climbers", "Climbers", 5, active = false)
    private val book = ShareSpace("book", "Book club", 2, active = false)

    private val groups = listOf(OwnerContext("smiths", "family", "The Smiths", "member", "2026-12-05T08:00:00.000Z"),
        OwnerContext("climbers", "family", "Climbers", "member", "2026-12-05T09:00:00.000Z"), OwnerContext("book", "family", "Book club", "owner"))
    private fun order(open: String?, spaces: List<SpaceUnread>, listed: List<OwnerContext> = groups): List<String> =
        GroupListRules.sort(ShareSpaces.list(ai.impo.client.switchMenu(false, open, null, listed, null, emptyList(), emptyList(), spaces))).map { it.key }
    private fun spaces(vararg changed: SpaceUnread): List<SpaceUnread> =
        listOf(SpaceUnread("me"), SpaceUnread("smiths"), SpaceUnread("climbers"), SpaceUnread("book")).map { space -> changed.firstOrNull { it.ownerId.equals(space.ownerId, ignoreCase = true) } ?: space }

    @Test fun personalStaysFirstThenTheNewestActivityThenTheServersOrder() {
        val spaces = listOf(smiths, climbers, book, personal)
        assertEquals("without activity: Personal first, the groups in the server's order", listOf(personal, smiths, climbers, book), GroupListRules.sort(spaces))
        val dated = listOf(smiths.copy(lastActivityAt = Instant.parse("2026-12-05T08:00:00Z")), climbers.copy(lastActivityAt = Instant.parse("2026-12-05T09:00:00Z")), book,
            personal.copy(lastActivityAt = Instant.parse("2026-12-05T07:00:00Z")))
        assertEquals("newest first; a group without activity goes after every dated one", listOf("personal", "climbers", "smiths", "book"), GroupListRules.sort(dated).map { it.key })
        val tie = Instant.parse("2026-12-05T08:00:00Z")
        assertEquals("a tie keeps the server's order", listOf("personal", "climbers", "smiths"),
            GroupListRules.sort(listOf(climbers.copy(lastActivityAt = tie), smiths.copy(lastActivityAt = tie), personal)).map { it.key })
        assertEquals("the open group and Personal's own time change nothing", listOf("personal", "climbers", "smiths", "book"),
            GroupListRules.sort(dated.map { if (it == book) it.copy(active = true) else it }).map { it.key })
    }

    @Test fun openingReadingLeavingAndRefreshingAGroupKeepTheOrder() {
        val unread = spaces(SpaceUnread("smiths", 3, true), SpaceUnread("book", 1, false))
        val before = order(null, unread)
        assertEquals(listOf("personal", "climbers", "smiths", "book"), before)
        assertEquals("opening a group", before, order("smiths", unread))
        assertEquals("reading it", before, order("smiths", spaces()))
        assertEquals("leaving it", before, order(null, spaces()))
        assertEquals("opening the group without activity", before, order("book", spaces()))
        assertEquals("a context refresh with the same times", before, order(null, spaces(), groups.map { it.copy(name = it.name.uppercase()) }))
        assertEquals("before the first read-state answer", before, order(null, emptyList()))
        assertEquals("a cold start from the kept context list", before, order(null, emptyList(), KeptSpaces().withContexts(groups).contexts))
    }

    @Test fun aNewerItemFromTheContextsOrTheReadStateMovesAGroupUp() {
        assertEquals("from a context read", listOf("personal", "book", "climbers", "smiths"),
            order(null, spaces(), groups.map { if (it.ownerId == "book") it.copy(lastActivityAt = "2026-12-05T10:00:00.000Z") else it }))
        assertEquals("from a read-state answer, without a context read", listOf("personal", "smiths", "climbers", "book"),
            order(null, spaces(SpaceUnread("SMITHS", lastActivityAt = "2026-12-05T11:00:00.000Z"))))
        assertEquals("the newer of the two counts, so an older read-state time moves nothing down", listOf("personal", "climbers", "smiths", "book"),
            order(null, spaces(SpaceUnread("climbers", lastActivityAt = "2026-12-05T07:00:00.000Z"))))
        assertEquals("a time without a group in the context list moves nothing", listOf("personal", "climbers", "smiths", "book"),
            order(null, spaces() + SpaceUnread("gone", lastActivityAt = "2026-12-05T12:00:00.000Z")))
        assertEquals("an unreadable time counts as none", listOf("personal", "climbers", "smiths", "book"),
            order(null, spaces(SpaceUnread("book", lastActivityAt = "yesterday"))))
        assertEquals("Personal's own time never moves it from the top", "personal",
            order(null, spaces(SpaceUnread("me", lastActivityAt = "2026-12-04T00:00:00.000Z"), SpaceUnread("book", lastActivityAt = "2026-12-05T12:00:00.000Z"))).first())
    }

    @Test fun personalIsAlwaysTheFirstRowThenInvitationsThenGroups() {
        val spaces = listOf(smiths, climbers.copy(active = true), book.copy(lastActivityAt = Instant.parse("2026-12-05T10:00:00Z")), personal)
        fun keys(rows: List<GroupListEntry>) = rows.map { it.key }
        fun entries(shown: (ShareSpace) -> Boolean = { true }, invitations: Boolean = false, inviteFirst: Boolean = false) =
            GroupListRules.entries(spaces, shown, invitations, inviteFirst)
        assertEquals("a newer or open group never goes above Personal", "space:personal", keys(entries()).first())
        assertEquals(listOf("space:personal", "invitations", "space:book", "space:smiths", "space:climbers"), keys(entries(invitations = true)))
        val search = { space: ShareSpace -> GroupListRules.matches("m", if (space.ownerId == null) "Impo" else space.name, emptyList()) }
        assertEquals("search keeps Personal first when it matches", listOf("space:personal", "space:smiths", "space:climbers"),
            keys(entries(shown = search)))
        assertEquals("invitations lead when Personal does not match", listOf("invitations", "space:smiths"),
            keys(entries(shown = { it == smiths }, invitations = true)))
        assertEquals("invitations sit above Create a Circle", listOf("space:personal", "invitations", "inviteFirst"),
            keys(GroupListRules.entries(listOf(personal), { true }, invitations = true, inviteFirst = true)))
        assertEquals("Create a Circle follows Personal only while Personal shows", emptyList<String>(),
            keys(GroupListRules.entries(listOf(personal), { false }, invitations = false, inviteFirst = true)))
    }

    @Test fun theShareListPutsPersonalFirstWhileAGroupIsOpen() {
        val contexts = listOf(OwnerContext("climbers", "family", "Climbers", "member"), OwnerContext("SMITHS", "family", "The Smiths", "owner"))
        val menu = ai.impo.client.switchMenu(false, "SMITHS", "The Smiths", contexts, null, emptyList(), emptyList())
        assertEquals(listOf(null, "climbers", "SMITHS"), ai.impo.client.ShareSpaces.list(menu).map { it.ownerId })
    }

    @Test fun theAgentCircleSpeaksOnlyWhileAudioPlays() {
        for (motion in listOf(true, false)) {
            assertEquals(HeaderSpeech.None, HeaderSpeech.of(null, motion))
            assertEquals("loading shows nothing, as on iOS", HeaderSpeech.None, HeaderSpeech.of(ReplyReader.Phase.LOADING, motion))
        }
        assertEquals(HeaderSpeech.Animated, HeaderSpeech.of(ReplyReader.Phase.PLAYING, motion = true))
        assertEquals("Remove animations shows the static badge", HeaderSpeech.Static, HeaderSpeech.of(ReplyReader.Phase.PLAYING, motion = false))
        assertEquals("only playing audio makes a tap stop it", listOf(false, true, true), HeaderSpeech.entries.map { it.speaking })
    }

    @Test fun inviteSomeoneShowsOnlyWithPersonalAloneAndAWayToCreate() {
        assertTrue(GroupListRules.showsInvite(listOf(personal), known = true, canCreate = true))
        assertFalse(GroupListRules.showsInvite(listOf(personal), known = true, canCreate = false))
        assertEquals(listOf(GroupListEntry.Space(personal), GroupListEntry.Recovery),
            GroupListRules.entries(listOf(personal), { true }, invitations = false, inviteFirst = false, stranded = true))
        assertFalse("not while the spaces are unknown", GroupListRules.showsInvite(listOf(personal), known = false))
        assertFalse("not once in a group", GroupListRules.showsInvite(listOf(personal, smiths), known = true))
        assertFalse("not for someone with only a group", GroupListRules.showsInvite(listOf(smiths), known = true))
    }

    @Test fun buyAGadgetShowsWithPersonalAloneAndAProduct() {
        assertTrue(GroupListRules.showsGadgetShop(listOf(personal), known = true, hasProducts = true))
        assertFalse("not without a product", GroupListRules.showsGadgetShop(listOf(personal), known = true, hasProducts = false))
        assertFalse("not while the spaces are unknown", GroupListRules.showsGadgetShop(listOf(personal), known = false, hasProducts = true))
        assertFalse("not once in a group", GroupListRules.showsGadgetShop(listOf(personal, smiths), known = true, hasProducts = true))
        assertFalse("not for someone with only a group", GroupListRules.showsGadgetShop(listOf(smiths), known = true, hasProducts = true))
        assertEquals(listOf(GroupListEntry.Space(personal), GroupListEntry.InviteFirst, GroupListEntry.BuyGadget),
            GroupListRules.entries(listOf(personal), { true }, invitations = false, inviteFirst = true, buyGadget = true))
        assertEquals("a search that hides Personal hides the row", emptyList<GroupListEntry>(),
            GroupListRules.entries(listOf(personal), { false }, invitations = false, inviteFirst = true, buyGadget = true))
    }

    @Test fun searchMatchesTheNameOrAPersonIgnoringCase() {
        assertTrue("a blank search keeps every row", GroupListRules.matches("  ", "The Smiths", emptyList()))
        assertTrue(GroupListRules.matches("smith", "The Smiths", emptyList()))
        assertTrue(GroupListRules.matches(" ANNA ", "The Smiths", listOf("Anna", "Ben")))
        assertFalse(GroupListRules.matches("climb", "The Smiths", listOf("Anna")))
    }

    @Test fun aPreviewIsTheLastMessageAsOneLineOfPlainText() {
        fun message(text: String, sticker: String? = null, at: String? = "2026-12-04T09:30:00Z") =
            ConversationMessage("m", if (sticker == null) "assistant" else "user", 1, text, "completed", createdAt = at, sticker = sticker)
        val kindWord = { kind: String -> mapOf("sticker" to "[Sticker]", "image" to "[Photo]")[kind] ?: "[Message]" }
        val plain = GroupPreview.of(message("## Plan\n**Buy** milk and [eggs](https://example.com)\n\n- `bread`"), kindWord)!!
        assertEquals("Plan Buy milk and eggs bread", plain.text)
        assertEquals(java.time.Instant.parse("2026-12-04T09:30:00Z"), plain.at)
        assertEquals("[Sticker]", GroupPreview.of(message("👍", sticker = "thumbs"), kindWord)!!.text)
        assertEquals(160, GroupPreview.of(message("a".repeat(400)), kindWord)!!.text!!.length)
        assertNull("nothing to show", GroupPreview.of(message("   ", at = null), kindWord))
        assertNull(GroupPreview.of(null, kindWord))
        val photo = ai.impo.client.DeliveredFile("f", "IMG_1.jpg", "image/jpeg", 3)
        assertEquals("a photo is its kind, not its file name", "[Photo]",
            GroupPreview.of(ConversationMessage("p", "user", 2, "", "completed", createdAt = "2026-12-04T09:31:00Z", parts = listOf(photo.part())), kindWord)!!.text)
        assertEquals("a reply is its words", "Hi, friend", GroupPreview.of(ConversationMessage("r", "user", 3, "> Men are too rational.\n\nHi, friend", "completed", createdAt = "2026-12-04T09:32:00Z"), kindWord)!!.text)
    }

    @Test fun circleDetailsHaveNoChatOrMomentsTab() {
        assertEquals(listOf(GroupTab.Tasks, GroupTab.Files, GroupTab.Rewind, GroupTab.Gadgets, GroupTab.Agent), GroupTab.tabs(false))
        assertEquals(listOf(GroupTab.Members, GroupTab.Home, GroupTab.Tasks, GroupTab.Files, GroupTab.Gadgets, GroupTab.Agent, GroupTab.Toymix), GroupTab.tabs(true))
        for (family in listOf(true, false)) {
            for (tab in GroupTab.tabs(family)) assertEquals(GroupMove.Tab(tab), GroupRoutes.move(tab.route, family))
            for (target in listOf("brief", "source/1", "brief-settings")) assertEquals(GroupMove.Tab(GroupTab.Chat), GroupRoutes.move(target, family))
            val files = GroupMove.Page("shared-links", if (family) GroupTab.Files else GroupTab.Agent, true)
            assertEquals(files, GroupRoutes.move("shared-links", family))
        }
        assertEquals(GroupMove.Tab(GroupTab.Chat), GroupRoutes.move("toymix", false))
        assertEquals(GroupMove.Tab(GroupTab.Chat), GroupRoutes.move(GroupRoutes.MEMBERS, false))
    }

    @Test fun aRouteSelectsATabOrPushesAPageOverTheRightTab() {
        assertEquals(GroupMove.Tab(GroupTab.Chat), GroupRoutes.move("chat", family = false))
        assertEquals(GroupMove.Tab(GroupTab.Chat), GroupRoutes.move("brief", family = true))
        assertEquals("Triggers live on the Tasks tab", GroupMove.Tab(GroupTab.Tasks), GroupRoutes.move("scheduled-tasks", family = false))
        assertEquals(GroupMove.Tab(GroupTab.Rewind), GroupRoutes.move("memories", family = false))
        assertEquals("nothing opens Rewind in a group", GroupMove.Tab(GroupTab.Chat), GroupRoutes.move("memories", family = true))
        assertEquals("nor Home in Personal", GroupMove.Tab(GroupTab.Chat), GroupRoutes.move("location", family = false))
        assertEquals(GroupMove.Tab(GroupTab.Home), GroupRoutes.move("location", family = true))
        assertEquals(GroupMove.List, GroupRoutes.move("groups", family = false))
        assertEquals(GroupMove.NewTask, GroupRoutes.move("new-task", family = false))
        assertEquals(GroupMove.Tab(GroupTab.Tasks), GroupRoutes.move("new-task", family = true))
        assertEquals(GroupMove.Tab(GroupTab.Tasks), GroupRoutes.move("schedule/new", family = true))
        assertEquals(GroupMove.Page("schedule/new", GroupTab.Tasks, true), GroupRoutes.move("schedule/new", family = false))
        assertEquals(GroupMove.Page("schedule/existing", GroupTab.Tasks, true), GroupRoutes.move("schedule/existing", family = true))
        assertEquals("a task opens over Tasks", GroupMove.Page("task/t1", GroupTab.Tasks, inGroup = true), GroupRoutes.move("task/t1", family = false))
        assertEquals(GroupMove.Page("schedule/s1", GroupTab.Tasks, inGroup = true), GroupRoutes.move("schedule/s1", family = true))
        assertEquals("a Rewind note opens over Rewind", GroupMove.Page("echo-note/r1", GroupTab.Rewind, inGroup = true), GroupRoutes.move("echo-note/r1", family = false))
        assertEquals(GroupMove.Tab(GroupTab.Gadgets), GroupRoutes.move("gadgets", family = true))
        assertEquals(GroupMove.Tab(GroupTab.Members), GroupRoutes.move("family", true))
        assertEquals("in Personal the Group page manages invites from the list", GroupMove.Page("family", null, inGroup = false), GroupRoutes.move("family", family = false))
        for (page in listOf("settings", "notifications", GroupRoutes.INVITES, "plan", "plan/rewind", "family-create"))
            assertEquals("$page is the person's own page, over the list", GroupMove.Page(page, null, inGroup = false), GroupRoutes.move(page, family = false))
        assertEquals("the Rewind plan page stays on plan/rewind in a group", GroupMove.Page("plan/rewind", null, inGroup = false), GroupRoutes.move("plan/rewind", family = true))
    }

    @Test fun startRewindFromTheGroupListWithAGroupKeptOpensTheRewindPlanPageOverTheList() {
        val fromList = GroupRoutes.move("plan/rewind", family = true)
        assertEquals("over the list, without opening the kept Group or its Chat", GroupMove.Page("plan/rewind", null, inGroup = false), fromList)
        assertEquals(fromList, GroupRoutes.move("plan/rewind", family = false))
        assertFalse("Start Rewind waits under the plan page", rewindStartShown(open = true, route = "plan/{reason}"))
        assertTrue("closing the plan page returns to Start Rewind over the list", rewindStartShown(open = true, route = GroupRoutes.LIST))
        assertTrue(rewindStartShown(open = true, route = GroupRoutes.GROUP))
        assertFalse(rewindStartShown(open = false, route = GroupRoutes.LIST))
        assertEquals("the other Rewind pages stay Personal only", GroupMove.Tab(GroupTab.Chat), GroupRoutes.move("memories", family = true))
        assertEquals(GroupMove.Tab(GroupTab.Chat), GroupRoutes.move("rewind-settings", family = true))
    }

    @Test fun aGroupAlertOpensInvitesForThePersonAndGroupSettingsForAGroup() {
        val contexts = listOf(OwnerContext("me", "personal", "Personal"), OwnerContext("SMITHS", "family", "The Smiths", "owner"))
        val invite = GroupRoutes.invite("invite-id")
        assertEquals(invite, GroupRoutes.familyAlert("me", contexts, inFamily = false, inviteId = "invite-id"))
        assertEquals(invite, GroupRoutes.familyAlert("me", contexts, inFamily = true, inviteId = "invite-id"))
        assertEquals(invite, GroupRoutes.familyAlert(null, contexts.drop(1), inFamily = true, inviteId = "invite-id"))
        assertEquals(GroupRoutes.GROUP_INFO, GroupRoutes.familyAlert("smiths", contexts, inFamily = true, inviteId = "invite-id"))
        assertEquals(GroupMove.Page(invite, null, inGroup = false), GroupRoutes.move(invite, family = true))
    }

    @Test fun runningStatusExcludesGadgetTasksAndUnreadReplies() {
        fun task(id: String, status: String, at: String, title: String = id) = TaskSummary(id, "c-$id", title, status, at)
        val gadget = Gadget("p", "n", "Lamp", conversation = GadgetConversation("lamp"))
        val tasks = listOf(task("a", "completed", "2026-12-01T00:00:00Z"), task("b", "in_progress", "2026-12-02T00:00:00Z", "Book  the\ntable"),
            task("c", "queued", "2026-12-03T00:00:00Z", "Plan trip"), task("lamp", "in_progress", "2026-12-04T00:00:00Z"))
        assertEquals(2, runningGroupTasks(tasks, listOf(gadget)))
        assertEquals(0, runningGroupTasks(tasks.filter { it.status == "completed" }, emptyList()))
    }

    @Test fun agentSettingsRowsFollowIOSAndTheOpenSpace() {
        assertEquals(listOf(AgentSettingsRow.Memory, AgentSettingsRow.LanguageRegion, AgentSettingsRow.Model, AgentSettingsRow.Instructions,
            AgentSettingsRow.ExternalServices, AgentSettingsRow.SavedLogins, AgentSettingsRow.Usage, AgentSettingsRow.SharedLinks),
            AgentSettingsRows.rows(family = false, browser = false))
        assertEquals("a Group's Shared links are in Files; Browser only when this space's status enabled it",
            listOf(AgentSettingsRow.Memory, AgentSettingsRow.LanguageRegion, AgentSettingsRow.Model, AgentSettingsRow.Instructions,
                AgentSettingsRow.ExternalServices, AgentSettingsRow.Browser, AgentSettingsRow.SavedLogins, AgentSettingsRow.Usage),
            AgentSettingsRows.rows(family = true, browser = true))
        assertEquals("iOS surfaces: memory, picture, Language & region, the editors, then services",
            listOf(listOf(AgentSettingsRow.Memory), listOf(AgentSettingsRow.LanguageRegion), listOf(AgentSettingsRow.Model, AgentSettingsRow.Instructions),
                listOf(AgentSettingsRow.ExternalServices, AgentSettingsRow.Browser, AgentSettingsRow.SavedLogins, AgentSettingsRow.Usage)),
            AgentSettingsRows.sections(family = true, browser = true))
        assertEquals("a manager's Group gets Set up with a scene after the editors",
            listOf(listOf(AgentSettingsRow.Memory), listOf(AgentSettingsRow.LanguageRegion), listOf(AgentSettingsRow.Model, AgentSettingsRow.Instructions),
                listOf(AgentSettingsRow.Scene), listOf(AgentSettingsRow.ExternalServices, AgentSettingsRow.SavedLogins, AgentSettingsRow.Usage)),
            AgentSettingsRows.sections(family = true, browser = false, scene = true))
        assertTrue("never in Personal", AgentSettingsRows.sections(family = false, browser = false, scene = true).none { AgentSettingsRow.Scene in it })
        assertTrue("never a plain row", AgentSettingsRow.Scene !in AgentSettingsRows.rows(family = true, browser = true))
        assertEquals("Language & region keeps the tag the agent page had", "agent.languageRegion", AgentSettingsRow.LanguageRegion.tag)
        for (family in listOf(false, true)) {
            for (route in AgentSettingsRows.rows(family, browser = true).map(AgentSettingsRows::route)) {
                assertEquals("$route opens over Agent", GroupMove.Page(route, GroupTab.Agent, inGroup = true), GroupRoutes.move(route, family))
            }
        }
        assertEquals("connections", AgentSettingsRows.route(AgentSettingsRow.ExternalServices))
    }

    @Test fun theKeptSpacesCarryTheActivityTimesAndReadAnOlderDevicesLeavingTimes() {
        val kept = KeptSpaces(switchShown = true).withContexts(groups)
        assertEquals(kept, ProtocolJson.decodeFromString(KeptSpaces.serializer(), ProtocolJson.encodeToString(KeptSpaces.serializer(), kept)))
        assertEquals("a kept copy with the removed leaving times still reads", KeptSpaces(switchShown = true),
            ProtocolJson.decodeFromString(KeptSpaces.serializer(), """{"switchShown":true,"left":{"personal":5,"smiths":7}}"""))
    }
}

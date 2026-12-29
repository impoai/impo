package ai.impo.ui

import ai.impo.AppLocale
import ai.impo.TestAppCatalog
import ai.impo.client.Family
import ai.impo.client.FamilyPerson
import ai.impo.client.KnownPerson
import ai.impo.client.GroupPicture
import ai.impo.client.GroupPictureUpdate
import ai.impo.client.GroupSetupResult
import ai.impo.client.GroupTemplate
import ai.impo.client.GroupTemplateWhen
import ai.impo.client.ProtocolJson
import kotlinx.serialization.encodeToString
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestRule
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.Locale

class GroupCreateDraftTest {
    @get:Rule val translations: TestRule = TestAppCatalog()

    private val gameNight = ProtocolJson.decodeFromString<GroupTemplate>("""{"id":"game-night","name":"Game night","description":"Plan games.",
        "icon":"dice-5","instructions":"Keep score.","skills":[{"id":"scores","file":"Scores.md","command":"/scores","description":"Keep score."},
        {"id":"schedule","file":"Schedule.md","command":"/schedule","description":""}],"googleDrive":true,
        "picture":{"sticker":"noto/1f3b2","background":"purple"},"names":["Friday games","Board game club"],"connectors":["googledrive"],
        "schedules":[{"id":"remind","title":"Game reminder","goal":"Remind everyone.","action":"notify","schedule":{"frequency":"weekly","time":"19:00","weekdays":[5]}},
        {"id":"recap","title":"Recap","goal":"Post scores.","action":"run","schedule":{"frequency":"daily","time":"21:30"}}]}""")
    private val trip = ProtocolJson.decodeFromString<GroupTemplate>(
        """{"id":"trip","name":"Trip","description":"Plan it.","icon":"luggage","instructions":"Plan.","skills":[],"googleDrive":false}""")
    private val group = Family("group-1", "Friday games", "owner", FamilyPerson("alice"))

    @Test fun anEmptyNameFollowsTheSceneAndATypedNameStays() {
        val empty = GroupCreateDraft()
        assertEquals(CircleScene.Blank, empty.scene)
        assertTrue(empty.usesSceneName)
        assertEquals(CircleScene.Blank.title, empty.name)
        assertEquals(CircleScene.Trip.title, empty.copy(scene = CircleScene.Trip).name)
        val typed = empty.typing("Lisbon 2027")
        assertEquals("Lisbon 2027", typed.copy(scene = CircleScene.GameNight).name)
        assertEquals(CircleScene.GameNight.title, typed.copy(scene = CircleScene.GameNight).typing("  ").name)
    }

    @Test fun startingWithAPersonKeepsTheirInviteUntilDeselected() {
        val ben = FamilyPerson("u2", "Ben", "face", pro = true)
        val draft = GroupCreateDraft.withPerson(ben, "Alice & Ben")
        assertEquals("Alice & Ben", draft.name)
        assertEquals(CircleScene.Blank, draft.scene)
        assertEquals(setOf(ben.userId), draft.people)
        val beforeRead = draft.inviteChoices(emptyList())
        assertEquals(listOf("u:u2"), chosenInvitees(beforeRead, draft.people).map { it.id })
        assertFalse(beforeRead.single().person.pro)
        val others = (3..9).map { KnownPerson(FamilyPerson("u$it", "Person $it")) }
        val choices = draft.inviteChoices(others + KnownPerson(ben, listOf("Shared")))
        assertEquals(listOf(ben.userId) + others.map { it.id }, choices.map { it.id })
        assertEquals(listOf("Shared"), choices.first().groups)
        assertTrue(chosenInvitees(choices, emptySet()).isEmpty())
        assertEquals(draft, ProtocolJson.decodeFromString<GroupCreateDraft>(ProtocolJson.encodeToString(draft)))
    }

    @Test fun aLongPairNameUsesTheOtherNameWithoutBreakingASurrogatePair() {
        val name = "n".repeat(59) + "\uD83D\uDE00"
        val person = FamilyPerson("u", name)
        assertEquals("n".repeat(59), GroupCreateDraft.withPerson(person, "Alice & $name").name)
        assertNull(GroupCreateDraft.withPerson(person.copy(self = true), "Me").initialPerson)
        assertNull(GroupCreateDraft.withPerson(person.copy(userId = ""), "Former member").initialPerson)
    }

    @Test fun everySceneHasItsOwnPictureAndIsFoundFromIt() {
        val scenes = CircleScene.entries
        assertEquals(15, scenes.size)
        assertEquals(scenes.toSet() - CircleScene.Blank, CircleScene.Section.entries.flatMap { it.scenes }.toSet())
        assertEquals(scenes.size, scenes.map { it.picture }.toSet().size)
        assertEquals(scenes.size, scenes.map { it.id }.toSet().size)
        scenes.forEach { scene ->
            assertEquals(3, scene.openers.toSet().size)
            scene.picture?.let { assertEquals(scene, CircleScene.of(it)) }
        }
        assertNull(CircleScene.of(GroupPicture("impo/hello", "teal")))
    }

    @Test fun onlyAnUneditedSceneRoleIsImposOwn() {
        assertTrue(CircleScene.isRole(requireNotNull(CircleScene.Couple.role)))
        assertFalse(CircleScene.isRole(""))
        assertFalse(CircleScene.isRole(CircleScene.Couple.role + " Call me boss."))
        assertNull(CircleScene.Trip.role)
    }

    @Test fun setUpWithASceneKeepsAValidGroupNameAndFillsAnEmptyOne() {
        val kept = GroupSetupDraft(name = "The Lins", picture = GroupPicture("impo/hello", "teal")).choose(gameNight)
        assertEquals("The Lins", kept.name)
        assertEquals(GroupPicture("noto/1f3b2", "purple"), kept.picture)
        assertEquals("Friday games", GroupSetupDraft(name = "  ").choose(gameNight).name)
        val older = GroupSetupDraft(name = "The Lins", picture = GroupPicture("impo/hello", "teal")).choose(trip)
        assertEquals("The Lins", older.name)
        assertEquals(GroupPicture("impo/hello", "teal"), older.picture)
        val request = requireNotNull(kept.request("req", name = null, picture = GroupPictureUpdate.Keep, timeZone = "UTC"))
        assertFalse("name" in request.json())
        assertFalse("picture" in request.json())
    }

    @Test fun aDraftSurvivesTheSaver() {
        val draft = GroupCreateDraft(CircleScene.GameNight, "Friday games").copy(created = group)
        val saved = ProtocolJson.encodeToString(draft)
        assertEquals(draft, ProtocolJson.decodeFromString<GroupCreateDraft>(saved))
    }

    @Test fun triggersReadAsTheirTimeAndDays() {
        val seven = LocalTime.of(19, 0).format(DateTimeFormatter.ofLocalizedTime(FormatStyle.SHORT).withLocale(Locale.US))
        assertEquals("Every Fri at $seven", GroupSetupText.whenText(GroupTemplateWhen("weekly", "19:00", listOf(5)), Locale.US))
        assertEquals("Every Sun, Mon at $seven", GroupSetupText.whenText(GroupTemplateWhen("weekly", "19:00", listOf(7, 1)), Locale.US))
        assertEquals("Every day at $seven", GroupSetupText.whenText(GroupTemplateWhen("daily", "19:00"), Locale.US))
        assertEquals("Every day at $seven", GroupSetupText.whenText(GroupTemplateWhen("weekly", "19:00"), Locale.US))
        assertEquals("7pm", GroupSetupText.clock("7pm", Locale.US))
        assertEquals("25:00", GroupSetupText.clock("25:00", Locale.US))
        assertEquals("Every Fri at $seven · Game reminder", GroupSetupText.summary(gameNight, Locale.US))
        assertNull(GroupSetupText.summary(trip, Locale.US))
        AppLocale.catalog = TestAppCatalog(Locale.SIMPLIFIED_CHINESE)
        assertEquals("每周五 19:00", GroupSetupText.whenText(GroupTemplateWhen("weekly", "19:00", listOf(5)), Locale.SIMPLIFIED_CHINESE))
        assertEquals("每天 21:30", GroupSetupText.whenText(GroupTemplateWhen("daily", "21:30"), Locale.SIMPLIFIED_CHINESE))
    }

    @Test fun appsReadByName() {
        assertEquals("Google Calendar", GroupSetupText.appName("googlecalendar"))
        assertEquals("GitHub", GroupSetupText.appName("github"))
        assertEquals("Trello", GroupSetupText.appName("trello"))
    }

    @Test fun onlyAnAppliedSetupHasNews() {
        assertFalse(GroupSetupOutcome("group-1", null, null).hasNews)
        assertTrue(GroupSetupOutcome("group-1", gameNight, GroupSetupResult(group)).hasNews)
    }

    @Test fun personalityChoiceAddsAndRemovesOnlyItsSentence() {
        val sentence = "Be warm and encouraging."
        val text = "Call me boss.\n"
        assertEquals(text + sentence, togglePersonalityChoice(text, sentence))
        assertEquals("Call me boss.", togglePersonalityChoice("$sentence\nCall me boss.\n$sentence", sentence))
        assertEquals(" Call me boss.", togglePersonalityChoice("$sentence\n$sentence Call me boss.", sentence))
    }
}

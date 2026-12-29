package ai.impo.client

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SkillCommandsTest {
    @Test fun completesTheDraftAndRoutesOnlyKnownLeadingCommandsToTheAgent() {
        val item = DriveItem(id = "skill", kind = "file", name = "Meeting notes.md", createdAt = "", updatedAt = "")
        val meeting = DriveSkill(item, "/meeting-notes", "Write meeting notes")
        val script = DriveSkill(item, "/一起写剧本", "")
        val skills = listOf(meeting, script)

        assertEquals(skills, SkillCommands.suggestions("/", 1, skills))
        val draft = "/MEET"
        val selected = SkillCommands.suggestions(draft, 3, skills).single()
        assertEquals(meeting, selected)
        val inserted = SkillCommands.insert(selected.command)
        assertEquals("/meeting-notes ", inserted)
        assertTrue(SkillCommands.suggestions(inserted, inserted.length, skills).isEmpty())
        assertTrue(SkillCommands.suggestions(draft, 0, skills).isEmpty())
        assertTrue(SkillCommands.suggestions("", 0, skills).isEmpty())
        assertEquals(6, SkillCommands.suggestions("/", 1, List(7) { meeting.copy(command = "/skill-$it") }).size)

        assertTrue(SkillCommands.matches(meeting.command, skills))
        assertTrue(SkillCommands.matches(inserted + "today", skills))
        assertTrue(SkillCommands.matches("/MEETING-NOTES today", skills))
        assertTrue(SkillCommands.matches("/一起写剧本\n第三场", skills))
        assertFalse(SkillCommands.matches("/meeting-notes-extra", skills))
        assertFalse(SkillCommands.matches("Use /meeting-notes", skills))
        assertEquals(MainChatRoute.GroupAgent, MainChatMentions.route(true, false, inserted + "today", null, skills))
        assertEquals(MainChatRoute.Members, MainChatMentions.route(true, false, "/unknown", null, skills))
        assertEquals(MainChatRoute.Agent, MainChatMentions.route(false, false, meeting.command, null, skills))
    }
}

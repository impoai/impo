package ai.impo.ui

import ai.impo.client.FamilyPerson
import ai.impo.client.Gadget
import ai.impo.client.GadgetMentionScope
import org.junit.Assert.assertEquals
import org.junit.Test

class MentionChoicesTest {
    private val odie = Gadget("p-1", "", "odie")

    @Test fun aFamilyListsTheAgentAndOnlyTheFamilysGadgets() {
        val choices = mentionChoices("impo", listOf(odie), group = true, query = "")
        assertEquals(listOf("impo", "odie"), choices.map { it.name })
        assertEquals(listOf(null, GadgetMentionScope.Group), choices.map { it.target?.scope })
    }

    @Test fun theAgentAlsoAnswersToItsAliases() {
        assertEquals(listOf("Lumi"), mentionChoices("Lumi", listOf(odie), group = true, query = "en").map { it.name })
        assertEquals(listOf("Lumi"), mentionChoices("Lumi", listOf(odie), group = true, query = "IM").map { it.name })
        assertEquals(emptyList<String>(), mentionChoices("Lumi", listOf(odie), group = true, query = "x").map { it.name })
    }

    @Test fun aGroupListsTheAgentThenItsMembersThenItsGadgets() {
        val members = listOf(FamilyPerson("u-ana", "Ana Lee", "https://x/ana.png"), FamilyPerson("u-dan", "Dan Ana"), FamilyPerson("u-blank", " "))
        val all = mentionChoices("impo", listOf(odie), group = true, query = "", members = members)
        assertEquals(listOf("impo", "Ana Lee", "Dan Ana", "odie"), all.map { it.name })
        assertEquals(listOf(null, "u-ana", "u-dan", null), all.map { it.member?.userId })
        assertEquals("https://x/ana.png", all[1].imageUrl)
        assertEquals("names that start with the query come first", listOf("Ana Lee", "Joanna"),
            mentionChoices("impo", listOf(odie), group = true, query = "an", members = listOf(FamilyPerson("u-jo", "Joanna"), FamilyPerson("u-ana", "Ana Lee"))).map { it.name })
        val many = (1..9).map { Gadget("p-$it", "", "odie $it") }
        assertEquals("the list scrolls instead of stopping at six", 10, mentionChoices("impo", many, group = true, query = "").size)
    }

    @Test fun personalListsThePersonsOwnGadgets() {
        val choices = mentionChoices(null, listOf(odie), group = false, query = "OD")
        assertEquals(listOf(GadgetMentionScope.Personal), choices.map { it.target?.scope })
    }
}

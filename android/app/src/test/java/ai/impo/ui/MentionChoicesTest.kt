package ai.impo.ui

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

    @Test fun personalListsThePersonsOwnGadgets() {
        val choices = mentionChoices(null, listOf(odie), group = false, query = "OD")
        assertEquals(listOf(GadgetMentionScope.Personal), choices.map { it.target?.scope })
    }
}

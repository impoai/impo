package ai.impo.ui

import ai.impo.client.ConversationAccess
import ai.impo.client.Gadget
import ai.impo.client.GadgetMember
import ai.impo.client.GadgetShare
import ai.impo.client.GadgetShareOwner
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GadgetSharingViewsTest {
    @get:org.junit.Rule val translations: org.junit.rules.TestRule = ai.impo.TestAppCatalog()
    private val owned = Gadget("p", "desk", "Desk", share = GadgetShare("owner", members = 1))
    private val shared = Gadget("p", "desk", "Desk", share = GadgetShare("member", owner = GadgetShareOwner("Ana"), membershipId = "m"))

    @Test fun onlyAMemberLosesAttachments() {
        assertTrue(composerAllowsAttachments(null, null))
        assertTrue(composerAllowsAttachments(ConversationAccess("owner"), owned))
        assertTrue(composerAllowsAttachments(null, Gadget("p", "desk", "Desk")))
        assertFalse(composerAllowsAttachments(ConversationAccess("member"), null))
        // Before the first read gives `access`, the gadget list already says whose it is.
        assertFalse(composerAllowsAttachments(null, shared))
    }

    @Test fun rowActionsNameWhatHappens() {
        assertEquals("Remove", memberRemoveAction(GadgetMember("a", "active", "Ana", "a•••@x.com")))
        assertEquals("Cancel invite", memberRemoveAction(GadgetMember("p", "pending", null, "b•••@x.com")))
    }
}

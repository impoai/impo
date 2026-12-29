package ai.impo.data

import ai.impo.photoAccount
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class PersonalAgentPhotosTest {
    @get:Rule val directory = TemporaryFolder()

    @Test fun photoLocationFollowsPersonalAccountAcrossLoginsAndSpaces() {
        val photos = PersonalAgentPhotos(directory.root)
        val alice = Account("alice", "Alice", null, "https://impo.test", development = false, sessionId = "first")
        val saved = photos.file(photoAccount(alice).scope)
        val reopened = PersonalAgentPhotos(directory.root)
        assertEquals(saved, reopened.file(photoAccount(alice.copy(sessionId = "second")).scope))
        assertEquals(saved, reopened.file(photoAccount(alice.copy(context = ActiveContext("group", "Family"))).scope))
        assertNotEquals(saved, reopened.file(photoAccount(alice.copy(id = "bob")).scope))
        assertNotEquals(saved, reopened.file(photoAccount(alice.copy(baseUrl = "https://other.test")).scope))
        assertNotEquals(saved, reopened.file(photoAccount(alice.copy(development = true)).scope))
    }
}

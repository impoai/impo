package ai.impo.data

import ai.impo.client.ApiException
import ai.impo.client.MemberPresence
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class MemberPresenceUpdatesTest {
    @Test fun aCardReadsOnOpenAndReconnectAndKeepsChangesThatRaceTheRead() = runTest {
        val updates = MemberPresenceUpdates()
        val first = CompletableDeferred<List<MemberPresence>>()
        val shown = mutableListOf<Boolean>()
        var reads = 0
        val card = backgroundScope.launch {
            updates.watch("u2", read = {
                if (++reads == 1) first.await() else listOf(MemberPresence("u3", true))
            }) { shown += it }
        }
        runCurrent()
        assertEquals(1, reads)
        updates.changed(MemberPresence("u2", true))
        updates.changed(MemberPresence("u3", false))
        assertTrue(shown.isEmpty())
        first.complete(listOf(MemberPresence("U2", false)))
        runCurrent()
        assertEquals(listOf(true), shown)
        updates.changed(MemberPresence("u2", false))
        updates.changed(MemberPresence("u3", true))
        updates.changed(MemberPresence("u2", true))
        runCurrent()
        assertEquals(listOf(true, false, true), shown)
        assertEquals(1, reads)
        updates.reconnected()
        runCurrent()
        assertEquals(2, reads)
        assertFalse(shown.last())
        updates.changed(MemberPresence("u2", true))
        runCurrent()
        assertFalse("the person left this group", shown.last())
        card.cancelAndJoin()
        updates.reconnected()
        runCurrent()
        assertEquals(2, reads)
    }

    @Test fun onlyThePilotRefusalDisablesFurtherReadsForThisLogin() = runTest {
        val updates = MemberPresenceUpdates()
        var reads = 0
        val shown = mutableListOf<Boolean>()
        val card = backgroundScope.launch {
            updates.watch("u2", read = {
                if (++reads == 1) throw ApiException(404, "not_found", "Missing")
                throw ApiException(404, "presence_off", "Unavailable")
            }) { shown += it }
        }
        runCurrent()
        updates.reconnected()
        runCurrent()
        updates.changed(MemberPresence("u2", true))
        updates.reconnected()
        runCurrent()
        card.cancelAndJoin()
        updates.watch("u3", { error("disabled") }) { fail("disabled") }
        assertEquals(2, reads)
        assertFalse(shown.any { it })
        backgroundScope.launch {
            MemberPresenceUpdates().watch("u3", { listOf(MemberPresence("u3", true)) }) { shown += it }
        }
        runCurrent()
        assertTrue(shown.last())
    }

    @Test fun closingTheCardCancelsItsRead() = runTest {
        val updates = MemberPresenceUpdates()
        val answer = CompletableDeferred<List<MemberPresence>>()
        val card = backgroundScope.launch { updates.watch("u", { answer.await() }) { fail("closed") } }
        runCurrent()
        card.cancelAndJoin()
        answer.complete(listOf(MemberPresence("u", true)))
        updates.changed(MemberPresence("u", true))
    }
}

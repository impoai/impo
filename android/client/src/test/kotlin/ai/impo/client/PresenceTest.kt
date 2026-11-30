package ai.impo.client

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test
import java.io.IOException

@OptIn(ExperimentalCoroutinesApi::class)
class PresenceTest {
    private val chat = "aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa"
    private val task = "bbbbbbbb-bbbb-4bbb-8bbb-bbbbbbbbbbbb"

    @Test fun aDeviceThatIsNotActiveViewsNothing() {
        assertEquals(Presence(true, chat), Presence.of(true, chat))
        assertEquals(Presence(true, null), Presence.of(true, null))
        assertEquals(Presence(false, null), Presence.of(false, chat))
    }

    @Test fun theStateIsSentWhenTheStreamOpensAndAgainOnlyWhenItChanges() = runTest {
        val sent = mutableListOf<Presence>()
        val reporter = PresenceReporter(backgroundScope) { sent += it }
        reporter.update(true, chat); runCurrent()
        assertTrue("no stream yet", sent.isEmpty())
        reporter.streamOpened(); runCurrent()
        assertEquals(listOf(Presence(true, chat)), sent)
        reporter.update(true, chat); runCurrent()
        advanceTimeBy(120_000); runCurrent()
        assertEquals("unchanged: nothing is sent, and never on a timer", 1, sent.size)
        reporter.update(true, task); runCurrent()
        assertEquals("a session that comes on screen is reported at once", listOf(Presence(true, chat), Presence(true, task)), sent)
        reporter.streamClosed(); reporter.streamOpened(); runCurrent()
        assertEquals("opening a stream does not make the device active: the state is sent again", 3, sent.size)
        assertEquals(Presence(true, task), sent.last())
    }

    @Test fun movingFromOneSessionToAnotherReportsOnlyTheSessionOpened() = runTest {
        val sent = mutableListOf<Presence>()
        val reporter = PresenceReporter(backgroundScope) { sent += it }
        reporter.streamOpened(); reporter.update(true, chat); runCurrent()
        reporter.update(true, null); runCurrent()
        advanceTimeBy(120); runCurrent()
        assertEquals("no session for a moment, while the next page loads: not reported", listOf(Presence(true, chat)), sent)
        reporter.update(true, task); runCurrent()
        advanceTimeBy(5_000); runCurrent()
        assertEquals("only the session opened, once", listOf(Presence(true, chat), Presence(true, task)), sent)

        reporter.update(true, null); runCurrent()
        reporter.update(true, task); runCurrent()
        reporter.update(true, null); runCurrent()
        reporter.update(true, task); runCurrent()
        advanceTimeBy(5_000); runCurrent()
        assertEquals("the same session opened again: the server already holds it", 2, sent.size)

        reporter.update(true, null); runCurrent()
        advanceTimeBy(299); runCurrent()
        assertEquals(2, sent.size)
        advanceTimeBy(1); runCurrent()
        assertEquals("no session is on screen any more", listOf(Presence(true, chat), Presence(true, task), Presence(true, null)), sent)
        advanceTimeBy(120_000); runCurrent()
        assertEquals("never on a timer", 3, sent.size)
    }

    @Test fun leavingTheForegroundWhileNoSessionSettlesIsReportedAtOnce() = runTest {
        val sent = mutableListOf<Presence>()
        val reporter = PresenceReporter(backgroundScope) { sent += it }
        reporter.streamOpened(); reporter.update(true, chat); runCurrent()
        reporter.update(true, null); runCurrent()
        reporter.update(false, null); runCurrent()
        assertEquals(listOf(Presence(true, chat), Presence(false, null)), sent)
        advanceTimeBy(5_000); runCurrent()
        assertEquals("the state that was waiting is never sent", 2, sent.size)

        reporter.update(true, null); runCurrent()
        assertEquals("active with no session before: nothing to wait for", Presence(true, null), sent.last())
        reporter.update(true, task); runCurrent()
        reporter.update(true, null); runCurrent()
        reporter.streamClosed(); reporter.streamOpened(); runCurrent()
        assertEquals("a stream that opens does not cut the wait short", Presence(true, task), sent.last())
        advanceTimeBy(300); runCurrent()
        assertEquals(Presence(true, null), sent.last()); assertEquals(5, sent.size)
    }

    @Test fun oneReportAtATimeThenTheLatestState() = runTest {
        val sent = mutableListOf<Presence>()
        val first = CompletableDeferred<Unit>()
        val reporter = PresenceReporter(backgroundScope) { sent += it; if (sent.size == 1) first.await() }
        reporter.streamOpened(); reporter.update(true, chat); runCurrent()
        reporter.update(true, null); reporter.update(true, task); runCurrent()
        assertEquals("the first report has not answered", listOf(Presence(true, chat)), sent)
        first.complete(Unit); runCurrent()
        assertEquals("the state in between is never sent", listOf(Presence(true, chat), Presence(true, task)), sent)
    }

    @Test fun leavingTheForegroundIsReportedOnceAndAClosedStreamNeedsNoReport() = runTest {
        val sent = mutableListOf<Presence>()
        val reporter = PresenceReporter(backgroundScope) { sent += it }
        reporter.streamOpened(); reporter.update(true, chat); runCurrent()
        reporter.update(false, chat); runCurrent()
        assertEquals(listOf(Presence(true, chat), Presence(false, null)), sent)
        reporter.streamClosed(); reporter.update(false, null); runCurrent()
        assertEquals("already not active", 2, sent.size)
        reporter.update(true, task); runCurrent()
        assertEquals("active again without a stream: its opening sends the state", 2, sent.size)
        reporter.streamOpened(); runCurrent()
        assertEquals(Presence(true, task), sent.last())
        reporter.streamClosed(); reporter.update(false, null); runCurrent()
        assertEquals("closing the stream ended the presence at once", 3, sent.size)
    }

    @Test fun aFailedReportWaitsForTheNextChangeOrStream() = runTest {
        val sent = mutableListOf<Presence>()
        var offline = true
        val reporter = PresenceReporter(backgroundScope) { sent += it; if (offline) throw IOException("offline") }
        reporter.streamOpened(); reporter.update(true, chat); runCurrent()
        advanceTimeBy(120_000); runCurrent()
        assertEquals("not repeated", listOf(Presence(true, chat)), sent)
        offline = false
        reporter.streamClosed(); reporter.streamOpened(); runCurrent()
        assertEquals(listOf(Presence(true, chat), Presence(true, chat)), sent)
        offline = true
        reporter.update(true, task); runCurrent()
        offline = false
        reporter.update(true, chat); runCurrent()
        assertEquals("the next change is sent", Presence(true, chat), sent.last()); assertEquals(4, sent.size)
    }
}

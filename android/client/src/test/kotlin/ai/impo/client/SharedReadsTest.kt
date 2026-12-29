package ai.impo.client

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

/** One read per resource and space at a time, and account lists not read again on a Group switch (iOS network trim). */
@OptIn(ExperimentalCoroutinesApi::class)
class SharedReadsTest {
    /** As AppViewModel's shared launch: start when the gate says so, read again while it asks, release at the end. */
    private fun shared(gate: RefreshGate, scope: CoroutineScope, key: String, changed: Boolean, read: suspend () -> Unit) {
        if (!gate.begin(key, changed)) return
        scope.launch { try { do { read() } while (gate.end(key)) } catch (_: java.io.IOException) { } }.invokeOnCompletion { gate.release(key) }
    }

    @Test fun aSecondCallerJoinsTheRunningRead() {
        val gate = RefreshGate()
        assertTrue(gate.begin("family", changed = false))
        assertFalse("joined", gate.begin("family", changed = false))
        assertTrue("another resource reads on its own", gate.begin("gadgets", changed = false))
        assertFalse("no change came: done", gate.end("family"))
        assertFalse(gate.isRunning("family"))
        assertTrue("the next call starts a new read", gate.begin("family", changed = false))
    }

    @Test fun aChangeWhileARunningReadRunsItOnceMore() {
        val gate = RefreshGate()
        gate.begin("chat", changed = false)
        assertFalse(gate.begin("chat", changed = true))
        assertFalse("two changes still read once more", gate.begin("chat", changed = true))
        assertTrue("read again", gate.end("chat"))
        assertTrue(gate.isRunning("chat"))
        assertFalse(gate.end("chat"))
        gate.begin("chat", changed = false); gate.begin("chat", changed = true)
        gate.release("chat")
        assertFalse("a failed read leaves nothing behind", gate.isRunning("chat"))
        assertTrue(gate.begin("chat", changed = false))
        assertFalse("its asked-for second read went with it", gate.end("chat"))
    }

    @Test fun aGroupSwitchReadsEachResourceOnceAndANoticeOnceMore() = runTest {
        val gate = RefreshGate()
        var requests = 0
        var answer = CompletableDeferred<Unit>()
        val read: suspend () -> Unit = { requests++; answer.await() }
        shared(gate, backgroundScope, "gadgets", changed = false, read)
        shared(gate, backgroundScope, "gadgets", changed = false, read)
        shared(gate, backgroundScope, "gadgets", changed = false, read)
        runCurrent()
        assertEquals("the switch, the screen's lease and the stream's first version: one request", 1, requests)
        shared(gate, backgroundScope, "gadgets", changed = true, read)
        runCurrent()
        assertEquals("a notice waits for the running read", 1, requests)
        val first = answer; answer = CompletableDeferred(); first.complete(Unit); runCurrent()
        assertEquals("then reads once more", 2, requests)
        answer.complete(Unit); runCurrent()
        assertFalse(gate.isRunning("gadgets"))
        shared(gate, backgroundScope, "gadgets", changed = false, read); runCurrent()
        assertEquals("a later caller reads again", 3, requests)
    }

    @Test fun aFailedReadLetsTheNextCallerRead() = runTest {
        val gate = RefreshGate()
        var requests = 0
        shared(gate, backgroundScope, "family", changed = false) { requests++; throw java.io.IOException("offline") }
        runCurrent()
        assertFalse(gate.isRunning("family"))
        shared(gate, backgroundScope, "family", changed = false) { requests++ }
        runCurrent()
        assertEquals(2, requests)
    }

    @Test fun accountListsReadInTheLastMinuteAreFresh() {
        val reads = FreshReads()
        val contexts = "https://api|alice|s1|contexts"
        assertFalse("never read", reads.fresh(contexts, 1_000))
        reads.read(contexts, 1_000)
        assertTrue("a Group switch 15 s later reads nothing", reads.fresh(contexts, 16_000))
        assertTrue(reads.fresh(contexts, 60_999))
        assertFalse("a minute later it reads again", reads.fresh(contexts, 61_000))
        assertFalse("another login or list is its own", reads.fresh("https://api|bob|s2|contexts", 2_000))
        assertFalse("a clock that went back counts as not read", reads.fresh(contexts, 500))
        reads.forget(contexts)
        assertFalse(reads.fresh(contexts, 2_000))
    }

    @Test fun accountReadsAreReadOncePerLoginOnASwitchAndWhenStaleOnAForegroundReturn() {
        val reads = FreshReads()
        val contexts = "login-1|contexts"
        assertTrue("cold start reads", reads.needed(contexts, ReadNeed.OncePerLogin, 0))
        reads.read(contexts, 0)
        assertFalse("Cedar, 64 s later: a switch does not read it again", reads.needed(contexts, ReadNeed.OncePerLogin, 64_000))
        assertFalse(reads.needed(contexts, ReadNeed.WhenStale, 30_000))
        assertTrue("a foreground return after a minute reads", reads.needed(contexts, ReadNeed.WhenStale, 64_000))
        assertTrue("a notice, a write or pull to refresh always reads", reads.needed(contexts, ReadNeed.Always, 1_000))
        assertTrue("another login reads its own", reads.needed("login-2|contexts", ReadNeed.OncePerLogin, 1_000))
        reads.read("login-1|models|en-US", 0)
        assertFalse(reads.needed("login-1|models|en-US", ReadNeed.OncePerLogin, 500_000))
        assertTrue("the model catalog is read again in another interface language", reads.needed("login-1|models|zh-CN", ReadNeed.OncePerLogin, 500_000))
    }

    @Test fun aFailedReadWaitsBeforeTheNextCallerReadsAgain() {
        val backoff = ReadBackoff()
        val key = "login-1|gadgets"
        assertFalse(backoff.waiting(key, 0))
        backoff.failed(key, 0)
        assertTrue("16 s later the next Group open shows the kept list and its error", backoff.waiting(key, 16_000))
        assertFalse("after 30 s the next caller reads", backoff.waiting(key, 30_000))
        backoff.failed(key, 32_000)
        assertTrue("then it waits 60 s", backoff.waiting(key, 91_999))
        assertFalse(backoff.waiting(key, 92_000))
        repeat(10) { backoff.failed(key, 100_000) }
        assertTrue(backoff.waiting(key, 399_999))
        assertFalse("never more than 5 minutes", backoff.waiting(key, 400_000))
        backoff.succeeded(key)
        assertFalse("a success ends the wait", backoff.waiting(key, 100_001))
        backoff.failed(key, 0)
        assertTrue(backoff.waiting(key, 29_999)); assertFalse("and the next failure starts again from 30 s", backoff.waiting(key, 30_000))
        assertFalse("another login is its own", backoff.waiting("login-2|gadgets", 1))
    }

    @Test fun aFailingListIsNotReadAgainByTheOtherCallersOrTheNextOpens() = runTest {
        val backoff = ReadBackoff()
        val key = "login-1|gadgets"
        var requests = 0
        var gate = RefreshGate()
        fun refresh(explicit: Boolean = false) {
            if (!explicit && backoff.waiting(key, currentTime)) return
            shared(gate, backgroundScope, "gadgets", changed = explicit) { requests++; backoff.failed(key, currentTime); throw java.io.IOException("503") }
        }
        repeat(6) { open ->
            if (open > 0) advanceTimeBy(16_000)
            gate = RefreshGate()
            refresh(); runCurrent()
            refresh(); runCurrent()
            refresh(); runCurrent()
            assertEquals("open $open: the switch read, then the screen and the first version wait", if (open < 2) 1 else 2, requests)
        }
        refresh(explicit = true); runCurrent()
        assertEquals("Retry reads at once", 3, requests)
    }
}

package ai.impo.ui

import ai.impo.client.ApiException
import ai.impo.client.ConversationMessage
import ai.impo.client.ConversationState
import ai.impo.client.ReplyEnd
import ai.impo.nativebridge.ComposerVoiceGate
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.*
import org.junit.Assert.*
import org.junit.Test

/** Auto read and the read-aloud stop rules (contracts/message-actions.md). */
@OptIn(ExperimentalCoroutinesApi::class)
class AutoReadTest {
    @get:org.junit.Rule val translations: org.junit.rules.TestRule = ai.impo.TestAppCatalog()
    private class MemoryStore(var value: Boolean? = null) : AutoReadStore {
        override fun load() = value ?: false
        override fun save(on: Boolean) { value = on }
    }

    /** Plays nothing; the test says when a clip starts or ends. */
    private class FakePlayer : ReplyPlayer {
        val urls = mutableListOf<String>()
        var stops = 0
        var started: () -> Unit = {}
        var stalled: () -> Unit = {}
        var ended: () -> Unit = {}
        override fun play(url: String, started: () -> Unit, stalled: () -> Unit, ended: () -> Unit, failed: () -> Unit): Boolean {
            urls += url; this.started = started; this.stalled = stalled; this.ended = ended; return true
        }
        override fun stop() { stops++ }
    }

    private fun reply(id: String, text: String = "The answer", status: String = "completed") = ConversationMessage(id, "assistant", 2, text, status)
    private fun chat(end: ReplyEnd?, vararg messages: ConversationMessage) =
        ConversationState(conversationId = "main", messages = listOf(ConversationMessage("user", "user", 1, "Hello", "completed")) + messages, replyEnded = end)
    private fun notFound() = ApiException(404, "not_found", "Not found")
    /** Runs the reader's work, which lives in backgroundScope, well past the last retry. */
    private fun TestScope.settle() { advanceTimeBy(10_000); runCurrent() }

    // The switch

    @Test fun theSwitchIsOffByDefaultAndRemembersEachTap() {
        val store = MemoryStore()
        val switch = AutoReadSwitch(store)
        assertFalse(switch.on.value)
        var stops = 0
        assertEquals("Replies will be read aloud", switch.toggle { stops++ })
        assertTrue(switch.on.value); assertEquals(true, store.value)
        assertEquals("Turning it on reads nothing and stops nothing", 0, stops)
        // A new Main Chat, a switch of space or a sign-out reads the same device value.
        assertTrue(AutoReadSwitch(store).on.value)
        assertEquals("Replies won't be read aloud", switch.toggle { stops++ })
        assertFalse(switch.on.value); assertEquals(false, store.value)
        assertEquals("Turning it off stops a reply that is reading", 1, stops)
        assertFalse(AutoReadSwitch(store).on.value)
        assertEquals("chat.autoRead", AutoReadSwitch.Key)
    }

    // Which replies are read

    private class Harness(on: Boolean = true) {
        val switch = AutoReadSwitch(MemoryStore(on))
        var inFront = true
        val reads = mutableListOf<String>()
        val autoRead = MainChatAutoRead(switch, { inFront }) { reads += it }
    }

    @Test fun theReplyToThisDevicesSendIsReadWhenItEndsWithMainChatInFront() {
        val h = Harness()
        h.autoRead.observe(chat(null))
        h.autoRead.observe(chat(null, reply("a1", status = "running")))
        assertTrue(h.reads.isEmpty())
        val end = ReplyEnd("a1", failed = false, sentHere = true)
        h.autoRead.observe(chat(end, reply("a1")))
        assertEquals(listOf("a1"), h.reads)
        // Later states carry the same end (a sync, the usage read): it is read once.
        h.autoRead.observe(chat(end, reply("a1", "The answer, re-read")))
        assertEquals(listOf("a1"), h.reads)
    }

    @Test fun nothingIsReadWhileTheSwitchIsOff() {
        val h = Harness(on = false)
        h.autoRead.observe(chat(null))
        h.autoRead.observe(chat(ReplyEnd("a1", false, true), reply("a1")))
        assertTrue(h.reads.isEmpty())
    }

    @Test fun whatWasThereWhenMainChatOpenedIsNeverRead() {
        // History, the device cache, a sync or a switch of space: the first state, even one that holds an end.
        val h = Harness()
        h.autoRead.observe(chat(ReplyEnd("a1", false, true), reply("a1")))
        h.autoRead.observe(chat(ReplyEnd("a1", false, true), reply("a1"), reply("a0", "Older page")))
        assertTrue(h.reads.isEmpty())
        // A page of history adds finished replies but no live end.
        val loaded = Harness()
        loaded.autoRead.observe(chat(null))
        loaded.autoRead.observe(chat(null, reply("a1"), reply("a2")))
        assertTrue(loaded.reads.isEmpty())
    }

    @Test fun repliesThisDeviceDidNotAskForAreNotRead() {
        // A reply already running when the chat opened, sent from another device, or by another Family member.
        val h = Harness()
        h.autoRead.observe(chat(null))
        h.autoRead.observe(chat(ReplyEnd("a1", failed = false, sentHere = false), reply("a1")))
        assertTrue(h.reads.isEmpty())
    }

    @Test fun failedCancelledAndEmptyRepliesAreNotRead() {
        val h = Harness()
        h.autoRead.observe(chat(null))
        h.autoRead.observe(chat(ReplyEnd("a1", failed = true, sentHere = true), reply("a1", status = "failed")))
        h.autoRead.observe(chat(ReplyEnd("a2", failed = false, sentHere = true), reply("a2", status = "cancelled")))
        h.autoRead.observe(chat(ReplyEnd("a3", failed = false, sentHere = true), reply("a3", text = "  ")))
        assertTrue(h.reads.isEmpty())
    }

    @Test fun aReplyThatEndsBehindAnotherTabOrInTheBackgroundIsNotReadOnReturn() {
        val h = Harness()
        h.autoRead.observe(chat(null))
        h.inFront = false // another tab, a Call, Settings, or the app in the background
        val end = ReplyEnd("a1", false, true)
        h.autoRead.observe(chat(end, reply("a1")))
        h.inFront = true
        h.autoRead.observe(chat(end, reply("a1")))
        assertTrue(h.reads.isEmpty())
        h.autoRead.observe(chat(ReplyEnd("a2", false, true), reply("a1"), reply("a2")))
        assertEquals(listOf("a2"), h.reads)
    }

    // Reading

    @Test fun aTapReadsAndATapOnTheStopButtonStops() = runTest {
        val player = FakePlayer()
        val reader = ReplyReader(backgroundScope, player)
        reader.toggle("a1") { "https://api/speech/1" }
        assertEquals(ReplyReader.Reading("a1", ReplyReader.Phase.LOADING), reader.state.value)
        runCurrent()
        assertEquals(listOf("https://api/speech/1"), player.urls)
        player.started()
        assertEquals(ReplyReader.Phase.PLAYING, reader.state.value?.phase)
        reader.toggle("a1") { error("not asked") }
        assertNull(reader.state.value); assertEquals(2, player.stops)
    }

    @Test fun anAutomaticReadAsksAgainAfterOneAndThreeSecondsThenPlays() = runTest {
        val player = FakePlayer()
        val reader = ReplyReader(backgroundScope, player)
        val asked = mutableListOf<Long>()
        val answers = ArrayDeque(listOf<() -> String>({ throw notFound() }, { throw ApiException(409, "nothing_to_read", "Nothing") }, { "https://api/speech/1" }))
        reader.autoRead("a1") { asked += currentTime; answers.removeFirst()() }
        runCurrent()
        assertEquals(listOf(0L), asked)
        // While it waits, the reply shows the filled stop button with a spinner.
        assertEquals(ReplyReader.Reading("a1", ReplyReader.Phase.LOADING), reader.state.value)
        advanceTimeBy(1_000); runCurrent()
        assertEquals(listOf(0L, 1_000L), asked)
        advanceTimeBy(3_000); runCurrent()
        assertEquals(listOf(0L, 1_000L, 4_000L), asked)
        assertEquals(listOf("https://api/speech/1"), player.urls)
        player.started()
        assertEquals(ReplyReader.Phase.PLAYING, reader.state.value?.phase)
    }

    @Test fun anAutomaticReadGivesUpWithTheUsualFailureAfterTheSecondRetry() = runTest {
        val reader = ReplyReader(backgroundScope, FakePlayer())
        val failures = mutableListOf<Pair<String, Long>>()
        backgroundScope.launch { reader.failures.collect { failures += it to currentTime } }
        var asks = 0
        reader.autoRead("a1") { asks++; throw notFound() }
        settle()
        assertEquals(3, asks)
        assertEquals(listOf("a1" to 4_000L), failures); assertNull(reader.state.value)
    }

    @Test fun aTapThatFindsNoLinkFailsAtOnce() = runTest {
        val reader = ReplyReader(backgroundScope, FakePlayer())
        val failures = mutableListOf<String>()
        backgroundScope.launch { reader.failures.collect { failures += it } }
        var asks = 0
        reader.toggle("a1") { asks++; throw notFound() }
        settle()
        assertEquals(1, asks); assertEquals(listOf("a1"), failures)
    }

    @Test fun aTapInTheRowASendOrTheSwitchCancelsThePendingRetries() = runTest {
        for (cancel in listOf<(ReplyReader) -> Unit>({ it.cancelRetries() }, { it.stop() })) {
            val reader = ReplyReader(backgroundScope, FakePlayer())
            val failures = mutableListOf<String>()
            val collector = backgroundScope.launch { reader.failures.collect { failures += it } }
            var asks = 0
            reader.autoRead("a1") { asks++; throw notFound() }
            runCurrent(); advanceTimeBy(500)
            cancel(reader)
            assertNull("The stop button goes back to idle", reader.state.value)
            settle()
            assertEquals(1, asks); assertTrue(failures.isEmpty())
            collector.cancel()
        }
    }

    @Test fun aCancelWhileTheLinkIsAskedForStillPlaysAnAnswerButAsksNoMore() = runTest {
        val player = FakePlayer()
        val reader = ReplyReader(backgroundScope, player)
        var answer: () -> String = { "https://api/speech/1" }
        reader.autoRead("a1") { kotlinx.coroutines.delay(200); answer() }
        runCurrent(); reader.cancelRetries(); settle()
        assertEquals(listOf("https://api/speech/1"), player.urls)
        assertEquals("a1", reader.state.value?.messageId)

        answer = { throw notFound() }
        var asks = 0
        reader.autoRead("a2") { asks++; kotlinx.coroutines.delay(200); answer() }
        runCurrent(); reader.cancelRetries(); settle()
        assertEquals(1, asks); assertNull(reader.state.value)
    }

    @Test fun aNewerReadReplacesTheFirstAndItsRetries() = runTest {
        val player = FakePlayer()
        val reader = ReplyReader(backgroundScope, player)
        var firstAsks = 0
        reader.autoRead("a1") { firstAsks++; throw notFound() }
        runCurrent()
        reader.autoRead("a2") { "https://api/speech/2" }
        settle()
        assertEquals(1, firstAsks)
        assertEquals(listOf("https://api/speech/2"), player.urls)
        assertEquals("a2", reader.state.value?.messageId)
        // A replaced clip's late end changes nothing for the read that replaced it.
        val replacedEnd = player.ended
        reader.toggle("a3") { "https://api/speech/3" }; runCurrent()
        replacedEnd()
        assertEquals("a3", reader.state.value?.messageId)
    }

    @Test fun theEndOfTheClipReturnsTheButtonToIdle() = runTest {
        val player = FakePlayer()
        val reader = ReplyReader(backgroundScope, player)
        reader.autoRead("a1") { "https://api/speech/1" }
        runCurrent(); player.started(); player.ended()
        assertNull(reader.state.value)
    }

    @Test fun aStallShowsLoadingUntilTheClipPlaysAgain() = runTest {
        val player = FakePlayer()
        val reader = ReplyReader(backgroundScope, player)
        reader.autoRead("a1") { "https://api/speech/1" }
        runCurrent(); player.started()
        player.stalled()
        assertEquals(ReplyReader.Reading("a1", ReplyReader.Phase.LOADING), reader.state.value)
        assertEquals(HeaderSpeech.None, HeaderSpeech.of(reader.state.value?.phase, motion = true))
        reader.cancelRetries()
        assertEquals("a stall is not a wait for the link", "a1", reader.state.value?.messageId)
        player.started()
        assertEquals(ReplyReader.Reading("a1", ReplyReader.Phase.PLAYING), reader.state.value)
        player.ended()
        assertNull(reader.state.value)
    }

    @Test fun aStopDuringAStallStaysStoppedWhenTheOldClipResumes() = runTest {
        val player = FakePlayer()
        val reader = ReplyReader(backgroundScope, player)
        reader.toggle("a1") { "https://api/speech/1" }
        runCurrent(); player.started(); player.stalled()
        reader.toggle("a1") { error("not asked") }
        assertNull(reader.state.value); assertEquals(2, player.stops)
        player.started(); player.stalled()
        assertNull(reader.state.value)
    }

    @Test fun aStallOrResumeFromAReplacedClipChangesNothing() = runTest {
        val player = FakePlayer()
        val reader = ReplyReader(backgroundScope, player)
        reader.toggle("a1") { "https://api/speech/1" }
        runCurrent(); player.started()
        val oldStalled = player.stalled; val oldStarted = player.started
        reader.toggle("a2") { "https://api/speech/2" }; runCurrent(); player.started()
        oldStalled()
        assertEquals(ReplyReader.Reading("a2", ReplyReader.Phase.PLAYING), reader.state.value)
        player.stalled(); oldStarted()
        assertEquals(ReplyReader.Reading("a2", ReplyReader.Phase.LOADING), reader.state.value)
    }

    // Voice input and Call

    @Test fun holdToTalkStopsReadAloudBeforeTheMicrophoneOpens() = runTest {
        val player = FakePlayer()
        val reader = ReplyReader(backgroundScope, player)
        reader.autoRead("a1") { "https://api/speech/1" }
        runCurrent(); player.started()
        val gate = ComposerVoiceGate(blocked = { null }, beforeCapture = { reader.stop() })
        try {
            assertNull(gate.open())
            assertNull(reader.state.value)
        } finally { gate.close() }
        // A hold refused before capture (the conversation changed) leaves reading alone.
        reader.toggle("a2") { "https://api/speech/2" }; runCurrent()
        val blocked = ComposerVoiceGate(blocked = { "This conversation changed." }, beforeCapture = { reader.stop() })
        try { assertEquals("This conversation changed.", blocked.open()); assertEquals("a2", reader.state.value?.messageId) } finally { blocked.close() }
    }
}

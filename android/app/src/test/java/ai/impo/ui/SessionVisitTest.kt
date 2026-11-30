package ai.impo.ui

import androidx.compose.runtime.*
import androidx.compose.runtime.snapshots.Snapshot
import ai.impo.client.ConversationMessage
import ai.impo.client.ReadState
import ai.impo.client.SessionReads
import ai.impo.client.SessionUnread
import ai.impo.client.SessionVisit
import ai.impo.client.merged
import ai.impo.client.reading
import ai.impo.client.unreadSeparator
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class SessionVisitTest {
    private val chat = "aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa"
    private val routes = linkedSetOf("chat", "brief")
    private class NoViews : AbstractApplier<Unit>(Unit) {
        override fun insertTopDown(index: Int, instance: Unit) = Unit
        override fun insertBottomUp(index: Int, instance: Unit) = Unit
        override fun remove(index: Int, count: Int) = Unit
        override fun move(from: Int, to: Int, count: Int) = Unit
        override fun onClear() = Unit
    }
    private fun message(sequence: Int, role: String = "assistant") = ConversationMessage("m$sequence", role, sequence, "text", "completed")
    private fun unreadFrom(sequence: Int) = ReadState(sessions = listOf(SessionUnread(chat, lastReadSeq = sequence)))

    @Test fun aRetainedPageTakesANewCursorOnReturnAndShowsTheSeparatorOnceItsMessagesArrive() = runTest {
        val clock = BroadcastFrameClock()
        val recomposer = Recomposer(coroutineContext + clock)
        val runner = launch(UnconfinedTestDispatcher(testScheduler) + clock) { recomposer.runRecomposeAndApplyChanges() }
        val composition = Composition(NoViews(), recomposer)
        var selected by mutableStateOf("chat")
        var reads by mutableStateOf(SessionReads())
        var loaded by mutableStateOf(false)
        var round by mutableStateOf(0)
        var messages by mutableStateOf((1..4).map { message(it, if (it % 2 == 0) "assistant" else "user") })
        val visits = mutableListOf<SessionVisit?>()
        val separators = mutableListOf<String?>()
        var frame = 0L
        fun settle() {
            Snapshot.sendApplyNotifications(); runCurrent()
            clock.sendFrame(++frame * 16_000_000); runCurrent()
        }
        try {
            composition.setContent {
                RetainedTabContent(selected, routes) { route, visible ->
                    CompositionLocalProvider(LocalTabVisible provides visible) {
                        if (route == "chat") {
                            val visit = rememberSessionVisit(reads, loaded, round, chat, Unit)
                            val separator = visit?.unreadFrom?.let { unreadSeparator(messages, it, hasOlder = false) }
                            SideEffect { visits += visit; separators += separator }
                        }
                    }
                }
            }
            settle()
            assertNull("no visit before the read state is known", visits.last())
            reads = reads.merged(unreadFrom(2)); loaded = true; settle()
            assertEquals(SessionVisit(2, 0), visits.last())
            assertEquals("m4", separators.last())
            reads = reads.reading(chat, 4, remaining = 0); settle()
            assertEquals("reading does not move the separator of this visit", SessionVisit(2, 0), visits.last())
            assertEquals("m4", separators.last())

            selected = "brief"; settle()
            reads = reads.merged(unreadFrom(5)); settle()
            assertEquals("a hidden page does not begin a visit", SessionVisit(2, 0), visits.last())
            selected = "chat"; settle()
            assertEquals("the return begins a visit with the cursor the session has then", SessionVisit(5, 0), visits.last())
            assertNull("the page still holds the messages it had when it left", separators.last())
            messages = messages + message(5, "user") + message(6); settle()
            assertEquals("the separator shows as soon as the unread reply is loaded", "m6", separators.last())
            reads = reads.reading(chat, 6, remaining = 0); settle()
            messages = messages + message(7, "user") + message(8); settle()
            assertEquals(SessionVisit(5, 0), visits.last())
            assertEquals("m6", separators.last())

            reads = reads.merged(unreadFrom(9)); settle()
            assertEquals("a reply that arrives while the session is on screen takes no new separator", SessionVisit(5, 0), visits.last())
            round = 1; settle()
            assertEquals("back in the foreground, the first server read gives the visit its new cursor", SessionVisit(9, 1), visits.last())
            messages = messages + message(9, "user") + message(10); settle()
            assertEquals("m10", separators.last())
            reads = reads.reading(chat, 10, remaining = 0); round = 2; settle()
            assertEquals("nothing arrived while the app was away: the separator stays", SessionVisit(9, 2), visits.last())
            assertEquals("m10", separators.last())
        } finally {
            composition.dispose(); recomposer.close(); runner.join()
        }
    }
}

package ai.impo.ui

import androidx.compose.runtime.*
import androidx.compose.runtime.snapshots.Snapshot
import androidx.lifecycle.Lifecycle
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.advanceTimeBy
import org.junit.Assert.*
import org.junit.Test

/** A real Compose runtime host, without an Activity, emulator, UI tree or instrumented runner. */
@OptIn(ExperimentalCoroutinesApi::class)
class RetainedTabsTest {
    private val routes = linkedSetOf("chat", "brief", "gadgets", "memories")
    private class NoViews : AbstractApplier<Unit>(Unit) {
        override fun insertTopDown(index: Int, instance: Unit) = Unit
        override fun insertBottomUp(index: Int, instance: Unit) = Unit
        override fun remove(index: Int, count: Int) = Unit
        override fun move(from: Int, to: Int, count: Int) = Unit
        override fun onClear() = Unit
    }

    @Test fun lazyPagesKeepRememberedStateAndOnlyVisibleWorkRuns() = runTest {
        val clock = BroadcastFrameClock()
        val recomposer = Recomposer(coroutineContext + clock)
        val runner = launch(UnconfinedTestDispatcher(testScheduler) + clock) { recomposer.runRecomposeAndApplyChanges() }
        val composition = Composition(NoViews(), recomposer)
        var selected by mutableStateOf("chat")
        var account by mutableStateOf("alice:live")
        var readPosition by mutableStateOf<Int?>(null)
        val created = mutableListOf<String>()
        val disposed = mutableListOf<String>()
        val active = mutableSetOf<String>()
        val reads = mutableListOf<String>()
        val drafts = mutableMapOf<String, MutableState<String>>()
        val positions = mutableMapOf<String, MutableState<Int>>()
        val visitPositions = mutableMapOf<String, Int?>()
        val viewports = mutableMapOf<String, TabViewport>()
        var frame = 0L
        fun settle() {
            Snapshot.sendApplyNotifications(); runCurrent()
            clock.sendFrame(++frame * 16_000_000); runCurrent()
        }
        try {
            composition.setContent {
                key(account) {
                    RetainedTabContent(selected, routes) { route, visible ->
                        CompositionLocalProvider(LocalTabVisible provides visible) {
                            val id = "$account:$route"
                            val draft = remember { created += id; mutableStateOf("") }
                            val position = remember { mutableStateOf(0) }
                            val visitPosition = rememberPageVisitSnapshot(readPosition)
                            val viewport = LocalTabViewport.current!!
                            SideEffect { drafts[id] = draft; positions[id] = position; visitPositions[id] = visitPosition; viewports[id] = viewport }
                            DisposableEffect(Unit) { onDispose { disposed += id } }
                            VisibleLaunchedEffect(Unit) {
                                active += id
                                try { delay(1_000); reads += id; awaitCancellation() }
                                finally { active -= id }
                            }
                        }
                    }
                }
            }
            settle()
            assertEquals(listOf("alice:live:chat"), created)
            val chatDraft = drafts.getValue("alice:live:chat")
            val chatPosition = positions.getValue("alice:live:chat")
            assertFalse(viewports.getValue("alice:live:chat").preserving)
            chatDraft.value = "Unsent draft"; chatPosition.value = 42
            assertNull(visitPositions["alice:live:chat"])
            readPosition = 1; settle()
            assertEquals(1, visitPositions["alice:live:chat"])
            readPosition = 3; settle()
            assertEquals(1, visitPositions["alice:live:chat"]) // New marks stay during this visit.
            selected = "brief"; settle()
            readPosition = 4; settle()
            assertEquals(3, visitPositions["alice:live:brief"])
            assertEquals(1, visitPositions["alice:live:chat"]) // Hidden data does not start a visit.
            selected = "chat"; settle()
            assertEquals(4, visitPositions["alice:live:chat"]) // Returning refreshes only presentation.
            assertTrue(viewports.getValue("alice:live:chat").preserving)
            viewports.getValue("alice:live:chat").reveal(); settle()
            assertFalse(viewports.getValue("alice:live:chat").preserving)
            selected = "brief"; readPosition = Int.MAX_VALUE; settle()
            selected = "chat"; settle()
            assertEquals(Int.MAX_VALUE, visitPositions["alice:live:chat"])
            assertTrue(viewports.getValue("alice:live:chat").preserving)
            selected = "brief"; readPosition = 12; settle()
            selected = "chat"; settle()
            assertEquals(12, visitPositions["alice:live:chat"]) // An all-read visit cannot pin the next snapshot.
            repeat(4) {
                for (tab in listOf("brief", "gadgets", "memories", "chat")) {
                    selected = tab; settle()
                    assertEquals(setOf("alice:live:$tab"), active)
                }
            }
            assertEquals(4, created.size)
            assertTrue(disposed.isEmpty())
            assertSame(chatDraft, drafts["alice:live:chat"])
            assertEquals("Unsent draft", drafts.getValue("alice:live:chat").value)
            assertSame(chatPosition, positions["alice:live:chat"])
            assertEquals(42, positions.getValue("alice:live:chat").value)
            selected = "brief"; settle()
            advanceTimeBy(1_001); runCurrent()
            assertEquals(listOf("alice:live:brief"), reads) // Hidden Chat's pending read was cancelled.
            selected = "task/123"; settle()
            assertTrue(active.isEmpty()); assertEquals(4, created.size)
            account = "bob:live"; selected = "chat"; settle()
            assertEquals(4, disposed.size)
            assertEquals("", drafts.getValue("bob:live:chat").value)
            assertEquals(setOf("bob:live:chat"), active)
            account = "bob:fixture"; settle()
            assertEquals(5, disposed.size)
            assertEquals(setOf("bob:fixture:chat"), active)
        } finally {
            composition.dispose(); recomposer.close(); runner.join()
        }
        assertTrue(active.isEmpty())
        assertEquals(created.size, disposed.size)
    }

    @Test fun hiddenLifecycleNeverResumesAndCannotOutliveItsParent() {
        assertEquals(Lifecycle.State.CREATED, tabLifecycleState(Lifecycle.State.RESUMED, false))
        assertEquals(Lifecycle.State.RESUMED, tabLifecycleState(Lifecycle.State.RESUMED, true))
        assertEquals(Lifecycle.State.CREATED, tabLifecycleState(Lifecycle.State.CREATED, true))
        assertEquals(Lifecycle.State.INITIALIZED, tabLifecycleState(Lifecycle.State.INITIALIZED, false))
        assertEquals(Lifecycle.State.DESTROYED, tabLifecycleState(Lifecycle.State.DESTROYED, false))
    }

    @Test fun resumedCollectorsCannotApplyTheSameDraftOrUploadTwice() {
        data class Draft(val text: String)
        val deliveries = PageDelivery()
        val first = Draft("Discuss this post")
        assertFalse(deliveries.accept(null))
        assertTrue(deliveries.accept(first))
        assertFalse(deliveries.accept(first)) // A stopped collector's last value on return.
        assertFalse(deliveries.accept(null))
        assertFalse(deliveries.accept(first)) // Even after a hide/show cycle before the latest flow emission.
        assertTrue(deliveries.accept(Draft("Discuss this post"))) // A new user action may have identical text.
        assertTrue(PageDelivery().accept(first)) // A new account/page has its own delivery lifetime.
    }
}

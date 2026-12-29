package ai.impo.ui

import ai.impo.data.FileDraft

import ai.impo.client.UploadedAttachment
import androidx.compose.runtime.AbstractApplier
import androidx.compose.runtime.BroadcastFrameClock
import androidx.compose.runtime.Composition
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.Recomposer
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.LocalSaveableStateRegistry
import androidx.compose.runtime.saveable.SaveableStateRegistry
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class GadgetConversationTabTest {
    private class NoViews : AbstractApplier<Unit>(Unit) {
        override fun insertTopDown(index: Int, instance: Unit) = Unit
        override fun insertBottomUp(index: Int, instance: Unit) = Unit
        override fun remove(index: Int, count: Int) = Unit
        override fun move(from: Int, to: Int, count: Int) = Unit
        override fun onClear() = Unit
    }

    private class GadgetPage {
        var selected by mutableStateOf<String?>("desk")
        var tab by mutableStateOf("conversation")
        var dockVisible by mutableStateOf(true)
        var held: String? = null
        val opened = mutableListOf<String>()
        var draft: MutableState<String>? = null
        var shown: ComposerAttachments? = null
    }

    private fun TestScope.onGadgetPage(check: (GadgetPage, () -> Unit) -> Unit) {
        val clock = BroadcastFrameClock()
        val recomposer = Recomposer(coroutineContext + clock)
        val runner = launch(UnconfinedTestDispatcher(testScheduler) + clock) { recomposer.runRecomposeAndApplyChanges() }
        val stores = ComposerAttachmentStores(StandardTestDispatcher(testScheduler))
        val page = GadgetPage()
        var frame = 0L
        fun settle() {
            Snapshot.sendApplyNotifications(); runCurrent()
            clock.sendFrame(++frame * 16_000_000); runCurrent()
        }
        val registry = SaveableStateRegistry(null) { true }
        val composition = Composition(NoViews(), recomposer)
        try {
            composition.setContent {
                CompositionLocalProvider(LocalSaveableStateRegistry provides registry, LocalTabVisible provides page.dockVisible) {
                    val selected = page.selected
                    val kept = rememberKeptGadgetConversation(selected, selected?.let { "task-1" }) { task ->
                        rememberComposerAttachments(stores, "task" to ("alice" to task), { "alice" }) { false }
                    }
                    if (selected != null && page.tab == "conversation") kept.SaveableStateProvider("$selected:task-1") {
                        OpenTaskOnce("task-1", { "alice" }, { page.held }) { page.opened += "task-1"; page.held = "task-1" }
                        val text = rememberSaveable { mutableStateOf("") }
                        val store = rememberComposerAttachments(stores, "task" to ("alice" to "task-1"), { "alice" }) { false }
                        SideEffect { page.draft = text; page.shown = store }
                    }
                }
            }
            settle()
            check(page, ::settle)
        } finally {
            composition.dispose()
            runner.cancel()
            recomposer.cancel()
        }
    }

    private fun attach(store: ComposerAttachments, finish: CompletableDeferred<Unit>) =
        store.add(FileDraft("a", "a.jpg", "image/jpeg", byteArrayOf(1)), { finish.await(); UploadedAttachment(it.id, it.name, it.type, 1, "ready") })

    @Test fun theGadgetConversationKeepsItsDraftUploadsAndSessionAcrossTheDeviceTab() = runTest {
        onGadgetPage { page, settle ->
            assertEquals(listOf("task-1"), page.opened)
            val first = page.shown!!
            val finish = CompletableDeferred<Unit>()
            attach(first, finish)
            page.draft!!.value = "Pack the charger"
            settle()
            page.tab = "device"; settle()
            finish.complete(Unit); settle()
            page.tab = "conversation"; settle()
            assertSame(first, page.shown)
            assertEquals(listOf("a"), page.shown!!.files.map { it.id })
            assertEquals("Pack the charger", page.draft!!.value)
            assertEquals(listOf("task-1"), page.opened)
            page.dockVisible = false; settle()
            page.dockVisible = true; settle()
            assertEquals(listOf("task-1"), page.opened)
            page.held = "task-2"
            page.dockVisible = false; settle()
            page.dockVisible = true; settle()
            assertEquals(listOf("task-1", "task-1"), page.opened)
            assertEquals("Pack the charger", page.draft!!.value)
        }
    }

    @Test fun leavingTheGadgetPageClearsTheDraftWithTheAttachments() = runTest {
        onGadgetPage { page, settle ->
            val first = page.shown!!
            val finish = CompletableDeferred<Unit>()
            attach(first, finish)
            page.draft!!.value = "Pack the charger"
            settle()
            page.selected = null; settle()
            finish.complete(Unit); settle()
            assertEquals(0, first.count)
            page.selected = "desk"; settle()
            assertNotSame(first, page.shown)
            assertEquals(0, page.shown!!.count)
            assertEquals("", page.draft!!.value)
            assertEquals(listOf("task-1", "task-1"), page.opened)
        }
    }
}

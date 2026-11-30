package ai.impo.ui

import androidx.compose.runtime.AbstractApplier
import androidx.compose.runtime.BroadcastFrameClock
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Composition
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Recomposer
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.snapshots.Snapshot
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class ImageViewerHostTest {
    private class NoViews : AbstractApplier<Unit>(Unit) {
        override fun insertTopDown(index: Int, instance: Unit) = Unit
        override fun insertBottomUp(index: Int, instance: Unit) = Unit
        override fun remove(index: Int, count: Int) = Unit
        override fun move(from: Int, to: Int, count: Int) = Unit
        override fun onClear() = Unit
    }

    private fun TestScope.compose(content: @Composable () -> Unit) {
        val clock = BroadcastFrameClock()
        val recomposer = Recomposer(coroutineContext + clock)
        val runner = launch(UnconfinedTestDispatcher(testScheduler) + clock) { recomposer.runRecomposeAndApplyChanges() }
        val composition = Composition(NoViews(), recomposer)
        try {
            composition.setContent(content)
            Snapshot.sendApplyNotifications(); runCurrent()
            clock.sendFrame(16_000_000); runCurrent()
        } finally {
            composition.dispose()
            runner.cancel()
            recomposer.cancel()
        }
    }

    @Test fun anImageRowOutsideAConversationHoldsItsOwnViewer() = runTest {
        var row: ImageViewer? = null
        var provided: ImageViewer? = null
        compose {
            WithImageViewer { viewer ->
                val inside = LocalImageViewer.current
                SideEffect { row = viewer; provided = inside }
            }
        }
        assertNotNull(row)
        assertSame(row, provided)
    }

    @Test fun anImageRowInAConversationUsesTheConversationsViewer() = runTest {
        var screen: ImageViewer? = null
        var rows = listOf<ImageViewer>()
        compose {
            ImageViewerHost("conversation") {
                val host = LocalImageViewer.current
                SideEffect { screen = host }
                WithImageViewer { first -> SideEffect { rows = rows + first } }
                WithImageViewer { second -> SideEffect { rows = rows + second } }
            }
        }
        assertNotNull(screen)
        assertEquals(2, rows.size)
        rows.forEach { assertSame(screen, it) }
    }

    @Test fun aRowGivenAViewerByItsScreenUsesThatOne() = runTest {
        val opened = mutableListOf<Int>()
        val given: ImageViewer = { _, index, _, _ -> opened += index }
        var row: ImageViewer? = null
        compose {
            CompositionLocalProvider(LocalImageViewer provides given) {
                WithImageViewer { viewer -> SideEffect { row = viewer } }
            }
        }
        row!!(emptyList(), 3, emptyList()) { error("not downloaded") }
        assertSame(given, row)
        assertEquals(listOf(3), opened)
    }
}

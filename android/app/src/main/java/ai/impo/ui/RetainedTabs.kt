package ai.impo.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.compose.LocalLifecycleOwner

/** An offscreen tab keeps its composition, but does not own visible-page work. */
internal val LocalTabVisible = staticCompositionLocalOf { true }
internal val LocalTabVisit = staticCompositionLocalOf { 0 }
internal val LocalPageCovered = compositionLocalOf { false }
internal val LocalTabViewport = staticCompositionLocalOf<TabViewport?> { null }

/** A new visible visit refreshes read markers, but only user intent releases its saved viewport. */
internal class TabViewport(returning: Boolean) {
    var preserving by mutableStateOf(returning)
        private set
    fun reveal() { preserving = false }
}

/** Capture the first available read position anew on entry, without recreating the page. */
@Composable internal fun <T> rememberPageVisitSnapshot(value: T?, identity: Any? = Unit): T? {
    val visit = LocalTabVisit.current
    var snapshot by remember(visit, identity) { mutableStateOf<T?>(null) }
    if (LocalTabVisible.current && snapshot == null && value != null) snapshot = value
    return snapshot
}

/** Lifecycle collectors can briefly replay their last value on resume. Consume each delivery once. */
internal class PageDelivery {
    private var last: Any? = null
    fun accept(value: Any?): Boolean {
        if (value == null || value === last) return false
        last = value
        return true
    }
}

/** Page work reconnects on visibility; remembered state stays in the composition. */
@Composable internal fun VisibleLaunchedEffect(vararg keys: Any?, block: suspend kotlinx.coroutines.CoroutineScope.() -> Unit) {
    val visible = LocalTabVisible.current
    LaunchedEffect(visible, *keys) { if (visible) block() }
}

internal class RetainedTabRegistry(private val routes: Set<String>) {
    private val visited = linkedSetOf<String>()
    private val visits = mutableMapOf<String, Int>()
    private var selected: String? = null
    fun visit(selected: String): List<String> {
        if (selected != this.selected && selected in routes) visits[selected] = (visits[selected] ?: -1) + 1
        this.selected = selected
        if (selected in routes) visited += selected
        return visited.toList()
    }
    fun generation(route: String) = visits.getValue(route)
}

internal fun tabLifecycleState(parent: Lifecycle.State, visible: Boolean): Lifecycle.State =
    if (visible || parent < Lifecycle.State.CREATED) parent else Lifecycle.State.CREATED

private class TabLifecycleOwner(private val parent: Lifecycle) : LifecycleOwner {
    private val registry = LifecycleRegistry(this)
    override val lifecycle: Lifecycle get() = registry
    private var visible = false
    private val observer = LifecycleEventObserver { _, _ -> update(visible) }
    fun start() { parent.addObserver(observer) }
    fun update(shown: Boolean) {
        visible = shown
        if (registry.currentState != Lifecycle.State.DESTROYED)
            registry.currentState = tabLifecycleState(parent.currentState, shown)
    }
    fun close() { parent.removeObserver(observer); registry.currentState = Lifecycle.State.DESTROYED }
}

/** Kept separate from layout so runtime tests can verify actual remember/effect lifetimes. */
@Composable internal fun RetainedTabContent(selected: String, routes: Set<String>, content: @Composable (String, Boolean) -> Unit) {
    val retained = remember(routes) { RetainedTabRegistry(routes) }
    retained.visit(selected).forEach { route -> key(route) {
        val generation = retained.generation(route)
        val viewport = remember(generation) { TabViewport(generation > 0) }
        CompositionLocalProvider(LocalTabVisit provides generation, LocalTabViewport provides viewport) { content(route, selected == route) }
    } }
}

/** Only the active page is measured/placed: hidden pages cannot draw, hit-test or expose semantics. */
@Composable internal fun RetainedTabHost(selected: String, routes: Set<String>, modifier: Modifier = Modifier,
    content: @Composable (String, Boolean) -> Unit) {
    val parent = LocalLifecycleOwner.current.lifecycle
    Layout(modifier = modifier, content = {
        RetainedTabContent(selected, routes) { route, visible ->
            val owner = remember(parent) { TabLifecycleOwner(parent) }
            val focus = LocalFocusManager.current
            val keyboard = LocalSoftwareKeyboardController.current
            val previousVisibility = remember { booleanArrayOf(visible) }
            DisposableEffect(owner) { owner.start(); onDispose { owner.close() } }
            SideEffect {
                if (previousVisibility[0] && !visible) { focus.clearFocus(force = true); keyboard?.hide() }
                previousVisibility[0] = visible
                owner.update(visible)
            }
            CompositionLocalProvider(LocalLifecycleOwner provides owner, LocalTabVisible provides visible) {
                Box(Modifier.fillMaxSize().then(TabRouteModifier(route))) { content(route, visible) }
            }
        }
    }) { measurables, constraints ->
        val active = measurables.firstOrNull { (it.parentData as? String) == selected }?.measure(constraints)
        layout(constraints.maxWidth, constraints.maxHeight) { active?.placeRelative(0, 0) }
    }
}

private data class TabRouteModifier(val route: String) : androidx.compose.ui.layout.ParentDataModifier {
    override fun androidx.compose.ui.unit.Density.modifyParentData(parentData: Any?): Any = route
}

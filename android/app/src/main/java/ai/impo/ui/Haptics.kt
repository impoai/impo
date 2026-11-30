package ai.impo.ui

import android.view.View
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalView
import androidx.core.view.HapticFeedbackConstantsCompat
import androidx.core.view.ViewCompat

/** One-line haptics for key interactions, in the same tiers as iOS. */
class Haptics(private val view: View) {
    /** Light tick: selection-weight interactions (drawer, tabs, toggles, copy). */
    fun tap() { ViewCompat.performHapticFeedback(view, HapticFeedbackConstantsCompat.CLOCK_TICK) }

    /** Firm confirm: commit actions (send, stop, delete). */
    fun action() { ViewCompat.performHapticFeedback(view, HapticFeedbackConstantsCompat.CONFIRM) }

    /** Long press that opened a menu. */
    fun press() { ViewCompat.performHapticFeedback(view, HapticFeedbackConstantsCompat.LONG_PRESS) }

    /** Light arrival tick: the first text of a reply has rendered. */
    fun responseStarted() { ViewCompat.performHapticFeedback(view, HapticFeedbackConstantsCompat.TEXT_HANDLE_MOVE) }

    /** A reply or conversation run ended while Impo is open: confirm, or reject when it failed. */
    fun finished(failed: Boolean) { ViewCompat.performHapticFeedback(view, if (failed) HapticFeedbackConstantsCompat.REJECT else HapticFeedbackConstantsCompat.CONFIRM) }
}

@Composable internal fun rememberHaptics(): Haptics { val view = LocalView.current; return remember(view) { Haptics(view) } }

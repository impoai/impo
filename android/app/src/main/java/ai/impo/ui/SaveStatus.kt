package ai.impo.ui

import ai.impo.R
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay

internal const val SavedCheckMillis = 2_000L

@Composable internal fun SavedCheck(visible: Boolean, onFaded: () -> Unit, modifier: Modifier = Modifier, tag: String = "settings.saved") {
    val faded by rememberUpdatedState(onFaded)
    LaunchedEffect(visible) {
        if (!visible) return@LaunchedEffect
        delay(SavedCheckMillis)
        faded()
    }
    AnimatedVisibility(visible, modifier, enter = fadeIn(tween(150)), exit = fadeOut(tween(200))) {
        val color = LocalImpoColors.current.success
        Row(Modifier.semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite }.testTag(tag),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            Icon(ImpoIcons.Check, null, Modifier.size(14.dp), tint = color)
            Text(stringResource(R.string.about_you_saved), color = color, style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Medium))
        }
    }
}

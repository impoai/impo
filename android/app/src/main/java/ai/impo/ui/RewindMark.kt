package ai.impo.ui

import ai.impo.R
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/** Preserve the feature artwork's original colors in either appearance. */
@Composable fun RewindMark(size: Dp = 24.dp) {
    val surface = if (LocalImpoColors.current.paper.luminance() < .5f) Color(0xFFD4DED3) else Color(0xFFE8ECE5)
    Box(Modifier.size(size).background(surface, CircleShape), contentAlignment = Alignment.Center) {
        Image(painterResource(R.drawable.rewind_mark), contentDescription = null, modifier = Modifier.size(size * .78f))
    }
}

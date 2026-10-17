package ai.impo.ui

import ai.impo.R
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/** Preserve the feature artwork's original colors in either appearance. */
@Composable fun RewindMark(size: Dp = 24.dp) {
    Image(painterResource(R.drawable.rewind_mark), contentDescription = null,
        modifier = Modifier.size(size))
}

package ai.impo.ui

import androidx.compose.ui.res.stringResource
import ai.impo.appString
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import ai.impo.R

// Colours that sit on the frosted water, identical in both appearances (iOS LaunchCoverStyle).
private val OnWater = Color(0xFFF3F1EC)
private val WaterRule = Color(0xFFE0914D)
private val CoverForest = Color(0xFF264D3D)

/** The component study's launch cover: warm paper, the original mark and wordmark, and the slogan over frosted water. */
@Composable internal fun LaunchCover(joinWithCode: (() -> Unit)? = null, begin: () -> Unit) {
    val dark = LocalImpoColors.current == DarkImpoColors
    BoxWithConstraints(Modifier.fillMaxSize().frostedBackground().clipToBounds()) {
        val width = maxWidth
        val height = maxHeight
        Column(Modifier.align(Alignment.TopCenter).padding(top = (height * 0.29f - 91.dp).coerceAtLeast(0.dp)),
            horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(16.dp)) {
            Box(Modifier.size(108.dp).clip(RoundedCornerShape(24.dp)).background(if (dark) OnWater else Color.Transparent), contentAlignment = Alignment.Center) {
                ImpoBrandMark(Modifier.size(84.dp))
            }
            val name = productName()
            Text(name, fontSize = 58.sp, letterSpacing = wordmarkLetterSpacing(name), color = Ink, modifier = Modifier.semantics { heading() })
        }
        Column(Modifier.align(Alignment.BottomStart).fillMaxWidth().safeDrawingPadding().padding(start = 30.dp, end = 24.dp, bottom = 16.dp),
            verticalArrangement = Arrangement.spacedBy(9.dp)) {
            Text(stringResource(R.string.smart_group_cover_slogan), fontSize = 31.sp, lineHeight = 38.sp, letterSpacing = (-0.035).em, color = Ink,
                modifier = Modifier.clearAndSetSemantics { contentDescription = appString(R.string.smart_group_cover_slogan) })
            Box(Modifier.size(36.dp, 2.dp).clip(CircleShape).background(Forest))
            Button(begin, Modifier.padding(top = 28.dp).fillMaxWidth().heightIn(min = 48.dp).testTag("onboarding.begin"), shape = CircleShape,
                colors = ButtonDefaults.buttonColors(containerColor = OnWater, contentColor = CoverForest)) {
                Text(stringResource(R.string.launch_cover_lets_begin), style = MaterialTheme.typography.labelLarge)
            }
            // Someone invited by family starts from their code, with no setup of their own.
            if (joinWithCode != null) TextButton(joinWithCode, Modifier.heightIn(min = 44.dp).testTag("onboarding.joinCode"),
                colors = ButtonDefaults.textButtonColors(contentColor = Ink)) { Text(stringResource(R.string.launch_cover_i_have_an_invite_code), style = MaterialTheme.typography.labelLarge) }
        }
    }
}

/** Tile behind the original full-colour mark: raised paper, and warm light paper in dark appearance so the forest body stays legible. */
internal val BrandTileColor: Color @Composable get() = if (LocalImpoColors.current == DarkImpoColors) OnWater else RaisedPaper

/** The original full-colour mark on its tile with a hairline border. */
@Composable internal fun BrandTile(size: Dp) {
    Box(Modifier.size(size).clip(RoundedCornerShape(16.dp)).background(BrandTileColor).border(1.dp, Border, RoundedCornerShape(16.dp)), contentAlignment = Alignment.Center) {
        ImpoBrandMark(Modifier.size(size * 0.62f))
    }
}

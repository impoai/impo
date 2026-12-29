package ai.impo.ui

import ai.impo.R
import ai.impo.interfaceList
import ai.impo.appQuantity
import ai.impo.text
import ai.impo.client.LookPerson
import ai.impo.client.personInitials
import ai.impo.data.FaceCache
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

@Composable fun PersonAvatar(name: String, imageUrl: String? = null, size: Dp = 28.dp, modifier: Modifier = Modifier, pending: Boolean = false, tile: Boolean = false) {
    val colors = LocalImpoColors.current
    val context = LocalContext.current
    val revision by FaceCache.revision.collectAsState()
    LaunchedEffect(imageUrl) { imageUrl?.let { FaceCache.load(context.applicationContext, it) } }
    val face = if (pending) null else revision.let { FaceCache.face(imageUrl) }
    Box(modifier.size(size).clip(if (tile) RoundedCornerShape(18) else CircleShape).background(if (pending) colors.sage else colors.faceFill).clearAndSetSemantics { }, contentAlignment = Alignment.Center) {
        when {
            pending -> Icon(ImpoIcons.Mail, null, Modifier.size(size * .45f), tint = colors.icon)
            face != null -> Image(face.asImageBitmap(), null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
            else -> Text(remember(name) { personInitials(name) }, color = colors.faceInitials, fontSize = (size.value * .4f).sp, lineHeight = (size.value * .4f).sp, fontWeight = FontWeight.Medium, maxLines = 1,
                style = androidx.compose.ui.text.TextStyle(platformStyle = androidx.compose.ui.text.PlatformTextStyle(includeFontPadding = false)))
        }
    }
}

/**
 * Overlapping round faces of the people in a Family, at most [max] (iOS FacePile), each over the one before by
 * [overlap] of a face.
 */
@Composable fun FacePile(people: List<LookPerson>, size: Dp = 28.dp, modifier: Modifier = Modifier, max: Int = 4, overlap: Float = .3f) {
    val colors = LocalImpoColors.current
    Row(modifier.clearAndSetSemantics { }, horizontalArrangement = Arrangement.spacedBy(-(size * overlap))) {
        people.take(max).forEach { PersonAvatar(it.name, it.imageUrl, size, Modifier.border(2.dp, colors.paper, CircleShape)) }
    }
}

/** The width a face pile of [count] people takes, so a slot keeps its size while it is empty. */
fun facePileWidth(count: Int, size: Dp): Dp = if (count <= 0) size else size + (size * .7f) * (minOf(count, 4) - 1)

/** "Mei and David are in The Lins." from a list of names. */
internal fun familyNames(names: List<String>): String = interfaceList(names)
internal fun familyInLine(names: List<String>, family: String) = if (names.isEmpty()) "" else appQuantity(R.plurals.group_people_in_space, names.size, familyNames(names), family)

package ai.impo.ui

import ai.impo.R
import ai.impo.client.FamilyPerson
import ai.impo.data.AppViewModel
import ai.impo.displayName
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.LastBaseline
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.roundToInt

internal val LocalStartGroup = compositionLocalOf<((FamilyPerson) -> Unit)?> { null }
internal val LocalPersonCard = compositionLocalOf<((FamilyPerson) -> Unit)?> { null }

@Composable internal fun GroupPersonName(name: String, pro: Boolean, style: TextStyle, modifier: Modifier = Modifier,
    color: Color = Ink, lines: Int = 1, centered: Boolean = false, spoken: String = name, card: Boolean = false) {
    val label = if (pro) spoken + ", " + stringResource(R.string.group_pro_member) else spoken
    Row(modifier.clearAndSetSemantics {
        contentDescription = label
        if (card) heading()
    }, horizontalArrangement = Arrangement.spacedBy(if (card) 4.dp else 3.dp)) {
        Text(name, Modifier.weight(1f, fill = false).alignBy(LastBaseline), color = color, style = style, maxLines = lines,
            overflow = TextOverflow.Ellipsis, textAlign = if (centered) TextAlign.Center else TextAlign.Start)
        if (pro) {
            val size = with(LocalDensity.current) { (style.fontSize.value * .85f).roundToInt().sp.toDp() }
            Icon(ImpoIcons.Crown, null, Modifier.size(size).alignBy { it.measuredHeight * 22 / 24 }.testTag("person.pro"),
                tint = LocalImpoColors.current.proMark)
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable internal fun GroupPersonCard(vm: AppViewModel, scope: String, person: FamilyPerson,
    dismiss: () -> Unit, startGroup: (FamilyPerson) -> Unit) {
    var online by remember(scope, person.userId) { mutableStateOf(false) }
    LaunchedEffect(scope, person.userId) { vm.watchMemberPresence(scope, person.userId) { online = it } }
    val photo = person.imageUrl?.takeIf { it.isNotBlank() }
    var viewing by remember(scope, person.userId, photo) { mutableStateOf(false) }
    ModalBottomSheet(onDismissRequest = dismiss, containerColor = Paper, contentColor = Ink, modifier = Modifier.testTag("person.card")) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(20.dp),
            horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(16.dp)) {
            Box {
                if (photo == null) PersonAvatar(person.displayName, null, 72.dp)
                else Box(Modifier.clip(CircleShape).clickable(role = Role.Button, onClickLabel = stringResource(R.string.delivered_images_open_image)) { viewing = true }
                    .semantics { contentDescription = person.displayName }.testTag("person.card.picture")) {
                    PersonAvatar(person.displayName, photo, 72.dp)
                }
                if (online) {
                    val label = stringResource(R.string.group_location_online)
                    Box(Modifier.align(Alignment.BottomEnd).offset((-3).dp, (-3).dp).size(16.dp).background(Paper, CircleShape)
                        .padding(2.dp).background(LocalImpoColors.current.success, CircleShape).testTag("person.online")
                        .semantics { contentDescription = label })
                }
            }
            GroupPersonName(person.displayName, person.pro, MaterialTheme.typography.titleLarge, lines = 2, centered = true, card = true)
            PrimaryCapsule(stringResource(R.string.group_start_with, person.displayName), { dismiss(); startGroup(person) },
                Modifier.testTag("person.card.startGroup"))
        }
        if (viewing && photo != null) PersonPhotoViewer(person.displayName, photo) { viewing = false }
    }
}

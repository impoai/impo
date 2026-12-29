package ai.impo.ui

import androidx.compose.ui.res.stringResource
import ai.impo.R
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** Study failure: the error in words on an opaque card, with a primary retry. */
@Composable internal fun LoadFailureCard(message: String, retry: () -> Unit) {
    PaperCard(Modifier.semantics { liveRegion = LiveRegionMode.Polite }) {
        StatusLine(message, attention = true)
        PrimaryCapsule(stringResource(R.string.common_try_again), retry)
    }
}

/** Study loading placeholder: a quiet card with three bars. */
@Composable internal fun SkeletonCard() {
    PaperCard {
        Box(Modifier.fillMaxWidth(.48f).height(13.dp).clip(CircleShape).background(Sage))
        Box(Modifier.fillMaxWidth(.92f).height(9.dp).clip(CircleShape).background(Sage))
        Box(Modifier.fillMaxWidth(.62f).height(9.dp).clip(CircleShape).background(Sage))
        Spacer(Modifier.height(20.dp))
    }
}

/** Study confirmation: a centred card that says what stays, a solid destructive capsule and a visible Cancel. */
@Composable internal fun DestructiveConfirmation(icon: ImageVector, title: String, detail: String, confirm: String, busy: Boolean,
    onConfirm: () -> Unit, onCancel: () -> Unit, confirmTag: String? = null, error: String? = null) {
    val colors = LocalImpoColors.current
    Surface(Modifier.fillMaxWidth(), shape = RoundedCornerShape(26.dp), color = colors.card, border = BorderStroke(1.dp, Border), shadowElevation = 1.dp) {
        Column(Modifier.padding(26.dp), verticalArrangement = Arrangement.spacedBy(18.dp)) {
            Icon(icon, null, Modifier.size(30.dp), tint = Ink)
            Text(title, style = MaterialTheme.typography.headlineMedium.copy(fontSize = 25.sp, lineHeight = 30.sp))
            Text(detail, color = Muted, style = MaterialTheme.typography.bodyLarge)
            ErrorNotice(error)
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Button(onConfirm, Modifier.fillMaxWidth().heightIn(min = 48.dp).then(if (confirmTag != null) Modifier.testTag(confirmTag) else Modifier),
                    enabled = !busy, shape = CircleShape,
                    colors = ButtonDefaults.buttonColors(containerColor = colors.destructive, contentColor = colors.onDestructive)) {
                    Text(confirm, style = MaterialTheme.typography.labelLarge.copy(fontSize = 16.sp))
                }
                TextButton(onCancel, Modifier.fillMaxWidth().heightIn(min = 48.dp), enabled = !busy) { Text(stringResource(R.string.common_cancel), color = Ink, style = MaterialTheme.typography.labelLarge.copy(fontSize = 16.sp)) }
            }
        }
    }
}

/** Label above an opaque field, as the study lays out forms. */
@Composable internal fun StudyField(label: String, value: String, onValueChange: (String) -> Unit, modifier: Modifier = Modifier,
    enabled: Boolean = true, singleLine: Boolean = true, minLines: Int = 1, isError: Boolean = false, supporting: String? = null, placeholder: String? = null) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(label, style = MaterialTheme.typography.bodyMedium, color = Ink)
        if (supporting != null) Text(supporting, style = MaterialTheme.typography.labelMedium, color = Muted)
        OutlinedTextField(value, onValueChange, modifier.fillMaxWidth(), enabled = enabled, singleLine = singleLine, minLines = minLines, isError = isError,
            placeholder = placeholder?.let { { Text(it, color = Muted) } }, shape = RoundedCornerShape(14.dp),
            colors = OutlinedTextFieldDefaults.colors(focusedContainerColor = RaisedPaper, unfocusedContainerColor = RaisedPaper, disabledContainerColor = RaisedPaper,
                errorContainerColor = RaisedPaper, unfocusedBorderColor = Border, focusedBorderColor = Forest))
    }
}

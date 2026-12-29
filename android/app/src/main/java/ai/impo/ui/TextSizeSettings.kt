package ai.impo.ui

import ai.impo.R
import ai.impo.appString
import ai.impo.data.TextSize
import ai.impo.data.TextSizeStore
import android.content.res.Resources
import android.os.Build
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.util.Locale

internal fun textSizeName(size: TextSize): String = appString(when (size) {
    TextSize.Standard -> R.string.text_size_standard
    TextSize.Large -> R.string.text_size_large
    TextSize.Larger -> R.string.text_size_larger
    TextSize.System -> R.string.text_size_follow_system
})

internal fun displayDiagnostics(widthDp: Int, heightDp: Int, densityDpi: Int, systemScale: Float, appliedScale: Float, device: String): String =
    appString(R.string.text_size_display_diagnostics, widthDp, heightDp, densityDpi, fontScaleText(systemScale), fontScaleText(appliedScale), device)

private fun fontScaleText(value: Float) = String.format(Locale.ROOT, "%.2f", value)

@Composable internal fun TextSizeRow(open: () -> Unit) {
    val context = LocalContext.current
    FormDivider()
    SettingsValueRow(appString(R.string.text_size_title), textSizeName(remember { TextSizeStore.choice(context) }), ImpoIcons.TextCursor, "textSize", action = open)
}

@Composable internal fun TextSizeSettings() {
    val context = LocalContext.current
    val current = remember { TextSizeStore.choice(context) }
    val system = Resources.getSystem().configuration.fontScale
    val density = LocalDensity.current
    FormSection(footer = appString(R.string.text_size_footer)) {
        TextSize.entries.forEachIndexed { index, size ->
            if (index > 0) FormDivider()
            val selected = size == current
            Row(Modifier.fillMaxWidth().heightIn(min = 52.dp)
                .selectable(selected, role = Role.RadioButton) {
                    if (!selected) { TextSizeStore.save(context, size); context.findActivity()?.recreate() }
                }.testTag("settings.textSize.${size.value}").padding(vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(textSizeName(size), style = MaterialTheme.typography.bodyLarge.copy(lineHeight = 22.sp), color = Ink)
                    CompositionLocalProvider(LocalDensity provides Density(density.density, size.applied(system))) {
                        Text(appString(R.string.text_size_preview), style = ChatText, color = Muted)
                    }
                }
                if (selected) Icon(ImpoIcons.Check, null, Modifier.size(18.dp), tint = Forest)
            }
        }
    }
}

@Composable internal fun DisplayDiagnosticsNote() {
    val configuration = LocalConfiguration.current
    val line = displayDiagnostics(configuration.screenWidthDp, configuration.screenHeightDp, configuration.densityDpi,
        Resources.getSystem().configuration.fontScale, configuration.fontScale, "${Build.MANUFACTURER} ${Build.MODEL}")
    SelectionContainer { FormNote(line, Modifier.testTag("settings.about.display")) }
}

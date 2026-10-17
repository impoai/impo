package ai.impo.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.LocalContext
import androidx.core.view.WindowCompat
import ai.impo.data.Appearance
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import ai.impo.R

@Immutable data class VoiceInputColors(
    val blue: Color, val edge: Color, val foreground: Color,
    val cancel: Color, val cancelEdge: Color, val onCancel: Color,
)

@Immutable data class ImpoColors(
    val paper: Color, val raisedPaper: Color, val forest: Color, val ink: Color,
    val muted: Color, val border: Color, val sage: Color, val apricot: Color,
    val onForest: Color, val code: Color, val sidebar: Color, val card: Color, val link: Color, val success: Color, val voice: VoiceInputColors,
)
// Manus roles sampled by Rebyte; see docs/manus-design-language.md.
val LightImpoColors = ImpoColors(
    paper = Color(0xFFF8F8F7), raisedPaper = Color.White, forest = Color(0xFF1A1A19), ink = Color(0xFF1A1A1A),
    muted = Color(0xFF4D4D4D), border = Color(0x0F000000), sage = Color(0xFFF3F3F3), apricot = Color(0xFF1A1A19),
    onForest = Color.White, code = Color(0xFFF3F3F3), sidebar = Color(0xFFF0F0F0), card = Color(0xFFFAFAFA), link = Color(0xFF0081F2), success = Color(0xFF1E7A4C),
    voice = VoiceInputColors(Color(0xFF0568CF), Color(0xFF68C9FF), Color(0xFFF1F8FF),
        Color(0xFFAB263A), Color(0xFFF2989F), Color(0xFFFFF2F4)))
val DarkImpoColors = ImpoColors(
    paper = Color(0xFF1A1A1A), raisedPaper = Color(0xFF242424), forest = Color(0xF2FFFFFF), ink = Color(0xFFE6E6E6),
    muted = Color(0xFFB3B3B3), border = Color(0x0FFFFFFF), sage = Color(0xFF313131), apricot = Color(0xF2FFFFFF),
    onForest = Color(0xE5000000), code = Color(0xFF313131), sidebar = Color(0xFF1F1F1F), card = Color(0xFF1C1C1C), link = Color(0xFF1A93FE), success = Color(0xFF7CD3A4),
    voice = VoiceInputColors(Color(0xFF123F78), Color(0xFF246DA8), Color(0xFFDDEEFF),
        Color(0xFF742537), Color(0xFFB95168), Color(0xFFFFDBE2)))
val LocalImpoColors = staticCompositionLocalOf { LightImpoColors }
val Paper: Color @Composable get() = LocalImpoColors.current.paper
val RaisedPaper: Color @Composable get() = LocalImpoColors.current.raisedPaper
val Forest: Color @Composable get() = LocalImpoColors.current.forest
val Ink: Color @Composable get() = LocalImpoColors.current.ink
val Muted: Color @Composable get() = LocalImpoColors.current.muted
val Border: Color @Composable get() = LocalImpoColors.current.border
val Sage: Color @Composable get() = LocalImpoColors.current.sage
val Apricot: Color @Composable get() = LocalImpoColors.current.apricot

@Composable fun ImpoTheme(appearance: Appearance = Appearance.System, content: @Composable () -> Unit) {
    val dark = appearance.isDark(isSystemInDarkTheme())
    val colors = if (dark) DarkImpoColors else LightImpoColors
    val scheme = (if (dark) darkColorScheme() else lightColorScheme()).copy(
        primary = colors.forest, onPrimary = colors.onForest,
        primaryContainer = colors.sage, onPrimaryContainer = colors.ink,
        secondary = colors.apricot, onSecondary = colors.onForest,
        secondaryContainer = colors.sage, onSecondaryContainer = colors.ink,
        tertiary = colors.forest, onTertiary = colors.onForest,
        background = colors.paper, onBackground = colors.ink,
        surface = colors.raisedPaper, onSurface = colors.ink,
        surfaceVariant = colors.code, onSurfaceVariant = colors.muted,
        surfaceContainer = colors.raisedPaper, surfaceContainerLow = colors.raisedPaper,
        surfaceContainerHigh = colors.code, surfaceContainerHighest = colors.code,
        surfaceContainerLowest = colors.paper, surfaceBright = colors.code, surfaceDim = colors.paper,
        outline = if (dark) Color(0x1FFFFFFF) else Color(0x24000000), outlineVariant = colors.border, surfaceTint = Color.Transparent)
    val view = LocalView.current
    val context = LocalContext.current
    SideEffect {
        var current = context
        while (current is android.content.ContextWrapper && current !is android.app.Activity) current = current.baseContext
        (current as? android.app.Activity)?.window?.let { window ->
            window.setBackgroundDrawable(android.graphics.drawable.ColorDrawable(colors.paper.toArgb()))
            WindowCompat.getInsetsController(window, view).apply {
                isAppearanceLightStatusBars = !dark
                isAppearanceLightNavigationBars = !dark
            }
        }
    }
    CompositionLocalProvider(LocalImpoColors provides colors) {
        MaterialTheme(colorScheme = scheme,
            typography = Typography(
                headlineLarge = Typography().headlineLarge.copy(fontFamily = FontFamily.SansSerif, fontSize = 36.sp, fontWeight = FontWeight.Normal, lineHeight = 44.sp),
                headlineMedium = Typography().headlineMedium.copy(fontFamily = FontFamily.SansSerif, fontSize = 28.sp, fontWeight = FontWeight.Normal, lineHeight = 36.sp),
                titleLarge = Typography().titleLarge.copy(fontFamily = FontFamily.SansSerif, fontSize = 21.sp, fontWeight = FontWeight.Normal, lineHeight = 28.sp, letterSpacing = 0.sp),
                titleMedium = Typography().titleMedium.copy(fontSize = 17.sp, fontWeight = FontWeight.SemiBold, lineHeight = 24.sp, letterSpacing = 0.sp),
                bodyLarge = Typography().bodyLarge.copy(fontSize = 16.sp, lineHeight = 27.sp, letterSpacing = 0.sp),
                bodyMedium = Typography().bodyMedium.copy(fontSize = 15.sp, lineHeight = 22.sp, letterSpacing = 0.sp),
                bodySmall = Typography().bodySmall.copy(fontSize = 14.sp, lineHeight = 21.sp, letterSpacing = 0.sp),
                labelMedium = Typography().labelMedium.copy(fontSize = 12.sp, lineHeight = 16.sp, fontWeight = FontWeight.Normal, letterSpacing = 0.sp),
                labelSmall = Typography().labelSmall.copy(fontSize = 11.sp, lineHeight = 14.sp, fontWeight = FontWeight.Medium, letterSpacing = 0.sp),
            ), shapes = Shapes(small = RoundedCornerShape(12.dp), medium = RoundedCornerShape(16.dp), large = RoundedCornerShape(20.dp), extraLarge = RoundedCornerShape(24.dp)), content = content)
    }
}
// Stable API indices match iOS; picker order remains mark first.
val avatarResources = listOf(R.drawable.avatarfox, R.drawable.avatarrobin, R.drawable.avatarcat, R.drawable.instantmark, R.drawable.avatarowl, R.drawable.avatarotter)
val avatarChoices = listOf(3, 0, 1, 2, 4, 5)
val avatarNames = listOf("Fox", "Robin", "Cat", "Impo", "Owl", "Otter")
@Composable fun AssistantAvatar(index: Int, size: Int = 42) {
    Box(Modifier.size(size.dp).clip(CircleShape).background(RaisedPaper).padding(3.dp), contentAlignment = Alignment.Center) {
        if (index == 3 || index !in avatarResources.indices) ImpoBrandMark(Modifier.fillMaxSize().padding(3.dp))
        else Image(painterResource(avatarResources[index]), "Agent avatar", Modifier.fillMaxSize())
    }
}
@Composable fun PageHeader(title: String, subtitle: String? = null, back: (() -> Unit)? = null, actions: @Composable RowScope.() -> Unit = {}) {
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = if (back == null) 12.dp else 4.dp)) {
        Row(Modifier.heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
            if (back != null) IconButton(onClick = back) { Icon(ImpoIcons.ChevronLeft, "Back") }
            Text(title, style = if (back == null) MaterialTheme.typography.headlineMedium else MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
            actions()
        }
        if (subtitle != null) Text(subtitle, style = MaterialTheme.typography.bodyMedium, color = Muted, modifier = Modifier.padding(top = 5.dp))
    }
}
@Composable fun PaperCard(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    Surface(modifier, shape = RoundedCornerShape(16.dp), color = LocalImpoColors.current.card,
        border = androidx.compose.foundation.BorderStroke(1.dp, Border)) {
        Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(10.dp), content = content)
    }
}
@Composable fun SectionLabel(text: String) { Text(text, fontSize = 12.sp, fontWeight = FontWeight.Medium, color = Muted, modifier = Modifier.padding(vertical = 6.dp)) }
@Composable fun EmptyState(title: String, detail: String, action: String? = null, onAction: () -> Unit = {}) {
    Column(Modifier.fillMaxWidth().padding(28.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(14.dp)) {
        AssistantAvatar(3, 62)
        Text(title, style = MaterialTheme.typography.titleLarge)
        Text(detail, color = Muted, style = MaterialTheme.typography.bodyMedium)
        if (action != null) OutlinedButton(onClick = onAction) { Text(action) }
    }
}
@Composable fun ErrorNotice(message: String?, retry: (() -> Unit)? = null) {
    if (message != null) Surface(color = MaterialTheme.colorScheme.errorContainer, shape = RoundedCornerShape(16.dp), modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp)) {
        Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(message, color = MaterialTheme.colorScheme.onErrorContainer, modifier = Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
            if (retry != null) IconButton(onClick = retry) { Icon(ImpoIcons.RefreshCw, "Retry") }
        }
    }
}
@Composable fun BusyLine(busy: Boolean) { if (busy) Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) { ImpoLoading() } }
fun humanStatus(status: String) = status.replace('_', ' ').replaceFirstChar(Char::uppercase)
fun shortDate(value: String): String = runCatching {
    java.time.Instant.parse(value).atZone(java.time.ZoneId.systemDefault()).format(java.time.format.DateTimeFormatter.ofPattern("MMM d · HH:mm"))
}.getOrDefault(value)

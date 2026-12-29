package ai.impo.ui

import ai.impo.localePattern
import ai.impo.title
import ai.impo.detail
import ai.impo.text
import ai.impo.label
import ai.impo.appString
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.border
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.foundation.selection.toggleable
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
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.em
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
    val icon: Color, val iconStrong: Color, val accentMuted: Color, val borderStrong: Color,
    val destructive: Color, val onDestructive: Color, val record: Color, val rewindWell: Color,
    // Floating controls (iOS InstantStyle.glass/glassEdge/floatShadow): header circles and the dock.
    val glass: Color = Color(0x85FFFFFB), val glassEdge: Color = Color(0xD9FFFFFF), val floatShadow: Color = Color(0x14253C30),
    // Every unread mark: chat counts and Today dots, in the dock, the sidebar and the switch's menu (contracts/read-state.md, Unread marks).
    val unreadRed: Color = Color(0xFFFF3B30),
    // The reader's own message bubble (contracts/family.md, Own message colour): forest in light, a lighter green with
    // dark text in dark mode, as in WeChat.
    val ownBubble: Color = Color(0xFF264D3D), val onOwnBubble: Color = Color(0xFFF9FBF6), val ownBubbleHandle: Color = Color(0xFF5BA57A),
    val faceFill: Color = Color(0xFFD3E8D5), val faceInitials: Color = Color(0xFF264D3D),
    val summonMarkSurface: Color = Color(0xFFFFFFFF),
    val proMark: Color = Color(0xFFA87A2E),
)
// Materials palette from the October component study (docs/design/component-study/theme.ts), shared with iOS and Web:
// warm paper sheets and a forest accent. Reading cards let the frosted water show through.
val LightImpoColors = ImpoColors(
    paper = Color(0xFFF3F1EC), raisedPaper = Color(0xFFFCFBF8), forest = Color(0xFF264D3D), ink = Color(0xFF21382F),
    muted = Color(0xFF606B63), border = Color(0x1C263E30), sage = Color(0xFFE8ECE5), apricot = Color(0xFF975424),
    onForest = Color(0xFFF9FBF6), code = Color(0xFFE8ECE5), sidebar = Color(0xFFFCFBF8), card = Color(0xA8FCFBF8), link = Color(0xFF2C6A4F), success = Color(0xFF1C7548),
    voice = VoiceInputColors(Color(0xFF0568CF), Color(0xFF68C9FF), Color(0xFFF1F8FF),
        Color(0xFFAB263A), Color(0xFFF2989F), Color(0xFFFFF2F4)),
    icon = Color(0xFF637368), iconStrong = Color(0xFF264D3D), accentMuted = Color(0xFFE2EAE0), borderStrong = Color(0x4D526A57),
    destructive = Color(0xFFA13D32), onDestructive = Color(0xFFFFF8F6), record = Color(0xFFB44034), rewindWell = Color(0xFFE8ECE5))
val DarkImpoColors = ImpoColors(
    paper = Color(0xFF191E1C), raisedPaper = Color(0xFF272E2A), forest = Color(0xFFC3D8C6), ink = Color(0xFFECF0E8),
    muted = Color(0xFFADB9AF), border = Color(0x1FE1EBDD), sage = Color(0xFF303B34), apricot = Color(0xFFF0B689),
    onForest = Color(0xFF20382C), code = Color(0xFF303B34), sidebar = Color(0xFF272E2A), card = Color(0x8C1E342C), link = Color(0xFF9FD3B4), success = Color(0xFF7CD3A4),
    voice = VoiceInputColors(Color(0xFF123F78), Color(0xFF246DA8), Color(0xFFDDEEFF),
        Color(0xFF742537), Color(0xFFB95168), Color(0xFFFFDBE2)),
    icon = Color(0xFFB1BEB3), iconStrong = Color(0xFFD1E0D2), accentMuted = Color(0xFF35463A), borderStrong = Color(0x4DD5E3D1),
    destructive = Color(0xFFF4ABA0), onDestructive = Color(0xFF371A16), record = Color(0xFFF19C8E), rewindWell = Color(0xFFD4DED3),
    glass = Color(0x801C322A), glassEdge = Color(0x2EC9DCC0), floatShadow = Color(0x33000000), unreadRed = Color(0xFFFF453A),
    ownBubble = Color(0xFF5BA57A), onOwnBubble = Color(0xFF0E1F16), ownBubbleHandle = Color(0xFFF9FBF6),
    faceFill = Color(0xFF2D4B3B), faceInitials = Color(0xFFC3D8C6), summonMarkSurface = Color(0xFFF3F1EC), proMark = Color(0xFFA88B57))
val LocalImpoColors = staticCompositionLocalOf { LightImpoColors }
/** Five tones shared with iOS (InstantStyle.tone) and Web: Rewind chapters, and each Family member's pin, face and route. */
private val lightTones = listOf(Color(0xFF1E7A4C), Color(0xFFB23A8A), Color(0xFFB9601A), Color(0xFF1F63B8), Color(0xFF6A47B8))
private val darkTones = listOf(Color(0xFF7CD3A4), Color(0xFFF08AD0), Color(0xFFF2A867), Color(0xFF7FB4F5), Color(0xFFB59CF0))
/** The tone at [index] modulo five, the light or dark one as the page is. */
@Composable fun impoTone(index: Int): Color = impoTone(index, LocalImpoColors.current.paper.luminance() < .5f)
fun impoTone(index: Int, dark: Boolean): Color = (if (dark) darkTones else lightTones)[((index % lightTones.size) + lightTones.size) % lightTones.size]
val Paper: Color @Composable get() = LocalImpoColors.current.paper
val RaisedPaper: Color @Composable get() = LocalImpoColors.current.raisedPaper
val Forest: Color @Composable get() = LocalImpoColors.current.forest
val Ink: Color @Composable get() = LocalImpoColors.current.ink
val Muted: Color @Composable get() = LocalImpoColors.current.muted
val Border: Color @Composable get() = LocalImpoColors.current.border
val Sage: Color @Composable get() = LocalImpoColors.current.sage
val OwnBubble: Color @Composable get() = LocalImpoColors.current.ownBubble
val OnOwnBubble: Color @Composable get() = LocalImpoColors.current.onOwnBubble
val OwnBubbleHandle: Color @Composable get() = LocalImpoColors.current.ownBubbleHandle
val Apricot: Color @Composable get() = LocalImpoColors.current.apricot
val QuietIcon: Color @Composable get() = LocalImpoColors.current.icon
val AccentMuted: Color @Composable get() = LocalImpoColors.current.accentMuted

@Composable fun ImpoTheme(appearance: Appearance = Appearance.System, content: @Composable () -> Unit) {
    val dark = appearance.isDark(isSystemInDarkTheme())
    val colors = if (dark) DarkImpoColors else LightImpoColors
    val scheme = (if (dark) darkColorScheme() else lightColorScheme()).copy(
        primary = colors.forest, onPrimary = colors.onForest,
        primaryContainer = colors.accentMuted, onPrimaryContainer = colors.ink,
        secondary = colors.apricot, onSecondary = colors.onForest,
        secondaryContainer = colors.sage, onSecondaryContainer = colors.ink,
        tertiary = colors.forest, onTertiary = colors.onForest,
        background = colors.paper, onBackground = colors.ink,
        surface = colors.raisedPaper, onSurface = colors.ink,
        surfaceVariant = colors.code, onSurfaceVariant = colors.muted,
        surfaceContainer = colors.raisedPaper, surfaceContainerLow = colors.raisedPaper,
        surfaceContainerHigh = colors.code, surfaceContainerHighest = colors.code,
        surfaceContainerLowest = colors.paper, surfaceBright = colors.code, surfaceDim = colors.paper,
        outline = colors.borderStrong, outlineVariant = colors.border, surfaceTint = Color.Transparent,
        error = colors.destructive, onError = colors.onDestructive)
    val view = LocalView.current
    val context = LocalContext.current
    SideEffect {
        var current = context
        while (current is android.content.ContextWrapper && current !is android.app.Activity) current = current.baseContext
        (current as? android.app.Activity)?.window?.let { window ->
            window.setBackgroundDrawable(android.graphics.drawable.ColorDrawable(colors.paper.toArgb()))
            window.statusBarColor = android.graphics.Color.TRANSPARENT
            window.navigationBarColor = android.graphics.Color.TRANSPARENT
            if (android.os.Build.VERSION.SDK_INT >= 29) window.isNavigationBarContrastEnforced = false
            WindowCompat.getInsetsController(window, view).apply {
                isAppearanceLightStatusBars = !dark
                isAppearanceLightNavigationBars = !dark
            }
        }
    }
    CompositionLocalProvider(LocalImpoColors provides colors) {
        MaterialTheme(colorScheme = scheme,
            typography = Typography(
                headlineLarge = Typography().headlineLarge.copy(fontFamily = FontFamily.SansSerif, fontSize = 30.sp, fontWeight = FontWeight.Medium, lineHeight = 34.sp, letterSpacing = (-1.05).sp),
                headlineMedium = Typography().headlineMedium.copy(fontFamily = FontFamily.SansSerif, fontSize = 23.sp, fontWeight = FontWeight.Medium, lineHeight = 28.sp, letterSpacing = (-0.57).sp),
                titleLarge = Typography().titleLarge.copy(fontFamily = FontFamily.SansSerif, fontSize = 19.sp, fontWeight = FontWeight.Medium, lineHeight = 25.sp, letterSpacing = (-0.28).sp),
                titleMedium = Typography().titleMedium.copy(fontSize = 15.sp, fontWeight = FontWeight.Medium, lineHeight = 21.sp, letterSpacing = 0.sp),
                bodyLarge = Typography().bodyLarge.copy(fontSize = 16.sp, lineHeight = 27.sp, letterSpacing = 0.sp),
                bodyMedium = Typography().bodyMedium.copy(fontSize = 15.sp, lineHeight = 22.sp, letterSpacing = 0.sp),
                bodySmall = Typography().bodySmall.copy(fontSize = 14.sp, lineHeight = 21.sp, letterSpacing = 0.sp),
                labelLarge = Typography().labelLarge.copy(fontSize = 15.sp, lineHeight = 20.sp, fontWeight = FontWeight.Medium, letterSpacing = 0.sp),
                labelMedium = Typography().labelMedium.copy(fontSize = 12.sp, lineHeight = 18.sp, fontWeight = FontWeight.Normal, letterSpacing = 0.sp),
                labelSmall = Typography().labelSmall.copy(fontSize = 10.sp, lineHeight = 15.sp, fontWeight = FontWeight.SemiBold, letterSpacing = 1.15.sp),
            ), shapes = Shapes(small = RoundedCornerShape(12.dp), medium = RoundedCornerShape(22.dp), large = RoundedCornerShape(22.dp), extraLarge = RoundedCornerShape(24.dp)), content = content)
    }
}
internal const val ChatTextSp = 17f
internal const val ChatLineSp = 26f
internal const val ChatReplyLeading = 1.6f
internal val ChatText = androidx.compose.ui.text.TextStyle(fontSize = ChatTextSp.sp, lineHeight = ChatLineSp.sp, letterSpacing = 0.sp)
internal val AgentLookShape = RoundedCornerShape(28)
/**
 * The product name in the device's language: app_name, 应诺 on a Chinese device and Impo elsewhere, the
 * name under the app icon. Wherever the name stands alone (wordmark, sidebar, version line); English
 * sentences keep "Impo".
 */
@Composable fun productName(): String = stringResource(R.string.app_name)
/** The Latin wordmark is set tight; Chinese characters keep their natural spacing. */
fun wordmarkLetterSpacing(name: String): TextUnit = if (name.all { it.code < 128 }) (-0.065).em else 0.em
internal fun avatarResource(dark: Boolean) = if (dark) R.drawable.avatar_impo_dark else R.drawable.avatar_impo
@Composable fun AssistantAvatar(size: Int = 42, description: String? = stringResource(R.string.theme_agent_avatar)) {
    Box(Modifier.size(size.dp).clip(AgentLookShape).border(.5.dp, Border, AgentLookShape), contentAlignment = Alignment.Center) {
        Image(painterResource(avatarResource(LocalImpoColors.current.paper.luminance() < .5f)), description, Modifier.fillMaxSize())
    }
}
/** Floating glass surface of iOS `instantGlass`: translucent paper, a light edge and a soft drop shadow. */
fun Modifier.impoGlass(colors: ImpoColors, shape: androidx.compose.ui.graphics.Shape): Modifier =
    shadow(7.dp, shape, clip = false, ambientColor = colors.floatShadow, spotColor = colors.floatShadow)
        .background(colors.glass, shape).border(1.dp, colors.glassEdge, shape)
internal val ForestBarShape = RoundedCornerShape(30.dp)
internal fun Modifier.impoForest(colors: ImpoColors): Modifier =
    shadow(9.dp, ForestBarShape, clip = false, ambientColor = colors.floatShadow, spotColor = colors.floatShadow)
        .background(colors.forest, ForestBarShape).border(1.dp, colors.onForest.copy(alpha = .14f), ForestBarShape)
internal val GlassCircleSize = 44.dp
/** iOS CircleButton: a 44dp glass circle with a 19dp icon; forest when selected. */
@Composable fun GlassCircleButton(icon: androidx.compose.ui.graphics.vector.ImageVector, label: String?, onClick: () -> Unit,
    modifier: Modifier = Modifier, selected: Boolean = false, enabled: Boolean = true) {
    val colors = LocalImpoColors.current
    Box(modifier.size(GlassCircleSize).impoGlass(colors, CircleShape).clip(CircleShape)
        .then(if (selected) Modifier.background(colors.forest) else Modifier)
        .clickable(enabled = enabled, role = androidx.compose.ui.semantics.Role.Button, onClick = onClick)
        .alpha(if (enabled) 1f else .4f), contentAlignment = Alignment.Center) {
        Icon(icon, label, Modifier.size(19.dp), tint = if (selected) colors.onForest else colors.iconStrong)
    }
}
/** A [GlassCircleButton] that is a switch: forest with a white icon while on; TalkBack reads [label] and On or Off. */
@Composable fun GlassCircleToggle(icon: androidx.compose.ui.graphics.vector.ImageVector, label: String, on: Boolean, onToggle: () -> Unit,
    modifier: Modifier = Modifier) {
    val colors = LocalImpoColors.current
    Box(modifier.size(GlassCircleSize).impoGlass(colors, CircleShape).clip(CircleShape)
        .then(if (on) Modifier.background(colors.forest) else Modifier)
        .toggleable(on, role = androidx.compose.ui.semantics.Role.Switch) { onToggle() }
        .semantics { contentDescription = label; stateDescription = appString(if (on) R.string.common_on else R.string.common_off) }, contentAlignment = Alignment.Center) {
        Icon(icon, null, Modifier.size(19.dp), tint = if (on) colors.onForest else colors.iconStrong)
    }
}
/** iOS TopBar: optional glass back circle, centred 15sp semibold title, trailing glass controls; 60dp tall. */
/** [space]: in a Family, its name under the title (contracts/family-everyday.md: outside Main Chat the app only names it). */
@Composable fun PageHeader(title: String, subtitle: String? = null, back: (() -> Unit)? = null, space: String? = null, actions: (@Composable RowScope.() -> Unit)? = null) {
    val titleInset = when {
        actions != null && space == null -> 104.dp
        actions != null || back != null -> 56.dp
        else -> 0.dp
    }
    Column(Modifier.fillMaxWidth()) {
        Box(Modifier.fillMaxWidth().heightIn(min = 60.dp).padding(horizontal = 18.dp), contentAlignment = Alignment.Center) {
            Column(Modifier.padding(horizontal = titleInset), horizontalAlignment = Alignment.CenterHorizontally) {
                Text(title, style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                    textAlign = androidx.compose.ui.text.style.TextAlign.Center, modifier = Modifier.semantics { heading() })
                if (space != null) Text(space, style = MaterialTheme.typography.labelMedium, color = Muted,
                    textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                    modifier = Modifier.semantics { contentDescription = appString(R.string.theme_in_1_s, space) }.testTag("page.space"))
            }
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (back != null) GlassCircleButton(ImpoIcons.ArrowLeft, stringResource(R.string.common_back), back)
                Spacer(Modifier.weight(1f))
                actions?.invoke(this)
            }
        }
        if (subtitle != null) Text(subtitle, style = MaterialTheme.typography.bodyMedium, color = Muted,
            modifier = Modifier.padding(horizontal = 22.dp).padding(bottom = 6.dp))
    }
}
/** Uppercase kicker above a group of rows or a page title. */
@Composable fun Eyebrow(text: String, modifier: Modifier = Modifier) {
    Text(text.uppercase(), style = MaterialTheme.typography.labelSmall, color = Muted, modifier = modifier.semantics { heading() })
}
/** Page opening: optional eyebrow, a 30sp title and a muted line. */
@Composable fun PageHeading(title: String, eyebrow: String? = null, subtitle: String? = null, modifier: Modifier = Modifier) {
    Column(modifier.fillMaxWidth().padding(top = 5.dp, bottom = 10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        if (eyebrow != null) Eyebrow(eyebrow)
        Text(title, style = MaterialTheme.typography.headlineLarge, color = Ink)
        if (subtitle != null) Text(subtitle, style = MaterialTheme.typography.bodyLarge.copy(lineHeight = 24.sp), color = Muted)
    }
}
/** Reading surface: translucent paper, a light edge and 22dp corners; no live blur. */
@Composable fun PaperCard(modifier: Modifier = Modifier, tinted: Boolean = false, content: @Composable ColumnScope.() -> Unit) {
    Column(modifier.fillMaxWidth().impoReadingCard()
        .then(if (tinted) Modifier.background(Sage.copy(alpha = .2f), RoundedCornerShape(22.dp)) else Modifier)
        .padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp), content = content)
}
/** Study row: quiet icon, title with an optional muted line, then a chevron or a custom end. */
@Composable fun StudyRow(title: String, detail: String? = null, icon: androidx.compose.ui.graphics.vector.ImageVector? = null,
    modifier: Modifier = Modifier, end: (@Composable () -> Unit)? = null, onClick: (() -> Unit)? = null) {
    Row(modifier.fillMaxWidth().heightIn(min = 60.dp).clip(RoundedCornerShape(12.dp))
        .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier).padding(12.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
        if (icon != null) Icon(icon, null, Modifier.size(20.dp), tint = QuietIcon)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium, color = Ink)
            if (detail != null) Text(detail, style = MaterialTheme.typography.labelMedium, color = Muted)
        }
        if (end != null) end() else if (onClick != null) Icon(ImpoIcons.ChevronRight, null, Modifier.size(16.dp), tint = QuietIcon)
    }
}
/** Status dot and a short label: forest when calm, apricot when it needs the person. */
@Composable fun StatusLine(text: String, attention: Boolean = false) {
    val color = if (attention) Apricot else Forest
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(6.dp).clip(CircleShape).background(color))
        Text(text, fontSize = 12.sp, fontWeight = FontWeight.Medium, color = color)
    }
}
/** Full-width forest capsule, the study's primary action. */
@Composable fun PrimaryCapsule(label: String, onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true,
    icon: androidx.compose.ui.graphics.vector.ImageVector? = null) {
    val colors = LocalImpoColors.current
    // Disabled keeps the faded forest of the study instead of Material grey.
    Button(onClick, modifier.fillMaxWidth().heightIn(min = 48.dp), enabled = enabled, shape = CircleShape,
        colors = ButtonDefaults.buttonColors(containerColor = colors.forest, contentColor = colors.onForest,
            disabledContainerColor = colors.forest.copy(alpha = .45f), disabledContentColor = colors.onForest)) {
        if (icon != null) { Icon(icon, null, Modifier.size(18.dp)); Spacer(Modifier.width(8.dp)) }
        Text(label, style = MaterialTheme.typography.labelLarge)
    }
}
@Composable fun SectionLabel(text: String) { Eyebrow(text, Modifier.padding(top = 10.dp, bottom = 4.dp)) }
/** Study empty state: left-aligned quiet icon, title, muted line and an optional action. */
@Composable fun EmptyState(title: String, detail: String, action: String? = null, onAction: () -> Unit = {}, icon: androidx.compose.ui.graphics.vector.ImageVector? = null) {
    Column(Modifier.fillMaxWidth().padding(start = 8.dp, end = 8.dp, top = 60.dp, bottom = 35.dp), verticalArrangement = Arrangement.spacedBy(22.dp)) {
        if (icon != null) Icon(icon, null, Modifier.size(40.dp), tint = QuietIcon) else ImpoBrandMark(Modifier.size(40.dp))
        Text(title, style = MaterialTheme.typography.headlineLarge.copy(fontSize = 29.sp), modifier = Modifier.widthIn(max = 250.dp))
        Text(detail, color = Muted, style = MaterialTheme.typography.bodyLarge.copy(lineHeight = 24.sp), modifier = Modifier.widthIn(max = 350.dp))
        if (action != null) PrimaryCapsule(action, onAction, Modifier.widthIn(max = 320.dp))
    }
}
@Composable fun ErrorNotice(message: String?, retry: (() -> Unit)? = null) {
    NoteReviewError(message)
    if (message != null) Surface(color = MaterialTheme.colorScheme.errorContainer, shape = RoundedCornerShape(16.dp), modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp)) {
        Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(message, color = MaterialTheme.colorScheme.onErrorContainer, modifier = Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
            if (retry != null) IconButton(onClick = retry) { Icon(ImpoIcons.RefreshCw, stringResource(R.string.common_retry)) }
        }
    }
}
@Composable fun BusyLine(busy: Boolean) { if (busy) Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) { ImpoLoading() } }
fun humanStatus(status: String) = status.replace('_', ' ').replaceFirstChar(Char::uppercase)
fun shortDate(value: String): String = runCatching {
    java.time.Instant.parse(value).atZone(java.time.ZoneId.systemDefault()).format(localePattern("MMMdjm"))
}.getOrDefault(value)

/** A reply is one translucent card, including its files, widgets and action row. */
@Composable internal fun Modifier.impoReadingCard(): Modifier {
    val colors = LocalImpoColors.current
    val shape = RoundedCornerShape(22.dp)
    return shadow(1.dp, shape, ambientColor = colors.floatShadow, spotColor = colors.floatShadow)
        .background(colors.card, shape).border(1.dp, colors.glassEdge, shape)
}

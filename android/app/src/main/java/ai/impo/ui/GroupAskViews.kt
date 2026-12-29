package ai.impo.ui

import ai.impo.FamilyText
import ai.impo.R
import ai.impo.client.GroupAskAgent
import ai.impo.client.MainChatComposerMode
import ai.impo.client.SummonMark
import android.content.Context
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

class ComposerAsk(val on: Boolean, val set: (Boolean) -> Unit, val acknowledgeIntro: (() -> Unit)? = null,
    val mode: MainChatComposerMode = MainChatComposerMode.Group, private val hint: Int? = null) {
    val mark: SummonMark get() = mode.summonMark(on)
    val summoning: Boolean get() = mode.summoning(on)
    val agentStyle: Boolean get() = mode.usesAgentStyle(on)
    val asksOnce: Boolean get() = mode == MainChatComposerMode.Group
    val placeholder: Int get() = hint ?: mode.placeholder(on)
}

internal val TaskComposerLook = ComposerAsk(on = true, set = {}, mode = MainChatComposerMode.Personal)
internal val NoteComposerLook = ComposerAsk(on = true, set = {}, mode = MainChatComposerMode.Personal, hint = R.string.rewind_ask_about_this_note)

internal val SummonMark.accessibilityValue: Int? get() = when (accessibilityOn) {
    true -> R.string.summon_accessibility_on
    false -> R.string.summon_accessibility_off
    null -> null
}

internal fun MainChatComposerMode.placeholder(summoned: Boolean): Int = when {
    summoning(summoned) -> R.string.chat_ask_impo_placeholder
    this == MainChatComposerMode.Personal -> R.string.chat_say_something_to_impo
    else -> R.string.chat_message_the_group
}

internal const val SUMMON_DOT_LIFT_DP = 2.5f

internal val GroupAskSaver = listSaver<GroupAskAgent, Any?>(
    save = { listOf(it.group, it.idleMillis, it.deadline) },
    restore = { GroupAskAgent(it[0] as String?, it[1] as Long, it[2] as Long?) },
)

internal data class GroupAgentIntroVisit(val seen: Boolean, val completedIntro: Boolean = false) {
    fun shouldShow(inGroupChat: Boolean, allowsWork: Boolean): Boolean = !seen && inGroupChat && allowsWork
    fun acknowledge(): GroupAgentIntroVisit = GroupAgentIntroVisit(seen = true, completedIntro = true)
    fun afterTurningOn(): Pair<GroupAgentIntroVisit, Boolean> {
        val next = if (seen) this else acknowledge()
        return next to !next.completedIntro
    }
}

internal object GroupAskPrefs {
    private const val HintKey = "chat.askAgentHintSeen"
    private const val IntroKey = "groupAgentIntroSeen"

    fun hintSeen(context: Context): Boolean = prefs(context).getBoolean(HintKey, false)
    fun markHintSeen(context: Context) { prefs(context).edit().putBoolean(HintKey, true).apply() }
    fun introSeen(context: Context): Boolean = prefs(context).getBoolean(IntroKey, false)
    fun markIntroSeen(context: Context) { prefs(context).edit().putBoolean(IntroKey, true).apply() }
    fun resetIntro(context: Context) { prefs(context).edit().remove(IntroKey).apply() }
    private fun prefs(context: Context) = context.applicationContext.getSharedPreferences("impo.composer", Context.MODE_PRIVATE)
}

@Composable internal fun SummonMarkView(mark: SummonMark, modifier: Modifier = Modifier) {
    val colors = LocalImpoColors.current
    val motion = motionEnabled()
    val on = mark == SummonMark.On
    val lift = remember { Animatable(0f) }
    var shownOn by remember { mutableStateOf(on) }
    LaunchedEffect(on) {
        val bounce = on && !shownOn && motion
        shownOn = on
        if (bounce) {
            lift.animateTo(SUMMON_DOT_LIFT_DP, tween(90, easing = FastOutSlowInEasing))
            lift.animateTo(0f, tween(130, easing = FastOutSlowInEasing))
        } else lift.snapTo(0f)
    }
    val tint = if (mark.isOn) null else ColorFilter.tint(ChatTertiary)
    Box(modifier.size(34.dp)) {
        Box(Modifier.fillMaxSize().clip(CircleShape).background(if (mark.isOn) colors.summonMarkSurface else colors.sage)
            .then(if (mark.isOn) Modifier.border(2.dp, colors.forest, CircleShape) else Modifier), contentAlignment = Alignment.Center) {
            Box(Modifier.size(12.dp, 20.dp)) {
                Image(painterResource(R.drawable.impo_mark_body), null, Modifier.fillMaxSize(), colorFilter = tint)
                Image(painterResource(R.drawable.impo_mark_dot), null, Modifier.fillMaxSize().graphicsLayer { translationY = -lift.value.dp.toPx() }, colorFilter = tint)
            }
        }
        if (mark == SummonMark.On) Box(Modifier.align(Alignment.BottomEnd).offset(3.dp, 3.dp).size(15.dp)
            .background(colors.forest, CircleShape), contentAlignment = Alignment.Center) {
            Icon(ImpoIcons.Check, null, Modifier.size(9.dp), tint = colors.onForest)
        }
    }
}

@Composable internal fun SummonControl(ask: ComposerAsk, enabled: Boolean, modifier: Modifier = Modifier) {
    val mark = ask.mark
    if (mark == SummonMark.Personal) {
        val label = stringResource(R.string.summon_impo_mark)
        Box(modifier.size(44.dp).clearAndSetSemantics { contentDescription = label; role = Role.Image }, contentAlignment = Alignment.Center) {
            SummonMarkView(mark)
        }
        return
    }
    val haptics = rememberHaptics()
    val label = stringResource(R.string.chat_ask_impo)
    val value = mark.accessibilityValue?.let { stringResource(it) }
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val motion = motionEnabled()
    val dim by animateFloatAsState(if (pressed) .7f else 1f, tween(160), label = "summonPress")
    val action = Modifier.toggleable(ask.on, interaction, null, enabled, Role.Switch) { haptics.action(); ask.set(!ask.on) }
    Box(modifier.size(44.dp).then(action).clearAndSetSemantics { contentDescription = label; if (value != null) stateDescription = value },
        contentAlignment = Alignment.Center) {
        SummonMarkView(mark, Modifier.graphicsLayer {
            alpha = dim
            val scale = if (pressed && motion) .98f else 1f
            scaleX = scale; scaleY = scale
        })
    }
}

@Composable internal fun AgentBadge(text: String, modifier: Modifier = Modifier) {
    val colors = LocalImpoColors.current
    Text(text, modifier.background(colors.accentMuted, CircleShape).padding(horizontal = 7.dp, vertical = 2.dp),
        style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold), color = colors.forest, maxLines = 1)
}

@Composable internal fun AskImpoBadge(modifier: Modifier = Modifier) {
    AgentBadge(stringResource(R.string.chat_ask_impo_tag), modifier.testTag("chat.message.askAgent"))
}

@Composable internal fun GroupAgentIntroCard(gotIt: () -> Unit, modifier: Modifier = Modifier) {
    val colors = LocalImpoColors.current
    val accent = colors.accentMuted
    Column(modifier.fillMaxWidth()) {
        Column(Modifier.fillMaxWidth().background(accent, RoundedCornerShape(16.dp)).padding(start = 12.dp, top = 12.dp, end = 12.dp)
            .testTag("chat.groupAgentIntro"), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(stringResource(R.string.group_agent_intro_title), Modifier.semantics { heading() },
                style = MaterialTheme.typography.bodyMedium.copy(fontSize = 15.sp, fontWeight = FontWeight.Medium), color = Ink)
            GroupRulesList(FamilyText.askRules)
            TextButton(onClick = gotIt, modifier = Modifier.align(Alignment.End).heightIn(min = 44.dp).testTag("chat.groupAgentIntro.acknowledge"),
                colors = ButtonDefaults.textButtonColors(contentColor = Ink), contentPadding = PaddingValues(horizontal = 12.dp)) {
                Text(stringResource(R.string.group_agent_intro_got_it), style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold))
            }
        }
        Canvas(Modifier.padding(start = 14.dp).size(16.dp, 8.dp).clearAndSetSemantics { }) {
            drawPath(Path().apply { moveTo(0f, 0f); lineTo(size.width, 0f); lineTo(size.width / 2, size.height); close() }, accent)
        }
    }
}

package ai.impo.ui

import ai.impo.R
import ai.impo.appQuantity
import ai.impo.appString
import ai.impo.userText
import ai.impo.familyError
import ai.impo.client.ApiException
import ai.impo.client.BoostAnswer
import ai.impo.client.BoostEffect
import ai.impo.client.BoostRules
import ai.impo.client.Booster
import ai.impo.client.ExpectedBoosts
import ai.impo.client.FamilyBoosts
import ai.impo.client.FirstBoost
import ai.impo.client.GroupUsageRules
import ai.impo.client.MyBoosts
import ai.impo.client.PlacedBoost
import ai.impo.client.SpentUsage
import ai.impo.client.Usage
import ai.impo.client.groupBoosted
import ai.impo.data.AppState
import ai.impo.data.AppViewModel
import ai.impo.data.UsageNote
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalAccessibilityManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

internal fun boostWord(boosted: Boolean) = appString(if (boosted) R.string.boost_boosted else R.string.boost_not_boosted)
internal fun boostStateText(boosts: Int) = if (boosts > 0) appString(R.string.boost_boosted_count, boosts) else appString(R.string.boost_not_boosted)
internal fun boostCount(count: Int) = appQuantity(R.plurals.boost_count, count, count)
internal fun boostMoment(at: String): String? = weekMoment(at)?.let { (day, time) -> "$day $time" }
internal fun boostEnds(at: String): String? = boostMoment(at)?.let { appString(R.string.boost_ends, it) }
internal fun boostSince(at: String): String? = familyDate(at)?.let { appString(R.string.boost_since, it) }
internal fun placedBoostName(boost: PlacedBoost): String = boost.name?.trim()?.ifEmpty { null } ?: appString(R.string.boost_deleted_group)
private fun boostMoves(boost: PlacedBoost): String? {
    val to = boost.next?.name?.trim()?.ifEmpty { null } ?: return null
    return boost.endsAt?.let(::boostMoment)?.let { appString(R.string.boost_moves_to, to, it) }
}
internal fun placedBoostDetail(boost: PlacedBoost): String = boostMoves(boost) ?: boost.endsAt?.let(::boostEnds) ?: boost.since?.let(::boostSince).orEmpty()
internal fun boosterDetail(booster: Booster): String? =
    listOfNotNull(boostCount(booster.count).takeIf { booster.count > 1 }, booster.endsAt?.let(::boostEnds)).joinToString(" · ").ifEmpty { null }
internal fun boostStopBody(resetsAt: String?): String =
    resetsAt?.let(::boostMoment)?.let { appString(R.string.boost_stop_body, it) } ?: appString(R.string.boost_leave_note)

internal fun usageNoteText(spent: SpentUsage): String =
    appString(if (spent.lighterModel) R.string.usage_note_lighter else R.string.usage_note_images, boostMoment(spent.resetsAt) ?: spent.resetsAt)

private fun boostTimes(times: Double): String =
    java.text.NumberFormat.getNumberInstance(ai.impo.interfaceLocale()).apply { maximumFractionDigits = 1 }.format(times)
private fun boostRegained(what: BoostEffect.Regained): String = appString(when (what) {
    BoostEffect.Regained.Both -> R.string.boost_what_both
    BoostEffect.Regained.Power -> R.string.boost_what_power
    BoostEffect.Regained.Images -> R.string.boost_what_images
})
private fun firstBoostLines(first: FirstBoost): List<String> = listOf(appString(R.string.boost_first_own),
    appString(if (first.powerChosen) R.string.boost_first_power_chosen else R.string.boost_first_power))
private fun usageAfterBoost(left: Int): String = appString(R.string.boost_usage_after, usagePercentage(100 - left))

internal fun boostEffectText(effect: BoostEffect): Pair<String, List<String>> = when (effect) {
    is BoostEffect.First -> appString(R.string.boost_first_title, boostTimes(effect.first.times)) to firstBoostLines(effect.first)
    is BoostEffect.Available ->
        appString(if (effect.what == BoostEffect.Regained.Both) R.string.boost_available_both else R.string.boost_available_images) to
            listOf(usageAfterBoost(effect.left))
    is BoostEffect.Soon -> appString(R.string.boost_soon_title, effect.minutes) to listOf(appString(R.string.boost_soon_detail))
    is BoostEffect.One -> {
        val first = effect.first
        if (first != null) appString(R.string.boost_first_images) to
            listOf(appString(R.string.boost_first_total, boostTimes(first.times))) + firstBoostLines(first)
        else appString(R.string.boost_one_title, boostRegained(effect.what)) to listOf(usageAfterBoost(effect.left))
    }
    is BoostEffect.More -> appString(R.string.boost_more_title, effect.needed, boostRegained(effect.what)) to
        listOf(appString(if (effect.powerOnly) R.string.boost_more_power else R.string.boost_more_detail))
}

internal fun boostConfirmText(effect: BoostEffect?, offer: BoostRules.Offer.Boost): List<String> =
    effect?.let(::boostEffectText)?.let { (title, details) -> listOf(title) + details }.orEmpty() +
        appString(R.string.boost_confirm_left, offer.free - 1, offer.total) + appString(R.string.boost_confirm_body)

internal fun AppState.groupBoostedNow(ownerId: String): Boolean? = groupBoosted(ownerId, family, contexts, kept)

@Composable internal fun BoostBadge(boosted: Boolean, modifier: Modifier = Modifier, size: Dp = 16.dp, word: Boolean = false) {
    val label = boostWord(boosted)
    Row(Modifier.testTag(if (boosted) "boost.badge.on" else "boost.badge.off").then(modifier).then(if (word) Modifier else Modifier.clearAndSetSemantics { contentDescription = label }),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        Icon(if (boosted) ImpoIcons.ZapFill else ImpoIcons.Zap, null, Modifier.size(size), tint = if (boosted) Forest else Muted)
        if (word) Text(label, style = MaterialTheme.typography.labelMedium, color = if (boosted) Forest else Muted, maxLines = 1)
    }
}

@Composable internal fun GroupUsageReads(vm: AppViewModel, scope: String?, shown: Boolean) {
    val lifecycle by LocalLifecycleOwner.current.lifecycle.currentStateFlow.collectAsState()
    val front = shown && lifecycle.isAtLeast(Lifecycle.State.RESUMED)
    DisposableEffect(scope, front) {
        vm.groupChatShown(front)
        onDispose { vm.groupChatShown(false) }
    }
}

@Composable internal fun UsageNoteRow(vm: AppViewModel, note: UsageNote, mine: MyBoosts?, openAction: () -> Unit) {
    val now = rememberUsageClock(note.spent.resetsAt)
    val ended = !GroupUsageRules.noteShows(note.spent.resetsAt, null, readAfter = false, now)
    val onScreen = LocalTabVisible.current && !LocalPageCovered.current && LocalStickerVisible.current?.value != false
    LaunchedEffect(note, ended) { if (ended) vm.openGroupUsage.dismiss(note) }
    LaunchedEffect(note, onScreen, ended) { if (onScreen && !ended) vm.usageNoteDrawn(note) }
    if (ended) return
    val personal = note.spent.action == "upgrade"
    Row(Modifier.fillMaxWidth().padding(top = 8.dp).testTag("chat.usageNote")) {
        Column(Modifier.weight(1f)) {
            if (!personal) Text(usageNoteText(note.spent), style = MaterialTheme.typography.bodySmall, color = Muted)
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(appString(if (personal) R.string.usage_note_limit_reached else R.string.usage_note_private),
                    style = MaterialTheme.typography.labelMedium, color = Muted, modifier = Modifier.weight(1f, fill = false))
                if (personal || GroupUsageRules.noteLinks(mine, note.spent.resetsAt, now)) {
                    Text(appString(if (personal) R.string.usage_note_upgrade else R.string.boost_this_group),
                        style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Medium), color = Ink,
                        modifier = Modifier.weight(1f, fill = false).heightIn(min = 44.dp).clickable(role = Role.Button, onClick = openAction)
                            .wrapContentHeight().testTag(if (personal) "chat.usageNote.upgrade" else "chat.usageNote.boost"))
                }
            }
        }
        IconButton({ vm.openGroupUsage.dismiss(note) }, Modifier.size(44.dp).testTag("chat.usageNote.close")) {
            Icon(ImpoIcons.X, appString(R.string.common_close), Modifier.size(16.dp), tint = Muted)
        }
    }
}

@Composable private fun BoostEffectBox(effect: BoostEffect) {
    val (title, details) = boostEffectText(effect)
    PaperCard(Modifier.semantics(mergeDescendants = true) { }.testTag("boost.effect")) {
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(title, style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.Medium), color = Ink)
            details.forEach { Text(it, style = MaterialTheme.typography.labelMedium, color = Muted) }
        }
    }
}

@Composable private fun BoostGroupButton(main: Boolean, enabled: Boolean = true, onClick: () -> Unit) {
    val label = appString(R.string.boost_this_group)
    if (main) PrimaryCapsule(label, onClick, Modifier.testTag("boost.add"), enabled = enabled, icon = ImpoIcons.Zap)
    else SecondaryCapsule(label, onClick, Modifier.testTag("boost.add"), enabled = enabled, icon = ImpoIcons.Zap)
}

private data class BoostAsk(val usage: Usage, val offer: BoostRules.Offer.Boost, val own: Int)

@Composable internal fun BoostCreatedNote(text: String) {
    Row(Modifier.fillMaxWidth().testTag("family.create.boosted"), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Icon(ImpoIcons.ZapFill, null, Modifier.size(16.dp), tint = Forest)
        Text(text, style = MaterialTheme.typography.bodyMedium, color = Ink)
    }
}

@Composable internal fun BoosterMark(modifier: Modifier = Modifier) {
    val label = appString(R.string.boost_booster)
    Icon(ImpoIcons.ZapFill, null, modifier.size(12.dp).semantics { contentDescription = label }.testTag("boost.booster"), tint = Forest)
}

@Composable internal fun BoosterRow(state: AppState, booster: Booster) {
    val self = booster.person.self
    val name = booster.person.name.trim().ifEmpty { ai.impo.FamilyText.impoUser }
    Row(Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(vertical = 8.dp).testTag("boost.booster.${booster.person.userId}"),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        PersonAvatar(name, personImageUrl(state, booster.person.imageUrl, self), 36.dp)
        Column(Modifier.weight(1f)) {
            Text(name + if (self) appString(R.string.group_settings_you) else "", style = MaterialTheme.typography.bodyLarge, color = Ink, maxLines = 1, overflow = TextOverflow.Ellipsis)
            boosterDetail(booster)?.let { Text(it, style = MaterialTheme.typography.labelMedium, color = Muted) }
        }
        BoosterMark()
    }
}

@Composable internal fun YourBoosts(vm: AppViewModel, state: AppState, mine: MyBoosts, go: (String) -> Unit, modifier: Modifier = Modifier, changed: (MyBoosts) -> Unit) {
    if (!mine.pro) {
        FormSection(modifier = modifier) {
            SettingsValueRow(appString(R.string.boost_yours), appString(R.string.boost_pro_includes), ImpoIcons.Zap, "yours", tagPrefix = "boost") {
                go("plan/${BoostRules.PAYWALL_REASON}")
            }
        }
        return
    }
    FormSection(header = appString(R.string.boost_yours), modifier = modifier) {
        Text(appString(R.string.boost_free_count, mine.free, mine.total), style = MaterialTheme.typography.bodyMedium, color = Muted,
            modifier = Modifier.padding(vertical = 12.dp).testTag("boost.free"))
        PlacedBoostRows(vm, state, mine.placed, null, leadingDivider = true, changed = changed)
    }
}

@Composable private fun PlacedBoostName(state: AppState, boost: PlacedBoost, modifier: Modifier = Modifier) {
    Row(modifier, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Box(Modifier.size(36.dp), contentAlignment = Alignment.Center) {
            val picture = boost.picture
            if (picture != null) GroupStickerPicture(picture, 36.dp) else if (boost.name != null) GroupListPicture(state, boost.ownerId, 36.dp) else FamilyMark(18.dp)
        }
        Column(Modifier.weight(1f)) {
            Text(placedBoostName(boost), style = MaterialTheme.typography.bodyLarge, color = Ink, maxLines = 1, overflow = TextOverflow.Ellipsis)
            placedBoostDetail(boost).takeIf { it.isNotEmpty() }?.let { Text(it, style = MaterialTheme.typography.labelMedium, color = Muted) }
        }
    }
}

@Composable private fun MoveBoostDialog(vm: AppViewModel, state: AppState, ownerId: String, name: String, mine: MyBoosts, spent: Boolean,
    dismiss: () -> Unit, changed: (MyBoosts, FamilyBoosts?) -> Unit) {
    val scope = rememberCoroutineScope()
    var moving by remember { mutableStateOf<StopChoice?>(null) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val movable = BoostRules.movable(mine, ownerId)
    fun work(run: suspend () -> Unit) {
        if (busy) return
        busy = true; error = null
        scope.launch {
            try {
                run()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                error = familyError(e, state.personalSetUp)
            } finally {
                moving = null
                busy = false
            }
        }
    }
    val confirming = moving
    if (confirming != null) {
        val from = placedBoostName(confirming.boost)
        val at = confirming.resetsAt?.let(::boostMoment)
        AlertDialog(onDismissRequest = { if (!busy) moving = null }, title = { Text(appString(R.string.boost_move_title, from, name)) },
            text = { Text(if (at != null) appString(R.string.boost_move_detail, at, from) else appString(R.string.boost_move_detail_reset, from)) },
            confirmButton = { TextButton({ work { vm.moveBoost(ownerId, confirming.boost.id).let { changed(it.mine, it) } } },
                Modifier.testTag("boost.move.confirm"), enabled = !busy) { Text(appString(R.string.boost_move_here)) } },
            dismissButton = { TextButton({ moving = null }, enabled = !busy) { Text(appString(R.string.common_cancel)) } })
        return
    }
    AlertDialog(onDismissRequest = dismiss, title = { Text(appString(R.string.boost_all_in_use)) },
        text = { Column(Modifier.verticalScroll(rememberScrollState()).testTag("boost.move"), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(if (movable.isEmpty()) appString(R.string.boost_move_all_here) else appString(R.string.boost_move_choose, name))
            movable.forEach { boost ->
                val next = boost.next?.takeIf { it.ownerId.equals(ownerId, ignoreCase = true) }
                Column(Modifier.fillMaxWidth().testTag("boost.move.${boost.id}")) {
                    PlacedBoostName(state, boost, Modifier.fillMaxWidth())
                    TextButton({
                        if (next != null) work { changed(vm.stopBoost(next.id), null) }
                        else scope.launch { moving = StopChoice(boost, boost.endsAt ?: boostReset(vm, state, boost)) }
                    }, Modifier.align(Alignment.End).heightIn(min = 44.dp).testTag(if (next != null) "boost.move.cancel" else "boost.move.here"), enabled = !busy) {
                        Text(appString(if (next != null) R.string.boost_move_cancel else R.string.boost_move_here))
                    }
                }
            }
            if (spent) Text(appString(R.string.boost_move_this_week), style = MaterialTheme.typography.labelMedium, color = Muted)
            error?.let { ErrorNotice(it) }
        } },
        confirmButton = { TextButton(dismiss, Modifier.testTag("boost.move.done")) { Text(appString(R.string.common_done)) } })
}

@Composable private fun PlacedBoostRows(vm: AppViewModel, state: AppState, placed: List<PlacedBoost>, resetsAt: ((PlacedBoost) -> String?)?,
    leadingDivider: Boolean = false, changed: (MyBoosts) -> Unit) {
    val scope = rememberCoroutineScope()
    var stopping by remember { mutableStateOf<StopChoice?>(null) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    placed.forEachIndexed { index, boost ->
        if (index > 0 || leadingDivider) FormDivider()
        Row(Modifier.fillMaxWidth().heightIn(min = 60.dp).padding(vertical = 8.dp).testTag("boost.placed.${boost.id}"),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            PlacedBoostName(state, boost, Modifier.weight(1f))
            if (boost.stoppable) TextButton({
                val known = resetsAt?.invoke(boost)
                scope.launch { stopping = StopChoice(boost, known ?: boostReset(vm, state, boost)) }
            }, Modifier.heightIn(min = 44.dp).testTag("boost.placed.stop.${boost.id}"), enabled = !busy) {
                Text(appString(R.string.boost_stop), color = Muted)
            }
        }
    }
    error?.let { ErrorNotice(it) }
    stopping?.let { (boost, reset) ->
        StopBoostDialog(placedBoostName(boost), reset, busy, { stopping = null }) {
            busy = true
            error = null
            scope.launch {
                try {
                    changed(vm.stopBoost(boost.id))
                    stopping = null
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    error = familyError(e, state.personalSetUp)
                    stopping = null
                } finally {
                    busy = false
                }
            }
        }
    }
}

private data class StopChoice(val boost: PlacedBoost, val resetsAt: String?)

private suspend fun boostReset(vm: AppViewModel, state: AppState, boost: PlacedBoost): String? {
    if (boost.name == null || state.contexts.none { it.isFamily && it.ownerId.equals(boost.ownerId, ignoreCase = true) }) return null
    return try { vm.groupUsage(boost.ownerId).resetsAt } catch (e: CancellationException) { throw e } catch (_: Exception) { null }
}

@Composable internal fun StopBoostDialog(groupName: String, resetsAt: String?, busy: Boolean, dismiss: () -> Unit, stop: () -> Unit) {
    AlertDialog(onDismissRequest = { if (!busy) dismiss() }, title = { Text(appString(R.string.boost_stop_title, groupName)) },
        text = { Text(boostStopBody(resetsAt)) },
        confirmButton = { TextButton(stop, Modifier.testTag("boost.stop.confirm"), enabled = !busy) { Text(appString(R.string.boost_stop), color = LocalImpoColors.current.destructive) } },
        dismissButton = { TextButton(dismiss, enabled = !busy) { Text(appString(R.string.common_cancel)) } })
}

internal data class BoostCardLook(val short: Boolean, val details: () -> Unit)

@Composable private fun NetworkBoostCard(look: BoostCardLook, usage: Usage?, boosts: FamilyBoosts?, boosted: Boolean, count: Int?, coming: PlacedBoost?,
    effect: BoostEffect?, spent: Boolean, busy: Boolean, ask: () -> Unit) {
    val used = usage?.let { usagePercentText(it.percent) }
    val title = when {
        spent -> appString(R.string.usage_note_limit_reached)
        count != null -> boostStateText(count)
        else -> boostWord(boosted)
    }
    val detail = coming?.endsAt?.let(::boostMoment)?.let { appString(R.string.boost_moves_here, it) }
        ?: effect?.takeIf { !boosted || GroupUsageRules.boostIsMain(it) }?.let { boostEffectText(it).first }
        ?: boosts?.let { read -> BoostRules.boosters(read.boosts).joinToString(" · ") { it.person.name.trim().ifEmpty { ai.impo.FamilyText.impoUser } } }?.ifEmpty { null }
    val main = coming == null && (!boosted || spent)
    val shape = RoundedCornerShape(20.dp)
    Column(Modifier.fillMaxWidth().clip(shape).background(LocalImpoColors.current.raisedPaper).border(1.dp, Border, shape)
        .padding(horizontal = 12.dp, vertical = if (look.short) 2.dp else 10.dp).testTag("group.boost.card"), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(Modifier.weight(1f).heightIn(min = 44.dp).clickable(role = Role.Button, onClickLabel = appString(R.string.circle_open_boost), onClick = look.details)
                .testTag("group.boost.details"), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Icon(if (boosted) ImpoIcons.ZapFill else ImpoIcons.Zap, null, Modifier.size(if (look.short) 16.dp else 20.dp), tint = Forest)
                Column(Modifier.weight(1f)) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(if (look.short && !spent && used != null) "$title · $used" else title, Modifier.weight(1f, fill = false),
                            style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                            color = if (spent) MaterialTheme.colorScheme.error else Ink, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Icon(ImpoIcons.ChevronRight, null, Modifier.size(14.dp), tint = Muted)
                    }
                    if (!look.short && detail != null) Text(detail, style = MaterialTheme.typography.labelMedium, color = Muted, maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
            }
            val colors = LocalImpoColors.current
            val action = appString(if (coming != null) R.string.boost_move_scheduled else R.string.boost_this_group)
            Button(ask, Modifier.heightIn(min = 44.dp).semantics { contentDescription = action }.testTag("group.boost.add"), enabled = !busy, shape = CircleShape,
                contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp),
                colors = ButtonDefaults.buttonColors(containerColor = if (main) colors.forest else Sage, contentColor = if (main) colors.onForest else Ink)) {
                Text(appString(if (coming != null) R.string.boost_move_scheduled else R.string.boost_name), Modifier.clearAndSetSemantics { }, style = MaterialTheme.typography.labelLarge, maxLines = 1)
            }
        }
        if (!look.short && usage != null) {
            LinearProgressIndicator(progress = { usage.percent.coerceIn(0, 100) / 100f }, modifier = Modifier.fillMaxWidth(),
                color = if (spent) MaterialTheme.colorScheme.error else Forest, trackColor = Border, gapSize = 0.dp, drawStopIndicator = {})
            Text(listOfNotNull(used, usageResetText(usage.resetsAt)).joinToString(" · "), style = MaterialTheme.typography.labelMedium, color = Muted)
        }
    }
}

@Composable internal fun GroupBoostScreen(vm: AppViewModel, state: AppState, ownerId: String, back: () -> Unit, go: (String) -> Unit, card: BoostCardLook? = null) {
    val name = groupInfoName(ownerId, state.activeFamily?.takeIf { it.ownerId.equals(ownerId, ignoreCase = true) }?.name, state.family, state.kept)
    val usage = rememberSpaceRead(vm, ownerId) { vm.groupUsage(ownerId) }
    val boosts = rememberSpaceRead(vm, ownerId) { vm.groupBoosts(ownerId) }
    val scope = rememberCoroutineScope()
    var asking by remember(ownerId) { mutableStateOf<BoostAsk?>(null) }
    var picking by remember(ownerId) { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var stale by remember(ownerId) { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var moment by remember { mutableIntStateOf(0) }
    var cardNotice by remember(ownerId) { mutableStateOf<String?>(null) }
    val noticeTime = LocalAccessibilityManager.current?.calculateRecommendedTimeoutMillis(3_000, containsText = true) ?: 3_000
    LaunchedEffect(moment) {
        if (cardNotice != null) { delay(noticeTime); cardNotice = null }
    }
    val pro = state.billing.plan?.isPro == true
    var seenPro by remember { mutableStateOf(pro) }
    LaunchedEffect(pro) {
        if (pro && !seenPro) { usage.load(); boosts.load() }
        seenPro = pro
    }
    val snackbar = remember { SnackbarHostState() }
    val read = boosts.value
    val count = read?.boosts?.size ?: usage.value?.boosts
    val boosted = count?.let { it > 0 } ?: state.groupBoostedNow(ownerId)
    suspend fun readBoth(): Pair<Usage, FamilyBoosts> = coroutineScope {
        val week = async { usage.fresh() }
        val group = async { boosts.fresh() }
        week.await() to group.await()
    }
    fun placed(answer: FamilyBoosts) {
        boosts.value = answer
        moment += 1
        val told = appString(R.string.boost_moment_toast, name)
        if (card != null) { cardNotice = told; return }
        scope.launch { snackbar.showSnackbar(told) }
    }
    fun ask() {
        if (busy || asking != null) return
        busy = true; error = null; stale = false
        scope.launch {
            try {
                val (week, group) = readBoth()
                val offer = BoostRules.offer(group.mine)
                when {
                    offer is BoostRules.Offer.Paywall -> go("plan/${BoostRules.PAYWALL_REASON}")
                    offer is BoostRules.Offer.Boost && BoostRules.coming(group.mine, ownerId) == null -> asking = BoostAsk(week, offer, group.mine.on(ownerId).size)
                    else -> picking = true
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                error = familyError(e, state.personalSetUp)
            } finally {
                busy = false
            }
        }
    }
    fun settle(failure: Exception, asked: BoostAsk, after: FamilyBoosts?) {
        when (GroupUsageRules.answer(failure, asked.own, after?.mine?.on(ownerId)?.size)) {
            BoostAnswer.Placed -> { after?.let { placed(it) }; vm.boostChanged() }
            BoostAnswer.Changed -> stale = true
            BoostAnswer.Error -> {
                if ((failure as? ApiException)?.code == "subscription_required") go("plan/${BoostRules.PAYWALL_REASON}")
                else error = familyError(failure, state.personalSetUp)
            }
        }
    }
    fun boost(asked: BoostAsk) {
        if (busy) return
        busy = true; error = null; stale = false
        scope.launch {
            try {
                placed(vm.boostGroup(ownerId, ExpectedBoosts.of(asked.usage)))
                usage.load()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                val after = try { readBoth().second } catch (cancelled: CancellationException) { throw cancelled } catch (_: Exception) { null }
                settle(e, asked, after)
            } finally {
                busy = false
            }
        }
    }
    val now = rememberUsageClock(usage.value?.resetsAt)
    val effect = GroupUsageRules.effect(usage.value, now)
    val spent = GroupUsageRules.lightMode(usage.value, now)
    if (card != null) Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        NetworkBoostCard(card, usage.value, read, boosted == true, count, read?.mine?.let { BoostRules.coming(it, ownerId) }, effect, spent, busy) { ask() }
        cardNotice?.let { told ->
            Row(Modifier.padding(horizontal = 12.dp).semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite }.testTag("group.boost.toast"),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Icon(ImpoIcons.ZapFill, null, Modifier.size(15.dp), tint = Forest)
                Text(told, style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Medium), color = Ink, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
        }
        if (stale) Box(Modifier.semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite }.testTag("group.boost.changed")) {
            StatusLine(appString(R.string.boost_group_changed), attention = true)
        }
        error?.let { ErrorNotice(it) }
    } else Box(Modifier.fillMaxSize()) {
    Column(Modifier.fillMaxSize().testTag("boost.page")) {
        PageHeader(appString(R.string.boost_name), back = back, space = settingsSpaceTitle(name))
        Column(Modifier.weight(1f).frostedScrollEdges().verticalScroll(rememberScrollState()).padding(horizontal = 22.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)) {
            PaperCard(Modifier.testTag("boost.state")) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                    GroupSpacePicture(state, ownerId, 56.dp, Modifier.padding(4.dp).semantics { contentDescription = boostedLabel(name, boosted) },
                        background = LocalImpoColors.current.raisedPaper, moment = moment, boosted = boosted == true)
                    if (boosted != null) Text(count?.let(::boostStateText) ?: boostWord(boosted), style = MaterialTheme.typography.titleLarge, color = Ink,
                        modifier = Modifier.testTag("boost.stateText"))
                }
                BoostLines()
            }
            UsageCard(usage, group = true)
            effect?.let { BoostEffectBox(it) }
            read?.let { current ->
                val boosters = BoostRules.boosters(current.boosts)
                if (boosters.isNotEmpty()) FormSection {
                    boosters.forEachIndexed { index, booster ->
                        if (index > 0) FormDivider()
                        BoosterRow(state, booster)
                    }
                }
                val mine = current.mine
                val offer = BoostRules.offer(mine)
                when (offer) {
                    BoostRules.Offer.Paywall -> Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        BoostGroupButton(GroupUsageRules.boostIsMain(effect)) { go("plan/${BoostRules.PAYWALL_REASON}") }
                        Text(appString(R.string.boost_free_hint), style = MaterialTheme.typography.labelMedium, color = Muted,
                            modifier = Modifier.padding(horizontal = 4.dp).testTag("boost.freeHint"))
                    }
                    is BoostRules.Offer.Boost -> Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        BoostGroupButton(GroupUsageRules.boostIsMain(effect), enabled = !busy) { ask() }
                        Text(appString(R.string.boost_free_count, offer.free, offer.total), style = MaterialTheme.typography.labelMedium, color = Muted,
                            modifier = Modifier.padding(horizontal = 4.dp).testTag("boost.free"))
                    }
                    is BoostRules.Offer.AllInUse -> {
                        if (BoostRules.movable(mine, ownerId).isNotEmpty()) BoostGroupButton(GroupUsageRules.boostIsMain(effect), enabled = !busy) { ask() }
                        Text(appString(R.string.boost_all_in_use), style = MaterialTheme.typography.bodyLarge, color = Ink, modifier = Modifier.testTag("boost.allInUse"))
                    }
                }
                val shown = if (offer is BoostRules.Offer.AllInUse) offer.placed else mine.on(ownerId)
                if (shown.isNotEmpty()) FormSection(header = appString(R.string.boost_yours), modifier = Modifier.testTag("boost.mine")) {
                    PlacedBoostRows(vm, state, shown, { placed -> usage.value?.resetsAt?.takeIf { placed.ownerId.equals(ownerId, ignoreCase = true) } }) { changed ->
                        boosts.value = current.copy(mine = changed)
                        boosts.load()
                        usage.load()
                    }
                }
            }
            if (read == null && boosts.failed) ErrorNotice(appString(R.string.common_something_went_wrong)) { boosts.failed = false; boosts.load() }
            if (stale) Box(Modifier.semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite }.testTag("boost.changed")) {
                StatusLine(appString(R.string.boost_group_changed), attention = true)
            }
            error?.let { ErrorNotice(it) }
        }
    }
    SnackbarHost(snackbar, Modifier.align(Alignment.BottomCenter).navigationBarsPadding().padding(16.dp).testTag("boost.snackbar"))
    }
    if (picking) read?.mine?.let { mine ->
        MoveBoostDialog(vm, state, ownerId, name, mine, spent, { picking = false }) { changed, answer ->
            boosts.value = answer ?: read.copy(mine = changed)
        }
    }
    asking?.let { asked ->
        AlertDialog(onDismissRequest = { asking = null }, title = { Text(appString(R.string.boost_confirm_title, name)) },
            text = { Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                boostConfirmText(GroupUsageRules.effect(asked.usage, now), asked.offer).forEach { Text(it) }
            } },
            confirmButton = { TextButton({ asking = null; boost(asked) }, Modifier.testTag("boost.add.confirm")) { Text(appString(R.string.boost_use_one)) } },
            dismissButton = { TextButton({ asking = null }) { Text(appString(R.string.common_not_now)) } })
    }
}

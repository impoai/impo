package ai.impo.ui

import ai.impo.appString
import androidx.compose.ui.res.stringResource
import ai.impo.R
import ai.impo.billing.ProBillingState
import ai.impo.billing.WebBillingState
import ai.impo.billing.billedOnWeb
import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import ai.impo.data.AppState
import ai.impo.data.AppViewModel
import ai.impo.data.UserSettings
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle

internal enum class ProReason(val route: String, private val headlineId: Int) {
    PLAN("plan", R.string.pro_plan_impo_pro), POWER("power", R.string.pro_plan_power_mode_is_part_of),
    REWIND("rewind", R.string.pro_plan_longer_rewinds_are_part_of), BOOST(ai.impo.client.BoostRules.PAYWALL_REASON, R.string.boost_pro_includes);
    val headline get() = appString(headlineId)

    companion object { fun from(route: String?) = entries.firstOrNull { it.route == route } ?: PLAN }
}

internal const val GOOGLE_MANAGE_URL = "https://play.google.com/store/account/subscriptions?sku=ai.impo.pro.monthly&package=ai.impo.android"
internal const val APPLE_MANAGE_URL = "https://apps.apple.com/account/subscriptions"
private fun Context.activity(): Activity? = when (this) { is Activity -> this; is ContextWrapper -> baseContext.activity(); else -> null }

internal data class BoostPurchase(val account: String, val page: String, val startedAt: Long) {
    fun returns(account: String?, page: String?, pro: Boolean, front: Boolean, now: Long): Boolean =
        pro && front && account == this.account && page == this.page && now - startedAt in 0..WINDOW_MILLIS

    companion object {
        const val WINDOW_MILLIS = 30 * 60_000L
        fun of(reason: ProReason, account: String?, page: String?, now: Long): BoostPurchase? =
            if (reason == ProReason.BOOST && account != null && page != null) BoostPurchase(account, page, now) else null
        val saver = listSaver<BoostPurchase?, Any>({ kept -> kept?.let { listOf(it.account, it.page, it.startedAt) }.orEmpty() },
            { BoostPurchase(it[0] as String, it[1] as String, it[2] as Long) })
    }
}

@Composable private fun rememberBoostPurchase(vm: AppViewModel, state: AppState, reason: ProReason, boostPage: String?, returnToBoost: () -> Unit): () -> Unit {
    val account = state.account?.dataKey
    var started by rememberSaveable(stateSaver = BoostPurchase.saver) { mutableStateOf<BoostPurchase?>(null) }
    val lifecycle by LocalLifecycleOwner.current.lifecycle.currentStateFlow.collectAsState()
    val front = lifecycle.isAtLeast(Lifecycle.State.RESUMED)
    val pro = state.billing.plan?.isPro == true
    LaunchedEffect(vm) { vm.purchaseEnded.collect { started = null } }
    LaunchedEffect(started, account, boostPage, pro, front) {
        if (started?.returns(account, boostPage, pro, front, System.currentTimeMillis()) != true) return@LaunchedEffect
        started = null
        returnToBoost()
    }
    return { started = BoostPurchase.of(reason, account, boostPage, System.currentTimeMillis()) }
}

@Composable internal fun PlanScreen(vm: AppViewModel, state: AppState, back: () -> Unit, reason: String? = null, boostPage: String? = null, returnToBoost: () -> Unit = {}) {
    val context = LocalContext.current
    val debugMode by vm.debug.enabled.collectAsStateWithLifecycle()
    LaunchedEffect(state.account?.contextScope) { vm.openPlan() }
    val open: (String) -> Unit = { openWeb(context, it) }
    val opened = rememberBoostPurchase(vm, state, ProReason.from(reason), boostPage, returnToBoost)
    PlanContent(state, ProReason.from(reason), back, purchase = { context.activity()?.let { vm.purchasePro(it, open, opened) } },
        restore = vm::restorePurchases, retry = vm::openPlan, open = open, debugMode = debugMode, manageWeb = { vm.manageWebPlan(open) })
}

internal fun sandboxPurchaseNote(profile: UserSettings, debugMode: Boolean): String? = when {
    !debugMode || profile.planEnvironment != "Sandbox" -> null
    profile.planStore == "google" -> appString(R.string.pro_plan_test_purchase_google_play)
    billedOnWeb(profile.planStore) -> appString(R.string.pro_plan_test_purchase_web)
    else -> appString(R.string.pro_plan_sandbox_purchase)
}

@Composable internal fun PlanBadge(pro: Boolean, modifier: Modifier = Modifier) {
    Surface(color = Sage, shape = MaterialTheme.shapes.small, modifier = modifier.testTag("plan.badge")) {
        Text(if (pro) stringResource(R.string.pro_plan_pro) else stringResource(R.string.pro_plan_free), style = MaterialTheme.typography.labelMedium, color = Muted,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp))
    }
}

internal fun storeError(billing: ProBillingState, web: WebBillingState): String? =
    billing.error.takeIf { !web.available || billing.pending || billing.manageGoogle }

internal enum class PlanStore(val tag: String) { GOOGLE("google"), APPLE("apple"), WEB("web") }

private fun planStore(store: String?): PlanStore = when {
    store == "google" -> PlanStore.GOOGLE
    billedOnWeb(store) -> PlanStore.WEB
    else -> PlanStore.APPLE
}

private fun otherPlanStores(profile: UserSettings): List<PlanStore>? =
    profile.planOtherStores?.takeIf { profile.planPro }?.map(::planStore)?.distinct()?.sorted()

internal fun duplicateNotice(profile: UserSettings): String? {
    val others = otherPlanStores(profile) ?: return null
    if (others.isEmpty()) return appString(R.string.pro_plan_duplicate)
    return appString(R.string.pro_plan_duplicate_on, ai.impo.interfaceList(others.map { store ->
        appString(when (store) {
            PlanStore.GOOGLE -> R.string.pro_plan_place_google_play
            PlanStore.APPLE -> R.string.pro_plan_place_app_store
            PlanStore.WEB -> R.string.pro_plan_place_web
        })
    }))
}

internal fun planManageStores(profile: UserSettings): List<PlanStore> =
    (listOf(planStore(profile.planStore)) + otherPlanStores(profile).orEmpty()).distinct()

internal fun deletionStores(profile: UserSettings): List<PlanStore> =
    if (!profile.planPro) emptyList()
    else (listOfNotNull(profile.planStore).map(::planStore) + otherPlanStores(profile).orEmpty()).distinct()

@Composable internal fun DuplicatePlanNotice(text: String, tag: String) {
    Surface(color = MaterialTheme.colorScheme.errorContainer, shape = RoundedCornerShape(16.dp), modifier = Modifier.fillMaxWidth().testTag(tag)) {
        Text(text, color = MaterialTheme.colorScheme.onErrorContainer, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(12.dp))
    }
}

@Composable internal fun PlanContent(state: AppState, reason: ProReason, back: () -> Unit, purchase: () -> Unit, restore: () -> Unit, retry: () -> Unit, open: (String) -> Unit, debugMode: Boolean = false, manageWeb: () -> Unit = {}) {
    val inGroup = state.activeFamily != null
    val billing = state.billing
    val web = state.webBilling
    val linking = web.opening != null
    val profile = personalPlanProfile(state.profile, inGroup, billing.plan)
    val planKnown = !(inGroup && billing.plan == null)
    Column(Modifier.fillMaxSize().testTag("plan.paywall")) {
        PageHeader(stringResource(R.string.pro_plan_impo_pro), actions = { TextButton(onClick = back, modifier = Modifier.testTag("plan.close"), colors = ButtonDefaults.textButtonColors(contentColor = Ink)) { Text(stringResource(R.string.common_close)) } })
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp).padding(top = 12.dp, bottom = 28.dp), verticalArrangement = Arrangement.spacedBy(20.dp)) {
            PaperCard {
                Box(Modifier.size(44.dp).clip(RoundedCornerShape(12.dp)).background(BrandTileColor), contentAlignment = Alignment.Center) { ImpoBrandMark(Modifier.size(26.dp)) }
                Text(reason.headline, style = MaterialTheme.typography.headlineMedium, color = Ink)
                ProBenefit(ImpoIcons.Sparkles, appString(R.string.pro_plan_power_model), appString(R.string.pro_plan_more_capable_reasoning_for_every), reason == ProReason.POWER)
                ProBenefit(ImpoIcons.History, appString(R.string.pro_plan_rewinds_up_to_8_hours), appString(R.string.pro_plan_keep_a_whole_morning_or), reason == ProReason.REWIND)
                ProBenefit(ImpoIcons.Image, appString(R.string.pro_plan_better_images), appString(R.string.pro_plan_more_detailed_pictures_when_you), false)
                ProBenefit(ImpoIcons.Zap, appString(R.string.boost_benefit_title), appString(R.string.boost_benefit_body), reason == ProReason.BOOST)
                Text(appString(R.string.pro_plan_free_includes_images_the_balanced), style = MaterialTheme.typography.labelMedium, color = Muted)
            }
            Column(Modifier.padding(horizontal = 4.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                if (planKnown && profile.planPro) {
                    Text(appString(R.string.pro_plan_youre_on_impo_pro), style = MaterialTheme.typography.titleLarge, modifier = Modifier.testTag("plan.active"))
                    Text(planSummary(profile), style = MaterialTheme.typography.bodyMedium, color = Muted)
                    val onWeb = billedOnWeb(profile.planStore)
                    val portal = web.manageNote.takeIf { onWeb }
                    Text(portal ?: if (onWeb) appString(R.string.pro_plan_subscribed_on_the_web_manage) else if (profile.planStore == "google") appString(R.string.pro_plan_managed_through_google_play) else appString(R.string.pro_plan_managed_through_the_app_store), color = Muted, style = MaterialTheme.typography.bodyMedium)
                    sandboxPurchaseNote(profile, debugMode)?.let { Text(it, style = MaterialTheme.typography.labelMedium, color = Muted) }
                    val duplicate = duplicateNotice(profile)
                    duplicate?.let { DuplicatePlanNotice(it, "plan.duplicate") }
                    val stores = if (duplicate != null) planManageStores(profile) else emptyList()
                    if (stores.size > 1) stores.forEachIndexed { index, store ->
                        val tag = Modifier.testTag(if (index == 0) "plan.manage" else "plan.manage.${store.tag}")
                        when (store) {
                            PlanStore.GOOGLE -> SecondaryCapsule(appString(R.string.pro_plan_manage_google_play), { open(GOOGLE_MANAGE_URL) }, tag)
                            PlanStore.APPLE -> SecondaryCapsule(appString(R.string.pro_plan_manage_app_store), { open(APPLE_MANAGE_URL) }, tag)
                            PlanStore.WEB -> web.manageOther?.let { SecondaryCapsule(it, manageWeb, tag, enabled = !linking) }
                        }
                    }
                    else if (portal != null) SecondaryCapsule(appString(R.string.pro_plan_manage_subscription), manageWeb, Modifier.testTag("plan.manage"), enabled = !linking)
                    else if (!onWeb) SecondaryCapsule(appString(R.string.pro_plan_manage_subscription), { open(if (profile.planStore == "google") GOOGLE_MANAGE_URL else APPLE_MANAGE_URL) }, Modifier.testTag("plan.manage"))
                } else {
                    if (planKnown) Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) { Text(appString(R.string.pro_plan_your_current_plan), color = Muted, style = MaterialTheme.typography.bodyMedium); PlanBadge(false) }
                    val price = if (web.available) web.price else billing.offer?.price
                    val attention = web.attention
                    price?.let { Text(appString(R.string.pro_plan_1_s_month, it), style = MaterialTheme.typography.titleLarge, modifier = Modifier.testTag("plan.price")) }
                    if (billing.pending || billing.manageGoogle) {
                        PrimaryCapsule(appString(R.string.pro_plan_manage_subscription), { open(GOOGLE_MANAGE_URL) }, Modifier.testTag("plan.manage"))
                    } else if (attention != null) {
                        Text(attention, color = Muted, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.testTag("plan.attention"))
                        PrimaryCapsule(appString(R.string.pro_plan_manage_subscription), manageWeb, Modifier.testTag("plan.manage"), enabled = !linking)
                    } else PrimaryCapsule(price?.let { appString(R.string.pro_plan_subscribe_1_s_month, it) } ?: appString(R.string.pro_plan_subscribe), purchase, Modifier.testTag("plan.subscribe"),
                        enabled = !billing.busy && !linking)
                    val terms = if (web.available) web.terms else appString(R.string.pro_plan_auto_renews_monthly_until_canceled).takeIf { billing.offer != null }
                    terms?.let { Text(it, style = MaterialTheme.typography.labelMedium, color = Muted, modifier = Modifier.testTag("plan.terms")) }
                    QuietCapsule(appString(R.string.pro_plan_restore_purchases), restore, Modifier.testTag("plan.restore"), enabled = !billing.busy && !linking)
                    web.message?.let { Text(it, color = Muted, style = MaterialTheme.typography.labelMedium, modifier = Modifier.testTag("plan.web.status")) }
                }
                val progress = web.opening ?: appString(R.string.pro_plan_checking_your_subscription).takeIf { billing.busy || web.checking }
                progress?.let { ImpoLoading(it) }
                billing.message?.let { Text(it, color = Muted, style = MaterialTheme.typography.labelMedium, modifier = Modifier.testTag("plan.status")) }
                ErrorNotice(storeError(billing, web), if (!billing.busy) retry else null)
                ErrorNotice(web.error, if (!linking) retry else null)
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Center) {
                TextButton(onClick = { open("https://impo.ai/terms/") }, colors = ButtonDefaults.textButtonColors(contentColor = Muted)) { Text(appString(R.string.pro_plan_terms_of_service)) }
                TextButton(onClick = { open("https://impo.ai/privacy/") }, colors = ButtonDefaults.textButtonColors(contentColor = Muted)) { Text(appString(R.string.pro_plan_privacy_policy)) }
            }
        }
    }
}

@Composable private fun ProBenefit(icon: ImageVector, title: String, detail: String, highlighted: Boolean) {
    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Box(Modifier.size(36.dp).clip(RoundedCornerShape(12.dp)).background(if (highlighted) AccentMuted else Sage), contentAlignment = Alignment.Center) {
            Icon(icon, null, Modifier.size(19.dp), tint = if (highlighted) Forest else QuietIcon)
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium.copy(fontWeight = if (highlighted) androidx.compose.ui.text.font.FontWeight.SemiBold else androidx.compose.ui.text.font.FontWeight.Medium), color = Ink)
            Text(detail, style = MaterialTheme.typography.labelMedium, color = Muted)
        }
    }
}

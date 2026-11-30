package ai.impo.ui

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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import ai.impo.data.AppState
import ai.impo.data.AppViewModel
import ai.impo.data.UserSettings

internal enum class ProReason(val route: String, val headline: String) {
    PLAN("plan", "Impo Pro"), POWER("power", "Power mode is part of Impo Pro"),
    REWIND("rewind", "Longer Rewinds are part of Impo Pro");
    companion object { fun from(route: String?) = entries.firstOrNull { it.route == route } ?: PLAN }
}
internal const val GOOGLE_MANAGE_URL = "https://play.google.com/store/account/subscriptions?sku=ai.impo.pro.monthly&package=ai.impo.android"
internal const val APPLE_MANAGE_URL = "https://apps.apple.com/account/subscriptions"
private fun Context.activity(): Activity? = when (this) { is Activity -> this; is ContextWrapper -> baseContext.activity(); else -> null }

@Composable fun PlanScreen(vm: AppViewModel, state: AppState, back: () -> Unit, reason: String? = null) {
    val context = LocalContext.current
    LaunchedEffect(state.account?.contextScope) { vm.openPlan() }
    PlanContent(state, ProReason.from(reason), back, purchase = { context.activity()?.let(vm::purchasePro) },
        restore = vm::restorePurchases, retry = vm::openPlan, open = { openWeb(context, it) })
}

@Composable internal fun PlanBadge(pro: Boolean, modifier: Modifier = Modifier) {
    Surface(color = Sage, shape = MaterialTheme.shapes.small, modifier = modifier.testTag("plan.badge")) {
        Text(if (pro) "Pro" else "Free", style = MaterialTheme.typography.labelMedium, color = Muted,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp))
    }
}

@Composable internal fun PlanContent(state: AppState, reason: ProReason, back: () -> Unit, purchase: () -> Unit, restore: () -> Unit, retry: () -> Unit, open: (String) -> Unit) {
    val profile = if (reason == ProReason.PLAN) personalPlanProfile(state.profile, state.activeFamily != null, state.billing.plan) else state.profile
    val billing = state.billing
    Column(Modifier.fillMaxSize().testTag("plan.paywall")) {
        PageHeader("Impo Pro", actions = { TextButton(onClick = back, modifier = Modifier.testTag("plan.close"), colors = ButtonDefaults.textButtonColors(contentColor = Ink)) { Text("Close") } })
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp).padding(top = 12.dp, bottom = 28.dp), verticalArrangement = Arrangement.spacedBy(20.dp)) {
            // iOS ProPaywallView: one benefits card (mark tile, headline, the two benefits, the Free note), then the plan below it.
            PaperCard {
                Box(Modifier.size(44.dp).clip(RoundedCornerShape(12.dp)).background(BrandTileColor), contentAlignment = Alignment.Center) { ImpoBrandMark(Modifier.size(26.dp)) }
                Text(reason.headline, style = MaterialTheme.typography.headlineMedium, color = Ink)
                ProBenefit(ImpoIcons.Sparkles, "Power model", "More capable reasoning for every reply, task and Moments post.", reason == ProReason.POWER)
                ProBenefit(ImpoIcons.History, "Rewinds up to 8 hours", "Keep a whole morning or a long meeting in one Rewind.", reason == ProReason.REWIND)
                ProBenefit(ImpoIcons.Image, "Better images", "More detailed pictures when you ask Impo to draw or design something.", false)
                Text("Free includes images, the Balanced model and 1-hour Rewinds. Your account's plan applies on every device.", style = MaterialTheme.typography.labelMedium, color = Muted)
            }
            Column(Modifier.padding(horizontal = 4.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                if (reason == ProReason.PLAN && state.activeFamily != null && billing.plan == null) {
                    if (billing.error == null) ImpoLoading("Checking your subscription…")
                } else if (profile.planPro) {
                    Text("You're on Impo Pro", style = MaterialTheme.typography.titleLarge, modifier = Modifier.testTag("plan.active"))
                    Text(planSummary(profile), style = MaterialTheme.typography.bodyMedium, color = Muted)
                    Text(if (profile.planStore == "stripe") "Subscribed on the web. Manage your subscription in Settings at impo.ai." else if (profile.planStore == "google") "Managed through Google Play." else "Managed through the App Store. Your plan also works on Android.", color = Muted, style = MaterialTheme.typography.bodyMedium)
                    if (profile.planEnvironment == "Sandbox") Text(if (profile.planStore == "stripe") "Test purchase (Stripe)" else if (profile.planStore == "google") "Test purchase (Google Play)" else "Sandbox purchase (TestFlight)", style = MaterialTheme.typography.labelMedium, color = Muted)
                    if (profile.planStore != "stripe") SecondaryCapsule("Manage subscription", { open(if (profile.planStore == "google") GOOGLE_MANAGE_URL else APPLE_MANAGE_URL) }, Modifier.testTag("plan.manage"))
                } else {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) { Text("Your current plan", color = Muted, style = MaterialTheme.typography.bodyMedium); PlanBadge(false) }
                    billing.offer?.let { offer -> Text("${offer.price} / month", style = MaterialTheme.typography.titleLarge, modifier = Modifier.testTag("plan.price")) }
                    if (billing.pending || billing.manageGoogle) {
                        PrimaryCapsule("Manage subscription", { open(GOOGLE_MANAGE_URL) }, Modifier.testTag("plan.manage"))
                    } else PrimaryCapsule(billing.offer?.let { "Subscribe · ${it.price} / month" } ?: "Subscribe", purchase, Modifier.testTag("plan.subscribe"),
                        enabled = billing.offer != null && !billing.busy)
                    if (billing.offer != null) Text("Auto-renews monthly until canceled. Cancel anytime in Google Play. Payment is charged to your Google Play account.", style = MaterialTheme.typography.labelMedium, color = Muted)
                    QuietCapsule("Restore purchases", restore, Modifier.testTag("plan.restore"), enabled = !billing.busy)
                }
                if (billing.busy && (reason != ProReason.PLAN || state.activeFamily == null || billing.plan != null)) ImpoLoading("Checking your subscription…")
                billing.message?.let { Text(it, color = Muted, style = MaterialTheme.typography.labelMedium, modifier = Modifier.testTag("plan.status")) }
                ErrorNotice(billing.error, if (!billing.busy) retry else null)
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Center) {
                TextButton(onClick = { open("https://impo.ai/terms/") }, colors = ButtonDefaults.textButtonColors(contentColor = Muted)) { Text("Terms of Service") }
                TextButton(onClick = { open("https://impo.ai/privacy/") }, colors = ButtonDefaults.textButtonColors(contentColor = Muted)) { Text("Privacy Policy") }
            }
        }
    }
}

/** A benefit as iOS draws it: the icon in a 36dp tile, a title and a muted line. The highlighted one is the reason the plan opened. */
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

package ai.impo.ui

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import ai.impo.data.AppState
import ai.impo.data.AppViewModel
import ai.impo.data.UserSettings

internal enum class ProReason(val route: String, val headline: String) {
    PLAN("plan", "Impo Pro"), POWER("power", "Power mode is part of Impo Pro"),
    REWIND("rewind", "Longer Rewinds are part of Impo Pro"), GADGET("gadget", "Six months of Pro, a gadget on us");
    companion object { fun from(route: String?) = entries.firstOrNull { it.route == route } ?: PLAN }
}
internal const val GOOGLE_MANAGE_URL = "https://play.google.com/store/account/subscriptions?sku=ai.impo.pro.monthly&package=ai.impo.android"
internal const val APPLE_MANAGE_URL = "https://apps.apple.com/account/subscriptions"
private fun Context.activity(): Activity? = when (this) { is Activity -> this; is ContextWrapper -> baseContext.activity(); else -> null }

@Composable fun PlanScreen(vm: AppViewModel, state: AppState, back: () -> Unit, reason: String? = null) {
    val context = LocalContext.current
    LaunchedEffect(state.account?.requestScope) { vm.openPlan() }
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
    val profile = state.profile
    val billing = state.billing
    Column(Modifier.fillMaxSize().testTag("plan.paywall")) {
        PageHeader("Impo Pro", actions = { TextButton(onClick = back, modifier = Modifier.testTag("plan.close")) { Text("Close") } })
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp).padding(top = 16.dp, bottom = 24.dp), verticalArrangement = Arrangement.spacedBy(20.dp)) {
            Text(reason.headline, style = MaterialTheme.typography.headlineMedium)
            ProBenefit(ImpoIcons.Sparkles, "Power model", "More capable reasoning for every reply, task and Brief.", reason == ProReason.POWER)
            ProBenefit(ImpoIcons.History, "Rewinds up to 8 hours", "Keep a whole morning or a long meeting in one Rewind.", reason == ProReason.REWIND)
            ProBenefit(ImpoIcons.Waypoints, "A gadget when they launch", "Keep Pro for six months and we send you one of the first Impo gadgets, free.", reason == ProReason.GADGET)
            Text("Free keeps the Balanced model and 1-hour Rewinds. Your account's plan applies on every device.", style = MaterialTheme.typography.bodySmall, color = Muted)
            HorizontalDivider(color = Border)
            if (profile.planPro) {
                Text("You're on Impo Pro", style = MaterialTheme.typography.titleLarge, modifier = Modifier.testTag("plan.active"))
                profile.planExpiresAt?.let { Text("${if (profile.planWillRenew) "Renews" else "Ends"} ${shortDate(it)}", style = MaterialTheme.typography.bodySmall, color = Muted) }
                Text(if (profile.planStore == "google") "Managed through Google Play." else "Managed through the App Store. Your plan also works on Android.", color = Muted, style = MaterialTheme.typography.bodySmall)
                if (profile.planEnvironment == "Sandbox") Text(if (profile.planStore == "google") "Test purchase (Google Play)" else "Sandbox purchase (TestFlight)", style = MaterialTheme.typography.labelMedium, color = Muted)
                OutlinedButton(onClick = { open(if (profile.planStore == "google") GOOGLE_MANAGE_URL else APPLE_MANAGE_URL) }, modifier = Modifier.fillMaxWidth().heightIn(min = 50.dp).testTag("plan.manage")) { Text("Manage subscription") }
            } else {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) { Text("Your current plan", color = Muted); PlanBadge(false) }
                billing.offer?.let { offer ->
                    Text("${offer.price} / month", style = MaterialTheme.typography.titleLarge, modifier = Modifier.testTag("plan.price"))
                    Text("Auto-renews monthly until canceled. Cancel anytime in Google Play. Payment is charged to your Google Play account.", style = MaterialTheme.typography.bodySmall, color = Muted)
                }
                if (billing.pending || billing.manageGoogle) {
                    OutlinedButton(onClick = { open(GOOGLE_MANAGE_URL) }, modifier = Modifier.fillMaxWidth().heightIn(min = 50.dp).testTag("plan.manage")) { Text("Manage subscription") }
                } else Button(onClick = purchase, enabled = billing.offer != null && !billing.busy, modifier = Modifier.fillMaxWidth().heightIn(min = 50.dp).testTag("plan.subscribe")) {
                    Text(billing.offer?.let { "Subscribe · ${it.price} / month" } ?: "Subscribe")
                }
                TextButton(onClick = restore, enabled = !billing.busy, modifier = Modifier.fillMaxWidth().testTag("plan.restore")) { Text("Restore purchases") }
            }
            if (billing.busy) ImpoLoading("Checking your subscription…")
            billing.message?.let { Text(it, color = Muted, style = MaterialTheme.typography.bodySmall, modifier = Modifier.testTag("plan.status")) }
            ErrorNotice(billing.error, if (!billing.busy) retry else null)
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Center) {
                TextButton(onClick = { open("https://impo.ai/terms/") }) { Text("Terms of Service") }
                TextButton(onClick = { open("https://impo.ai/privacy/") }) { Text("Privacy Policy") }
            }
        }
    }
}

@Composable private fun ProBenefit(icon: ImageVector, title: String, detail: String, highlighted: Boolean) {
    Row(verticalAlignment = Alignment.Top, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Surface(color = Sage, shape = MaterialTheme.shapes.small) { Box(Modifier.size(36.dp), contentAlignment = Alignment.Center) { Icon(icon, null, Modifier.size(22.dp)) } }
        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(title, style = MaterialTheme.typography.bodyLarge, fontWeight = if (highlighted) FontWeight.SemiBold else FontWeight.Medium)
            Text(detail, style = MaterialTheme.typography.bodySmall, color = Muted)
        }
    }
}

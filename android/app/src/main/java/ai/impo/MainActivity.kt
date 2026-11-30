package ai.impo

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.core.view.doOnPreDraw
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.lifecycle.lifecycleScope
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.collectAsState
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import ai.impo.data.AppViewModel
import ai.impo.ui.ImpoApp
import ai.impo.ui.ImpoTheme
import com.clerk.api.Clerk
import ai.impo.data.readSharedInput
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class MainActivity : ComponentActivity() {
    private val model: AppViewModel by viewModels()
    private var showHealthPrivacy by mutableStateOf(false)
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        // The Photos prompt of Photo Recap needs this activity's launcher, registered before it starts.
        ai.impo.photos.PhotoPermissions.attach(this)
        // A recreated activity still carries the share and the sign-in token it already used.
        handleIntent(intent, fresh = savedInstanceState == null)
        val app = application as ImpoApplication
        if (BuildConfig.DEBUG && intent.getBooleanExtra("impo.test.telemetry", false)) {
            CrashReporting.integrationCheck(intent.getBooleanExtra("impo.test.crash", false))
        }
        // The impo.ai APK asks impo.ai; the Play build asks Google Play and updates there.
        app.upgrade.checkOnce(app.scope) {
            if (!app.telemetry.optionalUpdatePromptEnabled) return@checkOnce null
            if (BuildConfig.DISTRIBUTION == "play") ai.impo.data.playRelease(applicationContext)
            else if (BuildConfig.DEBUG) intent.getStringExtra("impo.test.release")?.let {
                ai.impo.client.AppRelease.update(it, BuildConfig.VERSION_CODE, android.os.Build.VERSION.SDK_INT)
            } else ai.impo.client.AppReleaseClient().check(BuildConfig.VERSION_CODE, android.os.Build.VERSION.SDK_INT)
        }
        setContent {
            val appearance by app.appearance.appearance.collectAsState()
            ImpoTheme(appearance = appearance) {
            val update by app.upgrade.available.collectAsState()
            val debugMode by app.debug.enabled.collectAsState()
            val overlay by app.debug.overlay.collectAsState()
            ImpoApp(model)
            if (debugMode && overlay) ai.impo.ui.PerformanceOverlay()
            if (showHealthPrivacy) AlertDialog(onDismissRequest = { showHealthPrivacy = false },
                title = { Text("Your health data in Impo") },
                text = { Text("When you enable Health in Connections, Impo can read the health categories you permit to answer your requests. Requested summaries are sent to your Impo account for your agent to use. Impo does not write health records. You can turn this connection off or revoke access in Health Connect at any time. Missing samples are treated as unknown.") },
                confirmButton = { TextButton(onClick = { showHealthPrivacy = false }) { Text("Done") } },
                dismissButton = { TextButton(onClick = { ai.impo.ui.openWeb(this, "https://impo.ai/privacy/") }) { Text("Privacy policy") } })
            if (!showHealthPrivacy) update?.let { release ->
                AlertDialog(onDismissRequest = { app.upgrade.dismiss() },
                    title = { Text("Update available") },
                    text = { Text(if (BuildConfig.DISTRIBUTION == "play") "A new version of Impo is available on Google Play. You can update now or keep using this version."
                        else "Impo ${release.version} (${release.build}) is available. You can update now or keep using this version.") },
                    confirmButton = { TextButton(onClick = {
                        app.upgrade.dismiss()
                        runCatching { startActivity(Intent(Intent.ACTION_VIEW, android.net.Uri.parse(release.url))) }
                            .onFailure { if (BuildConfig.DISTRIBUTION == "play") runCatching { startActivity(Intent(Intent.ACTION_VIEW, android.net.Uri.parse(ai.impo.data.playWebUrl(packageName)))) } }
                    }) { Text("Update") } },
                    dismissButton = { TextButton(onClick = { app.upgrade.dismiss() }) { Text("Later") } })
            }
        } }
        window.decorView.doOnPreDraw { app.telemetry.finishStartup() }
    }
    override fun onNewIntent(intent: Intent) { super.onNewIntent(intent); setIntent(intent); handleIntent(intent, fresh = true) }
    private fun handleIntent(intent: Intent, fresh: Boolean) {
        if (fresh && intent.action in setOf(Intent.ACTION_SEND, Intent.ACTION_SEND_MULTIPLE)) lifecycleScope.launch {
            model.share.value = withContext(Dispatchers.IO) { readSharedInput(applicationContext, intent) }
        }
        (application as ImpoApplication).push.opened(intent)
        if (intent.action in setOf("androidx.health.ACTION_SHOW_PERMISSIONS_RATIONALE", "android.intent.action.VIEW_PERMISSION_USAGE")) showHealthPrivacy = true
        if (BuildConfig.DEBUG) intent.getStringExtra("impo.test.codeApi")?.takeIf { ai.impo.client.apiBaseUrlAllowed(it, allowLocalHttp = true) }?.let { model.debugCodeApi = it }
        // A Family invite link (https://impo.ai/join/<code> or ai.impo://join?code=) opens the join with its code.
        val invite = if (fresh && intent.action == Intent.ACTION_VIEW) intent.dataString?.let(ai.impo.client.FamilyEverydayRules::inviteCode) else null
        if (invite != null) model.openInvite(invite)
        else if (BuildConfig.CLERK_PUBLISHABLE_KEY.isNotBlank()) Clerk.auth.handle(intent.data)
        if (BuildConfig.DEBUG) intent.getStringExtra("impo.test.api")?.let { endpoint -> lifecycleScope.launch { model.auth.connectDevelopment(endpoint, intent.getStringExtra("impo.test.user") ?: "alice") } }
        // A Clerk sign-in token works once: the app scope finishes it across a rotation, and the intent drops it.
        if (BuildConfig.DEBUG && fresh) intent.getStringExtra("impo.test.ticket")?.let { ticket ->
            intent.removeExtra("impo.test.ticket")
            (application as ImpoApplication).scope.launch { model.auth.signInWithTicket(ticket) }
        }
        // Hand checks against the local fixture: a development account otherwise skips onboarding and the links prompt.
        if (BuildConfig.DEBUG && intent.getBooleanExtra("impo.test.onboarding", false)) model.debugOnboarding = true
        if (BuildConfig.DEBUG && intent.getBooleanExtra("impo.test.sidebar", false)) model.debugSidebar = true
    }
    override fun onResume() { super.onResume(); (application as ImpoApplication).push.foreground(true); model.resumed() }
    override fun onDestroy() { ai.impo.photos.PhotoPermissions.detach(this); super.onDestroy() }
    override fun onStop() { (application as ImpoApplication).push.foreground(false); model.paused(); super.onStop() }
}

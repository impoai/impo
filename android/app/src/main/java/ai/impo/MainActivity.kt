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
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {
    private val model: AppViewModel by viewModels()
    private var showHealthPrivacy by mutableStateOf(false)
    private var opening = false
    override fun attachBaseContext(newBase: android.content.Context) {
        super.attachBaseContext(newBase)
        applyOverrideConfiguration(ai.impo.data.TextSizeStore.override(newBase))
    }
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        opening = savedInstanceState == null
        enableEdgeToEdge()
        // The Photos prompt of Photo Recap needs this activity's launcher, registered before it starts.
        ai.impo.photos.PhotoPermissions.attach(this)
        // A recreated activity still carries the share and the sign-in token it already used.
        handleIntent(intent, fresh = savedInstanceState == null)
        val app = application as ImpoApplication
        if (BuildConfig.DEBUG && intent.getBooleanExtra("impo.test.telemetry", false)) {
            CrashReporting.integrationCheck(intent.getBooleanExtra("impo.test.crash", false))
        }
        if (BuildConfig.DEBUG && savedInstanceState == null) app.updates.fixture(intent.getStringExtra("impo.test.release"), intent.getStringExtra("impo.test.update"), intent.getStringExtra("impo.test.releaseOrigin"))
        setContent {
            val appearance by app.appearance.appearance.collectAsState()
            ImpoTheme(appearance = appearance) {
            val update by app.updates.prompt.collectAsState()
            val debugMode by app.debug.enabled.collectAsState()
            val overlay by app.debug.overlay.collectAsState()
            androidx.compose.runtime.CompositionLocalProvider(ai.impo.ui.LocalReviewBlocked provides (showHealthPrivacy || update != null)) {
                ImpoApp(model)
            }
            ai.impo.ui.StickerPrompts()
            if (debugMode && overlay) ai.impo.ui.PerformanceOverlay()
            if (showHealthPrivacy) AlertDialog(onDismissRequest = { showHealthPrivacy = false },
                title = { Text(appString(R.string.app_your_health_data_in_impo)) },
                text = { Text(appString(R.string.app_when_you_enable_health_in)) },
                confirmButton = { TextButton(onClick = { showHealthPrivacy = false }) { Text(appString(R.string.common_done)) } },
                dismissButton = { TextButton(onClick = { ai.impo.ui.openWeb(this, "https://impo.ai/privacy/") }) { Text(appString(R.string.common_privacy_policy)) } })
            if (!showHealthPrivacy) ai.impo.ui.AppUpdatePrompt(app.updates, update)
        } }
        window.decorView.doOnPreDraw { app.telemetry.finishStartup() }
    }
    override fun onNewIntent(intent: Intent) { super.onNewIntent(intent); setIntent(intent); handleIntent(intent, fresh = true) }
    private fun handleIntent(intent: Intent, fresh: Boolean) {
        if (fresh && intent.action in setOf(Intent.ACTION_SEND, Intent.ACTION_SEND_MULTIPLE)) model.receiveSharedInput(intent)
        if (fresh) RewindShortcut.receive(intent.action)
        (application as ImpoApplication).push.opened(intent)
        if (fresh) (application as ImpoApplication).updates.installIntent(intent)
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
        if (BuildConfig.DEBUG) intent.getStringExtra("impo.test.tab")?.let { model.debugTab = it }
        if (BuildConfig.DEBUG && intent.getBooleanExtra("impo.test.askImpoShortIdle", false)) model.debugAskShortIdle = true
        if (BuildConfig.DEBUG && fresh && intent.getBooleanExtra("impo.test.resetGroupAgentIntro", false)) ai.impo.ui.GroupAskPrefs.resetIntro(this)
    }
    override fun onResume() {
        super.onResume()
        val app = application as ImpoApplication
        app.push.foreground(true)
        app.updates.foreground(this, opening)
        opening = false
        model.resumed()
    }

    override fun onPause() {
        (application as ImpoApplication).updates.background(this)
        super.onPause()
    }

    override fun onDestroy() { ai.impo.photos.PhotoPermissions.detach(this); super.onDestroy() }
    override fun onStop() { (application as ImpoApplication).push.foreground(false); model.paused(); super.onStop() }
}

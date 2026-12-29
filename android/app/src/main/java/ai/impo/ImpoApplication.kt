package ai.impo

import ai.impo.data.ApiTransport
import android.app.Application
import android.content.res.Configuration
import ai.impo.data.AuthController
import ai.impo.data.SettingsStore
import ai.impo.nativebridge.NativeAccount
import ai.impo.nativebridge.NativeBridge
import ai.impo.notifications.PushNotifications
import com.clerk.api.Clerk
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.distinctUntilChangedBy

/** The person's photo account: their login on this server, the same in every context (contracts/photo-intelligence.md). */
fun photoAccount(account: ai.impo.data.Account): ai.impo.photos.PhotoAccount =
    ai.impo.photos.PhotoAccount(scope = photoScope(account.baseUrl, account.development, account.id), endpoint = account.baseUrl)
fun photoScope(baseUrl: String, development: Boolean, accountId: String): String =
    baseUrl.trimEnd('/') + "|" + (if (development) "development:" else "clerk:") + accountId

class ImpoApplication : Application() {
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    lateinit var appearance: ai.impo.data.AppearanceStore
    lateinit var settings: SettingsStore
    lateinit var auth: AuthController
    lateinit var push: PushNotifications
    lateinit var analytics: ai.impo.data.UsageAnalytics
    lateinit var telemetry: MobileTelemetry
    lateinit var debug: ai.impo.data.DebugMode
    internal val appReview by lazy { ai.impo.data.AppReviewProgress(this) }
    internal val updates by lazy { ai.impo.data.AppUpdates(this) }
    @Volatile private var nativeAccount: NativeAccount? = null
    @Volatile private var nativeRequestScope: String? = null
    /**
     * Photo Recap's index for the signed-in person (contracts/photo-intelligence.md), in builds that have one: made here, so
     * the photo models' background work finds it when WorkManager starts the process.
     */
    var photos: ai.impo.photos.MyPhotosIndex? = null; private set
    internal fun clearRewindAuthorization() {
        nativeAccount?.api?.cancelInFlight()
        nativeAccount = null
        NativeBridge.accountChanged(this)
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        push.configurationChanged()
    }

    override fun onCreate() {
        super.onCreate()
        ai.impo.client.MiniGameRuntime.enableTracking()
        if (ai.impo.minigames.TiltControl.available(this)) ai.impo.client.MiniGameRuntime.enableTilt()
        ai.impo.minigames.GnmModel.install(this)
        AppLocale.attach(this)
        ImpoFirebase.initialize(this)
        CrashReporting.start(this)
        appearance = ai.impo.data.AppearanceStore(this)
        debug = ai.impo.data.DebugMode(this)
        settings = SettingsStore(this)
        val configured = BuildConfig.CLERK_PUBLISHABLE_KEY.isNotBlank()
        if (configured) Clerk.initialize(this, publishableKey = BuildConfig.CLERK_PUBLISHABLE_KEY)
        auth = AuthController(settings, scope, configured) { api, registration -> push.revokeSignedOut(api, registration) }
        push = PushNotifications(this)
        telemetry = MobileTelemetry(this)
        analytics = ai.impo.data.UsageAnalytics(this)
        NativeBridge.install(this,
            accountProvider = {
                nativeAccount?.takeIf { nativeRequestScope == auth.state.value.account?.requestScope }
            })
        if (ai.impo.photos.PhotoFeature.available) {
            ai.impo.photos.MyPhotosIndex.registerBackgroundTasks(this)
            photos = ai.impo.photos.MyPhotosIndex(this)
        }
        scope.launch {
            auth.state.distinctUntilChangedBy { it.loading to it.account?.contextScope }.collect { state ->
                if (state.loading) return@collect
                val account = state.account
                if (nativeRequestScope != account?.requestScope) {
                    nativeAccount?.api?.cancelInFlight()
                    nativeAccount = null
                    nativeRequestScope = account?.requestScope
                    nativeAccount = account?.let { NativeAccount(it.id, ApiTransport.client(it.baseUrl, auth.personalRewindTokens(it))) }
                    NativeBridge.accountChanged(this@ImpoApplication)
                }
                photos?.use(state.account?.let(::photoAccount))
                push.configure(state.account)
            }
        }
    }
}

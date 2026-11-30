package ai.impo

import ai.impo.data.ApiTransport
import android.app.Application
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
    internal var upgrade = ai.impo.data.SoftUpgrade()
    @Volatile private var nativeAccount: NativeAccount? = null
    @Volatile private var legacyRewindAccount: NativeAccount? = null
    @Volatile private var nativeRequestScope: String? = null
    @Volatile private var legacyContextScope: String? = null
    /**
     * Photo Recap's index for the signed-in person (contracts/photo-intelligence.md), in builds that have one: made here, so
     * the photo models' background work finds it when WorkManager starts the process.
     */
    var photos: ai.impo.photos.MyPhotosIndex? = null; private set
    internal fun clearRewindAuthorization() {
        nativeAccount?.api?.cancelInFlight()
        legacyRewindAccount?.api?.cancelInFlight()
        nativeAccount = null
        legacyRewindAccount = null
        NativeBridge.accountChanged(this)
    }

    override fun onCreate() {
        super.onCreate()
        CrashReporting.start(this)
        appearance = ai.impo.data.AppearanceStore(this)
        debug = ai.impo.data.DebugMode(this)
        settings = SettingsStore(this)
        val configured = BuildConfig.CLERK_PUBLISHABLE_KEY.isNotBlank()
        if (configured) Clerk.initialize(this, publishableKey = BuildConfig.CLERK_PUBLISHABLE_KEY)
        auth = AuthController(settings, scope, configured)
        push = PushNotifications(this)
        telemetry = MobileTelemetry(this)
        analytics = ai.impo.data.UsageAnalytics(this)
        NativeBridge.install(this,
            accountProvider = {
                nativeAccount?.takeIf { nativeRequestScope == auth.state.value.account?.requestScope }
            },
            legacyProvider = {
                legacyRewindAccount?.takeIf { legacyContextScope == auth.state.value.account?.contextScope }
            },
            personalIsOpen = { auth.state.value.account?.let { it.context == null } == true })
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
                legacyRewindAccount?.api?.cancelInFlight()
                legacyRewindAccount = null
                legacyContextScope = account?.contextScope
                legacyRewindAccount = account?.takeIf { it.context != null }?.let {
                    NativeAccount(it.dataKey, ApiTransport.client(it.baseUrl, auth.tokenProvider(it), owner = it.context?.ownerId))
                }
                NativeBridge.recoverLegacy(this@ImpoApplication)
                photos?.use(state.account?.let(::photoAccount))
                push.configure(state.account)
            }
        }
    }
}

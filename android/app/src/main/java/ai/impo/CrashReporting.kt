package ai.impo

import android.content.Context
import com.google.firebase.FirebaseApp
import com.google.firebase.crashlytics.FirebaseCrashlytics

internal class SanitizedCrash(type: String) : RuntimeException(type)

internal fun sanitizedCrash(error: Throwable, depth: Int = 0): Throwable = SanitizedCrash(error.javaClass.name).apply {
    stackTrace = error.stackTrace
    if (depth < 7) error.cause?.takeIf { it !== error }?.let { initCause(sanitizedCrash(it, depth + 1)) }
}

internal fun nonFatalReport(code: String, cause: Throwable?, detail: String?): Throwable =
    SanitizedCrash(listOfNotNull(code, detail?.takeIf { it.isNotBlank() }).joinToString(" ")).apply {
        stackTrace = arrayOf(StackTraceElement("ai.impo.NonFatal", code, "NonFatal.kt", 1))
        cause?.let { initCause(sanitizedCrash(it)) }
    }

object CrashReporting {
    @Volatile private var sdk: FirebaseCrashlytics? = null

    fun nonFatal(code: String, cause: Throwable? = null, detail: String? = null) {
        val crashlytics = sdk ?: return
        runCatching { crashlytics.recordException(nonFatalReport(code, cause, detail)) }
    }

    fun start(context: Context) {
        if (sdk != null || FirebaseApp.getApps(context).isEmpty()) return
        val crashlytics = FirebaseCrashlytics.getInstance()
        sdk = crashlytics
        crashlytics.setCrashlyticsCollectionEnabled(true)
        crashlytics.setCustomKey("client_surface", "android")
        crashlytics.setCustomKey("distribution", BuildConfig.DISTRIBUTION)
        val handler = Thread.getDefaultUncaughtExceptionHandler()
        if (handler != null) Thread.setDefaultUncaughtExceptionHandler { thread, error ->
            handler.uncaughtException(thread, sanitizedCrash(error))
        }
    }

    fun integrationCheck(crash: Boolean) {
        if (!BuildConfig.DEBUG) return
        val crashlytics = sdk ?: return
        crashlytics.recordException(SanitizedCrash("impo_integration_check"))
        if (crash) throw SanitizedCrash("impo_integration_check")
    }
}

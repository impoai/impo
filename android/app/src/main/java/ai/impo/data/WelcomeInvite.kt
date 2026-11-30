package ai.impo.data

import android.content.Context
import com.android.installreferrer.api.InstallReferrerClient
import com.android.installreferrer.api.InstallReferrerStateListener
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.resume

/** One bounded connection per installation; close it on completion, failure or cancellation. */
internal suspend fun readInstallReferrer(context: Context): String? {
    val client = InstallReferrerClient.newBuilder(context).build()
    return try {
        withTimeoutOrNull(3_000) {
            suspendCancellableCoroutine { continuation ->
                val completed = java.util.concurrent.atomic.AtomicBoolean(false)
                fun finish(value: String?) {
                    if (completed.compareAndSet(false, true) && continuation.isActive) continuation.resume(value)
                }
                client.startConnection(object : InstallReferrerStateListener {
                    override fun onInstallReferrerSetupFinished(responseCode: Int) {
                        finish(if (responseCode == InstallReferrerClient.InstallReferrerResponse.OK)
                            runCatching { client.installReferrer.installReferrer }.getOrNull() else null)
                    }
                    override fun onInstallReferrerServiceDisconnected() { finish(null) }
                })
            }
        }
    } catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
    catch (_: Exception) { null }
    finally { runCatching { client.endConnection() } }
}

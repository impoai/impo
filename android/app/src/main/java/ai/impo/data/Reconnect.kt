package ai.impo.data

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow

internal fun showsReconnecting(signInRestoring: Boolean, signInReconnecting: Boolean, profileOffline: Boolean): Boolean =
    signInRestoring && signInReconnecting || profileOffline

internal class NetworkReturns(context: Context) : AutoCloseable {
    private val manager = context.getSystemService(ConnectivityManager::class.java)
    private val events = MutableSharedFlow<Unit>(extraBufferCapacity = 1, onBufferOverflow = BufferOverflow.DROP_OLDEST)
    val returns: SharedFlow<Unit> = events.asSharedFlow()
    private val availableFlow = MutableStateFlow(manager?.let { runCatching { it.activeNetwork != null }.getOrNull() })
    val available: StateFlow<Boolean?> = availableFlow.asStateFlow()
    private val callback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) { availableFlow.value = true; events.tryEmit(Unit) }
        override fun onLost(network: Network) { availableFlow.value = runCatching { manager?.activeNetwork }.getOrNull().let { it != null && it != network } }
    }
    private val registered = manager != null && runCatching { manager.registerDefaultNetworkCallback(callback) }.isSuccess

    override fun close() { if (registered) runCatching { manager?.unregisterNetworkCallback(callback) } }
}

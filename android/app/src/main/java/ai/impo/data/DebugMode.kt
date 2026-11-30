package ai.impo.data

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Debug mode (contracts/internal/debug.md): a switch any user can turn on, seven taps on the
 * Settings version line. It belongs to this device, not the account, so it survives sign-out.
 */
class DebugMode(context: Context) {
    private val preferences = context.getSharedPreferences("impo_debug", Context.MODE_PRIVATE)
    private val enabledFlow = MutableStateFlow(preferences.getBoolean("enabled", false))
    private val overlayFlow = MutableStateFlow(preferences.getBoolean("overlay", false))
    val enabled: StateFlow<Boolean> = enabledFlow.asStateFlow()
    /** The frame rate and memory readout; shown only while Debug mode is on. */
    val overlay: StateFlow<Boolean> = overlayFlow.asStateFlow()

    fun setEnabled(value: Boolean) { preferences.edit().putBoolean("enabled", value).apply(); enabledFlow.value = value }
    fun setOverlay(value: Boolean) { preferences.edit().putBoolean("overlay", value).apply(); overlayFlow.value = value }
}

/** The signed-in model catalog; cleared with the owner context. */
data class ModelCatalogState(val models: ai.impo.client.ModelCatalog? = null, val busy: Boolean = false, val error: String? = null)

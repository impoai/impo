package ai.impo.data

import ai.impo.client.ProtocolJson
import ai.impo.client.ShareSpace
import android.content.Context
import android.content.SharedPreferences
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlin.math.floor

internal object StarredGroupRules {
    const val CELL = 60f
    const val NARROWEST_CELL = 54f

    fun toggled(owners: List<String>, owner: String): List<String> =
        owner.lowercase().let { if (it in owners) owners - it else owners + it }

    fun restored(owners: List<String>, owner: String, index: Int): List<String> {
        val back = owner.lowercase()
        if (back in owners) return owners
        return owners.toMutableList().apply { add(index.coerceIn(0, size), back) }
    }

    fun shown(owners: List<String>, spaces: List<ShareSpace>): List<ShareSpace> =
        owners.mapNotNull { owner -> spaces.firstOrNull { it.ownerId.equals(owner, ignoreCase = true) } }

    fun cellWidth(available: Float, count: Int): Float {
        if (available <= 0 || count * CELL <= available) return CELL
        return available / (maxOf(1f, floor(available / NARROWEST_CELL - .5f)) + .5f)
    }
}

internal data class RemovedStar(val account: String, val owner: String, val index: Int)

internal data class StarredGroupsState(val owners: Map<String, List<String>> = emptyMap(), val removed: RemovedStar? = null)

internal class StarredGroups(context: Context, private val scope: CoroutineScope) {
    private val preferences: SharedPreferences = context.applicationContext.getSharedPreferences("starred_groups", Context.MODE_PRIVATE)
    private val mutable = MutableStateFlow(StarredGroupsState())
    val state: StateFlow<StarredGroupsState> = mutable.asStateFlow()
    private var forgetting: Job? = null

    fun owners(account: String): List<String> = mutable.value.owners[account]
        ?: preferences.getString(account, null)?.let { runCatching { ProtocolJson.decodeFromString<List<String>>(it) }.getOrNull() }.orEmpty()

    fun toggle(account: String, owner: String, undoMillis: Long) {
        val before = owners(account)
        val index = before.indexOf(owner.lowercase())
        forgetting?.cancel()
        save(account, StarredGroupRules.toggled(before, owner), if (index < 0) null else RemovedStar(account, owner.lowercase(), index))
        if (index >= 0) forgetting = scope.launch {
            delay(undoMillis)
            mutable.update { it.copy(removed = null) }
        }
    }

    fun undo() {
        val removed = mutable.value.removed ?: return
        forgetting?.cancel()
        save(removed.account, StarredGroupRules.restored(owners(removed.account), removed.owner, removed.index), null)
    }

    fun removeAccount(account: String) {
        preferences.edit().remove(account).apply()
        mutable.update { state -> StarredGroupsState(state.owners - account, state.removed?.takeUnless { it.account == account }) }
    }

    private fun save(account: String, owners: List<String>, removed: RemovedStar?) {
        preferences.edit().putString(account, ProtocolJson.encodeToString(owners)).apply()
        mutable.update { StarredGroupsState(it.owners + (account to owners), removed) }
    }

    companion object {
        const val UNDO_MILLIS = 5_000L
    }
}

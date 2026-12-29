package ai.impo.data

import ai.impo.client.ApiException
import ai.impo.client.MemberPresence
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.onSubscription
import kotlinx.coroutines.launch

internal class MemberPresenceUpdates {
    private val changes = MutableSharedFlow<MemberPresence?>()
    private var disabled = false

    suspend fun reconnected() = changes.emit(null)
    suspend fun changed(person: MemberPresence) = changes.emit(person)

    suspend fun watch(userId: String, read: suspend () -> List<MemberPresence>, show: (Boolean) -> Unit) = coroutineScope {
        if (disabled) return@coroutineScope
        var reading: Job? = null
        var listed = false
        var latest: Boolean? = null
        changes.onSubscription { emit(null) }.collect { change ->
            if (disabled) return@collect
            if (change != null) {
                if (change.userId.equals(userId, ignoreCase = true)) {
                    latest = change.online
                    if (listed) show(change.online)
                }
                return@collect
            }
            reading?.cancel()
            latest = null
            reading = launch {
                val member = try {
                    read().firstOrNull { it.userId.equals(userId, ignoreCase = true) }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (error: Exception) {
                    ensureActive()
                    if (error is ApiException && error.statusCode == 404 && error.code == "presence_off") disabled = true
                    null
                }
                ensureActive()
                listed = !disabled && member != null
                show(listed && (latest ?: (member?.online == true)))
            }
        }
    }
}
